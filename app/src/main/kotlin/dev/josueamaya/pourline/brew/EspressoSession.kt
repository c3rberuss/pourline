package dev.josueamaya.pourline.brew

import dev.josueamaya.pourline.protocol.ScaleMessage
import dev.josueamaya.pourline.protocol.TimerStatus
import kotlin.math.abs

/**
 * Máquina de estados pura y determinista de un shot de espresso (SPEC-015 §3.3): Armada → Bombeando (se pulsó Iniciar,
 * todavía sin gotas) → Extrayendo → Terminada, o Cancelada. Detecta las primeras gotas y el fin del shot con los pesos
 * de la báscula, sin usar su modo espresso nativo.
 *
 * Igual que [BrewSession], el tiempo se inyecta en cada llamada (`nowMs`, reloj monotónico), cada método devuelve los
 * [BrewEffect] que el gestor debe ejecutar, en orden, y no es thread-safe. Internamente todo va en gramos y g/s.
 *
 * No calcula estabilidad ni vertidos: `BrewSample.stability` es siempre `null`.
 */
class EspressoSession(private val config: EspressoConfig = EspressoConfig()) {

  /** Estado publicado. Es la misma instancia mientras nada cambie. */
  var state: EspressoState = EspressoState.Initial
    private set

  private class Reading(val nowMs: Long, val weightG: Double, val flowGps: Double, val valid: Boolean)

  /** Una caída del peso bajo la línea base que todavía no se ha confirmado como taza retirada. */
  private class CupFall(val startMs: Long, val yieldG: Double, val cutMs: Long)

  /** El salto a cero de una tara en mitad del shot cuyo ACK no ha llegado: [beforeG] es el peso bruto de antes. */
  private class TareJump(val atMs: Long, val beforeG: Double)

  private var phase = EspressoPhase.ARMED
  private var target: EspressoTarget? = null
  private var alertOffsetG = 0.0
  private var doseG: Double? = null
  private var alertFired = false

  /** Último estado del temporizador de la báscula. Empieza en `RESET`, como `ScaleUiState`. */
  private var lastTimer = TimerStatus.RESET
  private var lastValidWeightG: Double? = null

  // Antes de las primeras gotas.
  private val rest = ArrayDeque<Reading>()
  private var candidate: ArrayList<Reading>? = null
  private var candidateBaseG = 0.0

  // Con shot (Bombeando y Extrayendo).
  private var t0 = 0L
  private var firstDropMs: Long? = null
  private var baselineG = 0.0
  private var samples = ArrayList<BrewSample>()
  private var summary: BrewSummary? = null

  // Extrayendo.
  private val window = ArrayDeque<Reading>()
  private val recent = ArrayDeque<Reading>()
  private var lastFlowMs: Long? = null
  private var maxFlowGps = 0.0
  private var cup: CupFall? = null

  // Una tara en mitad del shot de la que solo ha llegado una mitad (ver [onTared]).
  private var tareAckMs: Long? = null
  private var tareJump: TareJump? = null

  private var snapshot: List<BrewSample> = emptyList()
  private var dirty = false

  /** Efectos generados durante el evento en curso; cada método público los devuelve y los vacía. */
  private val pending = ArrayList<BrewEffect>()

  private fun drain(): List<BrewEffect> {
    if (pending.isEmpty()) return emptyList()
    val effects = pending.toList()
    pending.clear()
    return effects
  }

  /**
   * Arma un shot nuevo: [target] es el objetivo ya escalado (o `null` sin objetivo), [alertOffsetG] los gramos antes del
   * rendimiento objetivo a los que suena el aviso, y [doseG] la dosis para el ratio final. Conserva el último estado del
   * temporizador.
   */
  fun arm(target: EspressoTarget?, alertOffsetG: Double, doseG: Double?) {
    this.target = target
    this.alertOffsetG = alertOffsetG
    this.doseG = doseG
    reset()
  }

