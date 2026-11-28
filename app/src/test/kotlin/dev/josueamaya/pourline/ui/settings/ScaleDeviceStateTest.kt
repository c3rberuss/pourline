package dev.josueamaya.pourline.ui.settings

import dev.josueamaya.pourline.brew.BrewPhase
import dev.josueamaya.pourline.brew.BrewState
import dev.josueamaya.pourline.protocol.ScaleModel
import dev.josueamaya.pourline.protocol.WeightUnit
import dev.josueamaya.pourline.scale.ConnectionState
import dev.josueamaya.pourline.scale.ConnectionStep
import dev.josueamaya.pourline.session.BrewPlan
import dev.josueamaya.pourline.session.ControlChange
import dev.josueamaya.pourline.session.DeviceSetting
import dev.josueamaya.pourline.session.Precision
import dev.josueamaya.pourline.session.RememberedScale
import dev.josueamaya.pourline.session.ScaleDeviceSettings
import dev.josueamaya.pourline.session.ScaleTarget
import dev.josueamaya.pourline.session.ScaleUiState
import dev.josueamaya.pourline.session.Sensitivity
import dev.josueamaya.pourline.session.SettingError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** La vista de Mi báscula, las opciones del auto-apagado y los errores nuevos (SPEC-013 §3.6), sin Android. */
class ScaleDeviceStateTest {

  private val remembered = RememberedScale("AA:BB", "DOT-A1B2", ScaleModel.DOT, "1.2.3", "SN-42")
  private val realTarget = ScaleTarget.Real("AA:BB", "DOT-A1B2")
  private val settings = ScaleDeviceSettings()
  private val ready = ScaleUiState(connection = ConnectionState.Ready)

  private fun view(
    scale: ScaleUiState = ScaleUiState(),
    settings: ScaleDeviceSettings = this.settings,
    remembered: RememberedScale? = null,
    target: ScaleTarget? = null,
    permissions: Boolean = true,
    bluetoothOn: Boolean = true,
  ) = scaleDeviceView(scale, settings, remembered, target, permissions, bluetoothOn)

  @Test
  fun `a ready scale is connected with the name it reported or else the target name`() {
    val named = view(ready.copy(deviceName = "Mi DOT", model = ScaleModel.DOT, firmware = "1.2.3", batteryPercent = 80, unit = WeightUnit.OUNCES), target = realTarget)
    named as ScaleDeviceView.Connected
    assertEquals("Mi DOT", named.name)
    assertEquals(ScaleModel.DOT, named.model)
    assertEquals("1.2.3", named.firmware)
    assertEquals(80, named.batteryPercent)
    assertEquals(WeightUnit.OUNCES, named.unit)
    assertFalse(named.simulated)

    val unnamed = view(ready, settings.copy(serialNumber = "SN-42"), target = realTarget) as ScaleDeviceView.Connected
    assertEquals("DOT-A1B2", unnamed.name)
    assertEquals("SN-42", unnamed.serial)
  }

  @Test
  fun `the simulated scale is connected too`() {
    val simulated = view(ready.copy(isSimulated = true, deviceName = "DOT simulada"), target = ScaleTarget.Simulated("Báscula simulada"))

    assertTrue((simulated as ScaleDeviceView.Connected).simulated)
  }

  @Test
  fun `busy follows a brew in progress or forgetting`() {
    val plan = BrewPlan(doseG = 15.0, ratio = 16.0)

    assertFalse((view(ready) as ScaleDeviceView.Connected).busy)
    assertTrue((view(ready.copy(countdownS = 3)) as ScaleDeviceView.Connected).busy)
    assertTrue((view(ready.copy(plan = plan)) as ScaleDeviceView.Connected).busy)
    assertTrue((view(ready.copy(brew = BrewState(BrewPhase.Active(pouring = true), emptyList(), null, null))) as ScaleDeviceView.Connected).busy)
    assertTrue((view(ready, settings.copy(forgetting = true)) as ScaleDeviceView.Connected).busy)
  }

  @Test
  fun `without a connection a remembered scale is offline`() {
    val idle = view(remembered = remembered, target = realTarget) as ScaleDeviceView.Offline
    assertEquals(remembered, idle.scale)
    assertFalse(idle.connecting)
    assertEquals(OfflineAction.CONNECT, idle.action)

    // Fallo o pérdida de la conexión: sigue sin conexión.
    assertFalse((view(ScaleUiState(connection = ConnectionState.Failed("x")), remembered = remembered, target = realTarget) as ScaleDeviceView.Offline).connecting)
  }

  @Test
  fun `connecting counts only for the remembered scale`() {
    val connecting = ScaleUiState(connection = ConnectionState.Connecting(ConnectionStep.CONNECTING))

    assertTrue((view(connecting, remembered = remembered, target = realTarget) as ScaleDeviceView.Offline).connecting)
    assertFalse((view(connecting, remembered = remembered, target = ScaleTarget.Real("11:22", "Otra")) as ScaleDeviceView.Offline).connecting)
    assertFalse((view(connecting, remembered = remembered, target = ScaleTarget.Simulated("sim")) as ScaleDeviceView.Offline).connecting)
  }

