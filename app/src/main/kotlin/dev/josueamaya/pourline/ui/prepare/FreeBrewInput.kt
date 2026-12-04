package dev.josueamaya.pourline.ui.prepare

import dev.josueamaya.pourline.brew.EspressoTarget
import dev.josueamaya.pourline.history.BrewListItem
import dev.josueamaya.pourline.history.BrewMethod
import dev.josueamaya.pourline.recipe.RecipeListItem
import dev.josueamaya.pourline.recipe.RecipeValidator
import dev.josueamaya.pourline.settings.FreeBrewDefaults
import kotlin.math.abs
import kotlin.math.roundToLong

/** Un número con coma o punto decimal y, como mucho, un decimal; `null` si no lo es. */
internal fun parseOneDecimal(text: String): Double? {
  val value = text.trim().replace(',', '.').toDoubleOrNull() ?: return null
  if (!value.isFinite()) return null
  val tenths = value * 10
  return value.takeIf { abs(tenths - tenths.roundToLong()) < 1e-6 }
}

/** La dosis de Preparar en gramos: de 5 a 60 con un decimal (D27); `null` si el texto no vale. */
internal fun parseFreeDose(text: String): Double? =
  parseOneDecimal(text)?.takeIf { it in FreeBrewDefaults.MIN_DOSE_G..FreeBrewDefaults.MAX_DOSE_G }

/**
 * "Empezar sin báscula" se habilita con receta, o sin ella si la dosis y el ratio escritos en Preparar son válidos
 * (SPEC-007 §3.1). Con una receta que se puede escalar, su dosis escrita ([recipeDoseText], `null` si no se edita) tiene
 * que valer. A diferencia de "Empezar", no depende de la báscula.
 */
internal fun canStartScaleless(hasTarget: Boolean, doseText: String, ratioText: String, recipeDoseText: String? = null): Boolean =
  if (hasTarget) {
    recipeDoseText == null || parseFreeDose(recipeDoseText) != null
  } else {
    parseFreeDose(doseText) != null && parseFreeRatio(ratioText) != null
  }

/** El ratio de Preparar: de 10,0 a 20,0 con un decimal (D27); `null` si el texto no vale. */
internal fun parseFreeRatio(text: String): Double? =
  parseOneDecimal(text)?.takeIf { it in FreeBrewDefaults.MIN_RATIO..FreeBrewDefaults.MAX_RATIO }

/** Lo que se prepara sin receta: un filtrado o un espresso (SPEC-015). */
enum class FreeKind { FILTER, ESPRESSO }

/**
 * Lo que se prepara sin receta, según el ajuste: un espresso solo se prepara con báscula (SPEC-015, revisión 2), así que
 * sin ella la entrada libre es siempre de filtrado ([kind] se conserva en memoria para cuando vuelva «Con báscula»).
 */
internal fun effectiveFreeKind(kind: FreeKind, useScale: Boolean): FreeKind = if (useScale) kind else FreeKind.FILTER

/** Las recetas que ofrece el selector: sin báscula no hay espresso, tampoco las heredadas con tramos (SPEC-015 §3.4). */
internal fun pickableRecipes(recipes: List<RecipeListItem>, useScale: Boolean): List<RecipeListItem> =
  if (useScale) recipes else recipes.filter { it.method != BrewMethod.ESPRESSO }

/** Las preparaciones que ofrece el selector: sin báscula no hay espressos del historial (SPEC-015 §3.4). */
internal fun pickableBrews(brews: List<BrewListItem>, useScale: Boolean): List<BrewListItem> =
  if (useScale) brews else brews.filter { it.method != BrewMethod.ESPRESSO }

/** Qué hace el botón principal de Preparar. */
internal enum class StartAction {
  /** Abre la sesión guiada con la báscula. */
  SCALE,

  /** Pide conectar la báscula (espresso con la báscula sin conectar). */
  CONNECT,

  /** Abre la preparación sin báscula. */
  SCALELESS,

