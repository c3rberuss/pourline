package dev.josueamaya.pourline.ui.prepare

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.josueamaya.pourline.BuildConfig
import dev.josueamaya.pourline.R
import dev.josueamaya.pourline.ble.BLUETOOTH_PERMISSIONS
import dev.josueamaya.pourline.ble.DeviceScanner
import dev.josueamaya.pourline.grinder.ConverterArgs
import dev.josueamaya.pourline.grinder.GrindFix
import dev.josueamaya.pourline.session.ScaleError
import dev.josueamaya.pourline.session.ScaleTarget
import dev.josueamaya.pourline.settings.ExpertFeature
import dev.josueamaya.pourline.settings.LocalExperienceMode
import dev.josueamaya.pourline.ui.coffees.CoffeePicker
import dev.josueamaya.pourline.ui.coffees.CoffeePickerViewModel
import dev.josueamaya.pourline.ui.components.AntButton
import dev.josueamaya.pourline.ui.components.AntButtonType
import dev.josueamaya.pourline.ui.components.AntCard
import dev.josueamaya.pourline.ui.components.AntIconButton
import dev.josueamaya.pourline.ui.components.AntIcons
import dev.josueamaya.pourline.ui.components.AntInput
import dev.josueamaya.pourline.ui.components.AntInputStatus
import dev.josueamaya.pourline.ui.components.AntSegmented
import dev.josueamaya.pourline.ui.components.AntSegmentedOption
import dev.josueamaya.pourline.ui.components.AntMessageHost
import dev.josueamaya.pourline.ui.components.AntStatus
import dev.josueamaya.pourline.ui.components.AntText
import dev.josueamaya.pourline.ui.components.AntTextType
import dev.josueamaya.pourline.ui.components.AntTopBar
import dev.josueamaya.pourline.ui.components.showAntMessage
import dev.josueamaya.pourline.ui.grinders.GrindCard
import dev.josueamaya.pourline.ui.scale.CoffeeSelectRow
import dev.josueamaya.pourline.ui.scale.TargetPicker
import dev.josueamaya.pourline.ui.scale.TargetPickerViewModel
import dev.josueamaya.pourline.ui.scale.TargetSelectRow
import dev.josueamaya.pourline.ui.theme.AntSize
import dev.josueamaya.pourline.ui.theme.AntTheme
import dev.josueamaya.pourline.ui.tour.TourHost
import dev.josueamaya.pourline.ui.tour.Tours
import dev.josueamaya.pourline.ui.tour.tourAnchor
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Preparar, la raíz de la primera pestaña: la receta y el café, la dosis y el ratio, y "Empezar". Con báscula
 * ([PrepareUiState.useScale]) se añaden la tarjeta de báscula, "Empezar" habilitado con la báscula `Ready` y "Empezar
 * sin báscula" como respaldo; sin báscula, un solo "Empezar" abre la preparación sin báscula.
 *
 * Un espresso solo se prepara con báscula (SPEC-015, revisión 2): sin ella no se ofrece el selector "Filtrado /
 * Espresso" ni las recetas de espresso, y una receta de espresso ya elegida se conserva con "Empezar" deshabilitado y un
 * aviso. Con báscula pero sin conectar, un espresso no ofrece "Empezar sin báscula" y "Empezar" pide conectarla
 * ([connectRequest]); filtrando, todo queda como antes. Ver [startButtons].
 */
