package dev.josueamaya.pourline.brew

import dev.josueamaya.pourline.protocol.ScaleMessage
import dev.josueamaya.pourline.protocol.TimerStatus
import dev.josueamaya.pourline.protocol.WeightUnit
import kotlin.math.roundToInt

/**
 * Báscula falsa que alimenta una [EspressoSession]: genera un `ScaleMessage.Weight` cada 100 ms y cuantiza como la
 * báscula (×10 en g, ×100 en oz). También simula el temporizador: aplica `StartTimer`, `PauseTimer` y `ResetTimer` a
 * [timer] y devuelve a la sesión la notificación `Timer`, como haría la báscula.
 *
 * El peso es el neto (ya tarado). [rise], [hold] y [spike] lo mueven; [sample] manda una lectura con el peso y el flujo
 * que se quieran.
 */
class FakeEspressoScale(
  config: EspressoConfig = EspressoConfig(),
  startMs: Long = 10_000,
  var unit: WeightUnit = WeightUnit.GRAMS,
) {
  val session = EspressoSession(config)
  var nowMs = startMs
    private set
  var timer = TimerStatus.RESET

  /** El peso neto actual, en gramos. */
  var netG = 0.0
    private set

  /** Todos los efectos que ha producido la sesión, en orden. */
  val effects = mutableListOf<BrewEffect>()

  val state: EspressoState get() = session.state
  val phase: EspressoPhase get() = session.state.phase
  val finished: BrewSummary
    get() = (session.state.brew.phase as BrewPhase.Finished).summary
  val finishedBrews: List<FinishedBrew> get() = effects.filterIsInstance<BrewEffect.Finished>().map { it.brew }
  val startTimerCount: Int get() = effects.count { it == BrewEffect.StartTimer }
  val pauseTimerCount: Int get() = effects.count { it == BrewEffect.PauseTimer }
  val resetTimerCount: Int get() = effects.count { it == BrewEffect.ResetTimer }
  val alertCount: Int get() = effects.count { it == BrewEffect.YieldAlert }
  val cancelledCount: Int get() = effects.count { it is BrewEffect.Cancelled }

  fun clearEffects() = effects.clear()

  fun arm(target: EspressoTarget? = null, alertOffsetG: Double = 2.0, doseG: Double? = 18.0) = session.arm(target, alertOffsetG, doseG)

  private fun apply(produced: List<BrewEffect>): List<BrewEffect> {
    effects += produced
    for (effect in produced) {
      val status = when (effect) {
        BrewEffect.StartTimer -> TimerStatus.RUNNING
        BrewEffect.PauseTimer -> TimerStatus.PAUSED
        BrewEffect.ResetTimer -> TimerStatus.RESET
        is BrewEffect.Finished, is BrewEffect.Cancelled, BrewEffect.YieldAlert -> continue
      }
      timer = status
      apply(session.onTimer(status, nowMs))
    }
    return produced
  }

  /** Una lectura, [STEP_MS] después de la anterior, con el peso neto [weightG] y el flujo [flowGps]. */
  fun sample(weightG: Double = netG, flowGps: Double = 0.0, outOfRange: Boolean = false) {
    nowMs += STEP_MS
    netG = weightG
    val factor = if (unit == WeightUnit.OUNCES) 1 / GRAMS_PER_OUNCE else 1.0
    val message = ScaleMessage.Weight(
      rawWeight = (weightG * factor * unit.divisor).roundToInt(),
      rawFlow = (flowGps * factor * unit.divisor).roundToInt(),
      seconds = 0,
      unit = unit,
      outOfRange = outOfRange,
    )
    apply(session.onWeight(message, nowMs, timer))
  }

  /** El peso sube a [gps] g/s durante [ms]. */
  fun rise(gps: Double, ms: Int) = repeat(ms / STEP_MS.toInt()) { sample(netG + gps * STEP_MS / 1000.0, gps) }

  /** El peso se queda como está, sin flujo, durante [ms]. */
  fun hold(ms: Int) = repeat(ms / STEP_MS.toInt()) { sample(netG, 0.0) }

  /** Una sola lectura [g] por encima del peso actual, que después vuelve a él: un golpe a la taza. */
  fun spike(g: Double) {
    sample(netG + g, 0.0)
    sample(netG - g, 0.0)
  }

  /** Pasa el tiempo sin que lleguen notificaciones. */
  fun advance(ms: Long) {
    nowMs += ms
  }

  /** La báscula avisa de la tara: el peso neto pasa a ser cero. */
  fun tare() {
    netG = 0.0
    apply(session.onTared(nowMs))
  }

  /** La báscula avisa de un cambio del temporizador (por ejemplo, el usuario lo pausa). */
  fun timerEvent(status: TimerStatus) {
    timer = status
    apply(session.onTimer(status, nowMs))
  }

  fun start() = apply(session.start(nowMs))

  fun tick() = apply(session.onTick(nowMs))

  fun finish() = apply(session.finish(nowMs))

  fun disconnect() = apply(session.onDisconnected(nowMs))

  companion object {
    const val STEP_MS = 100L
  }
}