  @Test
  fun `without a remembered scale there is nothing to show`() {
    assertEquals(ScaleDeviceView.NoScale, view())
    assertEquals(ScaleDeviceView.NoScale, view(target = realTarget))
    assertEquals(ScaleDeviceView.NoScale, view(ScaleUiState(connection = ConnectionState.Connecting(ConnectionStep.CONNECTING)), target = ScaleTarget.Simulated("sim")))
  }

  @Test
  fun `the offline button asks for permissions, then Bluetooth, then connects`() {
    fun action(permissions: Boolean, bluetoothOn: Boolean) =
      (view(remembered = remembered, permissions = permissions, bluetoothOn = bluetoothOn) as ScaleDeviceView.Offline).action

    assertEquals(OfflineAction.GRANT, action(permissions = false, bluetoothOn = true))
    assertEquals(OfflineAction.GRANT, action(permissions = false, bluetoothOn = false))
    assertEquals(OfflineAction.ENABLE, action(permissions = true, bluetoothOn = false))
    assertEquals(OfflineAction.CONNECT, action(permissions = true, bluetoothOn = true))
  }

  @Test
  fun `the standby list has the presets and adds the current value when it is not one of them`() {
    val presets = listOf(3, 5, 10, 15, 30, 60)

    assertEquals(presets, standbyOptions(null).map { it.minutes })
    assertTrue(standbyOptions(null).none { it.current })

    assertEquals(presets, standbyOptions(10).map { it.minutes })
    assertTrue(standbyOptions(10).none { it.current })

    val seven = standbyOptions(7)
    assertEquals(listOf(3, 5, 7, 10, 15, 30, 60), seven.map { it.minutes })
    assertEquals(listOf(7), seven.filter { it.current }.map { it.minutes })

    val ninety = standbyOptions(90)
    assertEquals(presets + 90, ninety.map { it.minutes })
    assertEquals(StandbyOption(90, current = true), ninety.last())
  }

  private fun known(error: SettingError?) = DeviceSetting.Known(true, error = error)

  @Test
  fun `a new error comes out once, also when it stays and when it is set again`() {
    val clean = settings.copy(sound = DeviceSetting.Known(true))
    val failed = settings.copy(sound = known(SettingError.REJECTED))
    val applying = settings.copy(sound = DeviceSetting.Known(true, pending = false))

    assertEquals(listOf(SettingError.REJECTED), newSettingErrors(clean, failed))
    assertEquals("el mismo error que sigue no repite", emptyList<SettingError>(), newSettingErrors(failed, failed))
    assertEquals(emptyList<SettingError>(), newSettingErrors(failed, clean))
    // Borrado (al empezar otro cambio) y vuelto a poner: sale otra vez.
    assertEquals(emptyList<SettingError>(), newSettingErrors(failed, applying))
    assertEquals(listOf(SettingError.REJECTED), newSettingErrors(applying, failed))
    // Otro error en el mismo control también cuenta.
    assertEquals(listOf(SettingError.NO_RESPONSE), newSettingErrors(failed, settings.copy(sound = known(SettingError.NO_RESPONSE))))
  }

  @Test
  fun `every one of the six controls reports its error`() {
    val failures = listOf(
      settings.copy(sound = DeviceSetting.Known(true, error = SettingError.REJECTED)),
      settings.copy(sensitivity = DeviceSetting.Known(Sensitivity.LOW, error = SettingError.NO_RESPONSE)),
      settings.copy(precision = DeviceSetting.Known(Precision.LOW, error = SettingError.REJECTED)),
      settings.copy(standbyMinutes = DeviceSetting.Known(5, error = SettingError.NO_RESPONSE)),
      settings.copy(unitChange = ControlChange(error = SettingError.REJECTED)),
      settings.copy(renameChange = ControlChange(error = SettingError.NO_RESPONSE)),
    )
    val expected = listOf(
      SettingError.REJECTED, SettingError.NO_RESPONSE, SettingError.REJECTED,
      SettingError.NO_RESPONSE, SettingError.REJECTED, SettingError.NO_RESPONSE,
    )

    failures.zip(expected).forEach { (failed, error) -> assertEquals(listOf(error), newSettingErrors(settings, failed)) }
    // Un estado sin conocer (Reading/Unsupported) no tiene error.
    assertEquals(emptyList<SettingError>(), newSettingErrors(settings, settings.copy(sound = DeviceSetting.Unsupported)))
    // Varios a la vez salen todos.
    val all = ScaleDeviceSettings(
      sound = DeviceSetting.Known(true, error = SettingError.REJECTED),
      sensitivity = DeviceSetting.Known(Sensitivity.LOW, error = SettingError.REJECTED),
      precision = DeviceSetting.Known(Precision.LOW, error = SettingError.REJECTED),
      standbyMinutes = DeviceSetting.Known(5, error = SettingError.REJECTED),
      unitChange = ControlChange(error = SettingError.REJECTED),
      renameChange = ControlChange(error = SettingError.REJECTED),
    )
    assertEquals(6, newSettingErrors(settings, all).size)
  }
}