@Composable
fun PrepareScreen(
  viewModel: PrepareViewModel,
  scanner: DeviceScanner,
  pickerViewModel: TargetPickerViewModel,
  coffeePickerViewModel: CoffeePickerViewModel,
  onOpenSettings: () -> Unit,
  onStart: () -> Unit,
  onManageRecipes: () -> Unit,
  onNewCoffee: () -> Unit,
  onAddGrinder: () -> Unit,
  onFixGrinder: (GrindFix, Long) -> Unit,
  onOpenConverter: ((ConverterArgs) -> Unit)? = null,
  onWeighBeans: () -> Unit = {},
) {
  val ui by viewModel.ui.collectAsStateWithLifecycle()
  val grind by viewModel.grind.collectAsStateWithLifecycle()
  val snackbar = remember { SnackbarHostState() }
  var sheetOpen by rememberSaveable { mutableStateOf(false) }
  var pickerOpen by rememberSaveable { mutableStateOf(false) }
  var coffeePickerOpen by rememberSaveable { mutableStateOf(false) }
  val simulatedName = stringResource(R.string.scale_simulation)
  // Los textos de la dosis y el ratio libres viven aquí: "Empezar sin báscula" necesita saber si valen. La clave los
  // reinicia al poner o quitar la receta, como cuando los campos salían de la composición, y tras "Pesar granos".
  var doseText by rememberSaveable(ui.target == null, ui.beanWeighs) { mutableStateOf(formatInput(ui.capturedDoseG ?: ui.plan.doseG)) }
  var ratioText by rememberSaveable(ui.target == null) { mutableStateOf(formatInput(ui.plan.ratio)) }
  // La dosis de una receta que se puede escalar; se reinicia al elegir otra receta y tras "Pesar granos".
  var recipeDoseText by rememberSaveable(ui.target?.key, ui.recipeNominalDoseG, ui.beanWeighs) {
    mutableStateOf(ui.recipeDoseG?.let(::formatInput).orEmpty())
  }
  val recipeDoseEditable = ui.target != null && ui.recipeNominalDoseG != null
  // La entrada libre de un espresso (SPEC-015); los textos viven aquí por lo mismo que los del filtrado.
  var espressoDoseText by rememberSaveable(ui.target == null, ui.beanWeighs) {
    mutableStateOf(formatInput(ui.capturedDoseG ?: ui.espressoFree.doseG))
  }
  var yieldText by rememberSaveable(ui.target == null) { mutableStateOf(ui.espressoFree.yieldG?.let(::formatInput).orEmpty()) }
  var timeMinText by rememberSaveable(ui.target == null) { mutableStateOf(ui.espressoFree.timeMinS?.toString().orEmpty()) }
  var timeMaxText by rememberSaveable(ui.target == null) { mutableStateOf(ui.espressoFree.timeMaxS?.toString().orEmpty()) }
  val freeEspresso = ui.target == null && ui.freeKind == FreeKind.ESPRESSO
  val espressoInputOk = !freeEspresso || checkEspressoFree(espressoDoseText, yieldText, timeMinText, timeMaxText) != null

  val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
    viewModel.refreshPermissions()
  }
  val enableLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
  // La notificación de la preparación en curso; si se niega, la sesión sigue igual en segundo plano.
  val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
  val context = LocalContext.current
  // El usuario puede cambiar los permisos desde Ajustes del sistema.
  LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refreshPermissions() }

  val commandError = stringResource(R.string.scale_error_command)
  val saveError = stringResource(R.string.scale_error_save)
  val cancelledShotText = stringResource(R.string.prepare_espresso_cancelled)
  // Un shot de espresso cancelado sin guardar se da por visto; solo sin gotas en 60 s se avisa (a mano, no).
  LaunchedEffect(ui.cancelledShot) {
    val shot = ui.cancelledShot ?: return@LaunchedEffect
    if (shot.noDrops) snackbar.showAntMessage(cancelledShotText, AntStatus.Warning)
    viewModel.acknowledgeCancelledShot()
  }
  val removedError = stringResource(R.string.target_error_removed)
  val unreadableError = stringResource(R.string.target_error_unreadable)
  LaunchedEffect(viewModel) {
    viewModel.errors.collect { error ->
      val text = when (error) {
        is ScaleError.Command -> error.detail ?: commandError
        ScaleError.SaveFailed -> saveError
        ScaleError.TargetRemoved -> removedError
        ScaleError.TargetUnreadable -> unreadableError
      }
      snackbar.showAntMessage(text, AntStatus.Error)
    }
  }

  val actions = ScaleCardActions(
    onGrantPermissions = { permissionLauncher.launch(BLUETOOTH_PERMISSIONS) },
    onEnableBluetooth = { enableLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) },
    onOpenSheet = { sheetOpen = true },
    onConnect = viewModel::connectLast,
    onRetry = viewModel::retry,
    onDisconnect = viewModel::disconnect,
    onPowerOff = viewModel::powerOff,
  )

  Scaffold(
    containerColor = AntTheme.colors.bgLayout,
    topBar = {
      AntTopBar(
        title = stringResource(R.string.tab_prepare),
        actions = {
          AntIconButton(
            AntIcons.Settings,
            contentDescription = stringResource(R.string.settings_open),
            onClick = onOpenSettings,
            modifier = Modifier.tourAnchor("prepare_settings").testTag("prepare_settings"),
          )
        },
      )
    },
    snackbarHost = { AntMessageHost(snackbar) },
  ) { padding ->
    Column(
      Modifier
        .fillMaxSize()
        .padding(padding)
        .verticalScroll(rememberScrollState())
        .padding(AntTheme.spacing.base),
      verticalArrangement = Arrangement.spacedBy(AntTheme.spacing.sm),
    ) {
      if (ui.useScale) ScaleCard(ui.card, actions, Modifier.tourAnchor("scale_card"))
      TargetSelectRow(
        ui.target,
        enabled = true,
        onClick = { pickerOpen = true },
        modifier = Modifier.tourAnchor("prepare_recipe").testTag("prepare_recipe"),
        label = stringResource(R.string.prepare_recipe),
        onClear = { viewModel.selectTarget(null) },
      )
      CoffeeSelectRow(
        ui.coffee,
        enabled = true,
        onClick = { coffeePickerOpen = true },
        modifier = Modifier.tourAnchor("prepare_coffee").testTag("prepare_coffee"),
        onClear = { viewModel.selectCoffee(null) },
      )
      DoseCard(
        ui,
        viewModel,
        doseText = doseText,
        onDoseText = { doseText = it },
        ratioText = ratioText,
        onRatioText = { ratioText = it },
        recipeDoseText = recipeDoseText.takeIf { recipeDoseEditable },
        onRecipeDoseText = { recipeDoseText = it },
        onWeighBeans = onWeighBeans.takeIf { ui.useScale && ui.canStart },
        espresso = EspressoTexts(
          dose = espressoDoseText,
          yield = yieldText,
          min = timeMinText,
          max = timeMaxText,
          onChange = { dose, yield, min, max ->
            espressoDoseText = dose
            yieldText = yield
            timeMinText = min
            timeMaxText = max
            checkEspressoFree(dose, yield, min, max)?.let(viewModel::setEspressoFree)
          },
        ),
      )
      GrindCard(
        state = grind,
        mode = LocalExperienceMode.current,
        onChoose = viewModel::chooseGrinder,
        onAddGrinder = onAddGrinder,
        onFix = onFixGrinder,
        onOpenConverter = onOpenConverter,
        modifier = Modifier.tourAnchor("grind_card"),
      )
      val canStartScaleless = canStartScaleless(
        hasTarget = ui.target != null,
        doseText = doseText,
        ratioText = ratioText,
        recipeDoseText = recipeDoseText.takeIf { recipeDoseEditable },
      )
      val startScaleless = {
        if (context.needsNotificationPermission()) notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        viewModel.startScalelessSession()
        onStart()
      }
      val buttons = startButtons(useScale = ui.useScale, ready = ui.canStart, espresso = ui.isEspresso)
      if (ui.useScale) {
        // "Empezar" con un espresso y la báscula sin conectar pide conectarla; no abre la sesión (D49).
        val connect = connectRequest(ui.card)
        Column(verticalArrangement = Arrangement.spacedBy(AntTheme.spacing.xs)) {
          AntButton(
            text = stringResource(R.string.prepare_start),
            onClick = {
              if (buttons.main == StartAction.CONNECT) {
                when (connect) {
                  ConnectRequest.GRANT_PERMISSIONS -> actions.onGrantPermissions()
                  ConnectRequest.ENABLE_BLUETOOTH -> actions.onEnableBluetooth()
                  ConnectRequest.OPEN_SHEET -> actions.onOpenSheet()
                  null -> Unit
                }
              } else {
                if (context.needsNotificationPermission()) notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                viewModel.startSession()
                onStart()
              }
            },
            modifier = Modifier.fillMaxWidth().tourAnchor("prepare_start").testTag("prepare_start"),
            type = AntButtonType.Primary,
            size = AntSize.Large,
            enabled = when (buttons.main) {
              StartAction.SCALE -> espressoInputOk
              StartAction.CONNECT -> connect != null
              else -> false
            },
          )
          if (!ui.canStart) {
            AntText(
              stringResource(R.string.prepare_start_disabled),
              Modifier.fillMaxWidth().testTag("prepare_start_hint"),
              type = AntTextType.Secondary,
            )
          }
          // El respaldo sin báscula (SPEC-007): la báscula no interviene. Un espresso no lo tiene.
          if (buttons.scalelessLink) {
            AntButton(
              text = stringResource(R.string.prepare_start_scaleless),
              onClick = startScaleless,
              modifier = Modifier.fillMaxWidth().tourAnchor("prepare_start_scaleless").testTag("prepare_start_scaleless"),
              type = AntButtonType.Link,
              enabled = canStartScaleless,
            )
          }
        }
      } else {
        // Sin báscula, el único "Empezar" es el de la preparación sin báscula; conserva su ancla y su paso del recorrido.
        // Con una referencia de espresso ya elegida queda deshabilitado y avisa (D50).
        Column(verticalArrangement = Arrangement.spacedBy(AntTheme.spacing.xs)) {
          AntButton(
            text = stringResource(R.string.prepare_start),
            onClick = startScaleless,
            modifier = Modifier.fillMaxWidth().tourAnchor("prepare_start_scaleless").testTag("prepare_start_scaleless"),
            type = AntButtonType.Primary,
            size = AntSize.Large,
            enabled = buttons.main == StartAction.SCALELESS && canStartScaleless,
          )
          if (buttons.main == StartAction.BLOCKED) {
            AntText(
              stringResource(R.string.prepare_espresso_needs_scale),
              Modifier.fillMaxWidth().testTag("prepare_start_hint"),
              type = AntTextType.Secondary,
            )
          }
        }
      }
    }
  }

  // El recorrido general (SPEC-008): señala la pantalla y, al final, las pestañas.
  TourHost(Tours.prepare)

  if (sheetOpen) {
    ConnectionSheet(
      scanner = scanner,
      onDevice = { address, name ->
        sheetOpen = false
        viewModel.connect(ScaleTarget.Real(address, name))
      },
      // La báscula simulada es una herramienta de desarrollo: solo existe en las builds de debug.
      onSimulated = if (BuildConfig.DEBUG) {
        {
          sheetOpen = false
          viewModel.connect(ScaleTarget.Simulated(simulatedName))
        }
      } else {
        null
      },
      onClose = { sheetOpen = false },
    )
  }

  if (coffeePickerOpen) {
    val coffees by coffeePickerViewModel.pickable.collectAsStateWithLifecycle()
    CoffeePicker(
      coffees = coffees,
      selectedId = ui.coffee?.id,
      onSelect = viewModel::selectCoffee,
      onClear = if (ui.coffee != null) ({ viewModel.selectCoffee(null) }) else null,
      onNew = {
        coffeePickerOpen = false
        viewModel.requestNewCoffee()
        onNewCoffee()
      },
      onClose = { coffeePickerOpen = false },
    )
  }

  // Las listas solo se recogen con el selector abierto.
  if (pickerOpen) {
    val recipes by pickerViewModel.recipes.collectAsStateWithLifecycle()
    val brews by pickerViewModel.brews.collectAsStateWithLifecycle()
    val catalog by pickerViewModel.catalog.ui.collectAsStateWithLifecycle()
    TargetPicker(
      recipes = pickableRecipes(recipes, ui.useScale),
      brews = pickableBrews(brews, ui.useScale),
      active = ui.target?.key,
      onSelect = {
        viewModel.selectTarget(it)
        pickerOpen = false
      },
      onClear = {
        viewModel.selectTarget(null)
        pickerOpen = false
      },
      onManageRecipes = {
        pickerOpen = false
        onManageRecipes()
      },
      onClose = { pickerOpen = false },
      catalog = catalog,
      onCatalogQuery = pickerViewModel.catalog::setQuery,
      onCatalogMethod = pickerViewModel.catalog::setMethod,
      onCatalogRoast = pickerViewModel.catalog::setRoast,
      onCatalogClearFilters = pickerViewModel.catalog::clearFilters,
      onCatalogShown = pickerViewModel.catalog::onShown,
      showBrews = LocalExperienceMode.current.shows(ExpertFeature.TARGET_FROM_BREW),
    )
  }
}

