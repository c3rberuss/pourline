package dev.josueamaya.pourline.ui.history

import dev.josueamaya.pourline.brew.GRAMS_PER_OUNCE
import dev.josueamaya.pourline.history.BrewMethod
import dev.josueamaya.pourline.history.BrewRecord
import dev.josueamaya.pourline.protocol.WeightUnit
import dev.josueamaya.pourline.session.brewRecord
import dev.josueamaya.pourline.session.rampSamples
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompareRowsTest {
  private val a = brewRecord(id = 1, doseG = 15.0, samples = rampSamples(totalMs = 100_000, totalG = 250.0))
  private val b = brewRecord(id = 2, doseG = 20.0, samples = rampSamples(totalMs = 120_000, totalG = 300.0))

  private fun List<CompareRow>.of(metric: CompareMetric) = single { it.metric == metric }

  @Test
  fun `rows come in the displayed order`() {
    // El rendimiento solo sale al comparar dos espressos.
    assertEquals(CompareMetric.entries - CompareMetric.YIELD, compareRows(a, b).map { it.metric })
  }

  @Test
  fun `the difference is B minus A`() {
    val rows = compareRows(a, b)

    rows.of(CompareMetric.TOTAL_TIME).let {
      assertEquals(100_000.0, it.a!!, 0.0)
      assertEquals(120_000.0, it.b!!, 0.0)
      assertEquals(20_000.0, it.diff!!, 0.0)
    }
    rows.of(CompareMetric.TOTAL_WATER).let {
      assertEquals(250.0, it.a!!, 1e-9)
      assertEquals(300.0, it.b!!, 1e-9)
      assertEquals(50.0, it.diff!!, 1e-9)
    }
    assertEquals(5.0, rows.of(CompareMetric.DOSE).diff!!, 1e-9)
    // Ratio de A: 250 / 15; de B: 300 / 20.
    assertEquals(300.0 / 20 - 250.0 / 15, rows.of(CompareMetric.RATIO).diff!!, 1e-9)
    assertEquals(0.0, rows.of(CompareMetric.POURS).diff!!, 0.0)
  }

  @Test
  fun `a decrease gives a negative difference`() {
    assertEquals(-20_000.0, compareRows(b, a).of(CompareMetric.TOTAL_TIME).diff!!, 0.0)
  }

  @Test
  fun `everything is in the unit of A even if B was saved in another`() {
    val inOunces = a.copy(entity = a.entity.copy(unit = WeightUnit.OUNCES))
    val rows = compareRows(inOunces, b) // B se guardó en gramos

    rows.of(CompareMetric.TOTAL_WATER).let {
      assertEquals(250.0 / GRAMS_PER_OUNCE, it.a!!, 1e-9)
      assertEquals(300.0 / GRAMS_PER_OUNCE, it.b!!, 1e-9)
    }
    assertEquals(20.0 / GRAMS_PER_OUNCE, rows.of(CompareMetric.DOSE).b!!, 1e-9)
    assertEquals(4.0 / GRAMS_PER_OUNCE, rows.of(CompareMetric.MAX_FLOW).a!!, 1e-9)
    // El tiempo y el ratio no llevan unidad.
    assertEquals(100_000.0, rows.of(CompareMetric.TOTAL_TIME).a!!, 0.0)
  }

  @Test
  fun `a missing value gives a null difference`() {
    val noDose: BrewRecord = brewRecord(id = 3, doseG = null)
    val rows = compareRows(a, noDose)

    rows.of(CompareMetric.DOSE).let {
      assertEquals(15.0, it.a!!, 1e-9)
      assertNull(it.b)
      assertNull(it.diff)
    }
    assertNull(rows.of(CompareMetric.RATIO).diff)
    // Ninguna de las dos tiene puntuación de estabilidad.
    rows.of(CompareMetric.STABILITY).let {
      assertNull(it.a)
      assertNull(it.b)
      assertNull(it.diff)
    }
  }

  @Test
  fun `the number of pours is null when the curve is unreadable`() {
    val unreadable = b.copy(curveError = true)
    val rows = compareRows(a, unreadable)

    rows.of(CompareMetric.POURS).let {
      assertEquals(1.0, it.a!!, 0.0)
      assertNull(it.b)
      assertNull(it.diff)
    }
    // El resto sale de las columnas y sigue ahí.
    assertEquals(120_000.0, rows.of(CompareMetric.TOTAL_TIME).b!!, 0.0)
  }

  private fun espresso(id: Long, doseG: Double, yieldG: Double, totalMs: Long) = brewRecord(
    id = id,
    doseG = doseG,
    samples = rampSamples(totalMs = totalMs, totalG = yieldG),
  ).let { it.copy(entity = it.entity.copy(method = BrewMethod.ESPRESSO)) }

  @Test
  fun `two espressos compare yield without stability or pours`() {
    val x = espresso(1, doseG = 18.0, yieldG = 36.0, totalMs = 27_000)
    val y = espresso(2, doseG = 18.0, yieldG = 40.0, totalMs = 30_000)
    assertTrue(bothEspresso(x, y))

    val rows = compareRows(x, y)

    assertEquals(
      listOf(CompareMetric.TOTAL_TIME, CompareMetric.YIELD, CompareMetric.DOSE, CompareMetric.RATIO, CompareMetric.AVG_FLOW, CompareMetric.MAX_FLOW),
      rows.map { it.metric },
    )
    rows.of(CompareMetric.YIELD).let {
      assertEquals(36.0, it.a!!, 1e-9)
      assertEquals(40.0, it.b!!, 1e-9)
      assertEquals(4.0, it.diff!!, 1e-9)
    }
    assertEquals(3_000.0, rows.of(CompareMetric.TOTAL_TIME).diff!!, 0.0)
    assertEquals(40.0 / 18 - 36.0 / 18, rows.of(CompareMetric.RATIO).diff!!, 1e-9)
  }

  @Test
  fun `an espresso against a filter keeps the filter rows`() {
    val shot = espresso(1, doseG = 18.0, yieldG = 36.0, totalMs = 27_000)
    assertFalse(bothEspresso(shot, a))
    assertFalse(bothEspresso(a, shot))
    assertFalse(bothEspresso(a, b))
    assertEquals(CompareMetric.entries - CompareMetric.YIELD, compareRows(shot, a).map { it.metric })
    assertEquals(CompareMetric.entries - CompareMetric.YIELD, compareRows(a, shot).map { it.metric })
  }
}
