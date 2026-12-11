package dev.josueamaya.pourline.session

import kotlin.math.abs

/**
 * Los pasos previos de la sesión (§3.4): tarar, añadir la dosis, tarar para verter y verter. Con el flujo con gotero
 * (SPEC-014) son tarar con la jarra, [DRIPPER], dosis, [READY] y verter, sin segunda tara.
 *
 * [READY]: con gotero, la dosis ya está y la sesión aún no está armada, para nivelar el café (WDT) sin que la presión
 * cuente como agua. Se pasa a verter con "Listo para verter".
 */
enum class PrepStep { TARE, DRIPPER, DOSE, READY, TARE_FOR_POUR, POUR }

/**
 * Lo que la sesión muestra de los pasos previos.
 *
 * @param doseG la dosis capturada, en gramos; `null` sin captura o saltada.
 * @param doseSkipped el usuario saltó el paso de la dosis ("Saltar (sin dosis)"): no hay recaptura.
 * @param stableProgress 0..1: cuánto de la ventana de estabilidad del paso de la dosis se ha cumplido.
 * @param waitingTare se envió "Tarar" desde la app y aún no se confirma.
 * @param interrupted la báscula se desconectó durante los pasos previos y aún no ha vuelto.
 * @param beansDose la dosis es la de los granos pesados antes de moler y el café molido aún no se ha pesado: el paso 3
 *   pide añadirlo. Una recaptura (el café molido en la báscula) la sustituye y lo pone a `false`.
 * @param dripperFlow el método levanta el gotero (SPEC-014): los pasos son Tara (jarra), Gotero, Dosis y Verter.
 * @param dripperG el peso del gotero con el filtro, en gramos; `null` sin captura o saltado.
 * @param dripperSkipped el usuario saltó el paso del gotero: sin detección del levantamiento.
 * @param tareOffsetG lo tarado tras la tara de la jarra: 0 sin segunda tara; `null` si hubo una sin lectura válida previa.
 * @param espresso la sesión es de espresso (SPEC-015): un único paso previo, "Pon la taza y tara", sin dosis.
 */
data class PrepState(
  val step: PrepStep = PrepStep.TARE,
  val doseG: Double? = null,
  val doseSkipped: Boolean = false,
  val stableProgress: Float = 0f,
  val waitingTare: Boolean = false,
  val interrupted: Boolean = false,
  val beansDose: Boolean = false,
  val dripperFlow: Boolean = false,
  val dripperG: Double? = null,
  val dripperSkipped: Boolean = false,
  val tareOffsetG: Double? = 0.0,
  val espresso: Boolean = false,
) {
  /** Los pasos del flujo, en orden: cuatro, o cinco con gotero. */
  val steps: List<PrepStep>
    get() = if (dripperFlow) DRIPPER_STEPS else CLASSIC_STEPS

  /** El número del paso actual, desde 1, dentro de [steps]. */
  val stepNumber: Int get() = steps.indexOf(step) + 1

  private companion object {
    val CLASSIC_STEPS = listOf(PrepStep.TARE, PrepStep.DOSE, PrepStep.TARE_FOR_POUR, PrepStep.POUR)
    val DRIPPER_STEPS = listOf(PrepStep.TARE, PrepStep.DRIPPER, PrepStep.DOSE, PrepStep.READY, PrepStep.POUR)
  }
}

/** Lo que el gestor ejecuta por cuenta de [PrepFlow] (D42). */
sealed interface PrepEffect {
  /** Envía la tara a la báscula. */
  data object SendTare : PrepEffect

  /** Fija (o borra, con `null`) la dosis de la sesión, en gramos, sin tarar. */
  data class SetDose(val grams: Double?) : PrepEffect

  /**
   * Fija el peso del gotero de la sesión (`null`: sin detección del levantamiento) y lo tarado tras la tara de la jarra
   * ([tareOffsetG], `null` si se desconoce). Solo en el flujo con gotero, justo antes de [Arm] (SPEC-014).
   */
  data class SetDripper(val grams: Double?, val tareOffsetG: Double?) : PrepEffect

  /** Arma la `BrewSession`: desde aquí el agua empieza la preparación. */
  data object Arm : PrepEffect

  /** "Empezar timer": la `BrewSession` pasa a `Active` sin esperar al agua. */
  data object StartNow : PrepEffect
}

