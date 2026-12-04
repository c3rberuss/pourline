package dev.josueamaya.pourline.brew

import dev.josueamaya.pourline.protocol.TimerStatus
import dev.josueamaya.pourline.protocol.WeightUnit
import dev.josueamaya.pourline.sim.PourProfile
import dev.josueamaya.pourline.sim.SimulatedPour
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * El motor del shot de espresso (SPEC-015 §3.3), entero en la JVM. `nowMs` empieza en 10 000 y cada lectura avanza 100 ms.
 * Con 2 g/s el peso sube 0,2 g por lectura, así que la primera lectura de 0,3 g o más es la segunda (0,4 g).
 */
class EspressoSessionTest {

  private fun scale(target: EspressoTarget? = null, alertOffsetG: Double = 2.0, doseG: Double? = 18.0) =
    FakeEspressoScale().also { it.arm(target, alertOffsetG, doseG) }

  /** Un shot ya en `EXTRACTING` sin Iniciar: 2 s de taza quieta y 2 g/s hasta confirmar las primeras gotas. */
  private fun extracting(target: EspressoTarget? = null, alertOffsetG: Double = 2.0, doseG: Double? = 18.0): FakeEspressoScale {
    val s = scale(target, alertOffsetG, doseG)
    s.hold(2_000)
    s.rise(2.0, 1_200)
    assertEquals(EspressoPhase.EXTRACTING, s.phase)
    return s
  }

  // --- Primeras gotas ---

  @Test
  fun `with start the first drops are stored after t0`() {
    val s = scale()
    s.hold(500)
    s.start()
    val buttonMs = s.nowMs
    assertEquals(EspressoPhase.PUMPING, s.phase)
    assertEquals(BrewPhase.Active(pouring = false), s.state.brew.phase)

    s.hold(6_000)
    s.rise(2.0, 4_000)

    assertEquals(EspressoPhase.EXTRACTING, s.phase)
    assertEquals(BrewPhase.Active(pouring = true), s.state.brew.phase)
    // La primera lectura de 0,3 g o más es la de 0,4 g, la segunda de la subida: 6 000 ms + 200 ms.
    assertEquals(6_200L, s.state.firstDropMs)
    assertEquals(buttonMs, s.state.brew.t0MonoMs)
    assertEquals(1, s.startTimerCount)
    // Las muestras salen desde el botón (la primera lectura llega 100 ms después), con el tramo sin gotas a cero.
    assertEquals(100L, s.state.brew.samples.first().tMs)
    assertEquals(0.0, s.state.brew.samples.first().waterG, 0.05)
  }

  @Test
  fun `without start the shot begins at the first drops`() {
    val s = scale()
    s.hold(2_000)
    assertEquals(EspressoPhase.ARMED, s.phase)
    assertNull(s.state.brew.t0MonoMs)

    s.rise(2.0, 100)
    s.rise(2.0, 100)
    val firstDropReadingMs = s.nowMs // la lectura de 0,4 g
    // La confirmación dura 1 s desde esa lectura: 10 lecturas más.
    s.rise(2.0, 900)
    assertEquals(EspressoPhase.ARMED, s.phase)
    s.rise(2.0, 100)

    assertEquals(EspressoPhase.EXTRACTING, s.phase)
    assertEquals(0L, s.state.firstDropMs)
    assertEquals(firstDropReadingMs, s.state.brew.t0MonoMs)
    // Las 11 lecturas de la confirmación son las primeras muestras, la primera en t = 0.
    val samples = s.state.brew.samples
    assertEquals(11, samples.size)
    assertEquals(0L, samples.first().tMs)
    assertEquals(0.4, samples.first().waterG, 1e-9)
    assertEquals(1_000L, samples.last().tMs)
    assertEquals(2.4, samples.last().waterG, 1e-9)
    assertEquals(1, s.startTimerCount)
  }

