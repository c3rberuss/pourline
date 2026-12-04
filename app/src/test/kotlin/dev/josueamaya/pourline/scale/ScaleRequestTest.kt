package dev.josueamaya.pourline.scale

import dev.josueamaya.pourline.protocol.Cmd
import dev.josueamaya.pourline.protocol.Frame
import dev.josueamaya.pourline.protocol.Op
import dev.josueamaya.pourline.protocol.ScaleCommands
import dev.josueamaya.pourline.protocol.ScaleMessage
import dev.josueamaya.pourline.protocol.WeightUnit
import dev.josueamaya.pourline.session.FakeScaleConnection
import java.io.IOException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** `request()` con una `ScaleConnection` falsa y el reloj virtual de `runTest` (SPEC-013 §3.2). */
@OptIn(ExperimentalCoroutinesApi::class)
class ScaleRequestTest {

  private fun ready() = FakeScaleConnection().also { it.state.value = ConnectionState.Ready }

  private val setSoundOff = ScaleCommands.setSound(false)
  private val soundOff = ScaleMessage.Sound(false)
  private val soundOn = ScaleMessage.Sound(true)
  private val soundAckOk = ScaleMessage.Ack(Cmd.SOUND, success = true)
  private val soundAckError = ScaleMessage.Ack(Cmd.SOUND, success = false)

  private fun TestScope.requestAsync(
    connection: ScaleConnection,
    frame: Frame,
    reread: Boolean = frame.op == Op.WRITE,
  ): Deferred<RequestResult> = async { connection.request(frame, reread = reread) }

  private suspend fun TestScope.emit(connection: FakeScaleConnection, vararg messages: ScaleMessage) {
    messages.forEach { connection.messages.emit(it) }
    runCurrent()
  }

  @Test
  fun `a read is confirmed with the first value of its command`() = runTest {
    val connection = ready()
    val result = requestAsync(connection, ScaleCommands.read(Cmd.SOUND))
    runCurrent()

    emit(connection, ScaleMessage.Battery(80, 0))
    assertFalse(result.isCompleted)
    emit(connection, soundAckOk)
    assertFalse("un Ack no decide una lectura", result.isCompleted)
    emit(connection, soundOn)

    assertEquals(RequestResult.Confirmed(soundOn), result.await())
    assertEquals(listOf(ScaleCommands.read(Cmd.SOUND)), connection.sent)
  }

  @Test
  fun `a write rereads only when the ack does not arrive within the grace`() = runTest {
    val connection = ready()
    val result = requestAsync(connection, setSoundOff)
    runCurrent()

    assertEquals("espera el Ack antes de releer", listOf(setSoundOff), connection.sent)
    advanceTimeBy(ACK_GRACE_MS - 1)
    runCurrent()
    assertEquals(listOf(setSoundOff), connection.sent)
    advanceTimeBy(1)
    runCurrent()
    assertEquals(listOf(setSoundOff, ScaleCommands.read(Cmd.SOUND)), connection.sent)
    assertFalse(result.isCompleted)
    emit(connection, soundOff)
    assertEquals(RequestResult.Confirmed(soundOff), result.await())
  }

  @Test
  fun `an ack within the grace confirms without rereading`() = runTest {
    val connection = ready()
    val result = requestAsync(connection, setSoundOff)
    runCurrent()
    advanceTimeBy(200)

    emit(connection, soundAckOk)

    assertEquals(RequestResult.Confirmed(null), result.await())
    assertEquals("la DOT contestaría a la relectura con el valor viejo", listOf(setSoundOff), connection.sent)
  }

  @Test
  fun `a write is confirmed by its ack alone`() = runTest {
    val connection = ready()
    val result = requestAsync(connection, setSoundOff)
    runCurrent()

    emit(connection, soundAckOk)

    assertEquals(RequestResult.Confirmed(null), result.await())
  }

