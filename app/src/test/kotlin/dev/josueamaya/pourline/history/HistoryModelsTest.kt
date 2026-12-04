package dev.josueamaya.pourline.history

import dev.josueamaya.pourline.grinder.GrindSetting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HistoryModelsTest {

  @Test
  fun `only V60, V60 NEO, Kalita Wave and Origami lift the dripper`() {
    val lifting = BrewMethod.entries.filter { it.liftsDripper }
    assertEquals(listOf(BrewMethod.V60, BrewMethod.V60_NEO, BrewMethod.KALITA_WAVE, BrewMethod.ORIGAMI), lifting)
    assertEquals(lifting.toSet(), DRIPPER_METHODS)
  }

  @Test
  fun `canonicalCoffee reuses the existing spelling ignoring case and accents`() {
    assertEquals("Etiopía", canonicalCoffee("etiopía ", listOf("Kenia", "Etiopía")))
    assertEquals("Etiopía", canonicalCoffee("ETIOPÍA", listOf("Etiopía")))
  }

  @Test
  fun `canonicalCoffee without a match keeps the trimmed input`() {
    assertEquals("Colombia", canonicalCoffee("  Colombia ", listOf("Etiopía")))
    assertEquals("Etiopia", canonicalCoffee("Etiopia", listOf("Etiopía")))
  }

  @Test
  fun `canonicalCoffee of blank text is null`() {
    assertNull(canonicalCoffee("   ", listOf("Etiopía")))
    assertNull(canonicalCoffee(null, emptyList()))
  }

  @Test
  fun `normalized trims texts and turns blanks into null`() {
    val details = BrewDetails(
      name = "  Mañana ",
      coffee = "",
      method = BrewMethod.V60,
      methodOther = "Otro método",
      grind = GrindSetting(1, 21.0, " Acme · 21 clics "),
      waterTempC = 92.5,
      notes = "   ",
    ).normalized()
    assertEquals(BrewDetails("Mañana", null, BrewMethod.V60, null, GrindSetting(1, 21.0, "Acme · 21 clics"), 92.5, null), details)
  }

  @Test
  fun `an empty grind setting normalizes to null`() {
    assertNull(BrewDetails(grind = GrindSetting(null, null, "  ")).normalized().grind)
    // Un molino sin ajuste se conserva.
    assertEquals(GrindSetting(2, null, null), BrewDetails(grind = GrindSetting(2, null, null)).normalized().grind)
  }

  @Test
  fun `normalized keeps methodOther only with OTHER`() {
    assertEquals("Sifón", BrewDetails(method = BrewMethod.OTHER, methodOther = " Sifón ").normalized().methodOther)
    assertNull(BrewDetails(method = null, methodOther = "Sifón").normalized().methodOther)
  }

  @Test
  fun `normalized keeps a rating between 1 and 5 and drops any other`() {
    assertEquals(1, BrewDetails(rating = 1).normalized().rating)
    assertEquals(5, BrewDetails(rating = 5).normalized().rating)
    assertNull(BrewDetails(rating = 0).normalized().rating)
    assertNull(BrewDetails(rating = 6).normalized().rating)
    assertNull(BrewDetails(rating = -3).normalized().rating)
    assertNull(BrewDetails(rating = null).normalized().rating)
  }

  @Test
  fun `preinfusion is kept only for espresso and within 0 to 60 s`() {
    assertEquals(0, BrewDetails(method = BrewMethod.ESPRESSO, preinfusionS = 0).normalized().preinfusionS)
    assertEquals(8, BrewDetails(method = BrewMethod.ESPRESSO, preinfusionS = 8).normalized().preinfusionS)
    assertEquals(60, BrewDetails(method = BrewMethod.ESPRESSO, preinfusionS = 60).normalized().preinfusionS)
    assertNull(BrewDetails(method = BrewMethod.ESPRESSO, preinfusionS = 61).normalized().preinfusionS)
    assertNull(BrewDetails(method = BrewMethod.ESPRESSO, preinfusionS = -1).normalized().preinfusionS)
    assertNull(BrewDetails(method = BrewMethod.V60, preinfusionS = 8).normalized().preinfusionS)
    assertNull(BrewDetails(method = null, preinfusionS = 8).normalized().preinfusionS)
  }
}
