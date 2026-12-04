package dev.josueamaya.pourline.recipe

import dev.josueamaya.pourline.history.BrewMethod

sealed interface RecipeError {
  data object NameRequired : RecipeError

  /** Fuera de 5-60 g o con más de un decimal. */
  data object DoseInvalid : RecipeError

  /** Menos de 1 o más de 20 pasos. */
  data object StageCountInvalid : RecipeError

  /** Ningún paso es de tipo `POUR`. */
  data object NoPour : RecipeError

  /** Fuera de 0-100 °C o con más de un decimal. */
  data object TempInvalid : RecipeError

  /** Inicio de la última etapa a las 10:00 o después. */
  data object LastStartTooLate : RecipeError

  /** Autor de más de [RecipeValidator.MAX_AUTHOR] caracteres. */
  data object AuthorTooLong : RecipeError

  /** Fuente no vacía que no es una URL `http(s)://` válida (ver [RecipeValidator.isValidSourceUrl]). */
  data object SourceUrlInvalid : RecipeError

  /** Espresso (SPEC-015): rendimiento ausente, fuera de 5-150 g o con más de un decimal. */
  data object YieldInvalid : RecipeError

  /** Espresso: rango de tiempo con un solo extremo, o sin cumplir `5 ≤ mín ≤ máx ≤ 120` s. */
  data object ShotTimeInvalid : RecipeError

  /** Espresso: la receta no puede tener pasos. */
  data object EspressoHasStages : RecipeError

  /** Una receta que no es de espresso con rendimiento o rango de tiempo. */
  data object EspressoFieldsOnFilter : RecipeError

  sealed interface StageError : RecipeError {
    val index: Int
  }

  data class StartNegative(override val index: Int) : StageError

  /** Empieza antes de que termine el vertido anterior. */
  data class StartOverlaps(override val index: Int) : StageError

  /** Agua acumulada ≤ 0 o > 1000 g. */
  data class WaterOutOfRange(override val index: Int) : StageError

  /** Agua acumulada no mayor que la de la etapa anterior. */
  data class WaterNotIncreasing(override val index: Int) : StageError

  /** Duración fuera de 1-120 s (`POUR`, `SWIRL` y `ACTION`) o de 1-600 s (`WAIT`). */
  data class DurationOutOfRange(override val index: Int) : StageError

  /** Instrucción de más de 200 caracteres. */
  data class InstructionTooLong(override val index: Int) : StageError
}

/** Reglas de validación de una receta (§3.2 del spec). Función pura, la usa también el editor. */
object RecipeValidator {
  const val MIN_DOSE_G = 5.0
  const val MAX_DOSE_G = 60.0
  const val MAX_STAGES = 20
  const val MAX_WATER_G = 1000.0
  const val MIN_DURATION_MS = 1_000L
  const val MAX_DURATION_MS = 120_000L
  const val MAX_WAIT_MS = 600_000L
  const val MAX_INSTRUCTION = 200
  const val MAX_LAST_START_MS = 600_000L
  const val MAX_TEMP_C = 100.0
  const val MAX_AUTHOR = 100
  const val MAX_SOURCE_URL = 500

  // Espresso (SPEC-015).
  const val ESPRESSO_MIN_DOSE_G = 5.0
  const val ESPRESSO_MAX_DOSE_G = 30.0
  const val MIN_YIELD_G = 5.0
  const val MAX_YIELD_G = 150.0
  const val MIN_SHOT_S = 5
  const val MAX_SHOT_S = 120

