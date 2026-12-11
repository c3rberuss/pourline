package dev.josueamaya.pourline.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView

/** Mantiene la pantalla encendida mientras esta composición esté en pantalla (sesión, pesar granos). */
@Composable
fun KeepScreenOn() {
  val view = LocalView.current
  DisposableEffect(view) {
    view.keepScreenOn = true
    onDispose { view.keepScreenOn = false }
  }
}
