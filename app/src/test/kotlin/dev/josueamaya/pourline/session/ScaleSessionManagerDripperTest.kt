package dev.josueamaya.pourline.session

import dev.josueamaya.pourline.brew.BrewPhase
import dev.josueamaya.pourline.brew.FinishReason
import dev.josueamaya.pourline.coffee.PickedCoffee
import dev.josueamaya.pourline.protocol.ScaleCommands
import dev.josueamaya.pourline.protocol.ScaleMessage
import dev.josueamaya.pourline.protocol.TimerStatus
import dev.josueamaya.pourline.protocol.WeightUnit
import dev.josueamaya.pourline.history.BrewMethod
import dev.josueamaya.pourline.recipe.v60Classic
import dev.josueamaya.pourline.scale.ConnectionState
import dev.josueamaya.pourline.settings.ReferenceKey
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** La sesión guiada con gotero del gestor (SPEC-014): flujo por método, armado con el gotero, fin al levantarlo. */
@OptIn(ExperimentalCoroutinesApi::class)
class ScaleSessionManagerDripperTest {

  private val connection = FakeScaleConnection()
  private val saver = FakeBrewSaver()
  private val references = FakeReferenceStore()
  private val targets = FakeTargetReferences()
  private val coffees = FakeScaleCoffees()
  private val coffeeStore = FakeCoffeeStore()
  private val notifier = FakeNotifier()
  private val scheduler = TestCoroutineScheduler()
  private val autoFinish = MutableStateFlow(120)
  private var now = 1_000L
  private lateinit var manager: ScaleSessionManager
  private lateinit var managerScope: CoroutineScope
  private lateinit var applicationScope: CoroutineScope

  private val ui get() = manager.ui.value
  private val plan = BrewPlan(doseG = 15.0, ratio = 16.0)

  @Before
  fun setUp() {
    val dispatcher = UnconfinedTestDispatcher(scheduler)
    Dispatchers.setMain(dispatcher)
    applicationScope = CoroutineScope(SupervisorJob() + dispatcher)
    managerScope = CoroutineScope(SupervisorJob() + dispatcher)
    manager = ScaleSessionManager(
      { connection },
      managerScope,
      autoFinish,
      saver,
      applicationScope,
      references,
      targets,
      notifier,
      coffeeStore = coffeeStore,
      coffees = coffees,
      clock = { now },
      wallClock = { 1_700_000_000_000L + now },
    )
    manager.connect(ScaleTarget.Real("00:11:22:33:44:55", "Test"))
  }

  @After
  fun tearDown() {
    manager.disconnect()
    managerScope.cancel()
    applicationScope.cancel()
    Dispatchers.resetMain()
  }

  private fun advanceSeconds(seconds: Int) = repeat(seconds) {
    now += 1_000
    scheduler.advanceTimeBy(1_000)
    scheduler.runCurrent()
  }

  private fun weight(grams: Double, flowGps: Double = 0.0) {
    now += 100
    connection.messages.tryEmit(
      ScaleMessage.Weight(rawWeight = (grams * 10).toInt(), rawFlow = (flowGps * 10).toInt(), seconds = 0, unit = WeightUnit.GRAMS, outOfRange = false),
    )
  }

  private fun pour() {
    repeat(5) { weight(0.0) }
    repeat(30) { weight(4.0, 4.0) }
  }

  private fun selectRecipe(method: BrewMethod) {
    targets.putRecipe(1, v60Classic().copy(method = method))
    references.setReference(ReferenceKey.Recipe(1))
  }

  /** Mantiene [grams] durante [ms] ms, con lecturas cada 100 ms. */
  private fun hold(grams: Double, ms: Int) = repeat(ms / 100) { weight(grams) }

  /** Tara con la jarra, gotero de 100 g y café de 15 g capturados con la sesión armada. */
  private fun armedWithDripper() {
    selectRecipe(BrewMethod.V60)
    manager.startSession(plan)
    manager.prepSkip()
    hold(100.0, 2_500)
    hold(115.0, 2_500)
    assertEquals(PrepStep.READY, ui.prep!!.step)
    assertFalse(manager.isArmed)
    manager.prepReady()
    assertEquals(PrepStep.POUR, ui.prep!!.step)
    assertTrue(manager.isArmed)
  }

  @Test
  fun `a recipe with V60, V60 NEO, Kalita Wave or Origami opens the dripper steps`() {
    for (method in listOf(BrewMethod.V60, BrewMethod.V60_NEO, BrewMethod.KALITA_WAVE, BrewMethod.ORIGAMI)) {
      selectRecipe(method)
      manager.startSession(plan)
      assertTrue(method.name, ui.prep!!.dripperFlow)
      assertEquals(listOf(PrepStep.TARE, PrepStep.DRIPPER, PrepStep.DOSE, PrepStep.READY, PrepStep.POUR), ui.prep!!.steps)
      manager.endSession()
    }
  }

