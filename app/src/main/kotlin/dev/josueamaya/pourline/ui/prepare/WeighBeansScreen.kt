package dev.josueamaya.pourline.ui.prepare

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.josueamaya.pourline.R
import dev.josueamaya.pourline.ui.components.AntAlert
import dev.josueamaya.pourline.ui.components.AntButton
import dev.josueamaya.pourline.ui.components.AntButtonType
import dev.josueamaya.pourline.ui.components.AntIconButton
import dev.josueamaya.pourline.ui.components.AntIcons
import dev.josueamaya.pourline.ui.components.AntProgress
import dev.josueamaya.pourline.ui.components.AntProgressStatus
import dev.josueamaya.pourline.ui.components.AntStatus
import dev.josueamaya.pourline.ui.components.AntText
import dev.josueamaya.pourline.ui.components.AntTextType
import dev.josueamaya.pourline.ui.components.AntTopBar
import dev.josueamaya.pourline.ui.components.KeepScreenOn
import dev.josueamaya.pourline.ui.theme.AntSize
import dev.josueamaya.pourline.ui.theme.AntTheme
import java.util.Locale
import kotlin.math.abs

/**
 * "Pesar granos" (desde Preparar): el peso de la báscula en grande, la dosis objetivo y "Usar", que fija lo pesado como
 * dosis y vuelve a Preparar ([onDone]).
 */
@Composable
fun WeighBeansScreen(viewModel: WeighBeansViewModel, onBack: () -> Unit, onDone: () -> Unit) {
  val ui by viewModel.ui.collectAsStateWithLifecycle()
  // Se pesa con las manos ocupadas: la pantalla no se apaga mientras se añaden los granos.
  KeepScreenOn()
  Scaffold(
    containerColor = AntTheme.colors.bgLayout,
    topBar = {
      AntTopBar(
        title = stringResource(R.string.weigh_beans_title),
        navigationIcon = {
          AntIconButton(AntIcons.ArrowLeft, contentDescription = stringResource(R.string.scale_back), onClick = onBack)
        },
      )
    },
  ) { padding ->
    Column(
      Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(AntTheme.spacing.base).testTag("weigh_beans"),
      verticalArrangement = Arrangement.spacedBy(AntTheme.spacing.sm),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      if (!ui.connected) {
        AntAlert(
          message = stringResource(R.string.weigh_beans_disconnected),
          modifier = Modifier.fillMaxWidth().testTag("weigh_beans_disconnected"),
          type = AntStatus.Warning,
        )
      }
      AntText(stringResource(R.string.weigh_beans_hint), Modifier.fillMaxWidth(), type = AntTextType.Secondary)
      AntText(
        stringResource(R.string.weigh_beans_grams, formatWeighGrams(ui.weightG)),
        Modifier.fillMaxWidth().padding(vertical = AntTheme.spacing.lg).testTag("weigh_beans_weight"),
        style = AntTheme.typography.heading1.copy(fontSize = 56.sp, lineHeight = 64.sp, fontWeight = FontWeight.Light),
        textAlign = TextAlign.Center,
      )
      ObjectiveBlock(ui)
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AntTheme.spacing.xs)) {
        AntButton(
          stringResource(R.string.prep_tare),
          onClick = viewModel::tare,
          modifier = Modifier.weight(1f).testTag("weigh_beans_tare"),
          size = AntSize.Large,
          enabled = ui.connected,
        )
        AntButton(
          ui.usableG?.let { stringResource(R.string.weigh_beans_use_value, formatWeighGrams(it)) }
            ?: stringResource(R.string.weigh_beans_use),
          onClick = { if (viewModel.use()) onDone() },
          modifier = Modifier.weight(1f).testTag("weigh_beans_use"),
          type = AntButtonType.Primary,
          size = AntSize.Large,
          enabled = ui.usableG != null,
        )
      }
      if (ui.connected && ui.usableG == null && ui.weightG > 0) {
        AntText(
          stringResource(R.string.prepare_dose_range_error),
          Modifier.fillMaxWidth().testTag("weigh_beans_range"),
          type = AntTextType.Secondary,
          style = AntTheme.typography.textSM,
        )
      }
      AntText(
        stringResource(R.string.weigh_beans_footnote),
        Modifier.fillMaxWidth(),
        type = AntTextType.Secondary,
        style = AntTheme.typography.textSM,
      )
    }
  }
}

/** La dosis de Preparar, la barra hacia ella y lo que falta o sobra; nada si la receta no tiene dosis. */
@Composable
private fun ObjectiveBlock(ui: WeighBeansView) {
  val objective = ui.objectiveG ?: return
  val remaining = ui.remainingG ?: return
  AntText(
    stringResource(R.string.weigh_beans_objective, formatWeighGrams(objective)),
    Modifier.fillMaxWidth().testTag("weigh_beans_objective"),
  )
  AntProgress(
    percent = ui.percent,
    modifier = Modifier.fillMaxWidth().testTag("weigh_beans_progress"),
    status = if (ui.progress == WeighProgress.ABOVE) AntProgressStatus.Exception else AntProgressStatus.Normal,
    showInfo = false,
  )
  val text = when (ui.progress) {
    WeighProgress.ABOVE -> stringResource(R.string.weigh_beans_over, formatWeighGrams(abs(remaining)))
    WeighProgress.ON_TARGET -> stringResource(R.string.weigh_beans_on_target)
    else -> stringResource(R.string.weigh_beans_left, formatWeighGrams(remaining))
  }
  AntText(
    text,
    Modifier.fillMaxWidth().testTag("weigh_beans_remaining"),
    type = when (ui.progress) {
      WeighProgress.ABOVE -> AntTextType.Danger
      WeighProgress.ON_TARGET -> AntTextType.Success
      else -> AntTextType.Secondary
    },
  )
}

private fun formatWeighGrams(grams: Double): String = String.format(Locale.getDefault(), "%.1f", if (abs(grams) < 0.05) 0.0 else grams)
