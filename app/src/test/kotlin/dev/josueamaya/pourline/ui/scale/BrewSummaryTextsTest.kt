package dev.josueamaya.pourline.ui.scale

import dev.josueamaya.pourline.R
import dev.josueamaya.pourline.brew.BrewSummary
import dev.josueamaya.pourline.brew.FinishReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** El aviso de una preparación interrumpida, en el resumen de la sesión y en el detalle del historial. */
class BrewSummaryTextsTest {

  private fun summary(reason: FinishReason, interrupted: Boolean) = BrewSummary(
    totalTimeMs = 28_000,
    totalWaterG = 36.0,
    avgFlowGps = 1.3,
    maxFlowGps = 2.0,
    stabilityScore = null,
    stabilityLevel = null,
    levelShare = emptyMap(),
    pours = emptyList(),
    finalRatio = 2.0,
    reason = reason,
    interrupted = interrupted,
  )

  @Test
  fun `a removed cup does not talk about a disconnection`() {
    assertEquals(R.string.brew_summary_cup_removed, summary(FinishReason.CUP_REMOVED, interrupted = true).interruptedTextRes())
  }

  @Test
  fun `a disconnection keeps its text`() {
    assertEquals(R.string.brew_summary_interrupted, summary(FinishReason.DISCONNECTED, interrupted = true).interruptedTextRes())
  }

  @Test
  fun `a brew that was not interrupted has no notice`() {
    for (reason in FinishReason.entries.filter { it != FinishReason.DISCONNECTED && it != FinishReason.CUP_REMOVED }) {
      assertNull(reason.name, summary(reason, interrupted = false).interruptedTextRes())
    }
  }
}
