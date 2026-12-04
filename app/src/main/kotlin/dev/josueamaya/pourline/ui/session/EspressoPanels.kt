package dev.josueamaya.pourline.ui.session

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import dev.josueamaya.pourline.R
import dev.josueamaya.pourline.brew.EspressoPhase
import dev.josueamaya.pourline.brew.EspressoTarget
import dev.josueamaya.pourline.brew.fromGrams
import dev.josueamaya.pourline.protocol.WeightUnit
import dev.josueamaya.pourline.scale.ConnectionState
import dev.josueamaya.pourline.session.EspressoUi
import dev.josueamaya.pourline.session.ScaleUiState
import dev.josueamaya.pourline.settings.ExperienceMode
import dev.josueamaya.pourline.settings.ExpertFeature
import dev.josueamaya.pourline.ui.components.AntButton
import dev.josueamaya.pourline.ui.components.AntButtonType
import dev.josueamaya.pourline.ui.components.AntCard
import dev.josueamaya.pourline.ui.components.AntStatistic
import dev.josueamaya.pourline.ui.components.AntText
import dev.josueamaya.pourline.ui.components.AntTextType
import dev.josueamaya.pourline.ui.components.AntTitle
import dev.josueamaya.pourline.ui.scale.EspressoChart
import dev.josueamaya.pourline.ui.scale.EspressoOverlay
import dev.josueamaya.pourline.ui.scale.formatNumber
import dev.josueamaya.pourline.ui.theme.AntSize
import dev.josueamaya.pourline.ui.theme.AntTheme

/*
 * Los paneles de la sesión de espresso (SPEC-015, D37). Son propios: no tocan `PrepPanel` (cuatro pasos) ni `ActivePanel`
 * (dial y etapas). `SessionScreen` los elige con `ui.espresso != null`.
 */

private val TimeStyle @Composable get() = AntTheme.typography.heading1.copy(fontSize = 56.sp, lineHeight = 64.sp, fontWeight = FontWeight.Light)

/** El objetivo de un espresso como lo ve la gráfica: el rendimiento y el rango de tiempo, en gramos y milisegundos. */
internal fun EspressoUi.overlay(): EspressoOverlay = EspressoOverlay(
  yieldG = target?.yieldG,
  timeMinMs = target?.timeMinS?.let { it * 1_000L },
  timeMaxMs = target?.timeMaxS?.let { it * 1_000L },
  firstDropMs = firstDropMs,
)

/** "36,0 g" en la unidad de la sesión, o "—" sin valor. */
@Composable
private fun amountText(grams: Double?, unit: WeightUnit): String =
  grams?.takeIf { it > 0 }?.let { "${formatNumber(fromGrams(it, unit), unit)} ${unit.symbol}" } ?: stringResource(R.string.prepare_empty_value)

/** La dosis, el rendimiento objetivo y el ratio previsto, con el rango de tiempo debajo si lo hay. */
@Composable
private fun EspressoPlanCard(shot: EspressoUi, unit: WeightUnit, modifier: Modifier = Modifier) {
  val empty = stringResource(R.string.prepare_empty_value)
  val dose = shot.doseG
  val goal = shot.target?.yieldG
  val ratio = if (dose != null && dose > 0 && goal != null && goal > 0) goal / dose else null
  AntCard(modifier.fillMaxWidth()) {
    Row(Modifier.fillMaxWidth()) {
      AntStatistic(
        value = amountText(dose, unit),
        title = stringResource(R.string.summary_dose),
        modifier = Modifier.weight(1f).testTag("espresso_plan_dose"),
      )
      AntStatistic(
        value = amountText(goal, unit),
        title = stringResource(R.string.espresso_yield),
        modifier = Modifier.weight(1f).testTag("espresso_plan_yield"),
      )
      AntStatistic(
        value = ratio?.let { stringResource(R.string.scale_ratio_value, it) } ?: empty,
        title = stringResource(R.string.scale_ratio),
        modifier = Modifier.weight(1f).testTag("espresso_plan_ratio"),
      )
    }
    val target = shot.target
    if (target?.timeMinS != null && target.timeMaxS != null) {
      AntText(
        stringResource(R.string.espresso_time_range, target.timeMinS, target.timeMaxS),
        Modifier.testTag("espresso_plan_range"),
        type = AntTextType.Secondary,
      )
    }
  }
}

