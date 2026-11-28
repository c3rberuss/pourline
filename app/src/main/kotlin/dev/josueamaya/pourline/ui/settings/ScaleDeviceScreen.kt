package dev.josueamaya.pourline.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.josueamaya.pourline.R
import dev.josueamaya.pourline.ui.components.AntIconButton
import dev.josueamaya.pourline.ui.components.AntIcons
import dev.josueamaya.pourline.ui.components.AntTopBar
import dev.josueamaya.pourline.ui.theme.AntTheme

/** Ajustes > Mi báscula (SPEC-013): la información y los ajustes de la báscula conectada, o la última conocida. */
@Composable
fun ScaleDeviceScreen(viewModel: ScaleDeviceViewModel, onBack: () -> Unit, onOpenPrepare: () -> Unit) {
  val view by viewModel.ui.collectAsStateWithLifecycle()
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
  ) { padding ->
    Column(
      Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(AntTheme.spacing.base),
      verticalArrangement = Arrangement.spacedBy(AntTheme.spacing.base),
    ) {
      val tag = when (view) {
        is ScaleDeviceView.Connected -> "scale_device_connected"
        is ScaleDeviceView.Offline -> "scale_device_offline"
        ScaleDeviceView.NoScale -> "scale_device_none"
      }
      Column(Modifier.testTag(tag)) {}
    }
  }
}
