package dev.josueamaya.pourline.ui.settings

import android.bluetooth.BluetoothAdapter
import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.josueamaya.pourline.R
import dev.josueamaya.pourline.ble.BLUETOOTH_PERMISSIONS
import dev.josueamaya.pourline.protocol.ScaleModel
import dev.josueamaya.pourline.protocol.WeightUnit
import dev.josueamaya.pourline.session.DeviceSetting
import dev.josueamaya.pourline.session.Precision
import dev.josueamaya.pourline.session.Sensitivity
import dev.josueamaya.pourline.session.SettingError
import dev.josueamaya.pourline.settings.ExpertFeature
import dev.josueamaya.pourline.settings.LocalExperienceMode
import dev.josueamaya.pourline.ui.components.AntAlert
import dev.josueamaya.pourline.ui.components.AntButton
import dev.josueamaya.pourline.ui.components.AntCard
import dev.josueamaya.pourline.ui.components.AntEmpty
import dev.josueamaya.pourline.ui.components.AntIconButton
import dev.josueamaya.pourline.ui.components.AntIcons
import dev.josueamaya.pourline.ui.components.AntMessageHost
import dev.josueamaya.pourline.ui.components.AntModal
import dev.josueamaya.pourline.ui.components.AntSegmented
import dev.josueamaya.pourline.ui.components.AntSegmentedOption
import dev.josueamaya.pourline.ui.components.AntSelect
import dev.josueamaya.pourline.ui.components.AntSelectOption
import dev.josueamaya.pourline.ui.components.AntSpin
import dev.josueamaya.pourline.ui.components.AntSpinSize
import dev.josueamaya.pourline.ui.components.AntStatus
import dev.josueamaya.pourline.ui.components.AntSwitch
import dev.josueamaya.pourline.ui.components.AntText
import dev.josueamaya.pourline.ui.components.AntTextType
import dev.josueamaya.pourline.ui.components.AntTopBar
import dev.josueamaya.pourline.ui.components.AntButtonType
import dev.josueamaya.pourline.ui.components.showAntMessage
import dev.josueamaya.pourline.ui.theme.AntTheme

/**
 * Ajustes > Mi báscula (SPEC-013 §3.6): con la báscula conectada, su información, sus ajustes y "Olvidar"; sin conexión,
 * la última información conocida y el botón de conectar; sin báscula recordada, una invitación a conectar una en Preparar.
 * [onOpenPrepare] vuelve a Preparar.
 */
@Composable
fun ScaleDeviceScreen(viewModel: ScaleDeviceViewModel, onBack: () -> Unit, onOpenPrepare: () -> Unit) {
  val view by viewModel.ui.collectAsStateWithLifecycle()
  val snackbar = remember { SnackbarHostState() }
  val context = LocalContext.current
  var unpairName by rememberSaveable { mutableStateOf<String?>(null) }

  val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
    viewModel.refreshPermissions()
    if (granted.values.all { it }) viewModel.connect()
  }
  val enableLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
  // El usuario puede cambiar los permisos desde Ajustes del sistema.
  LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refreshPermissions() }

  val rejected = stringResource(R.string.scale_device_rejected)
  val noResponse = stringResource(R.string.scale_device_no_response)
  LaunchedEffect(viewModel) {
    viewModel.events.collect { event ->
      when (event) {
        is ScaleDeviceEvent.Error ->
          snackbar.showAntMessage(if (event.error == SettingError.REJECTED) rejected else noResponse, AntStatus.Error)
        is ScaleDeviceEvent.Unpair -> unpairName = event.name
      }
    }
  }

  Scaffold(
    containerColor = AntTheme.colors.bgLayout,
    topBar = {
      AntTopBar(
        title = stringResource(R.string.scale_device_title),
        navigationIcon = {
          AntIconButton(AntIcons.ArrowLeft, contentDescription = stringResource(R.string.scale_back), onClick = onBack)
        },
      )
    },
    snackbarHost = { AntMessageHost(snackbar) },
  ) { padding ->
    Column(
      Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(AntTheme.spacing.base),
      verticalArrangement = Arrangement.spacedBy(AntTheme.spacing.base),
    ) {
      when (val current = view) {
        is ScaleDeviceView.Connected -> ConnectedContent(current, viewModel)
        is ScaleDeviceView.Offline -> OfflineContent(
          current,
          onGrant = { permissionLauncher.launch(BLUETOOTH_PERMISSIONS) },
          onEnable = { enableLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) },
          onConnect = viewModel::connect,
        )
        ScaleDeviceView.NoScale -> NoScaleContent(onOpenPrepare)
      }
    }
  }

  unpairName?.let { name ->
    AntModal(
      title = stringResource(R.string.scale_device_unpair_title),
      text = stringResource(R.string.scale_device_unpair_text, name),
      confirmText = stringResource(R.string.scale_device_unpair_open),
      cancelText = stringResource(R.string.scale_device_unpair_close),
      onConfirm = {
        unpairName = null
        try {
          context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
          // Sin pantalla de ajustes de Bluetooth: el aviso ya dijo qué hacer.
        }
      },
      onDismiss = { unpairName = null },
      testTag = "scale_unpair_notice",
    )
  }
}