  /** Vuelve a un estado armado y limpio, con el mismo objetivo y dosis. */
  fun reset() {
    phase = EspressoPhase.ARMED
    alertFired = false
    lastValidWeightG = null
    rest.clear()
    candidate = null
    firstDropMs = null
    baselineG = 0.0
    samples = ArrayList()
    summary = null
    window.clear()
    recent.clear()
    lastFlowMs = null
    maxFlowGps = 0.0
    cup = null
    tareAckMs = null
    tareJump = null
    snapshot = emptyList()
    dirty = true
    publish()
  }

  /** Una lectura de peso. Devuelve los efectos que el gestor debe ejecutar. */
  fun onWeight(message: ScaleMessage.Weight, nowMs: Long, timer: TimerStatus): List<BrewEffect> {
    val weightG = toGrams(message.weight, message.unit)
    val flowGps = toGrams(message.flowRate, message.unit)
    val valid = !message.outOfRange && weightG >= -config.negativeWeightToleranceG
    lastTimer = timer
    val reading = Reading(nowMs, weightG, flowGps, valid)

    when (phase) {
      EspressoPhase.ARMED, EspressoPhase.PUMPING -> onWaiting(reading)
      EspressoPhase.EXTRACTING -> onExtracting(reading)
      EspressoPhase.FINISHED, EspressoPhase.CANCELLED -> Unit
    }

    if (valid) lastValidWeightG = weightG
    publish()
    return drain()
  }

  fun onTimer(status: TimerStatus, @Suppress("UNUSED_PARAMETER") nowMs: Long): List<BrewEffect> {
    // El temporizador de la báscula no termina un shot: solo se recuerda su estado (D14).
    lastTimer = status
    return emptyList()
  }

  /**
   * La báscula confirmó una tara. Con el shot en marcha el rendimiento sigue continuo: la línea base baja el peso
   * bruto de justo antes de que la báscula se pusiera a cero. Ese instante lo marca el salto a cero de las lecturas, y
   * el ACK y el salto pueden llegar en cualquier orden, con hasta [EspressoConfig.tareMatchMs] entre ellos:
   * - ACK primero: las lecturas siguen en la escala de antes hasta la primera a menos de handlingStepG de cero y más
   *   cerca de cero que de la anterior (el salto), y la base se corre en ese momento con la lectura anterior.
   * - Salto primero (más de [EspressoConfig.handlingStepG] desde una lectura tranquila hasta menos de eso de cero):
   *   queda en duda y el ACK lo aplica hacia atrás, también a las muestras. Mientras está en duda, el rendimiento ya
   *   lo cuenta como tara y una taza retirada no se confirma.
   */
  fun onTared(nowMs: Long): List<BrewEffect> {
    when (phase) {
      EspressoPhase.ARMED, EspressoPhase.PUMPING -> {
        // El peso bruto pasa a ser cero: se olvida la línea base y se vuelve a empezar a seguir el peso.
        rest.clear()
        candidate = null
        lastValidWeightG = null
      }
      EspressoPhase.EXTRACTING -> {
        val jump = tareJump
        if (jump == null) {
          tareAckMs = nowMs
        } else {
          tareJump = null
          applyTare(jump.beforeG, jump.atMs)
          checkAlert(currentYieldG())
        }
      }
      EspressoPhase.FINISHED, EspressoPhase.CANCELLED -> Unit
    }
    publish()
    return drain()
  }

  /** Botón Iniciar (al activar la bomba): `t0 = ahora`. Solo en `ARMED`. */
  fun start(nowMs: Long): List<BrewEffect> {
    if (phase != EspressoPhase.ARMED) return emptyList()
    val open = candidate
    // Si ya hay una subida en curso, t0 no puede quedar después de ella: se empieza en ella.
    t0 = open?.first()?.nowMs ?: nowMs
    phase = EspressoPhase.PUMPING
    samples = ArrayList()
    open?.forEach { samples.add(BrewSample(it.nowMs - t0, it.weightG - candidateBaseG, it.flowGps, null, true)) }
    requestTimer()
    dirty = true
    publish()
    return drain()
  }