  fun validate(recipe: Recipe): List<RecipeError> {
    val errors = ArrayList<RecipeError>()
    val espresso = recipe.method == BrewMethod.ESPRESSO
    if (recipe.name.isBlank()) errors += RecipeError.NameRequired
    val (minDose, maxDose) = if (espresso) ESPRESSO_MIN_DOSE_G to ESPRESSO_MAX_DOSE_G else MIN_DOSE_G to MAX_DOSE_G
    if (!recipe.doseG.inRange(minDose, maxDose) || !recipe.doseG.hasOneDecimalAtMost()) errors += RecipeError.DoseInvalid
    if ((recipe.author?.trim()?.length ?: 0) > MAX_AUTHOR) errors += RecipeError.AuthorTooLong
    recipe.sourceUrl?.takeIf { it.isNotBlank() }?.let { if (!isValidSourceUrl(it)) errors += RecipeError.SourceUrlInvalid }
    recipe.waterTempC?.let { temp ->
      if (!temp.inRange(0.0, MAX_TEMP_C) || !temp.hasOneDecimalAtMost()) errors += RecipeError.TempInvalid
    }
    if (espresso) {
      validateEspresso(recipe, errors)
    } else if (recipe.yieldG != null || recipe.shotTimeMinS != null || recipe.shotTimeMaxS != null) {
      errors += RecipeError.EspressoFieldsOnFilter
    }
    if (espresso) {
      // Sin tramos: ya se ha validado arriba.
    } else if (recipe.stages.size !in 1..MAX_STAGES) {
      errors += RecipeError.StageCountInvalid
    } else {
      if (recipe.stages.none { it.type == StageType.POUR }) errors += RecipeError.NoPour
      var previousPourWaterG: Double? = null
      recipe.stages.forEachIndexed { i, stage ->
        val previous = recipe.stages.getOrNull(i - 1)
        if (stage.startMs < 0) errors += RecipeError.StartNegative(i)
        if (previous != null && stage.startMs < previous.startMs + previous.durationMs) errors += RecipeError.StartOverlaps(i)
        if (stage.type == StageType.POUR) {
          if (!stage.targetWaterG.isFinite() || stage.targetWaterG <= 0.0 || stage.targetWaterG > MAX_WATER_G) {
            errors += RecipeError.WaterOutOfRange(i)
          } else if (previousPourWaterG != null && stage.targetWaterG <= previousPourWaterG!!) {
            errors += RecipeError.WaterNotIncreasing(i)
          }
          previousPourWaterG = stage.targetWaterG
        }
        val maxDuration = if (stage.type == StageType.WAIT) MAX_WAIT_MS else MAX_DURATION_MS
        if (stage.durationMs !in MIN_DURATION_MS..maxDuration) errors += RecipeError.DurationOutOfRange(i)
        if ((stage.instruction?.length ?: 0) > MAX_INSTRUCTION) errors += RecipeError.InstructionTooLong(i)
      }
      if (recipe.stages.last().startMs >= MAX_LAST_START_MS) errors += RecipeError.LastStartTooLate
    }
    return errors
  }

  /** Rendimiento, rango de tiempo y ausencia de tramos de una receta de espresso (§3.5 de SPEC-015). */
  private fun validateEspresso(recipe: Recipe, errors: MutableList<RecipeError>) {
    val yieldG = recipe.yieldG
    if (yieldG == null || !yieldG.inRange(MIN_YIELD_G, MAX_YIELD_G) || !yieldG.hasOneDecimalAtMost()) errors += RecipeError.YieldInvalid
    val min = recipe.shotTimeMinS
    val max = recipe.shotTimeMaxS
    if ((min != null || max != null) && (min == null || max == null || min < MIN_SHOT_S || min > max || max > MAX_SHOT_S)) {
      errors += RecipeError.ShotTimeInvalid
    }
    if (recipe.stages.isNotEmpty()) errors += RecipeError.EspressoHasStages
  }

  /**
   * Una fuente válida: recortada mide como mucho [MAX_SOURCE_URL], no tiene espacios, su esquema es `http` o `https`
   * (sin distinguir mayúsculas) y tiene host.
   */
  fun isValidSourceUrl(url: String): Boolean {
    val text = url.trim()
    if (text.isEmpty() || text.length > MAX_SOURCE_URL || text.any { it.isWhitespace() }) return false
    val uri = try {
      java.net.URI(text)
    } catch (_: java.net.URISyntaxException) {
      return false
    }
    val scheme = uri.scheme?.lowercase()
    return (scheme == "http" || scheme == "https") && !hostOf(uri).isNullOrEmpty()
  }

  /**
   * El host de [uri]. `URI.host` es `null` con hosts que no son nombres de servidor estrictos (`my_blog.example.com`,
   * `café-ejemplo.com`), así que entonces se saca de la autoridad: sin `usuario@` y sin `:puerto`.
   */
  private fun hostOf(uri: java.net.URI): String? {
    uri.host?.let { return it }
    val authority = uri.rawAuthority ?: return null
    val hostAndPort = authority.substringAfterLast('@')
    return if (hostAndPort.startsWith("[")) {
      hostAndPort.substringBefore(']', missingDelimiterValue = "").removePrefix("[")
    } else {
      hostAndPort.substringBefore(':')
    }
  }

  private fun Double.inRange(min: Double, max: Double) = isFinite() && this in min..max

  private fun Double.hasOneDecimalAtMost(): Boolean = kotlin.math.abs(this * 10 - Math.round(this * 10)) < 1e-6
}
