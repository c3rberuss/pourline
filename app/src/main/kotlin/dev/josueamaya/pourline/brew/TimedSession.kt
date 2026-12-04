package dev.josueamaya.pourline.brew

/**
 * Las cantidades del plan de una preparación sin báscula (SPEC-007 §3.5): lo que se guarda en lugar de lo medido.
 * Con receta salen de la receta escalada; sin ella, de la dosis y el ratio de Preparar. [doseG] es `null` si la
 * referencia no tiene dosis.
 */
data class PlannedAmounts(val doseG: Double?, val waterG: Double) {
  /** `waterG / doseG`; `null` sin dosis o con el agua (el rendimiento de un espresso) vacía (`<= 0`, SPEC-015). */
  val ratio: Double? get() = doseG?.takeIf { it > 0 && waterG > 0 }?.let { waterG / it }
}

/**
 * Sesión cronometrada, sin báscula (SPEC-007): Armada → Activa → Terminada, guiada solo por el reloj. Publica los
 * mismos [BrewState] y emite los mismos [BrewEffect.Finished] que [BrewSession], pero sin muestras ni estabilidad, y
 * nunca emite los efectos del temporizador de la báscula.
 *
 * En modo espresso (SPEC-015) el tope es [EspressoConfig.maxDurationMs] y se puede anotar una vez el instante de las
 * primeras gotas ([firstDrop]).
 *
 * El tiempo se inyecta en cada llamada (`nowMs`, reloj monotónico). No es thread-safe: se llama siempre desde el
 * hilo principal.
 */
class TimedSession(
  private val config: BrewConfig = BrewConfig(),
  private val espressoConfig: EspressoConfig = EspressoConfig(),
) {

  /** Estado publicado. Es la misma instancia mientras nada cambie. */
  var state: BrewState = BrewState.Initial
    private set

  private var amounts: PlannedAmounts? = null
  private var t0 = 0L
  private var espresso = false

  /** Tiempo desde t0 hasta las primeras gotas, si se anotaron (solo en modo espresso). */
  var firstDropMs: Long? = null
    private set

  private val maxDurationMs: Long get() = if (espresso) espressoConfig.maxDurationMs else config.maxDurationMs

  /** Deja la sesión en `Armed` con las cantidades del plan; [espresso] activa el modo de espresso. Se ignora en `Active`. */
  fun arm(amounts: PlannedAmounts, espresso: Boolean = false) {
    if (state.phase is BrewPhase.Active) return
    this.amounts = amounts
    this.espresso = espresso
    firstDropMs = null
    state = BrewState.Initial
  }

  /** `Armed` → `Active` con t0 = [nowMs]. Se ignora sin [arm] o fuera de `Armed`. */
  fun start(nowMs: Long): List<BrewEffect> {
    if (amounts == null || state.phase != BrewPhase.Armed) return emptyList()
    t0 = nowMs
    state = state.copy(phase = BrewPhase.Active(pouring = false), t0MonoMs = nowMs)
    return emptyList()
  }

  /**
   * Anota las primeras gotas (modo espresso): solo una vez y solo en `Active`. Devuelve `true` si las anotó; no cambia el
   * estado publicado.
   */
  fun firstDrop(nowMs: Long): Boolean {
    if (!espresso || state.phase !is BrewPhase.Active || firstDropMs != null) return false
    firstDropMs = (nowMs - t0).coerceIn(0, maxDurationMs)
    return true
  }

  /** Termina por el tope de duración ([BrewConfig.maxDurationMs], o [EspressoConfig.maxDurationMs] en espresso) si se ha cumplido. */
  fun tick(nowMs: Long): List<BrewEffect> {
    if (state.phase !is BrewPhase.Active) return emptyList()
    return if (nowMs - t0 >= maxDurationMs) finishWith(FinishReason.MAX_DURATION, maxDurationMs) else emptyList()
  }

  /** `Active` → `Finished`. Solo vale [FinishReason.MANUAL] o [FinishReason.MAX_DURATION]. */
  fun finish(nowMs: Long, reason: FinishReason = FinishReason.MANUAL): List<BrewEffect> {
    require(reason == FinishReason.MANUAL || reason == FinishReason.MAX_DURATION) { "Motivo no válido sin báscula: $reason" }
    if (state.phase !is BrewPhase.Active) return emptyList()
    val total = if (reason == FinishReason.MAX_DURATION) maxDurationMs else (nowMs - t0).coerceIn(0, maxDurationMs)
    return finishWith(reason, total)
  }

  /** Vuelve a `Armed` con las mismas cantidades, sin emitir nada. */
  fun discard(): List<BrewEffect> {
    if (amounts != null) {
      state = BrewState.Initial
      firstDropMs = null
    }
    return emptyList()
  }

  private fun finishWith(reason: FinishReason, totalTimeMs: Long): List<BrewEffect> {
    val planned = amounts ?: return emptyList()
    val summary = BrewSummary(
      totalTimeMs = totalTimeMs,
      totalWaterG = planned.waterG,
      avgFlowGps = 0.0,
      maxFlowGps = 0.0,
      stabilityScore = null,
      stabilityLevel = null,
      levelShare = emptyMap(),
      pours = emptyList(),
      finalRatio = planned.ratio,
      reason = reason,
      interrupted = false,
    )
    state = state.copy(phase = BrewPhase.Finished(summary, rearmed = false, pourIgnored = false), t0MonoMs = t0)
    return listOf(BrewEffect.Finished(FinishedBrew(t0, emptyList(), summary, planned.doseG, firstDropMs)))
  }
}