  /** Evalúa la cancelación, el tope de duración y, con la báscula callada, el peso estable. */
  fun onTick(nowMs: Long): List<BrewEffect> {
    when (phase) {
      EspressoPhase.PUMPING -> if (nowMs - t0 >= config.noDropTimeoutMs) cancel(CancelReason.NO_DROPS)
      EspressoPhase.EXTRACTING -> {
        expireTare(nowMs)
        if (nowMs - t0 >= config.maxDurationMs) {
          finishWith(FinishReason.MAX_DURATION, config.maxDurationMs, currentYieldG())
        } else if (cup == null) {
          // Sin lecturas nuevas el peso no ha cambiado: se evalúa como si llegara una igual.
          val virtual = lastValidWeightG?.let { Reading(nowMs, it, 0.0, true) }
          if (virtual != null && isStable(nowMs, virtual)) finishFlowStopped()
        }
      }
      else -> Unit
    }
    publish()
    return drain()
  }

  /** Botón Terminar. Con el shot en marcha lo termina; sin gotas todavía lo cancela (no hay nada que guardar). */
  fun finish(nowMs: Long): List<BrewEffect> {
    when (phase) {
      EspressoPhase.EXTRACTING -> finishWith(FinishReason.MANUAL, nowMs - t0, currentYieldG())
      EspressoPhase.PUMPING -> cancel(CancelReason.MANUAL)
      else -> Unit
    }
    publish()
    return drain()
  }

  fun onDisconnected(nowMs: Long): List<BrewEffect> {
    when (phase) {
      EspressoPhase.ARMED -> {
        rest.clear()
        candidate = null
      }
      EspressoPhase.PUMPING -> cancel(CancelReason.DISCONNECTED)
      EspressoPhase.EXTRACTING -> finishWith(FinishReason.DISCONNECTED, samples.lastOrNull()?.tMs ?: (nowMs - t0), currentYieldG())
      EspressoPhase.FINISHED, EspressoPhase.CANCELLED -> Unit
    }
    publish()
    return drain()
  }

  /**
   * Descarta el shot sin emitir [BrewEffect.Finished] ni [BrewEffect.Cancelled]: vuelve a armada y limpia. Con el
   * temporizador en marcha y un shot en curso, emite [BrewEffect.PauseTimer].
   */
  fun discard(): List<BrewEffect> {
    val inProgress = phase == EspressoPhase.PUMPING || phase == EspressoPhase.EXTRACTING
    reset()
    if (inProgress && lastTimer == TimerStatus.RUNNING) pending += BrewEffect.PauseTimer
    return drain()
  }

  // --- Antes de las primeras gotas ---

  private fun onWaiting(reading: Reading) {
    if (phase == EspressoPhase.PUMPING && reading.nowMs - t0 >= config.noDropTimeoutMs) {
      cancel(CancelReason.NO_DROPS)
      return
    }
    val confirmed = trackFirstDrops(reading)
    if (phase == EspressoPhase.PUMPING) {
      val base = if (candidate != null) candidateBaseG else restBaselineG(reading)
      samples.add(BrewSample(reading.nowMs - t0, reading.weightG - base, reading.flowGps, null, reading.valid))
      dirty = true
    }
    if (confirmed) beginExtracting()
  }

  /** La línea base: el peso de hace [EspressoConfig.baselineLagMs] (la lectura más antigua de la ventana). */
  private fun restBaselineG(reading: Reading): Double = rest.firstOrNull()?.weightG ?: reading.weightG

  /**
   * Sigue el peso en reposo y la posible subida de las primeras gotas (D13). Devuelve `true` al confirmarlas: la subida
   * dura [EspressoConfig.firstDropConfirmMs], no baja del umbral, la última lectura pesa más que la primera y ninguna
   * lectura salta más de [EspressoConfig.handlingStepG] desde la anterior.
   */
  private fun trackFirstDrops(reading: Reading): Boolean {
    if (!reading.valid) return false
    val previous = lastValidWeightG
    if (previous != null && abs(reading.weightG - previous) > config.handlingStepG) {
      // Es la taza al ponerla (la primera lectura llega a medias) o una mano, no café: la base empieza en él.
      discardCandidate(reading)
      return false
    }
    val open = candidate
    if (open == null) {
      val base = restBaselineG(reading)
      if (reading.weightG >= base + config.firstDropMinG) {
        candidateBaseG = base
        candidate = arrayListOf(reading)
      } else {
        addRest(reading)
      }
      return false
    }
    if (reading.weightG < candidateBaseG + config.firstDropMinG) {
      discardCandidate(reading)
      return false
    }
    open.add(reading)
    if (reading.nowMs - open.first().nowMs < config.firstDropConfirmMs) return false
    if (reading.weightG > open.first().weightG) return true
    // Un salto que no sigue subiendo (un golpe a la taza): la línea base pasa a ser el peso nuevo.
    discardCandidate(reading)
    return false
  }

