package dev.josueamaya.pourline.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** El ajuste del aviso del espresso (SPEC-015), sin Android: con `FakeSharedPreferences`. */
class BrewSettingsTest {

  private val prefs = FakeSharedPreferences()

  @Test
  fun `the espresso alert defaults to 2 g`() {
    assertEquals(2.0, BrewSettings(prefs).espressoAlertOffsetG.value, 0.0)
    assertEquals(2.0, BrewSettings.DEFAULT_ESPRESSO_ALERT_G, 0.0)
    assertFalse(prefs.values.containsKey(BrewSettings.KEY_ESPRESSO_ALERT))
  }

  @Test
  fun `only 0 to 5 g in 0_5 g steps are accepted`() {
    val settings = BrewSettings(prefs)
    assertEquals((0..10).map { it / 2.0 }, BrewSettings.ESPRESSO_ALERT_ALLOWED)

    for (grams in BrewSettings.ESPRESSO_ALERT_ALLOWED) {
      settings.setEspressoAlertOffsetG(grams)
      assertEquals(grams, settings.espressoAlertOffsetG.value, 0.0)
      assertEquals(grams, BrewSettings(prefs).espressoAlertOffsetG.value, 0.0)
    }

    settings.setEspressoAlertOffsetG(3.0)
    for (rejected in listOf(-0.5, 0.25, 1.1, 5.5, 6.0, Double.NaN)) {
      settings.setEspressoAlertOffsetG(rejected)
      assertEquals("$rejected", 3.0, settings.espressoAlertOffsetG.value, 0.0)
    }
    assertEquals(3.0, BrewSettings(prefs).espressoAlertOffsetG.value, 0.0)
  }

  @Test
  fun `a stored value outside the list reads as the default`() {
    for (stored in listOf(-1f, 0.3f, 5.5f, 99f)) {
      prefs.values[BrewSettings.KEY_ESPRESSO_ALERT] = stored
      assertEquals("$stored", 2.0, BrewSettings(prefs).espressoAlertOffsetG.value, 0.0)
    }
    // Un tipo distinto del esperado tampoco lanza.
    prefs.values[BrewSettings.KEY_ESPRESSO_ALERT] = "dos"
    assertEquals(2.0, BrewSettings(prefs).espressoAlertOffsetG.value, 0.0)
  }
}