@Composable
private fun ConnectedContent(view: ScaleDeviceView.Connected, viewModel: ScaleDeviceViewModel) {
  val settings = view.settings
  val enabled = !view.busy
  var renaming by rememberSaveable { mutableStateOf(false) }
  var confirmingForget by rememberSaveable { mutableStateOf(false) }

  Column(Modifier.testTag("scale_device_connected"), verticalArrangement = Arrangement.spacedBy(AntTheme.spacing.base)) {
    // `busy` también vale mientras se olvida o se apaga la báscula: la nota solo explica la preparación en curso.
    if (view.busy && !settings.forgetting && !settings.poweringOff) {
      AntAlert(stringResource(R.string.scale_device_busy), Modifier.testTag("scale_device_busy"), type = AntStatus.Info)
    }
    AntCard(Modifier.fillMaxWidth(), title = stringResource(R.string.scale_device_info)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
          InfoRow(stringResource(R.string.scale_device_name), view.name.ifBlank { unknownText() }, "scale_device_name")
          if (settings.renameChange.pending != null) Applying()
        }
        AntIconButton(
          AntIcons.Edit,
          contentDescription = stringResource(R.string.scale_device_rename),
          onClick = { renaming = true },
          modifier = Modifier.testTag("scale_device_rename"),
          enabled = enabled && settings.renameChange.pending == null,
        )
      }
      InfoRow(stringResource(R.string.scale_device_model), modelText(view.model), "scale_device_model")
      InfoRow(stringResource(R.string.scale_device_firmware), view.firmware ?: unknownText(), "scale_device_firmware")
      InfoRow(stringResource(R.string.scale_device_serial), view.serial ?: unknownText(), "scale_device_serial")
      InfoRow(
        stringResource(R.string.scale_device_battery),
        view.batteryPercent?.let { stringResource(R.string.scale_battery_short, it) } ?: unknownText(),
        "scale_device_battery",
      )
    }
    AntCard(Modifier.fillMaxWidth(), title = stringResource(R.string.scale_device_settings)) {
      SoundRow(settings.sound, enabled, viewModel::setSound)
      UnitRow(view.unit, settings.unitChange.pending, enabled, viewModel::setUnit)
      StandbyRow(settings.standbyMinutes, enabled, viewModel::setStandbyMinutes)
      if (LocalExperienceMode.current.shows(ExpertFeature.SCALE_TUNING)) {
        SensitivityRow(settings.sensitivity, enabled, viewModel::setSensitivity)
        PrecisionRow(settings.precision, enabled, viewModel::setPrecision)
      }
    }
    AntCard(Modifier.fillMaxWidth(), title = stringResource(R.string.scale_device_actions)) {
      // La simulada no se apaga: solo se desconecta.
      if (!view.simulated) {
        AntButton(
          stringResource(if (settings.poweringOff) R.string.scale_device_powering_off else R.string.scale_device_power_off),
          viewModel::powerOff,
          Modifier.fillMaxWidth().testTag("scale_device_power_off"),
          enabled = enabled,
        )
      }
      AntButton(
        stringResource(R.string.scale_device_forget),
        { confirmingForget = true },
        Modifier.fillMaxWidth().testTag("scale_device_forget"),
        danger = true,
        enabled = enabled,
      )
    }
  }

  if (renaming) {
    ScaleRenameDialog(
      initialName = view.name,
      maxBytes = settings.nameMaxBytes,
      onSave = { name ->
        renaming = false
        viewModel.rename(name)
      },
      onDismiss = { renaming = false },
    )
  }
  if (confirmingForget) {
    // El diálogo sigue abierto mientras espera a la báscula; al terminar, la vista cambia y se va con ella.
    AntModal(
      title = stringResource(R.string.scale_device_forget_title),
      text = stringResource(R.string.scale_device_forget_text),
      confirmText = stringResource(if (settings.forgetting) R.string.scale_device_forgetting else R.string.scale_device_forget_confirm),
      cancelText = stringResource(R.string.scale_device_forget_cancel),
      onConfirm = { if (!settings.forgetting) viewModel.forget() },
      onDismiss = { if (!settings.forgetting) confirmingForget = false },
      danger = true,
      testTag = "scale_forget_dialog",
    )
  }
}