  @Test
  fun `another method or a free session keeps the classic steps`() {
    for (method in listOf(BrewMethod.CHEMEX, BrewMethod.AEROPRESS, BrewMethod.OTHER)) {
      selectRecipe(method)
      manager.startSession(plan)
      assertFalse(method.name, ui.prep!!.dripperFlow)
      manager.endSession()
    }
    references.setReference(null)
    manager.startSession(plan)
    assertFalse(ui.prep!!.dripperFlow)
    assertEquals(listOf(PrepStep.TARE, PrepStep.DOSE, PrepStep.TARE_FOR_POUR, PrepStep.POUR), ui.prep!!.steps)
  }

  @Test
  fun `capturing the dose arms the session with the dripper and the dose`() {
    armedWithDripper()
    assertEquals(100.0, ui.prep!!.dripperG!!, 0.0)
    assertEquals(15.0, ui.dose!!, 1e-9)
    assertTrue(ui.brew.phase is BrewPhase.Armed)
  }

  @Test
  fun `with the dripper WDT pressure before ready does not start the brew`() {
    selectRecipe(BrewMethod.V60)
    manager.startSession(plan)
    manager.prepSkip()
    hold(100.0, 2_500)
    hold(115.0, 2_500)
    assertEquals(PrepStep.READY, ui.prep!!.step)
    // La aguja presiona el café: el peso sube a ritmo de vertido y vuelve.
    repeat(10) { weight(115.0 + it * 2.0 + 2.0, 20.0) }
    repeat(10) { weight(115.0) }
    assertTrue(ui.brew.phase is BrewPhase.Armed)
    assertFalse(manager.isArmed)
    assertEquals(15.0, ui.dose!!, 1e-9)
  }

  @Test
  fun `restart in Active with the dripper goes back to ready keeping the dose and the dripper`() {
    armedWithDripper()
    // Un arranque en falso: la presión del WDT tras "Listo para verter".
    repeat(10) { weight(115.0 + it * 2.0 + 2.0, 20.0) }
    assertTrue(ui.brew.phase is BrewPhase.Active)

    manager.restartPrep()

    assertTrue(ui.brew.phase is BrewPhase.Armed)
    assertEquals(PrepStep.READY, ui.prep!!.step)
    assertFalse(manager.isArmed)
    assertEquals(15.0, ui.dose!!, 1e-9)
    assertEquals(100.0, ui.prep!!.dripperG!!, 0.0)
    scheduler.runCurrent()
    assertTrue(saver.calls.isEmpty())

    hold(115.0, 1_000)
    manager.prepReady()
    assertTrue(manager.isArmed)
    var water = 0.0
    repeat(500) {
      water += 0.5
      weight(115.0 + water, 5.0)
    }
    repeat(30) { weight(365.0) }
    repeat(25) { weight(220.0) }
    val finished = ui.brew.phase as BrewPhase.Finished
    assertEquals(FinishReason.DRIPPER_LIFTED, finished.summary.reason)
    assertEquals(220.0, finished.summary.beverageG!!, 0.0)
  }

  @Test
  fun `a pour and a lift end the brew as dripper lifted and the saved brew keeps the beverage`() {
    armedWithDripper()
    repeat(5) { weight(115.0) }
    var water = 0.0
    repeat(500) {
      water += 0.5
      weight(115.0 + water, 5.0)
    }
    repeat(30) { weight(365.0) }
    assertTrue(ui.brew.phase is BrewPhase.Active)
    repeat(25) { weight(220.0) }

    val finished = ui.brew.phase as BrewPhase.Finished
    assertEquals(FinishReason.DRIPPER_LIFTED, finished.summary.reason)
    assertEquals(220.0, finished.summary.beverageG!!, 0.0)
    scheduler.runCurrent()
    assertEquals(220.0, saver.calls.single().brew.summary.beverageG!!, 0.0)
    assertFalse(manager.isArmed)
  }

  @Test
  fun `lifting the dripper for a few seconds during the bloom does not end the brew`() {
    armedWithDripper()
    repeat(5) { weight(115.0) }
    var water = 0.0
    repeat(90) {
      water += 0.5
      weight(115.0 + water, 5.0)
    }
    repeat(30) { weight(160.0) }
    repeat(50) { weight(5.0) } // gotero levantado 5 s para removerlo
    assertTrue(ui.brew.phase is BrewPhase.Active)
    assertTrue(saver.calls.isEmpty())
  }

