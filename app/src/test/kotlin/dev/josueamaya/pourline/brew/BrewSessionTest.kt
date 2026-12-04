package dev.josueamaya.pourline.brew

import dev.josueamaya.pourline.protocol.TimerStatus
import dev.josueamaya.pourline.protocol.WeightUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BrewSessionTest {

  private fun FakeScale.assertActive(pouring: Boolean) = assertEquals(BrewPhase.Active(pouring), phase)

  /** Un vertido típico de 3 s a 4 g/s tras 500 ms de reposo. */
  private fun FakeScale.simplePour(ms: Int = 3_000) {
    idle(500)
    pour(4.0, ms)
  }

  // --- Inicio ---

  @Test
  fun `starts after 500 ms above the threshold with t0 at the first sample of the streak`() {
    val scale = FakeScale()
    scale.idle(1_000)
    assertEquals(BrewPhase.Armed, scale.phase)

    scale.pour(4.0, 500) // 5 muestras: la racha dura 400 ms, aún no se confirma
    assertEquals(BrewPhase.Armed, scale.phase)
    assertTrue(scale.state.samples.isEmpty())

    scale.pour(4.0, 100) // 6.ª muestra: 500 ms
    scale.assertActive(pouring = true)
    val samples = scale.state.samples
    assertEquals(6, samples.size)
    assertEquals(0L, samples.first().tMs)
    assertEquals(500L, samples.last().tMs)
  }

  @Test
  fun `a spike shorter than 500 ms does not start a session`() {
    val scale = FakeScale()
    scale.idle(500)
    scale.pour(8.0, 400)
    scale.idle(1_000)
    scale.pour(8.0, 400)
    assertEquals(BrewPhase.Armed, scale.phase)
    assertTrue(scale.state.samples.isEmpty())
    assertEquals(0, scale.startTimerCount)
  }

  @Test
  fun `without a previous tare the water starts at zero`() {
    val scale = FakeScale()
    scale.grossG = 50.0 // taza y café ya sobre la báscula
    scale.idle(1_000)
    scale.pour(4.0, 3_000)
    val samples = scale.state.samples
    assertTrue("first=${samples.first().waterG}", samples.first().waterG < 1.0)
    assertEquals(12.0, samples.last().waterG, 0.5)
  }

  @Test
  fun `a tare while armed discards the previous weight as baseline`() {
    val scale = FakeScale()
    scale.grossG = 50.0
    scale.idle(500)
    scale.tare()
    scale.pour(4.0, 1_000)
    scale.assertActive(pouring = true)
    assertEquals(0.0, scale.state.samples.first().waterG, 1e-9)
  }

  @Test
  fun `a tare while active keeps the water curve continuous`() {
    val scale = FakeScale()
    scale.simplePour(2_000)
    scale.tare()
    scale.pour(4.0, 2_000)
    val water = scale.state.samples.map { it.waterG }
    assertTrue(water.zipWithNext().all { (a, b) -> b - a < 1.0 && b >= a - 0.2 })
    assertEquals(16.0, water.last(), 0.5)
  }

  // --- Vertidos ---

  @Test
  fun `a pour closes after 2 s below the threshold and the next one is counted apart`() {
    val scale = FakeScale()
    scale.simplePour(3_000)
    scale.idle(1_900)
    scale.assertActive(pouring = true)
    scale.idle(100)
    scale.assertActive(pouring = false)

    scale.pour(4.0, 3_000)
    scale.assertActive(pouring = true)
    scale.finish()
    val pours = scale.finished.summary.pours
    assertEquals(2, pours.size)
    assertEquals(listOf(1, 2), pours.map { it.index })
    assertEquals(0L, pours[0].startMs)
    assertEquals(2_900L, pours[0].endMs)
    assertEquals(12.0, pours[0].waterG, 0.5)
    assertEquals(12.0, pours[1].waterG, 0.5)
    assertTrue(pours[1].startMs > pours[0].endMs)
  }

  @Test
  fun `a dip shorter than 2 s does not split the pour`() {
    val scale = FakeScale()
    scale.simplePour(3_000)
    scale.idle(1_500)
    scale.pour(4.0, 3_000)
    scale.finish()
    assertEquals(1, scale.finished.summary.pours.size)
  }

  @Test
  fun `the tick closes the open pour when notifications stop`() {
    val scale = FakeScale()
    scale.simplePour(3_000)
    scale.advance(2_100)
    scale.tick()
    scale.assertActive(pouring = false)
    assertNull(scale.state.currentStability)
  }

  // --- Estabilidad ---

  @Test
  fun `the ramp is excluded and the indicator is measuring`() {
    val scale = FakeScale()
    scale.idle(500)
    scale.pour(4.0, 1_600) // t = 0..1500: rampa hasta 1000, ventana corta después
    scale.assertActive(pouring = true)
    assertNull(scale.state.currentStability)
    assertNull(scale.state.currentLevel)

    scale.pour(4.0, 1_000) // t = 1600..2500
    assertEquals(100, scale.state.currentStability)
    assertEquals(StabilityLevel.STABLE, scale.state.currentLevel)

    val samples = scale.state.samples
    assertTrue(samples.filter { it.tMs < 2_000 }.all { it.stability == null })
    assertTrue(samples.filter { it.tMs >= 2_000 }.all { it.stability == 100 })
  }

  @Test
  fun `the window never mixes pours`() {
    val scale = FakeScale()
    scale.idle(500)
    scale.pour(4.0, 5_000)
    scale.idle(2_000)
    scale.pour(8.0, 5_000)
    val scored = scale.state.samples.filter { it.stability != null }
    assertTrue(scored.isNotEmpty())
    assertTrue("scores=${scored.map { it.stability }.distinct()}", scored.all { it.stability == 100 })
    assertTrue(scored.any { it.flowGps == 8.0 })
    assertTrue(scored.any { it.flowGps == 4.0 })
  }

  @Test
  fun `an irregular pour scores low`() {
    val scale = FakeScale()
    scale.idle(500)
    scale.pourWith(6_000) { if (it % 2 == 0) 2.0 else 6.0 }
    scale.finish()
    val summary = scale.finished.summary
    assertEquals(StabilityLevel.TURBULENT, summary.stabilityLevel)
    assertTrue(summary.levelShare.getValue(StabilityLevel.TURBULENT) > 0.9)
  }

  @Test
  fun `samples under the threshold inside a pour keep the pour open and are not scored`() {
    val scale = FakeScale()
    scale.simplePour(3_000)
    scale.idle(1_000)
    scale.assertActive(pouring = true)
    assertEquals(100, scale.state.currentStability) // D2: conserva la última puntuación
    assertTrue(scale.state.samples.takeLast(10).all { it.stability == null })
  }

  // --- Fin ---

  @Test
  fun `finishes by inactivity at the end of the last pour`() {
    val scale = FakeScale()
    scale.simplePour(3_000)
    scale.advance(59_000)
    scale.tick(60_000)
    scale.assertActive(pouring = false)
    scale.advance(2_000)
    scale.tick(60_000)
    val summary = scale.finished.summary
    assertEquals(FinishReason.INACTIVITY, summary.reason)
    assertEquals(2_900L, summary.totalTimeMs)
    assertFalse(summary.interrupted)
  }

  @Test
  fun `the auto finish setting is applied on the next tick`() {
    val scale = FakeScale()
    scale.simplePour(3_000)
    scale.advance(31_000)
    scale.tick(60_000)
    scale.assertActive(pouring = false)
    scale.tick(30_000)
    assertEquals(FinishReason.INACTIVITY, scale.finished.summary.reason)
  }

  @Test
  fun `finishes when the timer is paused`() {
    val scale = FakeScale()
    scale.simplePour(2_000)
    scale.timerEvent(TimerStatus.PAUSED)
    val summary = scale.finished.summary
    assertEquals(FinishReason.TIMER_PAUSED, summary.reason)
    assertEquals(1_900L, summary.totalTimeMs)
  }

  @Test
  fun `finishes when the timer is reset and does not rearm in the same event`() {
    val scale = FakeScale()
    scale.simplePour(2_000)
    scale.timerEvent(TimerStatus.RESET)
    val finished = scale.finished
    assertEquals(FinishReason.TIMER_RESET, finished.summary.reason)
    assertEquals(1_900L, finished.summary.totalTimeMs)
    assertFalse(finished.rearmed)
  }

  @Test
  fun `finishes manually`() {
    val scale = FakeScale()
    scale.simplePour(2_000)
    scale.finish()
    assertEquals(FinishReason.MANUAL, scale.finished.summary.reason)
    assertEquals(1_900L, scale.finished.summary.totalTimeMs)
  }

  @Test
  fun `a disconnection finishes as interrupted at the last sample`() {
    val scale = FakeScale()
    scale.simplePour(2_000)
    scale.advance(5_000)
    scale.disconnect()
    val summary = scale.finished.summary
    assertEquals(FinishReason.DISCONNECTED, summary.reason)
    assertEquals(1_900L, summary.totalTimeMs)
    assertTrue(summary.interrupted)
  }

  @Test
  fun `finishes at the maximum duration`() {
    val scale = FakeScale(config = BrewConfig(maxDurationMs = 2_000))
    scale.idle(500)
    scale.pour(4.0, 3_000)
    val summary = scale.finished.summary
    assertEquals(FinishReason.MAX_DURATION, summary.reason)
    assertEquals(2_000L, summary.totalTimeMs)
  }

  @Test
  fun `the tick also enforces the maximum duration`() {
    val scale = FakeScale(config = BrewConfig(maxDurationMs = 10_000))
    scale.simplePour(3_000)
    scale.advance(8_000)
    scale.tick(60_000)
    val summary = scale.finished.summary
    assertEquals(FinishReason.MAX_DURATION, summary.reason)
    assertEquals(10_000L, summary.totalTimeMs)
  }

  @Test
  fun `the idle trail after the end is trimmed`() {
    val scale = FakeScale()
    scale.simplePour(3_000)
    scale.idle(10_000)
    scale.tick(5_000)
    val finished = scale.finished
    assertEquals(FinishReason.INACTIVITY, finished.summary.reason)
    val total = finished.summary.totalTimeMs
    assertEquals(2_900L, total)
    assertTrue(scale.state.samples.all { it.tMs <= total + 2_000 })
    assertEquals(scale.state.samples.last().waterG, finished.summary.totalWaterG, 1e-9)
  }

  @Test
  fun `finishing does nothing outside an active session`() {
    val scale = FakeScale()
    scale.finish()
    scale.timerEvent(TimerStatus.PAUSED)
    scale.tick()
    assertEquals(BrewPhase.Armed, scale.phase)
  }

  // --- Vertido tras el fin y rearme ---

  @Test
  fun `a pour after the end without rearming is ignored`() {
    val scale = FakeScale()
    scale.simplePour(2_000)
    scale.finish()
    val before = scale.state

    scale.idle(1_000)
    scale.pour(4.0, 1_000)
    val after = scale.finished
    assertTrue(after.pourIgnored)
    assertFalse(after.rearmed)
    assertEquals(before.samples, scale.state.samples)
    assertEquals((before.phase as BrewPhase.Finished).summary, after.summary)
  }

  @Test
  fun `a tare rearms without clearing the summary and the next pour starts a new chart`() {
    val scale = FakeScale()
    scale.simplePour(2_000)
    scale.finish()
    val previousSamples = scale.state.samples
    val previousSummary = scale.finished.summary

    scale.tare()
    assertTrue(scale.finished.rearmed)
    assertEquals(previousSamples, scale.state.samples)
    assertEquals(previousSummary, scale.finished.summary)

    scale.idle(500)
    scale.pour(4.0, 1_000)
    scale.assertActive(pouring = true)
    assertEquals(0L, scale.state.samples.first().tMs)
    assertTrue(scale.state.samples.size < previousSamples.size)
  }

  @Test
  fun `a timer reset rearms a finished session`() {
    val scale = FakeScale()
    scale.simplePour(2_000)
    scale.finish()
    scale.idle(1_000)
    scale.pour(4.0, 1_000)
    assertTrue(scale.finished.pourIgnored)

    scale.timerEvent(TimerStatus.RESET)
    val finished = scale.finished
    assertTrue(finished.rearmed)
    assertFalse(finished.pourIgnored)
  }

  @Test
  fun `a reset that ended the session needs another reset to rearm`() {
    val scale = FakeScale()
    scale.simplePour(2_000)
    scale.timerEvent(TimerStatus.RESET)
    assertFalse(scale.finished.rearmed)
    scale.timerEvent(TimerStatus.RESET)
    assertTrue(scale.finished.rearmed)
  }

  @Test
  fun `a tare while finished discards the previous weight as baseline`() {
    val scale = FakeScale()
    scale.simplePour(2_000)
    scale.finish()
    scale.tare()
    scale.pour(4.0, 1_000)
    scale.assertActive(pouring = true)
    assertEquals(0.0, scale.state.samples.first().waterG, 1e-9)
  }

  // --- Unidades y muestras inválidas ---

  @Test
  fun `ounces are converted to grams`() {
    val scale = FakeScale(unit = WeightUnit.OUNCES)
    scale.simplePour(3_000)
    val samples = scale.state.samples
    assertEquals(12.0, samples.last().waterG, 0.6)
    // 4 g/s = 0,1411 oz/s → 0,14 oz/s tras cuantizar.
    assertEquals(0.14 * GRAMS_PER_OUNCE, samples.last().flowGps, 1e-9)
  }

  @Test
  fun `invalid samples are kept as gaps and excluded from the metrics`() {
    val scale = FakeScale()
    scale.simplePour(3_000)
    repeat(3) { scale.sample(flowGps = 50.0, outOfRange = true) }
    scale.sample(flowGps = 4.0, netOverrideG = -5.0)
    scale.pour(4.0, 3_000)
    scale.finish()

    val invalid = scale.state.samples.filter { !it.valid }
    assertEquals(4, invalid.size)
    assertTrue(invalid.all { it.stability == null })
    assertEquals(4.0, scale.finished.summary.maxFlowGps, 0.0)
    assertEquals(1, scale.finished.summary.pours.size)
  }

  @Test
  fun `small negative noise after a tare is still valid`() {
    val scale = FakeScale()
    scale.simplePour(2_000)
    scale.sample(flowGps = 0.0, netOverrideG = -0.5)
    assertTrue(scale.state.samples.last().valid)
  }

  // --- Efectos ---

  @Test
  fun `start timer is emitted once per session`() {
    val scale = FakeScale()
    scale.simplePour(10_000)
    assertEquals(1, scale.startTimerCount)

    scale.finish()
    scale.tare()
    scale.timer = TimerStatus.RESET
    scale.idle(500)
    scale.pour(4.0, 3_000)
    assertEquals(2, scale.startTimerCount)
  }

  @Test
  fun `start timer is not emitted when the timer is already running`() {
    val scale = FakeScale()
    scale.timer = TimerStatus.RUNNING
    scale.simplePour(3_000)
    assertEquals(0, scale.startTimerCount)
    scale.assertActive(pouring = true)
  }

  // --- Dosis y publicación ---

  @Test
  fun `the dose set before finishing gives the final ratio`() {
    val scale = FakeScale()
    scale.session.setDoseGrams(2.0)
    scale.simplePour(3_000)
    scale.finish()
    assertEquals(scale.finished.summary.totalWaterG / 2.0, scale.finished.summary.finalRatio!!, 1e-9)
  }

  @Test
  fun `the dose set after finishing does not change the summary`() {
    val scale = FakeScale()
    scale.simplePour(3_000)
    scale.finish()
    scale.session.setDoseGrams(15.0)
    assertNull(scale.finished.summary.finalRatio)
  }

  @Test
  fun `the state instance is reused while nothing changes`() {
    val scale = FakeScale()
    val initial = scale.state
    scale.idle(1_000)
    assertSame(initial, scale.state)

    scale.simplePour(2_000)
    scale.finish()
    val finished = scale.state
    scale.session.setDoseGrams(10.0)
    scale.session.onTick(scale.nowMs, 60_000)
    scale.timerEvent(TimerStatus.PAUSED)
    assertSame(finished, scale.state)
    assertNotNull(scale.finished)
  }

  // --- Fin de sesión y temporizador (SPEC-002 §3.5) ---

  private fun FakeScale.activePour() {
    simplePour(3_000)
    assertActive(pouring = true)
  }

  @Test
  fun `finished is emitted exactly once with each of the six reasons`() {
    val cases: List<Pair<FinishReason, (FakeScale) -> Unit>> = listOf(
      FinishReason.INACTIVITY to { s -> s.advance(61_000); s.tick(60_000) },
      FinishReason.TIMER_PAUSED to { s -> s.timerEvent(TimerStatus.PAUSED) },
      FinishReason.TIMER_RESET to { s -> s.timerEvent(TimerStatus.RESET) },
      FinishReason.MANUAL to { s -> s.finish() },
      FinishReason.DISCONNECTED to { s -> s.disconnect() },
      FinishReason.MAX_DURATION to { s -> s.advance(1_000_000); s.tick(100_000_000) },
    )
    for ((reason, trigger) in cases) {
      val scale = FakeScale()
      scale.activePour()
      trigger(scale)
      // Eventos posteriores no vuelven a emitir `Finished`.
      scale.finish()
      scale.tick()
      scale.disconnect()
      scale.timerEvent(TimerStatus.PAUSED)

      val brew = scale.finishedBrews.single()
      assertEquals(reason.name, reason, brew.summary.reason)
      assertEquals(reason.name, scale.finished.summary, brew.summary)
    }
  }

  @Test
  fun `finished carries the trimmed samples, t0 and the dose`() {
    val scale = FakeScale(startMs = 10_000)
    scale.session.setDoseGrams(20.0)
    scale.idle(500)
    scale.pour(4.0, 3_000)
    scale.advance(30_000)
    scale.sample(0.0)
    val t0 = 10_000 + 500 + FakeScale.STEP_MS
    scale.finish()

    val brew = scale.finishedBrews.single()
    assertEquals(t0, brew.t0MonoMs)
    assertEquals(20.0, brew.doseG!!, 1e-9)
    assertEquals(scale.state.samples, brew.samples)
    assertTrue(brew.samples.last().tMs <= brew.summary.totalTimeMs + BrewConfig().pourGapMs)
  }

  @Test
  fun `pause timer is sent with inactivity, manual and max duration when the timer is running`() {
    val cases: List<(FakeScale) -> Unit> = listOf(
      { s -> s.advance(61_000); s.tick(60_000) },
      { s -> s.finish() },
      { s -> s.advance(1_000_000); s.tick(100_000_000) },
    )
    for (trigger in cases) {
      val scale = FakeScale()
      scale.activePour()
      assertEquals(TimerStatus.RUNNING, scale.timer)
      trigger(scale)
      assertEquals(1, scale.pauseTimerCount)
      assertEquals(TimerStatus.PAUSED, scale.timer)
      // PauseTimer va antes de Finished.
      assertEquals(listOf(BrewEffect.PauseTimer), scale.effects.filter { it == BrewEffect.PauseTimer })
      assertTrue(scale.effects.indexOf(BrewEffect.PauseTimer) < scale.effects.indexOfFirst { it is BrewEffect.Finished })
    }
  }

  @Test
  fun `pause timer is not sent when the timer was paused, reset or the scale disconnected`() {
    for (trigger in listOf<(FakeScale) -> Unit>(
      { s -> s.timerEvent(TimerStatus.PAUSED) },
      { s -> s.timerEvent(TimerStatus.RESET) },
      { s -> s.disconnect() },
    )) {
      val scale = FakeScale()
      scale.activePour()
      trigger(scale)
      assertEquals(0, scale.pauseTimerCount)
    }
  }

  @Test
  fun `pause timer is not sent at the end when the timer is not running`() {
    val scale = FakeScale()
    scale.timer = TimerStatus.RUNNING
    scale.simplePour(3_000) // la DOT lo arrancó sola: no hay StartTimer
    scale.timerEvent(TimerStatus.PAUSED) // el usuario lo pausa y la sesión termina...
    assertEquals(0, scale.pauseTimerCount)

    val other = FakeScale()
    other.activePour()
    other.timer = TimerStatus.PAUSED // el último estado conocido ya no es RUNNING
    other.sample(4.0)
    other.finish()
    assertEquals(0, other.pauseTimerCount)
  }

  @Test
  fun `a tare that rearms a finished session sends reset timer once`() {
    val scale = FakeScale()
    scale.activePour()
    scale.finish() // PauseTimer: el reloj queda en PAUSED
    assertEquals(0, scale.resetTimerCount)

    scale.tare()
    assertEquals(1, scale.resetTimerCount)
    assertEquals(TimerStatus.RESET, scale.timer)
    assertTrue(scale.finished.rearmed)

    scale.tare() // el reloj ya está en RESET: no se repite
    assertEquals(1, scale.resetTimerCount)
  }

  @Test
  fun `a timer reset that rearms sends nothing`() {
    val scale = FakeScale()
    scale.activePour()
    scale.finish()
    scale.clearEffects()
    scale.timerEvent(TimerStatus.RESET)
    assertTrue(scale.effects.isEmpty())
    assertTrue(scale.finished.rearmed)
  }

  @Test
  fun `the next pour after a rearming tare sends start timer`() {
    val scale = FakeScale()
    scale.activePour()
    scale.finish()
    scale.tare()
    scale.idle(500)
    scale.pour(4.0, 3_000)
    assertEquals(2, scale.startTimerCount)
    assertEquals(1, scale.resetTimerCount)
    assertEquals(1, scale.pauseTimerCount)
  }

  @Test
  fun `a pour with the timer paused sends reset timer and then start timer`() {
    val scale = FakeScale()
    scale.timer = TimerStatus.PAUSED // p. ej. el reloj quedó en 0:42 de un uso anterior
    scale.simplePour(3_000)
    assertEquals(listOf(BrewEffect.ResetTimer, BrewEffect.StartTimer), scale.effects)
    // El RESET que responde la báscula al `resetTimer` no termina la sesión recién iniciada.
    scale.assertActive(pouring = true)
    assertEquals(TimerStatus.RUNNING, scale.timer)
  }

  @Test
  fun `a user reset after the start still ends the session`() {
    val scale = FakeScale()
    scale.timer = TimerStatus.PAUSED
    scale.simplePour(3_000)
    scale.timerEvent(TimerStatus.RESET)
    assertEquals(FinishReason.TIMER_RESET, scale.finished.summary.reason)
  }

  @Test
  fun `a pour with the timer running sends no timer effects`() {
    val scale = FakeScale()
    scale.timer = TimerStatus.RUNNING
    scale.activePour()
    assertTrue(scale.effects.isEmpty())
  }

  // --- reset, discard y startNow (D23) ---

  @Test
  fun `startNow goes Active with t0 now and the last valid weight as baseline`() {
    val scale = FakeScale()
    scale.sample(0.0, netOverrideG = 14.8)
    val effects = scale.session.startNow(scale.nowMs)

    assertEquals(listOf(BrewEffect.StartTimer), effects)
    scale.assertActive(pouring = false)
    assertEquals(scale.nowMs, scale.state.t0MonoMs)
    // El agua cuenta desde el peso que había: añadir 10 g da 10 g de agua.
    scale.sample(0.0, netOverrideG = 24.8)
    assertEquals(10.0, scale.state.samples.last().waterG, 1e-9)
  }

  @Test
  fun `startNow from a paused timer resets and then starts it`() {
    val scale = FakeScale()
    scale.timer = TimerStatus.PAUSED
    scale.idle(200)

    val effects = scale.session.startNow(scale.nowMs)

    assertEquals(listOf(BrewEffect.ResetTimer, BrewEffect.StartTimer), effects)
  }

  @Test
  fun `startNow does nothing when a session is already running`() {
    val scale = FakeScale()
    scale.simplePour()
    scale.assertActive(pouring = true)

    assertTrue(scale.session.startNow(scale.nowMs).isEmpty())
  }

  @Test
  fun `discard while Active emits no Finished, pauses a running timer and leaves Armed`() {
    val scale = FakeScale()
    scale.simplePour()
    scale.assertActive(pouring = true)
    scale.clearEffects()

    val effects = scale.session.discard(scale.nowMs)

    assertEquals(listOf(BrewEffect.PauseTimer), effects)
    assertTrue(effects.none { it is BrewEffect.Finished })
    assertEquals(BrewPhase.Armed, scale.phase)
    assertTrue(scale.state.samples.isEmpty())
    assertEquals(null, scale.state.t0MonoMs)
  }

  @Test
  fun `discard with the timer not running pauses nothing`() {
    val scale = FakeScale()
    scale.simplePour()
    scale.timer = TimerStatus.PAUSED
    scale.session.onTimer(TimerStatus.PAUSED, scale.nowMs) // termina la sesión por pausa
    scale.clearEffects()

    // Ya `Finished`: descartar solo limpia.
    assertTrue(scale.session.discard(scale.nowMs).isEmpty())
    assertEquals(BrewPhase.Armed, scale.phase)
  }

  @Test
  fun `after a discard a new pour starts another session`() {
    val scale = FakeScale()
    scale.simplePour()
    scale.session.discard(scale.nowMs)
    scale.timer = TimerStatus.RESET

    scale.simplePour()

    scale.assertActive(pouring = true)
  }

  @Test
  fun `reset from Finished returns to Armed without rearming flags`() {
    val scale = FakeScale()
    scale.simplePour()
    scale.session.finish(scale.nowMs)
    assertTrue(scale.phase is BrewPhase.Finished)

    scale.session.reset()

    assertEquals(BrewPhase.Armed, scale.phase)
    assertTrue(scale.state.samples.isEmpty())
  }

  // --- Levantamiento del gotero (SPEC-014) ---

  /** Tara con la jarra, gotero de 100 g y café de [doseG] (lectura 100 + dosis) y la sesión armada con ambos. */
  private fun dripperScale(
    events: MutableList<LiftEvent>? = null,
    doseG: Double? = 15.0,
    secondTare: Boolean = false,
  ): FakeScale {
    val scale = FakeScale(onLift = { events?.add(it) })
    scale.idle(500)
    scale.tare()
    scale.grossG += 100.0 + (doseG ?: 0.0)
    scale.idle(1_000)
    scale.setDripper(100.0, doseG)
    if (secondTare) {
      scale.tare()
      scale.idle(500)
    }
    return scale
  }

  /** Vierte [grams] a 5 g/s y espera el drawdown quieto. */
  private fun FakeScale.pourAndDrain(grams: Int = 250, drainMs: Int = 3_000) {
    pour(5.0, grams * 200)
    idle(drainMs)
  }

  private fun List<LiftEvent>.outcomes() = map { it.outcome }.filter { it != LiftOutcome.REFERENCE }

  @Test
  fun `with the dripper a drop of 70 percent held 2 s ends the brew as dripper lifted`() {
    val scale = dripperScale()
    scale.pourAndDrain()
    val beforeMs = scale.nowMs
    scale.lift(145.0)
    scale.idle(2_100)

    val summary = scale.finished.summary
    assertEquals(FinishReason.DRIPPER_LIFTED, summary.reason)
    assertEquals(220.0, summary.beverageG!!, 0.0)
    // El tiempo total es el instante de la primera lectura tras la caída.
    assertEquals(beforeMs + FakeScale.STEP_MS - scale.state.t0MonoMs!!, summary.totalTimeMs)
    assertFalse(summary.interrupted)
    assertEquals(250.0, summary.totalWaterG, 0.1)
    assertEquals(1, scale.finishedBrews.size)
  }

  @Test
  fun `the curve has no samples from the lift on and the water is the one before it`() {
    val scale = dripperScale()
    scale.pourAndDrain()
    scale.lift(145.0)
    scale.idle(2_100)

    val brew = scale.finishedBrews.single()
    assertTrue(brew.samples.all { it.tMs < brew.summary.totalTimeMs })
    assertTrue(brew.samples.all { it.valid })
    assertEquals(250.0, brew.samples.last().waterG, 0.1)
    assertEquals(1, brew.summary.pours.size)
  }

  @Test
  fun `the brew ends within liftStableMs plus one reading of the drop`() {
    val scale = dripperScale()
    scale.pourAndDrain()
    scale.lift(145.0)
    scale.idle(2_000)
    scale.assertActive(pouring = false)
    scale.idle(100)
    assertEquals(FinishReason.DRIPPER_LIFTED, scale.finished.summary.reason)
  }

  @Test
  fun `lifting the dripper for a few seconds during the bloom does not end the brew`() {
    val events = mutableListOf<LiftEvent>()
    val scale = dripperScale(events)
    scale.session.setTargetWater(250.0)
    scale.pourAndDrain(grams = 45) // lectura 160
    scale.lift(155.0) // gotero, café y 40 g de agua retenida: la jarra marca 5 g
    scale.idle(5_000)
    scale.assertActive(pouring = false)
    // El gotero vuelve de golpe; la muestra del salto suma los 3 g restantes.
    scale.grossG += 152.0
    scale.sample(30.0)
    scale.idle(3_000)
    scale.pourAndDrain(grams = 205)
    scale.lift(145.0)
    scale.idle(2_100)

    val summary = scale.finished.summary
    assertEquals(FinishReason.DRIPPER_LIFTED, summary.reason)
    assertEquals(220.0, summary.beverageG!!, 0.0)
    assertEquals(250.0, summary.totalWaterG, 0.1)
    assertEquals(listOf(LiftOutcome.CANDIDATE, LiftOutcome.RETURNED, LiftOutcome.CANDIDATE, LiftOutcome.CONFIRMED), events.outcomes())
  }

  @Test
  fun `a lift far from the target water needs 20 stable seconds`() {
    val scale = dripperScale()
    scale.session.setTargetWater(250.0)
    scale.pourAndDrain(grams = 150) // el 60 % del objetivo
    scale.lift(145.0)
    scale.idle(19_900)
    scale.assertActive(pouring = false)
    scale.idle(200)

    val summary = scale.finished.summary
    assertEquals(FinishReason.DRIPPER_LIFTED, summary.reason)
    assertEquals(120.0, summary.beverageG!!, 0.0)
  }

  @Test
  fun `a lift from 80 percent of the target water is confirmed in 2 s`() {
    val scale = dripperScale()
    scale.session.setTargetWater(250.0)
    scale.pourAndDrain(grams = 200)
    scale.lift(145.0)
    scale.idle(2_100)

    assertEquals(FinishReason.DRIPPER_LIFTED, scale.finished.summary.reason)
    assertEquals(170.0, scale.finished.summary.beverageG!!, 0.0)
  }

  @Test
  fun `a drop under 70 percent of dripper and dose is not a lift`() {
    val events = mutableListOf<LiftEvent>()
    val scale = dripperScale(events)
    scale.pourAndDrain()
    scale.lift(75.0) // el 70 % de 115 g son 80,5 g
    scale.idle(5_000)

    scale.assertActive(pouring = false)
    assertTrue(events.outcomes().isEmpty())
  }

  @Test
  fun `without a dose the threshold uses only the dripper`() {
    val events = mutableListOf<LiftEvent>()
    val scale = dripperScale(events, doseG = null)
    scale.pourAndDrain()
    scale.lift(130.0)
    scale.idle(2_100)

    assertEquals(220.0, scale.finished.summary.beverageG!!, 0.0)
    val candidate = events.single { it.outcome == LiftOutcome.CANDIDATE }
    assertEquals(70.0, candidate.thresholdG, 1e-9)
  }

  @Test
  fun `a dripper put back before 2 s cancels the lift and opens no pour`() {
    val events = mutableListOf<LiftEvent>()
    val scale = dripperScale(events)
    scale.pourAndDrain()
    scale.lift(145.0)
    scale.idle(1_000)
    // El gotero vuelve de golpe: la báscula manda un flujo alto en ese salto.
    scale.grossG += 142.0
    scale.sample(30.0)
    scale.idle(3_000)

    scale.assertActive(pouring = false)
    assertEquals(listOf(LiftOutcome.CANDIDATE, LiftOutcome.RETURNED), events.outcomes())
    scale.finish()
    val summary = scale.finished.summary
    assertEquals(FinishReason.MANUAL, summary.reason)
    assertNull(summary.beverageG)
    assertEquals(1, summary.pours.size)
  }

  @Test
  fun `a drop whose reading is above the poured water is discarded and the brew goes on`() {
    val events = mutableListOf<LiftEvent>()
    val scale = dripperScale(events)
    scale.pourAndDrain(grams = 50)
    scale.lift(98.0) // la lectura queda en 67 g con solo 50 g vertidos
    scale.idle(2_100)

    scale.assertActive(pouring = false)
    assertEquals(listOf(LiftOutcome.CANDIDATE, LiftOutcome.INVALID), events.outcomes())
    assertEquals(67.0, events.last { it.outcome == LiftOutcome.INVALID }.beverageG!!, 0.0)
    assertEquals(0, scale.finishedBrews.size)
  }

  @Test
  fun `lifting jug and dripper together gives invalid readings and no lift`() {
    val events = mutableListOf<LiftEvent>()
    val scale = dripperScale(events)
    scale.pourAndDrain()
    scale.lift(415.0) // la jarra también: la lectura queda en -50 g
    scale.idle(3_000)
    scale.assertActive(pouring = false)
    scale.grossG += 415.0
    scale.idle(1_000)

    // Las lecturas negativas no son válidas: no abren una caída, y al volver el peso la sesión sigue como antes.
    scale.assertActive(pouring = false)
    assertTrue(events.outcomes().isEmpty())
    scale.finish()
    assertNull(scale.finished.summary.beverageG)
  }

  @Test
  fun `out of range readings after the drop restart the stable window`() {
    val scale = dripperScale()
    scale.pourAndDrain()
    scale.lift(145.0)
    scale.idle(1_000)
    scale.sample(0.0, outOfRange = true)
    scale.idle(1_900)
    scale.assertActive(pouring = false)
    scale.idle(300)

    assertEquals(FinishReason.DRIPPER_LIFTED, scale.finished.summary.reason)
    assertEquals(220.0, scale.finished.summary.beverageG!!, 0.0)
  }

  @Test
  fun `a tare while armed adds the reading before it to the beverage`() {
    val scale = dripperScale(secondTare = true) // se taró con 115 g encima
    scale.pourAndDrain()
    scale.lift(145.0) // la lectura baja de 250 a 105
    scale.idle(2_100)

    assertEquals(220.0, scale.finished.summary.beverageG!!, 0.0)
    assertEquals(250.0, scale.finished.summary.totalWaterG, 0.1)
  }

  @Test
  fun `with a heavy dripper tared on, the negative reading after the lift is still a lift`() {
    val scale = FakeScale()
    scale.idle(500)
    scale.tare()
    scale.grossG += 312.0 + 15.0 // gotero de cerámica y café
    scale.idle(1_000)
    scale.setDripper(312.0, 15.0)
    scale.tare() // se taró con 327 g encima
    scale.idle(500)
    scale.pourAndDrain()
    scale.lift(357.0) // la lectura baja de 250 a -107
    scale.idle(2_100)

    val summary = scale.finished.summary
    assertEquals(FinishReason.DRIPPER_LIFTED, summary.reason)
    assertEquals(220.0, summary.beverageG!!, 0.0)
  }

  @Test
  fun `with a second tare, lifting jug and dripper together is still not a lift`() {
    val events = mutableListOf<LiftEvent>()
    val scale = dripperScale(events, secondTare = true) // se taró con 115 g encima
    scale.pourAndDrain()
    scale.lift(415.0) // la jarra también: respecto a la jarra, -50 g
    scale.idle(3_000)

    scale.assertActive(pouring = false)
    assertTrue(events.outcomes().isEmpty())
  }

  @Test
  fun `a tare during the pour adds the reading before it to the beverage`() {
    val scale = dripperScale()
    scale.pour(5.0, 20_000) // 100 g vertidos, lectura 215
    scale.tare()
    scale.pour(5.0, 30_000) // 150 g más
    scale.idle(3_000)
    scale.lift(145.0) // la lectura baja de 150 a 5
    scale.idle(2_100)

    val summary = scale.finished.summary
    assertEquals(FinishReason.DRIPPER_LIFTED, summary.reason)
    assertEquals(220.0, summary.beverageG!!, 0.0)
    assertEquals(250.0, summary.totalWaterG, 0.1)
  }

  @Test
  fun `two tares add up their offsets`() {
    val scale = dripperScale(secondTare = true) // 115 g
    scale.pour(5.0, 20_000) // 100 g, lectura 100
    scale.tare() // 100 g más
    scale.pour(5.0, 30_000)
    scale.idle(3_000)
    scale.lift(145.0)
    scale.idle(2_100)

    assertEquals(220.0, scale.finished.summary.beverageG!!, 0.0)
  }

  @Test
  fun `a tare during the brew is not a lift`() {
    val events = mutableListOf<LiftEvent>()
    val scale = dripperScale(events)
    scale.pourAndDrain()
    scale.tare()
    scale.idle(5_000)

    scale.assertActive(pouring = false)
    assertTrue(events.outcomes().isEmpty())
  }

  @Test
  fun `with a second tare and no dose the beverage is still the reading plus the offset`() {
    val scale = dripperScale(doseG = null, secondTare = true) // se taró con el gotero (100 g) encima
    scale.pourAndDrain()
    scale.lift(130.0) // la lectura baja de 250 a 120
    scale.idle(2_100)

    assertEquals(220.0, scale.finished.summary.beverageG!!, 0.0)
  }

  @Test
  fun `a tare without a valid reading before it ends the brew without beverage`() {
    val scale = FakeScale()
    scale.setDripper(100.0, 15.0)
    scale.tare() // aún no había una lectura válida
    scale.idle(500)
    scale.pourAndDrain()
    scale.lift(130.0)
    scale.idle(2_100)

    val summary = scale.finished.summary
    assertEquals(FinishReason.DRIPPER_LIFTED, summary.reason)
    assertNull(summary.beverageG)
  }

  @Test
  fun `the drop threshold ignores the tare offset`() {
    fun outcomes(drop: Double): List<LiftOutcome> {
      val events = mutableListOf<LiftEvent>()
      val scale = dripperScale(events, secondTare = true)
      scale.pourAndDrain()
      scale.lift(drop)
      scale.idle(500)
      return events.outcomes()
    }
    assertTrue(outcomes(75.0).isEmpty())
    assertEquals(listOf(LiftOutcome.CANDIDATE), outcomes(85.0))
  }

  @Test
  fun `with the dripper the brew does not end by inactivity`() {
    val scale = dripperScale()
    scale.pourAndDrain()
    scale.idle(120_000)
    scale.tick(autoFinishMs = 60_000)

    scale.assertActive(pouring = false)
    assertEquals(0, scale.finishedBrews.size)
  }

  @Test
  fun `with the dripper a long inactivity ends a brew whose lift was missed`() {
    val scale = dripperScale()
    scale.pourAndDrain()
    val lastPourMs = scale.nowMs - 3_000 - scale.state.t0MonoMs!!
    scale.idle(296_000)
    scale.tick(autoFinishMs = 60_000)
    scale.assertActive(pouring = false)
    scale.idle(1_100)
    scale.tick(autoFinishMs = 60_000)

    val summary = scale.finished.summary
    assertEquals(FinishReason.INACTIVITY, summary.reason)
    assertEquals(lastPourMs.toDouble(), summary.totalTimeMs.toDouble(), 100.0)
    assertNull(summary.beverageG)
  }

  @Test
  fun `a lift right after the last pour is measured from the recent peak`() {
    val events = mutableListOf<LiftEvent>()
    val scale = dripperScale(events)
    scale.pour(5.0, 50_000) // lectura 365; la referencia estable sigue en 115
    scale.idle(1_000)
    scale.lift(145.0)
    scale.idle(2_100)

    val summary = scale.finished.summary
    assertEquals(FinishReason.DRIPPER_LIFTED, summary.reason)
    assertEquals(220.0, summary.beverageG!!, 0.0)
    assertEquals(365.0, events.first { it.outcome == LiftOutcome.CANDIDATE }.referenceG!!, 0.1)
  }

  @Test
  fun `without the dripper inactivity ends the brew as before`() {
    val scale = FakeScale()
    scale.grossG = 0.0
    scale.simplePour()
    scale.idle(65_000)
    scale.tick(autoFinishMs = 60_000)

    assertEquals(FinishReason.INACTIVITY, scale.finished.summary.reason)
    assertNull(scale.finished.summary.beverageG)
  }

  @Test
  fun `max duration still ends a brew with the dripper`() {
    val scale = dripperScale()
    scale.pourAndDrain()
    scale.idle(900_000)

    val summary = scale.finished.summary
    assertEquals(FinishReason.MAX_DURATION, summary.reason)
    assertNull(summary.beverageG)
  }

  @Test
  fun `no lift is detected while armed`() {
    val events = mutableListOf<LiftEvent>()
    val scale = dripperScale(events)
    scale.lift(100.0)
    scale.idle(5_000)

    assertEquals(BrewPhase.Armed, scale.phase)
    assertTrue(events.isEmpty())
  }

  @Test
  fun `a dripper lifted brew pauses the running timer`() {
    val scale = dripperScale()
    scale.pourAndDrain()
    assertEquals(TimerStatus.RUNNING, scale.timer)
    scale.lift(145.0)
    scale.idle(2_100)

    assertEquals(1, scale.pauseTimerCount)
    assertEquals(TimerStatus.PAUSED, scale.timer)
  }

  @Test
  fun `reset and setDripper forget the tare offset`() {
    // setDripper vuelve a poner el desplazamiento en cero: la bebida es solo la lectura.
    val scale = dripperScale(secondTare = true)
    scale.session.setDripper(100.0)
    scale.pourAndDrain()
    scale.lift(145.0)
    scale.idle(2_100)
    assertEquals(105.0, scale.finished.summary.beverageG!!, 0.0)

    // reset() borra el gotero: ya no hay detección y la inactividad vuelve a acabar la sesión.
    val other = dripperScale()
    other.session.reset()
    other.simplePour()
    other.pourAndDrain()
    other.lift(145.0)
    other.idle(70_000)
    other.tick(autoFinishMs = 60_000)
    assertEquals(FinishReason.INACTIVITY, other.finished.summary.reason)
    assertNull(other.finished.summary.beverageG)
  }

  @Test
  fun `the lift reports candidate, returned, invalid and confirmed events`() {
    val events = mutableListOf<LiftEvent>()
    val scale = dripperScale(events)
    scale.pourAndDrain()
    assertTrue(events.any { it.outcome == LiftOutcome.REFERENCE && Math.abs(it.referenceG!! - 365.0) < 0.1 })
    scale.lift(145.0)
    scale.idle(2_100)

    assertEquals(listOf(LiftOutcome.CANDIDATE, LiftOutcome.CONFIRMED), events.outcomes())
    val candidate = events.first { it.outcome == LiftOutcome.CANDIDATE }
    assertEquals(365.0, candidate.referenceG!!, 0.1)
    assertEquals(220.0, candidate.readingG, 0.1)
    assertEquals(80.5, candidate.thresholdG, 1e-9)
    val confirmed = events.last()
    assertEquals(220.0, confirmed.beverageG!!, 0.0)
    assertEquals(250.0, confirmed.waterBeforeG!!, 0.1)
  }
}