  /** Deshabilitado. */
  BLOCKED,
}

/** El botón principal y si se ofrece "Empezar sin báscula" como enlace de respaldo. */
internal data class StartButtons(val main: StartAction, val scalelessLink: Boolean)

/**
 * Los botones de empezar de Preparar (SPEC-015 §3.4). Sin báscula, un filtrado empieza sin ella y un espresso queda
 * bloqueado (la referencia ya elegida se conserva). Con báscula `Ready` empieza con ella; sin `Ready`, un espresso pide
 * conectarla y no ofrece el respaldo sin báscula, y un filtrado queda como antes (bloqueado, con su respaldo).
 */
internal fun startButtons(useScale: Boolean, ready: Boolean, espresso: Boolean): StartButtons = when {
  !useScale -> StartButtons(if (espresso) StartAction.BLOCKED else StartAction.SCALELESS, scalelessLink = false)
  ready -> StartButtons(StartAction.SCALE, scalelessLink = !espresso)
  espresso -> StartButtons(StartAction.CONNECT, scalelessLink = false)
  else -> StartButtons(StartAction.BLOCKED, scalelessLink = true)
}

/**
 * La entrada libre de un espresso (SPEC-015, D36): la dosis y, opcionales, el rendimiento y el rango de tiempo del shot
 * (los dos extremos o ninguno). Empieza con 18 g y lo demás vacío.
 */
data class EspressoFreeInput(
  val doseG: Double = DEFAULT_DOSE_G,
  val yieldG: Double? = null,
  val timeMinS: Int? = null,
  val timeMaxS: Int? = null,
) {
  /** El objetivo del shot; el rendimiento y el rango pueden faltar. */
  val target: EspressoTarget get() = EspressoTarget(yieldG, timeMinS, timeMaxS)

  companion object {
    const val DEFAULT_DOSE_G = 18.0
  }
}

/** La dosis de un espresso: de 5 a 30 g con un decimal, como la de una receta de espresso; `null` si no vale. */
internal fun parseEspressoDose(text: String): Double? =
  parseOneDecimal(text)?.takeIf { it in RecipeValidator.ESPRESSO_MIN_DOSE_G..RecipeValidator.ESPRESSO_MAX_DOSE_G }

/** El rendimiento de un espresso: de 5 a 150 g con un decimal; `null` si no vale. */
internal fun parseEspressoYield(text: String): Double? =
  parseOneDecimal(text)?.takeIf { it in RecipeValidator.MIN_YIELD_G..RecipeValidator.MAX_YIELD_G }

/** Un tiempo del shot: segundos enteros de 5 a 120; `null` si no vale. */
internal fun parseShotSeconds(text: String): Int? =
  text.trim().toIntOrNull()?.takeIf { it in RecipeValidator.MIN_SHOT_S..RecipeValidator.MAX_SHOT_S }

/**
 * Valida la entrada libre de un espresso: la dosis tiene que valer; el rendimiento y los tiempos pueden estar vacíos, pero
 * un tiempo suelto o un mínimo mayor que el máximo no valen. `null` si algo no vale.
 */
internal fun checkEspressoFree(dose: String, yield: String, min: String, max: String): EspressoFreeInput? {
  val doseG = parseEspressoDose(dose) ?: return null
  val yieldG = if (yield.isBlank()) null else parseEspressoYield(yield) ?: return null
  if (!isShotRangeValid(min, max)) return null
  return EspressoFreeInput(doseG, yieldG, parseShotSeconds(min), parseShotSeconds(max))
}

/** El rango de tiempo del shot vale si está vacío del todo o si tiene los dos extremos válidos y el mínimo no pasa del máximo. */
internal fun isShotRangeValid(min: String, max: String): Boolean {
  if (min.isBlank() && max.isBlank()) return true
  val minS = parseShotSeconds(min) ?: return false
  val maxS = parseShotSeconds(max) ?: return false
  return minS <= maxS
}
