package dev.josueamaya.pourline.ui.history

import androidx.compose.ui.graphics.Color
import dev.josueamaya.pourline.brew.ChartAxis
import dev.josueamaya.pourline.brew.EspressoChartAxis
import dev.josueamaya.pourline.protocol.WeightUnit
import dev.josueamaya.pourline.session.rampSamples
import org.junit.Assert.assertEquals
import org.junit.Test

/** Los ejes de la comparación: los de espresso solo si las dos preparaciones lo son (SPEC-015, D41). */
class CompareScaleTest {
  private val a = CompareSeries(Color.Red, rampSamples(totalMs = 28_000, totalG = 36.0))
  private val b = CompareSeries(Color.Blue, rampSamples(totalMs = 32_000, totalG = 40.0))

  @Test
  fun `two espressos use the espresso axes`() {
    val water = compareScale(listOf(a, b), CompareKind.WATER, WeightUnit.GRAMS, xMaxMs = 32_000, espresso = true)
    assertEquals(EspressoChartAxis.timeTopMs(32_000), water.xTopMs)
    assertEquals(EspressoChartAxis.yieldTop(40.0, WeightUnit.GRAMS), water.waterTop, 0.0)
    assertEquals(water.waterTop, water.flowTop, 0.0)
    val flow = compareScale(listOf(a, b), CompareKind.FLOW, WeightUnit.GRAMS, xMaxMs = 32_000, espresso = true)
    assertEquals(40_000L, flow.xTopMs)
    assertEquals(60_000L, ChartAxis.timeTopMs(32_000))
  }

  @Test
  fun `otherwise the filter axes stay`() {
    val scale = compareScale(listOf(a, b), CompareKind.WATER, WeightUnit.GRAMS, xMaxMs = 32_000)
    assertEquals(ChartAxis.timeTopMs(32_000), scale.xTopMs)
    assertEquals(ChartAxis.waterTop(40.0, WeightUnit.GRAMS), scale.waterTop, 0.0)
    assertEquals(scale, compareScale(listOf(a, b), CompareKind.WATER, WeightUnit.GRAMS, xMaxMs = 32_000, espresso = false))
  }
}