  @Test
  fun `a short spike is not the first drops`() {
    val s = scale()
    s.hold(1_000)
    repeat(3) { s.sample(0.5) }
    s.sample(0.0)
    s.hold(2_000)

    assertEquals(EspressoPhase.ARMED, s.phase)
    assertEquals(0, s.startTimerCount)
    // Y el shot sigue pudiendo empezar después.
    s.rise(2.0, 1_200)
    assertEquals(EspressoPhase.EXTRACTING, s.phase)
  }

  @Test
  fun `a jump that does not keep rising is not the first drops`() {
    val s = scale()
    s.hold(1_000)
    s.sample(0.5)
    s.hold(1_500)
    assertEquals(EspressoPhase.ARMED, s.phase)

    // La línea base es ahora 0,5: la primera lectura de 0,3 g o más sobre ella es la de 0,9 g (0,7 g no llega).
    s.rise(2.0, 1_400)

    assertEquals(EspressoPhase.EXTRACTING, s.phase)
    assertEquals(0.4, s.state.brew.samples.first().waterG, 1e-9)
  }

  @Test
  fun `a jump that does not keep rising is not the first drops while pumping either`() {
    val s = scale()
    s.start()
    s.hold(1_000)
    s.sample(0.5)
    s.hold(2_000)

    assertEquals(EspressoPhase.PUMPING, s.phase)
    assertNull(s.state.firstDropMs)
  }

  @Test
  fun `placing the cup while armed is not the first drops`() {
    val s = scale()
    // Armada en vacío (tras «Saltar»): la taza llega de golpe y la primera lectura es parcial.
    s.hold(1_000)
    s.sample(45.0)
    s.sample(98.0)
    s.sample(100.0)
    s.hold(3_000)

    assertEquals(EspressoPhase.ARMED, s.phase)
    assertEquals(0, s.startTimerCount)
    assertTrue(s.finishedBrews.isEmpty())
    // La taza es la línea base nueva: las gotas de verdad siguen arrancando el shot.
    s.rise(2.0, 1_200)
    assertEquals(EspressoPhase.EXTRACTING, s.phase)
    assertEquals(0.4, s.state.brew.samples.first().waterG, 1e-9)
  }

  @Test
  fun `placing the cup while pumping is not the first drops`() {
    val s = scale()
    s.start()
    s.hold(1_000)
    s.sample(45.0)
    s.sample(98.0)
    s.sample(100.0)
    s.hold(3_000)

    assertEquals(EspressoPhase.PUMPING, s.phase)
    assertNull(s.state.firstDropMs)
    s.rise(2.0, 1_200)
    assertEquals(EspressoPhase.EXTRACTING, s.phase)
    // Iniciar, 1 s vacía, 3 lecturas de la taza, 3 s quieta y la segunda lectura de la subida: 4 500 ms.
    assertEquals(4_500L, s.state.firstDropMs)
  }

  @Test
  fun `the simulated pour still starts a shot`() {
    // Como `SimulatedScaleConnection`: un tick de 100 ms suma el flujo del guion y un ruido de ±0,05 g.
    val pour = SimulatedPour(PourProfile.STABLE)
    val s = scale()
    s.hold(1_000)
    s.start()
    var grossG = 0.0
    var tick = 0
    while (s.phase == EspressoPhase.PUMPING && tick < 60) {
      val flow = pour.next()!!
      grossG += flow * 0.1
      s.sample(grossG + if (tick % 2 == 0) 0.04 else -0.04, flow)
      tick++
    }

    assertEquals(EspressoPhase.EXTRACTING, s.phase)
    assertNotNull(s.state.firstDropMs)
  }

  @Test
  fun `tare resets the baseline`() {
    val s = scale()
    // La taza ya está sobre la báscula, sin tarar: pesa 5 g.
    s.sample(5.0)
    s.hold(2_000)
    s.tare()
    s.hold(500)
    s.rise(2.0, 1_200)

    assertEquals(EspressoPhase.EXTRACTING, s.phase)
    assertEquals(0.4, s.state.brew.samples.first().waterG, 1e-9)
  }

