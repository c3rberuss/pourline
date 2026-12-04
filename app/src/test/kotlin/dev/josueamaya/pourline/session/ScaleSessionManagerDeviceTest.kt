package dev.josueamaya.pourline.session

import dev.josueamaya.pourline.brew.BrewPhase
import dev.josueamaya.pourline.protocol.Cmd
import dev.josueamaya.pourline.protocol.Frame
import dev.josueamaya.pourline.protocol.Op
import dev.josueamaya.pourline.protocol.ScaleMessage
import dev.josueamaya.pourline.protocol.ScaleCommands
import dev.josueamaya.pourline.protocol.ScaleMessageParser
import dev.josueamaya.pourline.protocol.ScaleModel
import dev.josueamaya.pourline.protocol.WeightUnit
import dev.josueamaya.pourline.scale.ACK_GRACE_MS
import dev.josueamaya.pourline.scale.ConnectionState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Los ajustes de la báscula en el gestor: lecturas, `Unsupported`, notificaciones e información recordada (SPEC-013). */
@OptIn(ExperimentalCoroutinesApi::class)
class ScaleSessionManagerDeviceTest {

  private val factory = RecordingConnectionFactory()
  private val memory = FakeScaleMemory()
  private val scheduler = TestCoroutineScheduler()
  private var now = 1_000L
  private lateinit var scope: CoroutineScope
  private lateinit var manager: ScaleSessionManager

  private val real = ScaleTarget.Real("AA:BB:CC:DD:EE:FF", "DOT-A1B2")
  private val simulated = ScaleTarget.Simulated("Báscula simulada")

  @Before
  fun setUp() {
    val dispatcher = UnconfinedTestDispatcher(scheduler)
    Dispatchers.setMain(dispatcher)
    scope = CoroutineScope(SupervisorJob() + dispatcher)
    manager = ScaleSessionManager(
      connections = factory,
      scope = scope,
      autoFinishSeconds = MutableStateFlow(60),
      saver = FakeBrewSaver(),
      applicationScope = CoroutineScope(SupervisorJob() + dispatcher),
      references = FakeReferenceStore(),
      targets = FakeTargetReferences(),
      notifier = FakeNotifier(),
      memory = memory,
      countdownSeconds = countdown,
      clock = { now },
      wallClock = { WALL_BASE + now },
    )
  }

  @After
  fun tearDown() {
    manager.disconnect()
    scope.cancel()
    Dispatchers.resetMain()
  }

  private val countdown = MutableStateFlow(0)
  private val settings get() = manager.deviceSettings.value
  private val connection get() = factory.connections.last()

  private fun connectReal() {
    manager.connect(real)
  }

  private fun emit(vararg messages: ScaleMessage) {
    messages.forEach { connection.messages.tryEmit(it) }
  }

  private fun advance(ms: Long) = scheduler.advanceTimeBy(ms).also { scheduler.runCurrent() }

  /** Una báscula real conectada, con todos los ajustes conocidos (sonido y precisión alta para poder bajarlos). */
  private fun readyScale(): FakeScaleConnection {
    connectReal()
    emit(
      ScaleMessage.Sound(true),
      ScaleMessage.Sensitivity(2),
      ScaleMessage.Precision(1),
      ScaleMessage.StandbyTime(600, 0),
      ScaleMessage.UnitChanged(WeightUnit.GRAMS),
      ScaleMessage.DeviceName("DOT-A1B2"),
    )
    connection.sent.clear()
    return connection
  }

  private fun ack(cmd: Int, success: Boolean = true) = ScaleMessage.Ack(cmd, success)

  private fun isWrite(frame: Frame) = frame.op == Op.WRITE

  /** La báscula contesta con el `Ack` a la escritura, con [value] a la relectura, o con las dos. */
  private fun answers(withAck: Boolean, withReread: Boolean, value: ScaleMessage): (Frame) -> List<ScaleMessage> = { frame ->
    when {
      isWrite(frame) && withAck -> listOf(ack(frame.cmd))
      !isWrite(frame) && withReread -> listOf(value)
      else -> emptyList()
    }
  }

  private val brewPlan = BrewPlan(doseG = 15.0, ratio = 16.0)

