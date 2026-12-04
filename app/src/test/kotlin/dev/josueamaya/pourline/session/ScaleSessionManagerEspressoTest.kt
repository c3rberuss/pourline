package dev.josueamaya.pourline.session

import dev.josueamaya.pourline.brew.BrewPhase
import dev.josueamaya.pourline.brew.EspressoPhase
import dev.josueamaya.pourline.brew.EspressoTarget
import dev.josueamaya.pourline.brew.FinishReason
import dev.josueamaya.pourline.history.BrewMethod
import dev.josueamaya.pourline.protocol.ScaleMessage
import dev.josueamaya.pourline.protocol.WeightUnit
import dev.josueamaya.pourline.recipe.Recipe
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
import kotlin.math.roundToInt

/** La sesión de espresso con báscula del gestor (SPEC-015, F6): abrir, armar, ejecutar, cancelar y guardar. */
@OptIn(ExperimentalCoroutinesApi::class)
class ScaleSessionManagerEspressoTest {

  private val connection = FakeScaleConnection()
  private val saver = FakeBrewSaver()
  private val references = FakeReferenceStore()
  private val targets = FakeTargetReferences()
  private val notifier = FakeNotifier()
  private val scheduler = TestCoroutineScheduler()
  private val autoFinish = MutableStateFlow(120)
  private val countdown = MutableStateFlow(0)
  private val alertOffset = MutableStateFlow(2.0)
  private var now = 1_000L
  private lateinit var manager: ScaleSessionManager
  private lateinit var managerScope: CoroutineScope
  private lateinit var applicationScope: CoroutineScope

