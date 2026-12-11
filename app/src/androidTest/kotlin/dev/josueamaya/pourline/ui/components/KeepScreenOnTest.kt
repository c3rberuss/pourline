package dev.josueamaya.pourline.ui.components

import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class KeepScreenOnTest {
  @get:Rule
  val rule = createComposeRule()

  @Test
  fun theScreenStaysOnOnlyWhileComposed() {
    var shown by mutableStateOf(true)
    lateinit var view: View
    rule.setContent {
      view = LocalView.current
      if (shown) KeepScreenOn()
    }
    rule.waitForIdle()
    assertTrue(view.keepScreenOn)

    shown = false
    rule.waitForIdle()
    assertFalse(view.keepScreenOn)
  }
}