/**
 * Los umbrales de [PrepFlow] (D17, D19). La DOT no manda una bandera de peso estable ni se ha verificado que mande la
 * trama de tara, así que todo sale de los pesos y está aquí para poder calibrarlo con la báscula física.
 */
data class PrepConfig(
  val stableWindowMs: Long = 2_000,
  val stableToleranceG: Double = 0.3,
  val stableMinSamples: Int = 3,
  val minDoseG: Double = 1.0,
  /**
   * Peso mínimo para que una lectura estable sea el gotero con el filtro (SPEC-014). Además debe llegar al 150 % de la
   * dosis objetivo ([recaptureMaxShare]): así el café no se toma por el gotero si se taró con el gotero puesto.
   */
  val minDripperG: Double = 10.0,
  val autoCaptureMinShare: Double = 0.5,
  val recaptureMaxShare: Double = 1.5,
  /**
   * Con gotero y la sesión armada, un aumento sobre el gotero mayor que esta fracción de la dosis objetivo es agua: la
   * dosis ya no se recaptura (SPEC-014).
   */
  val armedRecaptureMaxShare: Double = 1.1,
  val recaptureDeltaG: Double = 0.3,
  val zeroToleranceG: Double = 0.3,
  val tareSettleMs: Long = 1_000,
  val tareTimeoutMs: Long = 5_000,
)

/**
 * Máquina pura de los pasos previos de la sesión: Tara → Dosis → Tara → Vertido. No sabe de Android ni de la báscula:
 * el gestor le pasa cada peso y ejecuta los [PrepEffect] que devuelve.
 *
 * - **Tara confirmada (D19):** vale la trama de tara, el peso en cero un segundo tras "Tarar" en la app (en los 5 s
 *   siguientes) o el peso que pasa de ≥ 1 g a cero estable sin tara enviada (botón físico).
 * - **Dosis (D17):** una ventana de 2 s con 3 lecturas como mínimo, una variación de 0,3 g como máximo y un peso de al
 *   menos el 50 % de la dosis objetivo. Antes de la segunda tara, otra ventana estable de hasta el 150 % que difiera
 *   más de 0,3 g sustituye a la dosis (recaptura), salvo que se saltara la dosis.
 *
 * **Flujo con gotero (SPEC-014):** Tara (con la jarra sola) → Gotero → Dosis → Listo → Verter, sin segunda tara. El
 * gotero se captura con una ventana estable de 2 s y al menos [PrepConfig.minDripperG] (y el 150 % de la dosis
 * objetivo); la dosis es la lectura menos el peso del gotero (o menos la última lectura si se saltó). Una dosis conocida
 * (granos pesados, o la conservada) se recaptura en el paso 3 como el aumento sobre el gotero. Con la dosis, el paso
 * [PrepStep.READY] espera a "Listo para verter" ([ready]) para que el WDT no arranque la sesión; ahí el café que se añade
 * aún corrige la dosis. Al pasar a verter emite [PrepEffect.SetDose], [PrepEffect.SetDripper] y [PrepEffect.Arm]. Una
 * tara posterior (solo la notifica una báscula con botón) se acumula en `tareOffsetG` con la lectura previa a ella.
 *
 * @param objectiveDoseG la dosis objetivo: la nominal de la receta o la de Preparar.
 * @param dripperFlow usa el flujo con gotero.
 */
