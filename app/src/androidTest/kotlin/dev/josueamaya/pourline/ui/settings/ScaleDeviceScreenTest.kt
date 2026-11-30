package dev.josueamaya.pourline.ui.settings

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.platform.app.InstrumentationRegistry
import dev.josueamaya.pourline.R
import dev.josueamaya.pourline.protocol.ScaleModel
import dev.josueamaya.pourline.protocol.WeightUnit
import dev.josueamaya.pourline.scale.ConnectionState
import dev.josueamaya.pourline.session.BrewPlan
import dev.josueamaya.pourline.session.DeviceSetting
import dev.josueamaya.pourline.session.Precision
import dev.josueamaya.pourline.session.RememberedScale
import dev.josueamaya.pourline.session.ScaleTarget
import dev.josueamaya.pourline.session.Sensitivity
import dev.josueamaya.pourline.settings.ExperienceMode
import dev.josueamaya.pourline.sim.SimulatedScaleConnection
import dev.josueamaya.pourline.ui.TestApp
import dev.josueamaya.pourline.ui.TestAppDependencies
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * Ajustes > Mi báscula con la báscula simulada (SPEC-013 §5): se llega desde Preparar por el icono de ajustes y la fila
 * "Mi báscula", como el usuario. Los textos esperados salen de `getString`, así que valen en cualquier idioma del emulador.
 */
class ScaleDeviceScreenTest {
  @get:Rule
  val rule = createComposeRule()

  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private lateinit var env: TestAppDependencies

  private val simulated get() = ScaleTarget.Simulated(context.getString(R.string.scale_simulation))
  private val realTarget = ScaleTarget.Real("AA:BB:CC:DD:EE:FF", "DOT-A1B2")

  @Before
  fun setUp() {
    env = TestAppDependencies(context)
    env.skipOnboarding()
  }

  @After
  fun tearDown() = env.close()

  private fun show() = rule.setContent { TestApp(env) }

  private fun exists(tag: String) = rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

  private fun waitFor(tag: String) = rule.waitUntil(10_000) { exists(tag) }