  @Test
  fun `a write is confirmed by the reread alone`() = runTest {
    val connection = ready()
    val result = requestAsync(connection, setSoundOff)
    runCurrent()

    emit(connection, soundOff)

    assertEquals(RequestResult.Confirmed(soundOff), result.await())
  }

  @Test
  fun `with both the first one decides`() = runTest {
    val reread = ready()
    val rereadFirst = requestAsync(reread, setSoundOff)
    runCurrent()
    emit(reread, soundOff, soundAckOk)
    assertEquals(RequestResult.Confirmed(soundOff), rereadFirst.await())

    val ack = ready()
    val ackFirst = requestAsync(ack, setSoundOff)
    runCurrent()
    emit(ack, soundAckOk)
    assertEquals("confirma sin esperar a la relectura", RequestResult.Confirmed(null), ackFirst.await())
  }

  @Test
  fun `a reread with another value does not decide on its own`() = runTest {
    val connection = ready()
    val result = requestAsync(connection, setSoundOff)
    runCurrent()

    emit(connection, soundOn)
    advanceTimeBy(2_999)
    runCurrent()

    assertFalse(result.isCompleted)
    result.cancel()
  }

  @Test
  fun `a reread with another value and no ack is rejected at the deadline`() = runTest {
    val connection = ready()
    val result = requestAsync(connection, setSoundOff)
    runCurrent()
    emit(connection, soundOn)

    advanceTimeBy(3_000)
    runCurrent()

    assertEquals(RequestResult.Rejected, result.await())
  }

  @Test
  fun `a late correct ack after an old-value reread confirms`() = runTest {
    val connection = ready()
    val result = requestAsync(connection, setSoundOff)
    runCurrent()
    emit(connection, soundOn)
    advanceTimeBy(2_000)

    emit(connection, soundAckOk)

    assertEquals(RequestResult.Confirmed(null), result.await())
  }

  @Test
  fun `a late value equal to the request after an old-value reread confirms`() = runTest {
    val connection = ready()
    val result = requestAsync(connection, setSoundOff)
    runCurrent()
    emit(connection, soundOn)
    advanceTimeBy(2_000)

    emit(connection, soundOff)

    assertEquals(RequestResult.Confirmed(soundOff), result.await())
  }

  @Test
  fun `a failed ack is rejected at once`() = runTest {
    val plain = ready()
    val first = requestAsync(plain, setSoundOff)
    runCurrent()
    emit(plain, soundAckError)
    assertEquals(RequestResult.Rejected, first.await())

    val afterOther = ready()
    val second = requestAsync(afterOther, setSoundOff)
    runCurrent()
    emit(afterOther, soundOn)
    assertFalse(second.isCompleted)
    emit(afterOther, soundAckError)
    assertEquals(RequestResult.Rejected, second.await())
  }

  @Test
  fun `a value or an ack of another command does not decide`() = runTest {
    val connection = ready()
    val result = requestAsync(connection, setSoundOff)
    runCurrent()

    emit(connection, ScaleMessage.Ack(Cmd.WEIGHT_UNIT, success = true), ScaleMessage.Ack(Cmd.WEIGHT_UNIT, success = false))
    emit(connection, ScaleMessage.UnitChanged(WeightUnit.OUNCES), ScaleMessage.Precision(1))
    assertFalse(result.isCompleted)

    advanceTimeBy(3_000)
    runCurrent()
    assertEquals("ningún valor de otro comando cuenta como otro valor", RequestResult.NoResponse, result.await())
  }

  @Test
  fun `the standby reread compares only the seconds`() = runTest {
    val connection = ready()
    val confirmed = requestAsync(connection, ScaleCommands.setStandbyTime(5))
    runCurrent()
    val reread = ScaleMessage.StandbyTime(300, 600)
    emit(connection, reread)
    assertEquals(RequestResult.Confirmed(reread), confirmed.await())

    val other = ready()
    val rejected = requestAsync(other, ScaleCommands.setStandbyTime(5))
    runCurrent()
    emit(other, ScaleMessage.StandbyTime(600, 0))
    assertFalse(rejected.isCompleted)
    advanceTimeBy(3_000)
    runCurrent()
    assertEquals(RequestResult.Rejected, rejected.await())
  }

