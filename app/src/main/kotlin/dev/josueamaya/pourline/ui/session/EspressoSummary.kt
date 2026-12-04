package dev.josueamaya.pourline.ui.session

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import dev.josueamaya.pourline.R
import dev.josueamaya.pourline.brew.BrewSummary
import dev.josueamaya.pourline.brew.ShotResult
import dev.josueamaya.pourline.brew.fromGrams
import dev.josueamaya.pourline.brew.shotResult
import dev.josueamaya.pourline.history.BrewDetails
import dev.josueamaya.pourline.session.SavedBrew
import dev.josueamaya.pourline.session.ScaleUiState
import dev.josueamaya.pourline.settings.ExperienceMode
import dev.josueamaya.pourline.settings.ExpertFeature
import dev.josueamaya.pourline.ui.components.AntAlert
import dev.josueamaya.pourline.ui.components.AntButton
import dev.josueamaya.pourline.ui.components.AntButtonType
import dev.josueamaya.pourline.ui.components.AntCard
import dev.josueamaya.pourline.ui.components.AntDivider
import dev.josueamaya.pourline.ui.components.AntInput
import dev.josueamaya.pourline.ui.components.AntInputStatus
import dev.josueamaya.pourline.ui.components.AntStatistic
import dev.josueamaya.pourline.ui.components.AntStatus
import dev.josueamaya.pourline.ui.components.AntTag
import dev.josueamaya.pourline.ui.components.AntTagColor
import dev.josueamaya.pourline.ui.components.AntText
import dev.josueamaya.pourline.ui.components.AntTextType
import dev.josueamaya.pourline.ui.scale.formatDuration
import dev.josueamaya.pourline.ui.scale.formatNumber
import dev.josueamaya.pourline.ui.scale.interruptedTextRes
import dev.josueamaya.pourline.ui.scale.textRes
import dev.josueamaya.pourline.ui.theme.AntSize
import dev.josueamaya.pourline.ui.theme.AntTheme

/** La preinfusión escrita: segundos enteros de 0 a 60; `null` si no vale (vacío no vale: lo decide quien llama). */
internal fun parsePreinfusion(text: String): Int? = text.trim().toIntOrNull()?.takeIf { it in BrewDetails.PREINFUSION_RANGE_S }

/**
 * El resumen de un espresso (SPEC-015, D40), en lugar de [SessionSummary]: tiempo, rendimiento, dosis y ratio; en Experto,
 * las primeras gotas, el resultado frente al rango, el motivo de fin y el campo de la preinfusión. [onSave] escribe la
 * preinfusión en la preparación guardada; no hay compartir.
 */
