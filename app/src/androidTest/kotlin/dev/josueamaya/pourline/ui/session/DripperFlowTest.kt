package dev.josueamaya.pourline.ui.session

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import dev.josueamaya.pourline.R
import dev.josueamaya.pourline.brew.BrewPhase
import dev.josueamaya.pourline.brew.FinishReason
import dev.josueamaya.pourline.history.BrewFilter
import dev.josueamaya.pourline.history.BrewMethod
import dev.josueamaya.pourline.recipe.ResourcesRecipeTexts
import dev.josueamaya.pourline.recipe.v60Classic
import dev.josueamaya.pourline.session.PrepStep
import dev.josueamaya.pourline.settings.ExperienceMode
import dev.josueamaya.pourline.ui.TestApp
import dev.josueamaya.pourline.ui.TestAppDependencies
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Los pasos con gotero y el fin al levantarlo (SPEC-014): tara de la jarra, gotero, dosis y verter, sin segunda tara, y la
 * preparación que termina con el peso real de la bebida. Con la báscula simulada y Room en memoria.
 */
class DripperFlowTest {
  @get:Rule
  val rule = createAndroidComposeRule<ComponentActivity>()

  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val env = TestAppDependencies(context)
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

  private fun savedBrews() = runBlocking { env.brews.list(BrewFilter()).first() }

  /** Los pesos de la báscula simulada llevan ruido de ±0,05 g, así que se compara por el entero sin decimales. */
  private fun waitWeight(atLeast: Double) = rule.waitUntil(5_000) { manager.ui.value.weight >= atLeast }

  @Test
  fun aV60RecipeShowsTareDripperDoseAndPour() {
    show()
    driver.start()
    driver.node("prep_instruction").assert(hasText(context.getString(R.string.prep_instruction_tare_jug)))
    driver.node("prep_stepper").assert(hasContentDescription(context.getString(R.string.prep_stepper, 1, 5)))
    assertEquals(listOf(PrepStep.TARE, PrepStep.DRIPPER, PrepStep.DOSE, PrepStep.READY, PrepStep.POUR), manager.ui.value.prep?.steps)

    driver.tare()
    driver.waitStep(PrepStep.DRIPPER)
    driver.node("prep_step_label")
      .assert(hasText(context.getString(R.string.prep_step_label, 2, context.getString(R.string.prep_step_dripper), 5)))
    driver.node("prep_instruction").assert(hasText(context.getString(R.string.prep_instruction_dripper)))
    driver.node("prep_stability").assertExists()
    driver.node("prep_capture").assertExists()
    assertFalse(driver.exists("prep_dripper"))

    driver.addWeight(100.0)
    driver.waitStep(PrepStep.DOSE)
    driver.node("prep_dripper").assertTextContains("100", substring = true)
    assertEquals(100.0, manager.ui.value.prep!!.dripperG!!, 0.3)

    driver.addWeight(15.0)
    // Sin segunda tara: con la dosis, la sesión espera a "Listo para verter" sin armarse (para nivelar con WDT).
    driver.waitStep(PrepStep.READY)
    assertFalse(manager.isArmed)
    driver.node("prep_instruction").assert(hasText(context.getString(R.string.prep_instruction_ready)))
    driver.node("prep_step_label")
      .assert(hasText(context.getString(R.string.prep_step_label, 4, context.getString(R.string.prep_step_ready), 5)))
    driver.node("prep_dripper").assertTextContains("100", substring = true)
    driver.node("prep_dose").assertTextContains("15", substring = true)
    driver.node("prep_ready").performClick()
    driver.waitStep(PrepStep.POUR)
    assertTrue(manager.isArmed)
    assertEquals(15.0, manager.ui.value.prep!!.doseG!!, 0.3)
    assertEquals(15.0, manager.ui.value.dose!!, 0.3)
    driver.node("prep_dripper").assertTextContains("100", substring = true)
    driver.node("prep_dose").assertTextContains("15", substring = true)
    driver.node("prep_start_timer").assertExists()
  }

  @Test
  fun captureNowAndSkipWorkInTheDripperStep() {
    show()
    driver.start()
    driver.tare()
    driver.waitStep(PrepStep.DRIPPER)
    driver.addWeight(80.0)
    waitWeight(79.0)
    driver.node("prep_capture").performClick()
    driver.waitStep(PrepStep.DOSE)
    assertEquals(80.0, manager.ui.value.prep!!.dripperG!!, 0.3)

    // Con el gotero ya pesado, la dosis se captura como el aumento sobre él.
    driver.addWeight(18.0)
    waitWeight(97.0)
    driver.node("prep_capture").performClick()
    driver.waitStep(PrepStep.READY)
    assertEquals(18.0, manager.ui.value.prep!!.doseG!!, 0.3)
  }