  @Test
  fun `the sensitivity reread compares the shown option`() = runTest {
    // Baja se escribe como nivel 3, pero cualquier nivel que no sea 1 o 2 se muestra como Baja.
    val connection = ready()
    val confirmed = requestAsync(connection, ScaleCommands.setSensitivity(2))
    runCurrent()
    val reread = ScaleMessage.Sensitivity(0)
    emit(connection, reread)
    assertEquals(RequestResult.Confirmed(reread), confirmed.await())

    val other = ready()
    val rejected = requestAsync(other, ScaleCommands.setSensitivity(2))
    runCurrent()
    emit(other, ScaleMessage.Sensitivity(2))
    advanceTimeBy(3_000)
    runCurrent()
    assertEquals("Media no es Baja", RequestResult.Rejected, rejected.await())
  }

  @Test
  fun `the name reread ignores null bytes and spaces`() = runTest {
    val connection = ready()
    val confirmed = requestAsync(connection, ScaleCommands.setDeviceName("Mi DOT"))
    runCurrent()
    val reread = ScaleMessage.DeviceName("Mi DOT\u0000\u0000")
    emit(connection, reread)
    assertEquals(RequestResult.Confirmed(reread), confirmed.await())

    val other = ready()
    val rejected = requestAsync(other, ScaleCommands.setDeviceName("Mi DOT"))
    runCurrent()
    emit(other, ScaleMessage.DeviceName("DOT"))
    advanceTimeBy(3_000)
    runCurrent()
    assertEquals(RequestResult.Rejected, rejected.await())
  }

  @Test
  fun `a write without reread is decided only by its ack`() = runTest {
    val frame = ScaleCommands.forgetDevice()
    val forgetAck = { ok: Boolean -> ScaleMessage.Ack(Cmd.FORGET_DEVICE, ok) }

    val connection = ready()
    val confirmed = requestAsync(connection, frame, reread = false)
    runCurrent()
    assertEquals("no envía ninguna lectura", listOf(frame), connection.sent)
    emit(connection, ScaleMessage.ForgetDevice(0))
    assertFalse("un valor no decide una escritura sin relectura", confirmed.isCompleted)
    emit(connection, forgetAck(true))
    assertEquals(RequestResult.Confirmed(null), confirmed.await())

    val failed = ready()
    val rejected = requestAsync(failed, frame, reread = false)
    runCurrent()
    emit(failed, forgetAck(false))
    assertEquals(RequestResult.Rejected, rejected.await())

    val silent = ready()
    val noResponse = requestAsync(silent, frame, reread = false)
    runCurrent()
    advanceTimeBy(3_000)
    runCurrent()
    assertEquals(RequestResult.NoResponse, noResponse.await())
  }

  @Test
  fun `rereading a frame without a value throws`() = runTest {
    val connection = ready()

    try {
      connection.request(ScaleCommands.forgetDevice())
      fail("debía lanzar IllegalArgumentException")
    } catch (expected: IllegalArgumentException) {
      // esperado
    }
    assertTrue(connection.sent.isEmpty())
  }

  @Test
  fun `no answer within the timeout is no response`() = runTest {
    val connection = ready()
    val result = requestAsync(connection, setSoundOff)
    runCurrent()

    advanceTimeBy(2_999)
    runCurrent()
    assertFalse(result.isCompleted)
    advanceTimeBy(1)
    runCurrent()

    assertEquals(RequestResult.NoResponse, result.await())
  }

  @Test
  fun `losing the connection while waiting is disconnected`() = runTest {
    val connection = ready()
    val result = requestAsync(connection, setSoundOff)
    runCurrent()
    connection.state.value = ConnectionState.Disconnected
    runCurrent()
    assertEquals(RequestResult.Disconnected, result.await())

    val afterOther = ready()
    val second = requestAsync(afterOther, setSoundOff)
    runCurrent()
    emit(afterOther, soundOn)
    afterOther.state.value = ConnectionState.Failed("se cayó")
    runCurrent()
    assertEquals(RequestResult.Disconnected, second.await())
  }

