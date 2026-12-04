package dev.josueamaya.pourline.ui.prepare

import dev.josueamaya.pourline.protocol.WeightUnit
import dev.josueamaya.pourline.scale.ConnectionState
import dev.josueamaya.pourline.session.ScaleUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WeighBeansStateTest {

  private fun scale(weight: Double, connection: ConnectionState = ConnectionState.Ready, unit: WeightUnit = WeightUnit.GRAMS, outOfRange: Boolean = false) =
    ScaleUiState(connection = connection, weight = weight, unit = unit, outOfRange = outOfRange)

  @Test
  fun `below the dose it shows what is left`() {
    val view = weighBeansView(scale(12.3), objectiveG = 15.0)
    assertTrue(view.connected)
    assertEquals(2.7, view.remainingG!!, 1e-9)
    assertEquals(WeighProgress.BELOW, view.progress)
    assertEquals(82f, view.percent, 0.1f)
    assertEquals(12.3, view.usableG!!, 1e-9)
  }

  @Test
  fun `within 0,1 g it is on the dose`() {
    assertEquals(WeighProgress.ON_TARGET, weighBeansView(scale(15.1), 15.0).progress)
    assertEquals(WeighProgress.ON_TARGET, weighBeansView(scale(14.9), 15.0).progress)
  }

  @Test
  fun `above the dose it shows what is over and the bar is full`() {
    val view = weighBeansView(scale(16.0), 15.0)
    assertEquals(WeighProgress.ABOVE, view.progress)
    assertEquals(-1.0, view.remainingG!!, 1e-9)
    assertEquals(100f, view.percent, 0f)
  }

  @Test
  fun `without an objective there is no progress`() {
    val view = weighBeansView(scale(15.0), null)
    assertNull(view.progress)
    assertNull(view.remainingG)
    assertEquals(0f, view.percent, 0f)
    assertEquals(15.0, view.usableG!!, 1e-9)
  }

  @Test
  fun `a weight outside the dose range, out of range or disconnected cannot be used`() {
    assertNull(weighBeansView(scale(3.0), 15.0).usableG)
    assertNull(weighBeansView(scale(80.0), 15.0).usableG)
    assertNull(weighBeansView(scale(15.0, outOfRange = true), 15.0).usableG)
    val disconnected = weighBeansView(scale(15.0, connection = ConnectionState.Disconnected), 15.0)
    assertFalse(disconnected.connected)
    assertNull(disconnected.usableG)
  }

  @Test
  fun `ounces are shown and used in grams`() {
    val view = weighBeansView(scale(0.53, unit = WeightUnit.OUNCES), 15.0)
    assertEquals(15.0, view.weightG, 1e-9)
    assertEquals(15.0, view.usableG!!, 1e-9)
  }

  @Test
  fun `the objective is the recipe dose or the free dose`() {
    assertEquals(16.0, weighObjectiveG(ScaleUiState(), 16.0)!!, 1e-9)
  }
}