  @Test
  fun skippingTheDripperStepGoesToTheDoseWithoutDripper() {
    show()
    driver.start()
    driver.tare()
    driver.waitStep(PrepStep.DRIPPER)
    driver.skip()
    driver.waitStep(PrepStep.DOSE)
    assertNull(manager.ui.value.prep!!.dripperG)
    assertFalse(driver.exists("prep_dripper"))
    // "Saltar" la dosis (sin dosis conocida) pasa a "Listo para verter" sin ella.
    driver.node("prep_skip_dose").performClick()
    driver.waitStep(PrepStep.READY)
    driver.node("prep_dose").assert(hasText(context.getString(R.string.prep_no_dose)))
    driver.node("prep_ready").performClick()
    driver.waitStep(PrepStep.POUR)
  }

  @Test
  fun aChemexRecipeKeepsTheClassicSteps() {
    val chemex = v60Classic(ResourcesRecipeTexts(context)).copy(name = "Chemex clásica", method = BrewMethod.CHEMEX)
    runBlocking { env.recipes.save(chemex) }
    show(recipePart = chemex.name)
    driver.start()
    driver.node("prep_instruction").assert(hasText(context.getString(R.string.prep_instruction_tare)))
    assertEquals(
      listOf(PrepStep.TARE, PrepStep.DOSE, PrepStep.TARE_FOR_POUR, PrepStep.POUR),
      manager.ui.value.prep?.steps,
    )

    driver.tare()
    driver.waitStep(PrepStep.DOSE)
    driver.addWeight(15.0)
    driver.waitStep(PrepStep.TARE_FOR_POUR)
    assertFalse(driver.exists("prep_dripper"))
    driver.tare()
    driver.waitStep(PrepStep.POUR)
  }

  @Test
  fun liftingTheDripperEndsTheBrewWithTheBeverage() {
    show(ExperienceMode.EXPERT)
    driver.reachPourStep(dose = 15.0, dripper = 100.0)
    driver.node("prep_start_timer").performClick()
    driver.waitFor("session_timer")

    // 210 g de agua (el 84 % de los 250 g de la receta: por debajo del 80 % el levantamiento necesita 20 s estables)
    // sobre el gotero con la dosis; tras unos segundos se levanta todo menos la jarra.
    driver.addWeight(210.0)
    Thread.sleep(3_000)
    driver.simulateFromSheet("sim_lift_dripper")

    driver.waitFor("session_summary", 5_000)
    driver.node("summary_beverage").assertTextContains("180", substring = true)
    driver.node("summary_reason").assert(hasAnyDescendant(hasText(context.getString(R.string.brew_reason_dripper_lifted))))

    rule.waitUntil(10_000) { savedBrews().size == 1 }
    val record = runBlocking { env.brews.get(savedBrews().single().id) }
    assertNotNull(record)
    assertEquals(180.0, record!!.entity.beverageG!!, 0.1)
    assertEquals(FinishReason.DRIPPER_LIFTED, record.entity.finishReason)
  }

  @Test
  fun restartDuringTheBrewAsksAndGoesBackToReadyKeepingTheDose() {
    show()
    driver.reachPourStep(dose = 15.0, dripper = 100.0)
    driver.node("prep_start_timer").performClick()
    driver.waitFor("session_timer")

    driver.node("session_restart_brew").performClick()
    driver.waitFor("restart_dialog")
    driver.node("restart_cancel").performClick()
    assertTrue(manager.ui.value.brew.phase is BrewPhase.Active)

    driver.node("session_restart_brew").performClick()
    driver.waitFor("restart_confirm")
    driver.node("restart_confirm").performClick()
    driver.waitStep(PrepStep.READY)
    assertTrue(manager.ui.value.brew.phase is BrewPhase.Armed)
    assertFalse(manager.isArmed)
    assertEquals(15.0, manager.ui.value.prep!!.doseG!!, 0.3)
    assertEquals(100.0, manager.ui.value.prep!!.dripperG!!, 0.3)
    driver.node("prep_ready").assertExists()
    Thread.sleep(500)
    assertTrue(savedBrews().isEmpty())
  }

  @Test
  fun theLiftButtonOnlyShowsWithACapturedDripper() {
    show(ExperienceMode.EXPERT)
    driver.reachPourStep(dose = 15.0, dripper = 100.0)
    // Armada, aún sin vertido: el gotero no se puede levantar.
    driver.node("session_options").performClick()
    driver.waitFor("sim_add_15")
    assertFalse(driver.exists("sim_lift_dripper"))
    driver.closeSheet()

    driver.node("prep_start_timer").performClick()
    driver.waitFor("session_timer")
    driver.node("session_options").performClick()
    driver.waitFor("sim_lift_dripper")
    assertTrue(driver.exists("sim_lift_dripper"))
    driver.closeSheet()
  }

  @Test
  fun theLiftButtonIsMissingWhenTheDripperStepWasSkipped() {
    show(ExperienceMode.EXPERT)
    driver.reachPourStep(dose = 15.0)
    driver.node("prep_start_timer").performClick()
    driver.waitFor("session_timer")
    driver.node("session_options").performClick()
    driver.waitFor("sim_add_15")
    assertFalse(driver.exists("sim_lift_dripper"))
    driver.closeSheet()
  }
}