  private fun weight(grams: Double) {
    connection.messages.tryEmit(
      ScaleMessage.Weight(rawWeight = (grams * 10).toInt(), rawFlow = 0, seconds = 0, unit = WeightUnit.GRAMS, outOfRange = false),
    )
  }

  /** Lo que se espera de cada control: la acción, la trama, la relectura y cómo queda. */
  private class ControlCase(
    val name: String,
    val change: ScaleSessionManager.() -> Unit,
    val frame: Frame,
    val reread: ScaleMessage,
    val check: ScaleSessionManagerDeviceTest.() -> Unit,
  )

  private fun controlCases(): List<ControlCase> = listOf(
    ControlCase("sound", { setSound(false) }, ScaleCommands.setSound(false), ScaleMessage.Sound(false)) {
      assertEquals(DeviceSetting.Known(false), settings.sound)
    },
    ControlCase("sensitivity", { setSensitivity(Sensitivity.LOW) }, ScaleCommands.setSensitivity(2), ScaleMessage.Sensitivity(3)) {
      assertEquals(DeviceSetting.Known(Sensitivity.LOW), settings.sensitivity)
    },
    ControlCase("precision", { setPrecision(Precision.LOW) }, ScaleCommands.setPrecision(10), ScaleMessage.Precision(10)) {
      assertEquals(DeviceSetting.Known(Precision.LOW), settings.precision)
    },
    ControlCase("standby", { setStandbyMinutes(5) }, ScaleCommands.setStandbyTime(5), ScaleMessage.StandbyTime(300, 0)) {
      assertEquals(DeviceSetting.Known(5), settings.standbyMinutes)
    },
    ControlCase("unit", { setUnit(WeightUnit.OUNCES) }, ScaleCommands.setWeightUnit(WeightUnit.OUNCES), ScaleMessage.UnitChanged(WeightUnit.OUNCES)) {
      assertEquals(WeightUnit.OUNCES, manager.ui.value.unit)
      assertEquals(ControlChange<WeightUnit>(), settings.unitChange)
    },
    ControlCase("name", { rename("Mi DOT") }, ScaleCommands.setDeviceName("Mi DOT"), ScaleMessage.DeviceName("Mi DOT")) {
      assertEquals("Mi DOT", manager.ui.value.deviceName)
      assertEquals(ControlChange<String>(), settings.renameChange)
    },
  )

  @Test
  fun `a change confirmed by its ack alone, its reread alone or both becomes the setting value`() {
    for ((withAck, withReread) in listOf(true to false, false to true, true to true)) {
      for (case in controlCases()) {
        val label = "${case.name} ack=$withAck reread=$withReread"
        // Una conexión nueva por caso: parte de los valores iniciales.
        readyScale().respond = answers(withAck, withReread, case.reread)

        manager.apply(case.change)
        scheduler.runCurrent()
        // Con Ack no se relee (la DOT contestaría con el valor viejo); sin él, la relectura sale al pasar la espera.
        if (!withAck) advance(ACK_GRACE_MS)

        val expected = if (withAck) listOf(case.frame) else listOf(case.frame, ScaleCommands.read(case.frame.cmd))
        assertEquals(label, expected, connection.sent)
        case.check(this)
        for (setting in listOf(settings.sound, settings.sensitivity, settings.precision, settings.standbyMinutes)) {
          val known = setting as DeviceSetting.Known<*>
          assertEquals(label, null, known.pending)
          assertEquals(label, null, known.error)
        }
      }
    }
  }

  @Test
  fun `an ack followed by a reread with another value shows the reread without an error`() {
    readyScale().respond = answers(withAck = true, withReread = false, value = ScaleMessage.Sound(false))

    manager.setSound(false)
    emit(ScaleMessage.Sound(true)) // la báscula aceptó pero no aplicó: la relectura llega con el valor viejo

    assertEquals(DeviceSetting.Known(true), settings.sound)
  }

  @Test
  fun `the DOT hides the sound even though it answers the read`() {
    connectReal()
    emit(ScaleMessage.Model(ScaleModel.DOT, "TES017"), ScaleMessage.Sound(false))
    assertEquals(DeviceSetting.Unsupported, settings.sound)

    connectReal()
    emit(ScaleMessage.Model(ScaleModel.BASIC3, "TES016"), ScaleMessage.Sound(false))
    assertEquals("otra báscula sí lo muestra", DeviceSetting.Known(false), settings.sound)
  }

