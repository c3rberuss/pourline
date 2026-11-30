package dev.josueamaya.pourline.ui.settings

import dev.josueamaya.pourline.brew.BrewPhase
import dev.josueamaya.pourline.brew.BrewState
import dev.josueamaya.pourline.protocol.ScaleModel
import dev.josueamaya.pourline.protocol.WeightUnit
import dev.josueamaya.pourline.scale.ConnectionState
import dev.josueamaya.pourline.scale.ConnectionStep
import dev.josueamaya.pourline.session.BrewPlan
import dev.josueamaya.pourline.session.RememberedScale
import dev.josueamaya.pourline.session.ScaleDeviceSettings
import dev.josueamaya.pourline.session.ScaleTarget
import dev.josueamaya.pourline.session.ScaleUiState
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
}