/**
 * Con receta, el ratio y el agua son suyos y de solo lectura; la dosis se edita si la receta la tiene ([recipeDoseText]
 * no es `null`) y la receta se escala a ella. Sin receta se editan la dosis y el ratio. Las tres columnas comparten etiqueta y alto de fila.
 */
@Composable
private fun DoseCard(
  ui: PrepareUiState,
  viewModel: PrepareViewModel,
  doseText: String,
  onDoseText: (String) -> Unit,
  ratioText: String,
  onRatioText: (String) -> Unit,
  recipeDoseText: String?,
  onRecipeDoseText: (String) -> Unit,
  onWeighBeans: (() -> Unit)?,
  espresso: EspressoTexts,
) {
  AntCard(Modifier.fillMaxWidth().tourAnchor("prepare_dose_card").testTag("prepare_dose_card")) {
    val espressoRecipe = ui.espressoTarget
    if (ui.target != null) {
      Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(AntTheme.spacing.sm)) {
        if (recipeDoseText != null) {
          DoseInput(
            label = stringResource(R.string.prepare_dose),
            value = recipeDoseText,
            onValueChange = {
              onRecipeDoseText(it)
              viewModel.setRecipeDose(it)
            },
            valid = (if (espressoRecipe != null) parseEspressoDose(recipeDoseText) else parseFreeDose(recipeDoseText)) != null,
            tag = "prepare_dose",
            modifier = Modifier.weight(1f),
            suffix = stringResource(R.string.prepare_grams),
          )
        } else {
          DoseValue(stringResource(R.string.prepare_dose), stringResource(R.string.prepare_empty_value), "prepare_dose", Modifier.weight(1f))
        }
        if (espressoRecipe != null) {
          // Un espresso: Dosis, Rendimiento y Ratio.
          YieldValue(ui.waterG, Modifier.weight(1f))
          RatioValue(ui.recipeRatio, Modifier.weight(1f))
        } else {
          RatioValue(ui.recipeRatio, Modifier.weight(1f))
          WaterValue(ui, Modifier.weight(1f))
        }
      }
      val dose = recipeDoseText
      val doseInvalid = dose != null && (if (espressoRecipe != null) parseEspressoDose(dose) else parseFreeDose(dose)) == null
      when {
        doseInvalid -> AntText(
          stringResource(if (espressoRecipe != null) R.string.prepare_espresso_range_error else R.string.prepare_dose_range_error),
          Modifier.testTag("prepare_range_error"),
          type = AntTextType.Danger,
          style = AntTheme.typography.textSM,
        )
        ui.recipeScaled -> AntText(
          stringResource(R.string.prepare_recipe_scaled, formatGrams(ui.recipeNominalDoseG ?: 0.0)),
          Modifier.testTag("prepare_recipe_scaled"),
          type = AntTextType.Secondary,
          style = AntTheme.typography.textSM,
        )
      }
      if (espressoRecipe?.timeMinS != null && espressoRecipe.timeMaxS != null) {
        AntText(
          stringResource(R.string.espresso_time_range, espressoRecipe.timeMinS, espressoRecipe.timeMaxS),
          Modifier.testTag("prepare_espresso_range"),
          type = AntTextType.Secondary,
          style = AntTheme.typography.textSM,
        )
      }
    } else {
      // Un espresso solo se prepara con báscula: sin ella no se ofrece el selector (SPEC-015, revisión 2).
      if (ui.useScale) {
        AntSegmented(
          options = listOf(
            AntSegmentedOption(FreeKind.FILTER, stringResource(R.string.prepare_kind_filter)),
            AntSegmentedOption(FreeKind.ESPRESSO, stringResource(R.string.prepare_kind_espresso)),
          ),
          selected = ui.freeKind,
          onSelect = viewModel::setFreeKind,
          modifier = Modifier.fillMaxWidth().testTag("prepare_kind"),
        )
      }
      if (ui.freeKind == FreeKind.ESPRESSO) {
        EspressoFreeFields(espresso)
      } else {
        FreeFields(ui, viewModel, doseText, onDoseText, ratioText, onRatioText)
      }
    }
    // Con la báscula conectada: pesar el café en grano antes de molerlo y usarlo como dosis.
    if (onWeighBeans != null) {
      AntButton(
        text = stringResource(R.string.weigh_beans_open),
        onClick = onWeighBeans,
        modifier = Modifier.testTag("prepare_weigh_beans"),
        type = AntButtonType.Link,
        size = AntSize.Small,
        icon = AntIcons.Scale,
      )
    }
  }
}

