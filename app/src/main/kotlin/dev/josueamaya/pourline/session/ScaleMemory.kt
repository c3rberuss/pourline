package dev.josueamaya.pourline.session

import dev.josueamaya.pourline.protocol.ScaleModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * La última báscula real que llegó a `Ready`. El modelo, el firmware y el número de serie se conocen cuando llegan las
 * respuestas del handshake, y se muestran en Ajustes > Mi báscula aunque ahora no haya conexión. No viajan en la copia
 * de seguridad.
 */
data class RememberedScale(
  val address: String,
  val name: String,
  val model: ScaleModel? = null,
  val firmware: String? = null,
  val serialNumber: String? = null,
)

/** Dónde se recuerda la última báscula real. Lo implementa `ConnectionSettings`; en los tests, un falso. */
interface ScaleMemory {
  val lastScale: StateFlow<RememberedScale?>

  fun remember(scale: RememberedScale)

  /** Borra la báscula recordada entera (Ajustes > Mi báscula > Olvidar). El modo con o sin báscula no cambia. */
  fun forget()
}

/** Sin memoria: el valor por defecto del gestor. */
object NoScaleMemory : ScaleMemory {
  override val lastScale: StateFlow<RememberedScale?> = MutableStateFlow(null)

  override fun remember(scale: RememberedScale) = Unit

  override fun forget() = Unit
}