  @Test
  fun `a cup left on the scale without tare is the baseline`() {
    val s = scale()
    s.sample(120.0)
    s.hold(3_000)
    assertEquals(EspressoPhase.ARMED, s.phase)

    s.rise(2.0, 1_200)

    assertEquals(EspressoPhase.EXTRACTING, s.phase)
    assertEquals(0.4, s.state.brew.samples.first().waterG, 1e-9)
  }

  // --- Fin por flujo parado ---

  @Test
  fun `the shot ends with flow stopped after 3 s stable`() {
    val s = extracting()
    s.rise(2.0, 16_800) // 36,0 g
    assertEquals(36.0, s.netG, 1e-6)
    val lastFlowMs = s.nowMs

    s.hold(2_900)
    assertEquals(EspressoPhase.EXTRACTING, s.phase)
    s.hold(100)

    assertEquals(EspressoPhase.FINISHED, s.phase)
    val brew = s.finishedBrews.single()
    assertEquals(FinishReason.FLOW_STOPPED, brew.summary.reason)
    assertEquals(36.0, brew.summary.totalWaterG, 1e-9)
    assertEquals(2.0, brew.summary.finalRatio!!, 1e-9)
    assertFalse(brew.summary.interrupted)
    // El tiempo llega hasta la última lectura con flujo: t0 es la lectura de 0,4 g, 17 800 ms antes.
    assertEquals(lastFlowMs - s.state.brew.t0MonoMs!!, brew.summary.totalTimeMs)
    assertEquals(17_800L, brew.summary.totalTimeMs)
    assertEquals(0L, brew.firstDropMs)
    assertEquals(18.0, brew.doseG!!, 0.0)
    // El goteo y la espera se quedan en las muestras: llegan hasta 3 s después del tiempo del shot.
    assertEquals(20_800L, brew.samples.last().tMs)
    assertEquals(1, s.pauseTimerCount)
    assertTrue(brew.samples.all { it.stability == null })
  }

  @Test
  fun `slow dripping delays the end and adds to the yield but not to the time`() {
    val s = extracting()
    s.rise(2.0, 16_800)
    val stoppedMs = s.nowMs
    // Cinco gotas de 0,1 g, una cada 800 ms, con un flujo de 0,1 g/s (bajo el umbral).
    repeat(5) {
      s.hold(700)
      s.sample(s.netG + 0.1, 0.1)
    }
    assertEquals(EspressoPhase.EXTRACTING, s.phase)
    assertTrue(s.nowMs - stoppedMs > 3_000)

    while (s.phase == EspressoPhase.EXTRACTING) s.hold(100)

    val brew = s.finishedBrews.single()
    assertEquals(FinishReason.FLOW_STOPPED, brew.summary.reason)
    assertEquals(36.5, brew.summary.totalWaterG, 1e-9)
    assertEquals(17_800L, brew.summary.totalTimeMs)
    assertTrue(s.nowMs - stoppedMs > 3_000)
  }

  @Test
  fun `a 0_2 g change is not stable`() {
    val s = extracting()
    s.rise(2.0, 16_800)
    s.hold(2_000)
    s.sample(36.2)
    s.hold(2_900)
    assertEquals(EspressoPhase.EXTRACTING, s.phase)

    s.hold(100)

    assertEquals(EspressoPhase.FINISHED, s.phase)
    assertEquals(36.2, s.finished.totalWaterG, 1e-9)
  }

  @Test
  fun `a 0_1 g change is stable`() {
    val s = extracting()
    s.rise(2.0, 16_800)
    s.sample(36.1)
    s.hold(3_000)

    assertEquals(EspressoPhase.FINISHED, s.phase)
    assertEquals(36.1, s.finished.totalWaterG, 1e-9)
  }

  @Test
  fun `a silent scale ends the shot on the tick`() {
    val s = extracting()
    s.rise(2.0, 16_800)
    s.advance(2_900)
    s.tick()
    assertEquals(EspressoPhase.EXTRACTING, s.phase)

    s.advance(1_000)
    s.tick()

    assertEquals(EspressoPhase.FINISHED, s.phase)
    assertEquals(FinishReason.FLOW_STOPPED, s.finished.reason)
    assertEquals(36.0, s.finished.totalWaterG, 1e-9)
  }

