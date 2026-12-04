package dev.josueamaya.pourline.brew

import dev.josueamaya.pourline.protocol.ScaleMessage
import dev.josueamaya.pourline.protocol.TimerStatus
import kotlin.math.abs

/**
 * Máquina de estados pura y determinista de una preparación (Armada → Activa → Terminada).
 *
 * El tiempo se inyecta en cada llamada (`nowMs`, reloj monotónico). No es thread-safe: el
 * ViewModel la llama siempre desde el hilo principal.
 *
 * Internamente todo va en gramos y g/s, sea cual sea la unidad de la báscula.
 *
 * Cada método de evento devuelve los [BrewEffect] que el ViewModel debe ejecutar, en orden.
 * La sesión recuerda el último `TimerStatus` recibido (de [onTimer] y del parámetro `timer` de
 * [onWeight]) para decidir si hace falta enviar `startTimer`, `pauseTimer` o `resetTimer`.
 *
 * **Levantamiento del gotero (SPEC-014).** Con [setDripper] (el peso del gotero con el filtro), en `Active` la sesión busca
 * una caída brusca de la lectura (al menos [BrewConfig.liftDropShare] del gotero más la dosis, desde la última lectura
 * estable o desde el máximo de los últimos [BrewConfig.liftStableMs]) que se mantenga estable [BrewConfig.liftStableMs].
 * Si la bebida que deja es válida (entre 0 y el agua vertida), termina con [FinishReason.DRIPPER_LIFTED] en el instante
 * de la caída y guarda la bebida. Con el agua objetivo ([setTargetWater]) y menos de [BrewConfig.liftMinWaterShare] de
 * ella vertida, la caída debe mantenerse [BrewConfig.liftEarlyStableMs]: levantar el gotero un momento a mitad de la
 * preparación (para removerlo o mirar el lecho) no la termina. Con el gotero capturado la inactividad solo termina la sesión tras
 * [BrewConfig.dripperInactivityMs], como respaldo. Cada paso de la detección se informa a [onLift].
 */
