package dev.josueamaya.pourline.brew

/**
 * El objetivo de un espresso (SPEC-015): el rendimiento en gramos y el rango de tiempo del shot en segundos. Los tres son
 * opcionales; el rango tiene los dos extremos o ninguno.
 */
data class EspressoTarget(val yieldG: Double?, val timeMinS: Int?, val timeMaxS: Int?)

/** Dónde está un shot (SPEC-015 §3.3). `CANCELLED` es un shot que no se guarda. */
enum class EspressoPhase { ARMED, PUMPING, EXTRACTING, FINISHED, CANCELLED }

/**
 * Lo que publica `EspressoSession`. [brew] es el [BrewState] de siempre, para que la sesión, el guardado y la gráfica no
 * cambien de tipo: `ARMED` y `CANCELLED` son `Armed`, `PUMPING` y `EXTRACTING` son `Active` y `FINISHED` es `Finished`.
 */
data class EspressoState(
  val phase: EspressoPhase,
  val brew: BrewState,
  /** Tiempo desde t0 hasta las primeras gotas; `null` hasta que se detectan. */
  val firstDropMs: Long?,
  /** El aviso del objetivo ya sonó en este shot. */
  val alertFired: Boolean,
) {
  companion object {
    val Initial = EspressoState(EspressoPhase.ARMED, BrewState.Initial, firstDropMs = null, alertFired = false)
  }
}

/** El tiempo del shot frente al rango objetivo. */
enum class ShotResult { IN_RANGE, SHORT, LONG }

/**
 * Compara los segundos enteros del shot (el tiempo se muestra truncado) con el rango, inclusivo. `null` sin rango.
 */
fun shotResult(totalTimeMs: Long, minS: Int?, maxS: Int?): ShotResult? {
  if (minS == null || maxS == null) return null
  val seconds = totalTimeMs / 1_000
  return when {
    seconds < minS -> ShotResult.SHORT
    seconds > maxS -> ShotResult.LONG
    else -> ShotResult.IN_RANGE
  }
}