  @Test
  fun `the timer is paused at the end`() {
    val s = extracting()
    s.rise(2.0, 5_000)
    s.finish()

    assertEquals(1, s.startTimerCount)
    assertEquals(1, s.pauseTimerCount)
    assertEquals(TimerStatus.PAUSED, s.timer)
  }

  // --- Taza retirada ---

  @Test
  fun `removing the cup ends the shot with the last calm weight`() {
    val s = extracting()
    s.rise(2.0, 16_800)
    s.hold(1_000) // 36,0 g estables 1 s
    val calmMs = s.nowMs
    s.sample(38.5) // la mano aprieta la taza
    s.sample(30.0)
    s.sample(10.0)
    val removedMs = s.nowMs + 100
    s.sample(-80.0) // la taza ya no está
    s.sample(-80.0)
    assertEquals(EspressoPhase.EXTRACTING, s.phase)
    s.sample(-80.0)

    assertEquals(EspressoPhase.FINISHED, s.phase)
    val brew = s.finishedBrews.single()
    assertEquals(FinishReason.CUP_REMOVED, brew.summary.reason)
    assertTrue(brew.summary.interrupted)
    assertEquals(36.0, brew.summary.totalWaterG, 1e-9)
    // El tiempo es el de la primera lectura bajo la línea base; las muestras se cortan en la última lectura tranquila.
    assertEquals(removedMs - s.state.brew.t0MonoMs!!, brew.summary.totalTimeMs)
    assertEquals(calmMs - s.state.brew.t0MonoMs!!, brew.samples.last().tMs)
    assertEquals(36.0, brew.samples.last().waterG, 1e-9)
    assertEquals(1, s.pauseTimerCount)
  }

  @Test
  fun `removing the cup mid flow keeps the weight before the handling`() {
    val s = extracting()
    s.rise(3.0, 10_000) // el café sigue cayendo a 3 g/s
    val before = s.netG
    s.sample(before + 2.5, 3.0) // apretón
    s.sample(20.0)
    s.sample(-50.0)
    s.sample(-50.0)
    s.sample(-50.0)

    assertEquals(EspressoPhase.FINISHED, s.phase)
    assertEquals(FinishReason.CUP_REMOVED, s.finished.reason)
    assertEquals(before + 0.0, s.finished.totalWaterG, 1e-9)
    assertTrue(s.finished.interrupted)
  }

  @Test
  fun `without a calm reading the last valid weight before the fall is kept`() {
    val s = extracting()
    // La mano lleva más de 2 s zarandeando la taza: ninguna lectura de la ventana es tranquila.
    repeat(25) {
      s.sample(10.0)
      s.sample(20.0)
    }
    s.sample(-60.0)
    s.sample(-60.0)
    s.sample(-60.0)

    assertEquals(FinishReason.CUP_REMOVED, s.finished.reason)
    assertEquals(20.0, s.finished.totalWaterG, 1e-9)
  }

  @Test
  fun `a hand resting on the cup before lifting it does not add to the yield`() {
    val s = extracting()
    s.rise(2.0, 16_800)
    s.hold(500)
    s.sample(36.3)
    val calmMs = s.nowMs
    // La mano aprieta la taza y se queda quieta un momento antes de levantarla.
    s.sample(39.0)
    s.sample(39.5)
    s.sample(20.0)
    repeat(3) { s.sample(-80.0) }

    assertEquals(FinishReason.CUP_REMOVED, s.finished.reason)
    assertEquals(36.3, s.finished.totalWaterG, 1e-9)
    assertEquals(calmMs - s.state.brew.t0MonoMs!!, s.finishedBrews.single().samples.last().tMs)
  }

  @Test
  fun `lifting the cup in steps keeps the weight before the first one`() {
    val s = extracting()
    s.rise(2.0, 16_800)
    s.hold(500)
    s.sample(30.0)
    s.sample(29.8)
    s.sample(10.0)
    repeat(3) { s.sample(-80.0) }

    assertEquals(FinishReason.CUP_REMOVED, s.finished.reason)
    assertEquals(36.0, s.finished.totalWaterG, 1e-9)
  }

