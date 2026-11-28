package dev.josueamaya.pourline.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.josueamaya.pourline.ble.BluetoothEnvironment
import dev.josueamaya.pourline.protocol.WeightUnit
import dev.josueamaya.pourline.session.Precision
import dev.josueamaya.pourline.session.RememberedScale
import dev.josueamaya.pourline.session.ScaleDeviceSettings
import dev.josueamaya.pourline.session.ScaleMemory
import dev.josueamaya.pourline.session.ScaleSessionManager
import dev.josueamaya.pourline.session.ScaleTarget
import dev.josueamaya.pourline.session.ScaleUiState
import dev.josueamaya.pourline.session.Sensitivity
import dev.josueamaya.pourline.session.SettingError
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Lo que Mi báscula muestra una sola vez: el snackbar de un cambio fallido y el aviso de desvincular. */
sealed interface ScaleDeviceEvent {
  data class Error(val error: SettingError) : ScaleDeviceEvent

  /** El teléfono sigue emparejado con [name] tras olvidarla: hay que desvincularla en los ajustes de Bluetooth. */
  data class Unpair(val name: String) : ScaleDeviceEvent
}

/**
 * Combina el gestor de la báscula, la báscula recordada y el Bluetooth en la vista de Mi báscula. Las acciones se
 * delegan en el gestor, que sobrevive a la pantalla.
 */
class ScaleDeviceViewModel(
  private val manager: ScaleSessionManager,
  private val memory: ScaleMemory,
  private val bluetooth: BluetoothEnvironment,
) : ViewModel() {
  private val permissions = MutableStateFlow(bluetooth.permissionsGranted())

  private val environment: Flow<Pair<Boolean, Boolean>> = combine(permissions, bluetooth.enabled) { p, e -> p to e }
  private val scaleSide: Flow<Pair<RememberedScale?, ScaleTarget?>> = combine(memory.lastScale, manager.target) { r, t -> r to t }

  private fun build(
    scale: ScaleUiState,
    settings: ScaleDeviceSettings,
    remembered: RememberedScale?,
    target: ScaleTarget?,
    env: Pair<Boolean, Boolean>,
  ): ScaleDeviceView = scaleDeviceView(scale, settings, remembered, target, permissions = env.first, bluetoothOn = env.second)

  val ui: StateFlow<ScaleDeviceView> = combine(manager.ui, manager.deviceSettings, scaleSide, environment) { scale, settings, side, env ->
    build(scale, settings, side.first, side.second, env)
  }.stateIn(
    viewModelScope,
    SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
    build(
      manager.ui.value,
      manager.deviceSettings.value,
      memory.lastScale.value,
      manager.target.value,
      permissions.value to bluetooth.enabled.value,
    ),
  )

  private val _events = Channel<ScaleDeviceEvent>(Channel.BUFFERED)
  val events: Flow<ScaleDeviceEvent> = _events.receiveAsFlow()

  init {
    // Cada error sale una vez: solo se compara con lo que había al abrir la pantalla, así que un fallo anterior no se repite.
    viewModelScope.launch {
      var previous = manager.deviceSettings.value
      manager.deviceSettings.collect { current ->
        newSettingErrors(previous, current).forEach { _events.send(ScaleDeviceEvent.Error(it)) }
        previous = current
      }
    }
  }

  fun setSound(enabled: Boolean) = manager.setSound(enabled)

  fun setSensitivity(level: Sensitivity) = manager.setSensitivity(level)

  fun setPrecision(precision: Precision) = manager.setPrecision(precision)

  fun setStandbyMinutes(minutes: Int) = manager.setStandbyMinutes(minutes)

  fun setUnit(unit: WeightUnit) = manager.setUnit(unit)

  fun rename(name: String) = manager.rename(name)

  /**
   * Olvida la báscula. Si el teléfono la tenía emparejada, después avisa de que hay que desvincularla (Android no deja
   * hacerlo a una app normal). La dirección se toma antes de olvidar, porque después ya no está.
   */
  fun forget() {
    val address = (manager.target.value as? ScaleTarget.Real)?.address
    val name = manager.ui.value.deviceName ?: manager.target.value?.name.orEmpty()
    val forgetting = manager.forgetScale() ?: return
    viewModelScope.launch {
      forgetting.await()
      if (address != null && bluetooth.isBonded(address)) _events.send(ScaleDeviceEvent.Unpair(name))
    }
  }

  /** "Conectar" con la báscula recordada. */
  fun connect() {
    val remembered = memory.lastScale.value ?: return
    manager.connect(ScaleTarget.Real(remembered.address, remembered.name))
  }

  /** Vuelve a leer los permisos (al volver de su diálogo o de Ajustes). */
  fun refreshPermissions() {
    permissions.value = bluetooth.permissionsGranted()
  }

  private companion object {
    const val STOP_TIMEOUT_MS = 5_000L
  }
}
