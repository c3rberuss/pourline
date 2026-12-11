package dev.josueamaya.pourline.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrepFlowTest {

  private var flow = PrepFlow(objectiveDoseG = 15.0)
  private var now = 0L

  /** Alimenta lecturas de [grams] cada 100 ms durante [ms] y devuelve los efectos emitidos. */
  private fun hold(grams: Double, ms: Long, valid: Boolean = true, noise: Double = 0.0): List<PrepEffect> {
    val effects = mutableListOf<PrepEffect>()
    var i = 0
    var elapsed = 0L
    while (elapsed < ms) {
      now += 100
      elapsed += 100
      val jitter = if (i++ % 2 == 0) noise else -noise
      effects += flow.onWeight(grams + jitter, valid, now)
    }
    return effects
  }

  private fun step() = flow.state.step

  private fun toDoseStep() {
    flow.start(knownDoseG = null)
    flow.onTared(now)
    assertEquals(PrepStep.DOSE, step())
  }

  private fun toTareForPour(dose: Double = 15.0) {
    toDoseStep()
    hold(dose, 2_500)
    assertEquals(PrepStep.TARE_FOR_POUR, step())
  }

  // --- Paso 1: tara ---

  @Test
  fun `it starts at the tare step`() {
    flow.start(knownDoseG = null)
    assertEquals(PrepStep.TARE, step())
    assertNull(flow.state.doseG)
    assertFalse(flow.state.waitingTare)
  }

  @Test
  fun `a tare frame confirms the tare`() {
    flow.start(null)
    assertTrue(flow.onTared(now).isEmpty())
    assertEquals(PrepStep.DOSE, step())
  }

  @Test
  fun `tare in the app sends the tare and waits for its confirmation`() {
    flow.start(null)
    assertEquals(listOf(PrepEffect.SendTare), flow.tare(now))
    assertTrue(flow.state.waitingTare)
    assertEquals(PrepStep.TARE, step())
  }

  @Test
  fun `after tare in the app the weight at zero for a second confirms it`() {
    flow.start(null)
    hold(80.0, 300)
    flow.tare(now)
    hold(0.0, 700)
    assertEquals(PrepStep.TARE, step()) // aún no ha pasado 1 s en cero
    hold(0.0, 500)
    assertEquals(PrepStep.DOSE, step())
    assertFalse(flow.state.waitingTare)
  }

  @Test
  fun `after tare in the app a weight that never reaches zero does not confirm`() {
    flow.start(null)
    hold(80.0, 300)
    flow.tare(now)
    hold(80.0, 6_000)
    assertEquals(PrepStep.TARE, step())
    assertFalse(flow.state.waitingTare) // el plazo de 5 s caducó
  }

  @Test
  fun `the physical tare button is detected as a drop from at least 1 g to a stable zero`() {
    flow.start(null)
    hold(120.0, 500)
    hold(0.0, 500)
    assertEquals(PrepStep.TARE, step())
    hold(0.0, 700)
    assertEquals(PrepStep.DOSE, step())
  }

  @Test
  fun `a weight that stays at zero without a transition or a tare does not confirm`() {
    flow.start(null)
    hold(0.0, 10_000)
    assertEquals(PrepStep.TARE, step())
  }

  @Test
  fun `a zero below 1 g before is not a transition`() {
    flow.start(null)
    hold(0.5, 500)
    hold(0.0, 3_000)
    assertEquals(PrepStep.TARE, step())
  }

  @Test
  fun `skip moves from the first tare to the dose`() {
    flow.start(null)
    flow.skip()
    assertEquals(PrepStep.DOSE, step())
  }

  @Test
  fun `a tare frame outside the tare steps is ignored`() {
    toDoseStep()
    assertTrue(flow.onTared(now).isEmpty())
    assertEquals(PrepStep.DOSE, step())
  }

  // --- Paso 2: dosis ---

  @Test
  fun `a stable dose is captured after two seconds and not before`() {
    toDoseStep()
    val early = hold(15.0, 1_800)
    assertTrue(early.isEmpty())
    assertEquals(PrepStep.DOSE, step())
    assertTrue(flow.state.stableProgress in 0.8f..1f)

    val effects = hold(15.0, 400)
    assertEquals(listOf(PrepEffect.SetDose(15.0)), effects)
    assertEquals(PrepStep.TARE_FOR_POUR, step())
    assertEquals(15.0, flow.state.doseG!!, 1e-9)
  }

  @Test
  fun `the dose is the mean of the window rounded to a tenth`() {
    toDoseStep()
    val effects = hold(15.04, 2_500)
    assertEquals(listOf(PrepEffect.SetDose(15.0)), effects)
    assertEquals(PrepStep.TARE_FOR_POUR, step())
  }

  @Test
  fun `the first spoonful under half of the target dose is not captured`() {
    toDoseStep()
    val effects = hold(5.0, 6_000)
    assertTrue(effects.isEmpty())
    assertEquals(PrepStep.DOSE, step())
    assertEquals(0f, flow.state.stableProgress)
  }

  @Test
  fun `noise of 0,05 g does not break the stability`() {
    toDoseStep()
    val effects = hold(15.0, 2_500, noise = 0.05)
    assertEquals(listOf(PrepEffect.SetDose(15.0)), effects)
  }

  @Test
  fun `a weight that keeps changing never stabilizes`() {
    toDoseStep()
    var grams = 8.0
    repeat(80) {
      now += 100
      grams += 0.4 // 4 g/s: no hay 2 s dentro de 0,3 g
      assertTrue(flow.onWeight(grams, valid = true, now).isEmpty())
    }
    assertEquals(PrepStep.DOSE, step())
  }

  @Test
  fun `an invalid reading restarts the window`() {
    toDoseStep()
    hold(15.0, 1_500)
    hold(15.0, 100, valid = false)
    assertEquals(0f, flow.state.stableProgress)
    val effects = hold(15.0, 1_500)
    assertTrue(effects.isEmpty())
    assertEquals(PrepStep.DOSE, step())
  }

  @Test
  fun `capture now takes the current weight without waiting`() {
    toDoseStep()
    assertEquals(listOf(PrepEffect.SetDose(12.3)), flow.captureNow(12.34))
    assertEquals(PrepStep.TARE_FOR_POUR, step())
    assertEquals(12.3, flow.state.doseG!!, 1e-9)
  }

  @Test
  fun `capture now with no weight does nothing`() {
    toDoseStep()
    assertTrue(flow.captureNow(0.0).isEmpty())
    assertEquals(PrepStep.DOSE, step())
  }

  @Test
  fun `skipping the dose goes on without a dose`() {
    toDoseStep()
    assertTrue(flow.skipDose().isEmpty())
    assertEquals(PrepStep.TARE_FOR_POUR, step())
    assertNull(flow.state.doseG)
    assertTrue(flow.state.doseSkipped)
  }

  @Test
  fun `a known dose makes the dose step a given`() {
    flow.start(knownDoseG = 18.0)
    flow.onTared(now)
    assertEquals(PrepStep.TARE_FOR_POUR, step())
    assertEquals(18.0, flow.state.doseG!!, 1e-9)
  }

  @Test
  fun `a dose from weighed beans asks for the ground coffee until it is on the scale`() {
    flow.start(knownDoseG = 15.0, fromBeans = true)
    assertTrue(flow.state.beansDose)
    flow.onTared(now)
    assertEquals(PrepStep.TARE_FOR_POUR, step())
    assertTrue(flow.state.beansDose)

    // Al moler se pierde algo: el café molido sustituye a los granos.
    val effects = hold(14.6, 2_500)
    assertEquals(listOf(PrepEffect.SetDose(14.6)), effects)
    assertFalse(flow.state.beansDose)
  }

  @Test
  fun `ground coffee that weighs the same as the beans keeps the dose and ends the beans hint`() {
    flow.start(knownDoseG = 15.0, fromBeans = true)
    flow.onTared(now)
    val effects = hold(15.1, 2_500)
    assertTrue(effects.isEmpty())
    assertEquals(15.0, flow.state.doseG!!, 1e-9)
    assertFalse(flow.state.beansDose)
  }

  @Test
  fun `a known dose that is not from beans has no beans hint`() {
    flow.start(knownDoseG = 15.0)
    assertFalse(flow.state.beansDose)
    flow.start(knownDoseG = null, fromBeans = true)
    assertFalse(flow.state.beansDose)
  }

  // --- Paso 3: tara para verter ---

  @Test
  fun `a stable weight different from the dose replaces it before the second tare`() {
    toTareForPour(dose = 12.0)
    val effects = hold(15.5, 2_500)
    assertEquals(listOf(PrepEffect.SetDose(15.5)), effects)
    assertEquals(15.5, flow.state.doseG!!, 1e-9)
    assertEquals(PrepStep.TARE_FOR_POUR, step())
  }

  @Test
  fun `a stable weight within 0,3 g of the dose does not replace it`() {
    toTareForPour(dose = 15.0)
    val effects = hold(15.2, 3_000)
    assertTrue(effects.isEmpty())
    assertEquals(15.0, flow.state.doseG!!, 1e-9)
  }

  @Test
  fun `a weight over 150 percent of the target is water and is never captured as coffee`() {
    toTareForPour(dose = 15.0)
    val effects = hold(30.0, 3_000)
    assertTrue(effects.isEmpty())
    assertEquals(15.0, flow.state.doseG!!, 1e-9)
  }

  @Test
  fun `there is no recapture when the dose was skipped`() {
    toDoseStep()
    flow.skipDose()
    val effects = hold(15.0, 3_000)
    assertTrue(effects.isEmpty())
    assertNull(flow.state.doseG)
  }

  @Test
  fun `no recapture while the tare is in flight`() {
    toTareForPour(dose = 12.0)
    flow.tare(now)
    val effects = hold(15.5, 1_500)
    assertTrue(effects.isEmpty())
    assertEquals(12.0, flow.state.doseG!!, 1e-9)
  }

  @Test
  fun `the second tare by frame reaches the pour step and arms`() {
    toTareForPour()
    assertEquals(listOf(PrepEffect.Arm), flow.onTared(now))
    assertEquals(PrepStep.POUR, step())
  }

  @Test
  fun `the second tare by weight at zero reaches the pour step and arms`() {
    toTareForPour()
    flow.tare(now)
    val effects = hold(0.0, 1_500)
    assertEquals(listOf(PrepEffect.Arm), effects)
    assertEquals(PrepStep.POUR, step())
  }

  @Test
  fun `skip in the second tare reaches the pour step and arms`() {
    toTareForPour()
    assertEquals(listOf(PrepEffect.Arm), flow.skip())
    assertEquals(PrepStep.POUR, step())
  }

  // --- Paso 4 ---

  @Test
  fun `start timer emits start now only at the pour step`() {
    toTareForPour()
    assertTrue(flow.startTimer().isEmpty())
    flow.skip()
    assertEquals(listOf(PrepEffect.StartNow), flow.startTimer())
  }

  @Test
  fun `weights are ignored once at the pour step`() {
    toTareForPour()
    flow.skip()
    assertTrue(hold(80.0, 3_000).isEmpty())
    assertEquals(PrepStep.POUR, step())
  }

  // --- Desconexión ---

  @Test
  fun `a disconnection returns to the first step keeping the dose and flags the interruption`() {
    toTareForPour(dose = 14.0)
    flow.onDisconnected()
    assertEquals(PrepStep.TARE, step())
    assertEquals(14.0, flow.state.doseG!!, 1e-9)
    assertTrue(flow.state.interrupted)
  }

  @Test
  fun `a disconnection at the pour step also returns to the first step`() {
    toTareForPour(dose = 14.0)
    flow.skip()
    flow.onDisconnected()
    assertEquals(PrepStep.TARE, step())
  }

  @Test
  fun `reconnecting returns to the first step with the dose and clears the interruption`() {
    toTareForPour(dose = 14.0)
    flow.onDisconnected()
    flow.onReconnected()
    assertEquals(PrepStep.TARE, step())
    assertEquals(14.0, flow.state.doseG!!, 1e-9)
    assertFalse(flow.state.interrupted)
    // Con la dosis conservada, tras la tara se salta el paso de la dosis.
    flow.onTared(now)
    assertEquals(PrepStep.TARE_FOR_POUR, step())
  }

  @Test
  fun `forgetting the dose clears it`() {
    toTareForPour(dose = 14.0)
    flow.forgetDose()
    assertNull(flow.state.doseG)
  }
  // --- Flujo con gotero (SPEC-014) ---

  private fun dripperFlow(objective: Double = 15.0) {
    flow = PrepFlow(objective, dripperFlow = true)
  }

  private fun toDripperStep(knownDose: Double? = null, fromBeans: Boolean = false) {
    dripperFlow()
    flow.start(knownDose, fromBeans)
    flow.onTared(now)
    assertEquals(PrepStep.DRIPPER, step())
  }

  private fun toDripperDoseStep(dripper: Double = 100.0, knownDose: Double? = null, fromBeans: Boolean = false) {
    toDripperStep(knownDose, fromBeans)
    hold(dripper, 2_500)
    assertEquals(PrepStep.DOSE, step())
    assertEquals(dripper, flow.state.dripperG!!, 0.0)
  }

  /** Los pasos hasta verter con el gotero capturado y la dosis de 15 g, y la sesión armada. */
  private fun toArmedPour() {
    toDripperDoseStep()
    hold(115.0, 2_500)
    flow.ready()
    assertEquals(PrepStep.POUR, step())
  }

  /**
   * Con gotero, la dosis ([captured]: solo fija la dosis) lleva a "Listo para verter"; [PrepFlow.ready] arma la sesión.
   * Devuelve los efectos de "Listo".
   */
  private fun ready(captured: List<PrepEffect>): List<PrepEffect> {
    assertEquals(listOf(PrepEffect.SetDose(flow.state.doseG)), captured)
    assertEquals(PrepStep.READY, step())
    return flow.ready()
  }

  @Test
  fun `the classic flow keeps its steps and numbers`() {
    flow.start(null)
    assertFalse(flow.state.dripperFlow)
    assertEquals(listOf(PrepStep.TARE, PrepStep.DOSE, PrepStep.TARE_FOR_POUR, PrepStep.POUR), flow.state.steps)
    assertEquals(1, flow.state.stepNumber)
    flow.onTared(now)
    assertEquals(2, flow.state.stepNumber)
    hold(15.0, 2_500)
    assertEquals(PrepStep.TARE_FOR_POUR, step())
    assertEquals(3, flow.state.stepNumber)
    flow.onTared(now)
    assertEquals(4, flow.state.stepNumber)
  }

  @Test
  fun `the dripper flow goes tare, dripper, dose, ready and pour with numbers 1 to 5`() {
    dripperFlow()
    flow.start(null)
    assertTrue(flow.state.dripperFlow)
    assertEquals(listOf(PrepStep.TARE, PrepStep.DRIPPER, PrepStep.DOSE, PrepStep.READY, PrepStep.POUR), flow.state.steps)
    assertEquals(1, flow.state.stepNumber)
    assertTrue(flow.onTared(now).isEmpty())
    assertEquals(PrepStep.DRIPPER, step())
    assertEquals(2, flow.state.stepNumber)
    hold(100.0, 2_500)
    assertEquals(PrepStep.DOSE, step())
    assertEquals(3, flow.state.stepNumber)
    hold(115.0, 2_500)
    assertEquals(PrepStep.READY, step())
    assertEquals(4, flow.state.stepNumber)
    flow.ready()
    assertEquals(PrepStep.POUR, step())
    assertEquals(5, flow.state.stepNumber)
  }

  @Test
  fun `skip in the first step of the dripper flow goes to the dripper step`() {
    dripperFlow()
    flow.start(null)
    assertTrue(flow.skip().isEmpty())
    assertEquals(PrepStep.DRIPPER, step())
  }

  @Test
  fun `a known dose still goes through the dripper step`() {
    toDripperStep(knownDose = 15.0)
    assertEquals(15.0, flow.state.doseG!!, 0.0)
  }

  @Test
  fun `the dripper is captured after 2 stable seconds at 10 g or more`() {
    toDripperStep()
    assertTrue(hold(100.0, 1_900).isEmpty())
    assertEquals(PrepStep.DRIPPER, step())
    assertNull(flow.state.dripperG)
    assertTrue(hold(100.0, 300).isEmpty())
    assertEquals(PrepStep.DOSE, step())
    assertEquals(100.0, flow.state.dripperG!!, 0.0)
    assertFalse(flow.state.dripperSkipped)
  }

  @Test
  fun `a stable weight under 10 g is not a dripper`() {
    dripperFlow(objective = 5.0)
    flow.start(null)
    flow.onTared(now)
    hold(9.0, 4_000)
    assertEquals(PrepStep.DRIPPER, step())
    assertNull(flow.state.dripperG)
    hold(10.0, 2_500)
    assertEquals(PrepStep.DOSE, step())
    assertEquals(10.0, flow.state.dripperG!!, 0.0)
  }

  @Test
  fun `coffee on a tared dripper is not taken as the dripper`() {
    // Se taró con la jarra y el gotero puestos: el café marca la dosis, no el gotero.
    toDripperStep()
    hold(15.0, 4_000)
    assertEquals(PrepStep.DRIPPER, step())
    assertNull(flow.state.dripperG)
    hold(22.0, 4_000)
    assertEquals(PrepStep.DRIPPER, step())
    hold(22.5, 2_500) // el 150 % de la dosis objetivo
    assertEquals(PrepStep.DOSE, step())
    assertEquals(22.5, flow.state.dripperG!!, 0.0)
  }

  @Test
  fun `capture now in the dripper step takes the current weight`() {
    toDripperStep()
    assertTrue(flow.captureNow(0.0).isEmpty())
    assertEquals(PrepStep.DRIPPER, step())
    assertTrue(flow.captureNow(98.74).isEmpty())
    assertEquals(PrepStep.DOSE, step())
    assertEquals(98.7, flow.state.dripperG!!, 0.0)
  }

  @Test
  fun `skipping the dripper uses the current weight as the base and captures no dripper`() {
    toDripperStep()
    hold(100.0, 500)
    assertTrue(flow.skip().isEmpty())
    assertEquals(PrepStep.DOSE, step())
    assertNull(flow.state.dripperG)
    assertTrue(flow.state.dripperSkipped)
    val effects = ready(hold(115.0, 2_500))
    assertEquals(listOf(PrepEffect.SetDose(15.0), PrepEffect.SetDripper(null, 0.0), PrepEffect.Arm), effects)
  }

  @Test
  fun `the dose is the stable increase over the dripper and arms without a second tare`() {
    toDripperDoseStep()
    val effects = ready(hold(115.0, 2_500))
    assertEquals(listOf(PrepEffect.SetDose(15.0), PrepEffect.SetDripper(100.0, 0.0), PrepEffect.Arm), effects)
    assertEquals(PrepStep.POUR, step())
    assertEquals(15.0, flow.state.doseG!!, 0.0)
    assertFalse(flow.state.doseSkipped)
  }

  @Test
  fun `the first spoonful under half of the target dose is not captured in the dripper flow`() {
    toDripperDoseStep()
    assertTrue(hold(103.0, 4_000).isEmpty())
    assertEquals(PrepStep.DOSE, step())
  }

  @Test
  fun `capture now in the dose step subtracts the dripper`() {
    toDripperDoseStep()
    val effects = ready(flow.captureNow(114.24))
    assertEquals(listOf(PrepEffect.SetDose(14.2), PrepEffect.SetDripper(100.0, 0.0), PrepEffect.Arm), effects)
    assertEquals(PrepStep.POUR, step())
    // Sin aumento sobre el gotero no hay nada que capturar.
    toDripperDoseStep()
    assertTrue(flow.captureNow(100.0).isEmpty())
    assertEquals(PrepStep.DOSE, step())
  }

  @Test
  fun `skipping the dose arms without dose`() {
    toDripperDoseStep()
    val effects = ready(flow.skipDose())
    assertEquals(listOf(PrepEffect.SetDose(null), PrepEffect.SetDripper(100.0, 0.0), PrepEffect.Arm), effects)
    assertEquals(PrepStep.POUR, step())
    assertTrue(flow.state.doseSkipped)
    assertNull(flow.state.doseG)
  }

  @Test
  fun `a known dose is recaptured as the increase when it differs by more than 0_3 g`() {
    toDripperDoseStep(knownDose = 12.0, fromBeans = true)
    assertTrue(flow.state.beansDose)
    val effects = ready(hold(115.0, 2_500))
    assertEquals(listOf(PrepEffect.SetDose(15.0), PrepEffect.SetDripper(100.0, 0.0), PrepEffect.Arm), effects)
    assertEquals(15.0, flow.state.doseG!!, 0.0)
    assertFalse(flow.state.beansDose)
  }

  @Test
  fun `a known dose is kept when the increase differs by 0_3 g or less`() {
    toDripperDoseStep(knownDose = 15.0, fromBeans = true)
    val effects = ready(hold(115.2, 2_500))
    assertEquals(listOf(PrepEffect.SetDose(15.0), PrepEffect.SetDripper(100.0, 0.0), PrepEffect.Arm), effects)
    assertEquals(15.0, flow.state.doseG!!, 0.0)
    assertFalse(flow.state.beansDose)
  }

  @Test
  fun `a known dose over 150 percent of the target is not recaptured`() {
    toDripperDoseStep(knownDose = 15.0)
    assertTrue(hold(130.0, 4_000).isEmpty())
    assertEquals(PrepStep.DOSE, step())
    assertEquals(15.0, flow.state.doseG!!, 0.0)
  }

  @Test
  fun `with a known dose skip keeps it and arms`() {
    toDripperDoseStep(knownDose = 15.0)
    assertEquals(listOf(PrepEffect.SetDose(15.0), PrepEffect.SetDripper(100.0, 0.0), PrepEffect.Arm), ready(flow.skipDose()))
    assertEquals(15.0, flow.state.doseG!!, 0.0)
    assertFalse(flow.state.doseSkipped)

    toDripperDoseStep(knownDose = 15.0)
    assertEquals(listOf(PrepEffect.SetDose(15.0), PrepEffect.SetDripper(100.0, 0.0), PrepEffect.Arm), ready(flow.skip()))
  }

  @Test
  fun `in the pour step the dose is recaptured up to 110 percent`() {
    toDripperDoseStep()
    hold(108.0, 2_500) // una pausa con 8 g: captura temprana
    flow.ready()
    assertEquals(PrepStep.POUR, step())
    assertEquals(8.0, flow.state.doseG!!, 0.0)
    assertEquals(listOf(PrepEffect.SetDose(15.0)), hold(115.0, 2_500))
    assertEquals(listOf(PrepEffect.SetDose(16.5)), hold(116.5, 2_500))
    assertEquals(16.5, flow.state.doseG!!, 0.0)
  }

  @Test
  fun `water in the pour step stops the recapture for good`() {
    toArmedPour()
    // Un chorro corto que no arranca la sesión y luego una pausa: 19 g sobre el gotero es agua, no café.
    assertTrue(hold(119.0, 3_000).isEmpty())
    assertEquals(15.0, flow.state.doseG!!, 0.0)
    assertEquals(0f, flow.state.stableProgress, 0f)
    assertTrue(hold(116.0, 3_000).isEmpty())
    assertEquals(15.0, flow.state.doseG!!, 0.0)
  }

  @Test
  fun `there is no recapture in the pour step when the dose was skipped`() {
    toDripperDoseStep()
    flow.skipDose()
    flow.ready()
    assertTrue(hold(120.0, 3_000).isEmpty())
    assertNull(flow.state.doseG)
  }

  @Test
  fun `a tare in the dose step moves the base and the offset by the reading before it`() {
    toDripperDoseStep()
    hold(105.0, 500)
    assertTrue(flow.onTared(now).isEmpty())
    assertEquals(105.0, flow.state.tareOffsetG!!, 0.0)
    assertEquals(PrepStep.DOSE, step())
    // Tras tarar con 105 g encima, el café completo marca 10 g: la dosis sigue siendo el aumento sobre el gotero.
    val effects = ready(hold(10.0, 2_500))
    assertEquals(listOf(PrepEffect.SetDose(15.0), PrepEffect.SetDripper(100.0, 105.0), PrepEffect.Arm), effects)
  }

  @Test
  fun `a tare in the dripper step adds to the offset and restarts the window`() {
    toDripperStep()
    hold(60.0, 1_500)
    assertTrue(flow.state.stableProgress > 0f)
    assertTrue(flow.onTared(now).isEmpty())
    assertEquals(60.0, flow.state.tareOffsetG!!, 0.0)
    assertEquals(0f, flow.state.stableProgress, 0f)
    assertEquals(PrepStep.DRIPPER, step())
    hold(40.0, 2_500)
    assertEquals(40.0, flow.state.dripperG!!, 0.0)
    assertEquals(listOf(PrepEffect.SetDose(15.0), PrepEffect.SetDripper(40.0, 60.0), PrepEffect.Arm), ready(hold(55.0, 2_500)))
  }

  @Test
  fun `two tares add up their offsets`() {
    toDripperStep()
    hold(30.0, 500)
    flow.onTared(now)
    hold(20.0, 500)
    flow.onTared(now)
    assertEquals(50.0, flow.state.tareOffsetG!!, 0.0)
  }

  @Test
  fun `a tare without a valid reading before it leaves the offset unknown`() {
    toDripperStep()
    assertTrue(flow.onTared(now).isEmpty())
    assertNull(flow.state.tareOffsetG)
    hold(100.0, 2_500)
    val effects = ready(hold(115.0, 2_500))
    assertEquals(listOf(PrepEffect.SetDose(15.0), PrepEffect.SetDripper(100.0, null), PrepEffect.Arm), effects)
  }

  @Test
  fun `a tare in the pour step stops the recapture and adds nothing`() {
    toArmedPour()
    assertTrue(flow.onTared(now).isEmpty())
    assertEquals(0.0, flow.state.tareOffsetG!!, 0.0)
    assertTrue(hold(20.0, 3_000).isEmpty())
    assertEquals(15.0, flow.state.doseG!!, 0.0)
  }

  @Test
  fun `a disconnection goes back to tare, forgets the dripper and keeps the dose`() {
    toArmedPour()
    flow.onDisconnected()
    assertEquals(PrepStep.TARE, step())
    assertTrue(flow.state.interrupted)
    assertTrue(flow.state.dripperFlow)
    assertNull(flow.state.dripperG)
    assertFalse(flow.state.dripperSkipped)
    assertEquals(0.0, flow.state.tareOffsetG!!, 0.0)
    assertEquals(15.0, flow.state.doseG!!, 0.0)

    flow.onReconnected()
    assertFalse(flow.state.interrupted)
    assertEquals(PrepStep.TARE, step())
    flow.onTared(now)
    assertEquals(PrepStep.DRIPPER, step())
  }

  @Test
  fun `a disconnection while weighing the dripper forgets the offset`() {
    toDripperStep()
    hold(60.0, 500)
    flow.onTared(now)
    flow.onDisconnected()
    assertEquals(0.0, flow.state.tareOffsetG!!, 0.0)
    flow.onReconnected()
    flow.onTared(now)
    hold(100.0, 2_500)
    assertEquals(100.0, flow.state.dripperG!!, 0.0)
  }

  // --- Listo para verter y reinicio ---

  @Test
  fun `with the dripper the dose waits for ready without arming so WDT pressure is not water`() {
    toDripperDoseStep()
    assertEquals(listOf(PrepEffect.SetDose(15.0)), hold(115.0, 2_500))
    assertEquals(PrepStep.READY, step())
    // El WDT presiona el café: el peso sube y baja, pero la sesión no está armada y nada cambia.
    assertTrue(hold(140.0, 800).isEmpty())
    assertTrue(hold(121.0, 600).isEmpty())
    assertTrue(hold(115.0, 1_000).isEmpty())
    assertEquals(PrepStep.READY, step())
    assertEquals(15.0, flow.state.doseG!!, 0.0)
    assertTrue(flow.startTimer().isEmpty())
  }

  @Test
  fun `coffee added while waiting for ready corrects the dose`() {
    toDripperDoseStep()
    hold(108.0, 2_500) // captura temprana: 8 g
    assertEquals(PrepStep.READY, step())
    assertEquals(listOf(PrepEffect.SetDose(15.0)), hold(115.0, 2_500))
    assertEquals(PrepStep.READY, step())
    assertEquals(listOf(PrepEffect.SetDose(15.0), PrepEffect.SetDripper(100.0, 0.0), PrepEffect.Arm), flow.ready())
  }

  @Test
  fun `ready only acts in the ready step`() {
    toDripperDoseStep()
    assertTrue(flow.ready().isEmpty())
    assertEquals(PrepStep.DOSE, step())
    toDripperStep()
    assertTrue(flow.ready().isEmpty())
    assertEquals(PrepStep.DRIPPER, step())
  }

  @Test
  fun `the classic flow has no ready step`() {
    flow.start(null)
    flow.onTared(now)
    hold(15.0, 2_500)
    assertEquals(PrepStep.TARE_FOR_POUR, step())
    flow.onTared(now)
    assertEquals(PrepStep.POUR, step())
  }

  @Test
  fun `rearming with the dripper goes back to ready keeping the dose and the dripper`() {
    toArmedPour()
    assertTrue(flow.rearm().isEmpty())
    assertEquals(PrepStep.READY, step())
    assertEquals(15.0, flow.state.doseG!!, 0.0)
    assertEquals(100.0, flow.state.dripperG!!, 0.0)
    assertEquals(listOf(PrepEffect.SetDose(15.0), PrepEffect.SetDripper(100.0, 0.0), PrepEffect.Arm), flow.ready())
  }

  @Test
  fun `after water in the pour step rearming does not recapture the dose`() {
    toArmedPour()
    hold(119.0, 3_000) // agua: sin recaptura desde aquí
    flow.rearm()
    assertTrue(hold(119.0, 3_000).isEmpty())
    assertEquals(15.0, flow.state.doseG!!, 0.0)
  }

  @Test
  fun `rearming the classic flow stays in the pour step and arms`() {
    flow.start(null)
    flow.onTared(now)
    hold(15.0, 2_500)
    flow.onTared(now)
    assertEquals(listOf(PrepEffect.Arm), flow.rearm())
    assertEquals(PrepStep.POUR, step())
    assertEquals(15.0, flow.state.doseG!!, 0.0)
  }

  @Test
  fun `rearming before the pour step does nothing`() {
    toDripperDoseStep()
    assertTrue(flow.rearm().isEmpty())
    assertEquals(PrepStep.DOSE, step())
  }

  // --- Espresso (SPEC-015) ---

  @Test
  fun `the espresso prep arms right after the tare`() {
    assertTrue(flow.startEspresso().isEmpty())
    assertEquals(PrepStep.TARE, step())
    assertTrue(flow.state.espresso)
    assertEquals(listOf(PrepEffect.Arm), flow.onTared(now))
    assertEquals(PrepStep.POUR, step())
  }

  @Test
  fun `skipping the espresso tare also arms`() {
    flow.startEspresso()
    assertEquals(listOf(PrepEffect.Arm), flow.skip())
    assertEquals(PrepStep.POUR, step())
  }

  @Test
  fun `the espresso prep never asks for the dose`() {
    flow.startEspresso()
    assertEquals(listOf(PrepEffect.SendTare), flow.tare(now))
    val effects = hold(0.0, 1_500)
    assertEquals(listOf(PrepEffect.Arm), effects)
    assertEquals(PrepStep.POUR, step())
    // Tras una desconexión vuelve a la tara, sigue siendo de espresso y tampoco pide la dosis.
    flow.onDisconnected()
    flow.onReconnected()
    assertEquals(PrepStep.TARE, step())
    assertTrue(flow.state.espresso)
    assertEquals(listOf(PrepEffect.Arm), flow.onTared(now))
  }
}