@Composable
private fun FreeFields(
  ui: PrepareUiState,
  viewModel: PrepareViewModel,
  doseText: String,
  onDoseText: (String) -> Unit,
  ratioText: String,
  onRatioText: (String) -> Unit,
) {
  val doseValid = parseFreeDose(doseText) != null
  val ratioValid = parseFreeRatio(ratioText) != null
  Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(AntTheme.spacing.sm)) {
    DoseInput(
      label = stringResource(R.string.prepare_dose),
      value = doseText,
      onValueChange = {
        onDoseText(it)
        viewModel.setDose(it)
      },
      valid = doseValid,
      tag = "prepare_dose",
      modifier = Modifier.weight(1f),
      suffix = stringResource(R.string.prepare_grams),
    )
    DoseInput(
      label = stringResource(R.string.prepare_ratio),
      value = ratioText,
      onValueChange = {
        onRatioText(it)
        viewModel.setRatio(it)
      },
      valid = ratioValid,
      tag = "prepare_ratio",
      modifier = Modifier.weight(1f),
      prefix = stringResource(R.string.prepare_ratio_prefix),
    )
    WaterValue(ui, Modifier.weight(1f))
  }
  if (!doseValid || !ratioValid) {
    AntText(
      stringResource(R.string.prepare_range_error),
      Modifier.testTag("prepare_range_error"),
      type = AntTextType.Danger,
      style = AntTheme.typography.textSM,
    )
  }
}