  @Test
  fun `a single reading under the baseline is ignored`() {
    val s = extracting()
    s.rise(2.0, 5_000)
    s.sample(-5.0)
    s.sample(s.netG + 10.0)
    s.rise(2.0, 1_000)

    assertEquals(EspressoPhase.EXTRACTING, s.phase)
    assertTrue(s.effects.none { it is BrewEffect.Finished })
  }

  @Test
  fun `a knock above the baseline is not a removal`() {
    val s = extracting()
    s.rise(2.0, 5_000)
    s.sample(s.netG + 8.0)
    s.sample(s.netG - 8.0)
    s.rise(2.0, 1_000)

    assertEquals(EspressoPhase.EXTRACTING, s.phase)
    assertTrue(s.effects.none { it is BrewEffect.Finished })
  }

  // --- Tara en mitad del shot ---

  @Test
  fun `a tare ack mid shot keeps the yield when finishing before the next reading`() {
    val s = extracting()
    s.rise(2.0, 14_000)
    val yieldG = s.netG

    s.tare()
    s.finish()

    assertEquals(FinishReason.MANUAL, s.finished.reason)
    assertEquals(yieldG, s.finished.totalWaterG, 1e-9)
  }

  @Test
  fun `a tare ack before the zero reading keeps the yield continuous`() {
    val s = extracting()
    s.rise(2.0, 14_000)
    val yieldG = s.netG

    s.tare()
    // Una lectura que ya venía en camino, todavía sin tarar, y luego las tardas, con el café cayendo.
    s.sample(yieldG + 0.2, 2.0)
    for (i in 0..10) s.sample(0.2 * i, 2.0)
    s.finish()

    assertEquals(yieldG + 0.2 + 2.0, s.finished.totalWaterG, 1e-9)
    val water = s.finishedBrews.single().samples.map { it.waterG }
    assertTrue("$water", water.zipWithNext().all { (a, b) -> b >= a - 1e-9 })
  }

  @Test
  fun `a zero reading before the tare ack keeps the yield continuous`() {
    val s = extracting()
    s.rise(2.0, 14_000)
    val yieldG = s.netG

    s.sample(0.0, 2.0)
    s.sample(0.2, 2.0)
    s.tare()
    for (i in 2..10) s.sample(0.2 * i, 2.0)
    s.finish()

    assertEquals(yieldG + 2.0, s.finished.totalWaterG, 1e-9)
    // Las muestras de antes del ACK también se corrigen.
    val water = s.finishedBrews.single().samples.map { it.waterG }
    assertTrue("$water", water.zipWithNext().all { (a, b) -> b >= a - 1e-9 })
  }

  @Test
  fun `a zero reading waiting for its tare ack still counts as a tare`() {
    val s = extracting()
    s.rise(2.0, 14_000)
    val yieldG = s.netG

    s.sample(0.0, 2.0)
    s.finish()

    assertEquals(yieldG, s.finished.totalWaterG, 1e-9)
  }

  @Test
  fun `a late tare ack with an untared cup is not a removed cup`() {
    val s = scale()
    s.sample(120.0)
    s.hold(3_000)
    s.rise(2.0, 10_000)
    assertEquals(EspressoPhase.EXTRACTING, s.phase)
    val yieldG = s.netG - 120.0

    // Tarada, la báscula marca 0: bajo la línea base (120 g), como si se hubiera retirado la taza.
    for (i in 0..3) s.sample(0.2 * i, 2.0)
    s.tare()
    for (i in 4..10) s.sample(0.2 * i, 2.0)

    assertEquals(EspressoPhase.EXTRACTING, s.phase)
    s.finish()
    assertEquals(FinishReason.MANUAL, s.finished.reason)
    assertEquals(yieldG + 2.0, s.finished.totalWaterG, 1e-6)
  }

