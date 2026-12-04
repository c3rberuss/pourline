# Plan de implementación: SPEC-015 Modo espresso

| Campo | Valor |
|---|---|
| Spec | [`spec-espresso.md`](spec-espresso.md) (SPEC-015), "Aprobado, pendiente de plan" (2026-12-04), con la revisión 1 del mismo día |
| Estado | Aprobado por el usuario el 2026-12-04, con commits por fase. P1 a P7 resueltas por el usuario el 2026-12-04 (§6) y recogidas en la revisión 1 del spec. Enmienda 1 (§10) aprobada el mismo día, con P8, P9 y P10 resueltas (§10.8) |
| Fecha | 2026-12-04 |
| Rama | El plan, en `feat-espresso-mode-plan` (desde `bcd60ff`). La implementación, en `feat/espresso` desde `develop` (`4c7620f`), como dice el spec |
| Módulos | Solo `:app`: `brew`, `session`, `recipe` (y `recipe/share`), `history`, `backup`, `settings`, `ui/prepare`, `ui/session`, `ui/scale`, `ui/recipes`, `ui/history`, `ui/settings` y `PourlineApp`. `:protocol` no cambia |
| Enmienda 1 | 2026-12-04: **espresso solo con báscula** (revisión 2 del spec) y los defectos de la prueba en el móvil. Fases E0 a E7 en el §10, aprobadas por el usuario el 2026-12-04 (P8, P9 y P10 resueltas, §10.8), con commits por fase. Deshace F5 y F7 y la parte sin báscula de F8, F9, F10 y F11 |
| Base de datos | Room 8 → 9 con una migración aislada (`MIGRATION_ESPRESSO`, D3), que renumera quien se fusione segundo entre SPEC-014 y SPEC-015. Copia de seguridad: `FORMAT_VERSION` 2 → 3 (D9) |

El spec no trae fases, así que este plan las define. El orden va de dentro afuera: primero los datos y la migración
(F1), las recetas (F2) y la copia de seguridad con el ajuste del aviso (F3); después el motor del shot (F4) y la
variante sin báscula (F5); luego el gestor (F6 y F7); y al final la interfaz: Preparar (F8), la sesión y su gráfica
(F9), el resumen (F10), el historial (F11), el editor de recetas (F12) y Ajustes (F13). F0 mide la línea base y F14 es
la verificación. Cada capa se prueba en la JVM antes de que la siguiente la use.

Al recorrer el código salieron siete cosas que condicionan el plan:

- **`TargetCurve` necesita al menos una etapa.** `finalWaterG` es `stages.last().targetWaterG` y `TargetGuide`,
  `targetWaterG()` y `plannedAmounts()` lo leen. `TargetCurve.fromRecipe` con una receta sin tramos devuelve etapas
  vacías y todo eso fallaría. Una receta de espresso se resuelve como una curva de una sola etapa cuyo agua final es
  el rendimiento (D26), y el gestor no usa la guía ni los avisos de etapa en espresso.
- **Sin referencia, `save()` guarda `details = null`**, así que el método quedaría vacío. En un espresso el gestor
  fuerza `method = ESPRESSO` (D27). Sin eso, la comparación (§3.7) y el detalle no sabrían que es un espresso.
- **`UsedTarget.curve` y `UsedTarget.fit` no admiten `null`.** Un espresso con receta tiene referencia (nombre, id,
  clave) pero ni curva que guardar en `brew_targets` ni ajuste (`BrewFit`), que el spec quita. Pasan a ser opcionales
  (D5).
- **`brews.totalWaterG` es `NOT NULL`.** El spec pide un rendimiento "vacío" sin báscula y sin receta. Hacer la columna
  opcional obliga a reconstruir la tabla en la migración. El plan guarda `0.0` con `finalRatio = null` y la interfaz lo
  muestra como vacío (D8; sin efecto desde la enmienda 1, §10).
- **Los errores del gestor salen por un `Channel` que leen dos pantallas.** `PrepareScreen` y `SessionScreen`
  recogen `errors`, y un `Channel` entrega cada error a un solo colector. Si la sesión lo recoge, el aviso de
  "sin gotas en 60 s" no llegaría a Preparar. La cancelación se publica en el estado (`ScaleUiState.cancelledShot`,
  D25).
- **`room-testing` solo está en `androidTestImplementation` y no hay Robolectric.** La migración real se prueba hoy en
  `HistoryMigrationTest` (instrumentado), que el spec deja fuera. El test JVM de la migración compara el SQL con los
  esquemas que exporta Room (D4).
- **SPEC-014 ya está implementado en `feat/beverage-yield`** (sin fusionar). Allí `MIGRATION_8_9` añade
  `brews.beverageG`, `FORMAT_VERSION` pasa a 3, `FinishReason` gana `DRIPPER_LIFTED` y `HistoryDatabase.kt` gana
  `historyMigrations(texts)`. El §1.4 dice qué hace quien se fusione segundo.

No hay detekt ni ktlint en el proyecto. Como en los planes anteriores, el control es `:app:lintDebug`, y el estilo es
el del código que rodea a cada cambio (dos espacios, KDoc en español).

## 1. Punto de partida

### 1.1 Se reutiliza

| Pieza | Uso |
|---|---|
| `brew/BrewModels.kt`: `BrewSample`, `BrewSummary`, `BrewPhase`, `BrewState`, `BrewEffect`, `FinishedBrew` | El motor de espresso publica el mismo `BrewState` y emite los mismos `BrewEffect`, así que `ScaleUiState.brew`, el guardado y la gráfica no cambian de tipo. |
| `brew/BrewSession.kt` | Modelo de motor puro: tiempo inyectado (`nowMs`), efectos devueltos, `onWeight(message, nowMs, timer)` con `toGrams` y la regla de validez `!outOfRange && weightG >= -1.0`, y la regla del temporizador al empezar (`RESET`/`UNKNOWN` → `StartTimer`; `PAUSED` → `ResetTimer` + `StartTimer`; `RUNNING` → nada). `EspressoSession` las copia. No cambia. |
| `brew/TimedSession.kt` y `PlannedAmounts` | La variante sin báscula (F5). |
| `history/BrewCurveCodec.kt`, `BrewPreview`, `BrewRepository.brewEntity` | Las muestras de un shot (con `stability = null`) se guardan y se previsualizan igual que las de un filtrado. |
| `history/HistoryConverters.kt` | Guarda `FinishReason` y `BrewMethod` por nombre: los motivos nuevos no necesitan conversor. |
| `session/ScaleSessionManager.kt`: la compuerta `armed`, `publish()` con `withTarget`/`withCoffee`/`withSession`, la congelación por `t0` (`sessionTarget`, `frozenFor`, `sessionCoffee`, `sessionGrind`), `handle(effects)`, `save()`, `TICK_MS`, el colector de conexión | El espresso se engancha en los mismos puntos (F6). |
| `session/PrepFlow.kt` (paso `TARE`, confirmación por trama de tara, por peso cero o por botón) | El paso único «Pon la taza y tara» (D23). |
| `brew/StageNotifier.kt` y `ui/scale/AndroidStageNotifier.kt` (`stepCue()`) | El aviso del objetivo suena como el cambio de paso (D28). |
| `ui/scale/BrewChart.kt`, `ChartDrawing.kt` (`ChartScale`, `drawGridAndLabels`, `drawLineSeries`) y `brew/ChartAxis.kt` | La gráfica del shot, con ejes propios y una capa nueva (D38). |
| `ui/components`: `AntSegmented`, `AntStepper`, `AntStatistic`, `AntCard`, `AntTag`, `AntAlert`, `AntModal`, `AntFormItem`, `AntInput`, `AntButton` | Todos los controles nuevos. No hace falta ningún componente nuevo. |
| `settings/ExperienceMode.kt` (`ExpertFeature`, `shows`) | Lo que se oculta en Básico (D39). |
| `test/.../brew/BrewTestFixtures.kt` (`FakeScale`), `test/.../session/ScaleTestFakes.kt` (`FakeScaleConnection`, `FakeBrewSaver`, `FakeNotifier`, `FakeTargetReferences`), `test/.../settings/FakeSharedPreferences.kt`, `test/.../backup/BackupFixtures.kt` (`fullRows`, `fullSettings`) | La base de los tests JVM. `FakeEspressoScale` copia el patrón de `FakeScale` (D43). |

### 1.2 Falta o hay que corregir

- No hay motor de espresso ni `EspressoConfig`. `FinishReason` no tiene `FLOW_STOPPED` ni un motivo de taza retirada.
- `BrewEntity` y `RecipeEntity` no tienen las columnas nuevas; `Recipe.totalWaterG` sale solo de los tramos.
- `RecipeValidator` no distingue el espresso y exige entre 1 y 20 tramos.
- `TimedSession` no admite «Primeras gotas» ni otro tope que `BrewConfig.maxDurationMs` (900 s).
- `PrepFlow` siempre pasa por la dosis o por la segunda tara.
- `ScaleSessionManager` no sabe qué es un espresso; `BrewPlan` no lleva rendimiento ni rango.
- `ChartAxis` tiene mínimos de 60 s, 60 g y 8 g/s, y la gráfica no dibuja líneas ni franjas de objetivo de espresso.
- `BrewListRow` no lleva `method`, así que la comparación no puede filtrar espressos.
- Los DTO de `backup` no tienen los campos nuevos y `SettingsDto` no tiene el aviso.
- `BrewSettings` no tiene `espressoAlertOffsetG`.

### 1.3 Discrepancias entre el spec y el código

Las cinco primeras salieron en la primera versión del plan y ya están recogidas en la revisión 1 del spec
(2026-12-04). Queda la 6, que es del código.

| # | Spec antes de la revisión 1 | Código real | Ajuste (ya en el spec) |
|---|---|---|---|
| 1 | §4: «Receta de espresso importada de una copia sin `yieldG` → no puede existir (las copias antiguas no tienen recetas de espresso)». | El editor ya deja elegir `BrewMethod.ESPRESSO` en una receta con tramos (`RecipeEditScreen`, selector con `BrewMethod.entries`). Esas recetas viajan en las copias, y también en los QR (código 6 de `RecipeShareBinary`). | Se tratan como espresso "heredados" (spec §3.5 y §4; D32, P1). |
| 2 | §5: «Tests JVM de datos: … la migración de Room». §1: tests instrumentados fuera. | `MigrationTestHelper` solo está en `androidTest` y no hay Robolectric. | Solo el test JVM del SQL contra los esquemas exportados 8 y 9 (spec §1 y §5; D4, P2). `HistoryMigrationTest` se actualiza para que compile y no se ejecuta. |
| 3 | §3.4 y §4: sin báscula y sin rendimiento, «el rendimiento queda vacío». | `brews.totalWaterG` es `REAL NOT NULL`. | `0` con `finalRatio = null`, mostrado como «—» (spec §3.4 y §4; D8). Sin efecto desde la enmienda 1 (§10): no hay espresso sin báscula. |
| 4 | §3.3: con taza retirada, el rendimiento es el «último peso estable antes de la caída». | Mientras cae café, el peso nunca está estable 3 s. | La última lectura antes de manipular la taza, con `CUP_REMOVED` (spec §3.3; D1, D16). |
| 5 | §3.5: «el QR no admite recetas de espresso». | `RecipeSharePayload.decodePayload` valida con `RecipeValidator`. | Un QR antiguo con método Espresso y tramos se rechaza al importarlo (`DecodeResult.Invalid`) (spec §3.5 y §4; D33). |
| 6 | — | `ExperienceModeTest` espera 18 funciones y una lista de nombres; `BackupFormatTest` espera `FORMAT_VERSION == 2`; `HistoryMigrationTest` espera la versión 8. | Son las expectativas existentes que cambian por obligación del spec (F1, F3, F9). |

### 1.4 Conflicto con SPEC-014

SPEC-014 (`feat/beverage-yield`) y este spec tocan las mismas piezas. Ninguno depende del otro; quien se fusione
segundo resuelve así:

| Pieza | SPEC-014 | SPEC-015 | Quien se fusione segundo |
|---|---|---|---|
| Versión de Room | `MIGRATION_8_9` (`brews.beverageG`), `VERSION = 9`, `9.json` | `MIGRATION_ESPRESSO` desde `ESPRESSO_FROM_VERSION = 8` (D3), `VERSION = 9`, `9.json` | Si se fusiona SPEC-015 segundo: `ESPRESSO_FROM_VERSION = 9`, `VERSION = 10`, borrar el `9.json` de espresso, conservar el de SPEC-014, compilar para generar `10.json` y añadir `MIGRATION_ESPRESSO` al final de `historyMigrations(texts)`. `MigrationEspressoTest` lee los esquemas `ESPRESSO_FROM_VERSION` y `+ 1`, así que sigue solo. Si se fusiona SPEC-014 segundo, lo mismo con `MIGRATION_8_9` (pasa a 9 → 10). |
| `FORMAT_VERSION` | 2 → 3 | 2 → 3 (D9) | Pasa a 4. El KDoc lista las dos subidas y `BackupFormatTest` espera 4. Las copias de formato 3 de la otra rama, si llegaron a existir, se siguen leyendo. |
| `FinishReason` | `DRIPPER_LIFTED` al final | `FLOW_STOPPED` y `CUP_REMOVED` al final (D1) | Los tres al final, en cualquier orden: se guardan por nombre. `FinishReason.textRes()` con las tres ramas. |
| `BrewEntity`, `BrewDto` | `beverageG` | Cinco columnas (D2) | Todas al final de la clase; el orden de las columnas en el `9.json`/`10.json` lo fija Room. |
| `BrewSummary` | `beverageG` | Sin cambios | — |
| `PrepFlow` | Paso del gotero | Modo espresso (D23) | El modo espresso no pasa por el gotero: `startEspresso()` sigue yendo de `TARE` a `POUR`. |
| `ScaleSessionManager`, `BrewSession` | Fin por gotero levantado | Rama de espresso (F6); `BrewSession` no cambia | Conflictos de texto en `onMessage`, `save()` y el tick; el espresso no usa `BrewSession`. |
| `BrewMethod` | `V60_NEO` | Sin cambios | — |
| `HistoryMigrationTest` | Pasa a `historyMigrations(texts)` | Añade `MIGRATION_ESPRESSO` a las listas | Usar `historyMigrations(texts)`. |

## 2. Decisiones que completan el spec

Marcadas como "(concreta)" si eligen entre opciones que el spec deja abiertas, como "(resuelve §6)" si responden a una
pregunta del spec, y como "(amplía)" si añaden algo que el spec no dice.

### 2.1 Datos, migración y copia

| ID | Tema | Decisión | Motivo |
|---|---|---|---|
| D1 | Taza retirada (resuelve §6; ya en el spec, revisión 1) | `FinishReason` gana `FLOW_STOPPED` y `CUP_REMOVED`, al final del enumerado. `BrewSummary.interrupted` es `true` con `DISCONNECTED` y `CUP_REMOVED`. `FinishReason.textRes()` (`ui/scale/BrewSummaryCard.kt`) gana `brew_reason_flow_stopped` y `brew_reason_cup_removed`. | El resumen y el historial dicen por qué terminó, y `interrupted` sigue significando "lo registrado está incompleto". Reutilizar `MANUAL` con `interrupted = true` confundiría el motivo con la marca. Al guardarse por nombre, no hace falta conversor. |
| D2 | Columnas (concreta §3.5 y §3.6) | `BrewEntity` gana, al final y sin `@ColumnInfo(defaultValue)`: `firstDropMs: Long? = null`, `preinfusionS: Int? = null`, `targetYieldG: Double? = null`, `targetTimeMinS: Int? = null`, `targetTimeMaxS: Int? = null`. `RecipeEntity` gana `yieldG: Double? = null`, `shotTimeMinS: Int? = null`, `shotTimeMaxS: Int? = null`, y `Recipe` los mismos tres campos con `null` por defecto. El rendimiento va en `totalWaterG` y el ratio en `finalRatio`, como pide el spec. | Columnas opcionales sin valor por defecto, como las de las migraciones 1 → 2 y 7 → 8: el `ALTER` deja `NULL` en las filas que ya existen y el esquema coincide con el que genera Room. |
| D3 | Migración aislada (concreta §3.6) | `history/MigrationEspresso.kt` (nuevo): `internal const val ESPRESSO_FROM_VERSION = 8`; `internal val ESPRESSO_COLUMNS: List<Triple<String, String, String>>` (tabla, columna, tipo SQL); `val MIGRATION_ESPRESSO: Migration = object : Migration(ESPRESSO_FROM_VERSION, ESPRESSO_FROM_VERSION + 1)` con un `ALTER TABLE \`t\` ADD COLUMN \`c\` TIPO` por entrada (cinco en `brews`, tres en `recipes`). KDoc con la regla del §1.4. `HistoryDatabase.VERSION = 9`, el KDoc de versiones con la 9 y `addMigrations(…, migration7To8(texts), MIGRATION_ESPRESSO)`. `app/schemas/dev.josueamaya.pourline.history.HistoryDatabase/9.json` lo genera Room al compilar. | Un archivo propio y una constante de origen hacen que renumerar sea cambiar un número y regenerar un esquema, sin tocar `Migrations.kt` (donde SPEC-014 añade la suya). |
| D4 | Test JVM de la migración (concreta §5) | `test/.../history/MigrationEspressoTest.kt` (nuevo). (1) Ejecuta `MIGRATION_ESPRESSO.migrate(db)` con un `SupportSQLiteDatabase` que graba el SQL (`java.lang.reflect.Proxy` que guarda los `execSQL`) y comprueba las ocho sentencias, sin `DEFAULT` y sin `NOT NULL`. (2) Lee con `Json.parseToJsonElement` los esquemas `schemas/…/$ESPRESSO_FROM_VERSION.json` y `+ 1` (la ruta es relativa al módulo, como hace `GrinderCatalogFileTest`), aplica los `ALTER` grabados a las columnas de `brews` y `recipes` del esquema viejo y comprueba que salen exactamente las del nuevo (nombre, `affinity` y `notNull = false`). Las demás tablas, índices y claves ajenas son idénticos. (3) La migración termina en la versión actual: `MIGRATION_ESPRESSO.endVersion == HistoryDatabase.VERSION`. | Es lo que `runMigrationsAndValidate` comprobaría para estas columnas, contra el esquema que Room genera de las entidades, sin emulador. Por decisión del usuario (P2), es la única prueba de la migración: `HistoryMigrationTest` no se ejecuta. |
| D5 | Referencia sin curva (amplía) | `UsedTarget(type, id, name, curve: TargetCurve?, fit: BrewFit?, key)`. `BrewRepository.save` codifica `target?.curve?.let(TargetCurveCodec::encode)`; `brewEntity` ya lee `target?.fit?.…`. El gestor solo publica `lastFit` si `curve` y `fit` no son `null`. Un espresso con receta guarda `referenceType`, `referenceId`, `referenceName` y `referenceKey`, sin fila en `brew_targets` y sin `fitScore`. | El detalle y "repetir" necesitan saber de qué receta salió el shot, y el spec quita la curva y el ajuste. |
| D6 | Objetivo y primeras gotas al guardar (concreta §3.6) | `brew/EspressoModels.kt` (nuevo): `data class EspressoTarget(val yieldG: Double?, val timeMinS: Int?, val timeMaxS: Int?)`. `BrewContext` gana `espresso: EspressoTarget? = null` (el objetivo congelado y ya escalado) y `FinishedBrew` gana `firstDropMs: Long? = null`. `brewEntity` los copia a `targetYieldG`, `targetTimeMinS`, `targetTimeMaxS` y `firstDropMs`. | `brewEntity` sigue siendo pura y se prueba en la JVM (`BrewRepositoryMappingTest`). |
| D7 | Preinfusión (concreta §3.6) | `BrewDetails` gana `preinfusionS: Int? = null`. `normalized()` la conserva solo con `method == ESPRESSO` y dentro de `0..60` (`BrewDetails.PREINFUSION_RANGE_S`). `BrewDao.updateDetailsRow` gana `preinfusionS = :preinfusionS`, y `applyDetails` la pasa. `BrewEditViewModel` la lee de la entidad. | Rango decidido por el usuario (P7) y recogido en el spec §3.6. Igual que `methodOther` solo vale con `OTHER`. Un entero de segundos es lo que muestra una máquina. |
| D8 | Rendimiento vacío sin báscula (concreta §3.4 y §4) | **Sin efecto desde la enmienda 1 (§10.3).** Sin rendimiento escrito ni receta, el shot se guarda con `totalWaterG = 0.0` y `finalRatio = null`. `PlannedAmounts.ratio` devuelve `null` también con `waterG <= 0`. En un espresso, la interfaz muestra «—» cuando `totalWaterG <= 0.0` (`espressoYieldText`, D40). | Hacer `totalWaterG` opcional obliga a reconstruir `brews` (SQLite no cambia `NOT NULL` con `ALTER`), y a tocar la lista, el resumen, la comparación y la copia. Un filtrado sin báscula nunca tiene `waterG = 0` (dosis ≥ 5 por ratio ≥ 10), así que el cambio de `ratio` no le afecta. |
| D9 | Copia de seguridad (concreta §3.6, regla de SPEC-011 §3.8) | `BrewDto` gana los cinco campos y `RecipeDto` los tres, todos `= null` y con `@SerialName` igual al nombre de la columna. `SettingsDto` gana `@SerialName("espresso_alert_offset_g") val espressoAlertOffsetG: Float? = null`, y `SettingsSnapshot` `espressoAlertOffsetG: Float? = null`. `BackupMapping` los copia en los dos sentidos. `FORMAT_VERSION` 2 → 3, con el KDoc «3: los campos del espresso (SPEC-015)». El lector sigue aceptando 1 y 2. | SPEC-011 §3.8: cualquier campo nuevo obliga a subir la versión, porque el lector rechaza claves desconocidas. Con la subida, una versión anterior dice `NEWER_FORMAT` y no `CORRUPT`. Con `explicitNulls = false`, una copia de formato 1 o 2 se lee con los campos a `null` y el ajuste a su valor por defecto. |
| D10 | Ajuste del aviso (concreta §3.3) | `BrewSettings` gana `val espressoAlertOffsetG: StateFlow<Double>` y `fun setEspressoAlertOffsetG(grams: Double)`. Clave `KEY_ESPRESSO_ALERT = "espresso_alert_offset_g"`, guardada con `putFloat` como la dosis. `ESPRESSO_ALERT_ALLOWED = (0..10).map { it * 0.5 }` y `DEFAULT_ESPRESSO_ALERT_G = 2.0`. Un valor guardado fuera de la lista se lee como el valor por defecto, y el setter ignora valores fuera de ella. `exportInto` y `restoreFrom` lo incluyen. | Es la misma forma que `autoFinishSeconds` y `countdownSeconds` (lista cerrada y valor por defecto), y el mismo tipo que `defaultDoseG` en la copia. |