  private fun addRest(reading: Reading) {
    rest.addLast(reading)
    while (rest.size >= 2 && rest[1].nowMs <= reading.nowMs - config.baselineLagMs) rest.removeFirst()
  }

  private fun discardCandidate(reading: Reading) {
    candidate = null
    rest.clear()
    rest.addLast(reading)
  }

  private fun beginExtracting() {
    val readings = checkNotNull(candidate)
    val start = readings.first().nowMs
    baselineG = candidateBaseG
    if (phase == EspressoPhase.ARMED) {
      t0 = start
      firstDropMs = 0
      samples = ArrayList(readings.map { BrewSample(it.nowMs - t0, it.weightG - baselineG, it.flowGps, null, true) })
      requestTimer()
    } else {
      firstDropMs = (start - t0).coerceAtLeast(0)
    }
    candidate = null
    rest.clear()
    phase = EspressoPhase.EXTRACTING
    window.clear()
    recent.clear()
    lastFlowMs = null
    maxFlowGps = 0.0
    for (reading in readings) {
      window.addLast(reading)
      recent.addLast(reading)
      trackFlow(reading)
    }
    checkAlert(readings.last().weightG - baselineG)
    dirty = true
  }

  /** Igual que [BrewSession]: pide el temporizador de la báscula según el estado en el que se recordó. */
  private fun requestTimer() {
    when (lastTimer) {
      TimerStatus.RESET, TimerStatus.UNKNOWN -> pending += BrewEffect.StartTimer
      // El reloj conserva el valor de un uso anterior: se reinicia para que empiece desde 0:00.
      TimerStatus.PAUSED -> {
        pending += BrewEffect.ResetTimer
        pending += BrewEffect.StartTimer
      }
      TimerStatus.RUNNING -> Unit
    }
  }

  private fun cancel(reason: CancelReason) {
    phase = EspressoPhase.CANCELLED
    samples = ArrayList()
    snapshot = emptyList()
    candidate = null
    rest.clear()
    if (lastTimer == TimerStatus.RUNNING) pending += BrewEffect.PauseTimer
    pending += BrewEffect.Cancelled(reason)
    dirty = true
  }

  // --- Extrayendo ---

  private fun onExtracting(reading: Reading) {
    val tMs = reading.nowMs - t0
    if (tMs >= config.maxDurationMs) {
      finishWith(FinishReason.MAX_DURATION, config.maxDurationMs, currentYieldG())
      return
    }
    expireTare(reading.nowMs)
    trackTare(reading)
    samples.add(BrewSample(tMs, reading.weightG - baselineG, reading.flowGps, null, reading.valid))
    dirty = true
    recent.addLast(reading)
    while (recent.size >= 2 && recent.first().nowMs < reading.nowMs - config.cupLookbackMs) recent.removeFirst()
    if (reading.valid) {
      trackFlow(reading)
      checkAlert(reading.weightG - baselineG)
      window.addLast(reading)
      while (window.size >= 2 && window[1].nowMs <= reading.nowMs - config.stableWindowMs) window.removeFirst()
    }
    if (checkCup(reading)) return
    if (cup == null && reading.valid && isStable(reading.nowMs, null)) finishFlowStopped()
  }

