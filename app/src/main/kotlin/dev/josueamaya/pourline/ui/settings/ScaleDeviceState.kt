package dev.josueamaya.pourline.ui.settings

import dev.josueamaya.pourline.protocol.ScaleModel
import dev.josueamaya.pourline.protocol.WeightUnit
import dev.josueamaya.pourline.scale.ConnectionState
import dev.josueamaya.pourline.session.DeviceSetting
import dev.josueamaya.pourline.session.RememberedScale
import dev.josueamaya.pourline.session.ScaleDeviceSettings
import dev.josueamaya.pourline.session.ScaleTarget
import dev.josueamaya.pourline.session.ScaleUiState
import dev.josueamaya.pourline.session.SettingError

/** Qué hace "Conectar" sin conexión: pedir permisos, encender el Bluetooth o conectar (como la tarjeta de Preparar). */
enum class OfflineAction { GRANT, ENABLE, CONNECT }

/** Lo que muestra Mi báscula (SPEC-013 §3.6). */
sealed interface ScaleDeviceView {
  /** La báscula está en `Ready`: información, ajustes y acciones. */
  data class Connected(
    val name: String,
    val model: ScaleModel?,
    val firmware: String?,
    val serial: String?,
    val batteryPercent: Int?,
    val unit: WeightUnit,
    val simulated: Boolean,
    val settings: ScaleDeviceSettings,
    /** Hay una preparación en curso o se está olvidando la báscula: nada se puede cambiar. */
    val busy: Boolean,
  ) : ScaleDeviceView

  /** Sin conexión, pero con una báscula recordada: su última información y el botón de conectar. */
  data class Offline(val scale: RememberedScale, val connecting: Boolean, val action: OfflineAction) : ScaleDeviceView

  /** Sin conexión y sin báscula recordada. */
  data object NoScale : ScaleDeviceView
}

/**
 * La vista para este estado. Con la conexión en `Ready` (también la simulada) es [ScaleDeviceView.Connected], con el
 * nombre que dio la báscula o, si aún no llegó, el del destino. Sin conexión, la báscula recordada decide entre
 * [ScaleDeviceView.Offline] y [ScaleDeviceView.NoScale]; `connecting` solo cuenta si se conecta a esa misma dirección.
 */
fun scaleDeviceView(
  scale: ScaleUiState,
  settings: ScaleDeviceSettings,
  remembered: RememberedScale?,
  target: ScaleTarget?,
  permissions: Boolean,
  bluetoothOn: Boolean,
): ScaleDeviceView {
  if (scale.connection is ConnectionState.Ready) {
    return ScaleDeviceView.Connected(
      name = scale.deviceName ?: target?.name ?: remembered?.name.orEmpty(),
      model = scale.model,
      firmware = scale.firmware,
      serial = settings.serialNumber,
      batteryPercent = scale.batteryPercent,
      unit = scale.unit,
      simulated = scale.isSimulated,
      settings = settings,
      busy = scale.brewInProgress || settings.forgetting,
    )
  }
  if (remembered == null) return ScaleDeviceView.NoScale
  val connecting = scale.connection is ConnectionState.Connecting && target is ScaleTarget.Real && target.address == remembered.address
  val action = when {
    !permissions -> OfflineAction.GRANT
    !bluetoothOn -> OfflineAction.ENABLE
    else -> OfflineAction.CONNECT
  }
  return ScaleDeviceView.Offline(remembered, connecting, action)
}

/** Una opción de la lista del auto-apagado; [current] marca la que no es de la lista fija ("7 min (actual)"). */
data class StandbyOption(val minutes: Int, val current: Boolean)

/** Los minutos de la lista fija del auto-apagado. */
val STANDBY_PRESETS = listOf(3, 5, 10, 15, 30, 60)

/** La lista fija y, si el valor que informa la báscula no está, ese valor marcado como el actual; todo ordenado. */
fun standbyOptions(currentMinutes: Int?): List<StandbyOption> {
  val presets = STANDBY_PRESETS.map { StandbyOption(it, current = false) }
  if (currentMinutes == null || currentMinutes in STANDBY_PRESETS) return presets
  return (presets + StandbyOption(currentMinutes, current = true)).sortedBy { it.minutes }
}

/** Los errores de cambio que aparecen en [new] y no estaban en [old], de los seis controles; cada fallo sale una sola vez. */
fun newSettingErrors(old: ScaleDeviceSettings, new: ScaleDeviceSettings): List<SettingError> {
  fun DeviceSetting<*>.error(): SettingError? = (this as? DeviceSetting.Known<*>)?.error
  val pairs = listOf(
    old.sound.error() to new.sound.error(),
    old.sensitivity.error() to new.sensitivity.error(),
    old.precision.error() to new.precision.error(),
    old.standbyMinutes.error() to new.standbyMinutes.error(),
    old.unitChange.error to new.unitChange.error,
    old.renameChange.error to new.renameChange.error,
  )
  return pairs.mapNotNull { (before, after) -> after?.takeIf { it != before } }
}
