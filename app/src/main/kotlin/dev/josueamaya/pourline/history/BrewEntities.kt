package dev.josueamaya.pourline.history

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import dev.josueamaya.pourline.coffee.CoffeeEntity
import dev.josueamaya.pourline.grinder.GrinderEntity
import dev.josueamaya.pourline.brew.BrewSample
import dev.josueamaya.pourline.brew.BrewSummary
import dev.josueamaya.pourline.brew.FinishReason
import dev.josueamaya.pourline.brew.StabilityLevel
import dev.josueamaya.pourline.brew.TargetCurve
import dev.josueamaya.pourline.protocol.ScaleModel
import dev.josueamaya.pourline.protocol.WeightUnit

/**
 * Una preparación. La lista nunca carga la curva, que vive aparte en [BrewCurveEntity].
 * Todas las magnitudes van en gramos y g/s, sea cual sea [unit].
 *
 * `equals` compara [preview] por referencia (es un `ByteArray`): para comparar contenido, usa [BrewListItem].
 */
@Entity(
  tableName = "brews",
  foreignKeys = [
    ForeignKey(
      entity = CoffeeEntity::class,
      parentColumns = ["id"],
      childColumns = ["coffeeId"],
      onDelete = ForeignKey.SET_NULL,
    ),
    ForeignKey(
      entity = GrinderEntity::class,
      parentColumns = ["id"],
      childColumns = ["grinderId"],
      onDelete = ForeignKey.SET_NULL,
    ),
  ],
  indices = [Index("startedAtEpochMs"), Index("coffeeId"), Index("grinderId")],
)
data class BrewEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val startedAtEpochMs: Long,
  // Datos manuales.
  val name: String? = null,
  val coffee: String? = null,
  val method: BrewMethod? = null,
  val methodOther: String? = null,
  val waterTempC: Double? = null,
  val notes: String? = null,
  // BrewSummary.
  val totalTimeMs: Long,
  val totalWaterG: Double,
  val avgFlowGps: Double,
  val maxFlowGps: Double,
  val stabilityScore: Int?,
  val stabilityLevel: StabilityLevel?,
  val shareStable: Double,
  val shareIrregular: Double,
  val shareTurbulent: Double,
  val doseG: Double?,
  val finalRatio: Double?,
  val finishReason: FinishReason,
  val interrupted: Boolean,
  /** Unidad vigente al terminar; la UI del historial la usa para mostrar. */
  val unit: WeightUnit,
  val scaleModel: ScaleModel?,
  val simulated: Boolean,
  val metricVersion: Int,
  /** Minicurva: 48 bytes (ver [BrewPreview]). */
  val preview: ByteArray,
  // Referencia usada y ajuste a ella (SPEC-003). `null` sin referencia y en las anteriores a la versión 2.
  val referenceType: ReferenceType? = null,
  /** Sin clave foránea: el origen puede borrarse. */
  val referenceId: Long? = null,
  val referenceName: String? = null,
  /** La clave de una receta del catálogo usada como referencia (`referenceType = CATALOG`, SPEC-012). */
  val referenceKey: String? = null,
  /** `BrewFit.targetWaterG`. */
  val targetWaterG: Double? = null,
  /** `BrewFit.targetEndMs`. */
  val targetEndMs: Long? = null,
  /** `BrewFit.score`. */
  val fitScore: Int? = null,
  // Catálogo de cafés (SPEC-004). `coffee` pasa a ser la copia del nombre del café vinculado.
  /** El café del catálogo; `null` sin vínculo, o si el café se borró (`SET NULL`: la preparación conserva el nombre). */
  val coffeeId: Long? = null,
  /** Valoración de 1 a 5; `null` sin valorar. */
  val rating: Int? = null,
  // Molino y ajuste de molienda (SPEC-006). `grindLabel` es la copia de texto, con el molino y el ajuste formateados.
  /** El molino; `null` sin molino o si se borró (`SET NULL`: la preparación conserva [grindValue] y [grindLabel]). */
  val grinderId: Long? = null,
  /** El ajuste en unidades base del molino. */
  val grindValue: Double? = null,
  val grindLabel: String? = null,
  /** Preparada sin báscula (SPEC-007): sin curva, flujo ni estabilidad; la dosis y el agua son las del plan. */
  @ColumnInfo(defaultValue = "0") val scaleless: Boolean = false,
  // Espresso (SPEC-015). Todo `null` en un filtrado y en las preparaciones anteriores a la versión 9.
  /** Tiempo desde t0 hasta las primeras gotas. */
  val firstDropMs: Long? = null,
  /** Segundos de preinfusión configurados en la máquina, escritos a mano. */
  val preinfusionS: Int? = null,
  /** El objetivo congelado al empezar, para dibujarlo en el detalle. */
  val targetYieldG: Double? = null,
  val targetTimeMinS: Int? = null,
  val targetTimeMaxS: Int? = null,
  /** El peso de la bebida en la jarra, en gramos (SPEC-014); `null` si no se midió ni se escribió. */
  val beverageG: Double? = null,
)

