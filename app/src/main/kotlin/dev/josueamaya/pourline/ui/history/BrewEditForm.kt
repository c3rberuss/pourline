package dev.josueamaya.pourline.ui.history

import dev.josueamaya.pourline.brew.PlannedAmounts
import dev.josueamaya.pourline.grinder.GrindChoice
import dev.josueamaya.pourline.grinder.toChoice
import dev.josueamaya.pourline.grinder.toSettingUnlabeled
import dev.josueamaya.pourline.grinder.withGrinder
import dev.josueamaya.pourline.grinder.withValue
import dev.josueamaya.pourline.coffee.PickedCoffee
import dev.josueamaya.pourline.history.BrewDetails
import dev.josueamaya.pourline.history.BrewMethod
import dev.josueamaya.pourline.recipe.RecipeValidator
import dev.josueamaya.pourline.ui.prepare.parseFreeDose
import dev.josueamaya.pourline.ui.prepare.parseOneDecimal
import dev.josueamaya.pourline.ui.session.parsePreinfusion
import kotlin.math.roundToLong

sealed interface TempResult {
  data object Empty : TempResult

  data class Valid(val celsius: Double) : TempResult

  data object Invalid : TempResult
}

private val TEMP_FORMAT = Regex("""\d{1,3}(\.\d)?""")

/** Acepta `,` y `.`, de 0 a 100 y un decimal como máximo. */
fun parseWaterTemp(text: String): TempResult {
  val trimmed = text.trim()
  if (trimmed.isEmpty()) return TempResult.Empty
  val normalized = trimmed.replace(',', '.')
  if (!TEMP_FORMAT.matches(normalized)) return TempResult.Invalid
  val value = normalized.toDouble()
  return if (value in 0.0..100.0) TempResult.Valid(value) else TempResult.Invalid
}

/** El agua de una preparación sin báscula en gramos: mayor que 0 y hasta [RecipeValidator.MAX_WATER_G], con un decimal. */
fun parseBrewWater(text: String): Double? = parseOneDecimal(text)?.takeIf { it > 0.0 && it <= RecipeValidator.MAX_WATER_G }

/**
 * El café de la preparación en la edición (D22): ninguno, uno del catálogo o, en una preparación antigua, el
 * texto sin vínculo. `Legacy` se conserva mientras no se elija otra cosa.
 */
sealed interface CoffeeChoice {
  data object None : CoffeeChoice

  data class Linked(val coffee: PickedCoffee) : CoffeeChoice

  data class Legacy(val name: String) : CoffeeChoice
}

/** El id del café que hay que vincular, o `null` para desvincular. */
val CoffeeChoice.linkedId: Long? get() = (this as? CoffeeChoice.Linked)?.coffee?.id

/**
 * `true` si guardar [this] frente a [initial] obliga a escribir el vínculo. `Legacy` solo existe si ya era el
 * inicial (no se puede elegir): conservarlo no escribe nada.
 */
fun CoffeeChoice.needsLinkWrite(initial: CoffeeChoice): Boolean = when (this) {
  is CoffeeChoice.Legacy -> false
  is CoffeeChoice.None -> initial !is CoffeeChoice.None
  is CoffeeChoice.Linked -> linkedId != initial.linkedId
}