/** El peso de la báscula en grande. */
@Composable
private fun WeightReadout(ui: ScaleUiState, modifier: Modifier = Modifier) {
  AntText(
    "${formatNumber(ui.weight, ui.unit)} ${ui.unit.symbol}",
    modifier.fillMaxWidth().padding(vertical = AntTheme.spacing.lg).testTag("espresso_weight"),
    style = TimeStyle,
    textAlign = TextAlign.Center,
  )
}

/** El único paso previo con báscula: "Pon la taza y tara", con "Tarar" y "Saltar". */
@Composable
internal fun EspressoPrepPanel(ui: ScaleUiState, onTare: () -> Unit, onSkip: () -> Unit) {
  val shot = ui.espresso ?: return
  val ready = ui.connection == ConnectionState.Ready
  Column(
    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(AntTheme.spacing.base).testTag("espresso_prep"),
    verticalArrangement = Arrangement.spacedBy(AntTheme.spacing.sm),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    WeightReadout(ui)
    AntTitle(
      stringResource(R.string.espresso_prep_title),
      Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
      level = 4,
    )
    EspressoPlanCard(shot, ui.unit)
    if (ui.prep?.waitingTare == true) {
      AntText(stringResource(R.string.prep_waiting_tare), Modifier.fillMaxWidth().testTag("prep_waiting_tare"), type = AntTextType.Secondary)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AntTheme.spacing.xs)) {
      AntButton(
        stringResource(R.string.prep_tare),
        onClick = onTare,
        modifier = Modifier.weight(1f).testTag("espresso_tare"),
        type = AntButtonType.Primary,
        size = AntSize.Large,
        enabled = ready,
      )
      AntButton(
        stringResource(R.string.prep_skip),
        onClick = onSkip,
        modifier = Modifier.weight(1f).testTag("espresso_skip"),
        size = AntSize.Large,
      )
    }
  }
}

/** La sesión armada: el peso, el objetivo y "Iniciar". Sin pulsarlo, el shot empieza con las primeras gotas. */
@Composable
internal fun EspressoReadyPanel(ui: ScaleUiState, onStart: () -> Unit) {
  val shot = ui.espresso ?: return
  Column(
    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(AntTheme.spacing.base).testTag("espresso_ready"),
    verticalArrangement = Arrangement.spacedBy(AntTheme.spacing.sm),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    WeightReadout(ui)
    EspressoPlanCard(shot, ui.unit)
    AntText(
      stringResource(R.string.espresso_ready_hint),
      Modifier.fillMaxWidth().testTag("espresso_ready_hint"),
      type = AntTextType.Secondary,
      textAlign = TextAlign.Center,
    )
    AntButton(
      stringResource(R.string.espresso_start),
      onClick = onStart,
      modifier = Modifier.fillMaxWidth().testTag("espresso_start"),
      type = AntButtonType.Primary,
      size = AntSize.Large,
      enabled = ui.connection == ConnectionState.Ready,
    )
  }
}

/**
 * El shot en marcha con báscula: el tiempo, "rendimiento / objetivo", el ratio en vivo y, en Experto, las primeras
 * gotas (o la espera de ellas) y la gráfica.
 */
@Composable
internal fun EspressoActivePanel(ui: ScaleUiState, mode: ExperienceMode, onFinish: () -> Unit) {
  val shot = ui.espresso ?: return
  val unit = ui.unit
  val samples = ui.brew.samples
  val yieldG = samples.lastOrNull { it.valid }?.waterG ?: 0.0
  val dose = shot.doseG
  val ratio = dose?.takeIf { it > 0 }?.let { yieldG / it }
  val goalG = shot.target?.yieldG
  val yieldText = "${formatNumber(fromGrams(yieldG, unit), unit)} ${unit.symbol}"
  val yieldLine = if (goalG != null) stringResource(R.string.espresso_yield_of, yieldText, amountText(goalG, unit)) else yieldText
  Column(
    Modifier.fillMaxSize().padding(horizontal = AntTheme.spacing.base, vertical = AntTheme.spacing.xs).testTag("espresso_active"),
    verticalArrangement = Arrangement.spacedBy(AntTheme.spacing.xs),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    AntText(formatClock(ui.elapsedMs ?: 0L), Modifier.testTag("espresso_time"), style = TimeStyle)
    AntText(
      yieldLine,
      Modifier.testTag("espresso_yield"),
      style = AntTheme.typography.heading3.copy(fontWeight = FontWeight.Medium),
    )
    ratio?.let { AntText(stringResource(R.string.scale_ratio_value, it), Modifier.testTag("espresso_ratio"), type = AntTextType.Secondary) }
    val drops = shot.firstDropMs
    when {
      drops == null && shot.phase == EspressoPhase.PUMPING -> AntText(
        stringResource(R.string.espresso_waiting_drops),
        Modifier.testTag("espresso_waiting_drops").semantics { liveRegion = LiveRegionMode.Polite },
        type = AntTextType.Secondary,
      )
      drops != null && mode.shows(ExpertFeature.ESPRESSO_FIRST_DROP) -> FirstDropsText(drops)
    }
    if (mode.shows(ExpertFeature.ESPRESSO_CHART)) {
      Box(Modifier.weight(1f).fillMaxWidth().testTag("espresso_chart")) {
        EspressoChart(samples, unit, shot.overlay(), fillHeight = true)
      }
    } else {
      Box(Modifier.weight(1f))
    }
    FinishButton(onFinish)
  }
}

