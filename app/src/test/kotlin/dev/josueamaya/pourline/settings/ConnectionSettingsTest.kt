package dev.josueamaya.pourline.settings

import dev.josueamaya.pourline.protocol.ScaleModel
import dev.josueamaya.pourline.session.RememberedScale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** El modo de báscula: lo elegido manda y, sin elegir, depende de si hay una báscula recordada. */
class ConnectionSettingsTest {

  private val prefs = FakeSharedPreferences()

  @Test
  fun `without a choice nor a remembered scale it brews without a scale`() {
    assertFalse(ConnectionSettings(prefs).useScale.value)
  }

  @Test
  fun `without a choice a remembered scale means brewing with it`() {
    ConnectionSettings(prefs).remember(RememberedScale("AA:BB", "DOT"))

    assertTrue(ConnectionSettings(prefs).useScale.value)
  }

  @Test
  fun `the choice is published, saved and wins over the remembered scale`() {
    val settings = ConnectionSettings(prefs)
    settings.remember(RememberedScale("AA:BB", "DOT"))

    settings.setUseScale(false)

    assertFalse(settings.useScale.value)
    assertEquals(false, prefs.values[ConnectionSettings.KEY_USE_SCALE])
    assertFalse(ConnectionSettings(prefs).useScale.value)
  }

  @Test
  fun `the mode counts as chosen only once it is set, also after a restart`() {
    val settings = ConnectionSettings(prefs)
    assertFalse(settings.scaleModeChosen.value)

    settings.setUseScale(true)

    assertTrue(settings.scaleModeChosen.value)
    assertTrue(ConnectionSettings(prefs).scaleModeChosen.value)
  }

  @Test
  fun `the remembered scale keeps model, firmware and serial number across instances`() {
    val full = RememberedScale("AA:BB", "DOT", ScaleModel.DOT, "1.2.3", "SN-42")
    ConnectionSettings(prefs).remember(full)

    assertEquals(full, ConnectionSettings(prefs).lastScale.value)
  }

  @Test
  fun `missing fields are read as null and an unknown model as null`() {
    prefs.values[ConnectionSettings.KEY_ADDRESS] = "AA:BB"
    prefs.values[ConnectionSettings.KEY_NAME] = "DOT"
    assertEquals(RememberedScale("AA:BB", "DOT"), ConnectionSettings(prefs).lastScale.value)

    prefs.values[ConnectionSettings.KEY_MODEL] = "NO_EXISTE"
    prefs.values[ConnectionSettings.KEY_SERIAL] = "SN-1"
    val read = ConnectionSettings(prefs).lastScale.value
    assertNull(read?.model)
    assertNull(read?.firmware)
    assertEquals("SN-1", read?.serialNumber)
  }

  @Test
  fun `remembering without the new fields removes them`() {
    val settings = ConnectionSettings(prefs)
    settings.remember(RememberedScale("AA:BB", "DOT", ScaleModel.DOT, "1.2.3", "SN-42"))

    settings.remember(RememberedScale("AA:BB", "DOT"))

    assertFalse(prefs.values.containsKey(ConnectionSettings.KEY_MODEL))
    assertFalse(prefs.values.containsKey(ConnectionSettings.KEY_FIRMWARE))
    assertFalse(prefs.values.containsKey(ConnectionSettings.KEY_SERIAL))
    assertEquals(RememberedScale("AA:BB", "DOT"), ConnectionSettings(prefs).lastScale.value)
  }

  @Test
  fun `forget removes the whole remembered scale and keeps the scale mode`() {
    val settings = ConnectionSettings(prefs)
    settings.remember(RememberedScale("AA:BB", "DOT", ScaleModel.DOT, "1.2.3", "SN-42"))
    settings.setUseScale(true)

    settings.forget()

    assertNull(settings.lastScale.value)
    assertNull(ConnectionSettings(prefs).lastScale.value)
    assertEquals(setOf(ConnectionSettings.KEY_USE_SCALE), prefs.values.keys)
    assertTrue(settings.useScale.value)
    assertTrue(ConnectionSettings(prefs).scaleModeChosen.value)
  }

  @Test
  fun `forget without a chosen mode keeps the inferred mode after a restart without marking it chosen`() {
    val settings = ConnectionSettings(prefs)
    settings.remember(RememberedScale("AA:BB", "DOT"))
    assertTrue(ConnectionSettings(prefs).useScale.value)

    settings.forget()

    val restarted = ConnectionSettings(prefs)
    assertNull(restarted.lastScale.value)
    assertTrue("olvidar no pasa a «Sin báscula»", restarted.useScale.value)
    assertFalse(restarted.scaleModeChosen.value)
  }
}
