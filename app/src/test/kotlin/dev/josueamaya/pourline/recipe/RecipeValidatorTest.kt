package dev.josueamaya.pourline.recipe

import dev.josueamaya.pourline.history.BrewMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecipeValidatorTest {
  private fun valid() = recipeOf(stage(0, 40.0, 10), stage(45, 150.0, 20))

  private fun errors(recipe: Recipe) = RecipeValidator.validate(recipe)

  @Test
  fun `a good recipe has no errors`() {
    assertTrue(errors(valid()).isEmpty())
  }

  @Test
  fun `the name is required once trimmed`() {
    assertTrue(errors(valid().copy(name = "")).contains(RecipeError.NameRequired))
    assertTrue(errors(valid().copy(name = "   ")).contains(RecipeError.NameRequired))
    assertTrue(errors(valid().copy(name = " V60 ")).isEmpty())
  }

  @Test
  fun `the dose goes from 5 to 60 g with one decimal at most`() {
    assertTrue(errors(valid().copy(doseG = 5.0)).isEmpty())
    assertTrue(errors(valid().copy(doseG = 60.0)).isEmpty())
    assertTrue(errors(valid().copy(doseG = 16.4)).isEmpty())
    assertEquals(listOf(RecipeError.DoseInvalid), errors(valid().copy(doseG = 4.9)))
    assertEquals(listOf(RecipeError.DoseInvalid), errors(valid().copy(doseG = 60.1)))
    assertEquals(listOf(RecipeError.DoseInvalid), errors(valid().copy(doseG = 15.25)))
    assertEquals(listOf(RecipeError.DoseInvalid), errors(valid().copy(doseG = Double.NaN)))
  }

  @Test
  fun `from 1 to 20 stages`() {
    assertEquals(listOf(RecipeError.StageCountInvalid), errors(valid().copy(stages = emptyList())))
    val twenty = (0 until 20).map { stage(it * 30, 40.0 + it * 10, 10) }
    assertTrue(errors(valid().copy(stages = twenty)).isEmpty())
    val twentyOne = (0 until 21).map { stage(it * 30, 40.0 + it * 10, 10) }
    assertEquals(listOf(RecipeError.StageCountInvalid), errors(valid().copy(stages = twentyOne)))
  }

  @Test
  fun `a recipe needs at least one pour`() {
    assertEquals(
      listOf(RecipeError.NoPour),
      errors(recipeOf(stage(0, 0.0, 10, type = StageType.WAIT))),
    )
    assertEquals(
      listOf(RecipeError.NoPour),
      errors(recipeOf(stage(0, 0.0, 10, type = StageType.SWIRL), stage(10, 0.0, 10, type = StageType.WAIT))),
    )
  }

  @Test
  fun `water only grows between pours and a wait with the same total is valid`() {
    assertTrue(
      errors(recipeOf(stage(0, 40.0, 10), stage(10, 40.0, 30, type = StageType.WAIT), stage(40, 100.0, 10))).isEmpty(),
    )
    assertTrue(
      errors(recipeOf(stage(0, 40.0, 10), stage(10, 0.0, 5, type = StageType.SWIRL), stage(15, 100.0, 10))).isEmpty(),
    )
    assertEquals(
      listOf(RecipeError.WaterNotIncreasing(2)),
      errors(recipeOf(stage(0, 40.0, 10), stage(10, 40.0, 30, type = StageType.WAIT), stage(40, 40.0, 10))),
    )
  }

  @Test
  fun `the instruction has 200 characters at most`() {
    assertTrue(errors(recipeOf(stage(0, 40.0, 10, instruction = "a".repeat(200)))).isEmpty())
    assertEquals(
      listOf(RecipeError.InstructionTooLong(0)),
      errors(recipeOf(stage(0, 40.0, 10, instruction = "a".repeat(201)))),
    )
  }

  @Test
  fun `the duration depends on the type, a wait goes up to 600 s`() {
    val pour = stage(0, 40.0, 10)
    fun waitOf(seconds: Long) = RecipeStage(null, 10_000, 40.0, seconds * 1_000, StageType.WAIT)
    fun swirlOf(seconds: Long) = RecipeStage(null, 10_000, 40.0, seconds * 1_000, StageType.SWIRL)
    assertTrue(errors(recipeOf(pour, waitOf(600))).isEmpty())
    assertEquals(listOf(RecipeError.DurationOutOfRange(1)), errors(recipeOf(pour, waitOf(601))))
    assertEquals(listOf(RecipeError.DurationOutOfRange(1)), errors(recipeOf(pour, waitOf(0))))
    assertTrue(errors(recipeOf(pour, swirlOf(120))).isEmpty())
    assertEquals(listOf(RecipeError.DurationOutOfRange(1)), errors(recipeOf(pour, swirlOf(121))))
  }

  @Test
  fun `a swirl that starts before the previous pour ends overlaps`() {
    assertEquals(
      listOf(RecipeError.StartOverlaps(1)),
      errors(recipeOf(stage(0, 40.0, 10), stage(5, 40.0, 5, type = StageType.SWIRL))),
    )
  }

  @Test
  fun `accumulated water is positive, strictly increasing and at most 1000 g`() {
    assertEquals(listOf(RecipeError.WaterOutOfRange(0)), errors(recipeOf(stage(0, 0.0, 10))))
    assertTrue(errors(recipeOf(stage(0, 0.1, 10))).isEmpty())
    assertTrue(errors(recipeOf(stage(0, 1000.0, 10))).isEmpty())
    assertEquals(listOf(RecipeError.WaterOutOfRange(0)), errors(recipeOf(stage(0, 1000.1, 10))))
    assertEquals(
      listOf(RecipeError.WaterNotIncreasing(1)),
      errors(recipeOf(stage(0, 100.0, 10), stage(30, 100.0, 10))),
    )
    assertEquals(
      listOf(RecipeError.WaterNotIncreasing(1)),
      errors(recipeOf(stage(0, 100.0, 10), stage(30, 90.0, 10))),
    )
  }

  @Test
  fun `the first stage starts at 0 or later and each one at the end of the previous or later`() {
    assertEquals(listOf(RecipeError.StartNegative(0)), errors(recipeOf(RecipeStage(null, -1, 40.0, 10_000))))
    assertTrue(errors(recipeOf(stage(0, 40.0, 10), stage(10, 80.0, 10))).isEmpty()) // justo al terminar
    assertEquals(
      listOf(RecipeError.StartOverlaps(1)),
      errors(recipeOf(stage(0, 40.0, 10), RecipeStage(null, 9_999, 80.0, 10_000))),
    )
  }

  @Test
  fun `the pour lasts from 1 to 120 s`() {
    assertEquals(listOf(RecipeError.DurationOutOfRange(0)), errors(recipeOf(RecipeStage(null, 0, 40.0, 999))))
    assertTrue(errors(recipeOf(RecipeStage(null, 0, 40.0, 1_000))).isEmpty())
    assertTrue(errors(recipeOf(RecipeStage(null, 0, 40.0, 120_000))).isEmpty())
    assertEquals(listOf(RecipeError.DurationOutOfRange(0)), errors(recipeOf(RecipeStage(null, 0, 40.0, 120_001))))
  }

  @Test
  fun `the last stage must start before 10 minutes`() {
    assertTrue(errors(recipeOf(RecipeStage(null, 599_999, 40.0, 10_000))).isEmpty())
    assertEquals(listOf(RecipeError.LastStartTooLate), errors(recipeOf(RecipeStage(null, 600_000, 40.0, 10_000))))
  }

  @Test
  fun `the temperature is optional, from 0 to 100 with one decimal`() {
    assertTrue(errors(valid().copy(waterTempC = null)).isEmpty())
    assertTrue(errors(valid().copy(waterTempC = 0.0)).isEmpty())
    assertTrue(errors(valid().copy(waterTempC = 100.0)).isEmpty())
    assertTrue(errors(valid().copy(waterTempC = 93.5)).isEmpty())
    assertEquals(listOf(RecipeError.TempInvalid), errors(valid().copy(waterTempC = -0.1)))
    assertEquals(listOf(RecipeError.TempInvalid), errors(valid().copy(waterTempC = 100.1)))
    assertEquals(listOf(RecipeError.TempInvalid), errors(valid().copy(waterTempC = 93.45)))
  }

  @Test
  fun `the method does not matter`() {
    assertTrue(errors(valid().copy(method = null)).isEmpty())
    assertTrue(errors(valid().copy(method = BrewMethod.OTHER, methodOther = null)).isEmpty())
  }

  @Test
  fun `an action lasts from 1 to 120 s`() {
    val pour = stage(0, 40.0, 10)
    fun actionOf(seconds: Long) = RecipeStage(null, 10_000, 40.0, seconds * 1_000, StageType.ACTION)
    assertTrue(errors(recipeOf(pour, actionOf(1))).isEmpty())
    assertTrue(errors(recipeOf(pour, actionOf(120))).isEmpty())
    assertEquals(listOf(RecipeError.DurationOutOfRange(1)), errors(recipeOf(pour, actionOf(0))))
    assertEquals(listOf(RecipeError.DurationOutOfRange(1)), errors(recipeOf(pour, actionOf(121))))
  }

  @Test
  fun `a recipe with only actions, or with actions and waits, has no pour`() {
    assertEquals(listOf(RecipeError.NoPour), errors(recipeOf(stage(0, 0.0, 10, type = StageType.ACTION))))
    assertEquals(
      listOf(RecipeError.NoPour),
      errors(recipeOf(stage(0, 0.0, 10, type = StageType.ACTION), stage(10, 0.0, 10, type = StageType.WAIT))),
    )
  }

  @Test
  fun `an action without instruction is valid`() {
    val recipe = recipeOf(stage(0, 40.0, 10), stage(10, 40.0, 5, type = StageType.ACTION, instruction = null))
    assertTrue(errors(recipe).isEmpty())
    assertTrue(errors(aeroPressWithActions()).isEmpty())
  }

  @Test
  fun `an action that starts before the previous step ends overlaps`() {
    assertEquals(
      listOf(RecipeError.StartOverlaps(1)),
      errors(recipeOf(stage(0, 40.0, 10), stage(5, 40.0, 5, type = StageType.ACTION))),
    )
  }

  @Test
  fun `an author longer than the limit is rejected`() {
    assertTrue(errors(valid().copy(author = "a".repeat(RecipeValidator.MAX_AUTHOR))).isEmpty())
    assertEquals(listOf(RecipeError.AuthorTooLong), errors(valid().copy(author = "a".repeat(RecipeValidator.MAX_AUTHOR + 1))))
    assertTrue(errors(valid().copy(author = "  ${"a".repeat(RecipeValidator.MAX_AUTHOR)}  ")).isEmpty())
  }

  @Test
  fun `a source url must be http or https with a host and no spaces`() {
    listOf(
      "http://a.b", "HTTPS://a.b/c", "https://a.b/c?d=e#f", " https://a.b ",
      // Hosts que `java.net.URI` no reconoce como nombre de servidor: no ASCII, con guion bajo, IPv6 con puerto.
      "https://café-ejemplo.com/receta", "https://my_blog.example.com/v60", "http://[::1]:8080/x", "https://ana@my_blog.example.com:8443/v60",
    ).forEach {
      assertTrue(it, RecipeValidator.isValidSourceUrl(it))
      assertTrue(it, errors(valid().copy(sourceUrl = it)).isEmpty())
    }
    listOf(
      "ftp://a.b", "https://", "https://a b", "a.b", "https:a.b", "x".repeat(10), "https://a.b/" + "x".repeat(500),
      "https:///x", "https://:80/x", "https://ana@/x", "https://[]/x", "ftp://my_blog.example.com",
    ).forEach {
      assertFalse(it, RecipeValidator.isValidSourceUrl(it))
      assertEquals(it, listOf(RecipeError.SourceUrlInvalid), errors(valid().copy(sourceUrl = it)))
    }
  }

  @Test
  fun `blank author and source are not errors`() {
    assertTrue(errors(valid().copy(author = "", sourceUrl = "")).isEmpty())
    assertTrue(errors(valid().copy(author = "   ", sourceUrl = "   ")).isEmpty())
    assertTrue(errors(valid().copy(author = null, sourceUrl = null)).isEmpty())
  }

  private fun espresso() = Recipe(
    name = "Espresso 1:2",
    method = BrewMethod.ESPRESSO,
    doseG = 18.0,
    stages = emptyList(),
    yieldG = 36.0,
    shotTimeMinS = 25,
    shotTimeMaxS = 30,
  )

  @Test
  fun `a valid espresso recipe has no errors`() {
    assertTrue(errors(espresso()).isEmpty())
    assertTrue(errors(espresso().copy(shotTimeMinS = null, shotTimeMaxS = null)).isEmpty())
    assertTrue(errors(espresso().copy(waterTempC = 93.0, notes = "Molienda fina")).isEmpty())
  }

  @Test
  fun `espresso dose must be 5 to 30 g with one decimal`() {
    assertTrue(errors(espresso().copy(doseG = 5.0)).isEmpty())
    assertTrue(errors(espresso().copy(doseG = 30.0)).isEmpty())
    assertEquals(listOf(RecipeError.DoseInvalid), errors(espresso().copy(doseG = 4.9)))
    assertEquals(listOf(RecipeError.DoseInvalid), errors(espresso().copy(doseG = 30.1)))
    assertEquals(listOf(RecipeError.DoseInvalid), errors(espresso().copy(doseG = 18.25)))
    // Un filtrado sigue admitiendo hasta 60 g.
    assertTrue(errors(valid().copy(doseG = 45.0)).isEmpty())
  }

  @Test
  fun `espresso yield is required and 5 to 150 g with one decimal`() {
    assertEquals(listOf(RecipeError.YieldInvalid), errors(espresso().copy(yieldG = null)))
    assertTrue(errors(espresso().copy(yieldG = 5.0)).isEmpty())
    assertTrue(errors(espresso().copy(yieldG = 150.0)).isEmpty())
    assertTrue(errors(espresso().copy(yieldG = 36.5)).isEmpty())
    assertEquals(listOf(RecipeError.YieldInvalid), errors(espresso().copy(yieldG = 4.9)))
    assertEquals(listOf(RecipeError.YieldInvalid), errors(espresso().copy(yieldG = 150.1)))
    assertEquals(listOf(RecipeError.YieldInvalid), errors(espresso().copy(yieldG = 36.25)))
    assertEquals(listOf(RecipeError.YieldInvalid), errors(espresso().copy(yieldG = Double.NaN)))
  }

  @Test
  fun `the shot time needs both ends and 5 ≤ min ≤ max ≤ 120`() {
    val bad = listOf(RecipeError.ShotTimeInvalid)
    assertEquals(bad, errors(espresso().copy(shotTimeMinS = 25, shotTimeMaxS = null)))
    assertEquals(bad, errors(espresso().copy(shotTimeMinS = null, shotTimeMaxS = 30)))
    assertEquals(bad, errors(espresso().copy(shotTimeMinS = 4, shotTimeMaxS = 30)))
    assertEquals(bad, errors(espresso().copy(shotTimeMinS = 25, shotTimeMaxS = 121)))
    assertEquals(bad, errors(espresso().copy(shotTimeMinS = 30, shotTimeMaxS = 25)))
    assertTrue(errors(espresso().copy(shotTimeMinS = 25, shotTimeMaxS = 25)).isEmpty())
    assertTrue(errors(espresso().copy(shotTimeMinS = 5, shotTimeMaxS = 120)).isEmpty())
  }

  @Test
  fun `an espresso recipe cannot have stages`() {
    val withStages = espresso().copy(stages = listOf(stage(0, 36.0, 25)))
    assertEquals(listOf(RecipeError.EspressoHasStages), errors(withStages))
  }

  @Test
  fun `a filter recipe cannot have espresso fields`() {
    val bad = listOf(RecipeError.EspressoFieldsOnFilter)
    assertEquals(bad, errors(valid().copy(yieldG = 36.0)))
    assertEquals(bad, errors(valid().copy(shotTimeMinS = 25, shotTimeMaxS = 30)))
    assertEquals(bad, errors(valid().copy(method = null, yieldG = 36.0)))
    assertTrue(errors(valid()).isEmpty())
  }
}