  @Test
  fun `while applying the control is pending and a second change is ignored`() {
    readyScale()

    manager.setSound(false)
    assertEquals(DeviceSetting.Known(true, pending = false), settings.sound)
    assertEquals(1, connection.sent.size)

    manager.setSound(false)
    manager.setSound(true)

    assertEquals("no hay cola de cambios", 1, connection.sent.size)
    advance(3_000)
    assertEquals(DeviceSetting.Known(true, error = SettingError.NO_RESPONSE), settings.sound)
  }

  @Test
  fun `a rejected ack restores the previous value and reports rejected`() {
    readyScale().respond = { frame -> if (isWrite(frame)) listOf(ack(frame.cmd, success = false)) else emptyList() }

    manager.setSound(false)

    assertEquals(DeviceSetting.Known(true, error = SettingError.REJECTED), settings.sound)
  }

  @Test
  fun `a reread with another value and no ack restores the previous value and reports rejected at the deadline`() {
    readyScale().respond = answers(withAck = false, withReread = true, value = ScaleMessage.Sound(true))

    manager.setSound(false)
    advance(2_999)
    assertEquals("a los 2 999 ms sigue aplicando", DeviceSetting.Known(true, pending = false), settings.sound)
    advance(1)

    assertEquals(DeviceSetting.Known(true, error = SettingError.REJECTED), settings.sound)
  }

  @Test
  fun `a late correct ack after an old-value reread confirms the change`() {
    readyScale().respond = answers(withAck = false, withReread = true, value = ScaleMessage.Sound(true))

    manager.setSound(false)
    advance(2_000)
    emit(ack(Cmd.SOUND))

    assertEquals(DeviceSetting.Known(false), settings.sound)
  }

  @Test
  fun `without an answer in 3 s the previous value is restored and no response is reported`() {
    readyScale()

    manager.setStandbyMinutes(5)
    advance(2_999)
    assertEquals(DeviceSetting.Known(10, pending = 5), settings.standbyMinutes)
    advance(1)

    assertEquals(DeviceSetting.Known(10, error = SettingError.NO_RESPONSE), settings.standbyMinutes)
  }

  @Test
  fun `losing the connection with a pending change restores the previous value without an error`() {
    readyScale()
    manager.setSound(false)

    connection.state.value = ConnectionState.Disconnected

    assertEquals(DeviceSetting.Known(true), settings.sound)
    assertEquals(ConnectionState.Disconnected, manager.ui.value.connection)
    advance(3_000)
    assertEquals(DeviceSetting.Known(true), settings.sound)
  }

  @Test
  fun `every failed change is reported once, also two equal failures in a row`() {
    val errors = mutableListOf<SettingError>()
    scope.launch { manager.deviceErrors.collect { errors += it } }
    readyScale().respond = { frame -> if (isWrite(frame)) listOf(ack(frame.cmd, success = false)) else emptyList() }

    manager.setSound(false)
    manager.setSound(false)
    manager.setStandbyMinutes(5)
    connection.respond = { emptyList() }
    manager.setPrecision(Precision.LOW)
    advance(3_000)

    assertEquals(
      listOf(SettingError.REJECTED, SettingError.REJECTED, SettingError.REJECTED, SettingError.NO_RESPONSE),
      errors,
    )
  }

  @Test
  fun `a change still running on an old connection does not touch the new one`() {
    readyScale()
    manager.setSound(false) // la conexión vieja no contesta: su petición sigue hasta el plazo
    advance(1_000)

    readyScale()
    manager.setSound(false)
    advance(2_000) // vence el plazo de la petición vieja

    assertEquals("el cambio nuevo sigue aplicándose", DeviceSetting.Known(true, pending = false), settings.sound)
    advance(1_000)
    assertEquals(DeviceSetting.Known(true, error = SettingError.NO_RESPONSE), settings.sound)
  }

