package dev.josueamaya.pourline.scale

import dev.josueamaya.pourline.protocol.Cmd
import dev.josueamaya.pourline.protocol.Frame
import dev.josueamaya.pourline.protocol.Op
import dev.josueamaya.pourline.protocol.ScaleCommands
import dev.josueamaya.pourline.protocol.ScaleMessage
import dev.josueamaya.pourline.protocol.ScaleMessageParser
import dev.josueamaya.pourline.session.Sensitivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Plazo único de una petición: lo que tarda en decidirse, tanto una lectura como una escritura con su relectura. */
const val REQUEST_TIMEOUT_MS = 3_000L

/**
 * Lo que espera una escritura a su `Ack` antes de releer. La DOT contesta en unos 200 ms, pero si se relee en el acto
 * responde a la lectura con el valor **anterior** (unidad y auto-apagado, probado el 2026-12-04), y ese valor viejo
 * volvía a la pantalla. La relectura queda como respaldo para una báscula que no mande `Ack`.
 */
const val ACK_GRACE_MS = 1_000L

/** Cómo acabó una [request]. */
sealed interface RequestResult {
  /** [value] es la relectura (o la notificación) que confirmó; `null` si confirmó el `Ack` o no hay valor que leer. */
  data class Confirmed(val value: ScaleMessage? = null) : RequestResult

  /** La báscula contestó con un `Ack` de error, o con un valor distinto del pedido y sin confirmar al vencer el plazo. */
  data object Rejected : RequestResult

  /** No llegó nada dentro del plazo. */
  data object NoResponse : RequestResult

  /** La conexión no estaba en `Ready`, o dejó de estarlo mientras se esperaba. */
  data object Disconnected : RequestResult
}

private sealed interface RequestEvent {
  data class Received(val message: ScaleMessage) : RequestEvent

  data object Lost : RequestEvent
}

/**
 * Envía [frame] y espera la respuesta, con un único plazo de [timeoutMs] para todo el intercambio. Se suscribe a
 * `messages` **antes** de enviar.
 *
 * - **Lectura:** se confirma con el primer mensaje de valor del mismo `cmd`.
 * - **Escritura con [reread]** (por defecto): se espera el `Ack` hasta [ackGraceMs] y, si no ha decidido nada, se
 *   envía la lectura del mismo `cmd`. La DOT manda `Ack` a cada escritura, pero contesta a una lectura inmediata con el
 *   valor anterior ([ACK_GRACE_MS]). Se confirma con lo primero que llegue: el `Ack` correcto o un valor (relectura o
 *   notificación) igual al pedido ([sameSetting]). Un `Ack` con error rechaza en el acto. Un valor distinto no decide
 *   solo, porque la báscula puede aplicar el cambio con retraso o mandar el `Ack` después de contestar a la lectura:
 *   al vencer el plazo, si llegó alguno, es [RequestResult.Rejected].
 * - **Escritura sin [reread]** (por ejemplo `forgetDevice()`, que no tiene valor que releer): la decide solo su `Ack`.
 *
 * @throws IllegalArgumentException si se pide releer una escritura sin valor (ver [requestedValue]).
 */
suspend fun ScaleConnection.request(
  frame: Frame,
  timeoutMs: Long = REQUEST_TIMEOUT_MS,
  reread: Boolean = frame.op == Op.WRITE,
  ackGraceMs: Long = ACK_GRACE_MS,
): RequestResult {
  val isWrite = frame.op == Op.WRITE
  val requested = if (isWrite && reread) {
    requireNotNull(requestedValue(frame)) { "La trama $frame no tiene un valor que releer" }
  } else {
    null
  }
  if (state.value != ConnectionState.Ready) return RequestResult.Disconnected

  return coroutineScope {
    val inbox = Channel<RequestEvent>(Channel.UNLIMITED)
    // Las dos suscripciones arrancan sin despachar: quedan registradas antes de que se envíe nada.
    val watchers = listOf(
      launch(start = CoroutineStart.UNDISPATCHED) {
        messages.collect { inbox.trySend(RequestEvent.Received(it)) }
      },
      launch(start = CoroutineStart.UNDISPATCHED) {
        state.first { it != ConnectionState.Ready }
        inbox.trySend(RequestEvent.Lost)
      },
    )
    var sawOtherValue = false
    try {
      val decided = withTimeoutOrNull<RequestResult>(timeoutMs) {
        try {
          send(frame)
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          return@withTimeoutOrNull if (state.value == ConnectionState.Ready) RequestResult.NoResponse else RequestResult.Disconnected
        }
        suspend fun awaitDecision(): RequestResult {
          while (true) {
            val result = when (val event = inbox.receive()) {
              RequestEvent.Lost -> RequestResult.Disconnected
              is RequestEvent.Received -> decide(frame, requested, event.message) { sawOtherValue = true }
            }
            if (result != null) return result
          }
        }
        if (requested != null) {
          withTimeoutOrNull(ackGraceMs) { awaitDecision() }?.let { return@withTimeoutOrNull it }
          try {
            send(ScaleCommands.read(frame.cmd))
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            // Solo falló la relectura: se sigue esperando el Ack hasta el plazo.
          }
        }
        awaitDecision()
      }
      decided ?: if (sawOtherValue) RequestResult.Rejected else RequestResult.NoResponse
    } finally {
      watchers.forEach { it.cancel() }
      inbox.close()
    }
  }
}