  @Test
  fun `a drop to zero without a tare ack is still a removed cup`() {
    val s = scale()
    s.sample(120.0)
    s.hold(3_000)
    s.rise(2.0, 10_000)
    val yieldG = s.netG - 120.0
    val removedMs = s.nowMs + 100

    // Una taza sin tarar retirada: la báscula marca 0 y no llega ningún ACK.
    s.sample(0.0)
    s.hold(1_500)

    assertEquals(EspressoPhase.FINISHED, s.phase)
    assertEquals(FinishReason.CUP_REMOVED, s.finished.reason)
    assertEquals(yieldG, s.finished.totalWaterG, 1e-6)
    assertEquals(removedMs - s.state.brew.t0MonoMs!!, s.finished.totalTimeMs)
  }

  // --- Cancelación ---

  @Test
  fun `no drops 60 s after start cancels without finishing`() {
    val s = scale()
    s.start()
    s.clearEffects()

    s.hold(59_900)
    assertEquals(EspressoPhase.PUMPING, s.phase)
    s.hold(100)

    assertEquals(EspressoPhase.CANCELLED, s.phase)
    assertEquals(listOf(BrewEffect.PauseTimer, BrewEffect.Cancelled(CancelReason.NO_DROPS)), s.effects)
    assertEquals(BrewPhase.Armed, s.state.brew.phase)
    assertTrue(s.finishedBrews.isEmpty())
  }

  @Test
  fun `no drops 60 s after start cancels on the tick too`() {
    val s = scale()
    s.start()
    s.clearEffects()

    s.advance(59_900)
    s.tick()
    assertEquals(EspressoPhase.PUMPING, s.phase)
    s.advance(100)
    s.tick()

    assertEquals(EspressoPhase.CANCELLED, s.phase)
    assertEquals(listOf(BrewEffect.PauseTimer, BrewEffect.Cancelled(CancelReason.NO_DROPS)), s.effects)
  }

  @Test
  fun `finish before the first drops cancels`() {
    val s = scale()
    s.start()
    s.hold(2_000)
    s.clearEffects()

    s.finish()

    assertEquals(EspressoPhase.CANCELLED, s.phase)
    assertEquals(listOf(BrewEffect.PauseTimer, BrewEffect.Cancelled(CancelReason.MANUAL)), s.effects)
  }

  @Test
  fun `disconnecting before the first drops cancels`() {
    val s = scale()
    s.start()
    s.hold(2_000)
    s.clearEffects()

    s.disconnect()

    assertEquals(EspressoPhase.CANCELLED, s.phase)
    assertEquals(
      listOf(BrewEffect.Cancelled(CancelReason.DISCONNECTED)),
      s.effects.filterIsInstance<BrewEffect.Cancelled>(),
    )
    assertTrue(s.finishedBrews.isEmpty())
  }

  @Test
  fun `finish and tick do nothing while armed`() {
    val s = scale()
    s.hold(1_000)

    assertTrue(s.finish().isEmpty())
    assertTrue(s.tick().isEmpty())
    assertTrue(s.start().isNotEmpty())
    assertTrue(s.start().isEmpty())
  }

  // --- Tope y otros fines ---

  @Test
  fun `the shot ends at 120 s with max duration`() {
    val s = extracting()
    // Un flujo lento y continuo (0,5 g/s) para que no termine por flujo parado.
    s.rise(0.5, 125_000)

    assertEquals(EspressoPhase.FINISHED, s.phase)
    val brew = s.finishedBrews.single()
    assertEquals(FinishReason.MAX_DURATION, brew.summary.reason)
    assertEquals(120_000L, brew.summary.totalTimeMs)
    assertEquals(brew.samples.last().waterG, brew.summary.totalWaterG, 1e-9)
    assertTrue(brew.samples.last().tMs < 120_000)
    assertFalse(brew.summary.interrupted)
  }