  @Test
  fun `a change to the current value or to an unsupported setting sends nothing`() {
    readyScale()
    manager.setSound(true)
    manager.setSensitivity(Sensitivity.MEDIUM)
    manager.setPrecision(Precision.HIGH)
    manager.setStandbyMinutes(10)
    manager.setUnit(WeightUnit.GRAMS)
    assertTrue(connection.sent.isEmpty())

    // Sin respuesta tras Ready, el ajuste es Unsupported y no se puede cambiar.
    connectReal()
    advance(3_000)
    manager.setSound(false)
    manager.setStandbyMinutes(5)
    assertTrue(connection.sent.isEmpty())
  }

  @Test
  fun `a standby outside 1 to 99 minutes sends nothing`() {
    readyScale()

    for (minutes in listOf(0, -1, 100, 1_000)) manager.setStandbyMinutes(minutes)

    assertTrue(connection.sent.isEmpty())
    assertEquals(DeviceSetting.Known(10), settings.standbyMinutes)
  }

  @Test
  fun `a unit change clears the captured dose`() {
    for ((withAck, withReread) in listOf(true to false, false to true)) {
      readyScale().respond = answers(withAck, withReread, ScaleMessage.UnitChanged(WeightUnit.OUNCES))
      weight(15.0)
      manager.captureDose(tare = false)
      assertEquals(15.0, manager.ui.value.dose!!, 0.001)

      manager.setUnit(WeightUnit.OUNCES)
      advance(ACK_GRACE_MS)

      assertEquals("ack=$withAck reread=$withReread", null, manager.ui.value.dose)
      assertEquals(WeightUnit.OUNCES, manager.ui.value.unit)
    }
  }

  private fun assertNoChangeIsSent() {
    val sent = connection.sent.size
    manager.setSound(false)
    manager.setSensitivity(Sensitivity.LOW)
    manager.setPrecision(Precision.LOW)
    manager.setStandbyMinutes(5)
    manager.setUnit(WeightUnit.OUNCES)
    manager.rename("Mi DOT")
    assertEquals(null, manager.forgetScale())
    assertEquals(null, manager.powerOff())
    assertEquals(sent, connection.sent.size)
    assertEquals(DeviceSetting.Known(true), settings.sound)
  }

  @Test
  fun `with a brew in progress no change, rename or forget is sent`() {
    // Pasos previos de la sesión guiada.
    readyScale()
    manager.startSession(brewPlan)
    assertTrue(manager.ui.value.brewInProgress)
    assertNoChangeIsSent()
    manager.discardSession()

    // Cuenta regresiva de inicio.
    countdown.value = 3
    manager.beginArmedSession(brewPlan)
    manager.prepStartTimer()
    assertEquals(3, manager.ui.value.countdownS)
    assertNoChangeIsSent()
    advance(4_000)
    countdown.value = 0
    manager.discardSession()

    // Preparación activa.
    manager.beginArmedSession(brewPlan)
    manager.prepStartTimer()
    assertTrue(manager.ui.value.brew.phase is BrewPhase.Active)
    assertNoChangeIsSent()
    manager.discardSession()

    // Sesión sin báscula.
    manager.startScalelessSession(brewPlan)
    assertTrue(manager.ui.value.scaleless)
    assertNoChangeIsSent()
  }

  @Test
  fun `after a scale brew finishes the settings can change again`() {
    readyScale()
    manager.beginArmedSession(brewPlan)
    manager.prepStartTimer()
    assertTrue(manager.ui.value.brewInProgress)

    manager.finishBrew()

    assertTrue(manager.ui.value.brew.phase is BrewPhase.Finished)
    assertFalse(manager.ui.value.brewInProgress)
    connection.sent.clear()
    manager.setSound(false)
    assertEquals(listOf(ScaleCommands.setSound(false)), connection.sent)
  }

  @Test
  fun `rename trims, sends and updates the name, the remembered scale and the target`() {
    for ((withAck, withReread) in listOf(true to false, false to true)) {
      readyScale().respond = answers(withAck, withReread, ScaleMessage.DeviceName("Mi DOT\u0000\u0000"))

      manager.rename("  Mi DOT  ")
      if (!withAck) advance(ACK_GRACE_MS)

      val label = "ack=$withAck reread=$withReread"
      val write = ScaleCommands.setDeviceName("Mi DOT")
      val expected = if (withAck) listOf(write) else listOf(write, ScaleCommands.read(Cmd.DEVICE_NAME))
      assertEquals(label, expected, connection.sent)
      assertEquals(label, "Mi DOT", manager.ui.value.deviceName)
      assertEquals(label, ScaleTarget.Real(real.address, "Mi DOT"), manager.target.value)
      assertEquals(label, "Mi DOT", memory.lastScale.value?.name)
      // El caso siguiente vuelve a conectar con el destino original.
      manager.connect(real)
    }
  }

