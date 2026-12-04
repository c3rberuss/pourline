package dev.josueamaya.pourline.ui.history

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.josueamaya.pourline.R
import dev.josueamaya.pourline.brew.fromGrams
import dev.josueamaya.pourline.coffee.CoffeeEntity
import dev.josueamaya.pourline.coffee.brewDaysSinceRoast
import dev.josueamaya.pourline.history.BrewRecord
import dev.josueamaya.pourline.share.CompareShareData
import dev.josueamaya.pourline.share.FooterCoffee
import dev.josueamaya.pourline.share.ShareContent
import dev.josueamaya.pourline.share.ShareSender
import dev.josueamaya.pourline.share.ShareTarget
import dev.josueamaya.pourline.share.footerLines
import dev.josueamaya.pourline.share.rememberShareLauncher
import dev.josueamaya.pourline.share.rememberShareSender
import dev.josueamaya.pourline.protocol.WeightUnit
import dev.josueamaya.pourline.ui.components.AntAlert
import dev.josueamaya.pourline.ui.components.AntCard
import dev.josueamaya.pourline.ui.components.AntDivider
import dev.josueamaya.pourline.ui.components.AntIconButton
import dev.josueamaya.pourline.ui.components.AntIcons
import dev.josueamaya.pourline.ui.components.AntMessageHost
import dev.josueamaya.pourline.ui.components.AntSpin
import dev.josueamaya.pourline.ui.components.AntStatus
import dev.josueamaya.pourline.ui.components.AntText
import dev.josueamaya.pourline.ui.components.AntTextType
import dev.josueamaya.pourline.ui.components.AntTopBar
import dev.josueamaya.pourline.ui.scale.formatDuration
import dev.josueamaya.pourline.ui.scale.formatNumber
import dev.josueamaya.pourline.ui.theme.AntTheme
import dev.josueamaya.pourline.ui.tour.TourHost
import dev.josueamaya.pourline.ui.tour.Tours
import dev.josueamaya.pourline.ui.tour.tourAnchor
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private const val MINUS = '−'

@Composable
fun BrewCompareScreen(viewModel: BrewCompareViewModel, onBack: () -> Unit, shareSender: ShareSender? = null) {
  val state by viewModel.state.collectAsStateWithLifecycle()
  LaunchedEffect(state) { if (state is BrewCompareState.Gone) onBack() }
  val snackbar = remember { SnackbarHostState() }
  val launcher = rememberShareLauncher(shareSender ?: rememberShareSender(), snackbar)
  val loaded = state as? BrewCompareState.Loaded
  // La comparación de dos espressos no se comparte como imagen (SPEC-015, D56): la tarjeta es de filtrado.
  val shareData = loaded?.takeIf { !bothEspresso(it.a, it.b) }?.let { compareShareData(it) }

  Scaffold(
    containerColor = AntTheme.colors.bgLayout,
    topBar = {
      AntTopBar(
        title = stringResource(R.string.compare_title),
        navigationIcon = {
          AntIconButton(AntIcons.ArrowLeft, contentDescription = stringResource(R.string.scale_back), onClick = onBack)
        },
        actions = {
          if (loaded != null && shareData != null) {
            AntIconButton(
              AntIcons.Share,
              contentDescription = stringResource(R.string.share_image_action),
              onClick = { launcher.share(ShareTarget.Compare(loaded.a.entity.id, loaded.b.entity.id), ShareContent.Compare(shareData)) },
              modifier = Modifier.testTag("compare_share"),
            )
          }
        },
      )
    },
    snackbarHost = { AntMessageHost(snackbar) },
  ) { padding ->
    when (val current = state) {
      is BrewCompareState.Loaded -> Column(
        Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(AntTheme.spacing.base),
        verticalArrangement = Arrangement.spacedBy(AntTheme.spacing.sm),
      ) {
        CompareContent(current.a, current.b)
      }
      BrewCompareState.Loading, BrewCompareState.Gone -> AntSpin(Modifier.padding(padding).padding(AntTheme.spacing.xl))
    }
  }
  launcher.Host()
  TourHost(Tours.compare, ready = loaded != null)
}