  private fun waitForText(tag: String, text: String) =
    rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag(tag) and hasText(text)).fetchSemanticsNodes().isNotEmpty() }

  /** Conecta [target] (la conexión "real" también es una simulada) y espera a `Ready` y a las respuestas del handshake. */
  private fun connect(target: ScaleTarget) {
    rule.runOnUiThread { env.scaleSession.connect(target) }
    rule.waitUntil(10_000) { env.scaleSession.ui.value.connection == ConnectionState.Ready }
    rule.waitUntil(10_000) { env.scaleSession.deviceSettings.value.standbyMinutes is DeviceSetting.Known }
  }

  private fun openMyScale() {
    rule.onNodeWithTag("prepare_settings").performClick()
    rule.onNodeWithTag("settings_scale_device").performScrollTo().performClick()
    rule.waitUntil(10_000) { exists("scale_device_connected") || exists("scale_device_offline") || exists("scale_device_none") }
  }

  private fun showConnectedSimulated() {
    show()
    connect(simulated)
    openMyScale()
    waitFor("scale_device_connected")
  }

  private fun clickOption(controlTag: String, label: String) {
    rule.onNode(hasText(label) and hasAnyAncestor(hasTestTag(controlTag))).performScrollTo().performClick()
  }

  private val settings get() = env.scaleSession.deviceSettings.value

  @Test
  fun opensFromSettingsAndShowsTheSimulatedScaleInfo() {
    showConnectedSimulated()

    waitForText("scale_device_name", "DOT simulada")
    rule.onNodeWithTag("scale_device_model").assertTextEquals(ScaleModel.DOT.displayName)
    waitForText("scale_device_firmware", "SIM-1.0")
    waitForText("scale_device_serial", SimulatedScaleConnection.SERIAL)
    waitForText("scale_device_battery", context.getString(R.string.scale_battery_short, 87))
  }

  @Test
  fun changingSoundStandbyAndUnitIsReflected() {
    showConnectedSimulated()

    // Sonido: de encendido a apagado.
    rule.onNodeWithTag("scale_device_sound").performScrollTo().performClick()
    rule.waitUntil(10_000) { settings.sound == DeviceSetting.Known(false) }
    rule.onNodeWithTag("scale_device_sound").assertIsOff()

    // Auto-apagado: de 10 a 30 min.
    rule.onNodeWithTag("scale_device_standby").performScrollTo().performClick()
    rule.onNodeWithText(context.getString(R.string.scale_device_standby_value, 30)).performClick()
    rule.waitUntil(10_000) { settings.standbyMinutes == DeviceSetting.Known(30) }
    rule.waitUntil(10_000) { rule.onAllNodes(hasText(context.getString(R.string.scale_device_standby_value, 30))).fetchSemanticsNodes().isNotEmpty() }

    // Unidad: de gramos a onzas.
    clickOption("scale_device_unit", WeightUnit.OUNCES.symbol)
    rule.waitUntil(10_000) { env.scaleSession.ui.value.unit == WeightUnit.OUNCES }
    assertEquals(WeightUnit.OUNCES, env.scaleSession.ui.value.unit)
  }

  @Test
  fun basicHidesSensitivityAndPrecision() {
    env.experienceSettings.setMode(ExperienceMode.BASIC)
    showConnectedSimulated()

    rule.onNodeWithTag("scale_device_standby").performScrollTo().assertIsEnabled()
    assertFalse(exists("scale_device_sensitivity"))
    assertFalse(exists("scale_device_precision"))
  }

  @Test
  fun expertShowsAndChangesSensitivityAndPrecision() {
    env.experienceSettings.setMode(ExperienceMode.EXPERT)
    showConnectedSimulated()

    rule.onNodeWithTag("scale_device_sensitivity").performScrollTo()
    rule.onNodeWithTag("scale_device_precision").performScrollTo()
    // La simulada parte de sensibilidad media y precisión baja.
    clickOption("scale_device_sensitivity", context.getString(R.string.scale_device_low))
    rule.waitUntil(10_000) { settings.sensitivity == DeviceSetting.Known(Sensitivity.LOW) }
    clickOption("scale_device_precision", context.getString(R.string.scale_device_high))
    rule.waitUntil(10_000) { settings.precision == DeviceSetting.Known(Precision.HIGH) }
  }

  @Test
  fun renamingUpdatesTheName() {
    showConnectedSimulated()

    rule.onNodeWithTag("scale_device_rename").performScrollTo().performClick()
    waitFor("scale_rename_dialog")
    rule.onNodeWithTag("scale_rename_input").performTextReplacement("Mi DOT")
    rule.onNodeWithTag("scale_rename_save").performClick()

    waitForText("scale_device_name", "Mi DOT")
    assertEquals("Mi DOT", env.scaleSession.ui.value.deviceName)
    assertFalse(exists("scale_rename_dialog"))
  }

  @Test
  fun anEmptyOrTooLongNameDisablesSaveAndShowsTheError() {
    showConnectedSimulated()
    rule.onNodeWithTag("scale_device_rename").performScrollTo().performClick()
    waitFor("scale_rename_dialog")

    // Vacío.
    rule.onNodeWithTag("scale_rename_input").performTextReplacement("")
    rule.onNodeWithTag("scale_rename_error").assertTextEquals(context.getString(R.string.scale_device_rename_empty))
    rule.onNodeWithTag("scale_rename_save").assertIsNotEnabled()

    // 21 bytes: uno de más.
    rule.onNodeWithTag("scale_rename_input").performTextReplacement("a".repeat(21))
    rule.onNodeWithTag("scale_rename_error").assertTextEquals(context.getString(R.string.scale_device_rename_too_long))
    rule.onNodeWithTag("scale_rename_save").assertIsNotEnabled()
    rule.onNodeWithTag("scale_rename_counter")
      .assertTextEquals(context.resources.getQuantityString(R.plurals.scale_device_rename_bytes_left, 0, 0))

    // 20 bytes: cabe, con el contador a cero.
    rule.onNodeWithTag("scale_rename_input").performTextReplacement("a".repeat(20))
    assertFalse(exists("scale_rename_error"))
    rule.onNodeWithTag("scale_rename_save").assertIsEnabled()
  }

  @Test
  fun forgettingShowsTheViewWithoutARememberedScale() {
    show()
    connect(realTarget)
    rule.waitUntil(10_000) { env.connectionSettings.lastScale.value != null }
    openMyScale()
    waitFor("scale_device_connected")

    rule.onNodeWithTag("scale_device_forget").performScrollTo().performClick()
    waitFor("scale_forget_dialog")
    rule.onNode(hasTestTag("ant_modal_confirm") and hasAnyAncestor(hasTestTag("scale_forget_dialog"))).performClick()

    waitFor("scale_device_none")
    assertNull(env.connectionSettings.lastScale.value)
    assertNull(env.scaleSession.target.value)
    assertFalse(exists("scale_unpair_notice"))
  }

  @Test
  fun forgettingABondedScaleShowsTheUnpairNotice() {
    env.bluetooth.bonded = true
    show()
    connect(realTarget)
    openMyScale()
    waitFor("scale_device_connected")

    rule.onNodeWithTag("scale_device_forget").performScrollTo().performClick()
    waitFor("scale_forget_dialog")
    rule.onNode(hasTestTag("ant_modal_confirm") and hasAnyAncestor(hasTestTag("scale_forget_dialog"))).performClick()

    waitFor("scale_unpair_notice")
    assertNull(env.connectionSettings.lastScale.value)
  }

  @Test
  fun offlineShowsTheRememberedInfoAndConnects() {
    env.connectionSettings.remember(RememberedScale(realTarget.address, realTarget.name, ScaleModel.DOT, "1.2.3", "SN-42"))
    show()
    openMyScale()

    waitFor("scale_device_offline")
    rule.onNodeWithTag("scale_device_name").assertTextEquals(realTarget.name)
    rule.onNodeWithTag("scale_device_model").assertTextEquals(ScaleModel.DOT.displayName)
    rule.onNodeWithTag("scale_device_firmware").assertTextEquals("1.2.3")
    rule.onNodeWithTag("scale_device_serial").assertTextEquals("SN-42")
    assertFalse("sin conexión no hay batería", exists("scale_device_battery"))

    rule.onNodeWithTag("scale_device_connect").performScrollTo().performClick()

    rule.waitUntil(10_000) { env.scaleSession.ui.value.connection == ConnectionState.Ready }
    assertTrue(realTarget in env.connectionsMade)
    waitFor("scale_device_connected")
  }

  @Test
  fun aBrewInProgressDisablesEverythingWithANote() {
    showConnectedSimulated()
    assertFalse(exists("scale_device_busy"))

    rule.runOnUiThread { env.scaleSession.startSession(BrewPlan(doseG = 15.0, ratio = 16.0)) }

    waitFor("scale_device_busy")
    rule.onNodeWithTag("scale_device_sound").performScrollTo().assertIsNotEnabled()
    rule.onNodeWithTag("scale_device_standby").performScrollTo().assertIsNotEnabled()
    rule.onNodeWithTag("scale_device_rename").performScrollTo().assertIsNotEnabled()
    rule.onNodeWithTag("scale_device_forget").performScrollTo().assertIsNotEnabled()
  }

  @Test
  fun withoutARememberedScaleItInvitesToConnectFromPrepare() {
    show()
    openMyScale()

    waitFor("scale_device_none")
    rule.onNodeWithTag("scale_device_go_prepare").performClick()

    // Preparar es la raíz de la pila: vuelve a verse su icono de ajustes.
    waitFor("prepare_settings")
    assertFalse(exists("scale_device_none"))
  }
}