/** Los textos de la entrada libre de espresso y cómo se cambian (dosis, rendimiento, tiempo mínimo y máximo). */
private class EspressoTexts(
  val dose: String,
  val yield: String,
  val min: String,
  val max: String,
  val onChange: (dose: String, yield: String, min: String, max: String) -> Unit,
)

/** Dosis, rendimiento (opcional) y ratio, y debajo el rango de tiempo del shot (opcional, los dos o ninguno). */
@Composable
private fun EspressoFreeFields(texts: EspressoTexts) {
  val doseValid = parseEspressoDose(texts.dose) != null
  val yieldValid = texts.yield.isBlank() || parseEspressoYield(texts.yield) != null
  val timesValid = isShotRangeValid(texts.min, texts.max)
  val optional = stringResource(R.string.prepare_optional)
  val ratio = parseEspressoDose(texts.dose)?.let { dose -> parseEspressoYield(texts.yield)?.let { it / dose } }
  Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(AntTheme.spacing.sm)) {
    DoseInput(
      label = stringResource(R.string.prepare_dose),
      value = texts.dose,
      onValueChange = { texts.onChange(it, texts.yield, texts.min, texts.max) },
      valid = doseValid,
      tag = "prepare_dose",
      modifier = Modifier.weight(1f),
      suffix = stringResource(R.string.prepare_grams),
    )
    DoseInput(
      label = stringResource(R.string.prepare_yield),
      value = texts.yield,
      onValueChange = { texts.onChange(texts.dose, it, texts.min, texts.max) },
      valid = yieldValid,
      tag = "prepare_yield",
      modifier = Modifier.weight(1f),
      suffix = stringResource(R.string.prepare_grams),
      placeholder = optional,
    )
    RatioValue(ratio, Modifier.weight(1f))
  }
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AntTheme.spacing.sm)) {
    DoseInput(
      label = stringResource(R.string.prepare_time_min),
      value = texts.min,
      onValueChange = { texts.onChange(texts.dose, texts.yield, it, texts.max) },
      valid = timesValid,
      tag = "prepare_time_min",
      modifier = Modifier.weight(1f),
      suffix = stringResource(R.string.prepare_seconds),
      placeholder = optional,
      keyboardType = KeyboardType.Number,
    )
    DoseInput(
      label = stringResource(R.string.prepare_time_max),
      value = texts.max,
      onValueChange = { texts.onChange(texts.dose, texts.yield, texts.min, it) },
      valid = timesValid,
      tag = "prepare_time_max",
      modifier = Modifier.weight(1f),
      suffix = stringResource(R.string.prepare_seconds),
      placeholder = optional,
      keyboardType = KeyboardType.Number,
    )
  }
  if (!doseValid || !yieldValid || !timesValid) {
    AntText(
      stringResource(R.string.prepare_espresso_range_error),
      Modifier.testTag("prepare_range_error"),
      type = AntTextType.Danger,
      style = AntTheme.typography.textSM,
    )
  }
}

