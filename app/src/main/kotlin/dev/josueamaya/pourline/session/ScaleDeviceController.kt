package dev.josueamaya.pourline.session

import dev.josueamaya.pourline.protocol.ScaleMessage
import dev.josueamaya.pourline.protocol.ScaleModel
import dev.josueamaya.pourline.protocol.WeightUnit
import dev.josueamaya.pourline.scale.RequestResult
import dev.josueamaya.pourline.scale.cleanDeviceText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Plazo tras `Ready` para que lleguen las lecturas del handshake; pasado, el ajuste sin valor es `Unsupported`. */
const val UNSUPPORTED_AFTER_MS = 3_000L

/** Los controles de Mi báscula que cambian algo en la báscula. */
internal enum class DeviceControl { SOUND, SENSITIVITY, PRECISION, STANDBY, UNIT, NAME }

/**
 * La máquina de estados de los ajustes de la báscula (SPEC-013 §3.3). La lleva [ScaleSessionManager], que le reenvía
 * lo que pasa en la conexión; vive aparte para probarse sin tocar la sesión. Se toca solo desde el hilo del gestor.
 */
internal class ScaleDeviceController(
  private val scope: CoroutineScope,
  private val unsupportedAfterMs: Long = UNSUPPORTED_AFTER_MS,
) {
  private val _settings = MutableStateFlow(ScaleDeviceSettings())
  val settings: StateFlow<ScaleDeviceSettings> = _settings.asStateFlow()

  /**
   * Cada cambio fallido, una vez: el aviso no se deduce comparando [settings], porque un `StateFlow` se salta estados
   * intermedios y dos fallos seguidos del mismo control se verían como uno solo.
   */
  private val _errors = MutableSharedFlow<SettingError>(extraBufferCapacity = 16)
  val errors: SharedFlow<SettingError> = _errors.asSharedFlow()

  private var unsupportedJob: Job? = null

  /** Sube con cada conexión nueva ([reset]): un cambio empezado en una conexión anterior no toca el estado de la nueva. */
  private var generation = 0

  /** Una conexión nueva: todo vuelve a "leyendo". */
  fun reset() {
    generation++
    unsupportedJob?.cancel()
    unsupportedJob = null
    _settings.value = ScaleDeviceSettings()
  }

  /** La conexión llegó a `Ready`: fija el límite del nombre y arranca el plazo de las lecturas. */
  fun onReady(mtuNegotiated: Boolean) {
    _settings.update { it.copy(nameMaxBytes = if (mtuNegotiated) NAME_MAX_BYTES else NAME_MAX_BYTES_DEFAULT_MTU) }
    unsupportedJob?.cancel()
    unsupportedJob = scope.launch {
      delay(unsupportedAfterMs)
      _settings.update {
        it.copy(
          sound = it.sound.unlessAnswered(),
          sensitivity = it.sensitivity.unlessAnswered(),
          precision = it.precision.unlessAnswered(),
          standbyMinutes = it.standbyMinutes.unlessAnswered(),
        )
      }
    }
  }

  /** Se perdió una conexión que estaba en `Ready`: los cambios pendientes se borran sin error. */
  fun onLost() {
    unsupportedJob?.cancel()
    unsupportedJob = null
    _settings.update {
      it.copy(
        sound = it.sound.withChange(null, null),
        sensitivity = it.sensitivity.withChange(null, null),
        precision = it.precision.withChange(null, null),
        standbyMinutes = it.standbyMinutes.withChange(null, null),
        unitChange = ControlChange(),
        renameChange = ControlChange(),
      )
    }
  }

  /**
   * Un valor que llega, sea respuesta o notificación espontánea: pasa a `Known` y conserva el cambio que hubiera en
   * curso. Una lectura que la app oficial ignoraría (precisión desconocida, menos de un minuto) deja el ajuste como estaba.
   */
  fun onMessage(message: ScaleMessage) {
    _settings.update { current ->
      when (message) {
        // La DOT contesta a la lectura de 0x07 pero rechaza la escritura con `Ack(success = false)` (probado el
        // 2026-12-04); la app oficial tampoco lo muestra en la DOT. Su modelo llega antes que el sonido en el handshake.
        is ScaleMessage.Model ->
          if (message.model == ScaleModel.DOT) current.copy(sound = DeviceSetting.Unsupported) else current
        is ScaleMessage.Sound ->
          if (current.sound is DeviceSetting.Unsupported) current else current.copy(sound = current.sound.known(message.enabled))
        is ScaleMessage.Sensitivity -> current.copy(sensitivity = current.sensitivity.known(Sensitivity.fromLevel(message.level)))
        is ScaleMessage.Precision ->
          Precision.fromValue(message.value)?.let { current.copy(precision = current.precision.known(it)) } ?: current
        is ScaleMessage.StandbyTime ->
          standbyMinutes(message)?.let { current.copy(standbyMinutes = current.standbyMinutes.known(it)) } ?: current
        is ScaleMessage.SerialNumber -> cleanDeviceText(message.serial)?.let { current.copy(serialNumber = it) } ?: current
        else -> current
      }
    }
  }

  /**
   * Empieza el cambio de [control] a [pending]: el control pasa a "aplicando" y se borra el error anterior. Devuelve la
   * generación de la conexión, que el llamador comprueba con [isCurrent] antes de aplicar el resultado.
   */
  fun begin(control: DeviceControl, pending: Any): Int {
    _settings.update { it.withControl(control, pending, null) }
    return generation
  }

  /** Si [generation] sigue siendo la de la conexión actual (no hubo [reset] desde [begin]). */
  fun isCurrent(generation: Int): Boolean = generation == this.generation

  /** Termina el cambio de [control] con el [result] de `request()`. */
  fun complete(control: DeviceControl, result: RequestResult) {
    val error = when (result) {
      is RequestResult.Rejected -> SettingError.REJECTED
      is RequestResult.NoResponse -> SettingError.NO_RESPONSE
      // Confirmado: el valor ya pasó por `onMessage`. Desconectado: la pantalla pasa a la vista sin conexión.
      is RequestResult.Confirmed, is RequestResult.Disconnected -> null
    }
    _settings.update { it.withControl(control, null, error) }
    if (error != null) _errors.tryEmit(error)
  }

  fun setForgetting(forgetting: Boolean) {
    _settings.update { it.copy(forgetting = forgetting) }
  }

  fun setPoweringOff(poweringOff: Boolean) {
    _settings.update { it.copy(poweringOff = poweringOff) }
  }

  private fun ScaleDeviceSettings.withControl(control: DeviceControl, pending: Any?, error: SettingError?): ScaleDeviceSettings =
    when (control) {
      DeviceControl.SOUND -> copy(sound = sound.withChange(pending as Boolean?, error))
      DeviceControl.SENSITIVITY -> copy(sensitivity = sensitivity.withChange(pending as Sensitivity?, error))
      DeviceControl.PRECISION -> copy(precision = precision.withChange(pending as Precision?, error))
      DeviceControl.STANDBY -> copy(standbyMinutes = standbyMinutes.withChange(pending as Int?, error))
      DeviceControl.UNIT -> copy(unitChange = ControlChange(pending as WeightUnit?, error))
      DeviceControl.NAME -> copy(renameChange = ControlChange(pending as String?, error))
    }

  private fun <T> DeviceSetting<T>.known(value: T): DeviceSetting<T> =
    if (this is DeviceSetting.Known) copy(value = value) else DeviceSetting.Known(value)

  private fun <T> DeviceSetting<T>.withChange(pending: T?, error: SettingError?): DeviceSetting<T> =
    if (this is DeviceSetting.Known) copy(pending = pending, error = error) else this

  private fun <T> DeviceSetting<T>.unlessAnswered(): DeviceSetting<T> =
    if (this is DeviceSetting.Reading) DeviceSetting.Unsupported else this
}
