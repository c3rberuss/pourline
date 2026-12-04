package dev.josueamaya.pourline.brew

/** Una muestra de la sesión. `tMs` es relativo a t0 (primer instante sobre el umbral). */
data class BrewSample(
  val tMs: Long,
  /** Agua vertida = peso actual − línea base, en gramos. */
  val waterG: Double,
  /** Flujo enviado por la báscula, en g/s. */
  val flowGps: Double,
  /** Puntuación 0-100; `null` si no hay vertido o la ventana es insuficiente. */
  val stability: Int?,
  /** `false` si la muestra estaba fuera de rango o con peso negativo: se dibuja como hueco. */
  val valid: Boolean,
)

enum class StabilityLevel { STABLE, IRREGULAR, TURBULENT }

data class Pour(val index: Int, val startMs: Long, val endMs: Long, val waterG: Double)

/**
 * Por qué terminó una sesión. `FLOW_STOPPED` y `CUP_REMOVED` son del espresso (SPEC-015): el café dejó de caer y se retiró
 * la taza, respectivamente. `DRIPPER_LIFTED`: se levantó el gotero de la jarra y la bebida quedó pesada (SPEC-014).
 */
enum class FinishReason {
  INACTIVITY,
  TIMER_PAUSED,
  TIMER_RESET,
  MANUAL,
  DISCONNECTED,
  MAX_DURATION,
  FLOW_STOPPED,
  CUP_REMOVED,
  DRIPPER_LIFTED,
}

data class BrewSummary(
  val totalTimeMs: Long,
  val totalWaterG: Double,
  /** Promedio ponderado por tiempo, solo durante vertidos. */
  val avgFlowGps: Double,
  val maxFlowGps: Double,
  /** Promedio ponderado por tiempo de las puntuaciones no nulas. */
  val stabilityScore: Int?,
  val stabilityLevel: StabilityLevel?,
  /** Fracción 0..1 del tiempo puntuado (`stability != null`) en cada nivel. */
  val levelShare: Map<StabilityLevel, Double>,
  val pours: List<Pour>,
  /** `totalWaterG / dosis` en gramos; `null` sin dosis. */
  val finalRatio: Double?,
  val reason: FinishReason,
  /** `true` si `reason` es `DISCONNECTED` o `CUP_REMOVED` (SPEC-015). */
  val interrupted: Boolean,
  /** El peso de la bebida en la jarra, en gramos; `null` si no se detectó el levantamiento del gotero (SPEC-014). */
  val beverageG: Double? = null,
)

/** Qué pasó en la detección del levantamiento del gotero (SPEC-014); sirve para calibrarla con la báscula real. */
enum class LiftOutcome { REFERENCE, CANDIDATE, RETURNED, INVALID, CONFIRMED }

/**
 * Un evento de la detección del levantamiento, para el log `BrewLift`. [referenceG] es la última lectura estable,
 * [readingG] la lectura que lo provocó, [thresholdG] la caída necesaria, [beverageG] la bebida calculada (solo con
 * `CONFIRMED` o `INVALID`) y [waterBeforeG] el agua vertida antes de la caída.
 */
data class LiftEvent(
  val outcome: LiftOutcome,
  val tMs: Long,
  val referenceG: Double?,
  val readingG: Double,
  val thresholdG: Double,
  val beverageG: Double? = null,
  val waterBeforeG: Double? = null,
)

sealed interface BrewPhase {
  data object Armed : BrewPhase

  data class Active(val pouring: Boolean) : BrewPhase

  /** `pourIgnored`: se detectó un vertido estando terminada y sin rearmar. */
  data class Finished(val summary: BrewSummary, val rearmed: Boolean, val pourIgnored: Boolean) : BrewPhase
}

data class BrewState(
  val phase: BrewPhase,
  /** Vacía en `Armed` sin sesión previa. */
  val samples: List<BrewSample>,
  val currentStability: Int?,
  val currentLevel: StabilityLevel?,
  /** Reloj monotónico de t0; no es nulo en `Active` ni en `Finished`. Con él el ViewModel calcula `tMs`. */
  val t0MonoMs: Long? = null,
) {
  companion object {
    val Initial = BrewState(BrewPhase.Armed, emptyList(), currentStability = null, currentLevel = null)
  }
}

sealed interface BrewEffect {
  /** El ViewModel envía `ScaleCommands.startTimer()`. */
  data object StartTimer : BrewEffect

  /** El ViewModel envía `ScaleCommands.pauseTimer()`. */
  data object PauseTimer : BrewEffect

  /** El ViewModel envía `ScaleCommands.resetTimer()`. */
  data object ResetTimer : BrewEffect

  /** Se emite una sola vez por sesión, al pasar a Finished. */
  data class Finished(val brew: FinishedBrew) : BrewEffect

  /** Espresso (SPEC-015): el shot se cancela sin guardarse (no cayeron gotas). No va seguido de [Finished]. */
  data class Cancelled(val reason: CancelReason) : BrewEffect

  /** Espresso (SPEC-015): el peso llegó a `objetivo − N`. Suena una sola vez por shot. */
  data object YieldAlert : BrewEffect
}

/** Por qué se canceló un shot de espresso sin primeras gotas. Solo [NO_DROPS] avisa en Preparar. */
enum class CancelReason {
  /** Pasaron `noDropTimeoutMs` desde Iniciar sin gotas. */
  NO_DROPS,

  /** Terminar, salir de la sesión o cerrar la conexión antes de las gotas. */
  MANUAL,

  /** La báscula se desconectó antes de las gotas. */
  DISCONNECTED,
}

/** Lo que el ViewModel necesita para guardar una sesión terminada. */
data class FinishedBrew(
  /** Reloj monotónico de t0, para calcular la hora de pared. */
  val t0MonoMs: Long,
  /** Muestras ya recortadas (D4 de SPEC-001). */
  val samples: List<BrewSample>,
  val summary: BrewSummary,
  val doseG: Double?,
  /** Espresso (SPEC-015): ms desde t0 hasta las primeras gotas; `null` en un filtrado. */
  val firstDropMs: Long? = null,
)