  @Test
  fun `max duration also ends the shot on the tick`() {
    val s = extracting()
    s.rise(0.5, 10_000)
    val t0 = s.state.brew.t0MonoMs!!
    s.advance(t0 + 120_000 - s.nowMs)
    s.tick()

    assertEquals(FinishReason.MAX_DURATION, s.finished.reason)
    assertEquals(120_000L, s.finished.totalTimeMs)
  }

  @Test
  fun `finish ends with manual at the press`() {
    val s = extracting()
    s.rise(2.0, 5_000)
    val pressMs = s.nowMs

    s.finish()

    val brew = s.finishedBrews.single()
    assertEquals(FinishReason.MANUAL, brew.summary.reason)
    assertEquals(pressMs - s.state.brew.t0MonoMs!!, brew.summary.totalTimeMs)
    assertEquals(s.netG, brew.summary.totalWaterG, 1e-9)
    assertFalse(brew.summary.interrupted)
    // Una vez terminado, no se rearma con lecturas ni con la tara.
    s.rise(2.0, 2_000)
    s.tare()
    assertEquals(EspressoPhase.FINISHED, s.phase)
    assertEquals(1, s.finishedBrews.size)
  }

  @Test
  fun `disconnecting while extracting ends with disconnected`() {
    val s = extracting()
    s.rise(2.0, 5_000)
    val lastSampleMs = s.state.brew.samples.last().tMs

    s.disconnect()

    val brew = s.finishedBrews.single()
    assertEquals(FinishReason.DISCONNECTED, brew.summary.reason)
    assertTrue(brew.summary.interrupted)
    assertEquals(lastSampleMs, brew.summary.totalTimeMs)
    assertEquals(0, s.pauseTimerCount)
  }

  // --- Aviso del objetivo ---

  @Test
  fun `the alert fires once at target minus N`() {
    for (offset in listOf(0.0, 0.5, 2.0, 5.0)) {
      val s = scale(EspressoTarget(36.0, 25, 30), alertOffsetG = offset)
      s.hold(1_000)
      var firedAtG: Double? = null
      for (n in 1..220) {
        s.sample(n * 0.2, 2.0)
        if (firedAtG == null && s.alertCount == 1) firedAtG = n * 0.2
      }
      // La primera lectura (de 0,2 en 0,2 g) a `objetivo − N` o más.
      val expected = Math.ceil((36.0 - offset) / 0.2 - 1e-9) * 0.2
      assertNotNull("N = $offset", firedAtG)
      assertEquals("N = $offset", expected, firedAtG!!, 1e-6)
      assertEquals("N = $offset", 1, s.alertCount)
      assertTrue(s.state.alertFired)

      // Ni aunque el peso baje y vuelva a subir.
      s.sample(20.0)
      s.sample(36.0)
      s.sample(40.0)
      assertEquals("N = $offset", 1, s.alertCount)
    }
  }

  @Test
  fun `no target, no alert`() {
    val withoutTarget = scale(null)
    withoutTarget.hold(1_000)
    withoutTarget.rise(2.0, 20_000)
    assertEquals(0, withoutTarget.alertCount)

    val withoutYield = scale(EspressoTarget(null, 25, 30))
    withoutYield.hold(1_000)
    withoutYield.rise(2.0, 20_000)
    assertEquals(0, withoutYield.alertCount)
    assertFalse(withoutYield.state.alertFired)
  }

  // --- Temporizador ---

  @Test
  fun `start asks for the timer like a filter brew`() {
    val reset = scale()
    reset.start()
    assertEquals(listOf(BrewEffect.StartTimer), reset.effects)

    val paused = scale()
    paused.timer = TimerStatus.PAUSED
    paused.hold(100)
    paused.start()
    assertEquals(listOf(BrewEffect.ResetTimer, BrewEffect.StartTimer), paused.effects)

    val running = scale()
    running.timer = TimerStatus.RUNNING
    running.hold(100)
    running.start()
    assertTrue(running.effects.isEmpty())
  }

  @Test
  fun `the first drops without start also ask for the timer`() {
    val s = scale()
    s.timer = TimerStatus.PAUSED
    s.hold(1_000)
    s.rise(2.0, 1_200)

    assertEquals(listOf(BrewEffect.ResetTimer, BrewEffect.StartTimer), s.effects)
  }

