package dev.josueamaya.pourline.ui.session

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.platform.app.InstrumentationRegistry
import dev.josueamaya.pourline.R
import dev.josueamaya.pourline.Tab
import dev.josueamaya.pourline.brew.BrewPhase
import dev.josueamaya.pourline.grinder.TestGrinders
import dev.josueamaya.pourline.grinder.addGrinder
import dev.josueamaya.pourline.history.BrewMethod
import dev.josueamaya.pourline.history.BrewFilter
import dev.josueamaya.pourline.recipe.Recipe
import dev.josueamaya.pourline.recipe.ResourcesRecipeTexts
import dev.josueamaya.pourline.recipe.StageType
import dev.josueamaya.pourline.recipe.actionFirstRecipe
import dev.josueamaya.pourline.recipe.v60Classic
import dev.josueamaya.pourline.session.PrepStep
import dev.josueamaya.pourline.settings.ExperienceMode
import dev.josueamaya.pourline.sim.FollowMode
import dev.josueamaya.pourline.ui.RecordingNotifier
import dev.josueamaya.pourline.ui.TestApp
import dev.josueamaya.pourline.ui.TestAppDependencies
import dev.josueamaya.pourline.ui.grinders.GrindersUi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * La sesión guiada completa con Room en memoria y la báscula simulada: pasos previos, vertido, resumen, salida,
 * modos, desconexión y avisos de paso.
 */
class SessionScreenTest {
  @get:Rule
  val rule = createAndroidComposeRule<ComponentActivity>()

  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val notifier = RecordingNotifier()
  private val env = TestAppDependencies(context, notifier = notifier)
  private val driver = SessionDriver(rule, env)
  private val manager get() = env.scaleSession

  @After
  fun tearDown() = env.close()

  private fun show(mode: ExperienceMode = ExperienceMode.BASIC, recipePart: String = "V60") {
    env.skipOnboarding(mode)
    rule.setContent { TestApp(env) }
    driver.connect()
    driver.selectRecipe(recipePart)
  }

  /** Guarda [recipe] y abre la sesión con ella como objetivo. */
  private fun showWith(recipe: Recipe) {
    runBlocking { env.recipes.save(recipe) }
    show(recipePart = recipe.name)
  }

  /**
   * Una receta de Chemex (sin gotero en los pasos): conserva el flujo clásico de cuatro pasos con la segunda tara,
   * que los pasos con gotero (V60 y afines) ya no tienen (SPEC-014).
   */
  private fun classicRecipe() = v60Classic(ResourcesRecipeTexts(context)).copy(name = "Chemex clásica", method = BrewMethod.CHEMEX)