@Composable
private fun SoundRow(setting: DeviceSetting<Boolean>, enabled: Boolean, onChange: (Boolean) -> Unit) {
  when (setting) {
    DeviceSetting.Unsupported -> Unit
    DeviceSetting.Reading -> ReadingRow(stringResource(R.string.scale_device_sound))
    is DeviceSetting.Known -> Column {
      Row(verticalAlignment = Alignment.CenterVertically) {
        AntText(stringResource(R.string.scale_device_sound), Modifier.weight(1f))
        AntSwitch(
          checked = setting.pending ?: setting.value,
          onCheckedChange = onChange,
          modifier = Modifier.testTag("scale_device_sound"),
          enabled = enabled && setting.pending == null,
          loading = setting.pending != null,
        )
      }
      if (setting.pending != null) Applying()
    }
  }
}

@Composable
private fun UnitRow(unit: WeightUnit, pending: WeightUnit?, enabled: Boolean, onChange: (WeightUnit) -> Unit) {
  Column(verticalArrangement = Arrangement.spacedBy(AntTheme.spacing.xxs)) {
    AntText(stringResource(R.string.scale_device_unit), type = AntTextType.Secondary, style = AntTheme.typography.textSM)
    AntSegmented(
      options = WeightUnit.entries.map { AntSegmentedOption(it, it.symbol) },
      selected = pending ?: unit,
      onSelect = onChange,
      modifier = Modifier.fillMaxWidth().testTag("scale_device_unit"),
      enabled = enabled && pending == null,
    )
    if (pending != null) Applying()
  }
}

@Composable
private fun StandbyRow(setting: DeviceSetting<Int>, enabled: Boolean, onChange: (Int) -> Unit) {
  when (setting) {
    DeviceSetting.Unsupported -> Unit
    DeviceSetting.Reading -> ReadingRow(stringResource(R.string.scale_device_standby))
    is DeviceSetting.Known -> Column(verticalArrangement = Arrangement.spacedBy(AntTheme.spacing.xxs)) {
      val options = standbyOptions(setting.value).map { option ->
        val label = stringResource(if (option.current) R.string.scale_device_standby_current else R.string.scale_device_standby_value, option.minutes)
        AntSelectOption(option.minutes, label)
      }
      AntSelect(
        options = options,
        selected = setting.pending ?: setting.value,
        onSelect = onChange,
        label = stringResource(R.string.scale_device_standby),
        modifier = Modifier.fillMaxWidth(),
        enabled = enabled && setting.pending == null,
        testTag = "scale_device_standby",
      )
      if (setting.pending != null) Applying()
    }
  }
}

@Composable
private fun SensitivityRow(setting: DeviceSetting<Sensitivity>, enabled: Boolean, onChange: (Sensitivity) -> Unit) {
  when (setting) {
    DeviceSetting.Unsupported -> Unit
    DeviceSetting.Reading -> ReadingRow(stringResource(R.string.scale_device_sensitivity))
    is DeviceSetting.Known -> Column(verticalArrangement = Arrangement.spacedBy(AntTheme.spacing.xxs)) {
      AntText(stringResource(R.string.scale_device_sensitivity), type = AntTextType.Secondary, style = AntTheme.typography.textSM)
      AntSegmented(
        options = listOf(
          AntSegmentedOption(Sensitivity.HIGH, stringResource(R.string.scale_device_high)),
          AntSegmentedOption(Sensitivity.MEDIUM, stringResource(R.string.scale_device_medium)),
          AntSegmentedOption(Sensitivity.LOW, stringResource(R.string.scale_device_low)),
        ),
        selected = setting.pending ?: setting.value,
        onSelect = onChange,
        modifier = Modifier.fillMaxWidth().testTag("scale_device_sensitivity"),
        enabled = enabled && setting.pending == null,
      )
      if (setting.pending != null) Applying()
    }
  }
}