  @Test
  fun `an empty or too long name is rejected without sending anything`() {
    readyScale()
    manager.rename("")
    manager.rename("   ")
    manager.rename("a".repeat(21))
    assertTrue(connection.sent.isEmpty())

    factory.configure = { it.mtuNegotiated = false }
    readyScale()
    manager.rename("a".repeat(13))
    assertTrue(connection.sent.isEmpty())
    manager.rename("a".repeat(12))
    assertEquals(1, connection.sent.size)
  }

  @Test
  fun `a rename rejected by ack, or at the deadline by a reread with another name, keeps the old name`() {
    readyScale().respond = { frame -> if (isWrite(frame)) listOf(ack(frame.cmd, success = false)) else emptyList() }
    manager.rename("Mi DOT")
    assertEquals("DOT-A1B2", manager.ui.value.deviceName)
    assertEquals(ControlChange<String>(error = SettingError.REJECTED), settings.renameChange)
    assertEquals(real, manager.target.value)

    readyScale().respond = answers(withAck = false, withReread = true, value = ScaleMessage.DeviceName("DOT-A1B2"))
    manager.rename("Mi DOT")
    advance(3_000)
    assertEquals("DOT-A1B2", manager.ui.value.deviceName)
    assertEquals(ControlChange<String>(error = SettingError.REJECTED), settings.renameChange)
    assertEquals(real, manager.target.value)
    assertEquals(real.name, memory.lastScale.value?.name)
  }

  @Test
  fun `forget sends 0x1A without a reread, disconnects and forgets the real scale on ack`() {
    readyScale().respond = { frame -> listOf(ack(frame.cmd)) }
    val closing = connection

    val forgetting = manager.forgetScale()!!
    scheduler.runCurrent()

    assertTrue(forgetting.isCompleted)
    assertEquals(listOf(ScaleCommands.forgetDevice()), closing.sent)
    assertEquals(1, closing.disconnects)
    assertEquals(1, memory.forgets)
    assertEquals(null, memory.lastScale.value)
    assertEquals(null, manager.target.value)
    assertEquals(ConnectionState.Disconnected, manager.ui.value.connection)
    assertFalse(settings.forgetting)
  }

  @Test
  fun `forget with a failed ack or without an ack disconnects and forgets`() {
    readyScale().respond = { frame -> listOf(ack(frame.cmd, success = false)) }
    manager.forgetScale()!!
    scheduler.runCurrent()
    assertEquals(1, memory.forgets)
    assertEquals(null, manager.target.value)
    assertEquals(ConnectionState.Disconnected, manager.ui.value.connection)

    readyScale()
    val silent = manager.forgetScale()!!
    advance(2_999)
    assertFalse("espera el plazo", silent.isCompleted)
    assertEquals(1, memory.forgets)
    advance(1)

    assertTrue(silent.isCompleted)
    assertEquals(2, memory.forgets)
    assertEquals(null, memory.lastScale.value)
    assertEquals(null, manager.target.value)
    assertEquals(ConnectionState.Disconnected, manager.ui.value.connection)
  }

  @Test
  fun `forget leaves alone a connection started while it waits for the ack`() {
    readyScale()
    val forgetting = manager.forgetScale()!!
    val other = ScaleTarget.Real("11:22:33:44:55:66", "DOT-C3D4")

    manager.connect(other) // desde Preparar, antes de que venza el plazo del `Ack`
    val newer = connection
    advance(3_000)

    assertTrue(forgetting.isCompleted)
    assertEquals(0, newer.disconnects)
    assertEquals(other, manager.target.value)
    assertEquals(ConnectionState.Ready, manager.ui.value.connection)
    assertEquals("la báscula nueva sigue recordada", other.address, memory.lastScale.value?.address)
    assertEquals(0, memory.forgets)
  }

