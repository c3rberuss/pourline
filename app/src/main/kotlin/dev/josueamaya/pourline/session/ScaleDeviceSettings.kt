package dev.josueamaya.pourline.session

import dev.josueamaya.pourline.protocol.ScaleMessage
import dev.josueamaya.pourline.protocol.WeightUnit

/** Bytes UTF-8 que admite el nombre de la DOT y la Basic 3 en la app oficial. */
const val NAME_MAX_BYTES = 20

/** Con el MTU por defecto (23) la trama del nombre solo lleva 12 bytes (`PROTOCOL.md` §10, `0x0C`). */
const val NAME_MAX_BYTES_DEFAULT_MTU = 12

/** Cómo está un ajuste de la báscula (SPEC-013 §3.3). */
sealed interface DeviceSetting<out T> {
  /** Esperando la lectura: los primeros 3 s tras llegar a `Ready`. */
  data object Reading : DeviceSetting<Nothing>

  /** La báscula no contestó a la lectura: el control se oculta. */
  data object Unsupported : DeviceSetting<Nothing>

  /**
   * El último valor que dio la báscula. [pending] es el valor que se está aplicando y [error] el fallo del último
   * cambio, que sigue hasta el siguiente.
   */
  data class Known<T>(val value: T, val pending: T? = null, val error: SettingError? = null) : DeviceSetting<T>
}

/** Por qué falló un cambio: la báscula lo rechazó o no contestó a tiempo. */
enum class SettingError { REJECTED, NO_RESPONSE }

/** El cambio en curso de un control cuyo valor no vive aquí (la unidad y el nombre están en `ScaleUiState`). */
data class ControlChange<out T>(val pending: T? = null, val error: SettingError? = null)

/** Los ajustes de la báscula conectada. Los de [ScaleUiState] (nombre, modelo, firmware, unidad, batería) no se repiten. */
data class ScaleDeviceSettings(
  val sound: DeviceSetting<Boolean> = DeviceSetting.Reading,
  val sensitivity: DeviceSetting<Sensitivity> = DeviceSetting.Reading,
  val precision: DeviceSetting<Precision> = DeviceSetting.Reading,
  val standbyMinutes: DeviceSetting<Int> = DeviceSetting.Reading,
  val serialNumber: String? = null,
  val unitChange: ControlChange<WeightUnit> = ControlChange(),
  val renameChange: ControlChange<String> = ControlChange(),
  /** El límite de bytes del nombre: [NAME_MAX_BYTES], o [NAME_MAX_BYTES_DEFAULT_MTU] sin MTU negociado. */
  val nameMaxBytes: Int = NAME_MAX_BYTES,
  /** Se está olvidando la báscula: espera el `Ack` de `0x1A`. */
  val forgetting: Boolean = false,
  /** Se está apagando la báscula: espera el `Ack` de `0x0B`. */
  val poweringOff: Boolean = false,
)

/** Sensibilidad: 1 = Alta, 2 = Media, otro = Baja (`DeviceDetailsActivity` de la app oficial). */
enum class Sensitivity(val level: Int) {
  HIGH(1),
  MEDIUM(2),
  LOW(3);

  companion object {
    fun fromLevel(level: Int): Sensitivity = entries.firstOrNull { it.level == level } ?: LOW
  }
}

/** Precisión: 1 = Alta, 10 = Baja. Con otro valor la app oficial ignora la lectura. */
enum class Precision(val value: Int) {
  HIGH(1),
  LOW(10);

  companion object {
    fun fromValue(value: Int): Precision? = entries.firstOrNull { it.value == value }
  }
}

/**
 * Los minutos del auto-apagado que dice la báscula: el primer `u16` son **segundos** y la app oficial muestra
 * `a / 60`. Menos de un minuto no actualiza el control (`null`). El segundo `u16` (`normal_standby`) no se usa.
 */
fun standbyMinutes(message: ScaleMessage.StandbyTime): Int? = (message.first / 60).takeIf { it >= 1 }

/** El resultado de comprobar un nombre: [name] es el texto recortado y [bytes] su tamaño UTF-8. */
data class ScaleNameCheck(val name: String, val bytes: Int, val maxBytes: Int, val error: NameError?) {
  val remaining: Int get() = maxBytes - bytes
}

enum class NameError { EMPTY, TOO_LONG }

/** Recorta [text] y comprueba que no esté vacío ni pase de [maxBytes] bytes UTF-8. */
fun checkScaleName(text: String, maxBytes: Int): ScaleNameCheck {
  val name = text.trim()
  val bytes = name.encodeToByteArray().size
  val error = when {
    name.isEmpty() -> NameError.EMPTY
    bytes > maxBytes -> NameError.TOO_LONG
    else -> null
  }
  return ScaleNameCheck(name, bytes, maxBytes, error)
}
