package dev.josueamaya.pourline.ui.history

import dev.josueamaya.pourline.history.BrewListItem
import dev.josueamaya.pourline.history.BrewMethod
import dev.josueamaya.pourline.protocol.WeightUnit
import org.junit.Assert.assertEquals
import org.junit.Test

/** Qué preparaciones ofrece el selector de B según el tipo de A (SPEC-015, D41). */
class ComparePickFilterTest {

  private fun item(id: Long, method: BrewMethod?, scaleless: Boolean = false) = BrewListItem(
    id = id,
    startedAtEpochMs = id,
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
    scaleless = scaleless,
    method = method,
  )

  private fun ids(rows: List<BrewListItem>, aId: Long, aEspresso: Boolean) =
    comparableCandidates(rows, aId, aEspresso).map { it.id }

  @Test
  fun `an espresso only offers other espressos`() {
    val rows = listOf(item(1, BrewMethod.ESPRESSO), item(2, BrewMethod.ESPRESSO), item(3, BrewMethod.V60), item(4, null))
    assertEquals(listOf(2L), ids(rows, aId = 1, aEspresso = true))
  }

  @Test
  fun `a filter brew offers no espressos`() {
    val rows = listOf(item(1, BrewMethod.V60), item(2, BrewMethod.ESPRESSO), item(3, BrewMethod.CHEMEX), item(4, BrewMethod.OTHER))
    assertEquals(listOf(3L, 4L), ids(rows, aId = 1, aEspresso = false))
  }

  @Test
  fun `scaleless brews and A are never offered`() {
    val rows = listOf(
      item(1, BrewMethod.ESPRESSO),
      item(2, BrewMethod.ESPRESSO, scaleless = true),
      item(3, BrewMethod.V60, scaleless = true),
      item(4, BrewMethod.ESPRESSO),
    )
    assertEquals(listOf(4L), ids(rows, aId = 1, aEspresso = true))
    assertEquals(emptyList<Long>(), ids(rows, aId = 1, aEspresso = false))
  }

  @Test
  fun `a brew without method counts as filter`() {
    val rows = listOf(item(1, null), item(2, null), item(3, BrewMethod.ESPRESSO))
    assertEquals(listOf(2L), ids(rows, aId = 1, aEspresso = false))
    assertEquals(listOf(3L), ids(rows, aId = 2, aEspresso = true))
  }
}