  @Test
  fun `a paused or reset timer does not end the shot`() {
    val s = extracting()
    s.rise(2.0, 2_000)

    s.timerEvent(TimerStatus.PAUSED)
    s.timerEvent(TimerStatus.RESET)
    s.rise(2.0, 1_000)

    assertEquals(EspressoPhase.EXTRACTING, s.phase)
    assertTrue(s.finishedBrews.isEmpty())
  }

  // --- Resumen y unidades ---

  @Test
  fun `the summary has yield, ratio, average and max flow and no stability`() {
    val s = scale()
    s.hold(500)
    s.start()
    s.hold(6_000)
    s.rise(2.0, 17_000)
    s.hold(3_000)

    val brew = s.finishedBrews.single()
    val summary = brew.summary
    assertEquals(FinishReason.FLOW_STOPPED, summary.reason)
    assertEquals(34.0, summary.totalWaterG, 1e-9)
    assertEquals(34.0 / 18.0, summary.finalRatio!!, 1e-9)
    assertEquals(2.0, summary.maxFlowGps, 1e-9)
    // El flujo medio cuenta desde las primeras gotas: 34 g entre el tiempo del shot sin el tramo sin gotas.
    val extractionS = (summary.totalTimeMs - brew.firstDropMs!!) / 1_000.0
    assertEquals(34.0 / extractionS, summary.avgFlowGps, 1e-9)
    assertEquals(6_200L, brew.firstDropMs)
    assertNull(summary.stabilityScore)
    assertNull(summary.stabilityLevel)
    assertTrue(summary.levelShare.isEmpty())
    assertTrue(summary.pours.isEmpty())
    assertTrue(brew.samples.all { it.stability == null })
  }

  @Test
  fun `a shot without dose has no ratio`() {
    val s = extracting(doseG = null)
    s.rise(2.0, 5_000)
    s.finish()

    assertNull(s.finished.finalRatio)
    assertEquals(null, s.finishedBrews.single().doseG)
  }

  @Test
  fun `ounces are converted and the thresholds stay in grams`() {
    val s = FakeEspressoScale(unit = WeightUnit.OUNCES)
    s.arm(EspressoTarget(36.0, null, null), alertOffsetG = 2.0, doseG = 18.0)
    s.hold(2_000)
    s.rise(2.0, 18_000)
    s.hold(3_000)

    assertEquals(EspressoPhase.FINISHED, s.phase)
    val summary = s.finished
    assertEquals(FinishReason.FLOW_STOPPED, summary.reason)
    // 0,01 oz de cuantización son 0,28 g.
    assertEquals(36.0, summary.totalWaterG, 0.3)
    assertEquals(2.0, summary.maxFlowGps, 0.1)
    assertEquals(1, s.alertCount)
  }

  // --- Descarte y rearmado ---

  @Test
  fun `discard drops the shot without finishing and pauses a running timer`() {
    val s = extracting()
    s.rise(2.0, 2_000)
    s.clearEffects()

    val effects = s.session.discard()

    assertEquals(listOf(BrewEffect.PauseTimer), effects)
    assertEquals(EspressoPhase.ARMED, s.phase)
    assertEquals(BrewPhase.Armed, s.state.brew.phase)
    assertTrue(s.state.brew.samples.isEmpty())
  }

  @Test
  fun `arming again starts a clean shot`() {
    val s = extracting()
    s.rise(2.0, 2_000)
    s.finish()
    s.timerEvent(TimerStatus.RESET)

    s.arm(EspressoTarget(40.0, null, null), alertOffsetG = 1.0, doseG = 20.0)
    s.clearEffects()
    s.tare()
    s.hold(1_000)
    s.rise(2.0, 1_200)

    assertEquals(EspressoPhase.EXTRACTING, s.phase)
    assertEquals(0L, s.state.firstDropMs)
    assertFalse(s.state.alertFired)
    assertEquals(listOf(BrewEffect.StartTimer), s.effects)
  }
}