  @Test
  fun `forgetting is published while it waits`() {
    readyScale()
    assertFalse(settings.forgetting)

    val forgetting = manager.forgetScale()!!
    assertTrue(settings.forgetting)
    // Mientras tanto no se puede cambiar nada ni olvidar otra vez.
    manager.setSound(false)
    assertEquals(null, manager.forgetScale())
    assertEquals(listOf(ScaleCommands.forgetDevice()), connection.sent)

    advance(3_000)
    assertTrue(forgetting.isCompleted)
    assertFalse(settings.forgetting)
  }

  @Test
  fun `forgetting the simulated scale only disconnects`() {
    manager.connect(simulated)
    memory.remember(RememberedScale(real.address, real.name))
    val closing = connection

    val forgetting = manager.forgetScale()!!
    scheduler.runCurrent()

    assertTrue(forgetting.isCompleted)
    assertTrue("no envía 0x1A", closing.sent.isEmpty())
    assertEquals(1, closing.disconnects)
    assertEquals(ConnectionState.Disconnected, manager.ui.value.connection)
    assertEquals(0, memory.forgets)
    assertEquals(RememberedScale(real.address, real.name), memory.lastScale.value)
    assertEquals(simulated, manager.target.value)
  }

  @Test
  fun `power off sends 0x0B without a reread and disconnects keeping the remembered scale`() {
    readyScale().respond = { frame -> listOf(ack(frame.cmd)) }
    val closing = connection

    val poweringOff = manager.powerOff()!!
    scheduler.runCurrent()

    assertTrue(poweringOff.isCompleted)
    assertEquals(listOf(ScaleCommands.powerOff()), closing.sent)
    assertEquals(1, closing.disconnects)
    assertEquals(ConnectionState.Disconnected, manager.ui.value.connection)
    assertTrue("sin reconexión automática", manager.userDisconnected)
    assertEquals(0, memory.forgets)
    assertEquals(real.address, memory.lastScale.value?.address)
    assertEquals(real, manager.target.value)
    assertFalse(settings.poweringOff)
  }

  @Test
  fun `power off disconnects when the scale drops the link before the ack`() {
    readyScale()
    val closing = connection
    val poweringOff = manager.powerOff()!!
    assertTrue(settings.poweringOff)

    closing.state.value = ConnectionState.Disconnected // la báscula se apaga sin contestar
    scheduler.runCurrent()

    assertTrue(poweringOff.isCompleted)
    assertTrue(manager.userDisconnected)
    assertEquals(ConnectionState.Disconnected, manager.ui.value.connection)
    assertEquals(real, manager.target.value)
    assertFalse(settings.poweringOff)
  }

  @Test
  fun `power off without an ack disconnects after the timeout`() {
    readyScale()
    val poweringOff = manager.powerOff()!!
    // Mientras tanto no se puede cambiar nada, ni apagar u olvidar otra vez.
    manager.setSound(false)
    assertEquals(null, manager.powerOff())
    assertEquals(null, manager.forgetScale())
    assertEquals(listOf(ScaleCommands.powerOff()), connection.sent)

    advance(2_999)
    assertFalse("espera el plazo", poweringOff.isCompleted)
    advance(1)

    assertTrue(poweringOff.isCompleted)
    assertEquals(ConnectionState.Disconnected, manager.ui.value.connection)
    assertFalse(settings.poweringOff)
  }

  @Test
  fun `power off leaves alone a connection started while it waits for the ack`() {
    readyScale()
    val poweringOff = manager.powerOff()!!
    val other = ScaleTarget.Real("11:22:33:44:55:66", "DOT-C3D4")

    manager.connect(other)
    val newer = connection
    advance(3_000)

    assertTrue(poweringOff.isCompleted)
    assertEquals(0, newer.disconnects)
    assertFalse(manager.userDisconnected)
    assertEquals(ConnectionState.Ready, manager.ui.value.connection)
  }

  @Test
  fun `powering off the simulated scale only disconnects`() {
    manager.connect(simulated)
    val closing = connection

    val poweringOff = manager.powerOff()!!
    scheduler.runCurrent()

    assertTrue(poweringOff.isCompleted)
    assertTrue("no envía 0x0B", closing.sent.isEmpty())
    assertEquals(1, closing.disconnects)
    assertEquals(ConnectionState.Disconnected, manager.ui.value.connection)
  }

