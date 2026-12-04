package dev.josueamaya.pourline.ui.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.josueamaya.pourline.coffee.CoffeeOption
import dev.josueamaya.pourline.history.BrewFilter
import dev.josueamaya.pourline.history.BrewListItem
import dev.josueamaya.pourline.history.BrewMethod
import dev.josueamaya.pourline.history.BrewRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.stateIn

/** La preparación A del selector: hasta que carga no se sabe con qué café empieza el filtro. */
sealed interface ComparePickA {
  data object Loading : ComparePickA

  /** [espresso]: A es un espresso, y solo se compara con otros espressos (SPEC-015, D41). */
  data class Loaded(val coffeeId: Long?, val espresso: Boolean = false) : ComparePickA

  /** A ya no existe (borrada aquí o en otro sitio): la pantalla vuelve atrás. */
  data object Gone : ComparePickA
}

/**
 * Lo que el selector ofrece como B (SPEC-015, D41): sin A, sin las hechas sin báscula (no tienen curva real que comparar)
 * y solo las del mismo tipo que A, espresso con espresso y filtrado con filtrado. Una preparación sin método cuenta como
 * filtrado.
 */
internal fun comparableCandidates(rows: List<BrewListItem>, aId: Long, aEspresso: Boolean): List<BrewListItem> =
  rows.filter { it.id != aId && !it.scaleless && (it.method == BrewMethod.ESPRESSO) == aEspresso }

/**
 * Datos del selector de B. El filtro es propio y no toca el de `HistoryScreen`. `items`, `coffees` y `methods`
 * empiezan en `null` (cargando), como en el historial, para que la regla "si el valor desaparece, vuelve a Todos"
 * no actúe antes de la primera emisión.
 *
 * Los cafés y métodos son los de todo el historial, A incluida: el filtro empieza en el café de A, que tiene que
 * seguir siendo una opción aunque A sea la única con ese café.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ComparePickViewModel(repository: BrewRepository, private val aId: Long) : ViewModel() {
  private val filter = MutableStateFlow(BrewFilter())

  fun setFilter(value: BrewFilter) {
    filter.value = value
  }

  val a: StateFlow<ComparePickA> = repository.observe(aId)
    .map { if (it == null) ComparePickA.Gone else ComparePickA.Loaded(it.entity.coffeeId, it.entity.method == BrewMethod.ESPRESSO) }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), ComparePickA.Loading)

  /** Si A es un espresso; no emite mientras A no ha cargado ni cuando ya no existe. */
  private val aEspresso: Flow<Boolean> = repository.observe(aId)
    .mapNotNull { it?.let { record -> record.entity.method == BrewMethod.ESPRESSO } }
    .distinctUntilChanged()

  /** La lista filtrada y de B posibles: ver [comparableCandidates]. */
  val items: StateFlow<List<BrewListItem>?> = combine(filter.flatMapLatest { repository.list(it) }, aEspresso) { rows, espresso ->
    comparableCandidates(rows, aId, espresso)
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

  val coffees: StateFlow<List<CoffeeOption>?> =
    repository.coffeeOptions().stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

  val methods: StateFlow<List<BrewMethod>?> =
    repository.methods().stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

  /** Hay alguna preparación comparable además de A (las sin báscula y las de otro tipo no cuentan). `null` mientras carga. */
  val hasOthers: StateFlow<Boolean?> = aEspresso
    .flatMapLatest { repository.comparableCount(it) }
    .map { it > 1 }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

  private companion object {
    const val STOP_TIMEOUT_MS = 5_000L
  }
}