/** La imagen de la comparación: la leyenda con el nombre y la fecha de cada una, y el pie con los cafés vinculados (D4). */
@Composable
private fun compareShareData(state: BrewCompareState.Loaded): CompareShareData {
  fun title(record: BrewRecord): String {
    val entity = record.entity
    val started = formatBrewDateTime(entity.startedAtEpochMs)
    return if (entity.name != null) "${entity.name} · $started" else started
  }

  fun footerCoffee(record: BrewRecord, coffee: CoffeeEntity?): FooterCoffee? {
    if (record.entity.coffeeId == null || coffee == null) return null
    val days = brewDaysSinceRoast(coffee.roastDate, record.entity.startedAtEpochMs, ZoneId.systemDefault())
    return FooterCoffee(coffee.id, coffee.name, coffee.roaster, days)
  }
  return CompareShareData(
    a = state.a,
    b = state.b,
    titleA = title(state.a),
    titleB = title(state.b),
    footer = footerLines(footerCoffee(state.a, state.coffeeA), footerCoffee(state.b, state.coffeeB)),
  )
}

@Composable
private fun CompareContent(a: BrewRecord, b: BrewRecord) {
  val unit = a.entity.unit
  val colors = compareColors(AntTheme.colors)
  Legend(a, b, colors)
  if (a.curveError) AntAlert(message = stringResource(R.string.compare_curve_error, "A"), type = AntStatus.Warning, modifier = Modifier.testTag("compare_curve_error_a"))
  if (b.curveError) AntAlert(message = stringResource(R.string.compare_curve_error, "B"), type = AntStatus.Warning, modifier = Modifier.testTag("compare_curve_error_b"))

  // Las series con curva ilegible se omiten; si lo son las dos, solo queda la tabla.
  val series = remember(a, b, colors) {
    listOfNotNull(
      CompareSeries(colors.a, a.samples).takeIf { !a.curveError },
      CompareSeries(colors.b, b.samples).takeIf { !b.curveError },
    )
  }
  if (series.isNotEmpty()) {
    val xMaxMs = maxOf(a.summary.totalTimeMs, b.summary.totalTimeMs)
    // Dos espressos se leen con los ejes y el rendimiento de un espresso (D41 y D56).
    val espresso = bothEspresso(a, b)
    val waterLabel = unit.symbol
    val flowLabel = stringResource(R.string.scale_flow_value, unit.symbol)
    val waterTitle = stringResource(if (espresso) R.string.compare_yield_title else R.string.compare_water_title)
    val waterDescription = stringResource(if (espresso) R.string.compare_yield_description else R.string.compare_water_description, waterLabel)
    AntCard(Modifier.fillMaxWidth().tourAnchor("compare_chart_water"), title = waterTitle) {
      CompareChart(
        series, CompareKind.WATER, unit, xMaxMs, waterLabel,
        description = waterDescription,
        modifier = Modifier.testTag("compare_chart_water"),
        espresso = espresso,
      )
    }
    AntCard(Modifier.fillMaxWidth(), title = stringResource(R.string.compare_flow_title)) {
      CompareChart(
        series, CompareKind.FLOW, unit, xMaxMs, flowLabel,
        description = stringResource(R.string.compare_flow_description, flowLabel),
        modifier = Modifier.testTag("compare_chart_flow"),
        espresso = espresso,
      )
    }
  }
  CompareTable(compareRows(a, b), unit)
}

/** A y B: un punto con su color, el nombre (o la fecha y hora) y el café. */
@Composable
private fun Legend(a: BrewRecord, b: BrewRecord, colors: CompareColors) {
  AntCard(Modifier.fillMaxWidth().tourAnchor("compare_legend").testTag("compare_legend")) {
    LegendItem("A", a, colors.a, Modifier.testTag("compare_legend_a"))
    LegendItem("B", b, colors.b, Modifier.testTag("compare_legend_b"))
  }
}

@Composable
private fun LegendItem(letter: String, record: BrewRecord, color: Color, modifier: Modifier) {
  val entity = record.entity
  Row(modifier, horizontalArrangement = Arrangement.spacedBy(AntTheme.spacing.xs), verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.size(12.dp).background(color, CircleShape))
    Column(Modifier.weight(1f)) {
      AntText(stringResource(R.string.compare_legend_item, letter, entity.name ?: formatBrewDateTime(entity.startedAtEpochMs)), strong = true)
      entity.coffee?.let { AntText(it, type = AntTextType.Secondary) }
    }
  }
}

