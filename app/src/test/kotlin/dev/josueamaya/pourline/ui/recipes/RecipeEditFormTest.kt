package dev.josueamaya.pourline.ui.recipes

import dev.josueamaya.pourline.R
import dev.josueamaya.pourline.grinder.GrindChoice
import dev.josueamaya.pourline.grinder.GrindSetting
import dev.josueamaya.pourline.history.BrewMethod
import dev.josueamaya.pourline.recipe.Adjustment
import dev.josueamaya.pourline.recipe.Recipe
import dev.josueamaya.pourline.recipe.RecipeDraft
import dev.josueamaya.pourline.recipe.RecipeStage
import dev.josueamaya.pourline.recipe.StageType
import dev.josueamaya.pourline.recipe.v60Classic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecipeEditFormTest {

  private fun filled() = RecipeEditForm.from(v60Classic())

  @Test
  fun `start accepts m ss and whole seconds`() {
    assertEquals(90_000L, parseStart("1:30"))
    assertEquals(90_000L, parseStart("90"))
    assertEquals(0L, parseStart("0:00"))
    assertEquals(5_000L, parseStart("0:05"))
    assertEquals(600_000L, parseStart("10:00"))
    assertNull(parseStart("1:75"))
    assertNull(parseStart("abc"))
    assertNull(parseStart(""))
    assertNull(parseStart("1:5"))
    assertNull(parseStart("1.5"))
    assertNull(parseStart("-1"))
  }

  @Test
  fun `grams accept comma or point and one decimal at most`() {
    assertEquals(16.4, parseGrams("16,4")!!, 0.0)
    assertEquals(16.4, parseGrams("16.4")!!, 0.0)
    assertEquals(150.0, parseGrams("150")!!, 0.0)
    assertNull(parseGrams("16,45"))
    assertNull(parseGrams("abc"))
    assertNull(parseGrams(""))
    assertNull(parseGrams("-5"))
  }

  @Test
  fun `the pour accepts whole seconds only`() {
    assertEquals(10_000L, parseSeconds("10"))
    assertNull(parseSeconds("10,5"))
    assertNull(parseSeconds("abc"))
  }

  @Test
  fun `a new recipe starts with one stage and no dose`() {
    val form = RecipeEditForm()
    assertEquals(listOf(StageForm(start = "0:00", water = "50", duration = "10")), form.stages)
    assertEquals("", form.dose)
  }

  @Test
  fun `a loaded recipe is valid and converts back to the same quantities`() {
    val recipe = v60Classic()
    val form = RecipeEditForm.from(recipe)
    assertTrue(form.isValid)
    val back = form.toRecipe(id = 7)!!
    assertEquals(recipe.copy(id = 7), back)
  }

  @Test
  fun `field errors are reported where they happen`() {
    val form = filled().copy(name = " ", dose = "4", waterTemp = "120")
      .updateStage(2, StageForm("", "1:75", "abc", "0"))
    val errors = form.errors()
    assertEquals(FieldError.NAME_REQUIRED, errors.name)
    assertEquals(FieldError.DOSE_INVALID, errors.dose)
    assertEquals(FieldError.TEMP_INVALID, errors.temp)
    assertEquals(FieldError.START_INVALID, errors.stages[2].start)
    assertEquals(FieldError.WATER_INVALID, errors.stages[2].water)
    assertEquals(FieldError.DURATION_INVALID, errors.stages[2].duration)
    assertFalse(errors.stages[0].any)
    assertNull(form.toRecipe())
    assertFalse(form.isValid)
  }

  @Test
  fun `an unreadable field does not cause spurious errors in its neighbours`() {
    val form = filled().updateStage(2, StageForm("", "abc", "abc", "abc"))
    val errors = form.errors()
    assertFalse(errors.stages[3].any)
    assertFalse(errors.stages[0].any)
  }

  @Test
  fun `the rules of the validator show on the right field`() {
    // La V60 tiene 5 pasos: vertido, espera, vertido, espera, vertido.
    val overlapping = filled().updateStage(2, StageForm("", "0:05", "150", "20"))
    assertEquals(FieldError.START_OVERLAPS, overlapping.errors().stages[2].start)
    val flat = filled().updateStage(2, StageForm("", "0:45", "40", "20"))
    assertEquals(FieldError.WATER_NOT_INCREASING, flat.errors().stages[2].water)
    val late = filled().updateStage(4, StageForm("", "10:00", "250", "25"))
    assertEquals(FieldError.START_TOO_LATE, late.errors().stages[4].start)
    val tooHigh = filled().updateStage(4, StageForm("", "1:30", "1001", "25"))
    assertEquals(FieldError.WATER_INVALID, tooHigh.errors().stages[4].water)
  }

  @Test
  fun `add stage starts where the previous step ends, with the last pour plus 50 g and 10 s`() {
    val added = filled().addStage()
    assertEquals(6, added.stages.size)
    // El último paso termina a 1:30 + 25 s = 1:55. Agua 250 + 50.
    assertEquals(StageForm("", "1:55", "300", "10"), added.stages.last())
    assertTrue(added.isValid)
  }

  @Test
  fun `changing a duration shifts the start of the following steps and keeps the gaps`() {
    val form = filled() // 0:00 (10 s), 0:10 (35 s), 0:45 (20 s), 1:05 (25 s), 1:30 (25 s)
    val longer = form.updateStage(1, form.stages[1].copy(duration = "45"))
    assertEquals(listOf("0:00", "0:10", "0:55", "1:15", "1:40"), longer.stages.map { it.start })
    assertTrue(longer.isValid)

    val withGap = form.updateStage(3, form.stages[3].copy(start = "1:10")) // 5 s de hueco antes del último
    val shorter = withGap.updateStage(2, withGap.stages[2].copy(duration = "15"))
    assertEquals(listOf("0:00", "0:10", "0:45", "1:05", "1:25"), shorter.stages.map { it.start })
  }

  @Test
  fun `retyping a duration shifts by the real difference and the last step shifts nothing`() {
    val form = filled()
    val retyped = listOf("1", "", "3", "30").fold(form) { f, d -> f.updateStage(1, f.stages[1].copy(duration = d)) }
    assertEquals(listOf("0:00", "0:10", "0:40", "1:00", "1:25"), retyped.stages.map { it.start })

    val last = form.updateStage(4, form.stages[4].copy(duration = "40"))
    assertEquals(form.stages.dropLast(1), last.stages.dropLast(1))
  }

  @Test
  fun `an unreadable duration or start is not shifted`() {
    val form = filled()
    val unreadable = form.updateStage(1, form.stages[1].copy(duration = "3a"))
    assertEquals(form.stages.map { it.start }, unreadable.stages.map { it.start })

    val badStart = form.updateStage(3, form.stages[3].copy(start = "abc"))
    val shifted = badStart.updateStage(1, badStart.stages[1].copy(duration = "40"))
    assertEquals(listOf("0:00", "0:10", "0:50", "abc", "1:35"), shifted.stages.map { it.start })
  }

  @Test
  fun `add stage after a wait takes the water of the last pour`() {
    val form = RecipeEditForm(dose = "15", name = "x").copy(
      stages = listOf(
        StageForm(start = "0:00", water = "40", duration = "10"),
        StageForm(start = "0:10", duration = "30", type = StageType.WAIT),
      ),
    )
    assertEquals(StageForm("", "0:40", "90", "10"), form.addStage().stages.last())
  }

  @Test
  fun `changing a step to a wait or a swirl empties the water and back to a pour proposes the last pour plus 50 g`() {
    val form = filled() // vertido 40, espera, vertido 150, espera, vertido 250
    val asWait = form.setStageType(2, StageType.WAIT)
    assertEquals(StageType.WAIT, asWait.stages[2].type)
    assertEquals("", asWait.stages[2].water)
    assertNull(asWait.errors().stages[2].water)
    val asSwirl = form.setStageType(2, StageType.SWIRL)
    assertEquals("", asSwirl.stages[2].water)
    // De vuelta a vertido: el último vertido anterior (40 g) más 50 g.
    assertEquals("90", asWait.setStageType(2, StageType.POUR).stages[2].water)
    assertEquals(StageType.POUR, asWait.setStageType(2, StageType.POUR).stages[2].type)
  }

  @Test
  fun `changing the type keeps the other fields and an unchanged type touches nothing`() {
    val form = filled()
    val changed = form.setStageType(0, StageType.SWIRL)
    assertEquals(form.stages[0].copy(type = StageType.SWIRL, water = ""), changed.stages[0])
    assertEquals(form, form.setStageType(0, StageType.POUR))
    assertEquals(form, form.setStageType(99, StageType.WAIT))
  }

  @Test
  fun `turning the first step into a pour proposes 50 g when no pour precedes it`() {
    val form = RecipeEditForm(dose = "15", name = "x").copy(
      stages = listOf(StageForm(start = "0:00", duration = "5", type = StageType.SWIRL), StageForm(start = "0:05", water = "40", duration = "10")),
    )
    assertEquals("50", form.setStageType(0, StageType.POUR).stages[0].water)
  }

  @Test
  fun `turning the only pour into a wait reports NO_POUR`() {
    val form = RecipeEditForm(dose = "15", name = "x").setStageType(0, StageType.WAIT)
    assertEquals(FieldError.NO_POUR, form.errors().general)
    assertFalse(form.isValid)
  }

  @Test
  fun `add stage is disabled with twenty stages`() {
    var form = RecipeEditForm()
    repeat(19) { form = form.addStage() }
    assertEquals(20, form.stages.size)
    assertFalse(form.canAddStage)
    assertEquals(form, form.addStage())
    assertEquals(FieldError.STAGE_COUNT.takeIf { false }, form.errors().general)
  }

  @Test
  fun `remove stage is disabled with a single stage`() {
    val one = RecipeEditForm()
    assertFalse(one.canRemoveStage)
    assertEquals(one, one.removeStage(0))
    val five = filled()
    assertEquals(4, five.removeStage(1).stages.size)
    assertEquals(listOf("Bloom", "2.º vertido", "", "3.er vertido"), five.removeStage(1).stages.map { it.name })
  }

  /** Bloom 0:00-0:10 hasta 50 g, hueco de 20 s, vertido 0:30-0:45 hasta 150 g y remover 0:45-0:50. */
  private fun threeStages() = RecipeEditForm(
    name = "Prueba",
    dose = "15",
    stages = listOf(
      StageForm(name = "Bloom", start = "0:00", water = "50", duration = "10"),
      StageForm(name = "Vertido", start = "0:30", water = "150", duration = "15"),
      StageForm(name = "Remover", start = "0:45", duration = "5", type = StageType.SWIRL),
    ),
  )

  @Test
  fun `the first stage cannot move up and the last cannot move down`() {
    val form = threeStages()
    assertFalse(form.canMoveStageUp(0))
    assertTrue(form.canMoveStageUp(2))
    assertTrue(form.canMoveStageDown(0))
    assertFalse(form.canMoveStageDown(2))
    assertEquals(form, form.moveStageUp(0))
    assertEquals(form, form.moveStageDown(2))
    assertEquals(form, form.moveStageUp(5))
    val one = RecipeEditForm()
    assertFalse(one.canMoveStageUp(0))
    assertFalse(one.canMoveStageDown(0))
  }

  @Test
  fun `moving a stage keeps durations and leaves the gaps in place`() {
    val moved = threeStages().moveStageUp(2)
    assertEquals(listOf("Bloom", "Remover", "Vertido"), moved.stages.map { it.name })
    // El hueco de 20 s sigue tras el primer paso: el remover pasa a 0:30-0:35 y el vertido a 0:35-0:50.
    assertEquals(listOf("0:00", "0:30", "0:35"), moved.stages.map { it.start })
    assertEquals(listOf("10", "5", "15"), moved.stages.map { it.duration })
    assertEquals(50_000L, moved.totalDurationMs())
    assertFalse(moved.errors().any)
  }

  @Test
  fun `moving pours keeps the grams of each pour and the total water`() {
    val moved = threeStages().moveStageDown(0)
    assertEquals(listOf("Vertido", "Bloom", "Remover"), moved.stages.map { it.name })
    // El vertido echaba 100 g y el bloom 50 g: ahora hasta 100 g y luego hasta 150 g.
    assertEquals(listOf("100", "150", ""), moved.stages.map { it.water })
    assertEquals(listOf("0:00", "0:35", "0:45"), moved.stages.map { it.start })
    assertEquals(150.0, moved.totalWaterG()!!, 0.0)
    assertFalse(moved.errors().any)
  }

  @Test
  fun `moving with decimals does not drift`() {
    val form = RecipeEditForm(
      dose = "15",
      stages = listOf(
        StageForm(start = "0:00", water = "40,1", duration = "10"),
        StageForm(start = "0:10", water = "100,3", duration = "10"),
      ),
    )
    assertEquals(listOf("60.2", "100.3"), form.moveStageUp(1).stages.map { it.water })
  }

  @Test
  fun `moving with an unreadable field moves the stage without recalculating it`() {
    val form = threeStages().let { it.updateStage(1, it.stages[1].copy(start = "abc")) }
    val moved = form.moveStageUp(2)
    assertEquals(listOf("0:00", "0:45", "abc"), moved.stages.map { it.start })
    assertEquals(listOf("50", "", "150"), moved.stages.map { it.water })
    val badWater = threeStages().let { it.updateStage(1, it.stages[1].copy(water = "x")) }
    assertEquals(listOf("x", "50", ""), badWater.moveStageDown(0).stages.map { it.water })
  }

  @Test
  fun `a stage added at the end can be moved into the middle`() {
    var form = threeStages().addStage()
    form = form.setStageType(3, StageType.WAIT).let { it.updateStage(3, it.stages[3].copy(name = "Espera", duration = "30")) }
    form = form.moveStageUp(3).moveStageUp(2)
    assertEquals(listOf("Bloom", "Espera", "Vertido", "Remover"), form.stages.map { it.name })
    assertEquals(listOf("0:00", "0:30", "1:00", "1:15"), form.stages.map { it.start })
    assertEquals(listOf("50", "", "150", ""), form.stages.map { it.water })
    assertFalse(form.errors().any)
  }

  @Test
  fun `author and source are optional`() {
    val recipe = filled().toRecipe()!!
    assertNull(recipe.author)
    assertNull(recipe.sourceUrl)
    assertEquals("", RecipeEditForm().author)
    assertEquals("", RecipeEditForm().sourceUrl)
    // Solo espacios cuenta como vacío.
    val blank = filled().copy(author = "  ", sourceUrl = "   ").toRecipe()!!
    assertNull(blank.author)
    assertNull(blank.sourceUrl)
  }

  @Test
  fun `an author over the limit is an error`() {
    assertNull(filled().copy(author = "a".repeat(100)).errors().author)
    val tooLong = filled().copy(author = "a".repeat(101))
    assertEquals(FieldError.AUTHOR_TOO_LONG, tooLong.errors().author)
    assertTrue(tooLong.errors().any)
    assertNull(tooLong.toRecipe())
  }

  @Test
  fun `an invalid source is an error and http or https are valid`() {
    for (valid in listOf("http://example.com/a", "https://example.com/a", "HTTPS://Example.com", "  https://example.com  ")) {
      assertNull(valid, filled().copy(sourceUrl = valid).errors().sourceUrl)
    }
    for (invalid in listOf("example.com", "ftp://example.com", "javascript:alert(1)", "https://", "https://a b.com", "https://example.com/" + "a".repeat(500))) {
      assertEquals(invalid, FieldError.SOURCE_URL_INVALID, filled().copy(sourceUrl = invalid).errors().sourceUrl)
    }
    assertNull(filled().copy(sourceUrl = "ftp://example.com").toRecipe())
  }

  @Test
  fun `author and source round trip through the form`() {
    val recipe = v60Classic().copy(author = "Némo Pop", sourceUrl = "https://example.com/nemo")
    val form = RecipeEditForm.from(recipe)
    assertEquals("Némo Pop", form.author)
    assertEquals("https://example.com/nemo", form.sourceUrl)
    val back = form.toRecipe()!!
    assertEquals("Némo Pop", back.author)
    assertEquals("https://example.com/nemo", back.sourceUrl)
  }

  @Test
  fun `the catalog key is kept when saving`() {
    val form = filled()
    assertEquals("nemo_v60", form.toRecipe(id = 7, catalogKey = "nemo_v60")!!.catalogKey)
    assertNull(form.toRecipe(id = 7)!!.catalogKey)
    assertNull(form.toRecipe()!!.builtInKey)
  }

  @Test
  fun `type and instruction survive the round trip and a wait leaves the water empty`() {
    val form = filled()
    assertEquals(listOf(StageType.POUR, StageType.WAIT, StageType.POUR, StageType.WAIT, StageType.POUR), form.stages.map { it.type })
    assertEquals(listOf("40", "", "150", "", "250"), form.stages.map { it.water })
    assertEquals(listOf("i1", "i2", "i3", "i4", "i5"), form.stages.map { it.instruction })
    val recipe = form.toRecipe()!!
    assertEquals(listOf("i1", "i2", "i3", "i4", "i5"), recipe.stages.map { it.instruction })
    assertEquals(listOf(40.0, 40.0, 150.0, 150.0, 250.0), recipe.stages.map { it.targetWaterG })
  }

  @Test
  fun `a wait with the water field empty is valid and the water is not asked`() {
    val form = RecipeEditForm(dose = "15", name = "x").let {
      it.copy(stages = listOf(StageForm(start = "0:00", water = "40", duration = "10"), StageForm(start = "0:10", water = "", duration = "30", type = StageType.WAIT)))
    }
    assertNull(form.errors().stages[1].water)
    assertTrue(form.isValid)
    assertEquals(40.0, form.toRecipe()!!.stages[1].targetWaterG, 0.0)
  }

  @Test
  fun `changing a pour to a swirl derives its water from the previous pour`() {
    val form = RecipeEditForm(dose = "15", name = "x").let {
      it.copy(stages = listOf(StageForm(start = "0:00", water = "40", duration = "10"), StageForm(start = "0:10", water = "999", duration = "5", type = StageType.SWIRL)))
    }
    assertNull(form.errors().stages[1].water)
    assertEquals(40.0, form.toRecipe()!!.stages[1].targetWaterG, 0.0)
  }

  @Test
  fun `a form with no pour reports NO_POUR and an instruction of 201 characters reports its field`() {
    val noPour = RecipeEditForm(dose = "15", name = "x").copy(
      stages = listOf(StageForm(start = "0:00", duration = "10", type = StageType.WAIT)),
    )
    assertEquals(FieldError.NO_POUR, noPour.errors().general)
    assertNull(noPour.toRecipe())
    val long = filled().let { it.updateStage(0, it.stages[0].copy(instruction = "a".repeat(201))) }
    assertEquals(FieldError.INSTRUCTION_TOO_LONG, long.errors().stages[0].instruction)
    val ok = filled().let { it.updateStage(0, it.stages[0].copy(instruction = "a".repeat(200))) }
    assertNull(ok.errors().stages[0].instruction)
  }

  @Test
  fun `dirty compares with the initial form`() {
    val initial = filled()
    assertFalse(initial.isDirty(initial))
    assertTrue(initial.copy(notes = "x").isDirty(initial))
  }

  @Test
  fun `texts are trimmed and empty ones become null, other keeps its text only with method other`() {
    val form = filled().copy(name = "  Mi receta ", grind = GrindChoice.None, notes = " Vierte despacio ", method = BrewMethod.V60, methodOther = "x")
    val recipe = form.toRecipe()!!
    assertEquals("Mi receta", recipe.name)
    assertNull(recipe.grind)
    assertEquals("Vierte despacio", recipe.notes)
    assertNull(recipe.methodOther)
    val other = form.copy(method = BrewMethod.OTHER, methodOther = " Clever ").toRecipe()!!
    assertEquals("Clever", other.methodOther)
  }

  @Test
  fun `live water and ratio`() {
    val form = filled()
    assertEquals(250.0, form.totalWaterG()!!, 0.0)
    assertEquals(250.0 / 15, form.ratio()!!, 1e-9)
    assertNull(form.copy(dose = "").ratio())
    assertNull(form.updateStage(4, form.stages[4].copy(water = "x")).ratio())
    // Un paso de espera al final no cuenta: el total es el del último vertido.
    val endsInWait = form.addStage().let { it.updateStage(5, it.stages[5].copy(type = StageType.WAIT, water = "")) }
    assertEquals(250.0, endsInWait.totalWaterG()!!, 0.0)
  }

  @Test
  fun `a draft without a dose leaves the field empty`() {
    val recipe: Recipe = v60Classic().copy(doseG = 0.0, localizedNames = false, builtInKey = null)
    val form = RecipeEditForm.from(RecipeDraft(recipe, listOf(Adjustment.MissingDose)))
    assertEquals("", form.dose)
    assertEquals(FieldError.DOSE_INVALID, form.errors().dose)
    assertNotNull(RecipeEditForm.from(RecipeDraft(recipe.copy(doseG = 15.0), emptyList())).toRecipe())
  }

  @Test
  fun `temperature is optional`() {
    assertNull(filled().errors().temp)
    assertEquals(93.5, filled().copy(waterTemp = "93,5").toRecipe()!!.waterTempC!!, 0.0)
    assertNull(filled().copy(waterTemp = "").toRecipe()!!.waterTempC)
  }

  // --- Molienda (SPEC-006) ---

  private val orphan = GrindSetting(null, 30.0, "Chestnut S3 · 30 clics")

  @Test
  fun `choosing a grinder leaves the setting null and the same grinder keeps it`() {
    val form = filled().copy(grind = GrindChoice.Live(1, 20.0))
    assertEquals(GrindChoice.Live(2, null), form.withGrinder(2).grind)
    assertEquals(GrindChoice.Live(1, 20.0), form.withGrinder(1).grind)
    assertEquals(GrindChoice.Live(3, null), filled().withGrinder(3).grind)
  }

  @Test
  fun `no grinder clears the choice`() {
    assertEquals(GrindChoice.None, filled().copy(grind = GrindChoice.Live(1, 20.0)).withGrinder(null).grind)
  }

  @Test
  fun `an orphan is kept until a grinder is chosen and then disappears`() {
    val form = RecipeEditForm.from(v60Classic().copy(grind = orphan))
    assertEquals(GrindChoice.Orphan(orphan), form.grind)
    assertEquals(orphan, form.toRecipe(id = 1)!!.grind)
    assertEquals(GrindChoice.Live(4, null), form.withGrinder(4).grind)
    assertEquals(GrindChoice.None, form.withGrinder(null).grind)
    // Fijar un valor sin molino vivo no hace nada.
    assertEquals(form, form.withGrindValue(10.0))
  }

  @Test
  fun `the grind value is set on the live grinder and round trips with its id`() {
    val form = filled().withGrinder(5).withGrindValue(21.0)
    assertEquals(GrindChoice.Live(5, 21.0), form.grind)
    assertEquals(GrindSetting(5, 21.0, null), form.toRecipe(id = 1)!!.grind)
    assertEquals(GrindChoice.Live(5, 21.0), RecipeEditForm.from(form.toRecipe(id = 1)!!.copy(grind = GrindSetting(5, 21.0, "x"))).grind)
  }

  @Test
  fun `the live total time is the end of the last step, gaps included`() {
    val one = RecipeEditForm(stages = listOf(StageForm(start = "0:00", water = "50", duration = "10")))
    assertEquals(10_000L, one.totalDurationMs())
    val two = one.copy(stages = one.stages + StageForm(start = "0:30", water = "100", duration = "20"))
    assertEquals(50_000L, two.totalDurationMs())
    // Cambiar una duración desplaza el resto de pasos y el total.
    val longer = two.updateStage(0, two.stages[0].copy(duration = "20"))
    assertEquals("0:40", longer.stages[1].start)
    assertEquals(60_000L, longer.totalDurationMs())
    // Un paso que acaba antes que el anterior no recorta el total.
    val shorter = two.copy(stages = two.stages + StageForm(start = "0:05", water = "", duration = "1", type = StageType.WAIT))
    assertEquals(50_000L, shorter.totalDurationMs())
  }

  @Test
  fun `the live total time is null while a start or a duration cannot be read`() {
    val form = RecipeEditForm(
      stages = listOf(
        StageForm(start = "0:00", water = "50", duration = "10"),
        StageForm(start = "0:20", water = "100", duration = "10"),
      ),
    )
    assertEquals(30_000L, form.totalDurationMs())
    for (bad in listOf("1:7", "")) {
      assertNull("inicio '$bad'", form.updateStage(1, form.stages[1].copy(start = bad)).totalDurationMs())
    }
    for (bad in listOf("abc", "")) {
      assertNull("duración '$bad'", form.updateStage(1, form.stages[1].copy(duration = bad)).totalDurationMs())
    }
    // Al corregirlo, vuelve.
    val broken = form.updateStage(1, form.stages[1].copy(start = "1:7"))
    assertNull(broken.totalDurationMs())
    assertEquals(40_000L, broken.updateStage(1, broken.stages[1].copy(start = "0:30")).totalDurationMs())
  }

  @Test
  fun `changing a step to an action empties the water and back to a pour proposes the last pour plus 50 g`() {
    val form = RecipeEditForm(
      stages = listOf(
        StageForm(start = "0:00", water = "50", duration = "10"),
        StageForm(start = "0:10", water = "100", duration = "10"),
      ),
    )
    val action = form.setStageType(1, StageType.ACTION)
    assertEquals(StageType.ACTION, action.stages[1].type)
    assertEquals("", action.stages[1].water)
    val back = action.setStageType(1, StageType.POUR)
    assertEquals("100", back.stages[1].water)
  }

  @Test
  fun `an action round trips with its instruction and without water`() {
    val recipe = Recipe(
      name = "AeroPress",
      method = BrewMethod.AEROPRESS,
      doseG = 15.0,
      stages = listOf(
        RecipeStage(null, 0, 200.0, 10_000),
        RecipeStage("Tapa", 10_000, 200.0, 5_000, StageType.ACTION, "Pon la tapa"),
      ),
    )
    val form = RecipeEditForm.from(recipe)
    assertEquals(StageType.ACTION, form.stages[1].type)
    assertEquals("", form.stages[1].water)
    assertEquals("Pon la tapa", form.stages[1].instruction)
    assertEquals(recipe, form.toRecipe())
  }

  // --- Espresso (SPEC-015) ---

  private fun espressoForm() = RecipeEditForm(
    name = "Espresso 1:2",
    method = BrewMethod.ESPRESSO,
    dose = "18",
    yield = "36",
    shotTimeMin = "25",
    shotTimeMax = "30",
  )

  @Test
  fun `an espresso form builds a recipe without stages`() {
    val form = espressoForm()
    assertTrue(form.isValid)
    val recipe = form.toRecipe()!!
    assertTrue(recipe.stages.isEmpty())
    assertEquals(36.0, recipe.yieldG!!, 0.0)
    assertEquals(25, recipe.shotTimeMinS)
    assertEquals(30, recipe.shotTimeMaxS)
    assertEquals(36.0, recipe.totalWaterG, 0.0)
    // Los datos del formulario de filtrado no cuentan: el paso por defecto no genera errores ni pasos.
    assertEquals(36.0, form.totalWaterG()!!, 0.0)
    assertEquals(2.0, form.ratio()!!, 1e-9)
    assertNull(form.totalDurationMs())
    // Sin rango de tiempo también vale.
    val noTimes = form.copy(shotTimeMin = "", shotTimeMax = "").toRecipe()!!
    assertNull(noTimes.shotTimeMinS)
    assertNull(noTimes.shotTimeMaxS)
    // Y vuelve a abrirse igual.
    assertEquals(form, RecipeEditForm.from(recipe).copy(stages = form.stages))
  }

  @Test
  fun `switching to espresso with stages loses data`() {
    val form = filled()
    assertTrue(form.losesDataSwitchingTo(BrewMethod.ESPRESSO))
    val switched = form.withMethod(BrewMethod.ESPRESSO)
    assertTrue(switched.isEspresso)
    assertEquals(DEFAULT_STAGES, switched.stages)
    // Dentro del mismo formato no se pierde nada.
    assertFalse(form.losesDataSwitchingTo(BrewMethod.CHEMEX))
    assertFalse(form.losesDataSwitchingTo(null))
    assertEquals(BrewMethod.CHEMEX, form.withMethod(BrewMethod.CHEMEX).method)
    assertEquals(form.stages, form.withMethod(BrewMethod.CHEMEX).stages)
  }

  @Test
  fun `switching to espresso with the default stage does not`() {
    val form = RecipeEditForm(name = "x", method = BrewMethod.V60)
    assertFalse(form.losesDataSwitchingTo(BrewMethod.ESPRESSO))
    assertFalse(RecipeEditForm().losesDataSwitchingTo(BrewMethod.ESPRESSO))
    assertTrue(form.withMethod(BrewMethod.ESPRESSO).isEspresso)
  }

  @Test
  fun `switching back to filter clears yield and times`() {
    val form = espressoForm()
    assertTrue(form.losesDataSwitchingTo(BrewMethod.V60))
    val switched = form.withMethod(BrewMethod.V60)
    assertEquals("", switched.yield)
    assertEquals("", switched.shotTimeMin)
    assertEquals("", switched.shotTimeMax)
    assertFalse(switched.isEspresso)
    // Sin nada escrito no se pierde nada.
    assertFalse(RecipeEditForm(method = BrewMethod.ESPRESSO).losesDataSwitchingTo(BrewMethod.V60))
    // A "sin método" también es el formato de filtrado.
    assertTrue(form.losesDataSwitchingTo(null))
    assertFalse(form.withMethod(null).isEspresso)
  }

  @Test
  fun `a legacy espresso recipe opens with its last pour as yield and no stages`() {
    val legacy = v60Classic().copy(method = BrewMethod.ESPRESSO)
    val form = RecipeEditForm.from(legacy)

    assertTrue(form.isEspresso)
    assertTrue(form.legacyEspresso)
    assertEquals(legacy.totalWaterG, form.totalWaterG()!!, 0.0)
    assertEquals("", form.shotTimeMin)
    // Sin pasos al construir la receta; con 250 g de rendimiento el formulario aún no vale (tope 150 g) y marca el campo.
    assertEquals(FieldError.YIELD_INVALID, form.errors().yield)
    val fixed = form.copy(yield = "36", dose = "18").toRecipe()!!
    assertTrue(fixed.stages.isEmpty())
    assertEquals(36.0, fixed.yieldG!!, 0.0)
    // Una receta de espresso nueva no es heredada.
    assertFalse(RecipeEditForm.from(fixed).legacyEspresso)
    // Cambiar a filtrado quita el aviso.
    assertFalse(form.withMethod(BrewMethod.V60).legacyEspresso)
  }

  @Test
  fun `espresso field errors map to their fields`() {
    val ok = espressoForm()
    assertFalse(ok.errors().any)

    assertEquals(FieldError.YIELD_INVALID, ok.copy(yield = "").errors().yield)
    assertEquals(FieldError.YIELD_INVALID, ok.copy(yield = "4,9").errors().yield)
    assertEquals(FieldError.YIELD_INVALID, ok.copy(yield = "151").errors().yield)
    assertEquals(FieldError.YIELD_INVALID, ok.copy(yield = "abc").errors().yield)
    assertNull(ok.copy(yield = "5").errors().yield)
    assertNull(ok.copy(yield = "150").errors().yield)

    // Los dos tiempos o ninguno; de 5 a 120 s y mín <= máx.
    for (times in listOf("25" to "", "" to "30", "30" to "25", "4" to "30", "25" to "121", "abc" to "abc", "abc" to "", "2.5" to "30")) {
      assertEquals(times.toString(), FieldError.SHOT_TIME_INVALID, ok.copy(shotTimeMin = times.first, shotTimeMax = times.second).errors().shotTime)
    }
    assertNull(ok.copy(shotTimeMin = "5", shotTimeMax = "120").errors().shotTime)
    assertNull(ok.copy(shotTimeMin = "30", shotTimeMax = "30").errors().shotTime)

    // La dosis tiene su propio rango y su propio error.
    assertEquals(FieldError.ESPRESSO_DOSE_INVALID, ok.copy(dose = "31").errors().dose)
    assertEquals(FieldError.ESPRESSO_DOSE_INVALID, ok.copy(dose = "4").errors().dose)
    assertNull(ok.copy(dose = "30").errors().dose)
    assertEquals(FieldError.DOSE_INVALID, ok.copy(method = BrewMethod.V60, dose = "0").errors().dose)

    // Los errores de espresso no aparecen en un filtrado aunque queden textos.
    val filter = filled().copy(yield = "abc", shotTimeMin = "abc")
    assertNull(filter.errors().yield)
    assertNull(filter.errors().shotTime)
    assertTrue(filter.isValid)
    assertNull(filter.toRecipe()!!.yieldG)
    assertNull(filter.toRecipe()!!.shotTimeMinS)
  }

  @Test
  fun `the totals line says yield in an espresso`() {
    // Un espresso habla de rendimiento, con o sin ratio, y no tiene tiempo total.
    assertEquals(R.string.recipe_edit_totals_espresso, recipeTotalsRes(espresso = true, ratio = true, time = false))
    assertEquals(R.string.recipe_edit_totals_yield, recipeTotalsRes(espresso = true, ratio = false, time = false))
    val form = RecipeEditForm.from(v60Classic()).withMethod(BrewMethod.ESPRESSO).copy(dose = "18", yield = "36")
    assertEquals(36.0, form.totalWaterG()!!, 1e-9)
    assertEquals(2.0, form.ratio()!!, 1e-9)
    assertNull(form.totalDurationMs())
    // Las cuatro del filtrado no cambian.
    assertEquals(R.string.recipe_edit_totals_time, recipeTotalsRes(espresso = false, ratio = true, time = true))
    assertEquals(R.string.recipe_edit_totals, recipeTotalsRes(espresso = false, ratio = true, time = false))
    assertEquals(R.string.recipe_edit_totals_water_time, recipeTotalsRes(espresso = false, ratio = false, time = true))
    assertEquals(R.string.recipe_edit_totals_water, recipeTotalsRes(espresso = false, ratio = false, time = false))
  }
}
