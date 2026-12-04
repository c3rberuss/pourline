package dev.josueamaya.pourline.brew

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EspressoModelsTest {

  @Test
  fun `shot result compares whole seconds inclusively`() {
    assertEquals(ShotResult.SHORT, shotResult(24_900, 25, 30))
    assertEquals(ShotResult.IN_RANGE, shotResult(25_000, 25, 30))
    assertEquals(ShotResult.IN_RANGE, shotResult(27_500, 25, 30))
    assertEquals(ShotResult.IN_RANGE, shotResult(30_900, 25, 30))
    assertEquals(ShotResult.LONG, shotResult(31_000, 25, 30))
    assertEquals(ShotResult.IN_RANGE, shotResult(25_000, 25, 25))
  }

  @Test
  fun `no range, no result`() {
    assertNull(shotResult(28_000, null, null))
    assertNull(shotResult(28_000, 25, null))
    assertNull(shotResult(28_000, null, 30))
  }
}
