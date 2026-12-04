package dev.josueamaya.pourline.sim

import dev.josueamaya.pourline.protocol.Cmd
import dev.josueamaya.pourline.protocol.Frame
import dev.josueamaya.pourline.protocol.ScaleCommands
import dev.josueamaya.pourline.protocol.ScaleMessage
import dev.josueamaya.pourline.protocol.WeightUnit
import dev.josueamaya.pourline.scale.RequestResult
import dev.josueamaya.pourline.scale.request
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * La simulada contesta a las lecturas de los ajustes y acepta sus escrituras (SPEC-013 §3.5). Corre en
 * `Dispatchers.Default` y tarda unos 700 ms en conectar, así que va en tiempo real (`runBlocking` + `withTimeout`).
 */
class SimulatedScaleDeviceTest {

  private val connection = SimulatedScaleConnection()
  private val received = CopyOnWriteArrayList<ScaleMessage>()
  private val scope = CoroutineScope(Job() + Dispatchers.Default)

  @After
  fun tearDown() {
    connection.disconnect()
    scope.cancel()
  }

  /** Conecta con una suscripción ya abierta (los pesos, a 10 Hz, no se guardan) y espera a que acabe el handshake. */
  private fun connect() = runBlocking {
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
      connection.messages.collect { if (it !is ScaleMessage.Weight) received += it }
    }
    withTimeout(TIMEOUT_MS) { connection.connect() }
    awaitUntil("la última respuesta del handshake") { ScaleMessage.StandbyTime(600, 0) in received }
  }

  private suspend fun awaitUntil(what: String, condition: () -> Boolean) {
    try {
      withTimeout(TIMEOUT_MS) { while (!condition()) delay(10) }
    } catch (e: TimeoutCancellationException) {
      throw AssertionError("No llegó: $what. Recibido: ${received.toList()}")
    }
  }

  /** Envía [frame] y devuelve lo que llegó hasta su `Ack`, inclusive. */
  private fun write(frame: Frame): List<ScaleMessage> = runBlocking {
    received.clear()
    connection.send(frame)
    awaitUntil("el Ack de ${frame.cmd}") { received.any { it is ScaleMessage.Ack && it.cmd == frame.cmd } }
    received.toList()
  }

  private fun read(cmd: Int): ScaleMessage = runBlocking {
    received.clear()
    connection.send(ScaleCommands.read(cmd))
    awaitUntil("la lectura de $cmd") { received.isNotEmpty() }
    received.first()
  }

  @Test
  fun `the handshake answers every device setting read`() {
    connect()

    runBlocking {
      awaitUntil("las respuestas del handshake") {
        listOf(
          ScaleMessage.Sound(true),
          ScaleMessage.Sensitivity(2),
          ScaleMessage.Precision(10),
          ScaleMessage.StandbyTime(600, 0),
          ScaleMessage.SerialNumber("SIM-0001"),
          ScaleMessage.FirmwareVersion("SIM-1.0"),
          ScaleMessage.DeviceName("DOT simulada"),
        ).all { it in received }
      }
    }
  }

  @Test
  fun `settings writes are stored, notified and acked`() {
    connect()
    val cases = listOf(
      Triple(ScaleCommands.setSound(false), ScaleMessage.Sound(false), Cmd.SOUND),
      Triple(ScaleCommands.setSensitivity(2), ScaleMessage.Sensitivity(3), Cmd.SENSITIVITY),
      Triple(ScaleCommands.setPrecision(1), ScaleMessage.Precision(1), Cmd.PRECISION),
      Triple(ScaleCommands.setStandbyTime(5), ScaleMessage.StandbyTime(300, 0), Cmd.STANDBY_TIME),
    )

    for ((frame, value, cmd) in cases) {
      val messages = write(frame)

      val notification = messages.indexOf(value)
      val ack = messages.indexOf(ScaleMessage.Ack(cmd, success = true))
      assertTrue("$value llega: $messages", notification >= 0)
      assertTrue("el Ack llega: $messages", ack >= 0)
      assertTrue("la notificación llega antes del Ack: $messages", notification < ack)
      assertEquals("una lectura posterior lo devuelve", value, read(cmd))
    }
  }

  @Test
  fun `a new name is stored and acked without a notification`() {
    connect()

    val messages = write(ScaleCommands.setDeviceName("Mi DOT"))

    assertEquals(listOf<ScaleMessage>(ScaleMessage.Ack(Cmd.DEVICE_NAME, success = true)), messages)
    assertEquals(ScaleMessage.DeviceName("Mi DOT"), read(Cmd.DEVICE_NAME))
  }

  @Test
  fun `forget device is acked`() {
    connect()

    assertEquals(listOf<ScaleMessage>(ScaleMessage.Ack(Cmd.FORGET_DEVICE, success = true)), write(ScaleCommands.forgetDevice()))
  }

  @Test
  fun `an invalid precision is acked but not stored`() {
    connect()

    val messages = write(ScaleCommands.setPrecision(5))

    assertEquals(listOf<ScaleMessage>(ScaleMessage.Ack(Cmd.PRECISION, success = true)), messages)
    assertEquals(ScaleMessage.Precision(10), read(Cmd.PRECISION))
  }

  @Test
  fun `request confirms every settings write against the simulated scale`() {
    connect()

    val writes = listOf(
      ScaleCommands.setSound(false),
      ScaleCommands.setSensitivity(2),
      ScaleCommands.setPrecision(1),
      ScaleCommands.setStandbyTime(5),
      ScaleCommands.setWeightUnit(WeightUnit.OUNCES),
      ScaleCommands.setDeviceName("Mi DOT"),
    )
    runBlocking {
      for (frame in writes) {
        val result = withTimeout(TIMEOUT_MS) { connection.request(frame) }
        assertTrue("cmd ${frame.cmd}: $result", result is RequestResult.Confirmed)
      }
      val forget = withTimeout(TIMEOUT_MS) { connection.request(ScaleCommands.forgetDevice(), reread = false) }
      assertEquals(RequestResult.Confirmed(null), forget)
    }
    assertFalse(received.any { it is ScaleMessage.Ack && !it.success })
  }

  @Test
  fun `stopping the pour keeps the weight`() {
    connect()
    // Un colector propio con el último peso (el de `connect` descarta los pesos).
    val last = AtomicReference(0.0)
    runBlocking {
      scope.launch(start = CoroutineStart.UNDISPATCHED) {
        connection.messages.collect { if (it is ScaleMessage.Weight) last.set(it.weight) }
      }
      connection.simulatePour(PourProfile.STABLE)
      awaitUntil("más de 1 g") { last.get() > 1.0 }

      connection.stopPour()
      // Un tick más para que lo que ya estaba en vuelo se asiente, y se mide el peso.
      delay(500)
      val kept = last.get()
      delay(700)
      // El simulador suma ±0,05 g de ruido y redondea a 0,1 g; un vertido en marcha sumaría unos 3 g en este rato.
      assertEquals(kept, last.get(), 0.15)

      // Un vertido posterior vuelve a verter.
      connection.simulatePour(PourProfile.STABLE)
      awaitUntil("otro vertido") { last.get() > kept + 1.0 }
    }
  }

  private companion object {
    const val TIMEOUT_MS = 5_000L
  }
}