class PrepFlow(
  private val objectiveDoseG: Double,
  private val config: PrepConfig = PrepConfig(),
  private val dripperFlow: Boolean = false,
) {

  var state = PrepState()
    private set

  private class Reading(val nowMs: Long, val grams: Double)

  private val window = ArrayDeque<Reading>()
  private var tareSentMs = 0L
  private var zeroSinceMs: Long? = null
  private var sawWeight = false

  /** La última lectura válida, en gramos; `null` sin ninguna (o tras reiniciar). */
  private var lastValidG: Double? = null

  /** Con gotero: lo que se resta a la lectura para obtener la dosis (el gotero, o la última lectura si se saltó). */
  private var doseBaseG = 0.0

  /** Con gotero: una tara en el paso de verter deja de recapturar la dosis. */
  private var tareInPour = false

  /** Con gotero: ya cayó agua en el paso de verter (el aumento pasó de [PrepConfig.armedRecaptureMaxShare]). */
  private var waterSeen = false

  /**
   * Empieza en el paso 1; con una dosis ya capturada ([knownDoseG]) el paso 2 se da por hecho (D24). [fromBeans]: esa
   * dosis es la de los granos pesados antes de moler ("Pesar granos").
   */
  fun start(knownDoseG: Double?, fromBeans: Boolean = false): List<PrepEffect> {
    reset()
    state = PrepState(doseG = knownDoseG, beansDose = fromBeans && knownDoseG != null, dripperFlow = dripperFlow)
    return emptyList()
  }

  /**
   * Empieza una sesión de espresso (SPEC-015, D23): un solo paso previo, la tara de la taza, que al confirmarse arma la
   * sesión sin pasar por la dosis ni por la segunda tara.
   */
  fun startEspresso(): List<PrepEffect> {
    reset()
    state = PrepState(espresso = true)
    return emptyList()
  }

  /** Una lectura de peso en gramos; solo importa mientras el paso no es el de verter. */
  fun onWeight(grams: Double, valid: Boolean, nowMs: Long): List<PrepEffect> {
    if (valid) lastValidG = grams
    val step = state.step
    if (step == PrepStep.POUR) return if (dripperFlow && valid) recaptureArmed(grams, nowMs) else emptyList()
    if (!valid) {
      window.clear()
      zeroSinceMs = null
      publishProgress()
      return emptyList()
    }
    return when (step) {
      PrepStep.TARE, PrepStep.TARE_FOR_POUR -> {
        val effects = tareWeight(grams, nowMs)
        if (effects.isEmpty() && step == PrepStep.TARE_FOR_POUR) recapture(grams, nowMs) else effects
      }
      PrepStep.DRIPPER -> stableDripper(grams, nowMs)
      PrepStep.DOSE -> if (dripperFlow) stableDoseOverDripper(grams, nowMs) else stableDose(grams, nowMs)
      PrepStep.READY -> recaptureReady(grams, nowMs)
      PrepStep.POUR -> emptyList()
    }
  }

  /** La báscula confirmó la tara (con la trama de tara). */
  fun onTared(@Suppress("UNUSED_PARAMETER") nowMs: Long): List<PrepEffect> = when (state.step) {
    PrepStep.TARE, PrepStep.TARE_FOR_POUR -> confirmTare()
    PrepStep.DRIPPER, PrepStep.DOSE, PrepStep.READY -> {
      if (dripperFlow) secondTare()
      emptyList()
    }
    PrepStep.POUR -> {
      // La `BrewSession` armada recibe la misma tara y suma su propio desplazamiento: aquí solo se deja de recapturar.
      if (dripperFlow) tareInPour = true
      emptyList()
    }
  }

  /** "Tarar" en la app: envía la tara y espera su confirmación. */
  fun tare(nowMs: Long): List<PrepEffect> {
    if (state.step != PrepStep.TARE && state.step != PrepStep.TARE_FOR_POUR) return emptyList()
    tareSentMs = nowMs
    zeroSinceMs = null
    window.clear()
    state = state.copy(waitingTare = true, stableProgress = 0f)
    return listOf(PrepEffect.SendTare)
  }

  /** "Saltar" en los pasos 1 y 3 (o 1 y 2 con gotero). */
  fun skip(): List<PrepEffect> = when (state.step) {
    PrepStep.TARE, PrepStep.TARE_FOR_POUR -> confirmTare()
    PrepStep.DRIPPER -> skipDripper()
    PrepStep.DOSE -> if (dripperFlow) skipDoseOverDripper() else emptyList()
    PrepStep.READY, PrepStep.POUR -> emptyList()
  }

  /**
   * "Capturar ahora": toma el peso actual como dosis (o, en el paso del gotero, como gotero), sin esperar a que sea
   * estable.
   */
  fun captureNow(grams: Double): List<PrepEffect> {
    if (state.step == PrepStep.DRIPPER) return if (grams > 0.0) captureDripper(round1(grams)) else emptyList()
    if (state.step != PrepStep.DOSE) return emptyList()
    val increase = grams - doseBaseG
    if (increase <= 0.0) return emptyList()
    return if (dripperFlow) captureDoseAndWait(round1(increase)) else captureDose(round1(increase))
  }

  /**
   * "Saltar (sin dosis)": sigue sin dosis y sin recaptura. Con gotero y una dosis conocida, el botón es «Saltar» y la
   * conserva.
   */
  fun skipDose(): List<PrepEffect> {
    if (state.step != PrepStep.DOSE) return emptyList()
    if (dripperFlow) return skipDoseOverDripper()
    enter(PrepStep.TARE_FOR_POUR, state.copy(doseG = null, doseSkipped = true))
    return emptyList()
  }

  /** "Empezar timer" en el paso de verter. */
  fun startTimer(): List<PrepEffect> = if (state.step == PrepStep.POUR) listOf(PrepEffect.StartNow) else emptyList()

  /** "Listo para verter": con el café ya nivelado, pasa a verter y arma la sesión. */
  fun ready(): List<PrepEffect> {
    if (state.step != PrepStep.READY) return emptyList()
    enter(PrepStep.POUR, state)
    return listOf(PrepEffect.SetDose(state.doseG), PrepEffect.SetDripper(state.dripperG, state.tareOffsetG), PrepEffect.Arm)
  }

  /**
   * "Reiniciar" con la preparación en marcha (por ejemplo, la arrancó la presión del WDT): conserva la dosis, el gotero y
   * las taras. Con gotero vuelve a [PrepStep.READY] sin armar; sin gotero se queda en verter y vuelve a armar. El café
   * solo se recaptura si antes no hubo agua ni una tara en el paso de verter: con agua en la báscula el aumento no es café.
   */
  fun rearm(): List<PrepEffect> {
    if (state.step != PrepStep.POUR) return emptyList()
    window.clear()
    if (!dripperFlow) return listOf(PrepEffect.Arm)
    enter(PrepStep.READY, state)
    return emptyList()
  }

  /** La dosis de la sesión se borró (por ejemplo, al cambiar de unidad). */
  fun forgetDose() {
    state = state.copy(doseG = null)
  }

  /** La báscula se desconectó: vuelve al paso 1 con la dosis, y avisa de la interrupción. */
  fun onDisconnected() {
    reset()
    state = forgetDripper(state).copy(step = PrepStep.TARE, waitingTare = false, stableProgress = 0f, interrupted = true)
  }

  /** La báscula volvió: puede haber perdido la tara, así que se empieza por el paso 1 (D24). */
  fun onReconnected() {
    reset()
    state = forgetDripper(state).copy(step = PrepStep.TARE, waitingTare = false, stableProgress = 0f, interrupted = false)
  }

  /** El gotero capturado y las taras se pierden con la conexión: tras reconectar se vuelve a tarar la jarra. */
  private fun forgetDripper(from: PrepState) = from.copy(dripperG = null, dripperSkipped = false, tareOffsetG = 0.0)

  // --- Tara ---

  private fun tareWeight(grams: Double, nowMs: Long): List<PrepEffect> {
    if (grams >= config.minDoseG) sawWeight = true
    if (abs(grams) > config.zeroToleranceG) {
      zeroSinceMs = null
      expireTare(nowMs)
      return emptyList()
    }
    val since = zeroSinceMs ?: nowMs.also { zeroSinceMs = it }
    if (state.waitingTare) {
      // (b) tras "Tarar": cuenta desde el envío y solo dentro del plazo.
      if (nowMs - tareSentMs > config.tareTimeoutMs) {
        state = state.copy(waitingTare = false)
        return emptyList()
      }
      if (nowMs - maxOf(since, tareSentMs) >= config.tareSettleMs) return confirmTare()
    } else if (sawWeight && nowMs - since >= config.tareSettleMs) {
      // (c) el peso pasó de ≥ 1 g a cero sin tara enviada: el botón de la báscula.
      return confirmTare()
    }
    return emptyList()
  }

  private fun expireTare(nowMs: Long) {
    if (state.waitingTare && nowMs - tareSentMs > config.tareTimeoutMs) state = state.copy(waitingTare = false)
  }

  private fun confirmTare(): List<PrepEffect> {
    if (dripperFlow && state.step == PrepStep.TARE) {
      enter(PrepStep.DRIPPER, state.copy(waitingTare = false))
      return emptyList()
    }
    val next = if (state.step == PrepStep.TARE && !state.espresso) {
      if (state.doseG != null || state.doseSkipped) PrepStep.TARE_FOR_POUR else PrepStep.DOSE
    } else {
      PrepStep.POUR
    }
    enter(next, state.copy(waitingTare = false))
    return if (next == PrepStep.POUR) listOf(PrepEffect.Arm) else emptyList()
  }

  // --- Gotero (SPEC-014) ---

  private fun stableDripper(grams: Double, nowMs: Long): List<PrepEffect> {
    // Una lectura del tamaño de la dosis es el café sobre un gotero tarado, no el gotero.
    val minG = maxOf(config.minDripperG, objectiveDoseG * config.recaptureMaxShare)
    val stable = pushReading(grams, nowMs, minG = minG, maxG = Double.MAX_VALUE) ?: return emptyList()
    return captureDripper(round1(stable))
  }

  private fun captureDripper(dripper: Double): List<PrepEffect> {
    doseBaseG = dripper
    enter(PrepStep.DOSE, state.copy(dripperG = dripper, dripperSkipped = false))
    return emptyList()
  }

  /** Sin gotero: la dosis será el aumento sobre la última lectura, y la sesión no detecta el levantamiento. */
  private fun skipDripper(): List<PrepEffect> {
    doseBaseG = lastValidG ?: 0.0
    enter(PrepStep.DOSE, state.copy(dripperG = null, dripperSkipped = true))
    return emptyList()
  }

  /**
   * Una tara tras la de la jarra: la lectura previa a ella se suma a lo tarado y, en el paso de la dosis, se resta de la
   * base para que la dosis siga siendo el aumento sobre el gotero. Sin lectura válida previa, lo tarado se desconoce.
   */
  private fun secondTare() {
    val before = lastValidG
    state = state.copy(tareOffsetG = if (before == null) null else state.tareOffsetG?.plus(before), stableProgress = 0f)
    if (state.step == PrepStep.DOSE || state.step == PrepStep.READY) doseBaseG = if (before == null) 0.0 else doseBaseG - before
    window.clear()
    // Tras tarar, la báscula marca cero hasta que cambie el peso.
    lastValidG = 0.0
  }

  // --- Dosis con gotero ---

  /**
   * En el paso de la dosis con gotero la ventana estable se mide sobre el aumento de peso. Sin dosis conocida, el
   * aumento (≥ 50 % del objetivo) es la dosis; con una conocida, una ventana entre el 50 % y el 150 % la sustituye si
   * difiere más de 0,3 g.
   */
  private fun stableDoseOverDripper(grams: Double, nowMs: Long): List<PrepEffect> {
    val known = state.doseG
    val maxG = if (known != null) objectiveDoseG * config.recaptureMaxShare else Double.MAX_VALUE
    val stable = pushReading(grams - doseBaseG, nowMs, minG = minDoseWeight(), maxG = maxG) ?: return emptyList()
    val dose = round1(stable)
    val keep = known != null && abs(dose - known) <= config.recaptureDeltaG
    return captureDoseAndWait(if (keep) known!! else dose)
  }

  /** "Saltar" en el paso de la dosis: conserva la dosis conocida o sigue sin dosis. */
  private fun skipDoseOverDripper(): List<PrepEffect> {
    val known = state.doseG
    return if (known != null) waitReady(known, state.copy(beansDose = false)) else waitReady(null, state.copy(doseG = null, doseSkipped = true))
  }

  private fun captureDoseAndWait(dose: Double): List<PrepEffect> =
    waitReady(dose, state.copy(doseG = dose, doseSkipped = false, beansDose = false))

  /** Con la dosis, espera a "Listo para verter" ([ready]) sin armar la sesión: así el WDT no cuenta como agua. */
  private fun waitReady(dose: Double?, next: PrepState): List<PrepEffect> {
    enter(PrepStep.READY, next)
    return listOf(PrepEffect.SetDose(dose))
  }

  /**
   * En [PrepStep.READY], el café que se añade tras una captura temprana aún corrige la dosis (ventana estable de hasta el
   * 150 % del objetivo; la presión del WDT no se mantiene estable 2 s). No tras saltar la dosis, ni tras agua o una tara
   * en el paso de verter (al volver con "Reiniciar").
   */
  private fun recaptureReady(grams: Double, nowMs: Long): List<PrepEffect> {
    if (tareInPour || waterSeen) return emptyList()
    return recapture(grams - doseBaseG, nowMs)
  }

  /**
   * Mientras la sesión sigue armada, el café que se añade tras una captura temprana corrige la dosis. Un aumento mayor
   * que el 110 % de la dosis objetivo es agua (un chorro que aún no arrancó la sesión): desde ahí no hay recaptura.
   */
  private fun recaptureArmed(grams: Double, nowMs: Long): List<PrepEffect> {
    if (state.doseSkipped || tareInPour || waterSeen) return emptyList()
    val increase = grams - doseBaseG
    if (increase > objectiveDoseG * config.armedRecaptureMaxShare) {
      waterSeen = true
      window.clear()
      publishProgress()
      return emptyList()
    }
    return recapture(increase, nowMs)
  }

  // --- Dosis ---

  private fun stableDose(grams: Double, nowMs: Long): List<PrepEffect> {
    val stable = pushReading(grams, nowMs, minG = minDoseWeight(), maxG = Double.MAX_VALUE) ?: return emptyList()
    return captureDose(round1(stable))
  }

  /** En el paso 3, antes de tarar: una nueva ventana estable entre el 50 % y el 150 % sustituye a la dosis. */
  private fun recapture(grams: Double, nowMs: Long): List<PrepEffect> {
    if (state.doseSkipped || state.waitingTare) return emptyList()
    val stable = pushReading(grams, nowMs, minG = minDoseWeight(), maxG = objectiveDoseG * config.recaptureMaxShare) ?: return emptyList()
    val dose = round1(stable)
    val current = state.doseG
    if (current != null && abs(dose - current) <= config.recaptureDeltaG) {
      // El café molido pesa lo mismo que los granos: la dosis no cambia, pero el café ya está en la báscula.
      if (state.beansDose) state = state.copy(beansDose = false)
      return emptyList()
    }
    state = state.copy(doseG = dose, beansDose = false)
    return listOf(PrepEffect.SetDose(dose))
  }

  private fun captureDose(dose: Double): List<PrepEffect> {
    enter(PrepStep.TARE_FOR_POUR, state.copy(doseG = dose, doseSkipped = false))
    return listOf(PrepEffect.SetDose(dose))
  }

  private fun minDoseWeight(): Double = maxOf(config.minDoseG, objectiveDoseG * config.autoCaptureMinShare)

  /**
   * Añade la lectura a la ventana y devuelve la media si ya hay una ventana estable (con el peso entre [minG] y
   * [maxG]); si no, `null` y actualiza el progreso.
   */
  private fun pushReading(grams: Double, nowMs: Long, minG: Double, maxG: Double): Double? {
    window.addLast(Reading(nowMs, grams))
    // Sale de la ventana lo que rompe la tolerancia (lo más antiguo primero).
    while (window.size > 1 && spread() > config.stableToleranceG) window.removeFirst()
    // Se conserva una lectura anterior al inicio de la ventana para poder medir su duración completa.
    while (window.size > 1 && window.elementAt(1).nowMs <= nowMs - config.stableWindowMs) window.removeFirst()
    val span = nowMs - window.first().nowMs
    val mean = window.map { it.grams }.average()
    val inRange = mean in minG..maxG
    val progress = if (inRange) (span.toFloat() / config.stableWindowMs).coerceIn(0f, 1f) else 0f
    if (progress != state.stableProgress) state = state.copy(stableProgress = progress)
    val stable = inRange && span >= config.stableWindowMs && window.size >= config.stableMinSamples
    return if (stable) mean else null
  }

  private fun spread(): Double {
    var min = Double.MAX_VALUE
    var max = -Double.MAX_VALUE
    for (r in window) {
      if (r.grams < min) min = r.grams
      if (r.grams > max) max = r.grams
    }
    return max - min
  }

  private fun publishProgress() {
    if (state.stableProgress != 0f) state = state.copy(stableProgress = 0f)
  }

  private fun enter(step: PrepStep, next: PrepState) {
    window.clear()
    zeroSinceMs = null
    sawWeight = false
    state = next.copy(step = step, stableProgress = 0f)
  }

  private fun reset() {
    window.clear()
    zeroSinceMs = null
    sawWeight = false
    tareSentMs = 0L
    lastValidG = null
    doseBaseG = 0.0
    tareInPour = false
    waterSeen = false
  }

  private fun round1(value: Double): Double = Math.round(value * 10.0) / 10.0
}
