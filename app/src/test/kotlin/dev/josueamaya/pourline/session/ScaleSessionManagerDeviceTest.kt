package dev.josueamaya.pourline.session

import dev.josueamaya.pourline.protocol.Cmd
import dev.josueamaya.pourline.protocol.Frame
import dev.josueamaya.pourline.protocol.Op
import dev.josueamaya.pourline.protocol.ScaleMessage
import dev.josueamaya.pourline.protocol.ScaleMessageParser
import dev.josueamaya.pourline.protocol.ScaleModel
import dev.josueamaya.pourline.protocol.WeightUnit
import dev.josueamaya.pourline.scale.ConnectionState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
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

  private val settings get() = manager.deviceSettings.value
  private val connection get() = factory.connections.last()

  private fun connectReal() {
    manager.connect(real)
  }

  private fun emit(vararg messages: ScaleMessage) {
    messages.forEach { connection.messages.tryEmit(it) }
  }

  private fun advance(ms: Long) = scheduler.advanceTimeBy(ms).also { scheduler.runCurrent() }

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