/** Los campos de la edición tal como se escriben. */
data class BrewEditForm(
  val name: String = "",
  val coffee: CoffeeChoice = CoffeeChoice.None,
  val method: BrewMethod? = null,
  val methodOther: String = "",
  val grind: GrindChoice = GrindChoice.None,
  val waterTemp: String = "",
  val notes: String = "",
  /** Valoración de 1 a 5; `null` sin valorar. */
  val rating: Int? = null,
  /** Preparación sin báscula (SPEC-007): la dosis y el agua, que son lo planeado, se corrigen aquí (D19). */
  val scaleless: Boolean = false,
  /** Gramos, como se escriben; vacía si la preparación no tiene dosis. Solo cuenta con [scaleless]. */
  val dose: String = "",
  val water: String = "",
  /** Gramos de bebida en la taza, como se escriben; vacía si no se pesó. Vale en toda preparación (SPEC-014 US-6). */
  val beverage: String = "",
  /** Segundos de preinfusión, como se escriben (SPEC-015); vacío si no hay. Solo cuenta con el método espresso. */
  val preinfusion: String = "",
) {
  val tempResult: TempResult get() = parseWaterTemp(waterTemp)

  val tempInvalid: Boolean get() = tempResult == TempResult.Invalid

  /** Una dosis vacía vale (la preparación puede no tener dosis); escrita, de 5 a 60 g con un decimal. */
  val doseInvalid: Boolean get() = scaleless && dose.isNotBlank() && parseFreeDose(dose) == null

  /** El método es espresso (SPEC-015): hay preinfusión. */
  val isEspresso: Boolean get() = method == BrewMethod.ESPRESSO

  /** El agua (en un espresso, el rendimiento) de una preparación sin báscula es obligatoria, sea cual sea el método. */
  val waterInvalid: Boolean get() = scaleless && parseBrewWater(water) == null

  /**
   * Una bebida vacía vale (no se pesó); escrita, más de 0 y hasta 1000 g con un decimal. Un espresso no tiene bebida
   * aparte: su rendimiento es el agua (SPEC-015), así que ahí no cuenta.
   */
  val beverageInvalid: Boolean get() = !isEspresso && beverage.isNotBlank() && parseBrewWater(beverage) == null

  /** Vacía vale; escrita, segundos enteros de 0 a 60. */
  val preinfusionInvalid: Boolean get() = isEspresso && preinfusion.isNotBlank() && parsePreinfusion(preinfusion) == null

  val isValid: Boolean get() = !tempInvalid && !doseInvalid && !waterInvalid && !beverageInvalid && !preinfusionInvalid

  /** El peso de la bebida escrito; `null` si está vacío, no vale o es un espresso. */
  fun beverageG(): Double? = if (isEspresso) null else parseBrewWater(beverage)

  /** Las cantidades escritas; `null` sin báscula o si no valen. */
  fun amounts(): PlannedAmounts? {
    if (!scaleless || doseInvalid) return null
    val waterG = parseBrewWater(water) ?: return null
    return PlannedAmounts(parseFreeDose(dose), waterG)
  }

  fun isDirty(initial: BrewEditForm): Boolean = this != initial

  /** Elegir otro molino deja el ajuste en `null` (D16); `null` es "Sin molino". */
  fun withGrinder(grinderId: Long?): BrewEditForm = copy(grind = grind.withGrinder(grinderId))

  fun withGrindValue(value: Double): BrewEditForm = copy(grind = grind.withValue(value))

  fun toDetails(): BrewDetails = BrewDetails(
    name = name,
    // El café no viaja aquí: se escribe con `setCoffee` (D22).
    method = method,
    methodOther = methodOther,
    grind = grind.toSettingUnlabeled(),
    waterTempC = (tempResult as? TempResult.Valid)?.celsius,
    notes = notes,
    rating = rating,
    preinfusionS = parsePreinfusion(preinfusion),
  ).normalized()

  companion object {
    /** Con [amounts] (solo en una preparación sin báscula) el formulario también edita la dosis y el agua. */
    fun from(
      details: BrewDetails,
      coffee: CoffeeChoice = CoffeeChoice.None,
      amounts: PlannedAmounts? = null,
      beverageG: Double? = null,
    ) = BrewEditForm(
      name = details.name.orEmpty(),
      coffee = coffee,
      method = details.method,
      methodOther = details.methodOther.orEmpty(),
      grind = details.grind.toChoice(),
      waterTemp = details.waterTempC?.let(::formatOneDecimal).orEmpty(),
      notes = details.notes.orEmpty(),
      rating = details.rating,
      scaleless = amounts != null,
      dose = amounts?.doseG?.let(::formatOneDecimal).orEmpty(),
      water = amounts?.let { formatOneDecimal(it.waterG) }.orEmpty(),
      beverage = beverageG?.let(::formatOneDecimal).orEmpty(),
      preinfusion = details.preinfusionS?.toString().orEmpty(),
    )

    /**
     * Redondea a un decimal, que es lo que admite el formulario: el agua planeada sale de dosis × ratio o de escalar la
     * receta y puede guardarse con muchos decimales (240,87888…), que el campo daría por inválido.
     */
    private fun formatOneDecimal(value: Double): String {
      val rounded = (value * 10).roundToLong() / 10.0
      return if (rounded % 1.0 == 0.0) rounded.toLong().toString() else rounded.toString()
    }
  }
}