### 2.2 Motor del shot

| ID | Tema | Decisión | Motivo |
|---|---|---|---|
| D11 | API (concreta §3.3) | `brew/EspressoConfig.kt` (nuevo): `data class EspressoConfig(firstDropMinG = 0.3, firstDropConfirmMs = 1_000, flowThresholdGps = 0.3, stableToleranceG = 0.2, stableWindowMs = 3_000, noDropTimeoutMs = 60_000, maxDurationMs = 120_000, cupRemovedMarginG = 1.0, cupRemovedConfirmMs = 200, handlingStepG = 1.0)`. Los tres últimos son del plan (D16). `brew/EspressoSession.kt` (nuevo): `class EspressoSession(private val config: EspressoConfig = EspressoConfig())` con `val state: EspressoState`, `fun arm(target: EspressoTarget?, alertOffsetG: Double, doseG: Double?)`, `fun onWeight(message: ScaleMessage.Weight, nowMs: Long, timer: TimerStatus): List<BrewEffect>`, `fun onTimer(status: TimerStatus, nowMs: Long): List<BrewEffect>`, `fun onTared(nowMs: Long): List<BrewEffect>`, `fun start(nowMs: Long): List<BrewEffect>` (Iniciar), `fun onTick(nowMs: Long): List<BrewEffect>`, `fun finish(nowMs: Long): List<BrewEffect>` (Terminar), `fun onDisconnected(nowMs: Long): List<BrewEffect>`, `fun discard(): List<BrewEffect>` y `fun reset()`. No es thread-safe, como `BrewSession`. | El mismo contrato que `BrewSession`: tiempo inyectado y efectos devueltos, para probarlo entero en la JVM. |
| D12 | Estados publicados (concreta §3.3) | En `brew/EspressoModels.kt`: `enum class EspressoPhase { ARMED, PUMPING, EXTRACTING, FINISHED, CANCELLED }` y `data class EspressoState(val phase: EspressoPhase, val brew: BrewState, val firstDropMs: Long?, val alertFired: Boolean)`. `brew` es el `BrewState` de siempre: `ARMED` y `CANCELLED` → `BrewPhase.Armed`; `PUMPING` → `Active(pouring = false)`; `EXTRACTING` → `Active(pouring = true)`; `FINISHED` → `Finished(summary, rearmed = false, pourIgnored = false)`. `FINISHED` no se rearma con taras ni con el temporizador: el shot siguiente empieza con "Reiniciar" o con otra sesión. | El gestor, la sesión y el guardado siguen leyendo `BrewState`. El espresso no se encadena como el filtrado, porque entre shots hay que volver a tarar la taza. |
| D13 | Línea base y primeras gotas (concreta §3.3) | Mientras no hay primeras gotas (`ARMED` y `PUMPING`), la línea base sigue a la última lectura válida que no forma parte de una subida candidata, y es 0 tras una tara confirmada. Una lectura válida con `peso ≥ base + firstDropMinG` abre una candidata (instante y peso). Se confirma cuando han pasado `firstDropConfirmMs` desde ella, todas las lecturas intermedias siguen `≥ base + firstDropMinG` y la última pesa más que la candidata. Si una lectura baja del umbral, o al cumplirse el plazo la última no pesa más, la candidata se descarta (un pico breve) y la base vuelve a seguir al peso. El instante de las primeras gotas es el de la candidata. Desde `PUMPING`: `firstDropMs = candidata − t0`. Desde `ARMED`: `t0 = candidata`, `firstDropMs = 0`, y las lecturas de la candidata pasan a ser las primeras muestras. | Es la regla del spec («sube 0,3 g sobre la línea base y sigue subiendo 1 s; el instante es la primera lectura»). Seguir al peso en reposo absorbe la deriva y permite saltarse la tara (D23). |
| D14 | Inicio y temporizador (concreta §3.3) | `start(nowMs)` solo en `ARMED`: `t0 = nowMs`, `PUMPING`. Al pasar a `PUMPING`, o a `EXTRACTING` desde `ARMED`, se pide el temporizador como en `BrewSession.beginActive`. `TIMER_PAUSED` y `TIMER_RESET` no terminan el shot: el espresso solo guarda el último estado del temporizador. Al terminar (cualquier motivo menos `DISCONNECTED`) y al cancelar, `PauseTimer` si estaba en marcha. | El spec pide el temporizador «como hoy». La DOT no tiene botones, así que el temporizador solo lo mueve la app, y el spec no lista esos motivos de fin para el espresso. |
| D15 | `FLOW_STOPPED` (concreta §3.3) | En `EXTRACTING` se guarda una ventana de lecturas válidas de los últimos `stableWindowMs`. Cuando la ventana cubre `stableWindowMs` y `max − min < stableToleranceG − 1e-6`, termina. Tiempo del shot: el de la última lectura con `flowGps ≥ flowThresholdGps` (el flujo que manda la báscula en `0x01`, como usa `BrewSession`); si no hubo ninguna, el inicio de la ventana estable. Rendimiento: el peso de la última lectura válida (`peso − base`). Las muestras se conservan hasta el fin, con la cola del goteo, aunque el tiempo del shot sea anterior. | El épsilon evita que `36,3 − 36,1` cuente como estable por redondeo con la cuantización de 0,1 g. La cola en la gráfica enseña el goteo que el spec mete en el rendimiento y no en el tiempo. |
| D16 | Taza retirada (concreta §3.3) | En `EXTRACTING`, una lectura (válida o no) con `peso < base − cupRemovedMarginG` abre la caída. Se confirma si todas las lecturas siguen por debajo durante `cupRemovedConfirmMs`; si una vuelve por encima, se descarta. Tiempo: el de la primera lectura bajo la base. Rendimiento: se recorre hacia atrás desde esa lectura mientras el salto entre una lectura y la anterior sea mayor que `handlingStepG`, y se toma la primera lectura tranquila (la última antes de la manipulación). Si no hay ninguna en el búfer de 2 s, la última lectura válida antes de la caída. Las muestras se cortan en el inicio de la manipulación. `CUP_REMOVED`, `interrupted = true`. | Mientras cae café el peso nunca está estable 3 s (§1.3 #4). Un espresso no pasa de unos 0,4 g cada 100 ms, así que un salto de más de 1 g es la mano: se ignoran tanto el apretón hacia abajo (sube) como el levantamiento (baja). Pedir 200 ms bajo la base evita que una sola lectura rara termine el shot. |
| D17 | Tope, manual y desconexión (concreta §3.3) | `MAX_DURATION`: en `PUMPING` o `EXTRACTING`, con `now − t0 ≥ maxDurationMs` (en `onWeight` y `onTick`), tiempo `maxDurationMs` y rendimiento de la última lectura válida. `MANUAL`: `finish(nowMs)` en `EXTRACTING`, tiempo `now − t0`. En `PUMPING`, Terminar cancela (no hay nada que guardar). `DISCONNECTED`: en `EXTRACTING`, el tiempo de la última muestra, como `BrewSession`. En `PUMPING`, se cancela y el gestor vuelve al paso de la tara (D25). | Sin primeras gotas no hay shot que guardar, como en la cancelación a los 60 s. Con el filtrado, una desconexión antes de `Active` también vuelve al paso 1. |
| D18 | Cancelación (concreta §3.3) | `BrewEffect` gana `data object Cancelled : BrewEffect`. En `PUMPING`, con `now − t0 ≥ noDropTimeoutMs` (en `onWeight` y `onTick`), el motor pasa a `CANCELLED` y devuelve `[PauseTimer?, Cancelled]`. No emite `Finished`. | El gestor ya ejecuta efectos en orden (`handle`). El tick de 1 s del gestor basta para un plazo de 60 s. |
| D19 | Aviso del objetivo (concreta §3.3) | `BrewEffect` gana `data object YieldAlert : BrewEffect`. Con `target?.yieldG != null`, en `EXTRACTING`, la primera lectura válida con `peso − base ≥ yieldG − alertOffsetG` devuelve `YieldAlert` y marca `alertFired`. Solo una vez por shot. `alertOffsetG` se fija en `arm` (el ajuste al armar). | Así el aviso se prueba en el motor con varios `N`, como pide el §5. Antes de las primeras gotas el peso no puede llegar al objetivo. |
| D20 | Resumen (concreta §3.3) | `BrewSummary(totalTimeMs, totalWaterG = rendimiento, avgFlowGps = rendimiento / ((totalTimeMs − firstDropMs) / 1000)` (0 si el divisor no es positivo), `maxFlowGps` = el mayor `flowGps` válido hasta el fin, `stabilityScore = null`, `stabilityLevel = null`, `levelShare = emptyMap()`, `pours = emptyList()`, `finalRatio = rendimiento / dosis` (o `null` sin dosis), `reason`, `interrupted`)`. `BrewSample.stability = null` en todas las muestras. `FinishedBrew(t0, samples, summary, doseG, firstDropMs)`. | El spec no pide estabilidad ni vertidos. El flujo medio desde las primeras gotas es el dato útil en espresso. |
| D21 | Resultado frente al rango (concreta §3.8) | En `brew/EspressoModels.kt`: `enum class ShotResult { IN_RANGE, SHORT, LONG }` y `fun shotResult(totalTimeMs: Long, minS: Int?, maxS: Int?): ShotResult?`. Compara los segundos enteros (`totalTimeMs / 1000`, truncado) con `[minS, maxS]`, inclusivo. Sin rango, `null`. | El tiempo se muestra en segundos enteros: con 30,4 s y rango 25–30 s sale "En rango", que es lo que ve el usuario. |

### 2.3 Gestor

| ID | Tema | Decisión | Motivo |
|---|---|---|---|
| D22 | Tipo de sesión (concreta §3.1) | `BrewPlan(doseG, ratio, espresso: EspressoTarget? = null)`. `ActiveTarget` gana `espresso: EspressoTarget? = null`. Una sesión es de espresso si `target?.espresso != null`, o si no hay receta y `plan.espresso != null`. El gestor guarda `private var espressoOpen = false` y `private val espresso = EspressoSession(espressoConfig)`, y se congela al abrir: el objetivo (de la receta ya escalada, o el del plan) y la dosis, que sale de la capturada (`ui.dose`, p. ej. de «Pesar granos»), si no de la receta escalada (`scaledDoseG ?: nominalDoseG`), y si no del plan. El constructor gana `espressoAlertOffsetG: StateFlow<Double> = MutableStateFlow(BrewSettings.DEFAULT_ESPRESSO_ALERT_G)` y `espressoConfig: EspressoConfig = EspressoConfig()`. `PourlineApp` pasa `brewSettings.espressoAlertOffsetG`. | No hay captura de dosis en espresso (§3.2). Congelar al abrir es más simple que la congelación por `t0` y equivale a ella: en la sesión ya no se puede cambiar de receta. Los valores por defecto mantienen compilando los tests del gestor que ya existen. |
| D23 | Paso previo (concreta §3.2) | `PrepFlow.startEspresso(): List<PrepEffect>` (nuevo) deja el flujo en `TARE` con `espresso = true`. En ese modo, `confirmTare()` pasa directamente a `POUR` con `PrepEffect.Arm`, sin `DOSE` ni `TARE_FOR_POUR`. «Tarar» y «Saltar» se conservan: la base de D13 sigue al peso, así que saltar la tara funciona con la taza ya puesta. `PrepState` gana `espresso: Boolean = false`. Al recibir `Arm`, el gestor llama a `espresso.arm(target, espressoAlertOffsetG.value, dosis)`. | Es el paso 1 actual con su confirmación (trama, peso cero o botón). La DOT no tiene botones, así que la tara la hace la app. |
| D24 | Sin cuenta regresiva (amplía) | **Cambia en parte con la enmienda 1 (§10.3).** En espresso, Iniciar (`startShot()`, nuevo) y el Iniciar sin báscula no pasan por `afterCountdown`. | El botón se pulsa al activar la bomba: una cuenta de 3 s desplazaría `t0` y el tiempo hasta las primeras gotas. |
| D25 | Cancelación en la interfaz (concreta §4) | `ScaleUiState` gana `cancelledShot: Long? = null` (el `t0` del shot cancelado, como identificador). Con `BrewEffect.Cancelled`, el gestor cierra la sesión sin guardar (como `discardSession`: `plan`, `prep` y lo congelado a `null`) y fija `cancelledShot`. `SessionScreen` vuelve a Preparar al verlo (`LaunchedEffect(ui.cancelledShot)` → `onDone()`), y `PrepareScreen` muestra el aviso y llama a `acknowledgeCancelledShot()` (nuevo), que lo vuelve a `null`. `startSession` y `startScalelessSession` también lo limpian. Con una desconexión en `PUMPING` (D17), el gestor no cierra la sesión: vuelve al paso de la tara y no fija `cancelledShot`. | El `Channel` de errores entrega cada error a un solo colector (ver la introducción). El estado lo ven las dos pantallas. |
| D26 | Objetivo de espresso (concreta §3.1) | `TargetCurve.Companion.espresso(yieldG: Double): TargetCurve` (nuevo): un punto `(0, yieldG)` y una etapa `TargetStage(0, null, 0, 0, yieldG)`. `TargetCurve.fromRecipe` devuelve `espresso(recipe.totalWaterG)` si la receta no tiene tramos. `TargetBase` (privada del gestor) gana `espresso: EspressoTarget?`. `resolveRecipe` y `resolveCatalog`: con `recipe.method == ESPRESSO`, `EspressoTarget(recipe.totalWaterG.takeIf { it > 0 }, recipe.shotTimeMinS, recipe.shotTimeMaxS)`. `resolveBrew` con un espresso: `EspressoTarget(entity.totalWaterG.takeIf { it > 0 }, entity.targetTimeMinS, entity.targetTimeMaxS)` y la curva `espresso(…)`, sin leer las muestras. `scaledTarget` escala `yieldG` por el factor de la dosis; el rango de tiempo no se escala. `withTarget` no calcula `guide` y `alertStage()` no avisa si la sesión es de espresso. | Con la curva de una etapa, `targetWaterG()`, `plannedAmounts()` y `PrepareUiState.waterG` dan el rendimiento sin tocar sus firmas. Al repetir un espresso del historial, el objetivo es su rendimiento real y su rango, como el filtrado repite su curva real. |
| D27 | Guardado (concreta §3.6) | En espresso, `save()` construye `UsedTarget(…, curve = null, fit = null, …)` si hay receta, `details = (frozen?.prefill ?: BrewDetails()).copy(grind = usedGrind, method = BrewMethod.ESPRESSO)` siempre (también sin receta), `espresso = ` el objetivo congelado, y no publica `lastFit`. | Sin esto, un espresso libre se guardaría sin método (ver la introducción). |
| D28 | Sonido del aviso (concreta §3.3) | `StageNotifier` gana `fun yieldAlert() = Unit`. `AndroidStageNotifier.yieldAlert()` llama a `stepCue()`. `handle(effects)` ejecuta `BrewEffect.YieldAlert` → `notifier.yieldAlert()` y `BrewEffect.Cancelled` → D25. `FakeNotifier` cuenta `yieldAlerts`. | Es el aviso que ya existe (sonido o vibración según Ajustes), como pide el spec, sin inventar una etapa falsa. |
| D29 | Sin báscula (concreta §3.4) | **Sin efecto desde la enmienda 1 (§10.3).** `TimedSession.arm(amounts: PlannedAmounts, espresso: Boolean = false)`. En espresso, el tope es `EspressoConfig.maxDurationMs` (el constructor gana `espressoConfig: EspressoConfig = EspressoConfig()`) y `fun firstDrop(nowMs: Long): Boolean` (nuevo) anota `firstDropMs = now − t0` una sola vez, en `Active`. `val firstDropMs: Long?`. `finishWith` pasa `firstDropMs` a `FinishedBrew`. El gestor arma con `PlannedAmounts(dosis, rendimiento ?: 0.0)`: el rendimiento de la receta escalada o el del plan libre. Iniciar no pasa por la cuenta (D24). El rendimiento escrito al terminar se guarda después con `BrewRepository.updateEspressoSummary` (D40). | El shot se guarda en el acto con el rendimiento previsto, que es lo que pide el spec si el campo se deja vacío, y la pantalla no tiene que esperar al usuario para guardar. |

### 2.4 Recetas

| ID | Tema | Decisión | Motivo |
|---|---|---|---|
| D30 | Valores de la receta (concreta §3.5) | `Recipe.totalWaterG = yieldG ?: (último POUR) ?: 0.0`; `ratio` sigue siendo `totalWaterG / doseG`; `val isEspresso: Boolean get() = method == BrewMethod.ESPRESSO`. `RecipeListItem` gana `yieldG`, `shotTimeMinS` y `shotTimeMaxS`, y su `totalWaterG` usa `yieldG` si lo hay. | Una receta no espresso tiene `yieldG = null` (D31), así que su valor no cambia. |
| D31 | Validador (concreta §3.5) | `RecipeError` gana `YieldInvalid`, `ShotTimeInvalid`, `EspressoHasStages` y `EspressoFieldsOnFilter`. Constantes `ESPRESSO_MIN_DOSE_G = 5.0`, `ESPRESSO_MAX_DOSE_G = 30.0`, `MIN_YIELD_G = 5.0`, `MAX_YIELD_G = 150.0`, `MIN_SHOT_S = 5`, `MAX_SHOT_S = 120`. Con `method == ESPRESSO`: dosis de 5 a 30 con un decimal (si no, `DoseInvalid`); rendimiento obligatorio de 5 a 150 con un decimal (`YieldInvalid`); los dos tiempos o ninguno, con `5 ≤ min ≤ max ≤ 120` (`ShotTimeInvalid`); sin tramos (`EspressoHasStages`, en lugar de `StageCountInvalid` y `NoPour`). Con otro método, las reglas de hoy y además las tres columnas a `null` (`EspressoFieldsOnFilter`). Nombre, temperatura, autor y fuente, igual para todos. | Son las reglas del §3.5. Errores propios para que el editor marque el campo correcto. |
| D32 | Recetas heredadas (concreta §3.5 y §4 de la revisión 1; P1) | Una receta con `method == ESPRESSO` y tramos (creada antes de este spec, importada de una copia o de un QR antiguo) sigue existiendo y se puede elegir. En Preparar es un espresso con `yieldG = totalWaterG` (el último vertido) y sin rango. El editor la abre en formato espresso, con el rendimiento rellenado de ese valor, sin tramos y con el aviso `recipe_espresso_legacy_notice`. El formulario queda modificado y al guardarla pasa a ser una receta de espresso válida. | La regla de tiempo de ejecución es el método, como dice el §3.1. No hay que migrar datos ni rechazar nada que ya exista. |
| D33 | QR (concreta §3.5) | `RecipeShareCodec.encodeResult` devuelve `EncodeResult.Invalid` si `recipe.isEspresso` (KDoc: «no pasa `RecipeValidator` o es de espresso»). `RecipeEditScreen` oculta la acción de compartir con método Espresso, y `RecipeEditViewModel.prepareShare()` vuelve sin hacer nada si el formulario es de espresso. Importar: `decodePayload` ya valida con `RecipeValidator`, así que un QR con el código 6 y tramos da `DecodeResult.Invalid` (§1.3 #5). `RecipeShareBinary` no cambia. | Oculta mejor que deshabilitada: no hay nada que explicar. La doble barrera (interfaz y códec) cubre cualquier otro camino. |
| D34 | Guardar un shot como receta (resuelve §6; P3) | `BrewDetailScreen.DetailButtons` oculta «Guardar como receta» si el shot es un espresso, como ya hace con los de sin báscula. `RecipeFromBrew` no cambia. | Decisión del usuario (P3), recogida en el spec §3.5. |
| D35 | Cambio de formato en el editor (concreta §3.5) | `RecipeEditForm` gana `yield: String = ""`, `shotTimeMin: String = ""`, `shotTimeMax: String = ""`, `val isEspresso` y `fun withMethod(method: BrewMethod?): RecipeEditForm` (limpia los datos del otro formato: los tramos vuelven al tramo por defecto, o el rendimiento y los tiempos a vacío) y `fun losesDataSwitchingTo(method: BrewMethod?): Boolean` (hay tramos distintos del de por defecto, o rendimiento o tiempos escritos). `RecipeFormErrors` gana `yield` y `shotTime`. El ViewModel, si `losesDataSwitchingTo` es `true`, guarda el método pendiente y la pantalla muestra un `AntModal` de confirmación; si no, cambia en el acto. | Toda la lógica del formulario es pura y se prueba en `RecipeEditFormTest`, como la de los tramos. |

### 2.5 Interfaz

| ID | Tema | Decisión | Motivo |
|---|---|---|---|
| D36 | Preparar (concreta §3.8 de la revisión 1; P4) | **Cambia en parte con la enmienda 1 (§10.3).** Sin receta, encima de los campos, `AntSegmented` «Filtrado / Espresso» (`prepare_kind`). En `ui/prepare/FreeBrewInput.kt`: `enum class FreeKind { FILTER, ESPRESSO }`; `data class EspressoFreeInput(doseG = 18.0, yieldG: Double? = null, timeMinS: Int? = null, timeMaxS: Int? = null)`; `parseEspressoDose(text)` (5–30, un decimal), `parseEspressoYield(text)` (5–150, un decimal), `parseShotSeconds(text)` (entero de 5 a 120) y `fun checkEspressoFree(dose: String, yield: String, min: String, max: String): EspressoFreeInput?` (`null` si algo no vale; rendimiento y tiempos vacíos valen; un solo tiempo o `min > max` no vale). `canStartScaleless` gana `espresso: Boolean` y los textos del espresso. `PrepareViewModel` guarda `freeKind` y `espressoFree` en memoria (`MutableStateFlow`), con `setFreeKind(kind)` y `setEspressoFree(input)`, y su `plan` lleva `espresso = EspressoTarget(…)` con Espresso. Con Espresso, «Empezar» y «Empezar sin báscula» exigen `checkEspressoFree != null`. Una receta de espresso escalable usa `parseEspressoDose` para su dosis. `PrepareUiState` gana `freeKind`, `espressoFree`, `cancelledShot` y `val espressoTarget: EspressoTarget?` (el de la receta). | Los mismos rangos que el validador. En memoria y con 18 g al empezar, por decisión del usuario (P4): no se guarda en `BrewSettings` ni viaja en la copia. |
| D37 | Sesión (concreta §3.8) | **Cambia en parte con la enmienda 1 (§10.3).** `ui/session/EspressoPanels.kt` (nuevo): `EspressoPrepPanel` (paso único con «Tarar» y «Saltar»), `EspressoReadyPanel` (Iniciar y `espresso_ready_hint`), `EspressoActivePanel` (tiempo grande, `rendimiento / objetivo`, ratio en vivo, primeras gotas al detectarse, Terminar y, en Experto, la gráfica), `EspressoScalelessReadyPanel` y `EspressoScalelessActivePanel` (Iniciar, «Primeras gotas» una vez y Terminar). `SessionScreen` los elige con `ui.espresso != null` antes de las ramas actuales. `ScaleUiState` gana `espresso: EspressoUi? = null` con `data class EspressoUi(val phase: EspressoPhase, val doseG: Double?, val target: EspressoTarget?, val firstDropMs: Long?)`; sin báscula, la fase sale de `TimedSession` (`ARMED`, `PUMPING` sin primeras gotas, `EXTRACTING` con ellas, `FINISHED`). `ScaleUiState.targetWaterG` es el rendimiento objetivo. El gestor gana `startShot()`, `markFirstDrops()` y `acknowledgeCancelledShot()`; `finishBrew()`, `endSession()`, `discardSession()`, `restartPrep()` y `closeConnection()` ganan su rama de espresso. | Paneles propios no tocan `PrepPanel` (cuatro pasos) ni `ActivePanel` (dial y etapas). |
| D38 | Gráfica (concreta §3.8) | `brew/ChartAxis.kt`: `fits` y `top` pasan a `internal` sin cambiar su comportamiento, y se añade `object EspressoChartAxis` con tiempo desde 40 s en pasos de 10 s; rendimiento en g `40, 60, 80, 100, 120, 160` y luego `+40`, en oz `1.5, 2, 3, 4, 6` y luego `+2`; flujo en g/s `4, 6, 8, 10` y luego `+2`, en oz/s `0.15, 0.2, 0.3, 0.4` y luego `+0.1`. Mismo límite de llenado (85 %). `ui/scale/BrewChart.kt`: `BrewChart(…, espresso: EspressoOverlay? = null)` con `data class EspressoOverlay(val yieldG: Double?, val timeMinMs: Long?, val timeMaxMs: Long?, val firstDropMs: Long?)` (en gramos; se convierte a la unidad de la báscula al dibujar). Con `espresso`, la escala sale de `EspressoChartAxis` incluyendo el rendimiento objetivo y `timeMaxMs`, se dibujan una línea horizontal (rendimiento), una franja vertical (rango) y una línea vertical discontinua (primeras gotas), y no se dibujan la curva objetivo, la rampa ni las bandas. `drawGridAndLabels(…, timeTickBaseMs: Long = TIME_TICK_BASE_MS)`: el espresso pasa 10 s. | Son los mínimos orientativos del spec (40 s, 40 g, 4 g/s). Reutilizar `fits` y `top` mantiene una sola regla de escalones y `ChartAxisTest` verifica que el filtrado no cambia. |
| D39 | Básico y Experto (concreta §3.8) | **Cambia en parte con la enmienda 1 (§10.3).** `ExpertFeature` gana, al final: `ESPRESSO_CHART` (gráfica en vivo y del detalle), `ESPRESSO_FIRST_DROP` (primeras gotas en la sesión, el resumen, el detalle y el botón sin báscula), `ESPRESSO_PREINFUSION` (campo del resumen y de la edición, y dato del detalle) y `ESPRESSO_SHOT_RESULT` («En rango / Corto / Largo»). El motivo de fin sigue en `SUMMARY_FINISH_REASON`. En Básico quedan dosis, rendimiento (con el objetivo), ratio y tiempo. | Es la lista del §3.8: en Básico solo dosis, rendimiento, ratio y tiempo. El botón «Primeras gotas» sin báscula solo en Experto es decisión del usuario (P5), recogida en el spec §3.4 y §3.8. |
| D40 | Resumen y escritura (concreta §3.4 y §3.8) | **Cambia en parte con la enmienda 1 (§10.3).** `ui/session/EspressoSummary.kt` (nuevo), elegido por `SessionScreen` con `ui.espresso != null` en `Finished`: dosis, rendimiento, ratio, tiempo; en Experto, primeras gotas, motivo, resultado y preinfusión (`AntInput` numérico, 0–60). Sin báscula, el campo «Rendimiento» (vacío o con el previsto) y «Guardar». `BrewRepository.updateEspressoSummary(id: Long, preinfusionS: Int?, yieldG: Double?)` (nuevo) → `BrewDao.applyEspressoSummary` (nuevo, `@Transaction`): `UPDATE brews SET preinfusionS = :s WHERE id = :id AND method = 'ESPRESSO'` y, con `yieldG`, `updateScalelessAmounts(id, doseG, yieldG, ratio)` con la dosis guardada. En `ui/session/SessionFormat.kt`: `formatFirstDrops(ms)` y `espressoYieldText(totalWaterG)` («—» con `<= 0.0`). No hay botón de compartir en el resumen de un espresso. | Escribir solo esas columnas no pisa los datos manuales, que se editan aparte con «Añadir detalles». La tarjeta de compartir del shot está fuera de alcance (§1). |
| D41 | Comparación (concreta §3.7) | **Cambia en parte con la enmienda 1 (§10.3).** `BrewListRow` y `BrewListItem` ganan `method: BrewMethod?`, y la consulta `list` lo selecciona. `ComparePickA.Loaded` gana `espresso: Boolean`. `internal fun comparableCandidates(rows: List<BrewListItem>, aId: Long, aEspresso: Boolean): List<BrewListItem>` (nueva, pura): sin A, sin las de sin báscula y solo las del mismo tipo. `BrewDao.comparableCount(espresso: Boolean)` (sustituye a la actual): `SELECT COUNT(*) FROM brews WHERE scaleless = 0 AND (COALESCE(method, '') = 'ESPRESSO') = :espresso`. `compareScale(series, kind, unit, xMaxMs, espresso: Boolean = false)` usa `EspressoChartAxis` con `espresso`; `BrewCompareViewModel` lo pasa si A y B son espressos. | La lista de selección debe cumplir las dos direcciones del §3.7. `COALESCE` evita que un método `NULL` caiga fuera de los dos lados. |
| D42 | Lo que se oculta en espresso (amplía) | **Cambia en parte con la enmienda 1 (§10.3).** `SessionOptionsSheet`: «Seguir el objetivo» de la simulación (`hasTarget = ui.target != null && ui.espresso == null`); la acción de compartir del detalle; «Guardar como receta» (D34); `RecipeCurvePreview` en el editor; y los recorridos guiados de la sesión (`sessionTour` devuelve `null` con `ui.espresso != null`). | No tienen sentido con un shot o apuntan a anclas que el panel de espresso no tiene. Simular un shot está fuera de alcance (§1). |

### 2.6 Pruebas

| ID | Tema | Decisión | Motivo |
|---|---|---|---|
| D43 | Falsos y alcance (amplía §5; P6) | `test/.../brew/EspressoTestFixtures.kt` (nuevo): `FakeEspressoScale(config, startMs)` con una lectura cada 100 ms (`sample(netG, flowGps)`, `rise(gps, ms)`, `hold(ms)`, `spike(g)`, `removeCup()`), el temporizador simulado como `FakeScale` y la lista de efectos. `BrewTestFixtures.FakeScale.apply` añade `BrewEffect.Cancelled, BrewEffect.YieldAlert -> continue`. Además del motor y los datos, se prueban en la JVM el gestor (`ScaleSessionManagerEspressoTest`) y las funciones puras de la interfaz (`FreeBrewInputTest`, `RecipeEditFormTest`, `BrewEditFormTest`, `ComparePickFilterTest`, `EspressoChartAxisTest`). | El §5 pide tests JVM del motor y de los datos; el usuario los amplía al gestor y a las funciones puras de la interfaz (P6), y cada fase los lleva en su tabla de tests. La cancelación sin guardar y el método guardado viven en el gestor y no se pueden probar en el motor. Ningún test nuevo es instrumentado. |
| D44 | Instrumentados | No se escriben ni se ejecutan (P2), tampoco `HistoryMigrationTest`. Se actualiza (la migración en las listas y `HistoryDatabase.VERSION` en lugar de 8) solo para que `androidTest` compile. | El spec deja fuera los tests instrumentados; que compilen evita romper a quien los ejecute más adelante. |

## 3. Fases

Orden: F0 → F1 → … → F14. F2 y F3 dependen solo de F1. F4 depende de F1 (`FinishReason`, `FinishedBrew`); F5, de F4
(`EspressoConfig`). F6 necesita F2, F3 (ajuste), F4 y F5; F7, F6. F8 a F13 necesitan F6 y F7, y entre ellas solo F11
depende de F9 (la capa de la gráfica).

| Fase | Contenido | Tamaño |
|---|---|---|
| F0 | Línea base: tests de las clases que se tocan y lint | S |
| F1 | Datos: motivos de fin, columnas, preinfusión, migración aislada y su test JVM | M |
| F2 | Recetas de espresso: valores, validador, curva de una etapa, lista y QR bloqueado | M |
| F3 | Copia de seguridad (`FORMAT_VERSION` 3) y ajuste del aviso en `BrewSettings` | S |
| F4 | Motor `EspressoSession` con todos sus tests | L |
| F5 | `TimedSession` en espresso (sin báscula) | S |
| F6 | Gestor con báscula: tipo de sesión, paso previo, objetivo, aviso, cancelación y guardado | L |
| F7 | Gestor sin báscula: shot cronometrado con primeras gotas | S |
| F8 | Preparar: selector «Filtrado / Espresso», campos y aviso de cancelación | M |
| F9 | Sesión: paneles de espresso, gráfica con ejes propios y funciones de Experto | L |
| F10 | Resumen del shot, preinfusión y rendimiento escrito | M |
| F11 | Historial: detalle, edición, lista y comparación | M |
| F12 | Editor y lista de recetas de espresso | M |
| F13 | Ajustes: «Avisar N g antes del objetivo» | S |
| F14 | Verificación: tests del spec, lint, E2E por adb y guía de la prueba con la DOT | M |

Cada fase deja `:app` compilando y sus tests en verde. Se compila solo `:app` (`./gradlew :app:compileDebugKotlin`) y
se prueban solo las clases de la fase (`./gradlew :app:testDebugUnitTest --tests …`), nunca con `./gradlew build`, con
builds limpios ni con la batería completa.

Las rutas de `main` son relativas a `app/src/main/kotlin/dev/josueamaya/pourline/`; `test/...` y `androidTest/...` son
`app/src/test/kotlin/dev/josueamaya/pourline/` y `app/src/androidTest/kotlin/dev/josueamaya/pourline/`. En las órdenes,
`T=dev.josueamaya.pourline`.

- **Sin ARTEMIS.** Para mirar la interfaz, adb directo (`uiautomator dump`, `input tap`, `screencap`), solo en F14.
- **Textos:** cada fase añade los suyos en `values/strings.xml` y `values-en/strings.xml` (§3.1).
- **Commits:** uno por fase, en Conventional Commits y en inglés, sin `Co-Authored-By` ni atribución, y solo si se
  piden.

### F0. Línea base

**Objetivo:** conocer el punto de partida de las clases que se van a tocar, sin cambiar código.

**Pasos:**

1. `./gradlew :app:testDebugUnitTest --tests "$T.brew.BrewSessionTest" --tests "$T.brew.TimedSessionTest" --tests "$T.brew.ChartAxisTest" --tests "$T.brew.TargetCurveTest" --tests "$T.history.*" --tests "$T.recipe.RecipeValidatorTest" --tests "$T.recipe.RecipeTest" --tests "$T.recipe.share.RecipeShareCodecTest" --tests "$T.backup.*" --tests "$T.settings.SettingsSnapshotTest" --tests "$T.settings.ExperienceModeTest" --tests "$T.session.*" --tests "$T.ui.prepare.FreeBrewInputTest" --tests "$T.ui.history.*" --tests "$T.ui.recipes.RecipeEditFormTest" --tests "$T.ui.recipes.RecipeSharePromptTest" --tests "$T.ui.session.*"`.
2. `./gradlew :app:lintDebug`: anotar los errores y los avisos.

Las cifras y los fallos previos van a la cabecera del plan. No hay commit.

### F1. Datos y migración

**Objetivo:** el modelo y la base de datos del espresso, con la migración aislada y su test JVM.

**Archivos:**

| Archivo | Cambio |
|---|---|
| `brew/BrewModels.kt` | `FinishReason.FLOW_STOPPED` y `CUP_REMOVED` (D1); `FinishedBrew.firstDropMs: Long? = null` (D6). |
| `brew/EspressoModels.kt` (nuevo) | `EspressoTarget` (D6). El resto del archivo llega en F4. |
| `ui/scale/BrewSummaryCard.kt` | `FinishReason.textRes()` con las dos ramas nuevas (el `when` es exhaustivo). |
| `history/BrewEntities.kt` | Las cinco columnas de `BrewEntity` (D2). |
| `history/HistoryModels.kt` | `UsedTarget.curve` y `fit` opcionales (D5); `BrewContext.espresso` (D6); `BrewDetails.preinfusionS`, `PREINFUSION_RANGE_S` y `normalized()` (D7). |
| `history/BrewRepository.kt` | `save` con `target?.curve?.let(…)` (D5); `brewEntity` copia `firstDropMs` y el objetivo (D6). |
| `history/BrewDao.kt` | `updateDetailsRow` y `applyDetails` con `preinfusionS` (D7). |
| `history/MigrationEspresso.kt` (nuevo) | `ESPRESSO_FROM_VERSION`, `ESPRESSO_COLUMNS` y `MIGRATION_ESPRESSO` (D3). |
| `history/HistoryDatabase.kt` | `VERSION = 9`, KDoc y `addMigrations(…, MIGRATION_ESPRESSO)`. |
| `app/schemas/dev.josueamaya.pourline.history.HistoryDatabase/9.json` | Nuevo, generado por Room. `8.json` no cambia. |
| `recipe/RecipeEntities.kt`, `recipe/Recipe.kt`, `recipe/RecipeRepository.kt` | Las tres columnas de `RecipeEntity`, los tres campos de `Recipe` y su paso por `toRecipe` y `toEntity` (D2). Los valores derivados llegan en F2. |
| `session/ScaleSessionManager.kt` | `lastFit` solo con `curve` y `fit` (D5). Nada más en esta fase. |
| `ui/history/BrewEditViewModel.kt` | `BrewDetails(…)` con `preinfusionS = entity.preinfusionS` (argumentos con nombre). |
| `androidTest/.../history/HistoryMigrationTest.kt` | `MIGRATION_ESPRESSO` en las listas de `addMigrations` y `HistoryDatabase.VERSION` donde espera 8 (D44). |

**Tests:**

| Archivo | Casos |
|---|---|
| `test/.../history/MigrationEspressoTest.kt` (nuevo) | `` `the migration adds the eight espresso columns without defaults` `` (SQL grabado). `` `applying the migration to the old schema gives the exported new schema` `` (D4). `` `the migration ends at the current database version` ``. |
| `test/.../history/BrewRepositoryMappingTest.kt` | `` `an espresso stores its first drops and its frozen target` ``. `` `a reference without curve or fit stores the reference and no fit` ``. Los casos existentes siguen igual. |
| `test/.../history/HistoryModelsTest.kt` | `` `preinfusion is kept only for espresso and within 0 to 60 s` ``. |
| `test/.../history/HistoryConvertersTest.kt` | `` `the new finish reasons round trip by name` ``. |

**Verificación:** `./gradlew :app:compileDebugKotlin` (genera `9.json`; comprobar con `git status` que `8.json` no
cambia); `./gradlew :app:compileDebugAndroidTestKotlin` (solo compila);
`./gradlew :app:testDebugUnitTest --tests "$T.history.*"`.

Commit sugerido: `feat(history): add the espresso columns and an isolated database migration`.

### F2. Recetas de espresso

**Objetivo:** las reglas y los valores de una receta de espresso, y su bloqueo en el QR.

**Archivos:**

| Archivo | Cambio |
|---|---|
| `recipe/Recipe.kt` | `totalWaterG` con `yieldG` e `isEspresso` (D30). |
| `recipe/RecipeValidator.kt` | Errores, constantes y reglas de D31. |
| `recipe/RecipeRepository.kt` | `RecipeListItem` con `yieldG`, `shotTimeMinS`, `shotTimeMaxS` y `totalWaterG` con el rendimiento (D30). |
| `brew/TargetCurve.kt` | `TargetCurve.espresso(yieldG)` y `fromRecipe` sin tramos (D26). |
| `recipe/share/RecipeShareCodec.kt` | `encodeResult` → `Invalid` con un espresso (D33). |

`RecipeEditForm.errors()` solo mira los `RecipeError` que conoce (`has(…)`), así que no cambia en esta fase. Hasta F12,
el editor guarda una receta Espresso con tramos como hoy; F12 añade el formulario y los errores nuevos.

**Tests:**

| Archivo | Casos |
|---|---|
| `test/.../recipe/RecipeValidatorTest.kt` | `` `a valid espresso recipe has no errors` `` (18 g, 36 g, 25–30 s). `` `espresso dose must be 5 to 30 g with one decimal` `` (4,9, 30,1 y 18,25). `` `espresso yield is required and 5 to 150 g with one decimal` ``. `` `the shot time needs both ends and 5 ≤ min ≤ max ≤ 120` `` (solo uno, 4, 121, 30–25, 25–25 vale). `` `an espresso recipe cannot have stages` ``. `` `a filter recipe cannot have espresso fields` ``. Los casos existentes siguen igual. |
| `test/.../recipe/RecipeTest.kt` | `` `an espresso recipe uses its yield for total water and ratio` ``. `` `a legacy espresso recipe with stages uses its last pour` ``. |
| `test/.../brew/TargetCurveTest.kt` | `` `a recipe without stages gives a one stage curve at its yield` ``. `` `the espresso curve scales its yield` ``. |
| `test/.../recipe/share/RecipeShareCodecTest.kt` | `` `an espresso recipe is not encoded` ``. `` `a QR with the espresso method and stages is invalid` `` (código 6 con tramos, con `RecipeShareFixtures`). |

**Verificación:** `./gradlew :app:compileDebugKotlin` y
`./gradlew :app:testDebugUnitTest --tests "$T.recipe.*" --tests "$T.brew.TargetCurveTest" --tests "$T.ui.recipes.*"`.

Commit sugerido: `feat(recipe): validate espresso recipes and keep them out of the QR`.

### F3. Copia de seguridad y ajuste del aviso

**Objetivo:** que todo lo nuevo viaje en la copia y que exista el ajuste del aviso.

**Archivos:**

| Archivo | Cambio |
|---|---|
| `backup/BackupDtos.kt` | Campos de `BrewDto`, `RecipeDto` y `SettingsDto` (D9). |
| `backup/BackupMapping.kt` | `toDto`, `toEntity` y `toSnapshot` con los campos nuevos. |
| `backup/BackupFormat.kt` | `FORMAT_VERSION = 3` y su KDoc. |
| `settings/SettingsSnapshot.kt` | `espressoAlertOffsetG: Float? = null`. |
| `settings/BrewSettings.kt` | `espressoAlertOffsetG`, `setEspressoAlertOffsetG`, la clave, las constantes, `exportInto` y `restoreFrom` (D10). |
| `test/.../backup/BackupFixtures.kt` | `fullRows` con un shot de espresso y una receta de espresso con todos los campos; `fullSettings` con el aviso. |

**Tests:**

| Archivo | Casos |
|---|---|
| `test/.../backup/BackupMappingTest.kt` | `` `espresso brews and recipes round trip with every new field` ``. `` `the espresso alert setting round trips` ``. |
| `test/.../backup/BackupArchiveTest.kt` | `` `a format 2 archive imports with the espresso fields empty` `` (JSON escrito a mano sin los campos). `` `a format 3 archive round trips` ``. |
| `test/.../backup/BackupFormatTest.kt` | `FORMAT_VERSION == 3` (expectativa que cambia por el spec). |
| `test/.../settings/SettingsSnapshotTest.kt` | `` `the espresso alert is exported and restored` ``. `` `a snapshot without it keeps the default` ``. |
| `test/.../settings/BrewSettingsTest.kt` (nuevo) | `` `the espresso alert defaults to 2 g` ``. `` `only 0 to 5 g in 0.5 g steps are accepted` ``. `` `a stored value outside the list reads as the default` ``. |

**Verificación:** `./gradlew :app:compileDebugKotlin` y
`./gradlew :app:testDebugUnitTest --tests "$T.backup.*" --tests "$T.settings.SettingsSnapshotTest" --tests "$T.settings.BrewSettingsTest"`.

Commit sugerido: `feat(backup): export the espresso fields and the alert setting in format 3`.

### F4. Motor `EspressoSession`

**Objetivo:** el shot completo en la JVM: inicio, primeras gotas, fin, cancelación y aviso.

**Archivos:**

| Archivo | Cambio |
|---|---|
| `brew/EspressoConfig.kt` (nuevo) | D11. |
| `brew/EspressoModels.kt` | `EspressoPhase`, `EspressoState`, `ShotResult` y `shotResult` (D12, D21). |
| `brew/BrewModels.kt` | `BrewEffect.Cancelled` y `BrewEffect.YieldAlert` (D18, D19). |
| `brew/EspressoSession.kt` (nuevo) | D11 a D20. |
| `session/ScaleSessionManager.kt` | `handle`: las dos ramas nuevas sin efecto todavía (el `when` es exhaustivo). |
| `test/.../brew/BrewTestFixtures.kt` | `FakeScale.apply` con las dos ramas nuevas. |
| `test/.../brew/EspressoTestFixtures.kt` (nuevo) | `FakeEspressoScale` (D43). |

**Tests** (`test/.../brew/EspressoSessionTest.kt`, nuevo; `nowMs` empieza en 10 000 y cada lectura avanza 100 ms):

| Grupo | Casos |
|---|---|
| Primeras gotas | `` `with start the first drops are stored after t0` ``: Iniciar, 6 s a 0 g, luego 2 g/s → `EXTRACTING`, `firstDropMs = 6_000 ± 100` y `t0` el del botón. `` `without start the shot begins at the first drops` ``: sin Iniciar, 2 g/s → `t0` = la primera lectura ≥ 0,3 g, `firstDropMs = 0`, y las lecturas de la confirmación son las primeras muestras. `` `a short spike is not the first drops` ``: +0,5 g durante 300 ms y vuelta a 0 → sigue `ARMED`. `` `a jump that does not keep rising is not the first drops` ``: +0,5 g que se queda plano 1 s → sigue `ARMED` y la base pasa a 0,5. `` `tare resets the baseline` ``. |
| Fin por flujo parado | `` `the shot ends with flow stopped after 3 s stable` ``: 2 g/s hasta 36 g y luego 36,0 → `FLOW_STOPPED` en el primer instante con 3 s estables; tiempo = la última lectura con flujo ≥ 0,3; rendimiento 36,0. `` `slow dripping delays the end and adds to the yield but not to the time` ``: tras parar, +0,1 g cada 800 ms durante 4 s → el fin llega más tarde y el rendimiento incluye el goteo. `` `a 0.2 g change is not stable` `` (cuantización y épsilon). `` `the timer is paused at the end` ``. |
| Taza retirada | `` `removing the cup ends the shot with the last calm weight` ``: 36,0 estable 1 s, 38,5 (apretón), 30, 10, −80 → `CUP_REMOVED`, rendimiento 36,0, `interrupted = true`, tiempo el de −80. `` `removing the cup mid flow keeps the weight before the handling` `` (a 3 g/s). `` `a single reading under the baseline is ignored` ``. `` `a knock above the baseline is not a removal` ``. |
| Cancelación | `` `no drops 60 s after start cancels without finishing` ``: `[PauseTimer, Cancelled]` a los 60 s (por `onTick` y por `onWeight`), sin `Finished`. `` `finish before the first drops cancels` ``. `` `disconnecting before the first drops cancels` ``. |
| Tope y otros fines | `` `the shot ends at 120 s with max duration` `` (tiempo 120 000 y la última lectura válida). `` `finish ends with manual at the press` ``. `` `disconnecting while extracting ends with disconnected` `` (`interrupted = true`, sin `PauseTimer`). |
| Aviso | `` `the alert fires once at target minus N` `` parametrizado con N = 0, 0,5, 2 y 5 (objetivo 36 g): `YieldAlert` en la primera lectura con `≥ 36 − N`, y una sola vez aunque el peso baje y vuelva a subir. `` `no target, no alert` ``. |
| Temporizador | `` `start asks for the timer like a filter brew` `` (`RESET` → `StartTimer`; `PAUSED` → `ResetTimer` + `StartTimer`; `RUNNING` → nada). `` `a paused or reset timer does not end the shot` ``. |
| Resumen | `` `the summary has yield, ratio, average and max flow and no stability` `` (con dosis 18: ratio 2,0; `pours` vacío; `stability` de todas las muestras `null`). `` `ounces are converted and the thresholds stay in grams` ``. |
| Resultado | `test/.../brew/EspressoModelsTest.kt` (nuevo): `` `shot result compares whole seconds inclusively` `` (24,9 s corto, 25,0 y 30,9 en rango, 31,0 largo) y `` `no range, no result` ``. |

**Verificación:** `./gradlew :app:compileDebugKotlin` y
`./gradlew :app:testDebugUnitTest --tests "$T.brew.EspressoSessionTest" --tests "$T.brew.EspressoModelsTest" --tests "$T.brew.BrewSessionTest"`
(`BrewSessionTest` porque cambia su fixture).

Commit sugerido: `feat(brew): add the espresso shot engine`.

### F5. `TimedSession` en espresso

**Enmienda 1:** deshecha en E3 (§10.4).

**Objetivo:** el cronómetro del shot sin báscula, con primeras gotas y tope de 120 s.

**Archivos:**

| Archivo | Cambio |
|---|---|
| `brew/TimedSession.kt` | `arm(amounts, espresso)`, `firstDrop(nowMs)`, `firstDropMs`, el tope según el modo y `FinishedBrew.firstDropMs` (D29); `PlannedAmounts.ratio` con `waterG <= 0` → `null` (D8). |

**Tests:**

| Archivo | Casos |
|---|---|
| `test/.../brew/TimedSessionTest.kt` | `` `an espresso shot ends at 120 s` ``. `` `first drops are stored once and only while active` ``. `` `the finished shot carries the first drops` ``. `` `an empty yield gives no ratio` ``. `` `a filter session keeps its 900 s limit and has no first drops` ``. |
| `test/.../session/BrewPlanTest.kt` | `` `planned amounts without yield have no ratio` ``. |

**Verificación:** `./gradlew :app:compileDebugKotlin` y
`./gradlew :app:testDebugUnitTest --tests "$T.brew.TimedSessionTest" --tests "$T.session.BrewPlanTest"`.

Commit sugerido: `feat(brew): time espresso shots without a scale`.

### F6. Gestor con báscula

**Objetivo:** abrir, armar, ejecutar, cancelar y guardar un shot con báscula desde el gestor.

**Archivos:**

| Archivo | Cambio |
|---|---|
| `session/BrewPlan.kt` | `BrewPlan.espresso` (D22). |
| `session/ScaleUiState.kt` | `ActiveTarget.espresso`, `EspressoUi`, `ScaleUiState.espresso` y `cancelledShot` (D22, D25, D37). |
| `session/PrepFlow.kt` | `startEspresso()`, `PrepState.espresso` y la rama de `confirmTare()` (D23). |
| `brew/StageNotifier.kt`, `ui/scale/AndroidStageNotifier.kt` | `yieldAlert()` (D28). |
| `session/ScaleSessionManager.kt` | Constructor (D22); `espresso`, `espressoOpen` y lo congelado; `startSession` (sesión de espresso, `PrepFlow.startEspresso()`); `applyPrep` (`Arm` → `espresso.arm(…)`); `onMessage`, el tick y el colector de conexión hacia `espresso`; `publish()` (`brew` y `espresso`); `withTarget` y `alertStage` sin guía ni avisos de etapa; `scaledTarget` y `resolveRecipe`/`resolveCatalog`/`resolveBrew` (D26); `handle` (`YieldAlert`, `Cancelled`); `save()` (D27); `startShot()`, `acknowledgeCancelledShot()` y las ramas de `finishBrew`, `endSession`, `discardSession`, `restartPrep` y `closeConnection` (D37). |
| `PourlineApp.kt` | `espressoAlertOffsetG = brewSettings.espressoAlertOffsetG`. |
| `test/.../session/ScaleTestFakes.kt` | `FakeNotifier.yieldAlerts`; un helper `openEspressoSession(...)` junto a `beginArmedSession`. |

**Tests:**

| Archivo | Casos |
|---|---|
| `test/.../session/PrepFlowTest.kt` | `` `the espresso prep arms right after the tare` ``. `` `skipping the espresso tare also arms` ``. `` `the espresso prep never asks for the dose` ``. |
| `test/.../session/ScaleSessionManagerEspressoTest.kt` (nuevo; `TestCoroutineScheduler`, `UnconfinedTestDispatcher` y `clock = { scheduler.currentTime }`, como los demás) | `` `an espresso recipe opens an espresso session with its frozen target` `` (rendimiento escalado por la dosis, rango sin escalar). `` `the free espresso plan opens an espresso session without a recipe` ``. `` `a filter recipe still opens a filter session` ``. `` `a finished shot is saved as espresso with first drops and target` `` (`FakeBrewSaver`: `details.method == ESPRESSO`, `context.espresso`, `firstDropMs`, `target.curve == null`, `target.fit == null`). `` `a free shot is saved with the espresso method` ``. `` `no drops in 60 s cancels, saves nothing and closes the session` `` (`cancelledShot` fijado, `hasSession == false`, ningún guardado). `` `acknowledging the cancel clears it` ``. `` `the yield alert sounds once` `` (`FakeNotifier.yieldAlerts == 1`, con el ajuste a 2 g). `` `start does not wait for the countdown` ``. `` `no stage guide or stage alerts in an espresso session` ``. `` `losing the scale while pumping goes back to the tare step without saving` ``. `` `repeating an espresso brew targets its yield and range` ``. |

**Verificación:** `./gradlew :app:compileDebugKotlin` y
`./gradlew :app:testDebugUnitTest --tests "$T.session.*"` (incluye todos los `ScaleSessionManager*Test`, que deben pasar sin cambios salvo el fixture).

Commit sugerido: `feat(session): run espresso shots with the scale`.

### F7. Gestor sin báscula

**Enmienda 1:** deshecha en E3 (§10.4).

**Objetivo:** el espresso cronometrado de SPEC-007.

**Archivos:**

| Archivo | Cambio |
|---|---|
| `session/ScaleSessionManager.kt` | `startScalelessSession` con espresso (`timed.arm(amounts, espresso = true)` y el rendimiento de D29); Iniciar sin cuenta (D24); `markFirstDrops()`; `publish()` con `EspressoUi` desde `TimedSession`; `save()` con el método y el objetivo (D27). |

**Tests:**

| Archivo | Casos |
|---|---|
| `test/.../session/ScaleSessionManagerEspressoTest.kt` | `` `a scaleless shot records time, optional first drops and the planned yield` ``. `` `a scaleless shot without yield is saved empty` `` (`totalWaterG == 0.0`, `finalRatio == null`). `` `a scaleless shot ends at 120 s` ``. `` `first drops can only be marked once` ``. |
| `test/.../session/ScaleSessionManagerScalelessTest.kt` | Sin cambios; debe pasar igual. |

**Verificación:** `./gradlew :app:compileDebugKotlin` y
`./gradlew :app:testDebugUnitTest --tests "$T.session.ScaleSessionManagerEspressoTest" --tests "$T.session.ScaleSessionManagerScalelessTest"`.

Commit sugerido: `feat(session): time espresso shots without the scale`.

### F8. Preparar

**Enmienda 1:** E1 cambia lo que se ofrece sin báscula y con la báscula sin conectar (§10.4).

**Objetivo:** empezar un espresso desde Preparar, con receta o con la entrada libre, y ver el aviso de cancelación.

**Archivos:**

| Archivo | Cambio |
|---|---|
| `ui/prepare/FreeBrewInput.kt` | D36. |
| `ui/prepare/PrepareViewModel.kt` | `freeKind`, `espressoFree`, `setFreeKind`, `setEspressoFree`, `plan` con `espresso`, `cancelledShot`, `acknowledgeCancelledShot()`, `setRecipeDose` con `parseEspressoDose` para una receta de espresso (D36). |
| `ui/prepare/PrepareScreen.kt` | El selector `prepare_kind` en `DoseCard` sin receta; `EspressoFreeFields` (dosis, rendimiento, mínimo y máximo, tags `prepare_dose`, `prepare_yield`, `prepare_time_min`, `prepare_time_max`) con `prepare_espresso_range_error`; con receta de espresso, las columnas Dosis, Rendimiento y Ratio y el rango debajo; los botones exigen la entrada válida; el aviso con `LaunchedEffect(ui.cancelledShot)`. |
| `ui/scale/TargetPicker.kt`, `ui/recipes/RecipeFormatters.kt` | La fila de una receta de espresso: `18 g → 36 g · 25–30 s`, con `espressoRecipeSummary(doseG, yieldG, minS, maxS)` (nueva, junto a `recipeSummary`). |

**Tests:**

| Archivo | Casos |
|---|---|
| `test/.../ui/prepare/FreeBrewInputTest.kt` | `` `espresso dose is 5 to 30 g with one decimal` ``. `` `espresso yield is optional or 5 to 150 g` ``. `` `shot times are both or none, whole seconds, 5 ≤ min ≤ max ≤ 120` ``. `` `scaleless espresso can start with a valid free input` `` y `` `…not with an invalid one` ``. Los casos del filtrado siguen igual. |

**Verificación:** `./gradlew :app:compileDebugKotlin` y
`./gradlew :app:testDebugUnitTest --tests "$T.ui.prepare.FreeBrewInputTest"`.

Commit sugerido: `feat(prepare): choose filter or espresso in the free input`.

### F9. Sesión y gráfica

**Enmienda 1:** E2 borra los paneles sin báscula (§10.4).

**Objetivo:** los paneles del shot, la gráfica con ejes propios y lo que solo se ve en Experto.

**Archivos:**

| Archivo | Cambio |
|---|---|
| `brew/ChartAxis.kt` | `fits` y `top` `internal`; `EspressoChartAxis` (D38). |
| `ui/scale/BrewChart.kt`, `ui/scale/ChartDrawing.kt`, `ui/scale/Chart.kt` | `EspressoOverlay`, la escala y el dibujo de D38; `timeTickBaseMs`. |
| `settings/ExperienceMode.kt` | Las cuatro `ExpertFeature` nuevas (D39). |
| `ui/session/EspressoPanels.kt` (nuevo) | Los cinco paneles (D37). Tags: `espresso_prep`, `espresso_tare`, `espresso_skip`, `espresso_ready`, `espresso_start`, `espresso_active`, `espresso_time`, `espresso_yield`, `espresso_ratio`, `espresso_first_drops`, `espresso_chart`, `session_finish`, `espresso_mark_first_drops`. |
| `ui/session/SessionScreen.kt` | El reparto con `ui.espresso != null`; `LaunchedEffect(ui.cancelledShot)` → `onDone()` (D25); la simulación sin «Seguir» (D42). |
| `ui/session/SessionTours.kt` | `sessionTour` → `null` en espresso (D42). |
| `ui/session/SessionFormat.kt` | `formatFirstDrops(ms)` y `espressoYieldText(totalWaterG)` (D40). |

**Tests:**

| Archivo | Casos |
|---|---|
| `test/.../brew/EspressoChartAxisTest.kt` (nuevo) | `` `the minimums are 40 s, 40 g and 4 g/s` ``. `` `the tops grow by their steps past the list` ``. `` `ounces use their own steps` ``. |
| `test/.../brew/ChartAxisTest.kt` | Sin cambios; debe pasar igual. |
| `test/.../settings/ExperienceModeTest.kt` | 22 funciones y la lista de nombres con las cuatro nuevas (expectativa que cambia por el spec). |
| `test/.../ui/session/SessionToursTest.kt` | `` `no session tour in an espresso session` ``. |
| `test/.../ui/session/SessionFormatTest.kt` | `` `first drops are shown in whole seconds` ``. `` `an empty espresso yield is shown as a dash` ``. |

**Verificación:** `./gradlew :app:compileDebugKotlin` y
`./gradlew :app:testDebugUnitTest --tests "$T.brew.EspressoChartAxisTest" --tests "$T.brew.ChartAxisTest" --tests "$T.settings.ExperienceModeTest" --tests "$T.ui.session.*"`.

Commit sugerido: `feat(session): show the espresso shot with its own chart`.

### F10. Resumen

**Enmienda 1:** E2 deja solo la preinfusión (§10.4).

**Objetivo:** el resumen del shot, la preinfusión y el rendimiento escrito sin báscula.

**Archivos:**

| Archivo | Cambio |
|---|---|
| `ui/session/EspressoSummary.kt` (nuevo) | D40. Tags: `espresso_summary`, `summary_dose`, `summary_yield`, `summary_ratio`, `summary_time`, `summary_first_drops`, `summary_reason`, `summary_shot_result`, `summary_preinfusion`, `summary_yield_input`, `summary_yield_save`, `summary_done`. |
| `ui/session/SessionScreen.kt` | En `Finished` con `ui.espresso != null`, `EspressoSummary`. |
| `history/BrewRepository.kt`, `history/BrewDao.kt` | `updateEspressoSummary` y `applyEspressoSummary` (D40). |

**Tests:**

| Archivo | Casos |
|---|---|
| `test/.../ui/session/SessionFormatTest.kt` | `` `the shot result text follows the range` `` (con `shotResult`). |

La escritura en Room (`applyEspressoSummary`) es una consulta `@Query` sin lógica; se comprueba en el E2E de F14
(paso 5), porque probar un DAO en la JVM necesita Robolectric, que el proyecto no tiene, y no hay tests instrumentados
(P2).

**Verificación:** `./gradlew :app:compileDebugKotlin` y
`./gradlew :app:testDebugUnitTest --tests "$T.ui.session.SessionFormatTest"`.

Commit sugerido: `feat(session): summarize espresso shots with their pre-infusion`.

### F11. Historial

**Enmienda 1:** E4 quita el rendimiento vacío, y E5 corrige la comparación y la fila de un espresso (§10.4).

**Objetivo:** el shot en el detalle, la edición, la lista y la comparación.

**Archivos:**

| Archivo | Cambio |
|---|---|
| `history/BrewEntities.kt`, `history/BrewDao.kt`, `history/BrewRepository.kt` | `BrewListRow.method`, `BrewListItem.method`, la consulta `list`, `comparableCount(espresso)` (D41). |
| `ui/history/BrewDetailScreen.kt` | Con un espresso: la gráfica con `EspressoOverlay` desde `targetYieldG`, `targetTimeMinS`, `targetTimeMaxS` y `firstDropMs` (con `ESPRESSO_CHART`), sin `FitCard`, y un `EspressoFactsCard`; sin «Guardar como receta» ni compartir (D34, D42). |
| `ui/history/BrewFactsCard.kt` | `EspressoFactsCard(record, mode)`: dosis, rendimiento, ratio y tiempo; en Experto, primeras gotas, preinfusión, resultado y motivo. Tags `brew_detail_facts_yield`, `_first_drops`, `_preinfusion`, `_shot_result`. |
| `ui/history/BrewEditForm.kt`, `BrewEditScreen.kt`, `BrewEditViewModel.kt` | `preinfusion: String` (Experto, `0..60`), `toDetails()` con `preinfusionS`; en un espresso sin báscula, «Rendimiento» en lugar de «Agua» y vacío válido (`amounts()` con `0.0`, D8). |
| `ui/history/HistoryRow.kt`, `HistoryFormatters.kt` | «—» con un espresso de rendimiento vacío. |
| `ui/history/ComparePickViewModel.kt` | `ComparePickA.Loaded.espresso`, `comparableCandidates` y `hasOthers` con `comparableCount(aEspresso)` (D41). |
| `ui/history/CompareChart.kt`, `BrewCompareViewModel.kt` | `compareScale(…, espresso)` (D41). |

**Tests:**

| Archivo | Casos |
|---|---|
| `test/.../ui/history/BrewEditFormTest.kt` | `` `preinfusion accepts whole seconds from 0 to 60` ``. `` `a scaleless espresso accepts an empty yield` ``. `` `a scaleless filter brew still requires water` ``. |
| `test/.../ui/history/ComparePickFilterTest.kt` (nuevo) | `` `an espresso only offers other espressos` ``. `` `a filter brew offers no espressos` ``. `` `scaleless brews and A are never offered` ``. `` `a brew without method counts as filter` ``. |
| `test/.../ui/history/CompareScaleTest.kt` (nuevo) | `` `two espressos use the espresso axes` ``. `` `otherwise the filter axes stay` ``. |

**Verificación:** `./gradlew :app:compileDebugKotlin` y
`./gradlew :app:testDebugUnitTest --tests "$T.ui.history.*" --tests "$T.history.*"`.

Commit sugerido: `feat(history): show, edit and compare espresso shots`.

### F12. Editor y lista de recetas

**Objetivo:** crear, editar y borrar recetas de espresso con su formulario.

**Archivos:**

| Archivo | Cambio |
|---|---|
| `ui/recipes/RecipeEditForm.kt` | D35; `toRecipe()` sin tramos y con los tres campos en espresso; `from(recipe)` con la regla de las heredadas (D32); errores por campo. |
| `ui/recipes/RecipeEditViewModel.kt` | Método pendiente y confirmación (D35); `prepareShare()` vuelve sin hacer nada en espresso (D33). |
| `ui/recipes/RecipeEditScreen.kt` | Con espresso, los campos `recipe_yield`, `recipe_shot_time_min` y `recipe_shot_time_max` en lugar de los tramos; sin `RecipeCurvePreview`; sin la acción de compartir; el `AntModal` `recipe_format_dialog`; el aviso `recipe_espresso_legacy`. |
| `ui/recipes/RecipeRow.kt` | El resumen de espresso con `espressoRecipeSummary` (F8). |

**Tests:**

| Archivo | Casos |
|---|---|
| `test/.../ui/recipes/RecipeEditFormTest.kt` | `` `an espresso form builds a recipe without stages` ``. `` `switching to espresso with stages loses data` `` y `` `…with the default stage does not` ``. `` `switching back to filter clears yield and times` ``. `` `a legacy espresso recipe opens with its last pour as yield and no stages` ``. `` `espresso field errors map to their fields` ``. |
| `test/.../ui/recipes/RecipeSharePromptTest.kt` | `` `an espresso recipe never gets a QR` `` (`noQr == NoQrReason.INVALID`; la acción está oculta, D33). |

**Verificación:** `./gradlew :app:compileDebugKotlin` y
`./gradlew :app:testDebugUnitTest --tests "$T.ui.recipes.*" --tests "$T.recipe.*"`.

Commit sugerido: `feat(recipes): edit espresso recipes with yield and shot time`.

### F13. Ajustes

**Objetivo:** el ajuste «Avisar N g antes del objetivo».

**Archivos:**

| Archivo | Cambio |
|---|---|
| `ui/settings/SettingsScreen.kt` | En la tarjeta de la preparación, un `AntStepper` con `testTag = "settings_espresso_alert"`, de 0 a 5 g en pasos de 0,5, que llama a `setEspressoAlertOffsetG`. Visible en Básico y en Experto. |

**Tests:** ninguno nuevo; la lógica del ajuste ya está en `BrewSettingsTest` (F3).

**Verificación:** `./gradlew :app:compileDebugKotlin`, `./gradlew :app:testDebugUnitTest --tests "$T.settings.BrewSettingsTest"`
y `./gradlew :app:lintDebug` (primera pasada con todos los textos del spec).

Commit sugerido: `feat(settings): set how early the espresso target alert sounds`.

### F14. Verificación

**Objetivo:** el §7 completo y la guía de la prueba con la DOT real.

**Pasos:** el §7. Si aparece algún fallo, se arregla en la fase que corresponde y se repiten solo sus tests.

## 3.1 Cadenas nuevas (`values` / `values-en`)

| Clave | Español | Inglés |
|---|---|---|
| `brew_reason_flow_stopped` | Dejó de caer café | Flow stopped |
| `brew_reason_cup_removed` | Taza retirada | Cup removed |
| `prepare_kind_filter` / `_espresso` | Filtrado / Espresso | Filter / Espresso |
| `prepare_yield` | Rendimiento | Yield |
| `prepare_time_min` / `_max` | Tiempo mín. / Tiempo máx. | Min time / Max time |
| `prepare_seconds` | s | s |
| `prepare_optional` | Opcional | Optional |
| `prepare_espresso_range_error` | Dosis de 5 a 30 g, rendimiento de 5 a 150 g y tiempos de 5 a 120 s, los dos o ninguno. | Dose 5–30 g, yield 5–150 g, and times 5–120 s, both or neither. |
| `prepare_espresso_cancelled` | No cayeron gotas en 60 s: el shot se canceló y no se guardó. | No drops in 60 s: the shot was cancelled and not saved. |
| `recipe_summary_espresso` | %1$s g → %2$s g | %1$s g → %2$s g |
| `espresso_time_range` | %1$d–%2$d s | %1$d–%2$d s |
| `espresso_prep_title` | Pon la taza y tara | Place the cup and tare |
| `espresso_ready_hint` | Inicia al activar la bomba o espera a las primeras gotas | Start when you turn on the pump, or wait for the first drops |
| `espresso_start` | Iniciar | Start |
| `espresso_waiting_drops` | Esperando las primeras gotas… | Waiting for the first drops… |
| `espresso_yield` | Rendimiento | Yield |
| `espresso_yield_of` | %1$s / %2$s | %1$s / %2$s |
| `espresso_first_drops` | Primeras gotas | First drops |
| `espresso_seconds_value` | %1$d s | %1$d s |
| `espresso_chart_title` | Extracción | Extraction |
| `espresso_shot_in_range` / `_short` / `_long` | En rango / Corto / Largo | In range / Short / Long |
| `espresso_preinfusion` | Preinfusión | Pre-infusion |
| `espresso_preinfusion_hint` | Segundos configurados en la máquina | Seconds set on the machine |
| `espresso_yield_prompt` | ¿Cuánto rendimiento salió? | How much yield did you get? |
| `espresso_yield_save` | Guardar | Save |
| `brew_facts_yield` / `_first_drops` / `_preinfusion` / `_shot_result` | Rendimiento / Primeras gotas / Preinfusión / Resultado | Yield / First drops / Pre-infusion / Result |
| `brew_edit_preinfusion_error` | De 0 a 60 s, en segundos enteros. | 0 to 60 s, in whole seconds. |
| `recipe_yield` | Rendimiento | Yield |
| `recipe_shot_time_min` / `_max` | Tiempo mínimo / Tiempo máximo | Minimum time / Maximum time |
| `recipe_error_yield` | De 5 a 150 g, con un decimal como máximo. | 5 to 150 g, with at most one decimal. |
| `recipe_error_shot_time` | Escribe los dos tiempos, de 5 a 120 s, con el mínimo no mayor que el máximo. | Enter both times, 5 to 120 s, with the minimum not above the maximum. |
| `recipe_error_espresso_dose` | De 5 a 30 g, con un decimal como máximo. | 5 to 30 g, with at most one decimal. |
| `recipe_format_title` | ¿Cambiar el formato de la receta? | Change the recipe format? |
| `recipe_format_to_espresso` | Se quitarán los pasos de la receta. | The recipe steps will be removed. |
| `recipe_format_to_filter` | Se quitarán el rendimiento y el rango de tiempo. | The yield and time range will be removed. |
| `recipe_format_confirm` / `_cancel` | Cambiar / Cancelar | Change / Cancel |
| `recipe_espresso_legacy_notice` | Esta receta tenía pasos. Al guardarla como espresso se quitan. | This recipe had steps. Saving it as espresso removes them. |
| `settings_espresso_alert_title` | Aviso del espresso | Espresso alert |
| `settings_espresso_alert_value` | %1$s g antes del objetivo | %1$s g before the target |
| `settings_espresso_alert_hint` | Suena unos gramos antes del rendimiento objetivo, para parar la bomba a tiempo. | Sounds a few grams before the target yield, so you can stop the pump in time. |

«—» reutiliza `prepare_empty_value`; «Terminar», `session_finish`; «Tarar» y «Saltar», las del paso 1 actual.

La enmienda 1 borra `espresso_yield_prompt` y `brew_edit_yield`, renombra `espresso_yield_save` y añade cinco cadenas
(§10.5).

## 4. Trazabilidad con el §5 del spec

| Criterio | Fase | Prueba |
|---|---|---|
| Desde Preparar se inicia un espresso con una receta de espresso y con la entrada libre | F2, F6, F8 | `ScaleSessionManagerEspressoTest.an espresso recipe opens…` y `…the free espresso plan opens…`; `FreeBrewInputTest`; E2E §7.4 pasos 2 y 3 |
| Con Iniciar, `firstDropMs` > 0; sin pulsar, empieza con las primeras gotas y `firstDropMs = 0` | F4, F6 | `EspressoSessionTest.with start…` y `…without start…`; `ScaleSessionManagerEspressoTest.a finished shot is saved…` |
| Termina solo con `FLOW_STOPPED` tras 3 s de peso estable | F4 | `EspressoSessionTest.the shot ends with flow stopped…`, `…slow dripping…`, `…a 0.2 g change…`; E2E §7.4 paso 3 |
| Sin gotas en 60 s tras Iniciar, se cancela y no aparece en el historial | F4, F6, F8, F9 | `EspressoSessionTest.no drops 60 s after start…`; `ScaleSessionManagerEspressoTest.no drops in 60 s cancels, saves nothing…`; E2E §7.4 paso 4 |
| Al retirar la taza, termina, guarda el último peso estable y queda interrumpido | F1, F4 | `EspressoSessionTest.removing the cup…` (D16); `HistoryConvertersTest` (`CUP_REMOVED`) |
| El aviso suena una vez al llegar a `objetivo − N`, con `N` de 0 a 5 g | F3, F4, F6, F13 | `EspressoSessionTest.the alert fires once…` (N = 0, 0,5, 2, 5); `BrewSettingsTest`; `ScaleSessionManagerEspressoTest.the yield alert sounds once` |
| La gráfica en vivo y la del detalle muestran la línea, la franja y la marca | F9, F11 | `EspressoChartAxisTest`; E2E §7.4 pasos 3 y 6 (capturas) |
| Las recetas de espresso se crean, editan y validan (§3.5) y no se comparten por QR | F2, F12 | `RecipeValidatorTest`, `RecipeTest`, `RecipeEditFormTest`, `RecipeShareCodecTest`, `RecipeSharePromptTest`; E2E §7.4 paso 1 |
| La comparación de un espresso solo ofrece otros espressos | F11 | `ComparePickFilterTest`, `CompareScaleTest`; E2E §7.4 paso 7 |
| En Básico solo se ven dosis, rendimiento, ratio y tiempo | F9, F10, F11 | `ExperienceModeTest`; E2E §7.4 paso 8 |
| Con «Sin báscula», Preparar no ofrece el espresso (revisión 2) | E1 | `FreeBrewInputTest` (`effectiveFreeKind`, `pickableRecipes`, `pickableBrews`, `startButtons`); E2E §7.4 paso 5a |
| Con la báscula sin conectar, sin «Empezar sin báscula» y «Empezar» abre la hoja; el gestor no abre un espresso sin báscula (revisión 2) | E1, E3 | `FreeBrewInputTest.startButtons`, `ScaleCardStateTest` (`connectRequest`), `ScaleSessionManagerEspressoTest` (la guarda); E2E §7.4 paso 5b |
| La copia exporta e importa todo lo nuevo, y una copia antigua se importa sin errores | F3 | `BackupMappingTest`, `BackupArchiveTest.a format 2 archive…`, `SettingsSnapshotTest` |
| Tests JVM del motor: gotas con y sin botón, picos, `FLOW_STOPPED`, taza retirada, 60 s, `MAX_DURATION`, aviso con varios `N` | F4 | `EspressoSessionTest` (todos los grupos) |
| Tests JVM de datos: `RecipeValidator`, migración de Room, copia (ida y vuelta y antigua) | F1, F2, F3 | `RecipeValidatorTest`, `MigrationEspressoTest` (D4), `BackupMappingTest`, `BackupArchiveTest` |
| Solo se ejecutan los tests del spec y lint queda limpio | Todas | Cada fase filtra por clase; `:app:lintDebug` en F0, F13 y F14 (§7.2) |
| Prueba con la DOT: 5 shots, ±0,5 g y fin ≤ 3 s tras dejar de caer | F14 | §7.5, la hace el usuario |

## 5. Riesgos

| ID | Riesgo | Mitigación |
|---|---|---|
| R1 | Los umbrales no sirven con la DOT real (ruido de la taza, flujo suavizado, goteo). | Todos en `EspressoConfig`, inyectable en el gestor (D11, D22). El §7.5 anota los casos que fallan para recalibrar, como pide el §6 del spec. |
| R2 | El flujo que manda la DOT llega con retraso o suavizado, y el tiempo del shot sale más largo. | El tiempo usa el último flujo ≥ 0,3 g/s y, si no hay, el inicio de la ventana estable (D15). En el §7.5 se compara el tiempo con la gráfica. Si hace falta, se cambia a un flujo calculado con los pesos sin tocar la API. |
| R3 | Con la precisión baja (`0x18 = 10`, gramos enteros) no se ven subidas de 0,3 g. | El §7.5 se hace con la precisión alta. Se anota en la guía; si el usuario la usa en baja, las primeras gotas tardan más y el espresso con botón sigue funcionando. |
| R4 | Una pausa en la extracción (máquinas de palanca o perfiles con pausa) dispara `FLOW_STOPPED` antes de tiempo. | Fuera del alcance del spec. Se anota en §8; el botón Terminar no se necesita y el shot se puede repetir. |
| R5 | Conflictos al fusionar con SPEC-014 (Room, `FORMAT_VERSION`, `FinishReason`, gestor). | Migración aislada con `ESPRESSO_FROM_VERSION` (D3) y la tabla del §1.4. `MigrationEspressoTest` sigue la constante. |
| R6 | Regresión del filtrado por los cambios en el gestor, `TargetCurve.fromRecipe`, `ChartAxis` o `PlannedAmounts`. | El espresso es una rama aparte (`espressoOpen`) y `BrewSession` no cambia. Los `ScaleSessionManager*Test`, `ChartAxisTest`, `TargetCurveTest` y `TimedSessionTest` existentes pasan sin cambios en sus casos (F5, F6, F9). |
| R7 | `HistoryMigrationTest` no se ejecuta, así que la migración real en un dispositivo no se prueba antes del §7.5. | D4 compara el SQL con el esquema de Room. Si el emulador tiene una instalación anterior, el E2E de §7.4 instala encima y abre el historial (paso 0). El usuario aceptó este riesgo al elegir solo la prueba JVM (P2). Si el móvil del §7.5 ya tiene datos de una versión anterior instalada con la misma firma, la actualización ejercita la migración real. |
| R8 | La pantalla del emulador se duerme durante el E2E. | `KEYCODE_WAKEUP` y `svc power stayon true` antes de empezar (§7.4). |
| R9 | `uiautomator dump` no muestra los `testTag` (la app no activa `testTagsAsResourceId`) y el emulador está en `en-US`. | Localizar por los textos en inglés del §3.1 y por `content-desc`, y tocar el centro de sus `bounds`. |

## 6. Preguntas para el usuario

Todas resueltas por el usuario el 2026-12-04, con la propuesta del plan. Las decisiones ya están en el spec
(revisión 1) y en este plan:

| Pregunta | Decisión | Dónde queda |
|---|---|---|
| P1. Recetas con método Espresso y tramos que ya existen (creadas con el editor actual, de una copia o de un QR antiguo) | Se usan como espresso con el último vertido como rendimiento y sin rango; el editor las abre en formato espresso y quita los tramos al guardar. Un QR antiguo así se rechaza al importarlo. | Spec §3.5 y §4; D32, D33, F2, F12 |
| P2. Test de la migración | Solo el test JVM (el SQL contra los esquemas exportados). Sin tests instrumentados: `HistoryMigrationTest` solo se actualiza para que compile. | Spec §1 y §5; D4, D44, R7 |
| P3. Guardar un espresso como receta | Se oculta «Guardar como receta» en los espressos. | Spec §3.5 y §6; D34, F11 |
| P4. La entrada libre de espresso | Se recuerda solo mientras la app está abierta, con 18 g de dosis inicial. No se persiste. Desde la enmienda 1, solo con el ajuste «Con báscula» (D46). | Spec §3.8; D36, F8 |
| P5. «Primeras gotas» sin báscula | Solo en Experto. Sin efecto desde la enmienda 1: el botón desaparece con la variante sin báscula. | Spec §3.4 y §3.8; D39, F9 |
| P6. Tests más allá del motor y los datos | Sí, en la JVM: el gestor de la sesión y las funciones puras de la interfaz, en las fases que corresponden (F6 y F7: `ScaleSessionManagerEspressoTest`; F8: `FreeBrewInputTest`; F9: `EspressoChartAxisTest`, `SessionToursTest`, `SessionFormatTest`; F10: `SessionFormatTest`; F11: `BrewEditFormTest`, `ComparePickFilterTest`, `CompareScaleTest`; F12: `RecipeEditFormTest`, `RecipeSharePromptTest`). | D43 |
| P7. Rango de la preinfusión | Segundos enteros de 0 a 60. | Spec §3.6; D7, F11 |

## 7. Verificación final

### 7.1 Clases afectadas

JVM (`./gradlew :app:testDebugUnitTest --tests …`, en una sola orden):

- Nuevas: `brew.EspressoSessionTest`, `brew.EspressoModelsTest`, `brew.EspressoChartAxisTest`,
  `history.MigrationEspressoTest`, `settings.BrewSettingsTest`, `session.ScaleSessionManagerEspressoTest`,
  `ui.history.ComparePickFilterTest` y `ui.history.CompareScaleTest`.
- Que cambian o cuyas clases cambian: `brew.BrewSessionTest` (fixture), `brew.TimedSessionTest`, `brew.ChartAxisTest`,
  `brew.TargetCurveTest`, `history.*`, `recipe.RecipeValidatorTest`, `recipe.RecipeTest`,
  `recipe.share.RecipeShareCodecTest`, `backup.*`, `settings.SettingsSnapshotTest`, `settings.ExperienceModeTest`,
  `session.*`, `ui.prepare.FreeBrewInputTest`, `ui.history.*`, `ui.recipes.RecipeEditFormTest`,
  `ui.recipes.RecipeSharePromptTest` y `ui.session.*`.

Instrumentados: ninguno se ejecuta (§1 del spec). `./gradlew :app:compileDebugAndroidTestKotlin` debe compilar.

Los resultados se comparan con F0: solo suben los totales, por los tests nuevos, y los fallos previos siguen siendo
los mismos.

### 7.2 Comprobaciones

- `./gradlew :app:lintDebug`: sin errores ni avisos nuevos respecto a F0; `MissingTranslation`, `ExtraTranslation` y
  `UnusedResources` a cero en las cadenas nuevas.
- `git diff develop -- app/schemas/dev.josueamaya.pourline.history.HistoryDatabase/8.json` está vacío y existe `9.json`.
- `git diff develop -- app/src/main/kotlin/dev/josueamaya/pourline/brew/BrewSession.kt` está vacío.
- `git diff develop -- protocol/` está vacío.
- Las claves del §3.1 son las mismas en `values` y `values-en`.

### 7.3 Rendimiento

El spec no pide medidas. El motor procesa 10 lecturas por segundo con ventanas de 3 s (30 lecturas) y un búfer de 2 s,
y la gráfica reutiliza el submuestreo de `BrewChart`. No se mide; si el usuario lo pide, una pasada de
`SessionPerformanceTest` con los umbrales de SPEC-005 en una sesión de espresso.

### 7.4 E2E por adb (sin ARTEMIS, emulador libre, báscula simulada)

**Antes de empezar:** `adb devices -l` y elegir el emulador libre (si hay más de uno o es el del usuario, preguntar).
`adb -s <serie> shell input keyevent KEYCODE_WAKEUP` y `adb -s <serie> shell svc power stayon true`. Si el emulador ya
tiene una instalación de depuración anterior a este spec (base de la versión 8), se instala encima sin borrar datos
(`ANDROID_SERIAL=<serie> ./gradlew :app:installDebug`) para que corra la migración; si no, instalación limpia, y la
migración queda cubierta solo por D4 (P2). Localizar con `uiautomator dump` (R9), tocar con `input tap` y capturar con
`screencap`. Al final, `svc power stayon false`.

| Paso | Recorrido | Comprobaciones |
|---|---|---|
| 0 | Solo con una instalación anterior: abrir Historial y Recetas tras actualizar | Las preparaciones y recetas siguen; una receta con método Espresso y tramos, si la había, aparece (P1). Sin crash. |
| 1 | Recetas → nueva → método Espresso → 18 g, 36 g, 25–30 s → guardar; abrirla otra vez; probar 31 g de dosis | Se guarda y se reabre igual; con 31 g, el error de la dosis. Sin acción de compartir. Cambiar a V60: el diálogo de formato. |
| 2 | Preparar → conectar la simulada → elegir la receta → Empezar → Tarar | Panel `espresso_ready` con Iniciar y el texto de ayuda. |
| 3 | En Experto, ⋯ → simular un vertido estable, sin pulsar Iniciar | El vertido simulado (bloom de 9 s a 5 g/s y pausa de 20 s, `SimulatedPour`) hace de shot: empieza con las primeras gotas, la gráfica muestra la línea de 36 g, la franja de 25–30 s y la marca en 0; al pasar de 34 g el aviso suena una vez; en la pausa, fin con «Flow stopped» unos 3 s después de que el peso se quede quieto. Captura. |
| 4 | Empezar → Tarar → Iniciar → esperar 60 s | Vuelve a Preparar con el aviso de cancelación; el historial no tiene un shot nuevo. |
| 5a | Ajustes → «Sin báscula» → Preparar, sin receta → abrir el selector de receta (pestañas Recetas y, en Experto, Preparaciones) → ir a la pestaña Recetas | En Preparar no aparece el selector «Filtrado / Espresso» y la entrada es la de filtrado; en el selector no está la receta de espresso del paso 1 ni el shot del paso 3; en la pestaña Recetas, la receta de espresso sí está y se abre. |
| 5b | Ajustes → «Con báscula» → menú de la tarjeta → Desconectar → Preparar, sin receta → Espresso → «Empezar» → elegir la simulada en la hoja → «Empezar» → Tarar → en Experto, ⋯ → simular un vertido estable → esperar al fin → Listo | Con la báscula desconectada no hay «Empezar sin báscula»; el primer «Empezar» abre la hoja de conexión (no abre la sesión); tras conectar, el segundo abre «Pon la taza y tara». Queda un segundo shot con báscula en el historial, que usa el paso 7. Con Filtrado y la báscula desconectada, «Empezar» sigue deshabilitado con su ayuda y «Empezar sin báscula» sigue ahí. |
| 6 | Historial → el shot del paso 3 | Detalle con la gráfica, la línea, la franja y la marca, dosis, rendimiento, ratio, tiempo, primeras gotas y «En rango / Corto / Largo». Sin «Guardar como receta». Captura. |
| 7 | Comparar desde el shot del paso 3, y después desde un filtrado | Desde el espresso solo aparecen espressos con báscula; desde el filtrado, ningún espresso. |
| 8 | Ajustes → Básico, repetir 2 y 6 | Solo dosis, rendimiento, ratio y tiempo; sin gráfica, primeras gotas, preinfusión ni resultado. Captura. |
| 9 | Ajustes → aviso a 0 g y a 5 g | El valor cambia en pasos de 0,5 y se conserva al volver. |
| 10 | Todo el recorrido | `adb -s <serie> logcat -b crash -d` vacío. |

Las capturas, en claro y en oscuro, van fuera del repo (`adb pull` a una carpeta del usuario). Se revisa a ojo que los
textos no se corten a 360 dp ni con la escala de letra a 1,3.

### 7.5 Prueba con la DOT real (la hace el usuario; no bloquea el "terminado")

Con el teléfono del usuario, la precisión de la DOT en alta y `adb logcat -s BleScale ScaleSessionManager` abierto:

1. Cinco shots con receta (18 g → 36 g, 25–30 s): tres pulsando Iniciar al activar la bomba y dos sin pulsarlo.
   Anotar `firstDropMs` y si las primeras gotas se marcan al verlas caer.
2. En cada shot: el rendimiento guardado frente a la taza pesada después (sin moverla, criterio ±0,5 g), y cuántos
   segundos pasan desde que deja de caer café hasta el fin (criterio ≤ 3 s).
3. Un shot con el aviso a 2 g: que suene una vez y a tiempo para parar la bomba.
4. Retirar la taza antes del fin: «Taza retirada», interrumpido y el peso anterior.
5. Golpear la taza antes de iniciar: no empieza solo.
6. Iniciar sin poner café: a los 60 s vuelve a Preparar sin guardar.
7. Anotar los casos que fallen con sus tiempos y pesos para recalibrar `EspressoConfig` (R1 a R3), y llevar lo
   aprendido al spec y a `docs/PROTOCOL.md` si afecta al flujo de `0x01`.

## 8. Seguimiento fuera de este plan

- **Spec:** las recetas de espresso antiguas (P1), el test JVM de la migración (P2), el rendimiento vacío como `0`
  (D8), la regla del rendimiento con taza retirada (D16), el QR antiguo que ahora se rechaza (D33) y las decisiones P3,
  P4, P5 y P7 ya están en la revisión 1 del spec (2026-12-04). Tras la prueba con la DOT, la calibración de
  `EspressoConfig` se anota en el spec.
- **Calibración:** los valores de `EspressoConfig` tras la prueba con la DOT (§7.5), en un commit aparte.
- **Perfiles con pausa** (R4), **compartir el shot como imagen**, **recetas de espresso en el catálogo y por QR**, el
  **modo espresso nativo** (`0x08` modo 3) y **simular un shot** siguen fuera de alcance (§1 del spec).
- **Comparación:** en dos espressos, la enmienda 1 (E5, D56) cambia el agua por el rendimiento y quita la estabilidad
  y los vertidos. Sigue fuera mostrar las primeras gotas en la tabla.
- **README:** una línea de "Modo espresso" en "Qué hace", si el usuario lo quiere.

## 9. Registro de la implementación (2026-12-04)

F1 a F13 hechas en `feat/espresso`, una fase por commit. Línea base de F0: `lintDebug` con 20 avisos (los mismos al
final de cada fase). F14: los tests JVM de los paquetes `brew`, `history`, `recipe`, `backup`, `settings`, `session`,
`ui.prepare`, `ui.history`, `ui.recipes` y `ui.session` (1087 tests, 0 fallos), `compileDebugAndroidTestKotlin` y
`lintDebug` en verde. `8.json`, `BrewSession.kt` y `protocol/` no cambian respecto a `develop`; existe `9.json`.

Desviaciones menores respecto al plan (ninguna cambia el comportamiento acordado):

- **`ScaleUiState.cancelledShot`** guarda el instante de la cancelación (`clock()`) y no el t0 del shot: el estado
  `CANCELLED` publica `t0 = null`. Solo sirve de identificador para que la pantalla actúe una vez.
- **`espresso_seconds_value`** no se añadió: `formatFirstDrops` devuelve «N s» directamente y la cadena no se usaría.
- **Dosis de una receta de espresso en Preparar** reutiliza `prepare_espresso_range_error`; `recipe_error_espresso_dose`
  se usa solo en el editor de recetas (`FieldError.ESPRESSO_DOSE_INVALID`).
- **`brew_facts_shot_result`** se añadió en F10 (el resumen), no en F11; en F11 se reutiliza. En lugar de
  `brew_facts_yield`, `brew_facts_first_drops` y `brew_facts_preinfusion` se reutilizan `espresso_yield`,
  `espresso_first_drops` y `espresso_preinfusion` (mismo texto).
- **Cantidades planeadas de un espresso sin báscula**: las construye el gestor (`PlannedAmounts(dosis, rendimiento ?: 0)`)
  en lugar de cambiar `plannedAmounts`.
- **El resumen de una receta de espresso** vive en `RecipeRow` (compartido por el selector y la lista de recetas), no
  en `TargetPicker`.
- **Comparación**: `BrewCompareScreen` decide `espresso = A y B son espressos` y lo pasa a `CompareChart`, en lugar de
  `BrewCompareViewModel`.
- **`EspressoFactsCard`** recibe además el café y `onOpenCoffee` (para la fila del café, como `BrewFactsCard`); el código
  común de las dos tarjetas se extrajo a `FactsHeader` y `FactsFooter`.
- **Edición de un shot**: el rendimiento vacío de un espresso sin báscula usa `brew_edit_yield` («Rendimiento (g)») y
  el mismo error que el agua; la preinfusión solo se muestra en Experto.
- **Editor de recetas**: las heredadas (D32) se abren con `legacyEspresso = true` y el formulario inicial sin esa marca,
  de modo que quedan "modificadas" sin escribir nada; `PendingMethod` envuelve el método pendiente porque `null`
  ("Sin método") es un valor válido.
- **Ajustes**: el `AntStepper` (vertical) lleva dos cadenas más para accesibilidad, `settings_espresso_alert_increase`
  y `settings_espresso_alert_decrease`.
- **androidTest**: solo compilan. Se corrigieron `comparableCount(espresso = false)` en `BrewDaoTest` y
  `HistoryMigrationTest`, y `TargetPickerTest` (`RecipeListItem` ganó tres campos antes de `stageCount`).

Pendiente: el E2E por adb de §7.4 (ver el informe final), la prueba con la DOT real de §7.5 y, si SPEC-014 se fusiona
antes, la renumeración de la migración de §1.4.

## 10. Enmienda 1: espresso solo con báscula (2026-12-04)

Recoge la revisión 2 del spec y las tres decisiones del usuario del 2026-12-04, tomadas tras implementar F1 a F13:

1. Con el ajuste «Sin báscula», Preparar oculta el selector «Filtrado / Espresso» y no ofrece recetas de espresso. En
   Recetas siguen visibles y editables.
2. Con «Con báscula» y la báscula sin conectar, un espresso no ofrece «Empezar sin báscula», y «Empezar» abre la hoja
   de conexión, la misma que abre hoy la tarjeta con «Conecta tu báscula».
3. Se quita la variante sin báscula ya implementada, con sus tests y sus cadenas. Nunca se guardó ningún shot sin
   báscula, así que no hay datos que migrar ni copias que adaptar.

Añade una fase aparte (E5 y E6) con los defectos de la prueba E2E en el móvil, aunque no vienen de la revisión 2.

Punto de partida: `feat/espresso` en `8915bf1` (F1 a F13 y la variante de depuración fusionada). Las rutas y la orden
`T=dev.josueamaya.pourline` son las del §3. Las reglas no cambian:

- solo tests JVM, filtrados por clase;
- se compila solo `:app`;
- `:app:lintDebug` hace de control (20 avisos de base, §9);
- adb directo para el E2E, sin ARTEMIS;
- un commit por fase, autorizado por el usuario al aprobar la enmienda (2026-12-04).

### 10.1 Qué se quita

La variante sin báscula vive en estos commits y archivos. F5 y F7 son los últimos commits que tocan sus archivos, y
ninguna fase posterior los cambió.

| Fase | Commit | Pieza | Destino |
|---|---|---|---|
| F5 | `f504f52` | `brew/TimedSession.kt`: `TimedSession(config, espressoConfig)`, `arm(amounts, espresso)`, `firstDrop(nowMs)`, `firstDropMs`, el tope por modo y `FinishedBrew(…, firstDropMs)`; `PlannedAmounts.ratio` con `waterG > 0` | Vuelve a `develop` (E3) |
| F5 | `f504f52` | `TimedSessionTest`: 6 casos de espresso. `BrewPlanTest`: `planned amounts without yield have no ratio` | Se borran (E3) |
| F7 | `d91a9fa` | `session/ScaleSessionManager.kt`: `TimedSession(espressoConfig = …)`, `espressoSession`, `ScalelessFrozen.espresso`, `scalelessShotPhase()`, las ramas sin báscula de `targetWaterG` y de `EspressoUi` en `publish()`, `save()` con `scalelessFrozen.espresso`, el objetivo y las cantidades de espresso en `startScalelessSession`, el Iniciar sin cuenta (`startScalelessNow`) y `markFirstDrops()` | Vuelve a F6 (E3) |
| F7 | `d91a9fa` | `ScaleSessionManagerEspressoTest`: los 5 casos de «Sin báscula (F7)» | Se borran (E3) |
| F8 | `23bcc20` | `canStartScaleless(…, espresso, yieldText, timeMinText, timeMaxText)` y su llamada en `PrepareScreen` | Vuelve a la firma de `develop` (E1) |
| F8 | `23bcc20` | `FreeBrewInputTest`: `scaleless espresso can start with a valid free input` y `…cannot start with an invalid free input` | Se borran (E1) |
| F9 | `43a06bf` | `EspressoScalelessReadyPanel`, `EspressoScalelessActivePanel`, `rangeText` y los tags `espresso_mark_first_drops` y `espresso_plan_range` de ese panel; las dos ramas `ui.scaleless` de `EspressoPanel` (`SessionScreen`) | Se borran (E2) |
| F9 | `43a06bf` | `SessionToursTest`: la línea `armed(scaleless = true)` de `no session tour in an espresso session` | Se borra la línea (E2) |
| F10 | `9bac3c1` | `EspressoSummary`: la rama `scaleless` (`summary_scaleless`, los valores de `record`, `summary_yield_input`, `espresso_yield_prompt`), `onSave(preinfusionS, yieldG)`; `espressoYieldText`; `BrewRepository.updateEspressoSummary` y `BrewDao.applyEspressoSummary` | Se borran o se reducen a la preinfusión (E2) |
| F10 | `9bac3c1` | `SessionFormatTest`: `an empty espresso yield is shown as a dash` | Se borra (E2) |
| F11 | `fe601cc` | `BrewEditForm`: rendimiento vacío válido (`waterInvalid`, `amounts()` con `0.0`, `from()` con `waterG > 0`); `BrewEditScreen`: la etiqueta `brew_edit_yield`; «—» en `HistoryRow` y en `EspressoFactsCard` | Vuelve a `develop` o se quita (E4) |
| F11 | `fe601cc` | `BrewEditFormTest`: `a scaleless espresso accepts an empty yield` | Se borra (E4) |

**Se queda**, porque sirve al espresso con báscula o a las reglas de SPEC-007:

- `BrewPlan.espresso`, `FreeKind`, `EspressoFreeInput`, `parseEspressoDose`, `parseEspressoYield`, `parseShotSeconds`,
  `checkEspressoFree` e `isShotRangeValid`, que usa la entrada libre con báscula.
- `FinishedBrew.firstDropMs`, que rellena `EspressoSession`.
- `ExpertFeature.ESPRESSO_FIRST_DROP`, que sigue en la sesión, el resumen y el detalle. Su KDoc pierde «y el botón sin
  báscula» (E2).
- La rama `entity.scaleless` de `EspressoBody` (detalle), para una preparación de SPEC-007 cuyo método se cambia a mano
  a Espresso (spec §4).
- La regla de exclusión de las preparaciones sin báscula en otras piezas: `comparableCandidates`,
  `comparableCount(espresso)`, `TargetPickerViewModel.brews` y «Guardar como receta».
- El rendimiento `takeIf { it > 0 }` de `resolveEspressoBrew`, que es inocuo.
- El «—» de `YieldValue` (Preparar) y `amountText` (paneles): es el del rendimiento objetivo opcional con báscula, no el
  de un shot guardado.
- La migración, la copia de seguridad y `FORMAT_VERSION`.

### 10.2 Decisiones (D45 a D58)

| ID | Tema | Decisión | Motivo |
|---|---|---|---|
| D45 | Orden | Primero se cierran las entradas (E1, Preparar), luego se borra la interfaz que queda sin uso (E2), después el gestor y el cronómetro (E3) y al final el historial (E4). Los defectos del móvil van aparte (E5 y E6). | Así cada fase compila. E2 quita las llamadas a `markFirstDrops` y `scalelessStartTimer` desde los paneles de espresso antes de que E3 borre `markFirstDrops`. |
| D46 | Entrada libre sin báscula (spec §3.4 y §3.8) | En `ui/prepare/FreeBrewInput.kt`: `internal fun effectiveFreeKind(kind: FreeKind, useScale: Boolean): FreeKind` devuelve `FILTER` sin báscula. `PrepareViewModel` lo aplica al `plan` (su `combine` gana `scaleMode.useScale`) y a `PrepareUiState.freeKind`, y también en el valor inicial de `stateIn`. `DoseCard` muestra `AntSegmented` (`prepare_kind`) solo con `ui.useScale`. `freeKind` y `espressoFree` siguen en memoria (P4). | Sin báscula, el plan nunca lleva `espresso` y la pantalla nunca enseña los campos del espresso. Conservar la elección en memoria no cuesta nada, y al volver a «Con báscula» la entrada sigue como estaba. |
| D47 | Selector de referencia sin báscula (spec §3.4) | `internal fun pickableRecipes(recipes: List<RecipeListItem>, useScale: Boolean): List<RecipeListItem>` y `internal fun pickableBrews(brews: List<BrewListItem>, useScale: Boolean): List<BrewListItem>`, en `FreeBrewInput.kt`. Sin báscula quitan `method == BrewMethod.ESPRESSO`, lo que incluye las recetas heredadas con tramos (D32). `PrepareScreen` filtra lo que pasa a `TargetPicker`. El catálogo no cambia, porque no tiene espressos (spec §1). | `TargetPickerViewModel` vive en la entrada de Scale y no sabe del ajuste; filtrar en la pantalla no cambia su constructor ni `Navigation`. La lista de Recetas usa otro ViewModel y no se toca. |
| D48 | Botones de empezar (spec §3.4) | `internal enum class StartAction { SCALE, CONNECT, SCALELESS, BLOCKED }`, `internal data class StartButtons(val main: StartAction, val scalelessLink: Boolean)` y `internal fun startButtons(useScale: Boolean, ready: Boolean, espresso: Boolean): StartButtons`, en `FreeBrewInput.kt`. Sin báscula: filtrado → `SCALELESS`, espresso → `BLOCKED` (D50). Con báscula y `ready`: `SCALE`. Con báscula, sin `ready`: espresso → `CONNECT`, filtrado → `BLOCKED` (como hoy). `scalelessLink` es `useScale && !espresso`. `PrepareScreen` llama con `ui.useScale`, `ui.canStart` y `ui.isEspresso`. La validez de lo escrito (`espressoInputOk`, `canStartScaleless`) sigue aparte y se suma a `enabled`. | Una sola tabla, probada en la JVM, en lugar de condiciones repartidas en la pantalla. |
| D49 | «Empezar» pide conectar (spec §3.4) | `internal enum class ConnectRequest { GRANT_PERMISSIONS, ENABLE_BLUETOOTH, OPEN_SHEET }` e `internal fun connectRequest(card: ScaleCardState): ConnectRequest?`, en `ui/prepare/ScaleCardState.kt`. `NoPermission` → `GRANT_PERMISSIONS`; `BluetoothOff` → `ENABLE_BLUETOOTH`; `NoScale`, `Failed` y `Disconnected` → `OPEN_SHEET`; `Connecting` y `Connected` → `null`. Con `CONNECT`, «Empezar» (`prepare_start`) está habilitado si `connectRequest(ui.card) != null`, sin mirar la validez de lo escrito, y su clic llama a `actions.onGrantPermissions()`, a `actions.onEnableBluetooth()` o pone `sheetOpen = true`. No arranca la sesión al conectar: hay que pulsar «Empezar» otra vez. La ayuda `prepare_start_disabled` sigue debajo mientras no haya `Ready`. | La hoja es la que pide el usuario. Sin permisos o sin Bluetooth, la hoja no puede buscar y mostraría un error, así que antes se pide lo mismo que pide la tarjeta (P9). Arrancar solo al conectar sorprendería, porque el usuario quizá aún no ha puesto la taza. |
| D50 | Referencia de espresso ya elegida con «Sin báscula» (spec §4 y §6) | Decisión (P8, aprobada el 2026-12-04): Preparar la muestra como hoy (dosis, rendimiento y ratio). «Empezar» (`prepare_start_scaleless`) queda deshabilitado (`BLOCKED`), con el aviso `prepare_espresso_needs_scale` debajo (tag `prepare_start_hint`). La «×» de la fila de receta la quita, como siempre. | La referencia se guarda en `TargetSettings`. Quitarla sola al cambiar el ajuste perdería la elección al volver a «Con báscula», y obligaría a un efecto en el ViewModel que vigile dos flujos. |
| D51 | Guarda del gestor (spec §3.1 y §3.4) | Al principio de `startScalelessSession(plan)`, tras la guarda de `Active` y antes de tocar nada: `val goal = if (state.target != null) state.target.espresso else plan.espresso`; si `goal != null`, `return` sin error ni aviso. Es la regla de `startSession` (D22): la referencia manda sobre la entrada libre. | Es la segunda barrera, por si algo llama al gestor sin pasar por Preparar (`restartPrep` reabre con el mismo plan). Con la regla de D22, una receta de filtrado elegida con la entrada libre en Espresso sigue abriendo un filtrado sin báscula. |
| D52 | Deshacer F7 y F5 | `git revert --no-commit d91a9fa f504f52`, en ese orden, más la guarda de D51 y sus tests, en un solo commit. Tras el revert, `TimedSession.kt`, `TimedSessionTest.kt` y `BrewPlanTest.kt` quedan iguales que en `develop`. `PlannedAmounts.ratio` vuelve a `doseG?.takeIf { it > 0 }?.let { waterG / it }`. | Ninguna fase posterior tocó esos cinco archivos, así que el revert es limpio y deja el gestor exactamente como en F6. El `ratio` de antes es equivalente para un filtrado, que nunca tiene `waterG = 0` (D8). |
| D53 | Resumen: solo la preinfusión | `EspressoSummary` pierde la rama `scaleless` y el parámetro `record`, que solo la usaba. Toma la dosis de `shot.doseG` y el rendimiento y el ratio de `summary`. `editable = showPreinfusion`; `onSave: (preinfusionS: Int) -> Unit`, habilitado con `saved is SavedBrew.Saved && preinfusionS != null && !written`. `BrewRepository.updatePreinfusion(id: Long, preinfusionS: Int)` sustituye a `updateEspressoSummary`. `BrewDao.applyEspressoSummary` se borra y `updatePreinfusion` deja de ser `protected`. `espresso_yield_save` pasa a ser `espresso_preinfusion_save` (mismo texto) y el tag `summary_yield_save` pasa a ser `summary_preinfusion_save`. | El botón ya solo guarda la preinfusión. Un nombre que hable de rendimiento confundiría. Cada pantalla del proyecto tiene su propio «Guardar». |
| D54 | Edición y lista del historial | `BrewEditForm` vuelve a las reglas de `develop` para el agua (`waterInvalid = scaleless && parseBrewWater(water) == null`, `amounts()` y `from()`). `isEspresso` se queda solo para la preinfusión. `BrewEditScreen` usa siempre `brew_edit_water`. `HistoryRow` y `EspressoFactsCard` muestran el rendimiento como un peso más, y el ratio con `finalRatio?.let`. | Ya no hay rendimiento vacío. Una preparación sin báscula es un filtrado de origen, aunque se le cambie el método a mano, y sigue pidiendo su agua. |
| D55 | Editor de recetas: textos de espresso (defectos 1 y 4) | En `ui/recipes/RecipeFormatters.kt`: `@StringRes internal fun recipeTotalsRes(espresso: Boolean, ratio: Boolean, time: Boolean): Int`. En espresso devuelve `recipe_edit_totals_espresso` o `recipe_edit_totals_yield` (sin tiempo, porque `totalDurationMs()` es `null`). Si no, devuelve las cuatro de hoy. `RecipeEditScreen.Totals` la usa para el texto y la descripción. «Generar con el método 4:6» se muestra con `onOpenFourSix != null && !form.isEspresso`. | Causa del defecto 1: `Totals` usa siempre «Agua total…», aunque `RecipeEditForm.totalWaterG()` devuelve el rendimiento en espresso. Causa del defecto 4: el botón solo mira `onOpenFourSix`, que `Navigation` pasa al crear una receta (`key.id == null`), no el método; al reabrirla ya no es nueva y no sale. El 4:6 genera una receta de filtrado. |
| D56 | Comparación de dos espressos (defecto 2) | En `CompareRows.kt`: `CompareMetric.YIELD` (nuevo) e `internal fun bothEspresso(a: BrewRecord, b: BrewRecord): Boolean`, que es la regla de D41, ahora en un solo sitio. `compareRows(a, b)`, con `bothEspresso`, da `TOTAL_TIME`, `YIELD`, `DOSE`, `RATIO`, `AVG_FLOW` y `MAX_FLOW`, sin `STABILITY` ni `POURS`. `BrewCompareScreen` usa `bothEspresso` para los ejes. `labelRes()`: `YIELD` → `espresso_yield`. `formatValue` y `formatDiff` tratan `YIELD` como `TOTAL_WATER`. Las tarjetas de gráfica usan `compare_yield_title` y `compare_yield_description`. Decisión (P10, aprobada el 2026-12-04): la acción de compartir se oculta cuando `bothEspresso`, como en el detalle (D42), y `CompareShareCard` no cambia. | Causa: `compareRows` siempre da `TOTAL_WATER` («Agua total»), `STABILITY` («—» en un espresso) y `POURS` (0), y los títulos de las gráficas son fijos («Agua»). La imagen de comparación saldría con «Agua» y los ejes del filtrado, y compartir un shot como imagen está fuera de alcance (spec §1). |
| D57 | Fila del historial (defecto 3) | En `ui/history/HistoryRow.kt`: `internal fun showsStability(item: BrewListItem): Boolean = item.method != BrewMethod.ESPRESSO`. La etiqueta de estabilidad, y con ella `history_row_no_score`, sale solo si es `true`. La etiqueta del ajuste no cambia, porque `fitScore` es `null` en un espresso. | Causa: `HistoryRow` muestra «Sin puntuación» siempre que `stabilityScore` es `null`, y `EspressoSession` no calcula estabilidad (spec §3.3). |
| D58 | Vertido simulado (defecto 5, solo en depuración) | Opción A: el vertido simulado acaba con la sesión. `SimulatedScaleConnection.stopPour()` (nuevo, `suspend`, `lock.withLock { pour = null }`). El peso se queda y el flujo decae como al acabar un guion. En `ScaleSessionManager`, `private fun stopSimulatedPour()` hace `(connection.value as? SimulatedScaleConnection)?.let { sim -> scope.launch { sim.stopPour() } }`, y se llama en `handle()` cuando hay `Finished` o `Cancelled` y en `discardSession()`, para filtrado y espresso. | Causa: `simulatePour(STABLE)` corre `SimulatedPour` entero: 9 s de bloom, 20 s de pausa y 4 g/s hasta 250 g. El shot termina con `FLOW_STOPPED` a los pocos segundos de entrar en la pausa, y aún quedan unos 16 s de pausa y unos 50 s de vertido (en el móvil se vieron unos 80 s). Si en ese rato se abre otra sesión y se tara, la subida pasa de `firstDropMinG` y el shot armado arranca solo. La opción B (parar al abrir una sesión) deja subir el peso bajo el resumen. La opción C (solo documentarlo) rompe el E2E, porque §7.4 encadena el paso 3 y el 4. La simulada solo existe en las builds de depuración (`da8aa71`). |

### 10.3 Decisiones anteriores que cambian

| Decisión | Cambio |
|---|---|
| D8 | Sin efecto: no hay rendimiento vacío. |
| D24 | El Iniciar sin cuenta es solo el de la sesión con báscula (`startShot()`). |
| D29 | Sin efecto: `TimedSession` vuelve a ser solo de filtrado. |
| D36 | `canStartScaleless` pierde el espresso. «Empezar sin báscula» no se ofrece en espresso (D48). El selector solo sale con báscula (D46). |
| D37 | Sin `EspressoScalelessReadyPanel`, `EspressoScalelessActivePanel` ni `markFirstDrops()`. La fase de `EspressoUi` sale solo de `EspressoSession`. |
| D39 | `ESPRESSO_FIRST_DROP` ya no gobierna ningún botón sin báscula. P5 queda sin efecto. |
| D40 | Sin campo de rendimiento ni `espressoYieldText`. `updateEspressoSummary` pasa a ser `updatePreinfusion` (D53). |
| D41 | La regla «A y B son espressos» pasa a `bothEspresso` (D56). |
| D42 | Se añade: la comparación de dos espressos no se comparte como imagen (D56, P10). |

### 10.4 Fases

Orden: E0 → E1 → … → E7. E2 necesita E1, E3 necesita E2 y E5 va tras E4 (las dos tocan `HistoryRow`). E6 no depende de
ninguna.

| Fase | Contenido | Tamaño |
|---|---|---|
| E0 | Línea base en `8915bf1` | S |
| E1 | Preparar: el espresso solo con báscula | M |
| E2 | Sesión y resumen sin la variante sin báscula | M |
| E3 | Gestor y cronómetro: deshacer F7 y F5, con la guarda | S |
| E4 | Historial sin rendimiento vacío | S |
| E5 | Textos e interfaz de espresso (defectos 1 a 4 del móvil) | M |
| E6 | Báscula simulada: el vertido acaba con la sesión (defecto 5) | S |
| E7 | Verificación | S |

#### E0. Línea base

**Objetivo:** el punto de partida de las clases que se tocan, sin cambiar código.

1. `./gradlew :app:testDebugUnitTest --tests "$T.brew.TimedSessionTest" --tests "$T.session.BrewPlanTest" --tests "$T.session.ScaleSessionManagerEspressoTest" --tests "$T.session.ScaleSessionManagerScalelessTest" --tests "$T.session.ScaleSessionManagerCountdownTest" --tests "$T.ui.prepare.FreeBrewInputTest" --tests "$T.ui.prepare.ScaleCardStateTest" --tests "$T.ui.session.*" --tests "$T.settings.ExperienceModeTest" --tests "$T.ui.history.*" --tests "$T.ui.recipes.RecipeEditFormTest" --tests "$T.sim.SimulatedScaleDeviceTest"`.
2. `./gradlew :app:lintDebug`: los 20 avisos del §9.
3. `git log --oneline 8915bf1..HEAD -- app/src/main/kotlin/dev/josueamaya/pourline/brew/TimedSession.kt app/src/main/kotlin/dev/josueamaya/pourline/session/ScaleSessionManager.kt app/src/test/kotlin/dev/josueamaya/pourline/brew/TimedSessionTest.kt app/src/test/kotlin/dev/josueamaya/pourline/session/BrewPlanTest.kt app/src/test/kotlin/dev/josueamaya/pourline/session/ScaleSessionManagerEspressoTest.kt` vacío (R10).

Sin commit.

#### E1. Preparar: el espresso solo con báscula

**Objetivo:** con «Sin báscula» no se ofrece el espresso; con la báscula sin conectar, un espresso pide conectarla.

**Archivos:**

| Archivo | Cambio |
|---|---|
| `ui/prepare/FreeBrewInput.kt` | `canStartScaleless(hasTarget, doseText, ratioText, recipeDoseText = null)` como en `develop` (`git show develop:app/src/main/kotlin/dev/josueamaya/pourline/ui/prepare/FreeBrewInput.kt`), sin el párrafo del espresso en su KDoc. Nuevas: `effectiveFreeKind` (D46), `pickableRecipes` y `pickableBrews` (D47), y `StartAction`, `StartButtons` y `startButtons` (D48). |
| `ui/prepare/ScaleCardState.kt` | `ConnectRequest` y `connectRequest(card)` (D49). |
| `ui/prepare/PrepareViewModel.kt` | `plan` con `scaleMode.useScale` y `effectiveFreeKind`; `build(…)` y el valor inicial con el tipo efectivo (D46). |
| `ui/prepare/PrepareScreen.kt` | El selector solo con báscula. Los botones según `startButtons` y `connectRequest` (D48 a D50). El enlace `prepare_start_scaleless` solo con `scalelessLink`. La llamada a `canStartScaleless` sin los argumentos del espresso, con `doseText`. `TargetPicker` con `pickableRecipes` y `pickableBrews`. El KDoc de `PrepareScreen` con la regla del espresso. |
| `values/strings.xml`, `values-en/strings.xml` | `prepare_espresso_needs_scale` (§10.5). |

**Tests:**

| Archivo | Casos |
|---|---|
| `test/.../ui/prepare/FreeBrewInputTest.kt` | Se borran `` `scaleless espresso can start with a valid free input` `` y `` `scaleless espresso cannot start with an invalid free input` ``. Nuevos: `` `the start buttons follow the scale mode, the connection and the kind` `` (las seis combinaciones de D48: sin báscula, filtrado → `SCALELESS` y espresso → `BLOCKED`, los dos sin enlace; con báscula y `Ready` → `SCALE`, con enlace solo en filtrado; con báscula sin `Ready`, espresso → `CONNECT` sin enlace y filtrado → `BLOCKED` con enlace). `` `without the scale the free input is always filter` ``. `` `without the scale no espresso recipe or brew is offered` `` (con báscula pasan todas; sin ella se quitan las de `ESPRESSO`, también una heredada con tramos; las de método `null` se quedan). Los de `parseEspresso*`, `checkEspressoFree` y el filtrado no cambian. |
| `test/.../ui/prepare/ScaleCardStateTest.kt` | Nuevo: `connectRequestFollowsTheCard` (los siete estados). |

**Verificación:** `./gradlew :app:compileDebugKotlin` y
`./gradlew :app:testDebugUnitTest --tests "$T.ui.prepare.FreeBrewInputTest" --tests "$T.ui.prepare.ScaleCardStateTest"`.

Commit sugerido: `feat(prepare): offer espresso only with the scale`.

#### E2. Sesión y resumen sin la variante sin báscula

**Objetivo:** borrar los paneles y el rendimiento escrito, que desde E1 no se alcanzan.

**Archivos:**

| Archivo | Cambio |
|---|---|
| `ui/session/EspressoPanels.kt` | Se borran `EspressoScalelessReadyPanel`, `EspressoScalelessActivePanel` y `rangeText`, y los imports que queden sin uso. |
| `ui/session/SessionScreen.kt` | `EspressoPanel` sin las dos ramas `ui.scaleless`. Su KDoc queda «según su fase». La llamada a `EspressoSummary` queda sin `record` y con `onSave = { s -> saved?.let { scope.launch { brews.updatePreinfusion(it.id, s) } } }`. |
| `ui/session/EspressoSummary.kt` | D53. El KDoc sin la frase «Sin báscula, el rendimiento previsto se puede corregir». |
| `ui/session/SessionFormat.kt` | Se borra `espressoYieldText`. |
| `history/BrewRepository.kt`, `history/BrewDao.kt` | `updatePreinfusion` y se borra `applyEspressoSummary` (D53). |
| `settings/ExperienceMode.kt` | El KDoc de `ESPRESSO_FIRST_DROP`. |
| `values/strings.xml`, `values-en/strings.xml` | Se borra `espresso_yield_prompt` y se renombra `espresso_yield_save` (§10.5). |

**Tests:**

| Archivo | Casos |
|---|---|
| `test/.../ui/session/SessionFormatTest.kt` | Se borra `` `an empty espresso yield is shown as a dash` ``. |
| `test/.../ui/session/SessionToursTest.kt` | En `` `no session tour in an espresso session` `` se borra la línea con `armed(scaleless = true)`. |
| `test/.../settings/ExperienceModeTest.kt` | Sin cambios; debe pasar igual. |

La escritura de la preinfusión es una `@Query` sin lógica. Se comprueba en el E2E (E7.5), como en F10.

**Verificación:** `./gradlew :app:compileDebugKotlin` y
`./gradlew :app:testDebugUnitTest --tests "$T.ui.session.*" --tests "$T.settings.ExperienceModeTest"`.

Commit sugerido: `refactor(session): drop the scaleless espresso panels and yield prompt`.

#### E3. Gestor y cronómetro

**Objetivo:** el gestor y `TimedSession` sin espresso, y el gestor rechaza un espresso sin báscula.

**Pasos:**

1. Comprobar E0.3 otra vez y hacer `git revert --no-commit d91a9fa f504f52` (D52).
2. Añadir la guarda de D51 en `startScalelessSession` y una línea en su KDoc.
3. Añadir los tests nuevos.

**Archivos:** los que deshace el revert (§10.1: `brew/TimedSession.kt`, `session/ScaleSessionManager.kt` y sus tres
tests) y la guarda en `session/ScaleSessionManager.kt`.

**Tests:**

| Archivo | Casos |
|---|---|
| `test/.../brew/TimedSessionTest.kt`, `test/.../session/BrewPlanTest.kt` | El revert los deja como en `develop`. |
| `test/.../session/ScaleSessionManagerEspressoTest.kt` | El revert borra los 5 casos de F7. Nuevos: `` `the free espresso input never opens without the scale` `` (`startScalelessSession(freePlan)` deja `hasSession == false` y `scaleless == false`, y no guarda nada). `` `an espresso reference never opens without the scale` `` (con `selectEspressoRecipe()` y un plan de filtrado; y con un espresso del historial como referencia, como en `` `repeating an espresso brew…` ``). `` `a filter recipe opens without the scale even with the free espresso input` `` (`v60Classic()` elegida y `freePlan`: `scaleless == true`, `espresso == null`). |
| `test/.../session/ScaleSessionManagerScalelessTest.kt`, `ScaleSessionManagerCountdownTest.kt` | Sin cambios; deben pasar igual. |

**Verificación:** `./gradlew :app:compileDebugKotlin`,
`./gradlew :app:testDebugUnitTest --tests "$T.brew.TimedSessionTest" --tests "$T.session.BrewPlanTest" --tests "$T.session.ScaleSessionManagerEspressoTest" --tests "$T.session.ScaleSessionManagerScalelessTest" --tests "$T.session.ScaleSessionManagerCountdownTest"`
y `git diff develop -- app/src/main/kotlin/dev/josueamaya/pourline/brew/TimedSession.kt app/src/test/kotlin/dev/josueamaya/pourline/brew/TimedSessionTest.kt app/src/test/kotlin/dev/josueamaya/pourline/session/BrewPlanTest.kt`
vacío.

Commit sugerido: `feat(session): require the scale for espresso shots`.

#### E4. Historial sin rendimiento vacío

**Objetivo:** la edición y la lista del historial sin el caso del rendimiento vacío.

**Archivos:**

| Archivo | Cambio |
|---|---|
| `ui/history/BrewEditForm.kt` | D54. Los KDoc de `isEspresso` («hay preinfusión») y `waterInvalid`. |
| `ui/history/BrewEditScreen.kt` | La etiqueta `brew_edit_water` siempre. |
| `ui/history/HistoryRow.kt` | El texto del agua como en `develop`, sin «—». |
| `ui/history/BrewFactsCard.kt` | `EspressoFactsCard`: el rendimiento con `grams(entity.totalWaterG)`, el ratio con `finalRatio?.let`, y el KDoc sin «—». |
| `values/strings.xml`, `values-en/strings.xml` | Se borra `brew_edit_yield`. |

**Tests:**

| Archivo | Casos |
|---|---|
| `test/.../ui/history/BrewEditFormTest.kt` | Se borra `` `a scaleless espresso accepts an empty yield` ``. `` `a scaleless filter brew still requires water` `` pasa a ser `` `a scaleless brew requires water whatever its method` ``: añade el método `ESPRESSO` con el agua vacía (no vale, `amounts() == null`). `` `preinfusion accepts whole seconds from 0 to 60` `` no cambia. |

**Verificación:** `./gradlew :app:compileDebugKotlin` y
`./gradlew :app:testDebugUnitTest --tests "$T.ui.history.*"`.

Commit sugerido: `refactor(history): drop the empty espresso yield`.

#### E5. Textos e interfaz de espresso

**Objetivo:** los defectos 1 a 4 de la prueba E2E en el móvil.

| # | Defecto | Causa | Arreglo |
|---|---|---|---|
| 1 | El editor, en formato espresso, dice «Agua total 36 g · Ratio 1:2.0» | `RecipeEditScreen.Totals` usa siempre `recipe_edit_totals*` | D55: `recipeTotalsRes` y dos cadenas con «Rendimiento» |
| 2 | La comparación de espressos dice «Agua» | `compareRows` y los títulos de las gráficas son los del filtrado | D56 |
| 3 | Las filas del historial de los espressos muestran «Sin puntuación» | `HistoryRow` muestra `history_row_no_score` sin estabilidad, y un espresso nunca la tiene | D57 |
| 4 | En una receta nueva, tras elegir Espresso, sigue «Generar con el método 4:6» | La condición del botón no mira el método | D55: `onOpenFourSix != null && !form.isEspresso` |

**Archivos:**

| Archivo | Cambio |
|---|---|
| `ui/recipes/RecipeFormatters.kt` | `recipeTotalsRes` (D55). |
| `ui/recipes/RecipeEditScreen.kt` | `Totals` con `recipeTotalsRes`; el botón 4:6 con `!form.isEspresso`; el KDoc de `onOpenFourSix`. |
| `ui/history/CompareRows.kt` | `CompareMetric.YIELD`, `bothEspresso` y las filas de un espresso (D56). |
| `ui/history/BrewCompareScreen.kt` | `bothEspresso` para los ejes, los títulos y la acción de compartir; `labelRes`, `formatValue` y `formatDiff` con `YIELD` (D56). |
| `ui/history/HistoryRow.kt` | `showsStability` (D57). |
| `values/strings.xml`, `values-en/strings.xml` | `recipe_edit_totals_espresso`, `recipe_edit_totals_yield`, `compare_yield_title` y `compare_yield_description` (§10.5). |

**Tests:**

| Archivo | Casos |
|---|---|
| `test/.../ui/recipes/RecipeEditFormTest.kt` | `` `the totals line says yield in an espresso` `` (`recipeTotalsRes` con espresso, con y sin ratio, y las cuatro del filtrado sin cambios). |
| `test/.../ui/history/CompareRowsTest.kt` | `` `two espressos compare yield without stability or pours` ``. `` `an espresso against a filter keeps the filter rows` ``. Los seis de hoy no cambian. |
| `test/.../ui/history/HistoryRowTest.kt` (nuevo) | `` `an espresso row has no stability tag` `` y `` `a filter row keeps it` `` (`BrewListItem` como en `ComparePickFilterTest`). |

El botón 4:6 es una condición de la pantalla sobre `isEspresso`, que ya está probado. Se comprueba en el E2E (§7.4,
paso 1).

**Verificación:** `./gradlew :app:compileDebugKotlin` y
`./gradlew :app:testDebugUnitTest --tests "$T.ui.recipes.RecipeEditFormTest" --tests "$T.ui.history.*"`.

Commit sugerido: `fix: label espresso yield and hide filter-only details`.

#### E6. Báscula simulada: el vertido acaba con la sesión

**Objetivo:** el defecto 5. Tras un shot simulado, el vertido sigue unos 80 s y arranca un shot espurio en la sesión
siguiente.

**Archivos:**

| Archivo | Cambio |
|---|---|
| `sim/SimulatedScaleConnection.kt` | `stopPour()` (D58). |
| `session/ScaleSessionManager.kt` | `stopSimulatedPour()` y sus dos llamadas (D58). |

**Tests:**

| Archivo | Casos |
|---|---|
| `test/.../sim/SimulatedScaleDeviceTest.kt` | `` `stopping the pour keeps the weight` ``: conectar, `simulatePour(PourProfile.STABLE)`, esperar a más de 1 g con un colector propio de `ScaleMessage.Weight`, `stopPour()`, y el peso leído 500 ms después es el mismo (±0,05 g). Un `simulatePour` posterior vuelve a verter. |
| `test/.../session/ScaleSessionManagerEspressoTest.kt` | Sin cambios; debe pasar igual. |

La llamada del gestor no se puede probar en la JVM: `SimulatedScaleConnection` corre en `Dispatchers.Default` y los
tests del gestor usan una conexión falsa. Se comprueba en el E2E (§7.4, pasos 3 y 4 seguidos).

**Verificación:** `./gradlew :app:compileDebugKotlin` y
`./gradlew :app:testDebugUnitTest --tests "$T.sim.SimulatedScaleDeviceTest" --tests "$T.session.ScaleSessionManagerEspressoTest"`.

Commit sugerido: `fix(sim): stop the simulated pour when the session ends`.

#### E7. Verificación

1. Todos los tests de E0 en una sola orden (`ui.history.*` ya incluye `HistoryRowTest`). Se comparan con E0: solo
   cambian los casos que borran o añaden E1 a E6.
2. `./gradlew :app:compileDebugAndroidTestKotlin`.
3. `./gradlew :app:lintDebug`: los 20 avisos de base, sin nuevos; `UnusedResources`, `MissingTranslation` y
   `ExtraTranslation` a cero en las cadenas del §10.5.
4. `git grep -nE "markFirstDrops|EspressoScaleless|espressoYieldText|applyEspressoSummary|updateEspressoSummary|espresso_yield_prompt|espresso_yield_save|summary_yield_input|summary_yield_save|brew_edit_yield|espresso_mark_first_drops|firstDrop\(" -- app/src`
   vacío.
5. E2E por adb del §7.4, con los pasos 5a y 5b nuevos, y además:
   - el paso 1 sin el botón 4:6 tras elegir Espresso y con «Rendimiento 36 g · Ratio 1:2.0»;
   - los pasos 3 y 4 seguidos, sin un shot espurio en el 4;
   - en el resumen del paso 3, en Experto, 8 s de preinfusión → Guardar, y el detalle del paso 6 la muestra;
   - el paso 6 con la fila del historial sin «Sin puntuación»;
   - el paso 7 con «Rendimiento» en la tabla y en la gráfica, sin estabilidad, sin vertidos y sin compartir.
6. Anotar en un «Registro de la enmienda» al final de este §10 las cifras y las desviaciones. Pasar el estado del spec
   a lo que corresponda.

Commit sugerido: `docs(spec): record the espresso scale-only amendment`.

### 10.5 Cadenas (`values` / `values-en`)

| Clave | Cambio | Español | Inglés |
|---|---|---|---|
| `espresso_yield_prompt` | Se borra (E2) | | |
| `espresso_yield_save` → `espresso_preinfusion_save` | Se renombra (E2) | Guardar | Save |
| `brew_edit_yield` | Se borra (E4) | | |
| `prepare_espresso_needs_scale` | Nueva (E1) | El espresso necesita la báscula. Elige otra receta o cambia a «Con báscula» en Ajustes. | Espresso needs the scale. Choose another recipe or switch to “With scale” in Settings. |
| `recipe_edit_totals_espresso` | Nueva (E5) | Rendimiento %1$s g · Ratio 1:%2$s | Yield %1$s g · Ratio 1:%2$s |
| `recipe_edit_totals_yield` | Nueva (E5) | Rendimiento %1$s g | Yield %1$s g |
| `compare_yield_title` | Nueva (E5) | Rendimiento | Yield |
| `compare_yield_description` | Nueva (E5) | Rendimiento de los shots A y B, en %1$s | Yield of shots A and B, in %1$s |

P8 se resolvió conservando la referencia, así que `prepare_espresso_needs_scale` hace falta.

### 10.6 Trazabilidad

| Criterio (spec §5, revisión 2) o defecto | Fase | Prueba |
|---|---|---|
| Con «Sin báscula», Preparar no ofrece el espresso | E1 | `FreeBrewInputTest` (`effectiveFreeKind`, `pickableRecipes`, `pickableBrews`, `startButtons`); E2E §7.4 paso 5a |
| Con la báscula sin conectar, sin «Empezar sin báscula» y «Empezar» abre la hoja; el gestor no abre un espresso sin báscula | E1, E3 | `FreeBrewInputTest.startButtons`, `ScaleCardStateTest.connectRequestFollowsTheCard`, los tres tests nuevos de `ScaleSessionManagerEspressoTest`; E2E §7.4 paso 5b |
| Desde Preparar se inicia un espresso con receta y con la entrada libre (sigue) | E1, E3 | Los tests de F6 de `ScaleSessionManagerEspressoTest` sin cambios; E2E §7.4 pasos 2 y 5b |
| En Básico solo dosis, rendimiento, ratio y tiempo (sigue) | E2 | `ExperienceModeTest`; E2E §7.4 paso 8 |
| Solo los tests del spec y lint limpio | Todas | Cada fase filtra por clase; E7 |
| Defectos 1 y 4 (editor de recetas) | E5 | `RecipeEditFormTest`; E2E §7.4 paso 1 |
| Defecto 2 (comparación) | E5 | `CompareRowsTest`; E2E §7.4 paso 7 |
| Defecto 3 (fila del historial) | E5 | `HistoryRowTest`; E2E §7.4 paso 6 |
| Defecto 5 (vertido simulado) | E6 | `SimulatedScaleDeviceTest`; E2E §7.4 pasos 3 y 4 seguidos |

### 10.7 Riesgos

| ID | Riesgo | Mitigación |
|---|---|---|
| R10 | El revert de E3 choca si algo tocó esos archivos después de `8915bf1`. | E0.3 y E3.1 lo comprueban. Si choca, se quitan a mano las piezas de §10.1 y se exige `git diff develop` vacío en `TimedSession.kt` y sus dos tests. |
| R11 | Una referencia de espresso guardada en `TargetSettings` sigue elegida al pasar a «Sin báscula». | D50: «Empezar» deshabilitado con el aviso, sin tocar la referencia; la guarda de D51 por debajo. P8 (aprobada) lo confirma. |
| R12 | El paso `prepare.start_scaleless` del recorrido de Preparar no tiene ancla con un espresso y báscula. | `pendingSteps` salta los pasos sin ancla y lo enseña otra vez después; no hay que cambiar `Tours`. |
| R13 | Conflictos al fusionar con SPEC-014: `feat/beverage-yield` (`7afaea0`) también toca `BrewEditForm`, `BrewEditScreen`, `BrewEditViewModel`, `BrewFactsCard` y las cadenas. | E4 acerca `BrewEditForm` a `develop` y reduce el choque. Quien se fusione segundo lo resuelve, como en el §1.4. |
| R14 | Parar el vertido simulado al acabar la sesión cambia también la simulación de un filtrado. | Solo en depuración. Un filtrado no termina mientras el guion vierte, salvo con Terminar o el tope, y ahí también conviene pararlo. |
| R15 | Ocultar compartir en la comparación de dos espressos quita algo que funcionaba, aunque con «Agua» y los ejes del filtrado. | Es la decisión de P10 (aprobada el 2026-12-04). La alternativa descartada era adaptar `CompareShareCard` (`YIELD` en `SHARED_METRICS` y los ejes del espresso). |

### 10.8 Preguntas para el usuario

Las tres resueltas por el usuario el 2026-12-04, con la propuesta del plan:

| Pregunta | Decisión | Dónde queda |
|---|---|---|
| P8. Con «Sin báscula» y una receta de espresso (o un espresso del historial) elegida antes de cambiar el ajuste | Resuelta: se conserva. «Empezar» queda deshabilitado con «El espresso necesita la báscula…», y la «×» la quita. La alternativa descartada era quitarla de la selección al cambiar el ajuste. | Spec §4 y §6; D50 |
| P9. «Empezar» con la báscula sin conectar | Resuelta: solo en espresso; el filtrado queda como hoy. Sin permisos o con el Bluetooth apagado, pide eso antes (como la tarjeta), y mientras conecta queda deshabilitado. La alternativa descartada era abrir siempre la hoja. | Spec §3.4; D49 |
| P10. Compartir la comparación de dos espressos | Resuelta: se oculta, como en el detalle de un shot. La alternativa descartada era adaptar la imagen de comparación al rendimiento y a los ejes del espresso. | D56, R15 |

### 10.9 Registro de la enmienda (2026-12-04)

E0 a E6 hechas en `feat/espresso`, una fase por commit (`9f14e3c`, `84a6e74`, `e47aa4c`, `eb9c458`, `fcc46fb`, `bbd688d`), tras el commit de los documentos (`e4f8ec0`).

**Cifras.**

- Tests JVM de las clases que tocan las fases (los de E0, en una sola orden): 263 en la línea base y 260 al final, con 0 fallos. Salen 12 casos (6 de `TimedSessionTest`, 1 de `BrewPlanTest`, 5 de F7, 2 de `FreeBrewInputTest`, 1 de `SessionFormatTest` y 1 de `BrewEditFormTest`) y entran 15 (3 de E1, 3 de E3, 1 de `RecipeEditFormTest`, 2 de `CompareRowsTest`, 2 de `HistoryRowTest`, 1 de `ScaleCardStateTest`, 1 de `SimulatedScaleDeviceTest` y el renombrado de `BrewEditFormTest`, que no cuenta).
- `compileDebugAndroidTestKotlin`: compila en cada fase.
- `lintDebug`: 20 avisos en cada fase, los de la línea base.
- `git diff develop` vacío en `TimedSession.kt`, `TimedSessionTest.kt`, `BrewPlanTest.kt`, `BrewSession.kt`, `protocol/` y `8.json`. El `git grep` de los símbolos borrados queda vacío.

**E2E por adb** en el Xiaomi (`dev.josueamaya.pourline.debug`, báscula simulada, mismas capturas en `Downloads/pourline-espresso-e2e/enm1-*`). Todo OK:

| Paso | Resultado |
|---|---|
| 1 | La receta de espresso se reabre con «Rendimiento 36 g · Ratio 1:2.0». En una receta nueva, tras elegir Espresso, ya no sale «Generar con el método 4:6». |
| 2 | Preparar → Empezar → «Pon la taza y tara» → Tarar → panel con Iniciar y el texto de ayuda. |
| 3 | Vertido simulado sin pulsar Iniciar: línea de 36 g, franja de 25–30 s, marca en 0 s, fin por «Dejó de caer café», 45,0 g en 9 s («Corto»). Preinfusión de 8 s → Guardar (queda deshabilitado) y el detalle del historial la muestra. |
| 4 | Justo después del 3, sin shot espurio: la sesión queda armada a 0,0 g. Iniciar sin gotas: a los 60 s vuelve a Preparar con «No cayeron gotas en 60 s…» y el historial no tiene shot nuevo. |
| 5a | Con «Sin báscula» y la receta de espresso elegida: «Empezar» deshabilitado con «El espresso necesita la báscula…» (P8). Al quitar la receta no hay selector «Filtrado / Espresso». El selector no ofrece la receta de espresso ni espressos del historial. En la pestaña Recetas, la receta sí está y se abre. |
| 5b | Con la báscula desconectada: espresso sin «Empezar sin báscula» y «Empezar» abre la hoja de conexión (con receta y con entrada libre); tras conectar la simulada, «Empezar» abre «Pon la taza y tara». Filtrado: «Empezar» deshabilitado, con su ayuda y «Empezar sin báscula». Queda un shot de entrada libre con báscula. |
| 6 | Detalle con gráfica, línea, franja, marca, dosis, rendimiento, ratio, tiempo, primeras gotas, preinfusión y «Corto». Sin «Guardar como receta». Las filas de espresso no muestran «Sin puntuación». |
| 7 | Desde el espresso, solo aparecen espressos con báscula; la tabla y la gráfica dicen «Rendimiento», sin estabilidad ni vertidos, y no hay compartir. Desde el filtrado, ningún espresso. |
| 8 | En Básico, la sesión, el resumen y el detalle solo tienen dosis, rendimiento, ratio y tiempo. |
| 9 | El aviso baja a 0 g y sube a 5 g en pasos de 0,5 y se conserva al volver; queda a 2 g. |
| 10 | `logcat -b crash -d` vacío. |

**Desviaciones.**

- `CompareRowsTest.rows come in the displayed order` compara con `CompareMetric.entries - YIELD`, porque `YIELD` solo sale al comparar dos espressos (E5).
- `SimulatedScaleDeviceTest.stopping the pour keeps the weight` usa una tolerancia de ±0,15 g y no ±0,05: la simulada suma ±0,05 g de ruido y redondea a 0,1 g (E6).
- `BrewDao.updatePreinfusion` pasa a ser público (D53).
- E2E 5b: al volver a «Con báscula», la simulada ya estaba desconectada, así que no se usó el menú de la tarjeta. E2E 3: el vertido simulado supera el objetivo (45 g), así que el aviso sonoro del objetivo no se comprueba por adb.

Pendiente: la prueba con la DOT real (§7.5), el code-review y la renumeración de la migración si SPEC-014 se fusiona antes (§1.4).