  @Test
  fun `with the dripper the tick does not end the brew by inactivity`() {
    armedWithDripper()
    repeat(5) { weight(115.0) }
    repeat(60) { weight(115.0 + it * 0.5 + 0.5, 5.0) }
    repeat(5) { weight(145.5) }
    assertTrue(ui.brew.phase is BrewPhase.Active)
    advanceSeconds(240)
    assertTrue(ui.brew.phase is BrewPhase.Active)
    assertTrue(saver.calls.isEmpty())
  }

  @Test
  fun `with the dripper five minutes without pouring end the brew as a backstop`() {
    armedWithDripper()
    repeat(5) { weight(115.0) }
    repeat(60) { weight(115.0 + it * 0.5 + 0.5, 5.0) }
    repeat(5) { weight(145.5) }
    advanceSeconds(310)
    val finished = ui.brew.phase as BrewPhase.Finished
    assertEquals(FinishReason.INACTIVITY, finished.summary.reason)
    assertNull(finished.summary.beverageG)
  }

  @Test
  fun `skipping the dripper leaves inactivity as before`() {
    selectRecipe(BrewMethod.V60)
    manager.startSession(plan)
    manager.skipPrepSteps()
    assertEquals(PrepStep.POUR, ui.prep!!.step)
    repeat(5) { weight(0.0) }
    repeat(30) { weight(it * 0.4 + 0.4, 4.0) }
    assertTrue(ui.brew.phase is BrewPhase.Active)
    advanceSeconds(130)
    val finished = ui.brew.phase as BrewPhase.Finished
    assertEquals(FinishReason.INACTIVITY, finished.summary.reason)
    assertNull(finished.summary.beverageG)
  }

  @Test
  fun `the dose is recaptured in the pour step until the brew starts`() {
    selectRecipe(BrewMethod.V60)
    manager.startSession(plan)
    manager.prepSkip()
    hold(100.0, 2_500)
    hold(108.0, 2_500) // una pausa con 8 g: captura temprana
    manager.prepReady()
    assertEquals(PrepStep.POUR, ui.prep!!.step)
    assertEquals(8.0, ui.dose!!, 1e-9)
    hold(115.0, 2_500)
    assertEquals(15.0, ui.dose!!, 1e-9)
    assertTrue(ui.brew.phase is BrewPhase.Armed)
  }

  @Test
  fun `water that does not start the brew is not recaptured as dose`() {
    armedWithDripper()
    hold(119.0, 2_500)
    assertEquals(15.0, ui.dose!!, 1e-9)
  }

  @Test
  fun `a tare frame in the dose step reaches the session as a tare offset`() {
    selectRecipe(BrewMethod.V60)
    manager.startSession(plan)
    manager.prepSkip()
    hold(100.0, 2_500)
    hold(105.0, 500)
    connection.messages.tryEmit(ScaleMessage.Tared(success = true))
    assertEquals(105.0, ui.prep!!.tareOffsetG!!, 0.0)
    hold(10.0, 2_500)
    manager.prepReady()
    assertEquals(PrepStep.POUR, ui.prep!!.step)
    assertEquals(15.0, ui.dose!!, 1e-9)
    // Pour 250 g, wait and lift: the reading falls from 250 + 10 to 5 and the beverage is 5 + 105 + ... via the offset.
    repeat(5) { weight(10.0) }
    var water = 0.0
    repeat(500) {
      water += 0.5
      weight(10.0 + water, 5.0)
    }
    repeat(30) { weight(260.0) }
    repeat(25) { weight(115.0) }
    val finished = ui.brew.phase as BrewPhase.Finished
    assertEquals(FinishReason.DRIPPER_LIFTED, finished.summary.reason)
    assertEquals(220.0, finished.summary.beverageG!!, 0.0)
  }

  @Test
  fun `a tare in the pour step reaches only the session`() {
    armedWithDripper()
    repeat(5) { weight(115.0) }
    connection.messages.tryEmit(ScaleMessage.Tared(success = true))
    assertEquals(0.0, ui.prep!!.tareOffsetG!!, 0.0)
    hold(0.0, 3_000)
    assertEquals(15.0, ui.dose!!, 1e-9)
  }

  @Test
  fun `a disconnection in the prep steps forgets the dripper`() {
    armedWithDripper()
    connection.state.value = ConnectionState.Disconnected
    assertEquals(PrepStep.TARE, ui.prep!!.step)
    assertNull(ui.prep!!.dripperG)
    assertFalse(manager.isArmed)
    assertTrue(ui.prep!!.interrupted)
  }
}