  /** Las dos mitades de una tara en mitad del shot (ver [onTared]). Va antes de anotar la lectura. */
  private fun trackTare(reading: Reading) {
    if (!reading.valid) return
    val before = lastValidWeightG ?: return
    val step = abs(reading.weightG - before)
    if (tareAckMs != null) {
      // Cerca de cero y más cerca de cero que de la lectura anterior: la báscula ya está tarada.
      if (abs(reading.weightG) <= config.handlingStepG && abs(reading.weightG) < step) {
        tareAckMs = null
        applyTare(before, reading.nowMs)
      }
      return
    }
    if (tareJump != null) {
      // Otro salto tras el de cero: era la mano, no una tara.
      if (step > config.handlingStepG) tareJump = null
      return
    }
    val valid = recent.filter { it.valid }
    val calm = valid.size < 2 || abs(before - valid[valid.size - 2].weightG) <= config.handlingStepG
    if (calm && step > config.handlingStepG && abs(reading.weightG) <= config.handlingStepG) {
      tareJump = TareJump(reading.nowMs, before)
    }
  }

  private fun expireTare(nowMs: Long) {
    if (tareAckMs?.let { nowMs - it > config.tareMatchMs } == true) tareAckMs = null
    if (tareJump?.let { nowMs - it.atMs > config.tareMatchMs } == true) tareJump = null
  }

  /** Corre la línea base [shiftG] desde la lectura de [fromMs] (incluida), que ya va en la escala tarada. */
  private fun applyTare(shiftG: Double, fromMs: Long) {
    baselineG -= shiftG
    val fromT = fromMs - t0
    for (i in samples.indices) {
      val sample = samples[i]
      if (sample.tMs >= fromT) samples[i] = sample.copy(waterG = sample.waterG + shiftG)
    }
    window.removeAll { it.nowMs < fromMs }
    recent.removeAll { it.nowMs < fromMs }
    cup = null
    dirty = true
  }

  private fun trackFlow(reading: Reading) {
    if (!reading.valid) return
    if (reading.flowGps > maxFlowGps) maxFlowGps = reading.flowGps
    if (reading.flowGps >= config.flowThresholdGps) lastFlowMs = reading.nowMs - t0
  }

  private fun checkAlert(yieldG: Double) {
    val goal = target?.yieldG ?: return
    if (!alertFired && yieldG >= goal - alertOffsetG - EPSILON) {
      alertFired = true
      pending += BrewEffect.YieldAlert
      dirty = true
    }
  }

  /**
   * `true` si en los últimos [EspressoConfig.stableWindowMs] el peso varió menos de [EspressoConfig.stableToleranceG]:
   * la ventana tiene que cubrir ese tiempo entero (su lectura más antigua, en el límite o antes de él).
   */
  private fun isStable(nowMs: Long, extra: Reading?): Boolean {
    val points = if (extra == null) window.toList() else window.toList() + extra
    val boundary = nowMs - config.stableWindowMs
    val from = points.indexOfLast { it.nowMs <= boundary }
    if (from < 0) return false
    val covered = points.subList(from, points.size)
    val spread = covered.maxOf { it.weightG } - covered.minOf { it.weightG }
    // El épsilon evita que 36,3 − 36,1 cuente como estable por el redondeo de la cuantización.
    return spread < config.stableToleranceG - EPSILON
  }

  private fun finishFlowStopped() {
    val windowStartMs = (window.firstOrNull()?.nowMs ?: t0) - t0
    val time = (lastFlowMs ?: windowStartMs).coerceAtLeast(firstDropMs ?: 0)
    finishWith(FinishReason.FLOW_STOPPED, time, currentYieldG())
  }

  /**
   * Vigila la taza retirada (D16). Una lectura, válida o no, por debajo de la línea base menos el margen abre la caída; se
   * confirma si todas siguen ahí durante [EspressoConfig.cupRemovedConfirmMs]. Devuelve `true` si terminó el shot.
   */
  private fun checkCup(reading: Reading): Boolean {
    if (reading.weightG >= baselineG - config.cupRemovedMarginG) {
      cup = null
      return false
    }
    val fall = cup ?: openCupFall(reading).also { cup = it }
    // Un salto a cero en duda puede ser una tara (con la taza sin tarar, la báscula a cero queda bajo la línea base).
    if (tareJump != null || reading.nowMs - fall.startMs < config.cupRemovedConfirmMs) return false
    finishWith(FinishReason.CUP_REMOVED, fall.startMs - t0, fall.yieldG, cutSamplesAtMs = fall.cutMs)
    return true
  }