  @Test
  fun `after forgetting the target is cleared`() {
    readyScale().respond = { frame -> listOf(ack(frame.cmd)) }
    assertEquals(real, manager.target.value)

    manager.forgetScale()
    scheduler.runCurrent()

    assertEquals(null, manager.target.value)
    // Sin destino, "Reintentar" no vuelve a conectar con la báscula olvidada.
    val connections = factory.connections.size
    manager.retry()
    assertEquals(connections, factory.connections.size)
  }

  @Test
  fun `forget is only possible with a ready connection`() {
    assertEquals(null, manager.forgetScale())

    factory.configure = { it.connectGate = CompletableDeferred() }
    connectReal()
    assertEquals(null, manager.forgetScale())
  }

  @Test
  fun `before ready every setting is reading`() {
    assertEquals(ScaleDeviceSettings(), settings)

    factory.configure = { it.connectGate = CompletableDeferred() }
    connectReal()

    assertTrue(manager.ui.value.connection is ConnectionState.Connecting)
    assertEquals(DeviceSetting.Reading, settings.sound)
    assertEquals(DeviceSetting.Reading, settings.sensitivity)
    assertEquals(DeviceSetting.Reading, settings.precision)
    assertEquals(DeviceSetting.Reading, settings.standbyMinutes)
    // Pasados 3 s sin llegar a Ready, tampoco son Unsupported: el plazo cuenta desde Ready.
    advance(5_000)
    assertEquals(DeviceSetting.Reading, settings.sound)
  }

  @Test
  fun `values from the handshake become known`() {
    val parser = ScaleMessageParser()
    fun parse(cmd: Int, vararg payload: Int) = parser.parse(Frame(Op.READ, cmd, ByteArray(payload.size) { payload[it].toByte() }))
    connectReal()

    emit(
      ScaleMessage.Sound(true),
      parse(Cmd.SENSITIVITY, 1), // un byte: el nivel
      parse(Cmd.PRECISION, 10),
      parse(Cmd.STANDBY_TIME, 0x01, 0x2C, 0, 0), // 300 s
      ScaleMessage.SerialNumber("SN-0042\u0000"),
    )

    assertEquals(DeviceSetting.Known(true), settings.sound)
    assertEquals(DeviceSetting.Known(Sensitivity.HIGH), settings.sensitivity)
    assertEquals(DeviceSetting.Known(Precision.LOW), settings.precision)
    assertEquals(DeviceSetting.Known(5), settings.standbyMinutes)
    assertEquals("SN-0042", settings.serialNumber)

    // Sensibilidad de dos bytes (`[5, nivel]`) y precisión alta.
    emit(parse(Cmd.SENSITIVITY, 5, 2), parse(Cmd.PRECISION, 1))
    assertEquals(DeviceSetting.Known(Sensitivity.MEDIUM), settings.sensitivity)
    assertEquals(DeviceSetting.Known(Precision.HIGH), settings.precision)
  }

  @Test
  fun `a setting without an answer 3 s after ready is unsupported`() {
    connectReal()
    emit(ScaleMessage.Sound(true))

    advance(2_999)
    assertEquals(DeviceSetting.Reading, settings.sensitivity)
    advance(1)

    assertEquals("el que contestó sigue conocido", DeviceSetting.Known(true), settings.sound)
    assertEquals(DeviceSetting.Unsupported, settings.sensitivity)
    assertEquals(DeviceSetting.Unsupported, settings.precision)
    assertEquals(DeviceSetting.Unsupported, settings.standbyMinutes)
  }

  @Test
  fun `an unsupported setting becomes known when its value arrives later`() {
    connectReal()
    advance(3_000)
    assertEquals(DeviceSetting.Unsupported, settings.standbyMinutes)

    emit(ScaleMessage.StandbyTime(600, 0))

    assertEquals(DeviceSetting.Known(10), settings.standbyMinutes)
  }

