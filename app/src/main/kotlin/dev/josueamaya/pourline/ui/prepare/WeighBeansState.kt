package dev.josueamaya.pourline.ui.prepare

import dev.josueamaya.pourline.brew.toGrams
import dev.josueamaya.pourline.scale.ConnectionState
import dev.josueamaya.pourline.session.ScaleUiState
import dev.josueamaya.pourline.settings.FreeBrewDefaults
import kotlin.math.abs
import kotlin.math.roundToLong

/** Cómo va el peso frente a la dosis objetivo. */
enum class WeighProgress { BELOW, ON_TARGET, ABOVE }

/**
 * Lo que muestra "Pesar granos": el peso de la báscula en gramos y, si Preparar tiene dosis, cuánto falta o sobra.
 *
 * @param weightG el peso actual, en gramos, con un decimal.
 * @param objectiveG la dosis de Preparar (la de la receta, escalada o no, o la libre); `null` si la receta no tiene dosis.
 * @param usableG el peso que "Usar" fijaría como dosis; `null` si no se puede (sin conexión, fuera de rango de la
 *   báscula o fuera del rango de la dosis).
 */
data class WeighBeansView(
  val connected: Boolean,
  val weightG: Double,
  val objectiveG: Double?,
  val usableG: Double?,
) {
  /** Lo que falta (positivo) o sobra (negativo) para la dosis; `null` sin objetivo. */
  val remainingG: Double? get() = objectiveG?.let { round1(it - weightG) }

  /** 0..100 hacia la dosis; `0` sin objetivo. */
  val percent: Float get() = objectiveG?.takeIf { it > 0 }?.let { (weightG / it * 100).toFloat().coerceIn(0f, 100f) } ?: 0f

  val progress: WeighProgress?
    get() {
      val remaining = remainingG ?: return null
      return when {
        abs(remaining) <= ON_TARGET_G -> WeighProgress.ON_TARGET
        remaining > 0 -> WeighProgress.BELOW
        else -> WeighProgress.ABOVE
      }
    }

  companion object {
    /** Margen con el que el peso cuenta como la dosis: la resolución de la báscula. */
    const val ON_TARGET_G = 0.1
  }
}

/** La dosis objetivo de Preparar en gramos: la de la receta (escalada si se escaló), o la libre sin receta. */
fun weighObjectiveG(scale: ScaleUiState, freeDoseG: Double): Double? =
  scale.target?.let { it.scaledDoseG ?: it.nominalDoseG } ?: freeDoseG.takeIf { scale.target == null }

fun weighBeansView(scale: ScaleUiState, objectiveG: Double?): WeighBeansView {
  val connected = scale.connection == ConnectionState.Ready
  val weightG = round1(toGrams(scale.weight, scale.unit))
  val usable = weightG.takeIf { connected && !scale.outOfRange && it in FreeBrewDefaults.MIN_DOSE_G..FreeBrewDefaults.MAX_DOSE_G }
  return WeighBeansView(connected, weightG, objectiveG, usable)
}

private fun round1(value: Double): Double = (value * 10).roundToLong() / 10.0