/** La etiqueta de una columna de la tarjeta de dosis: la misma para los campos y para los valores calculados. */
@Composable
private fun DoseLabel(text: String) {
  AntText(text, type = AntTextType.Secondary, style = AntTheme.typography.textSM)
}

@Composable
private fun DoseInput(
  label: String,
  value: String,
  onValueChange: (String) -> Unit,
  valid: Boolean,
  tag: String,
  modifier: Modifier,
  prefix: String? = null,
  suffix: String? = null,
  placeholder: String? = null,
  keyboardType: KeyboardType = KeyboardType.Decimal,
) {
  Column(modifier, verticalArrangement = Arrangement.spacedBy(AntTheme.spacing.xxs)) {
    DoseLabel(label)
    AntInput(
      value = value,
      onValueChange = onValueChange,
      modifier = Modifier.fillMaxWidth().testTag(tag),
      placeholder = placeholder,
      prefix = prefix?.let { { AntText(it, type = AntTextType.Secondary) } },
      suffix = suffix?.let { { AntText(it, type = AntTextType.Secondary) } },
      status = if (valid) AntInputStatus.Default else AntInputStatus.Error,
      keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
    )
  }
}

/**
 * Un valor de solo lectura: la misma etiqueta que un campo y, debajo, el valor centrado en el alto que ocupa el campo
 * vecino (la fila de la tarjeta mide sus columnas con `IntrinsicSize.Min`), así queda a la altura de su texto.
 */