  @Test
  fun `a spontaneous notification updates the setting`() {
    connectReal()
    emit(ScaleMessage.Sound(true), ScaleMessage.StandbyTime(600, 0), ScaleMessage.UnitChanged(WeightUnit.GRAMS))

    emit(ScaleMessage.Sound(false), ScaleMessage.StandbyTime(180, 0), ScaleMessage.UnitChanged(WeightUnit.OUNCES))

    assertEquals(DeviceSetting.Known(false), settings.sound)
    assertEquals(DeviceSetting.Known(3), settings.standbyMinutes)
    assertEquals(WeightUnit.OUNCES, manager.ui.value.unit)
  }

  @Test
  fun `a standby outside the presets is exposed as it is`() {
    connectReal()

    emit(ScaleMessage.StandbyTime(420, 600))

    assertEquals(DeviceSetting.Known(7), settings.standbyMinutes)
  }

  @Test
  fun `a standby under a minute or an unknown precision leaves the setting as it was`() {
    connectReal()
    emit(ScaleMessage.StandbyTime(59, 0), ScaleMessage.Precision(5))
    assertEquals(DeviceSetting.Reading, settings.standbyMinutes)
    assertEquals(DeviceSetting.Reading, settings.precision)

    emit(ScaleMessage.StandbyTime(300, 0), ScaleMessage.Precision(1))
    emit(ScaleMessage.StandbyTime(0, 0), ScaleMessage.Precision(5))

    assertEquals(DeviceSetting.Known(5), settings.standbyMinutes)
    assertEquals(DeviceSetting.Known(Precision.HIGH), settings.precision)
  }

  @Test
  fun `a new connection resets the settings and the name limit follows the MTU`() {
    connectReal()
    emit(ScaleMessage.Sound(true), ScaleMessage.SerialNumber("SN-1"))
    assertEquals(NAME_MAX_BYTES, settings.nameMaxBytes)
    assertEquals(DeviceSetting.Known(true), settings.sound)

    factory.configure = { it.mtuNegotiated = false }
    connectReal()

    assertEquals(NAME_MAX_BYTES_DEFAULT_MTU, settings.nameMaxBytes)
    assertEquals(DeviceSetting.Reading, settings.sound)
    assertEquals(null, settings.serialNumber)
  }

  @Test
  fun `a real scale remembers model, firmware and serial number even when they arrive after ready`() {
    connectReal()
    assertEquals(RememberedScale(real.address, real.name), memory.lastScale.value)

    emit(ScaleMessage.Model(ScaleModel.DOT, "TES017"))
    assertEquals(RememberedScale(real.address, real.name, ScaleModel.DOT), memory.lastScale.value)
    emit(ScaleMessage.FirmwareVersion("1.2.3\u0000"), ScaleMessage.SerialNumber("SN-0042"))

    assertEquals(RememberedScale(real.address, real.name, ScaleModel.DOT, "1.2.3", "SN-0042"), memory.lastScale.value)
    // Solo se escribe cuando algo cambia: Ready + 3 respuestas.
    assertEquals(4, memory.remembered.size)
    emit(ScaleMessage.FirmwareVersion("1.2.3"))
    assertEquals(4, memory.remembered.size)
  }

  @Test
  fun `reconnecting keeps the remembered info until new values arrive`() {
    connectReal()
    emit(ScaleMessage.Model(ScaleModel.DOT, "TES017"), ScaleMessage.FirmwareVersion("1.2.3"), ScaleMessage.SerialNumber("SN-0042"))
    val complete = RememberedScale(real.address, real.name, ScaleModel.DOT, "1.2.3", "SN-0042")
    assertEquals(complete, memory.lastScale.value)

    connectReal()

    assertEquals(complete, memory.lastScale.value)
    emit(ScaleMessage.FirmwareVersion("2.0.0"))
    assertEquals(complete.copy(firmware = "2.0.0"), memory.lastScale.value)
  }

  @Test
  fun `the simulated scale is never remembered`() {
    manager.connect(simulated)

    emit(ScaleMessage.Model(ScaleModel.DOT, "TES017"), ScaleMessage.FirmwareVersion("SIM-1.0"), ScaleMessage.SerialNumber("SIM-0001"))

    assertTrue(memory.remembered.isEmpty())
    assertEquals("SIM-0001", settings.serialNumber)
  }

  private companion object {
    const val WALL_BASE = 1_700_000_000_000L
  }
}