  /**
   * El rendimiento de una taza retirada: la lectura anterior al salto más antiguo de la ventana (más de
   * [EspressoConfig.handlingStepG] entre dos lecturas seguidas, hacia arriba o hacia abajo), la última antes de que
   * la mano tocara la taza, aunque la mano se quede quieta un momento apretándola. Si ese salto es el primero de la
   * ventana no se sabe si la lectura de antes ya era la mano, y se toma la última lectura válida antes de la caída.
   */
  private fun openCupFall(reading: Reading): CupFall {
    val readings = recent.toList()
    val last = readings.lastIndex
    val jump = (1..last).firstOrNull { abs(readings[it].weightG - readings[it - 1].weightG) > config.handlingStepG }
    val before = readings.subList(0, last).lastOrNull { it.valid }
    val calm = jump?.takeIf { it >= 2 }?.let { readings[it - 1] }?.takeIf { it.valid }
    val weightG = calm?.weightG ?: before?.weightG ?: baselineG
    val cutMs = (calm ?: before)?.let { it.nowMs - t0 } ?: (reading.nowMs - t0)
    return CupFall(reading.nowMs, (weightG - baselineG).coerceAtLeast(0.0), cutMs)
  }

  /** El agua del último peso válido, sin la línea base. Un salto a cero que espera su ACK ya cuenta como tara. */
  private fun currentYieldG(): Double {
    val base = baselineG - (tareJump?.beforeG ?: 0.0)
    return ((lastValidWeightG ?: base) - base).coerceAtLeast(0.0)
  }

  private fun finishWith(reason: FinishReason, totalTimeMs: Long, yieldG: Double, cutSamplesAtMs: Long? = null) {
    if (cutSamplesAtMs != null) {
      while (samples.isNotEmpty() && samples[samples.lastIndex].tMs > cutSamplesAtMs) samples.removeAt(samples.lastIndex)
    }
    val activeS = (totalTimeMs - (firstDropMs ?: 0)) / 1_000.0
    val result = BrewSummary(
      totalTimeMs = totalTimeMs,
      totalWaterG = yieldG,
      avgFlowGps = if (activeS > 0) yieldG / activeS else 0.0,
      maxFlowGps = maxFlowGps,
      stabilityScore = null,
      stabilityLevel = null,
      levelShare = emptyMap(),
      pours = emptyList(),
      finalRatio = doseG?.takeIf { it > 0 }?.let { yieldG / it },
      reason = reason,
      interrupted = reason == FinishReason.DISCONNECTED || reason == FinishReason.CUP_REMOVED,
    )
    summary = result
    phase = EspressoPhase.FINISHED
    window.clear()
    recent.clear()
    cup = null
    tareAckMs = null
    tareJump = null
    snapshot = samples.toList()
    dirty = true
    // La desconexión no puede enviar nada a la báscula; el resto de motivos dejan el reloj parado.
    if (reason != FinishReason.DISCONNECTED && lastTimer == TimerStatus.RUNNING) pending += BrewEffect.PauseTimer
    pending += BrewEffect.Finished(FinishedBrew(t0, snapshot, result, doseG, firstDropMs))
  }

  // --- Publicación ---

  private fun publish() {
    if (!dirty) return
    dirty = false
    val brewPhase = when (phase) {
      EspressoPhase.ARMED, EspressoPhase.CANCELLED -> BrewPhase.Armed
      EspressoPhase.PUMPING -> BrewPhase.Active(pouring = false)
      EspressoPhase.EXTRACTING -> BrewPhase.Active(pouring = true)
      EspressoPhase.FINISHED -> BrewPhase.Finished(checkNotNull(summary), rearmed = false, pourIgnored = false)
    }
    if (phase == EspressoPhase.PUMPING || phase == EspressoPhase.EXTRACTING) snapshot = samples.toList()
    val shot = phase != EspressoPhase.ARMED && phase != EspressoPhase.CANCELLED
    state = EspressoState(
      phase = phase,
      brew = BrewState(
        phase = brewPhase,
        samples = snapshot,
        currentStability = null,
        currentLevel = null,
        t0MonoMs = if (shot) t0 else null,
      ),
      firstDropMs = firstDropMs,
      alertFired = alertFired,
    )
  }

  private companion object {
    const val EPSILON = 1e-6
  }
}