  private val ui get() = manager.ui.value
  private val freePlan = BrewPlan(doseG = 18.0, ratio = 2.0, espresso = EspressoTarget(36.0, null, null))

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
      countdownSeconds = countdown,
      clock = { now },
      wallClock = { 1_700_000_000_000L + now },
      espressoAlertOffsetG = alertOffset,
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
      ScaleMessage.Weight(
        rawWeight = (grams * 10).roundToInt(),
        rawFlow = (flowGps * 10).roundToInt(),
        seconds = 0,
        unit = WeightUnit.GRAMS,
        outOfRange = false,
      ),
    )
  }

  private fun espressoRecipe(doseG: Double = 18.0, yieldG: Double? = 36.0) = Recipe(
    name = "Espresso 1:2",
    method = BrewMethod.ESPRESSO,
    doseG = doseG,
    stages = emptyList(),
    yieldG = yieldG,
    shotTimeMinS = 25,
    shotTimeMaxS = 30,
  )

  private fun selectEspressoRecipe() {
    targets.putRecipe(5, espressoRecipe())
    references.setReference(ReferenceKey.Recipe(5))
  }

  /** Medio segundo de bomba sin gotas, la subida hasta 36 g a 2 g/s y 4 s de peso quieto: termina por flujo detenido. */
  private fun runShot() {
    repeat(5) { weight(0.0) }
    repeat(180) { weight(0.2 * (it + 1), 2.0) }
    repeat(40) { weight(36.0) }
  }

  @Test
  fun `an espresso recipe opens an espresso session with its frozen target`() {
    selectEspressoRecipe()
    // La dosis escrita en Preparar escala el rendimiento; el rango de tiempo no se escala.
    manager.setRecipeDose(20.0)
    assertEquals(EspressoTarget(40.0, 25, 30), ui.target!!.espresso)

    manager.startSession(BrewPlan(doseG = 20.0, ratio = 2.0))

    assertTrue(ui.hasSession)
    val shot = ui.espresso!!
    assertEquals(EspressoPhase.ARMED, shot.phase)
    assertEquals(20.0, shot.doseG!!, 1e-9)
    assertEquals(EspressoTarget(40.0, 25, 30), shot.target)
    assertEquals(40.0, ui.targetWaterG!!, 1e-9)
    assertEquals(PrepStep.TARE, ui.prep!!.step)
    assertTrue(ui.prep!!.espresso)

    // Cambiar la dosis o la receta con la sesión abierta ya no mueve el objetivo congelado.
    manager.setRecipeDose(15.0)
    assertEquals(EspressoTarget(40.0, 25, 30), ui.espresso!!.target)
  }

  @Test
  fun `the free espresso plan opens an espresso session without a recipe`() {
    manager.startSession(freePlan)

    assertNull(ui.target)
    val shot = ui.espresso!!
    assertEquals(18.0, shot.doseG!!, 1e-9)
    assertEquals(EspressoTarget(36.0, null, null), shot.target)
    assertEquals(36.0, ui.targetWaterG!!, 1e-9)
    assertEquals(PrepStep.TARE, ui.prep!!.step)
    assertNull(ui.guide)
  }

  @Test
  fun `a filter recipe still opens a filter session`() {
    targets.putRecipe(1, v60Classic())
    references.setReference(ReferenceKey.Recipe(1))

    manager.startSession(BrewPlan(doseG = 15.0, ratio = 16.0))

    assertNull(ui.espresso)
    assertFalse(ui.prep!!.espresso)
    assertNotNull(ui.guide)
  }

  @Test
  fun `a finished shot is saved as espresso with first drops and target`() {
    selectEspressoRecipe()
    manager.startSession(BrewPlan(doseG = 18.0, ratio = 2.0))
    manager.prepSkip()
    assertEquals(PrepStep.POUR, ui.prep!!.step)

    manager.startShot()
    assertEquals(EspressoPhase.PUMPING, ui.espresso!!.phase)
    assertTrue(ui.brew.phase is BrewPhase.Active)
    runShot()

    val call = saver.calls.single()
    assertEquals(BrewMethod.ESPRESSO, call.context.details!!.method)
    assertEquals(EspressoTarget(36.0, 25, 30), call.context.espresso)
    val drops = call.brew.firstDropMs
    assertNotNull(drops)
    assertTrue("firstDropMs = $drops", drops!! > 0)
    assertEquals(FinishReason.FLOW_STOPPED, call.brew.summary.reason)
    assertEquals(36.0, call.brew.summary.totalWaterG, 0.3)
    assertEquals(18.0, call.brew.doseG!!, 1e-9)
    val target = call.context.target!!
    assertEquals("Espresso 1:2", target.name)
    assertEquals(5L, target.id)
    assertNull(target.curve)
    assertNull(target.fit)
    assertNull(ui.lastFit)
    assertTrue(ui.brew.phase is BrewPhase.Finished)
    assertEquals(SavedBrew.Saved(1), ui.savedBrew)
  }

  @Test
  fun `a free shot is saved with the espresso method`() {
    manager.openEspressoSession(freePlan)
    manager.startShot()
    runShot()

    val call = saver.calls.single()
    assertEquals(BrewMethod.ESPRESSO, call.context.details!!.method)
    assertNull(call.context.target)
    assertEquals(EspressoTarget(36.0, null, null), call.context.espresso)
    assertNotNull(call.brew.firstDropMs)
  }

  @Test
  fun `no drops in 60 s cancels, saves nothing and closes the session`() {
    manager.openEspressoSession(freePlan)
    manager.startShot()
    assertEquals(EspressoPhase.PUMPING, ui.espresso!!.phase)
    assertNull(ui.cancelledShot)

    advanceSeconds(61)

    assertTrue(ui.cancelledShot!!.noDrops)
    assertFalse(ui.hasSession)
    assertNull(ui.espresso)
    assertNull(ui.prep)
    assertTrue(saver.calls.isEmpty())
    assertNull(ui.savedBrew)
    assertFalse(manager.isArmed)
  }

  @Test
  fun `finishing before the first drops cancels the shot`() {
    manager.openEspressoSession(freePlan)
    manager.startShot()

    manager.finishBrew()

    // La sesión se cierra (la pantalla vuelve a Preparar), pero sin el aviso de los 60 s.
    assertFalse(ui.cancelledShot!!.noDrops)
    assertFalse(ui.hasSession)
    assertTrue(saver.calls.isEmpty())
  }

  @Test
  fun `leaving or closing the connection before the first drops cancels without the notice`() {
    manager.openEspressoSession(freePlan)
    manager.startShot()
    manager.endSession()
    assertFalse(ui.cancelledShot!!.noDrops)
    assertFalse(ui.hasSession)

    manager.acknowledgeCancelledShot()
    manager.openEspressoSession(freePlan)
    manager.startShot()
    manager.disconnect()
    assertFalse(ui.cancelledShot!!.noDrops)
    assertFalse(ui.hasSession)
    assertTrue(saver.calls.isEmpty())
  }

  @Test
  fun `acknowledging the cancel clears it`() {
    manager.openEspressoSession(freePlan)
    manager.startShot()
    advanceSeconds(61)
    assertNotNull(ui.cancelledShot)

    manager.acknowledgeCancelledShot()

    assertNull(ui.cancelledShot)
  }

  @Test
  fun `a new session clears a pending cancel notice`() {
    manager.openEspressoSession(freePlan)
    manager.startShot()
    advanceSeconds(61)
    assertNotNull(ui.cancelledShot)

    manager.startSession(freePlan)

    assertNull(ui.cancelledShot)
  }

  @Test
  fun `the yield alert sounds once`() {
    selectEspressoRecipe()
    manager.startSession(BrewPlan(doseG = 18.0, ratio = 2.0))
    manager.prepSkip()
    manager.startShot()
    runShot()

    // El ajuste es 2 g: suena a 34 g y no otra vez al seguir hasta 36 g.
    assertEquals(1, notifier.yieldAlerts)
    assertTrue(notifier.started.isEmpty())
  }

  @Test
  fun `start does not wait for the countdown`() {
    countdown.value = 3
    manager.openEspressoSession(freePlan)

    manager.startShot()

    assertNull(ui.countdownS)
    assertEquals(EspressoPhase.PUMPING, ui.espresso!!.phase)
    assertTrue(ui.brew.phase is BrewPhase.Active)
    assertTrue(notifier.countdown.isEmpty())
  }

  @Test
  fun `no stage guide or stage alerts in an espresso session`() {
    selectEspressoRecipe()
    manager.startSession(BrewPlan(doseG = 18.0, ratio = 2.0))
    manager.prepSkip()
    manager.startShot()
    repeat(5) { weight(0.0) }
    repeat(30) { weight(0.2 * (it + 1), 2.0) }
    advanceSeconds(3)

    assertNull(ui.guide)
    assertTrue(notifier.started.isEmpty())
    assertTrue(notifier.nextStepTicks.isEmpty())
  }

  @Test
  fun `losing the scale while pumping goes back to the tare step without saving`() {
    manager.openEspressoSession(freePlan)
    manager.startShot()
    assertEquals(EspressoPhase.PUMPING, ui.espresso!!.phase)

    connection.state.value = ConnectionState.Disconnected

    assertTrue(ui.hasSession)
    assertNull(ui.cancelledShot)
    assertEquals(PrepStep.TARE, ui.prep!!.step)
    assertTrue(ui.prep!!.interrupted)
    assertEquals(EspressoPhase.ARMED, ui.espresso!!.phase)
    assertFalse(manager.isArmed)
    assertTrue(saver.calls.isEmpty())
  }

  @Test
  fun `losing the scale while extracting saves the shot`() {
    manager.openEspressoSession(freePlan)
    manager.startShot()
    repeat(5) { weight(0.0) }
    repeat(60) { weight(0.2 * (it + 1), 2.0) }

    connection.state.value = ConnectionState.Disconnected

    val call = saver.calls.single()
    assertEquals(FinishReason.DISCONNECTED, call.brew.summary.reason)
    assertEquals(BrewMethod.ESPRESSO, call.context.details!!.method)
  }

  @Test
  fun `a shot ended by a disconnection keeps its summary after reconnecting and taring`() {
    manager.openEspressoSession(freePlan)
    manager.startShot()
    repeat(5) { weight(0.0) }
    repeat(60) { weight(0.2 * (it + 1), 2.0) }
    connection.state.value = ConnectionState.Disconnected
    assertEquals(EspressoPhase.FINISHED, ui.espresso!!.phase)

    connection.state.value = ConnectionState.Ready
    repeat(5) { weight(12.0) }
    connection.messages.tryEmit(ScaleMessage.Tared(success = true))
    repeat(10) { weight(0.0) }

    assertEquals(EspressoPhase.FINISHED, ui.espresso!!.phase)
    assertEquals(FinishReason.DISCONNECTED, (ui.brew.phase as BrewPhase.Finished).summary.reason)
    assertFalse(manager.isArmed)
    assertEquals(1, saver.calls.size)
  }

  @Test
  fun `a finished shot keeps its summary when the scale drops and comes back`() {
    manager.openEspressoSession(freePlan)
    manager.startShot()
    runShot()
    assertEquals(FinishReason.FLOW_STOPPED, (ui.brew.phase as BrewPhase.Finished).summary.reason)

    connection.state.value = ConnectionState.Disconnected
    connection.state.value = ConnectionState.Ready
    connection.messages.tryEmit(ScaleMessage.Tared(success = true))
    repeat(10) { weight(0.0) }

    assertEquals(EspressoPhase.FINISHED, ui.espresso!!.phase)
    assertEquals(FinishReason.FLOW_STOPPED, (ui.brew.phase as BrewPhase.Finished).summary.reason)
    assertEquals(1, saver.calls.size)
  }

  @Test
  fun `repeating an espresso brew targets its yield and range`() {
    val record = brewRecord(id = 3, doseG = 18.0)
    targets.putBrew(
      3,
      record.copy(entity = record.entity.copy(method = BrewMethod.ESPRESSO, totalWaterG = 36.0, targetTimeMinS = 25, targetTimeMaxS = 30)),
    )

    references.setReference(ReferenceKey.Brew(3))

    val target = ui.target!!
    assertEquals(EspressoTarget(36.0, 25, 30), target.espresso)
    assertEquals(36.0, target.curve.finalWaterG, 1e-9)
    manager.startSession(BrewPlan(doseG = 18.0, ratio = 2.0))
    assertEquals(EspressoTarget(36.0, 25, 30), ui.espresso!!.target)
  }

  // --- Sin báscula (SPEC-015, revisión 2): un espresso no se abre ---

  @Test
  fun `the free espresso input never opens without the scale`() {
    manager.startScalelessSession(freePlan)

    assertFalse(ui.hasSession)
    assertFalse(ui.scaleless)
    assertNull(ui.espresso)
    assertTrue(saver.calls.isEmpty())
  }

  @Test
  fun `an espresso reference never opens without the scale`() {
    // Una receta de espresso elegida, aunque el plan sea de filtrado.
    selectEspressoRecipe()
    manager.startScalelessSession(BrewPlan(doseG = 15.0, ratio = 16.0))
    assertFalse(ui.hasSession)
    assertFalse(ui.scaleless)
    assertNull(ui.espresso)

    // Y un espresso del historial como referencia.
    val record = brewRecord(id = 3, doseG = 18.0)
    targets.putBrew(
      3,
      record.copy(entity = record.entity.copy(method = BrewMethod.ESPRESSO, totalWaterG = 36.0, targetTimeMinS = 25, targetTimeMaxS = 30)),
    )
    references.setReference(ReferenceKey.Brew(3))
    manager.startScalelessSession(BrewPlan(doseG = 18.0, ratio = 2.0))
    assertFalse(ui.hasSession)
    assertFalse(ui.scaleless)
    assertNull(ui.espresso)
    assertTrue(saver.calls.isEmpty())
  }

  @Test
  fun `a filter recipe opens without the scale even with the free espresso input`() {
    targets.putRecipe(1, v60Classic())
    references.setReference(ReferenceKey.Recipe(1))

    manager.startScalelessSession(freePlan)

    assertTrue(ui.hasSession)
    assertTrue(ui.scaleless)
    assertNull(ui.espresso)
  }

  @Test
  fun `done with a finished shot closes the session and clears the dose`() {
    manager.openEspressoSession(freePlan)
    manager.startShot()
    runShot()
    assertTrue(ui.brew.phase is BrewPhase.Finished)

    manager.endSession()

    assertFalse(ui.hasSession)
    assertNull(ui.espresso)
    assertEquals(1, saver.calls.size)
  }

  @Test
  fun `restarting a finished shot opens another espresso session`() {
    manager.openEspressoSession(freePlan)
    manager.startShot()
    runShot()

    manager.restartPrep()

    assertTrue(ui.hasSession)
    assertEquals(PrepStep.TARE, ui.prep!!.step)
    assertEquals(EspressoPhase.ARMED, ui.espresso!!.phase)
  }

  @Test
  fun `discarding an espresso session saves nothing`() {
    manager.openEspressoSession(freePlan)
    manager.startShot()
    repeat(5) { weight(0.0) }
    repeat(30) { weight(0.2 * (it + 1), 2.0) }

    manager.discardSession()

    assertFalse(ui.hasSession)
    assertNull(ui.espresso)
    assertNull(ui.cancelledShot)
    assertTrue(saver.calls.isEmpty())
  }
}