  private fun back() = rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }

  private fun savedBrews() = runBlocking { env.brews.list(BrewFilter()).first() }

  /** Hasta `Active` con el vertido que sigue la receta y algo de agua ya en el dial. */
  private fun pouring() {
    driver.reachPourStep()
    driver.pourFollowingTarget()
    rule.waitUntil(15_000) { manager.ui.value.brew.samples.size > 20 }
  }

  // --- La pantalla ---

  @Test
  fun theSessionHasNoBottomBar() {
    show()
    driver.start()

    Tab.entries.forEach { assertTrue(!driver.exists(it.testTag)) }
    driver.node("session_close").assertIsDisplayed()
    driver.node("session_options").assertIsDisplayed()
  }

  @Test
  fun theTitleIsTheRecipeNameOrFreeBrew() {
    show()
    driver.start()
    rule.onNode(hasText(manager.ui.value.target!!.name)).assertIsDisplayed()

    back()
    rule.runOnUiThread { manager.selectTarget(null) }
    rule.waitUntil(5_000) { manager.ui.value.target == null }
    driver.start()
    rule.onNode(hasText(context.getString(R.string.session_title_free))).assertIsDisplayed()
  }

  // --- Paso Acción (SPEC-010) ---

  @Test
  fun anActionStepShowsItsTypeAndInstructionWithTheScale() {
    showWith(actionFirstRecipe("Pon la tapa"))
    driver.reachPourStep()
    driver.node("prep_start_timer").performClick()
    driver.waitFor("session_timer")

    val label = context.getString(R.string.step_type_action)
    driver.waitFor("session_current_step")
    driver.node("session_current_step").assert(hasContentDescription(label, substring = true))
    driver.node("session_instruction").assertTextContains("Pon la tapa")
    assertFalse(driver.exists("session_step_up_to"))
    // La lista tiene una fila (la del paso en curso) con la etiqueta de la Acción.
    rule.onNode(hasTestTag("session_step_current") and hasContentDescription(label, substring = true)).assertExists()
  }

  @Test
  fun anActionWithoutInstructionShowsItsTypeWithTheScale() {
    showWith(actionFirstRecipe(null))
    driver.reachPourStep()
    driver.node("prep_start_timer").performClick()
    driver.waitFor("session_timer")

    driver.waitFor("session_current_step")
    driver.node("session_current_step").assert(hasContentDescription(context.getString(R.string.step_type_action), substring = true))
    assertFalse(driver.exists("session_instruction"))
    assertFalse(driver.exists("session_step_up_to"))
  }

  // --- Pasos previos ---

  @Test
  fun thePrepStepsAdvanceByThemselves() {
    showWith(classicRecipe())
    driver.start()
    driver.node("prep_instruction").assert(hasText(context.getString(R.string.prep_instruction_tare)))

    driver.tare()
    driver.waitStep(PrepStep.DOSE)
    driver.node("prep_stability").assertIsDisplayed()
    driver.node("prep_capture").assertIsDisplayed()

    driver.addWeight(15.0)
    driver.waitStep(PrepStep.TARE_FOR_POUR)
    driver.node("prep_dose").assert(hasText("15,0", substring = true).or(hasText("15.0", substring = true)))
    assertEquals(15.0, manager.ui.value.dose!!, 1e-6)

    driver.tare()
    driver.waitStep(PrepStep.POUR)
    driver.node("prep_start_timer").assertIsDisplayed()
  }

  @Test
  fun everyPrepStepCanBeSkipped() {
    showWith(classicRecipe())
    driver.start()

    driver.node("prep_skip").performClick()
    driver.waitStep(PrepStep.DOSE)
    driver.node("prep_skip_dose").performClick()
    driver.waitStep(PrepStep.TARE_FOR_POUR)
    driver.node("prep_skip").performClick()
    driver.waitStep(PrepStep.POUR)
    driver.node("prep_start_timer").assertIsDisplayed()
  }

  @Test
  fun captureNowTakesTheCurrentWeightAsTheDose() {
    showWith(classicRecipe())
    driver.start()
    driver.node("prep_skip").performClick()
    driver.waitStep(PrepStep.DOSE)
    driver.addWeight(18.0)
    rule.waitUntil(5_000) { manager.ui.value.weight > 17.0 }

    driver.node("prep_capture").performClick()

    driver.waitStep(PrepStep.TARE_FOR_POUR)
    assertEquals(18.0, manager.ui.value.dose!!, 0.2)
  }

  @Test
  fun startTimerMovesToTheDialWithoutWaitingForWater() {
    show()
    driver.reachPourStep()

    driver.node("prep_start_timer").performClick()

    driver.waitFor("session_timer")
    driver.node("session_dial").assertIsDisplayed()
    assertTrue(manager.ui.value.brew.phase is BrewPhase.Active)
  }

  @Test
  fun theSimulationSheetAddsWeightFromTheMenu() {
    show()
    driver.start()
    driver.simulateFromSheet("sim_add_15")

    rule.waitUntil(5_000) { manager.ui.value.weight > 14.0 }
    driver.node("prep_weight").assertIsDisplayed()
  }

  // --- Vertido ---

  @Test
  fun theActivePanelShowsTheStepInstructionAndTheTypeIconsInTheList() {
    show()
    pouring()

    driver.node("session_current_step").assertIsDisplayed()
    driver.node("session_instruction").assertIsDisplayed()
    driver.node("session_steps").assertIsDisplayed()
    val wait = context.getString(R.string.step_type_wait)
    val pour = context.getString(R.string.step_type_pour)
    // La V60 clásica tiene 2 pasos Esperar y 3 Verter, y la fila lleva su tipo.
    val waits = rule.onAllNodes(hasContentDescription(wait, substring = true)).fetchSemanticsNodes().size
    val pours = rule.onAllNodes(hasContentDescription(pour, substring = true)).fetchSemanticsNodes().size
    assertTrue("pasos Esperar en la lista: $waits", waits >= 2)
    assertTrue("pasos Verter en la lista: $pours", pours >= 3)
  }

  @Test
  fun basicHidesTheChartTheMetricsAndTheStabilityInTheSummary() {
    show(ExperienceMode.BASIC)
    pouring()

    assertTrue(!driver.exists("session_metrics"))
    assertTrue(!driver.exists("session_flow_sparkline"))
    assertTrue(!driver.exists("session_dial_legend"))
    driver.node("session_dial").performTouchInput { swipeLeft() }
    rule.waitForIdle()
    assertTrue(!driver.exists("session_chart"))
    driver.node("session_dial").assertIsDisplayed()

    driver.finishFromButton()
    driver.node("summary_done").assertIsDisplayed()
    driver.node("summary_time").assertIsDisplayed()
    assertTrue(!driver.exists("summary_stability"))
    assertTrue(!driver.exists("summary_expert"))
    assertTrue(!driver.exists("fit_block"))
  }

  @Test
  fun expertShowsTheChartOnPageTwoTheMetricsAndTheFullSummary() {
    show(ExperienceMode.EXPERT)
    pouring()

    driver.node("session_metrics").assertIsDisplayed()
    driver.node("session_dial").assertIsDisplayed()
    // El dial reúne lo de la gráfica: la minigráfica del flujo va dentro del aro.
    driver.node("session_flow_sparkline").assertIsDisplayed()
    // El ⓘ de las métricas abre la leyenda del dial.
    driver.node("session_dial_legend").performClick()
    driver.waitFor("session_dial_legend_sheet")
    driver.node("session_dial_legend_sheet").assertIsDisplayed()
    rule.onNodeWithContentDescription(context.getString(R.string.action_close)).performClick()
    rule.waitUntil(5_000) { !driver.exists("session_dial_legend_sheet") }
    driver.node("session_dial").performTouchInput { swipeLeft() }
    driver.waitFor("session_chart")
    driver.node("session_chart").assertIsDisplayed()
    // La gráfica trae la curva objetivo: su descripción la menciona.
    rule.onNodeWithTag("brew_chart").assertIsDisplayed()

    driver.finishFromButton()
    driver.node("summary_expert").assertIsDisplayed()
    driver.node("summary_stability").assertExists()
    driver.node("fit_block").assertExists()
    driver.node("summary_avg_flow").assertExists()
    driver.node("summary_reason").assertExists()
  }

  @Test
  fun theModeSwitchInTheMenuChangesTheModeAtOnceKeepingTheTimerAndReturningToPageOne() {
    show(ExperienceMode.EXPERT)
    pouring()
    driver.node("session_dial").performTouchInput { swipeLeft() }
    driver.waitFor("session_chart")
    val t0 = manager.ui.value.brew.t0MonoMs
    val before = manager.ui.value.elapsedMs!!

    driver.node("session_options").performClick()
    driver.waitFor("session_expert_switch")
    driver.node("session_expert_switch").performClick()
    rule.waitUntil(5_000) { env.experienceSettings.mode.value == ExperienceMode.BASIC }
    driver.closeSheet()

    driver.waitFor("session_dial")
    assertTrue(!driver.exists("session_chart"))
    assertTrue(!driver.exists("session_metrics"))
    assertEquals(t0, manager.ui.value.brew.t0MonoMs)
    assertTrue(manager.ui.value.elapsedMs!! >= before)
    assertTrue(manager.ui.value.brew.phase is BrewPhase.Active)
  }

  // --- Salir ---

  @Test
  fun theCrossBeforeActiveLeavesWithoutAskingAndKeepsNothingSaved() {
    show()
    driver.start()

    driver.node("session_close").performClick()

    driver.waitFor("prepare_start")
    assertTrue(!driver.exists("exit_dialog"))
    assertTrue(!manager.ui.value.hasSession)
    assertTrue(savedBrews().isEmpty())
  }

  @Test
  fun theCrossInActiveOpensTheDialogAndKeepBrewingClosesIt() {
    show()
    pouring()

    driver.node("session_close").performClick()
    driver.waitFor("exit_dialog")
    driver.node("exit_save").assertIsDisplayed()
    driver.node("exit_discard").assertIsDisplayed()
    driver.node("exit_continue").performClick()

    driver.waitGone("exit_dialog")
    assertTrue(manager.ui.value.brew.phase is BrewPhase.Active)
  }

  @Test
  fun discardLeavesNothingInTheHistoryAndGoesBackToPrepare() {
    show()
    pouring()

    driver.node("session_close").performClick()
    driver.waitFor("exit_dialog")
    driver.node("exit_discard").performClick()

    driver.waitFor("prepare_start")
    assertTrue(savedBrews().isEmpty())
    assertTrue(!manager.ui.value.hasSession)
    assertTrue(manager.ui.value.brew.phase is BrewPhase.Armed)
  }

  @Test
  fun finishAndSaveShowsTheSummaryAndSavesTheBrew() {
    show()
    pouring()

    driver.node("session_close").performClick()
    driver.waitFor("exit_dialog")
    driver.node("exit_save").performClick()

    driver.waitFor("session_summary")
    rule.waitUntil(10_000) { savedBrews().size == 1 }
    driver.waitFor("summary_details")
    driver.node("summary_details").assertIsEnabled()
  }

  @Test
  fun theSystemBackBehavesLikeTheCross() {
    show()
    pouring()

    back()
    driver.waitFor("exit_dialog")
    driver.node("exit_continue").performClick()
    driver.waitGone("exit_dialog")

    driver.finishFromButton()
    back()
    driver.waitFor("prepare_start")
    assertTrue(!manager.ui.value.hasSession)
  }

  @Test
  fun backBeforeActiveLeavesWithoutAsking() {
    show()
    driver.start()

    back()

    driver.waitFor("prepare_start")
    assertTrue(!driver.exists("exit_dialog"))
  }

  @Test
  fun doneClosesTheSessionAndReturnsToPrepareWithTheScaleStillConnected() {
    show()
    pouring()
    driver.finishFromButton()

    driver.node("summary_done").performClick()

    driver.waitFor("prepare_start")
    assertTrue(!manager.ui.value.hasSession)
    assertEquals(dev.josueamaya.pourline.scale.ConnectionState.Ready, manager.ui.value.connection)
    driver.node("prepare_start").assertIsEnabled()
  }

  // --- Desconexión ---

  @Test
  fun aDisconnectionShowsTheNoticeWithRetryAndTheStepsStartOver() {
    show()
    driver.start()
    driver.tareToDose()

    rule.runOnUiThread { manager.disconnect() }
    driver.waitFor("session_disconnected")
    driver.node("session_retry").assertIsDisplayed()
    // Al desconectar, los pasos vuelven al 1 (la tara no vale) y la tara espera a la báscula.
    driver.waitStep(PrepStep.TARE)
    driver.node("prep_tare").assertIsNotEnabled()

    driver.node("session_retry").performClick()
    driver.waitGone("session_disconnected")
    driver.node("prep_tare").assertIsEnabled()
    driver.waitStep(PrepStep.TARE)
  }

  // --- Avisos de paso ---

  @Test
  fun theNotifierGetsAnAlertForEveryStepIncludingTheWaits() {
    show()
    pouring()

    // La V60 clásica empieza un Esperar a los 0:10 y un Verter a los 0:45.
    rule.waitUntil(70_000) { notifier.started.size >= 2 }
    val started = notifier.started.toList()
    assertEquals(StageType.WAIT, started[0].type)
    assertEquals(1, started[0].index)
    assertEquals(StageType.POUR, started[1].type)
    assertEquals(2, started[1].index)
  }

  @Test
  fun followingTheTargetWithDeviationShowsTheDeviationInExpert() {
    show(ExperienceMode.EXPERT)
    driver.reachPourStep()
    driver.pourFollowingTarget(FollowMode.DEVIATED)

    driver.waitFor("session_deviation", 30_000)
    driver.node("session_deviation").assertIsDisplayed()
    // La marca de la curva objetivo en el aro se anuncia en la descripción del dial.
    val expected = context.getString(R.string.session_dial_description_expected, "", "", 0, "X").substringAfter("%").substringBefore("X")
    rule.waitUntil(5_000) {
      driver.node("session_dial").fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)
        ?.any { expected in it } == true
    }
  }

  // --- La tarjeta de molienda (SPEC-006) ---

  @Test
  fun theGrindCardShowsOnlyInTheDoseStepWithTheSameChoiceAsPrepare() {
    runBlocking {
      env.db.addGrinder(TestGrinders.uno)
      env.db.addGrinder(TestGrinders.dos, 2_000L)
    }
    show(ExperienceMode.EXPERT)
    driver.waitFor("grind_card")
    // En Preparar se elige "Moler con" y la elección pasa a la sesión.
    GrindersUi(rule, env).choose("grind_card_grinder", "Acme Dos")
    rule.waitUntil(5_000) { env.grindSelection.state.value.chosen?.model == "Dos" }

    driver.start()
    assertTrue(!driver.exists("grind_card")) // paso 1
    driver.tareToDose()
    driver.waitFor("grind_card")
    driver.node("grind_card_grinder").assertTextContains("Acme Dos", substring = true)
    // En Experto, con la regla.
    driver.waitFor("grind_card_ruler")

    driver.addWeight(15.0)
    // La receta es de V60: con la dosis, "Listo para verter" (paso 4) y luego verter (paso 5).
    driver.waitStep(PrepStep.READY)
    assertTrue(!driver.exists("grind_card")) // paso 4
    driver.node("prep_ready").performClick()
    driver.waitStep(PrepStep.POUR)
    assertTrue(!driver.exists("grind_card")) // paso 5
    driver.pourFollowingTarget()
    assertTrue(!driver.exists("grind_card")) // vertido
  }

  @Test
  fun inBasicModeTheDoseStepCardHasNoRuler() {
    runBlocking { env.db.addGrinder(TestGrinders.uno) }
    show(ExperienceMode.BASIC)
    driver.start()
    driver.tareToDose()
    driver.waitFor("grind_card")
    assertTrue(!driver.exists("grind_card_ruler"))
  }
}