@Composable
private fun PrecisionRow(setting: DeviceSetting<Precision>, enabled: Boolean, onChange: (Precision) -> Unit) {
  when (setting) {
    DeviceSetting.Unsupported -> Unit
    DeviceSetting.Reading -> ReadingRow(stringResource(R.string.scale_device_precision))
    is DeviceSetting.Known -> Column(verticalArrangement = Arrangement.spacedBy(AntTheme.spacing.xxs)) {
      AntText(stringResource(R.string.scale_device_precision), type = AntTextType.Secondary, style = AntTheme.typography.textSM)
      AntSegmented(
        options = listOf(
          AntSegmentedOption(Precision.HIGH, stringResource(R.string.scale_device_high)),
          AntSegmentedOption(Precision.LOW, stringResource(R.string.scale_device_low)),
        ),
        selected = setting.pending ?: setting.value,
        onSelect = onChange,
        modifier = Modifier.fillMaxWidth().testTag("scale_device_precision"),
        enabled = enabled && setting.pending == null,
      )
      if (setting.pending != null) Applying()
    }
  }
}

/** Un ajuste cuya lectura aún no llegó: la fila con un indicador de carga. */
@Composable
private fun ReadingRow(label: String) {
  Row(verticalAlignment = Alignment.CenterVertically) {
    AntText(label, Modifier.weight(1f))
    AntSpin(size = AntSpinSize.Small)
  }
}

/** "Aplicando…" bajo el control que espera la confirmación de la báscula. */
@Composable
private fun Applying() {
  AntText(
    stringResource(R.string.scale_device_applying),
    Modifier.testTag("scale_device_applying"),
    type = AntTextType.Secondary,
    style = AntTheme.typography.textSM,
  )
}

@Composable
private fun InfoRow(label: String, value: String, tag: String) {
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(AntTheme.spacing.sm), verticalAlignment = Alignment.CenterVertically) {
    AntText(label, Modifier.weight(1f), type = AntTextType.Secondary)
    AntText(value, Modifier.testTag(tag), strong = true, textAlign = TextAlign.End)
  }
}

@Composable
private fun unknownText() = stringResource(R.string.scale_device_value_unknown)

@Composable
private fun modelText(model: ScaleModel?): String = when (model) {
  null -> unknownText()
  ScaleModel.UNKNOWN -> stringResource(R.string.scale_device_model_unknown)
  else -> model.displayName
}

@Composable
private fun OfflineContent(view: ScaleDeviceView.Offline, onGrant: () -> Unit, onEnable: () -> Unit, onConnect: () -> Unit) {
  val scale = view.scale
  Column(Modifier.testTag("scale_device_offline"), verticalArrangement = Arrangement.spacedBy(AntTheme.spacing.base)) {
    AntCard(Modifier.fillMaxWidth(), title = stringResource(R.string.scale_device_offline)) {
      InfoRow(stringResource(R.string.scale_device_name), scale.name, "scale_device_name")
      InfoRow(stringResource(R.string.scale_device_model), modelText(scale.model), "scale_device_model")
      InfoRow(stringResource(R.string.scale_device_firmware), scale.firmware ?: unknownText(), "scale_device_firmware")
      InfoRow(stringResource(R.string.scale_device_serial), scale.serialNumber ?: unknownText(), "scale_device_serial")
      AntText(stringResource(R.string.scale_device_offline_hint), Modifier.testTag("scale_device_offline_hint"), type = AntTextType.Secondary, style = AntTheme.typography.textSM)
    }
    AntButton(
      text = stringResource(
        when {
          view.action == OfflineAction.GRANT -> R.string.scale_card_grant
          view.action == OfflineAction.ENABLE -> R.string.scale_card_enable
          view.connecting -> R.string.scale_device_connecting
          else -> R.string.scale_card_connect
        },
      ),
      onClick = when (view.action) {
        OfflineAction.GRANT -> onGrant
        OfflineAction.ENABLE -> onEnable
        OfflineAction.CONNECT -> onConnect
      },
      modifier = Modifier.fillMaxWidth().testTag("scale_device_connect"),
      type = AntButtonType.Primary,
      enabled = !view.connecting,
      loading = view.connecting,
    )
  }
}

@Composable
private fun NoScaleContent(onOpenPrepare: () -> Unit) {
  AntEmpty(
    description = stringResource(R.string.scale_device_none_title),
    modifier = Modifier.testTag("scale_device_none"),
    action = {
      Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(AntTheme.spacing.sm)) {
        AntText(stringResource(R.string.scale_device_none_hint), type = AntTextType.Secondary, textAlign = TextAlign.Center)
        AntButton(
          stringResource(R.string.scale_device_go_prepare),
          onOpenPrepare,
          Modifier.testTag("scale_device_go_prepare"),
          type = AntButtonType.Primary,
        )
      }
    },
  )
}
