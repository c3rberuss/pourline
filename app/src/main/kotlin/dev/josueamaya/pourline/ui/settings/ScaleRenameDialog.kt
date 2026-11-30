package dev.josueamaya.pourline.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.window.Dialog
import dev.josueamaya.pourline.R
import dev.josueamaya.pourline.session.NameError
import dev.josueamaya.pourline.session.checkScaleName
import dev.josueamaya.pourline.ui.components.AntButton
import dev.josueamaya.pourline.ui.components.AntButtonType
import dev.josueamaya.pourline.ui.components.AntCard
import dev.josueamaya.pourline.ui.components.AntFormItem
import dev.josueamaya.pourline.ui.components.AntInput
import dev.josueamaya.pourline.ui.components.AntInputStatus
import dev.josueamaya.pourline.ui.components.AntText
import dev.josueamaya.pourline.ui.components.AntTextType
import dev.josueamaya.pourline.ui.components.ReportModalPresence
import dev.josueamaya.pourline.ui.theme.AntTheme

/**
 * Renombrar la báscula (SPEC-013 §3.6): un campo con el contador de bytes que quedan, el error si el nombre está vacío o
 * pasa de [maxBytes], y "Guardar" deshabilitado mientras no valga. [onSave] recibe el nombre ya recortado.
 */
@Composable
fun ScaleRenameDialog(initialName: String, maxBytes: Int, onSave: (String) -> Unit, onDismiss: () -> Unit) {
  ReportModalPresence()
  var text by rememberSaveable { mutableStateOf(initialName) }
  val check = checkScaleName(text, maxBytes)
  val error = when (check.error) {
    NameError.EMPTY -> stringResource(R.string.scale_device_rename_empty)
    NameError.TOO_LONG -> stringResource(R.string.scale_device_rename_too_long)
    null -> null
  }
  val remaining = check.remaining.coerceAtLeast(0)
  Dialog(onDismissRequest = onDismiss) {
    AntCard(Modifier.testTag("scale_rename_dialog"), title = stringResource(R.string.scale_device_rename_title)) {
      AntFormItem(label = stringResource(R.string.scale_device_name), error = error, errorTag = "scale_rename_error") {
        AntInput(
          value = text,
          onValueChange = { text = it },
          modifier = Modifier.fillMaxWidth().testTag("scale_rename_input"),
          status = if (error != null) AntInputStatus.Error else AntInputStatus.Default,
          keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
          keyboardActions = KeyboardActions(onDone = { if (check.error == null) onSave(check.name) }),
        )
      }
      AntText(
        pluralStringResource(R.plurals.scale_device_rename_bytes_left, remaining, remaining),
        Modifier.testTag("scale_rename_counter"),
        type = AntTextType.Secondary,
        style = AntTheme.typography.textSM,
      )
      Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(AntTheme.spacing.xs, Alignment.End),
      ) {
        AntButton(stringResource(R.string.scale_device_rename_cancel), onDismiss, modifier = Modifier.testTag("scale_rename_cancel"))
        AntButton(
          stringResource(R.string.scale_device_rename_save),
          { onSave(check.name) },
          modifier = Modifier.testTag("scale_rename_save"),
          type = AntButtonType.Primary,
          enabled = check.error == null,
        )
      }
    }
  }
}
