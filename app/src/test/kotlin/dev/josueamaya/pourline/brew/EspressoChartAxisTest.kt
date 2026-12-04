package dev.josueamaya.pourline.brew

import dev.josueamaya.pourline.protocol.WeightUnit
import org.junit.Assert.assertEquals
import org.junit.Test

/** Los ejes de la gráfica de un espresso (SPEC-015, D38). */
class EspressoChartAxisTest {
  private val g = WeightUnit.GRAMS
  private val oz = WeightUnit.OUNCES
  private val delta = 1e-9

  @Test
  fun `the minimums are 40 s, 40 g and 4 g per second`() {
    assertEquals(40_000, EspressoChartAxis.timeTopMs(0))
    assertEquals(40_000, EspressoChartAxis.timeTopMs(34_000))
    assertEquals(40.0, EspressoChartAxis.yieldTop(0.0, g), delta)
    assertEquals(40.0, EspressoChartAxis.yieldTop(34.0, g), delta)
    assertEquals(4.0, EspressoChartAxis.flowTop(0.0, g), delta)
    assertEquals(4.0, EspressoChartAxis.flowTop(3.4, g), delta)
    // El agua de un filtrado sigue empezando en 60 g: no cambia.
    assertEquals(60.0, ChartAxis.waterTop(0.0, g), delta)
  }

  @Test
  fun `the tops grow by their steps past the list`() {
    assertEquals(50_000, EspressoChartAxis.timeTopMs(34_001))
    assertEquals(50_000, EspressoChartAxis.timeTopMs(42_500))
    assertEquals(60_000, EspressoChartAxis.timeTopMs(42_501))
    assertEquals(120_000, EspressoChartAxis.timeTopMs(100_000))
    listOf(
      34.1 to 60.0, 51.0 to 60.0, 51.1 to 80.0, 68.0 to 80.0, 68.1 to 100.0, 85.0 to 100.0, 85.1 to 120.0,
      102.0 to 120.0, 102.1 to 160.0, 136.0 to 160.0, 136.1 to 200.0, 170.0 to 200.0, 170.1 to 240.0,
    ).forEach { (max, top) -> assertEquals("yield $max", top, EspressoChartAxis.yieldTop(max, g), delta) }
    listOf(
      3.41 to 6.0, 5.1 to 6.0, 5.11 to 8.0, 6.8 to 8.0, 6.81 to 10.0, 8.5 to 10.0, 8.51 to 12.0, 10.2 to 12.0, 10.21 to 14.0,
    ).forEach { (max, top) -> assertEquals("flow $max", top, EspressoChartAxis.flowTop(max, g), delta) }
  }

  @Test
  fun `ounces use their own steps`() {
    assertEquals(1.5, EspressoChartAxis.yieldTop(1.2, oz), delta)
    listOf(
      1.3 to 2.0, 1.7 to 2.0, 1.71 to 3.0, 2.55 to 3.0, 2.56 to 4.0, 3.4 to 4.0, 3.41 to 6.0, 5.1 to 6.0, 5.11 to 8.0, 6.8 to 8.0,
      6.81 to 10.0,
    ).forEach { (max, top) -> assertEquals("yield $max", top, EspressoChartAxis.yieldTop(max, oz), delta) }
    assertEquals(0.15, EspressoChartAxis.flowTop(0.12, oz), delta)
    listOf(0.13 to 0.2, 0.17 to 0.2, 0.18 to 0.3, 0.255 to 0.3, 0.26 to 0.4, 0.34 to 0.4, 0.35 to 0.5, 0.425 to 0.5, 0.43 to 0.6)
      .forEach { (max, top) -> assertEquals("flow $max", top, EspressoChartAxis.flowTop(max, oz), delta) }
  }
}