/**
 * Qué decide [message] sobre [frame], o `null` si no decide nada (otro comando, un valor distinto del pedido...).
 * [onOtherValue] avisa de un valor distinto del pedido, que solo cuenta si al vencer el plazo no llegó nada mejor.
 */
private fun decide(frame: Frame, requested: ScaleMessage?, message: ScaleMessage, onOtherValue: () -> Unit): RequestResult? =
  when {
    // Una lectura se confirma con el primer valor de su comando; un Ack no la decide.
    frame.op != Op.WRITE -> if (message.valueCmd == frame.cmd) RequestResult.Confirmed(message) else null
    message is ScaleMessage.Ack ->
      if (message.cmd != frame.cmd) null else if (message.success) RequestResult.Confirmed(null) else RequestResult.Rejected
    // Una escritura sin relectura solo la decide su Ack.
    requested == null || message.valueCmd != frame.cmd -> null
    sameSetting(message, requested) -> RequestResult.Confirmed(message)
    else -> {
      onOtherValue()
      null
    }
  }

/** El comando al que pertenece un mensaje de valor, o `null` si no es de ninguno (`Ack`, `Unknown`). */
internal val ScaleMessage.valueCmd: Int?
  get() = when (this) {
    is ScaleMessage.Weight -> Cmd.WEIGHT
    is ScaleMessage.Timer -> Cmd.TIMER
    is ScaleMessage.Battery -> Cmd.BATTERY
    is ScaleMessage.UnitChanged -> Cmd.WEIGHT_UNIT
    is ScaleMessage.Sound -> Cmd.SOUND
    is ScaleMessage.BrewModeStage -> Cmd.BREW_MODE
    is ScaleMessage.PowderWaterRatio -> Cmd.POWDER_WATER_RATIO
    is ScaleMessage.RatioControl -> Cmd.RATIO_CONTROL
    is ScaleMessage.EspressoSaturation -> Cmd.ESPRESSO_SATURATION
    is ScaleMessage.Tared -> Cmd.TARE
    is ScaleMessage.DeviceName -> Cmd.DEVICE_NAME
    is ScaleMessage.FirmwareVersion -> Cmd.FIRMWARE_VERSION
    is ScaleMessage.SerialNumber -> Cmd.SERIAL_NUMBER
    is ScaleMessage.Model -> Cmd.MODEL
    is ScaleMessage.StandbyTime -> Cmd.STANDBY_TIME
    is ScaleMessage.Sensitivity -> Cmd.SENSITIVITY
    is ScaleMessage.Precision -> Cmd.PRECISION
    is ScaleMessage.Brightness -> Cmd.BRIGHTNESS
    is ScaleMessage.PowerOff -> Cmd.POWER_OFF
    is ScaleMessage.FactoryReset -> Cmd.FACTORY_RESET
    is ScaleMessage.ForgetDevice -> Cmd.FORGET_DEVICE
    is ScaleMessage.Ack, is ScaleMessage.Unknown -> null
  }

/** Escrituras sin un valor que la báscula pueda devolver: no se releen. */
private val CMDS_WITHOUT_VALUE = setOf(Cmd.TARE, Cmd.POWER_OFF, Cmd.FACTORY_RESET, Cmd.FORGET_DEVICE)

/**
 * El valor que pide una escritura, interpretando su payload como si fuera la respuesta a una lectura del mismo `cmd`
 * (`[5, nivel]` da `Sensitivity(nivel)`, `[hi, lo, 0, 0]` da `StandbyTime(s, 0)`). `null` si no tiene valor que releer
 * (tara, apagar, restablecer y olvidar) o si el payload no se entiende.
 */
internal fun requestedValue(frame: Frame): ScaleMessage? {
  if (frame.cmd in CMDS_WITHOUT_VALUE) return null
  return ScaleMessageParser().parse(Frame(Op.READ, frame.cmd, frame.payload)).takeUnless { it is ScaleMessage.Unknown }
}

/**
 * Si [a] y [b] son el mismo ajuste. La relectura del auto-apagado puede traer otro `normal_standby` y la del nombre,
 * bytes nulos, así que `StandbyTime` compara solo los segundos y `DeviceName`, el texto limpio ([cleanDeviceText]).
 * `Sensitivity` compara la opción que se muestra ([Sensitivity.fromLevel]): cualquier nivel que no sea 1 o 2 es Baja.
 */
internal fun sameSetting(a: ScaleMessage, b: ScaleMessage): Boolean = when {
  a is ScaleMessage.StandbyTime && b is ScaleMessage.StandbyTime -> a.first == b.first
  a is ScaleMessage.DeviceName && b is ScaleMessage.DeviceName -> cleanDeviceText(a.name) == cleanDeviceText(b.name)
  a is ScaleMessage.Sensitivity && b is ScaleMessage.Sensitivity ->
    Sensitivity.fromLevel(a.level) == Sensitivity.fromLevel(b.level)
  else -> a == b
}

/** Quita los bytes nulos y los espacios de un texto de la báscula; `null` si queda vacío. */
fun cleanDeviceText(text: String?): String? = text?.replace("\u0000", "")?.trim()?.takeIf { it.isNotEmpty() }