@Composable
internal fun EspressoSummary(
  ui: ScaleUiState,
  summary: BrewSummary,
  mode: ExperienceMode,
  onAddDetails: (Long) -> Unit,
  onSave: (preinfusionS: Int) -> Unit,
  onDone: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val shot = ui.espresso ?: return
  val unit = ui.sessionUnit
  val doseG = shot.doseG
  val saved = ui.savedBrew
  val showDrops = mode.shows(ExpertFeature.ESPRESSO_FIRST_DROP) && shot.firstDropMs != null
  val result = shot.target?.let { shotResult(summary.totalTimeMs, it.timeMinS, it.timeMaxS) }
    ?.takeIf { mode.shows(ExpertFeature.ESPRESSO_SHOT_RESULT) }
  val showReason = mode.shows(ExpertFeature.SUMMARY_FINISH_REASON)
  val showPreinfusion = mode.shows(ExpertFeature.ESPRESSO_PREINFUSION)

  var preinfusion by rememberSaveable { mutableStateOf("") }
  var written by rememberSaveable { mutableStateOf(false) }
  val preinfusionS = parsePreinfusion(preinfusion)
  val preinfusionValid = preinfusion.isBlank() || preinfusionS != null

  Column(
    modifier
      .fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(AntTheme.spacing.base)
      .testTag("espresso_summary"),
    verticalArrangement = Arrangement.spacedBy(AntTheme.spacing.sm),
  ) {
    SaveBanner(saved)
    summary.interruptedTextRes()?.let { AntAlert(message = stringResource(it), type = AntStatus.Warning) }
    AntCard(Modifier.fillMaxWidth()) {
      Row(Modifier.fillMaxWidth()) {
        AntStatistic(
          value = formatDuration(summary.totalTimeMs),
          title = stringResource(R.string.brew_summary_total_time),
          modifier = Modifier.weight(1f).testTag("summary_time"),
        )
        AntStatistic(
          value = formatNumber(fromGrams(summary.totalWaterG, unit), unit),
          title = stringResource(R.string.espresso_yield),
          suffix = unit.symbol,
          modifier = Modifier.weight(1f).testTag("summary_yield"),
        )
        AntStatistic(
          value = doseG?.let { formatNumber(fromGrams(it, unit), unit) } ?: stringResource(R.string.scale_ratio_empty),
          title = stringResource(R.string.summary_dose),
          suffix = doseG?.let { unit.symbol },
          modifier = Modifier.weight(1f).testTag("summary_dose"),
        )
      }
      summary.finalRatio?.let {
        AntText(
          stringResource(R.string.summary_ratio, stringResource(R.string.scale_ratio_value, it)),
          Modifier.testTag("summary_ratio"),
          type = AntTextType.Secondary,
        )
      }
    }
    if (showDrops || result != null || showReason) {
      AntCard(Modifier.fillMaxWidth().testTag("summary_expert")) {
        if (showDrops) {
          Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            AntText(stringResource(R.string.espresso_first_drops), Modifier.weight(1f), type = AntTextType.Secondary)
            AntText(formatFirstDrops(shot.firstDropMs ?: 0L), Modifier.testTag("summary_first_drops"))
          }
        }
        if (result != null) {
          if (showDrops) AntDivider()
          Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            AntText(stringResource(R.string.brew_facts_shot_result), Modifier.weight(1f), type = AntTextType.Secondary)
            AntTag(
              stringResource(result.textRes()),
              Modifier.testTag("summary_shot_result"),
              color = if (result == ShotResult.IN_RANGE) AntTagColor.Success else AntTagColor.Warning,
            )
          }
        }
        if (showReason) {
          if (showDrops || result != null) AntDivider()
          Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            AntText(stringResource(R.string.summary_reason), Modifier.weight(1f), type = AntTextType.Secondary)
            AntTag(stringResource(summary.reason.textRes()), Modifier.testTag("summary_reason"))
          }
        }
      }
    }
    if (showPreinfusion) {
      AntCard(Modifier.fillMaxWidth()) {
        AntText(stringResource(R.string.espresso_preinfusion), type = AntTextType.Secondary)
        AntInput(
          value = preinfusion,
          onValueChange = {
            preinfusion = it
            written = false
          },
          modifier = Modifier.fillMaxWidth().testTag("summary_preinfusion"),
          suffix = { AntText(stringResource(R.string.prepare_seconds), type = AntTextType.Secondary) },
          status = if (preinfusionValid) AntInputStatus.Default else AntInputStatus.Error,
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        AntText(stringResource(R.string.espresso_preinfusion_hint), type = AntTextType.Secondary, style = AntTheme.typography.textSM)
        AntButton(
          text = stringResource(R.string.espresso_preinfusion_save),
          onClick = {
            preinfusionS?.let(onSave)
            written = true
          },
          modifier = Modifier.fillMaxWidth().testTag("summary_preinfusion_save"),
          enabled = saved is SavedBrew.Saved && preinfusionS != null && !written,
        )
      }
    }
    val canAddDetails = saved == SavedBrew.Saving || saved is SavedBrew.Saved
    if (canAddDetails) {
      AntButton(
        text = stringResource(R.string.summary_details),
        onClick = { (saved as? SavedBrew.Saved)?.let { onAddDetails(it.id) } },
        modifier = Modifier.fillMaxWidth().testTag("summary_details"),
        enabled = saved is SavedBrew.Saved,
      )
    }
    AntButton(
      text = stringResource(R.string.summary_done),
      onClick = onDone,
      modifier = Modifier.fillMaxWidth().testTag("summary_done"),
      type = AntButtonType.Primary,
      size = AntSize.Large,
    )
  }
}
