package dev.josueamaya.pourline.brew

/** Constantes de la sesión. Son valores iniciales que se calibrarán con la báscula física. */
data class BrewConfig(
  /** Umbral de vertido (el mismo que usa la app oficial). */
  val pourThresholdGps: Double = 0.5,
  /** Tiempo continuo sobre el umbral para confirmar el inicio. */
  val pourConfirmMs: Long = 500,
  /** Tiempo bajo el umbral para cerrar un vertido. */
  val pourGapMs: Long = 2_000,
  /** Ventana móvil de la métrica. */
  val stabilityWindowMs: Long = 3_000,
  /** Rampa inicial de cada vertido, excluida de la métrica. */
  val stabilityRampMs: Long = 1_000,
  /** Datos mínimos en la ventana para dar puntuación. */
  val stabilityMinWindowMs: Long = 1_000,
  /** CV con el que la puntuación llega a 0. */
  val cvZeroScore: Double = 0.5,
  val levelStableMin: Int = 75,
  val levelIrregularMin: Int = 50,
  val maxDurationMs: Long = 900_000,
  /** Tope del Δt con el que pesa una muestra en las métricas ponderadas. */
  val maxSampleGapMs: Long = 500,
  /** Por debajo de este peso (g) una muestra es inválida; el ruido cercano a 0 tras una tara no cuenta. */
  val negativeWeightToleranceG: Double = 1.0,
  /**
   * Fracción del peso del gotero más la dosis que debe caer la lectura, desde la última lectura estable, para que sea
   * un posible levantamiento del gotero (SPEC-014). A calibrar con la DOT.
   */
  val liftDropShare: Double = 0.7,
  /** Tiempo que la lectura debe mantenerse estable tras la caída para confirmar el levantamiento. */
  val liftStableMs: Long = 2_000,
  /** Variación máxima (g) de las lecturas dentro de una ventana estable del levantamiento. */
  val liftToleranceG: Double = 0.3,
  /**
   * Agua vertida, como fracción del agua objetivo, desde la que un levantamiento se confirma con [liftStableMs]. Por
   * debajo (p. ej. al remover el gotero en el bloom) necesita [liftEarlyStableMs].
   */
  val liftMinWaterShare: Double = 0.8,
  /** Tiempo estable que confirma un levantamiento antes de [liftMinWaterShare] del agua objetivo. */
  val liftEarlyStableMs: Long = 20_000,
  /**
   * Con el gotero capturado, la inactividad solo termina la sesión tras este tiempo sin verter (o `autoFinishMs` si es
   * mayor): es el respaldo si no se detecta el levantamiento, más largo que cualquier drawdown.
   */
  val dripperInactivityMs: Long = 300_000,
) {
  fun levelOf(score: Int): StabilityLevel = when {
    score >= levelStableMin -> StabilityLevel.STABLE
    score >= levelIrregularMin -> StabilityLevel.IRREGULAR
    else -> StabilityLevel.TURBULENT
  }

  companion object {
    /**
     * Versión de la métrica con la que se calculan y se guardan los resúmenes. Hay que incrementarla
     * cuando cambie cualquier constante que afecte a la estabilidad o al resumen (umbrales, ventana,
     * `cvZeroScore`, niveles...), para que el historial pueda saber con qué versión se puntuó cada
     * preparación.
     */
    const val METRIC_VERSION = 1
  }
}
