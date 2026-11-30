package dev.josueamaya.pourline.session

import dev.josueamaya.pourline.brew.BrewPhase
import dev.josueamaya.pourline.brew.BrewState
import dev.josueamaya.pourline.brew.BrewSummary
import dev.josueamaya.pourline.brew.FinishReason
import dev.josueamaya.pourline.protocol.ScaleMessage
import dev.josueamaya.pourline.protocol.TimerStatus
import dev.josueamaya.pourline.protocol.WeightUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScaleUiStateTest {

  private fun weight(raw: Int, unit: WeightUnit = WeightUnit.GRAMS) =
    ScaleMessage.Weight(rawWeight = raw, rawFlow = 25, seconds = 30, unit = unit, outOfRange = false)

  @Test
  fun `weight message updates live values`() {
    val state = ScaleUiState().reduce(weight(2400))
    assertEquals(240.0, state.weight, 0.001)
    assertEquals(2.5, state.flowRate, 0.001)
    assertEquals(30, state.seconds)
  }

  @Test
  fun `ratio is water over dose`() {
    val state = ScaleUiState(dose = 16.0).reduce(weight(2400))
    assertEquals(15.0, state.ratio!!, 0.001)
  }

  @Test
  fun `changing unit clears the dose`() {
    val state = ScaleUiState(dose = 16.0).reduce(ScaleMessage.UnitChanged(WeightUnit.OUNCES))
    assertNull(state.dose)
    assertEquals(WeightUnit.OUNCES, state.unit)
  }

  @Test
  fun `timer status is tracked`() {
    assertEquals(TimerStatus.RUNNING, ScaleUiState().reduce(ScaleMessage.Timer(TimerStatus.RUNNING)).timer)
  }

  @Test
  fun `the session unit is grams without a scale and the scale unit otherwise`() {
    val ounces = ScaleUiState(unit = WeightUnit.OUNCES)

    assertEquals(WeightUnit.OUNCES, ounces.sessionUnit)
    assertEquals(WeightUnit.GRAMS, ounces.copy(scaleless = true).sessionUnit)
    assertEquals(WeightUnit.GRAMS, ScaleUiState().sessionUnit)
  }

  @Test
  fun `data import is blocked during a session and while the last brew is saving`() {
    val plan = BrewPlan(doseG = 15.0, ratio = 16.0)
    val finished = BrewState(
      phase = BrewPhase.Finished(
        summary = BrewSummary(
          totalTimeMs = 1_000, totalWaterG = 100.0, avgFlowGps = 1.0, maxFlowGps = 2.0, stabilityScore = null, stabilityLevel = null,
          levelShare = emptyMap(), pours = emptyList(), finalRatio = null, reason = FinishReason.MANUAL, interrupted = false,
        ),
        rearmed = false,
        pourIgnored = false,
      ),
      samples = emptyList(),
      currentStability = null,
      currentLevel = null,
    )

    // Sin sesión: se puede importar.
    assertFalse(ScaleUiState().blocksDataImport)
    // Con sesión abierta (guiada, sin báscula o en cuenta atrás): no.
    assertTrue(ScaleUiState(plan = plan).blocksDataImport)
    assertTrue(ScaleUiState(plan = plan, scaleless = true).blocksDataImport)
    assertTrue(ScaleUiState(plan = plan, countdownS = 3).blocksDataImport)
    assertTrue(ScaleUiState(plan = plan, brew = finished).blocksDataImport)
    // Tras "Listo" la sesión se cierra, pero el guardado puede seguir.
    assertTrue(ScaleUiState(savedBrew = SavedBrew.Saving).blocksDataImport)
    assertFalse(ScaleUiState(savedBrew = SavedBrew.Saved(7)).blocksDataImport)
    assertFalse(ScaleUiState(savedBrew = SavedBrew.Failed).blocksDataImport)
  }

  private fun brewState(phase: BrewPhase) = BrewState(phase, samples = emptyList(), currentStability = null, currentLevel = null)

  private val finishedPhase = BrewPhase.Finished(
    summary = BrewSummary(
      totalTimeMs = 1_000, totalWaterG = 100.0, avgFlowGps = 1.0, maxFlowGps = 2.0, stabilityScore = null, stabilityLevel = null,
      levelShare = emptyMap(), pours = emptyList(), finalRatio = null, reason = FinishReason.MANUAL, interrupted = false,
    ),
    rearmed = false,
    pourIgnored = false,
  )

  @Test
  fun `a brew is in progress during the prep steps, the countdown, an active brew and any scaleless session`() {
    val plan = BrewPlan(doseG = 15.0, ratio = 16.0)

    // Pasos previos de la sesión guiada: sesión abierta y `Armed`.
    assertTrue(ScaleUiState(plan = plan).brewInProgress)
    assertTrue(ScaleUiState(plan = plan, brew = brewState(BrewPhase.Armed)).brewInProgress)
    // Cuenta regresiva de inicio.
    assertTrue(ScaleUiState(countdownS = 3).brewInProgress)
    // Con báscula, `Active` (con o sin sesión abierta).
    assertTrue(ScaleUiState(brew = brewState(BrewPhase.Active(pouring = true))).brewInProgress)
    assertTrue(ScaleUiState(plan = plan, brew = brewState(BrewPhase.Active(pouring = false))).brewInProgress)
    // Cualquier fase de una sesión sin báscula.
    assertTrue(ScaleUiState(plan = plan, scaleless = true).brewInProgress)
    assertTrue(ScaleUiState(plan = plan, scaleless = true, brew = brewState(finishedPhase)).brewInProgress)
  }

  @Test
  fun `no session or a finished scale brew is not in progress`() {
    val plan = BrewPlan(doseG = 15.0, ratio = 16.0)

    // Sin sesión, `Armed` por defecto no cuenta.
    assertFalse(ScaleUiState().brewInProgress)
    assertFalse(ScaleUiState(brew = brewState(BrewPhase.Armed)).brewInProgress)
    // El resumen con báscula no cuenta, con o sin la sesión abierta.
    assertFalse(ScaleUiState(brew = brewState(finishedPhase)).brewInProgress)
    assertFalse(ScaleUiState(plan = plan, brew = brewState(finishedPhase)).brewInProgress)
    // Una sesión cerrada con "Listo" tampoco.
    assertFalse(ScaleUiState(savedBrew = SavedBrew.Saving, brew = brewState(finishedPhase)).brewInProgress)
  }

  @Test
  fun `the device name and firmware drop null bytes and keep the previous value when empty`() {
    val named = ScaleUiState().reduce(ScaleMessage.DeviceName("Mi DOT\u0000\u0000"))
    assertEquals("Mi DOT", named.deviceName)
    assertEquals("Mi DOT", named.reduce(ScaleMessage.DeviceName("\u0000")).deviceName)
    assertEquals("1.2.3", ScaleUiState().reduce(ScaleMessage.FirmwareVersion("1.2.3\u0000")).firmware)
  }
}