@Composable
private fun CompareTable(rows: List<CompareRow>, unit: WeightUnit) {
  AntCard(Modifier.fillMaxWidth().tourAnchor("compare_table").testTag("compare_table"), title = stringResource(R.string.compare_table_title)) {
    Row(Modifier.fillMaxWidth()) {
      Cell(null, Modifier.weight(LABEL_WEIGHT))
      Cell(stringResource(R.string.compare_column_a), Modifier.weight(1f), header = true)
      Cell(stringResource(R.string.compare_column_b), Modifier.weight(1f), header = true)
      Cell(stringResource(R.string.compare_column_diff), Modifier.weight(1f), header = true)
    }
    rows.forEach { row ->
      AntDivider()
      val key = row.metric.name.lowercase()
      Row(Modifier.fillMaxWidth().testTag("compare_row_$key"), verticalAlignment = Alignment.CenterVertically) {
        Cell(stringResource(row.metric.labelRes()), Modifier.weight(LABEL_WEIGHT), secondary = true)
        Cell(formatValue(row.metric, row.a, unit), Modifier.weight(1f).testTag("compare_cell_a_$key"))
        Cell(formatValue(row.metric, row.b, unit), Modifier.weight(1f).testTag("compare_cell_b_$key"))
        Cell(formatDiff(row.metric, row.diff, unit), Modifier.weight(1f).testTag("compare_cell_diff_$key"))
      }
    }
  }
}

private const val LABEL_WEIGHT = 1.3f

@Composable
private fun Cell(text: String?, modifier: Modifier, header: Boolean = false, secondary: Boolean = false) {
  AntText(
    text = text.orEmpty(),
    modifier = modifier,
    type = if (header || secondary) AntTextType.Secondary else AntTextType.Default,
    style = AntTheme.typography.textSM,
    strong = header,
    textAlign = if (text == null || secondary) TextAlign.Start else TextAlign.End,
  )
}

private fun CompareMetric.labelRes(): Int = when (this) {
  CompareMetric.TOTAL_TIME -> R.string.brew_summary_total_time
  CompareMetric.TOTAL_WATER -> R.string.brew_summary_total_water
  CompareMetric.YIELD -> R.string.espresso_yield
  CompareMetric.DOSE -> R.string.scale_dose
  CompareMetric.RATIO -> R.string.scale_ratio
  CompareMetric.AVG_FLOW -> R.string.brew_summary_avg_flow
  CompareMetric.MAX_FLOW -> R.string.brew_summary_max_flow
  CompareMetric.STABILITY -> R.string.brew_summary_stability
  CompareMetric.POURS -> R.string.brew_summary_pours
}

@Composable
internal fun formatValue(metric: CompareMetric, value: Double?, unit: WeightUnit): String {
  if (value == null) return stringResource(R.string.compare_none)
  return when (metric) {
    CompareMetric.TOTAL_TIME -> formatDuration(value.toLong())
    CompareMetric.TOTAL_WATER, CompareMetric.YIELD, CompareMetric.DOSE -> "${formatNumber(value, unit)} ${unit.symbol}"
    CompareMetric.RATIO -> stringResource(R.string.scale_ratio_value, value)
    CompareMetric.AVG_FLOW, CompareMetric.MAX_FLOW -> "${formatNumber(value, unit)} ${stringResource(R.string.scale_flow_value, unit.symbol)}"
    CompareMetric.STABILITY, CompareMetric.POURS -> value.roundToInt().toString()
  }
}

/** B−A con "+" o "−" (U+2212); una diferencia nula se escribe "—" y una que se redondea a cero, sin signo. */
@Composable
internal fun formatDiff(metric: CompareMetric, diff: Double?, unit: WeightUnit): String {
  if (diff == null) return stringResource(R.string.compare_none)
  val magnitude = abs(diff)
  val body = when (metric) {
    CompareMetric.TOTAL_TIME -> formatDuration(magnitude.toLong())
    CompareMetric.TOTAL_WATER, CompareMetric.YIELD, CompareMetric.DOSE -> "${formatNumber(magnitude, unit)} ${unit.symbol}"
    CompareMetric.RATIO -> String.format(Locale.getDefault(), "%.1f", magnitude)
    CompareMetric.AVG_FLOW, CompareMetric.MAX_FLOW -> "${formatNumber(magnitude, unit)} ${stringResource(R.string.scale_flow_value, unit.symbol)}"
    CompareMetric.STABILITY, CompareMetric.POURS -> magnitude.roundToInt().toString()
  }
  val isZero = body.takeWhile { !it.isWhitespace() }.all { it == '0' || it == '.' || it == ',' || it == ':' }
  val sign = if (isZero) "" else if (diff > 0) "+" else MINUS.toString()
  return sign + body
}
