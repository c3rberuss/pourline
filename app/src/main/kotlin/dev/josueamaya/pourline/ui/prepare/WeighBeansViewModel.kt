package dev.josueamaya.pourline.ui.prepare

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.josueamaya.pourline.session.ScaleSessionManager
import dev.josueamaya.pourline.settings.FreeBrewDefaults
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * "Pesar granos": pesa el café en grano antes de molerlo. El objetivo es la dosis que tenía Preparar al abrir la
 * pantalla; "Usar" la sustituye por lo pesado.
 */
class WeighBeansViewModel(
  private val manager: ScaleSessionManager,
  private val defaults: FreeBrewDefaults,
) : ViewModel() {
  private val objectiveG = weighObjectiveG(manager.ui.value, defaults.defaultDoseG.value)

  val ui: StateFlow<WeighBeansView> = manager.ui
    .map { weighBeansView(it, objectiveG) }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), weighBeansView(manager.ui.value, objectiveG))

  fun tare() = manager.tare()

  /**
   * "Usar": lo pesado pasa a ser la dosis de Preparar (la libre, o la de la receta si se puede escalar) y la dosis
   * capturada de la sesión. Devuelve si se usó.
   */
  fun use(): Boolean {
    val grams = weighBeansView(manager.ui.value, objectiveG).usableG ?: return false
    val target = manager.ui.value.target
    when {
      target == null -> defaults.setDefaultDoseG(grams)
      target.nominalDoseG != null -> manager.setRecipeDose(grams)
    }
    return manager.useBeanDose(grams)
  }

  private companion object {
    const val STOP_TIMEOUT_MS = 5_000L
  }
}
