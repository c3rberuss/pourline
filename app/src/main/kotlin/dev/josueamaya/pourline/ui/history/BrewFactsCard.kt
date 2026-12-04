package dev.josueamaya.pourline.ui.history

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import dev.josueamaya.pourline.R
import dev.josueamaya.pourline.brew.fromGrams
import dev.josueamaya.pourline.brew.shotResult
import dev.josueamaya.pourline.coffee.CoffeeEntity
import dev.josueamaya.pourline.history.BrewRecord
import dev.josueamaya.pourline.history.ReferenceType
import dev.josueamaya.pourline.protocol.WeightUnit
import dev.josueamaya.pourline.settings.ExperienceMode
import dev.josueamaya.pourline.settings.ExpertFeature
import dev.josueamaya.pourline.ui.components.AntCard
import dev.josueamaya.pourline.ui.components.AntDivider
import dev.josueamaya.pourline.ui.components.AntRate
import dev.josueamaya.pourline.ui.components.AntText
import dev.josueamaya.pourline.ui.components.AntTextType
import dev.josueamaya.pourline.ui.scale.formatDuration
import dev.josueamaya.pourline.ui.scale.formatNumber
import dev.josueamaya.pourline.ui.scale.textRes
import dev.josueamaya.pourline.ui.session.formatFirstDrops
import dev.josueamaya.pourline.ui.session.textRes
import dev.josueamaya.pourline.ui.theme.AntTheme

/**
 * Los datos de una preparación en modo Básico (D9): fecha, receta, café (enlace), dosis, agua, ratio, tiempo total,
 * valoración y notas. Lo que no hay se omite.
 */
@Composable
fun BrewFactsCard(record: BrewRecord, coffee: CoffeeEntity?, onOpenCoffee: (Long) -> Unit, modifier: Modifier = Modifier) {
  val entity = record.entity
  val grams = gramsText(entity.unit)
  AntCard(modifier.fillMaxWidth().testTag("brew_detail_facts"), title = stringResource(R.string.brew_facts_title)) {
    FactsHeader(record, coffee, onOpenCoffee)
    entity.doseG?.let { FactRow(stringResource(R.string.scale_dose), grams(it), "dose") }
    FactRow(stringResource(R.string.brew_summary_total_water), grams(entity.totalWaterG), "water")
    entity.finalRatio?.let { FactRow(stringResource(R.string.scale_ratio), stringResource(R.string.scale_ratio_value, it), "ratio") }
    FactRow(stringResource(R.string.brew_summary_total_time), formatDuration(entity.totalTimeMs), "time")
    FactsFooter(record)
  }
}

/**
 * Los datos de un shot de espresso (SPEC-015): dosis, rendimiento (en lugar del agua), ratio y tiempo; en Experto,
 * además, las primeras gotas, la preinfusión, el resultado frente al rango y el motivo de fin. Lo que no hay se omite.
 * El rendimiento de un shot sin báscula sin escribir sale como "—".
 */
@Composable
fun EspressoFactsCard(record: BrewRecord, coffee: CoffeeEntity?, onOpenCoffee: (Long) -> Unit, mode: ExperienceMode, modifier: Modifier = Modifier) {
  val entity = record.entity
  val grams = gramsText(entity.unit)
  AntCard(modifier.fillMaxWidth().testTag("brew_detail_facts"), title = stringResource(R.string.brew_facts_title)) {
    FactsHeader(record, coffee, onOpenCoffee)
    entity.doseG?.let { FactRow(stringResource(R.string.scale_dose), grams(it), "dose") }
    FactRow(
      stringResource(R.string.espresso_yield),
      if (entity.totalWaterG <= 0.0) stringResource(R.string.prepare_empty_value) else grams(entity.totalWaterG),
      "yield",
    )
    entity.finalRatio?.takeIf { entity.totalWaterG > 0.0 }?.let { FactRow(stringResource(R.string.scale_ratio), stringResource(R.string.scale_ratio_value, it), "ratio") }
    FactRow(stringResource(R.string.brew_summary_total_time), formatDuration(entity.totalTimeMs), "time")
    if (mode.shows(ExpertFeature.ESPRESSO_FIRST_DROP)) {
      entity.firstDropMs?.let { FactRow(stringResource(R.string.espresso_first_drops), formatFirstDrops(it), "first_drops") }
    }
    if (mode.shows(ExpertFeature.ESPRESSO_PREINFUSION)) {
      entity.preinfusionS?.let { FactRow(stringResource(R.string.espresso_preinfusion), "$it ${stringResource(R.string.prepare_seconds)}", "preinfusion") }
    }
    if (mode.shows(ExpertFeature.ESPRESSO_SHOT_RESULT)) {
      shotResult(entity.totalTimeMs, entity.targetTimeMinS, entity.targetTimeMaxS)?.let {
        FactRow(stringResource(R.string.brew_facts_shot_result), stringResource(it.textRes()), "shot_result")
      }
      FactRow(stringResource(R.string.summary_reason), stringResource(entity.finishReason.textRes()), "reason")
    }
    FactsFooter(record)
  }
}

@Composable
private fun gramsText(unit: WeightUnit): (Double) -> String = { value -> "${formatNumber(fromGrams(value, unit), unit)} ${unit.symbol}" }

/** La fecha, la receta y el café con su enlace: lo primero de las dos tarjetas de datos. */
@Composable
private fun FactsHeader(record: BrewRecord, coffee: CoffeeEntity?, onOpenCoffee: (Long) -> Unit) {
  val entity = record.entity
  val coffeeName = coffee?.name ?: entity.coffee
  val recipe = entity.referenceName?.takeIf { entity.referenceType == ReferenceType.RECIPE || entity.referenceType == ReferenceType.CATALOG }
  FactRow(stringResource(R.string.brew_facts_date), formatBrewDateTime(entity.startedAtEpochMs), "date")
  recipe?.let { FactRow(stringResource(R.string.brew_facts_recipe), it, "recipe") }
  if (coffeeName != null) {
    AntDivider()
    TastingCoffee(entity.coffeeId, coffeeName, coffee, entity.startedAtEpochMs, onOpenCoffee)
    AntDivider()
  }
}

/** La valoración y las notas, lo último de las dos tarjetas de datos. */
@Composable
private fun FactsFooter(record: BrewRecord) {
  val entity = record.entity
  entity.rating?.let { rating ->
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      AntText(stringResource(R.string.brew_detail_rating), Modifier.weight(1f), type = AntTextType.Secondary)
      AntRate(rating, onValueChange = null, testTag = "brew_detail_rating")
    }
  }
  entity.notes?.let { notes ->
    Column(verticalArrangement = Arrangement.spacedBy(AntTheme.spacing.xxs)) {
      AntText(stringResource(R.string.brew_detail_notes), type = AntTextType.Secondary)
      AntText(notes, Modifier.testTag("brew_detail_notes"))
    }
  }
}

@Composable
private fun FactRow(label: String, value: String, key: String) {
  Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AntTheme.spacing.sm)) {
    AntText(label, Modifier.weight(1f), type = AntTextType.Secondary)
    AntText(value, Modifier.testTag("brew_detail_facts_$key"), textAlign = TextAlign.End)
  }
}