class BrewSession(
  private val config: BrewConfig = BrewConfig(),
  private val onLift: (LiftEvent) -> Unit = {},
) {

  /** Estado publicado. Es la misma instancia mientras nada cambie. */
  var state: BrewState = BrewState.Initial
    private set

  private enum class Kind { ARMED, ACTIVE, FINISHED }

  private class RunPoint(val nowMs: Long, val weightG: Double, val flowGps: Double)

  private class OpenPour(val startMs: Long, val waterBeforeG: Double)

  private class WindowPoint(val tMs: Long, val flowGps: Double)

  private class LiftPoint(val tMs: Long, val weightG: Double)

  /**
   * Una ventana móvil de lecturas estables: salen las más antiguas si la dispersión supera [toleranceG]. Es estable si
   * abarca [spanMs] con [LIFT_MIN_SAMPLES] lecturas como mínimo.
   */
  private class StableWindow(private val toleranceG: Double, private val spanMs: Long) {
    private val points = ArrayDeque<LiftPoint>()

    fun clear() = points.clear()

    fun add(tMs: Long, weightG: Double) {
      points.addLast(LiftPoint(tMs, weightG))
      while (points.size > 1 && spread() > toleranceG + EPS) points.removeFirst()
      // Se conserva una lectura anterior al inicio de la ventana para poder medir su duración completa.
      while (points.size > 1 && points[1].tMs <= tMs - spanMs) points.removeFirst()
    }

    val stable: Boolean
      get() = points.size >= LIFT_MIN_SAMPLES && points.last().tMs - points.first().tMs >= spanMs

    val mean: Double get() = points.map { it.weightG }.average()

    private fun spread(): Double {
      var min = Double.MAX_VALUE
      var max = -Double.MAX_VALUE
      for (p in points) {
        if (p.weightG < min) min = p.weightG
        if (p.weightG > max) max = p.weightG
      }
      return max - min
    }
  }

  /**
   * Una caída que puede ser el levantamiento: dónde empezó, el agua vertida antes y las ventanas estables que la
   * confirman (la normal y la larga, para una caída lejos del agua objetivo).
   */
  private class LiftCandidate(val startMs: Long, val waterBeforeG: Double, val window: StableWindow, val longWindow: StableWindow) {
    fun add(tMs: Long, weightG: Double) {
      window.add(tMs, weightG)
      longWindow.add(tMs, weightG)
    }

    fun clear() {
      window.clear()
      longWindow.clear()
    }
  }

  // Comunes a todas las fases.
  private var kind = Kind.ARMED
  private var lastValidWeightG: Double? = null
  private var lastRawWeightG = 0.0
  private val run = ArrayList<RunPoint>()
  private var runPreValidG: Double? = null
  private var doseG: Double? = null
  private var summary: BrewSummary? = null
  private var rearmed = false
  private var pourIgnored = false

  // Solo con sesión.
  private var t0 = 0L
  private var baselineG = 0.0
  private var samples = ArrayList<BrewSample>()
  private val pours = ArrayList<Pour>()
  private var openPour: OpenPour? = null
  private var lastAboveMs = 0L
  private var lastValidWaterG: Double? = null
  private var ignoreTimerReset = false
  private val window = ArrayDeque<WindowPoint>()
  private var currentStability: Int? = null
  private var currentLevel: StabilityLevel? = null

  // Levantamiento del gotero (SPEC-014).
  private var dripperG: Double? = null

  /** El agua objetivo, en gramos; `null` si se desconoce (sin exigir más tiempo a un levantamiento temprano). */
  private var targetWaterG: Double? = null

  /** Lo tarado después de tarar la jarra: 0 sin segunda tara; `null` si hubo una sin lectura válida previa (se desconoce). */
  private var tareOffsetG: Double? = 0.0
  private var referenceG: Double? = null
  private val referenceWindow = StableWindow(config.liftToleranceG, config.liftStableMs)

  /** Las lecturas válidas de los últimos `liftStableMs`: la caída también se mide desde su máximo. */
  private val recentReadings = ArrayDeque<LiftPoint>()
  private var liftCandidate: LiftCandidate? = null
  private var suppressPours = false

  private var snapshot: List<BrewSample> = emptyList()
  private var dirty = false

  /** Último estado del temporizador de la báscula. Empieza en `RESET`, como `ScaleUiState`. */
  private var lastTimer = TimerStatus.RESET

  /** Efectos generados durante el evento en curso; cada método público los devuelve y los vacía. */
  private val pending = ArrayList<BrewEffect>()

  private fun drain(): List<BrewEffect> {
    if (pending.isEmpty()) return emptyList()
    val effects = pending.toList()
    pending.clear()
    return effects
  }

  /** Devuelve los efectos que el ViewModel debe ejecutar. */
  fun onWeight(message: ScaleMessage.Weight, nowMs: Long, timer: TimerStatus): List<BrewEffect> {
    val weightG = toGrams(message.weight, message.unit)
    val flowGps = toGrams(message.flowRate, message.unit)
    val valid = !message.outOfRange && weightG >= -config.negativeWeightToleranceG
    lastTimer = timer

    if (kind == Kind.ACTIVE) {
      val tMs = nowMs - t0
      if (tMs >= config.maxDurationMs) {
        finishWith(FinishReason.MAX_DURATION, config.maxDurationMs)
      } else {
        appendSample(tMs, weightG, flowGps, valid, inRange = !message.outOfRange)
      }
    } else if (updateRun(nowMs, weightG, flowGps, valid)) {
      if (kind == Kind.ARMED || rearmed) {
        startSession()
      } else if (!pourIgnored) {
        pourIgnored = true
        run.clear()
        dirty = true
      }
    }

    if (valid) lastValidWeightG = weightG
    lastRawWeightG = weightG
    publish()
    return drain()
  }

  fun onTimer(status: TimerStatus, nowMs: Long): List<BrewEffect> {
    lastTimer = status
    when (kind) {
      Kind.ACTIVE -> when (status) {
        TimerStatus.PAUSED -> finishWith(FinishReason.TIMER_PAUSED, nowMs - t0)
        // El `resetTimer` que enviamos al empezar desde PAUSED responde con un RESET que no es del usuario.
        TimerStatus.RESET -> if (ignoreTimerReset) ignoreTimerReset = false else finishWith(FinishReason.TIMER_RESET, nowMs - t0)
        TimerStatus.RUNNING -> ignoreTimerReset = false
        TimerStatus.UNKNOWN -> Unit
      }
      Kind.FINISHED -> if (status == TimerStatus.RESET) rearm()
      Kind.ARMED -> Unit
    }
    publish()
    return drain()
  }

  @Suppress("UNUSED_PARAMETER")
  fun onTared(nowMs: Long): List<BrewEffect> {
    // La lectura anterior a la tara es lo que se tara: se suma al peso de la bebida (antes de que `ARMED` la borre).
    if (dripperG != null && kind != Kind.FINISHED) addTareOffset(lastValidWeightG)
    when (kind) {
      Kind.ARMED -> {
        run.clear()
        lastValidWeightG = null
      }
      // El peso bruto pasa a ser cero: se corre la línea base para que el agua sea continua.
      Kind.ACTIVE -> baselineG -= lastRawWeightG
      Kind.FINISHED -> {
        rearm()
        lastValidWeightG = null
        // La tara rearma: el reloj de la báscula vuelve a 0:00 (idempotente si ya estaba en RESET).
        if (lastTimer != TimerStatus.RESET) pending += BrewEffect.ResetTimer
      }
    }
    lastRawWeightG = 0.0
    // La lectura pasa a ser cero: la referencia y cualquier caída en curso ya no valen.
    if (dripperG != null && kind != Kind.FINISHED) resetLiftTracking(referenceG = if (kind == Kind.ACTIVE) 0.0 else null)
    publish()
    return drain()
  }

  fun onDisconnected(nowMs: Long): List<BrewEffect> {
    when (kind) {
      Kind.ARMED -> run.clear()
      Kind.ACTIVE -> finishWith(FinishReason.DISCONNECTED, samples.lastOrNull()?.tMs ?: (nowMs - t0))
      Kind.FINISHED -> Unit
    }
    publish()
    return drain()
  }

  /** Evalúa el cierre de vertidos, la inactividad y la duración máxima. */
  fun onTick(nowMs: Long, autoFinishMs: Long): List<BrewEffect> {
    if (kind != Kind.ACTIVE) return emptyList()
    val tMs = nowMs - t0
    closePourIfGap(tMs)
    // Con el gotero capturado la sesión acaba al levantarlo; la inactividad larga es solo el respaldo (SPEC-014 §3.4).
    val inactivityAt = lastAboveMs + if (dripperG != null) maxOf(autoFinishMs, config.dripperInactivityMs) else autoFinishMs
    val maxAt = config.maxDurationMs
    if (tMs >= inactivityAt || tMs >= maxAt) {
      if (inactivityAt <= maxAt) {
        finishWith(FinishReason.INACTIVITY, lastAboveMs)
      } else {
        finishWith(FinishReason.MAX_DURATION, maxAt)
      }
    }
    publish()
    return drain()
  }

  /** Botón "Terminar". */
  fun finish(nowMs: Long): List<BrewEffect> {
    if (kind != Kind.ACTIVE) return emptyList()
    finishWith(FinishReason.MANUAL, nowMs - t0)
    publish()
    return drain()
  }

  /** Dosis en gramos para el ratio final. Se aplica al terminar; no modifica un resumen ya calculado. */
  fun setDoseGrams(dose: Double?) {
    doseG = dose
  }

  /**
   * El peso del gotero con el filtro, en gramos, o `null` sin gotero (sin detección del levantamiento y con fin por
   * inactividad). Borra la segunda tara acumulada y la detección en curso.
   */
  fun setDripper(dripperG: Double?) {
    this.dripperG = dripperG
    tareOffsetG = 0.0
    resetLiftTracking(referenceG = if (kind == Kind.ACTIVE) baselineG else null)
  }

  /** El agua objetivo de la preparación, en gramos, o `null` si se desconoce. Ver [BrewConfig.liftMinWaterShare]. */
  fun setTargetWater(grams: Double?) {
    targetWaterG = grams
  }

  /**
   * Suma [grams] (la lectura válida anterior a una segunda tara) al desplazamiento de las taras. Con `null` el
   * desplazamiento pasa a desconocido hasta el siguiente [setDripper]: la bebida no se puede calcular.
   */
  fun addTareOffset(grams: Double?) {
    tareOffsetG = if (grams == null) null else tareOffsetG?.plus(grams)
  }

  // --- Inicio ---

  /** Actualiza la racha de confirmación y dice si ya se confirmó un vertido. */
  private fun updateRun(nowMs: Long, weightG: Double, flowGps: Double, valid: Boolean): Boolean {
    if (valid && flowGps >= config.pourThresholdGps) {
      if (run.isEmpty()) runPreValidG = lastValidWeightG
      run.add(RunPoint(nowMs, weightG, flowGps))
    } else {
      run.clear()
    }
    return run.isNotEmpty() && run.last().nowMs - run.first().nowMs >= config.pourConfirmMs
  }

  private fun startSession() {
    t0 = run.first().nowMs
    baselineG = runPreValidG ?: run.first().weightG
    beginActive(run.toList())
  }

  /** "Empezar timer": pasa a `Active` sin esperar al agua, con `t0 = nowMs` y la línea base en el último peso válido (o 0). */
  fun startNow(nowMs: Long): List<BrewEffect> {
    if (kind != Kind.ARMED) return emptyList()
    t0 = nowMs
    baselineG = lastValidWeightG ?: 0.0
    lastAboveMs = 0L // sin agua aún: la inactividad cuenta desde el inicio
    run.clear()
    beginActive(emptyList())
    publish()
    return drain()
  }

  /** Vuelve a un estado armado y limpio; conserva el último estado del temporizador y el último peso válido. */
  fun reset() {
    kind = Kind.ARMED
    run.clear()
    runPreValidG = null
    summary = null
    rearmed = false
    pourIgnored = false
    samples = ArrayList()
    pours.clear()
    openPour = null
    window.clear()
    lastValidWaterG = null
    currentStability = null
    currentLevel = null
    snapshot = emptyList()
    ignoreTimerReset = false
    dripperG = null
    targetWaterG = null
    tareOffsetG = 0.0
    resetLiftTracking(referenceG = null)
    dirty = true
    publish()
  }

  /**
   * Descarta la sesión sin emitir [BrewEffect.Finished]: vuelve a armada y limpia. Si estaba `Active` con el
   * temporizador en marcha, emite [BrewEffect.PauseTimer].
   */
  fun discard(@Suppress("UNUSED_PARAMETER") nowMs: Long): List<BrewEffect> {
    val wasActive = kind == Kind.ACTIVE
    reset()
    if (wasActive && lastTimer == TimerStatus.RUNNING) pending += BrewEffect.PauseTimer
    return drain()
  }

  /** Arranca la sesión con `t0` y la línea base ya fijados; [confirmation] son las lecturas que confirmaron el vertido. */
  private fun beginActive(confirmation: List<RunPoint>) {
    samples = ArrayList()
    pours.clear()
    openPour = null
    window.clear()
    lastValidWaterG = null
    currentStability = null
    currentLevel = null
    summary = null
    rearmed = false
    pourIgnored = false
    ignoreTimerReset = false
    kind = Kind.ACTIVE
    // Sin pausas aún, la referencia del levantamiento es la línea base.
    resetLiftTracking(referenceG = baselineG)

    run.clear()
    confirmation.forEach { appendSample(it.nowMs - t0, it.weightG, it.flowGps, valid = true, inRange = true) }

    dirty = true
    when (lastTimer) {
      TimerStatus.RESET, TimerStatus.UNKNOWN -> pending += BrewEffect.StartTimer
      // El reloj conserva el valor de un uso anterior: se reinicia para que empiece desde 0:00.
      TimerStatus.PAUSED -> {
        ignoreTimerReset = true
        pending += BrewEffect.ResetTimer
        pending += BrewEffect.StartTimer
      }
      // Podría ser la DOT arrancándolo sola (SPEC-001 §6.3).
      TimerStatus.RUNNING -> Unit
    }
  }

  private fun rearm() {
    rearmed = true
    pourIgnored = false
    run.clear()
    dirty = true
  }

  // --- Sesión activa ---

  /** [inRange]: la báscula no marcó la lectura fuera de rango (aunque sea negativa). */
  private fun appendSample(tMs: Long, weightG: Double, flowGps: Double, valid: Boolean, inRange: Boolean) {
    val waterG = weightG - baselineG
    if (trackLift(tMs, weightG, waterG, flowGps, inRange)) return
    closePourIfGap(tMs)

    // Tras devolver el gotero, el salto de peso no abre un vertido hasta que el flujo baje del umbral.
    val aboveThreshold = flowGps >= config.pourThresholdGps
    val transient = suppressPours && aboveThreshold
    if (suppressPours && !aboveThreshold) suppressPours = false

    var stability: Int? = null
    if (valid && aboveThreshold && !transient) {
      val pour = openPour ?: OpenPour(tMs, lastValidWaterG ?: 0.0).also {
        openPour = it
        window.clear()
      }
      lastAboveMs = tMs
      // La rampa y las muestras bajo el umbral no entran en la ventana (D1).
      if (tMs - pour.startMs >= config.stabilityRampMs) stability = windowScore(tMs, flowGps)
      currentStability = stability
      currentLevel = stability?.let(config::levelOf)
    }

    val usable = valid && !transient
    samples.add(BrewSample(tMs, waterG, flowGps, stability, usable))
    if (usable) lastValidWaterG = waterG
    dirty = true
  }

  // --- Levantamiento del gotero (SPEC-014 §3.3) ---

  private fun resetLiftTracking(referenceG: Double?) {
    this.referenceG = referenceG
    referenceWindow.clear()
    recentReadings.clear()
    liftCandidate = null
    suppressPours = false
  }

  private fun emitLift(outcome: LiftOutcome, tMs: Long, readingG: Double, thresholdG: Double, beverageG: Double? = null, waterBeforeG: Double? = null) =
    onLift(LiftEvent(outcome, tMs, referenceG, readingG, thresholdG, beverageG, waterBeforeG))

  /**
   * Sigue la lectura para detectar el levantamiento. Devuelve `true` si la lectura ya está tratada (es parte de una caída
   * o terminó la sesión) y [appendSample] no debe seguir.
   *
   * La validez se mide sobre la lectura respecto a la tara de la jarra (la lectura más [tareOffsetG]): tras una segunda
   * tara con el gotero encima, la lectura al levantarlo es negativa y aun así es la bebida menos lo tarado. Solo es
   * inválida una lectura fuera de rango o por debajo de la jarra vacía (jarra y gotero levantados juntos).
   */
  private fun trackLift(tMs: Long, weightG: Double, waterG: Double, flowGps: Double, inRange: Boolean): Boolean {
    val dripper = dripperG ?: return false
    val offset = tareOffsetG
    val valid = inRange && (offset == null || weightG + offset >= -config.negativeWeightToleranceG)
    val thresholdG = config.liftDropShare * (dripper + (doseG ?: 0.0))
    val candidate = liftCandidate

    if (candidate == null) {
      if (!valid) {
        referenceWindow.clear()
        return false
      }
      val reference = dropReference(tMs)
      if (reference != null && reference - weightG >= thresholdG) {
        // Un levantamiento justo tras verter, antes de que una ventana estable suba la referencia, se mide desde el máximo.
        referenceG = reference
        recentReadings.clear()
        liftCandidate = LiftCandidate(
          tMs,
          lastValidWaterG ?: 0.0,
          StableWindow(config.liftToleranceG, config.liftStableMs),
          StableWindow(config.liftToleranceG, config.liftEarlyStableMs),
        ).also { it.add(tMs, weightG) }
        emitLift(LiftOutcome.CANDIDATE, tMs, weightG, thresholdG, waterBeforeG = lastValidWaterG ?: 0.0)
        storeDisturbed(tMs, waterG, flowGps)
        return true
      }
      recentReadings.addLast(LiftPoint(tMs, weightG))
      trackReference(tMs, weightG, thresholdG)
      return false
    }

    if (!valid) {
      // Gotero y jarra levantados juntos, o una lectura fuera de rango: la ventana estable empieza de nuevo.
      candidate.clear()
      storeDisturbed(tMs, waterG, flowGps)
      return true
    }
    val reference = referenceG
    if (reference != null && reference - weightG < thresholdG) {
      // El gotero volvió antes de cumplir la ventana estable: no era un levantamiento.
      emitLift(LiftOutcome.RETURNED, tMs, weightG, thresholdG, waterBeforeG = candidate.waterBeforeG)
      liftCandidate = null
      referenceWindow.clear()
      recentReadings.clear()
      suppressPours = true
      storeDisturbed(tMs, waterG, flowGps)
      return true
    }
    candidate.add(tMs, weightG)
    // Lejos del agua objetivo, el gotero levantado un momento (para removerlo) no termina la preparación.
    val target = targetWaterG
    val nearEnd = target == null || candidate.waterBeforeG >= config.liftMinWaterShare * target
    val confirming = if (nearEnd) candidate.window else candidate.longWindow
    if (!confirming.stable) {
      storeDisturbed(tMs, waterG, flowGps)
      return true
    }
    return confirmLift(candidate, confirming.mean, tMs, thresholdG, dripper, waterG, flowGps)
  }

  /** La ventana tras la caída es estable (con media [mean]): decide si es el levantamiento (termina la sesión) o si se descarta. */
  private fun confirmLift(
    candidate: LiftCandidate,
    mean: Double,
    tMs: Long,
    thresholdG: Double,
    dripper: Double,
    waterG: Double,
    flowGps: Double,
  ): Boolean {
    val offset = tareOffsetG
    val beverage = offset?.let { roundOneDecimal(mean + it) }
    // Sin la lectura previa a una segunda tara la bebida no se conoce: la validez se estima con el gotero y la dosis.
    val estimate = beverage ?: roundOneDecimal(mean + dripper + (doseG ?: 0.0))
    if (estimate > 0.0 && estimate <= candidate.waterBeforeG + config.liftToleranceG) {
      emitLift(LiftOutcome.CONFIRMED, tMs, mean, thresholdG, beverage, candidate.waterBeforeG)
      finishWith(FinishReason.DRIPPER_LIFTED, candidate.startMs, keepUntilMs = candidate.startMs - 1, beverageG = beverage)
      return true
    }
    // Una bebida imposible (≤ 0 o más que el agua vertida): el nivel nuevo pasa a ser la referencia y la sesión sigue.
    emitLift(LiftOutcome.INVALID, tMs, mean, thresholdG, estimate, candidate.waterBeforeG)
    liftCandidate = null
    referenceG = mean
    referenceWindow.clear()
    recentReadings.clear()
    storeDisturbed(tMs, waterG, flowGps)
    return true
  }

  /** La referencia de la caída: la mayor entre la última ventana estable y las lecturas de los últimos `liftStableMs`. */
  private fun dropReference(tMs: Long): Double? {
    while (recentReadings.isNotEmpty() && recentReadings.first().tMs < tMs - config.liftStableMs) recentReadings.removeFirst()
    val peak = recentReadings.maxOfOrNull { it.weightG }
    val reference = referenceG
    return when {
      peak == null -> reference
      reference == null -> peak
      else -> maxOf(reference, peak)
    }
  }

  /** Una lectura de la caída: va a la curva como hueco, sin abrir vertidos ni contar para la estabilidad. */
  private fun storeDisturbed(tMs: Long, waterG: Double, flowGps: Double) {
    samples.add(BrewSample(tMs, waterG, flowGps, stability = null, valid = false))
    dirty = true
  }

  /** La referencia es la media de la última ventana estable de lecturas; solo se informa si cambia más que la tolerancia. */
  private fun trackReference(tMs: Long, weightG: Double, thresholdG: Double) {
    referenceWindow.add(tMs, weightG)
    if (!referenceWindow.stable) return
    val mean = referenceWindow.mean
    val previous = referenceG
    referenceG = mean
    if (previous == null || abs(mean - previous) > config.liftToleranceG) emitLift(LiftOutcome.REFERENCE, tMs, mean, thresholdG)
  }

  private fun roundOneDecimal(value: Double): Double = Math.round(value * 10.0) / 10.0

  private fun windowScore(tMs: Long, flowGps: Double): Int? {
    window.addLast(WindowPoint(tMs, flowGps))
    while (window.first().tMs <= tMs - config.stabilityWindowMs) window.removeFirst()
    if (window.last().tMs - window.first().tMs < config.stabilityMinWindowMs) return null
    return stabilityScore(window.map { it.flowGps }, config.cvZeroScore)
  }

  /** Cierra el vertido abierto si lleva `pourGapMs` por debajo del umbral. */
  private fun closePourIfGap(tMs: Long) {
    if (openPour != null && tMs - lastAboveMs >= config.pourGapMs) closePour()
  }

  private fun closePour() {
    val open = openPour ?: return
    pours.add(Pour(pours.size + 1, open.startMs, lastAboveMs, (lastValidWaterG ?: 0.0) - open.waterBeforeG))
    openPour = null
    window.clear()
    currentStability = null
    currentLevel = null
    dirty = true
  }

  /**
   * Termina la sesión. Se conservan las muestras hasta [keepUntilMs] (por defecto, el fin más `pourGapMs`); con el
   * levantamiento del gotero, hasta el instante de la caída.
   */
  private fun finishWith(
    reason: FinishReason,
    totalTimeMs: Long,
    keepUntilMs: Long = totalTimeMs + config.pourGapMs,
    beverageG: Double? = null,
  ) {
    closePour()
    // Se descarta el rastro posterior al fin (p. ej. el minuto de inactividad).
    val cutoff = keepUntilMs
    while (samples.isNotEmpty() && samples[samples.lastIndex].tMs > cutoff) samples.removeAt(samples.lastIndex)

    summary = summarize(samples, pours.toList(), totalTimeMs, reason, doseG, config, beverageG)
    kind = Kind.FINISHED
    rearmed = false
    pourIgnored = false
    openPour = null
    window.clear()
    currentStability = null
    currentLevel = null
    resetLiftTracking(referenceG = null)
    run.clear()
    snapshot = samples.toList()
    dirty = true

    val pausesTimer = reason == FinishReason.INACTIVITY || reason == FinishReason.MANUAL || reason == FinishReason.MAX_DURATION ||
      reason == FinishReason.DRIPPER_LIFTED
    if (pausesTimer && lastTimer == TimerStatus.RUNNING) pending += BrewEffect.PauseTimer
    pending += BrewEffect.Finished(FinishedBrew(t0, snapshot, checkNotNull(summary), doseG))
  }

  // --- Publicación (D13) ---

  private fun publish() {
    if (!dirty) return
    dirty = false
    val phase = when (kind) {
      Kind.ARMED -> BrewPhase.Armed
      Kind.ACTIVE -> BrewPhase.Active(pouring = openPour != null)
      Kind.FINISHED -> BrewPhase.Finished(checkNotNull(summary), rearmed, pourIgnored)
    }
    if (kind == Kind.ACTIVE) snapshot = samples.toList()
    state = BrewState(phase, snapshot, currentStability, currentLevel, t0MonoMs = if (kind == Kind.ARMED) null else t0)
  }
}

/** Lecturas mínimas de una ventana estable del levantamiento. */
private const val LIFT_MIN_SAMPLES = 3

private const val EPS = 1e-9