/** Muestras y vertidos codificados con [BrewCurveCodec]. 1:1 con [BrewEntity]. */
@Entity(
  tableName = "brew_curves",
  foreignKeys = [
    ForeignKey(
      entity = BrewEntity::class,
      parentColumns = ["id"],
      childColumns = ["brewId"],
      onDelete = ForeignKey.CASCADE,
    ),
  ],
)
data class BrewCurveEntity(
  @PrimaryKey val brewId: Long,
  val data: ByteArray,
)

/** Copia de la curva objetivo escalada, codificada con [TargetCurveCodec]. 1:1 opcional con [BrewEntity]. */
@Entity(
  tableName = "brew_targets",
  foreignKeys = [
    ForeignKey(
      entity = BrewEntity::class,
      parentColumns = ["id"],
      childColumns = ["brewId"],
      onDelete = ForeignKey.CASCADE,
    ),
  ],
)
data class BrewTargetEntity(
  @PrimaryKey val brewId: Long,
  val data: ByteArray,
)

/** Proyección de la lista: todo `brews` salvo los campos manuales largos. Nunca incluye la curva. */
data class BrewListRow(
  val id: Long,
  val startedAtEpochMs: Long,
  val name: String?,
  val coffee: String?,
  val totalTimeMs: Long,
  val totalWaterG: Double,
  val finalRatio: Double?,
  val stabilityScore: Int?,
  val stabilityLevel: StabilityLevel?,
  val unit: WeightUnit,
  val simulated: Boolean,
  val preview: ByteArray,
  val fitScore: Int?,
  val rating: Int?,
  val scaleless: Boolean = false,
  /** El método de preparación; `null` sin método (cuenta como filtrado al comparar, SPEC-015). */
  val method: BrewMethod? = null,
)

/** Fila de la lista. */
data class BrewListItem(
  val id: Long,
  val startedAtEpochMs: Long,
  val name: String?,
  val coffee: String?,
  val totalTimeMs: Long,
  val totalWaterG: Double,
  val finalRatio: Double?,
  val stabilityScore: Int?,
  val stabilityLevel: StabilityLevel?,
  val unit: WeightUnit,
  val simulated: Boolean,
  /** Minicurva decodificada (48 valores de 0 a 1). Es una lista, no un `ByteArray`, para que la igualdad sea por contenido. */
  val preview: List<Float>,
  /** Puntuación de ajuste al objetivo; `null` sin referencia. */
  val fitScore: Int?,
  /** Valoración de 1 a 5; `null` sin valorar. */
  val rating: Int?,
  /** Preparada sin báscula (SPEC-007). */
  val scaleless: Boolean = false,
  /** El método de preparación; `null` sin método (SPEC-015). */
  val method: BrewMethod? = null,
)

/** Detalle completo: la fila, la curva decodificada y el resumen reconstruido. */
data class BrewRecord(
  val entity: BrewEntity,
  val samples: List<BrewSample>,
  /** `pours` sale de la curva; el resto, de las columnas. */
  val summary: BrewSummary,
  /** `true` si la curva no se pudo leer: `samples` y `summary.pours` salen vacíos. */
  val curveError: Boolean,
  /** La curva objetivo guardada; `null` sin referencia o si no se pudo leer (ver [targetError]). */
  val target: TargetCurve? = null,
  /** `true` si hay una copia de la curva objetivo pero no se pudo leer. */
  val targetError: Boolean = false,
)

/** Lo que `delete` deja en `pendingUndo` para poder restaurarlo con el mismo id. */
data class DeletedBrew(val entity: BrewEntity, val curve: BrewCurveEntity, val target: BrewTargetEntity? = null)
