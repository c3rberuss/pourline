package dev.josueamaya.pourline.ui.history

import dev.josueamaya.pourline.history.BrewListItem
import dev.josueamaya.pourline.history.BrewMethod
import dev.josueamaya.pourline.protocol.WeightUnit
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryRowTest {

  private fun item(method: BrewMethod?) = BrewListItem(
    id = 1,
    startedAtEpochMs = 1,
    name = null,
    coffee = null,
    totalTimeMs = 30_000,
    totalWaterG = 36.0,
    finalRatio = 2.0,
    stabilityScore = null,
    stabilityLevel = null,
    unit = WeightUnit.GRAMS,
    simulated = false,
    preview = emptyList(),
    fitScore = null,
    rating = null,
    method = method,
  )

  @Test
  fun `an espresso row has no stability tag`() {
    assertFalse(showsStability(item(BrewMethod.ESPRESSO)))
  }

  @Test
  fun `a filter row keeps it`() {
    assertTrue(showsStability(item(BrewMethod.V60)))
    // Sin método cuenta como filtrado.
    assertTrue(showsStability(item(null)))
  }
}