@Composable
private fun DoseValue(label: String, value: String, tag: String, modifier: Modifier, suffix: String? = null) {
  Column(
    modifier.fillMaxHeight().semantics(mergeDescendants = true) {}.testTag(tag),
    verticalArrangement = Arrangement.spacedBy(AntTheme.spacing.xxs),
  ) {
    DoseLabel(label)
    // La caja centra en vertical; dentro, el valor y su unidad comparten línea base (que anula el centrado de una fila).
    Box(
      Modifier.weight(1f).fillMaxWidth().heightIn(min = AntTheme.controlHeight.of(AntSize.Middle)),
      contentAlignment = Alignment.CenterStart,
    ) {
      Row(horizontalArrangement = Arrangement.spacedBy(AntTheme.spacing.xxs)) {
        Text(
          value,
          Modifier.alignByBaseline(),
          color = AntTheme.colors.text,
          style = AntTheme.typography.textLG.copy(fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum"),
          maxLines = 1,
        )
        suffix?.let { Text(it, Modifier.alignByBaseline(), color = AntTheme.colors.textSecondary, style = AntTheme.typography.text) }
      }
    }
  }
}

/** El ratio de solo lectura de la tarjeta de dosis; "—" sin él. */
@Composable
private fun RatioValue(ratio: Double?, modifier: Modifier) {
  DoseValue(
    label = stringResource(R.string.prepare_ratio),
    value = ratio?.let { stringResource(R.string.prepare_ratio_value, formatRatio(it)) } ?: stringResource(R.string.prepare_empty_value),
    tag = "prepare_ratio",
    modifier = modifier,
  )
}

/** El rendimiento objetivo de un espresso con receta; "—" sin él. */
@Composable
private fun YieldValue(yieldG: Double, modifier: Modifier) {
  val known = yieldG > 0
  DoseValue(
    label = stringResource(R.string.prepare_yield),
    value = if (known) formatGrams(yieldG) else stringResource(R.string.prepare_empty_value),
    tag = "prepare_yield",
    modifier = modifier,
    suffix = if (known) stringResource(R.string.prepare_grams) else null,
  )
}

@Composable
private fun WaterValue(ui: PrepareUiState, modifier: Modifier) {
  DoseValue(stringResource(R.string.prepare_water), formatGrams(ui.waterG), "prepare_water", modifier, suffix = stringResource(R.string.prepare_grams))
}

/** Gramos sin decimales si son enteros y con uno si no: "240" y "275,4". */
internal fun formatGrams(grams: Double): String =
  if (abs(grams - grams.roundToInt()) < 0.05) grams.roundToInt().toString() else String.format(Locale.getDefault(), "%.1f", grams)

private fun formatRatio(ratio: Double): String = String.format(Locale.getDefault(), "%.1f", ratio)

/** El valor inicial de un campo, con un decimal ("15,0"). */
private fun formatInput(value: Double): String = String.format(Locale.getDefault(), "%.1f", value)

/** Android 13+ pide permiso para mostrar la notificación de la preparación en curso. */
private fun Context.needsNotificationPermission(): Boolean =
  Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
    ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