  @Test
  fun `without a ready connection nothing is sent`() = runTest {
    val connection = FakeScaleConnection()

    assertEquals(RequestResult.Disconnected, connection.request(setSoundOff))
    assertEquals(RequestResult.Disconnected, connection.request(ScaleCommands.read(Cmd.SOUND)))
    assertTrue(connection.sent.isEmpty())
  }

  /** Una conexión cuyo envío falla; si [dropsConnection], además deja de estar en `Ready`. */
  private class FailingConnection(private val dropsConnection: Boolean) : ScaleConnection {
    override val state = MutableStateFlow<ConnectionState>(ConnectionState.Ready)
    override val messages = MutableSharedFlow<ScaleMessage>(extraBufferCapacity = 8)

    override suspend fun connect() = Unit

    override suspend fun send(frame: Frame) {
      if (dropsConnection) state.value = ConnectionState.Disconnected
      throw IOException("fallo simulado")
    }

    override fun disconnect() = Unit
  }

  @Test
  fun `a send failure is no response while connected and disconnected otherwise`() = runTest {
    assertEquals(RequestResult.NoResponse, FailingConnection(dropsConnection = false).request(setSoundOff))
    assertEquals(RequestResult.Disconnected, FailingConnection(dropsConnection = true).request(setSoundOff))
  }

  @Test
  fun `a failed reread send still accepts the ack`() = runTest {
    val connection = ready()
    connection.failing += ScaleCommands.read(Cmd.SOUND)
    val result = requestAsync(connection, setSoundOff)
    runCurrent()
    advanceTimeBy(ACK_GRACE_MS)
    runCurrent()

    assertFalse(result.isCompleted)
    emit(connection, soundAckOk)

    assertEquals(RequestResult.Confirmed(null), result.await())
  }

  @Test
  fun `it subscribes before sending`() = runTest {
    val connection = ready()
    // La báscula contesta dentro de send(): si la suscripción no existiera aún, se perdería.
    connection.respond = { listOf(soundAckOk) }

    val result = requestAsync(connection, setSoundOff)
    runCurrent()

    assertEquals(RequestResult.Confirmed(null), result.await())
  }

  @Test
  fun `the requested value is read from the write payload`() {
    assertEquals(ScaleMessage.Sound(true), requestedValue(ScaleCommands.setSound(true)))
    assertEquals(ScaleMessage.Sound(false), requestedValue(ScaleCommands.setSound(false)))
    assertEquals(ScaleMessage.Sensitivity(3), requestedValue(ScaleCommands.setSensitivity(2)))
    assertEquals(ScaleMessage.Precision(10), requestedValue(ScaleCommands.setPrecision(10)))
    assertEquals(ScaleMessage.StandbyTime(300, 0), requestedValue(ScaleCommands.setStandbyTime(5)))
    assertEquals(ScaleMessage.UnitChanged(WeightUnit.OUNCES), requestedValue(ScaleCommands.setWeightUnit(WeightUnit.OUNCES)))
    assertEquals(ScaleMessage.DeviceName("Mi DOT"), requestedValue(ScaleCommands.setDeviceName("Mi DOT")))
    assertNull(requestedValue(ScaleCommands.forgetDevice()))
    assertNull(requestedValue(ScaleCommands.tare()))
  }

  @Test
  fun `clean device text drops null bytes and spaces`() {
    assertEquals("Mi DOT", cleanDeviceText("Mi DOT\u0000\u0000"))
    assertEquals("Mi DOT", cleanDeviceText("  Mi DOT \u0000"))
    assertNull(cleanDeviceText("\u0000\u0000"))
    assertNull(cleanDeviceText("   "))
    assertNull(cleanDeviceText(null))
  }
}