/** "Primeras gotas: 8 s". */
@Composable
private fun FirstDropsText(ms: Long) {
  AntText(
    "${stringResource(R.string.espresso_first_drops)}: ${formatFirstDrops(ms)}",
    Modifier.testTag("espresso_first_drops"),
    type = AntTextType.Secondary,
  )
}

@Composable
private fun FinishButton(onFinish: () -> Unit) {
  AntButton(
    text = stringResource(R.string.session_finish),
    onClick = onFinish,
    modifier = Modifier.fillMaxWidth().testTag("session_finish"),
    type = AntButtonType.Primary,
    size = AntSize.Large,
  )
}

/** El shot sin báscula listo: el plan y "Iniciar" (sin cuenta regresiva, D24). */
@Composable
internal fun EspressoScalelessReadyPanel(ui: ScaleUiState, onStart: () -> Unit) {
  val shot = ui.espresso ?: return
  Column(
    Modifier.fillMaxSize().padding(AntTheme.spacing.base).testTag("espresso_ready"),
    verticalArrangement = Arrangement.spacedBy(AntTheme.spacing.sm),
  ) {
    EspressoPlanCard(shot, WeightUnit.GRAMS)
    Box(Modifier.weight(1f))
    AntButton(
      stringResource(R.string.espresso_start),
      onClick = onStart,
      modifier = Modifier.fillMaxWidth().testTag("espresso_start"),
      type = AntButtonType.Primary,
      size = AntSize.Large,
    )
  }
}

/**
 * El shot sin báscula en marcha: el tiempo, el rendimiento previsto y, en Experto, "Primeras gotas" (una sola vez, y luego
 * el instante anotado). Sin flujo ni gráfica, que no hay con qué dibujarlos.
 */
@Composable
internal fun EspressoScalelessActivePanel(ui: ScaleUiState, mode: ExperienceMode, onMarkFirstDrops: () -> Unit, onFinish: () -> Unit) {
  val shot = ui.espresso ?: return
  val showDrops = mode.shows(ExpertFeature.ESPRESSO_FIRST_DROP)
  val drops = shot.firstDropMs
  val planned = shot.target?.yieldG
  Column(
    Modifier.fillMaxSize().padding(horizontal = AntTheme.spacing.base, vertical = AntTheme.spacing.xs).testTag("espresso_active"),
    verticalArrangement = Arrangement.spacedBy(AntTheme.spacing.sm),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    AntText(formatClock(ui.elapsedMs ?: 0L), Modifier.padding(top = AntTheme.spacing.lg).testTag("espresso_time"), style = TimeStyle)
    planned?.let {
      AntText(amountText(it, WeightUnit.GRAMS), Modifier.testTag("espresso_yield"), type = AntTextType.Secondary)
    }
    val range = shot.target?.let { rangeText(it) }
    range?.let { AntText(it, Modifier.testTag("espresso_plan_range"), type = AntTextType.Secondary) }
    if (showDrops) {
      if (drops == null) {
        AntButton(
          stringResource(R.string.espresso_first_drops),
          onClick = onMarkFirstDrops,
          modifier = Modifier.fillMaxWidth().testTag("espresso_mark_first_drops"),
          size = AntSize.Large,
        )
      } else {
        FirstDropsText(drops)
      }
    }
    Box(Modifier.weight(1f))
    FinishButton(onFinish)
  }
}

/** "25–30 s" si el objetivo tiene rango. */
@Composable
private fun rangeText(target: EspressoTarget): String? {
  val min = target.timeMinS ?: return null
  val max = target.timeMaxS ?: return null
  return stringResource(R.string.espresso_time_range, min, max)
}
