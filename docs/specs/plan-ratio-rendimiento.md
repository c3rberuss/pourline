# Plan de implementación: SPEC-014 Peso real de la bebida al levantar el gotero

| Campo | Valor |
|---|---|
| Spec | [`spec-ratio-rendimiento.md`](spec-ratio-rendimiento.md) (SPEC-014), "Aprobado, pendiente de plan" (2026-12-04) |
| Estado | Aprobado (2026-12-04), en implementación. P1 a P6 respondidas por el usuario (§6) |
| Fecha | 2026-12-04 |
| Rama | `feat/beverage-yield`, desde `develop` (`e4c6dba`); el spec está en `4c2c5ad`. F0 trae `develop` (`4c7620f`) con un merge |
| Módulos | `:app` (`history`, `brew`, `session`, `backup`, `recipe/share`, `grinder`, `sim`, `ui/session`, `ui/scale`, `ui/history`); `catalog/recipes.json`, `catalog/README.md`, `scripts/catalog_recipe.py`, `.claude/skills/receta-catalogo/SKILL.md`; `app/src/main/assets/grinders/catalog.json`. `:protocol` no cambia |
| Base de datos | Room 8 → 9 (`brews.beverageG REAL`, nullable). Copia de seguridad: `FORMAT_VERSION` 2 → 3. Catálogo de molinos: `version` 2 → 3. Catálogo de recetas: `revision` 5 → 6, `schemaVersion` sigue en 1 |
| Línea base (F0) | Tras `merge develop`: JVM 613 tests, 0 fallos. Instrumentados 172 tests, 1 fallo (`RealCatalogSeedTest`, porque el catálogo de molinos ya estaba en la versión 3). Lint: 0 errores, 20 warnings |
| Preguntas del §6 del spec | Q1: valores por defecto del spec y calibración con logs `BrewLift` en la prueba con la DOT (D27). Q2: el paso 3 recaptura la dosis de los granos como el aumento sobre el gotero (D14). Q3: con la segunda tara medida por su lectura previa (P2), la bebida se calcula también sin dosis; `beverageG = null` solo si no hubo lectura válida antes de una tara (D26) |

El orden va de dentro afuera: primero el método nuevo y los catálogos (F1 y F2), después el modelo de datos y la
copia de seguridad (F3 y F4), la detección en `BrewSession` (F5), los pasos previos (F6), el gestor (F7) y la báscula
simulada (F8). La interfaz de la sesión (F9) y la del historial (F10) van al final. F0 mide la línea base y F11 es la
verificación. Cada capa se prueba antes de que la siguiente la use.

Al recorrer el código salieron estas cosas que condicionan el plan:

- **No existe un botón «Tarar» en los pasos 3 y 4.** `PrepButtons` solo lo muestra en `TARE` y `TARE_FOR_POUR`, y la
  DOT no tiene botones. Además, la tara que envía la app recibe un `Ack` (op `WRITE`), no la notificación `Tared`, y
  `BrewSession` solo se entera de una tara por `Tared`. La "segunda tara" del §3.2 solo llega de una báscula que
  notifique `Tared` (por ejemplo, con un botón físico). Respuesta a P1: no se añade el botón; la segunda tara es solo
  una defensa, se calcula con la lectura previa a cada tara (P2) y se prueba en JVM.
- **`finishWith` conserva las muestras hasta `totalTimeMs + pourGapMs`.** Para `DRIPPER_LIFTED` el spec quiere cortar
  en la caída; `finishWith` gana el límite como parámetro (D24).
- **`BrewSession` marca `valid = false` las lecturas por debajo de −1 g.** Con una segunda tara cuya lectura previa
  pesa más que la bebida, la lectura tras levantar es negativa y no cuenta (§4 del spec). Se respeta: ese caso no se
  detecta y termina con «Terminar» o a los 15 min (R13).
- **Las dos recetas que siembran los tests instrumentados (`v60Classic` y `fourSix`) son `V60`.** Con el flujo nuevo,
  `SessionDriver.reachPourStep`, los tests del flujo clásico de `SessionScreenTest` y los helpers JVM que recorren los
  pasos (`beginArmedSession`, `armed()`, `armedWithScale()`) se romperían. Se hacen conscientes del flujo (D38 y D39).
- **`HistoryMigrationTest` abre Room con siete listas de migraciones escritas a mano.** Con `VERSION = 9` todas
  necesitan `MIGRATION_8_9`. Se centralizan en una función (D8).
- **`catalog/README.md` y el skill `receta-catalogo` dicen que un `BrewMethod` nuevo obliga a subir `schemaVersion`.**
  El spec (§3.6) decide lo contrario: sube solo `revision` y acepta que las versiones antiguas descarten las 5 recetas.
  El plan sigue al spec y corrige el README y el skill (D4).
- **El arreglo del redondeo de `BrewEditForm` (`47005e2`, `formatOneDecimal`) ya está en `develop` (`4c7620f`), pero
  `feat/beverage-yield` sale de `e4c6dba` y no lo tiene.** F10 toca los mismos archivos y D37 usa `formatOneDecimal`:
  F0 trae `develop` a la rama con un merge (P6).
- **La sugerencia de molienda y la regla leen `grinder.ranges[method]` directamente** (`GrindConverter.suggested` y
  `GrindRuler`). El respaldo de V60 para V60 NEO (P4) va en una función común (D5).

No hay detekt ni ktlint en el proyecto. Como en los planes anteriores, el control es `:app:lintDebug`, y el estilo es
el del código que rodea a cada cambio (dos espacios, KDoc en español).

## 1. Punto de partida

### 1.1 Se reutiliza

| Pieza | Uso |
|---|---|
| `session/PrepFlow.kt`: `pushReading` (ventana estable de 2 s, 0,3 g, 3 lecturas), `recapture`, `tareWeight`, `confirmTare`, `enter`, `round1` | La captura del gotero usa la misma ventana que la dosis; la recaptura de la dosis conocida y la del paso 4 usan `recapture`. |
| `session/PrepFlow.kt`: `PrepEffect.SetDose`, `Arm`, `StartNow` | El flujo con gotero emite `SetDose` y `Arm` como hoy; solo se añade `SetDripper` (D17). |
| `session/ScaleSessionManager.kt`: la compuerta `armed`, `applyPrep`, `prepEffects`, `setSessionDose`, `startSession`, los `prep*` | El flujo se elige en `startSession` y se ejecuta con los mismos efectos. |
| `brew/BrewSession.kt`: `baselineG` (desde `runPreValidG` o `lastValidWeightG`), `appendSample`, `finishWith`, `onTared`, `onTick`, `reset` | Sin segunda tara, el agua se sigue midiendo con la línea base (§3.2). La detección se engancha en `appendSample`. |
| `brew/BrewSummaryCalculator.kt` (`summarize`) | Gana un parámetro opcional `beverageG`. |
| `history/HistoryConverters.kt` y `backup/BackupMapping.kt` | Guardan los enumerados por nombre: `V60_NEO` y `DRIPPER_LIFTED` no necesitan conversores nuevos. |
| `ui/scale/BrewSummaryCard.kt` (`FinishReason.textRes`), `ui/history/BrewFactsCard.kt` (`FactRow`), `ui/session/SessionSummary.kt` | Donde se muestran el motivo y la bebida. |
| `ui/history/BrewEditForm.kt` (`parseOneDecimal`, `RecipeValidator.MAX_WATER_G`), `BrewEditViewModel.kt`, `BrewEditScreen.kt` | El campo «Bebida (g)» valida como el agua. |
| `ui/session/SessionOptionsSheet.kt` (`SimulationActions`, `SimulationSection`) y `sim/SimulatedScaleConnection.kt` (`addWeight`) | El botón y la acción de levantar el gotero. |
| Tests: `test/.../brew/BrewTestFixtures.kt` (`FakeScale`), `test/.../session/PrepFlowTest.kt` (`hold`, `toDoseStep`), `test/.../session/ScaleTestFakes.kt`, `test/.../recipe/RecipeTestFixtures.kt` (`v60Classic`), `test/.../backup/BackupFixtures.kt`, `androidTest/.../ui/session/SessionDriver.kt`, `androidTest/.../ui/TestAppDependencies.kt`, `MigrationTestHelper` | La base de todas las pruebas nuevas. |

### 1.2 Falta o hay que corregir

- `BrewMethod` no tiene `V60_NEO`, y no hay un conjunto de métodos con gotero.
- `PrepStep` no tiene `DRIPPER`; `PrepState` no guarda el gotero; la numeración de los pasos sale de
  `PrepStep.ordinal` (`SessionScreen.PrepPanel`, `PrepStepper` y `BrewService`), que deja de valer con un enumerado de
  cinco valores para dos flujos de cuatro pasos.
- `BrewSession` no conoce el gotero ni la segunda tara, no detecta el levantamiento y siempre termina por inactividad.
- `FinishReason` no tiene `DRIPPER_LIFTED`; `BrewSummary` y `BrewEntity` no tienen `beverageG`.
- `BrewDao` no puede escribir la bebida desde la edición.
- `BrewDto` no lleva `beverageG`.
- La báscula simulada no puede quitar peso.
- `assets/grinders/catalog.json` no tiene rangos `V60_NEO` y `catalog/recipes.json` tiene las 5 recetas NEO como `V60`.
- `GrindConverter.suggested` y `GrindRuler` no tienen respaldo para un método sin rango en el molino.

### 1.3 Discrepancias entre el spec y el código

| # | Spec | Código real | Ajuste que propone el plan |
|---|---|---|---|
| 1 | §3.2: «si llega una tara durante `DOSE` o `POUR` (con «Tarar» en la app)». | No hay «Tarar» en esos pasos; la DOT no tiene botones; la tara de la app recibe un `Ack`, no un `Tared`. | Respondida (P1): no se añade el botón. La segunda tara llega solo por `Tared`, es una defensa (D16 y D19) y se prueba en JVM. |
| 2 | §3.3 y §4 (versión aprobada): con segunda tara, `bebida = lectura + gotero + dosis`. | La fórmula solo es exacta si la tara se hace con gotero y café encima. Una tara en `DOSE` antes del café sobra la dosis; una tara durante el vertido no cuenta el agua ya vertida. | Respondida (P2): se suma la lectura válida previa a cada tara (`tareOffsetG`, D16, D19, D23 y D26). El usuario actualiza el spec con la misma decisión. |
| 3 | §4: «"Empezar timer" antes de capturar el gotero». | «Empezar timer» solo existe en el paso 4 (`PrepFlow.startTimer`), al que no se llega sin capturar o saltar el gotero. | Es el mismo caso que saltar el gotero: sin detección y con inactividad. No hace falta código propio. |
| 4 | §3.6: las recetas NEO pasan a `V60_NEO` y sube la `revision`. | `catalog/README.md` («Cuándo subir `schemaVersion`») y el skill `receta-catalogo` dicen que un `BrewMethod` nuevo obliga a subir `schemaVersion`. | Se sigue el spec: `schemaVersion` sigue en 1. Se corrigen el README y el skill: un método nuevo solo hace que las versiones antiguas descarten esas recetas (D4). |
| 5 | §3.7: el resumen muestra «Bebida: 238 g» y el motivo «Gotero levantado». | El resumen Básico no muestra el motivo de fin; solo el Experto (`summary_reason`) y `BrewSummaryCard`. | La bebida sale en los dos modos; el motivo, donde ya se muestra hoy (D33). |
| 6 | §5: test instrumentado «`PrepareScreenTest` o el de la pantalla de la sesión». | Los pasos previos se prueban en `ui/session/SessionScreenTest`. | Clase nueva `ui/session/DripperFlowTest`, con el mismo `SessionDriver` (D40). |
| 7 | — | Expectativas existentes que cambian por obligación del spec: `RecipeShareCodecTest.an unknown method code is corrupt` (usa el código 10), `BackupFormatTest` (`FORMAT_VERSION == 2`), `GrinderCatalogFileTest` (`version == 2` y el mapa de la Femobook A2), `RealCatalogSeedTest` (`catalogVersion == 2`), `HistoryMigrationTest` (versión 8), y los tests del flujo clásico que usan la receta V60 sembrada. | Se ajustan en la fase que cambia cada cosa (F1, F3, F4 y F9). |

## 2. Decisiones que completan el spec

Marcadas como "(concreta)" si eligen entre opciones que el spec deja abiertas, y como "(amplía)" si añaden algo que
el spec no dice.

### 2.1 Método V60 NEO y catálogos

| ID | Tema | Decisión | Motivo |
|---|---|---|---|
| D1 | Métodos con gotero (concreta §3.1) | En `history/HistoryModels.kt`: `val DRIPPER_METHODS: Set<BrewMethod> = setOf(V60, V60_NEO, KALITA_WAVE, ORIGAMI)` y `val BrewMethod.liftsDripper: Boolean get() = this in DRIPPER_METHODS`. | Un único sitio decide el alcance, como pide el §3.1. Va junto al enumerado porque no depende de la sesión. |
| D2 | `V60_NEO` (concreta §3.6) | En `BrewMethod`, justo después de `V60`. `fixedName` = `"V60 NEO"` (igual en español e inglés, como el resto de nombres de marca). `RecipeShareBinary.methodCodes`: `V60_NEO to 10`. `METHOD_LEVELS`: `V60_NEO to 2.25`. | Room, la copia y el catálogo guardan los enumerados por nombre y el QR usa códigos fijos, así que la posición no rompe nada; junto a `V60` aparece en los selectores donde se espera. `MethodLevelsTest` recalcula el nivel desde el catálogo: con los rangos copiados de V60 sale 2,25. |
| D3 | Catálogo de molinos (concreta §3.6) | En los 11 molinos de `assets/grinders/catalog.json`, `"V60_NEO"` copia el objeto `"V60"` entero (`min`, `max` y `source`). `version` 2 → 3. | `GrinderCatalogSeeder` solo sincroniza si `data.version > catalogVersion`: sin subirla, las instalaciones existentes nunca recibirían los rangos nuevos. |
| D4 | Catálogo de recetas (concreta §3.6) | Las 5 recetas (`coffee_samurai_v60_neo`, `the_word_v60_neo`, `kawano_v60_neo`, `kasuya_neo_brew`, `kurasu_v60_neo`) pasan a `"method": "V60_NEO"`; `revision` 5 → 6; `schemaVersion` sigue en 1. `catalog/README.md`: `V60_NEO` en la lista de métodos y la sección «Cuándo subir `schemaVersion`» corregida. `scripts/catalog_recipe.py`: `"V60_NEO"` en `METHODS` y `METHOD_KEYWORDS["V60_NEO"] = ["v60 neo", "neo"]`. `.claude/skills/receta-catalogo/SKILL.md`: la V60 NEO es `V60_NEO` y la frase sobre `schemaVersion` se ajusta. | Es lo que decide el spec, con su compatibilidad aceptada. El README, el script y el skill no pueden contradecirlo o la próxima ampliación del catálogo volvería a poner la NEO como `V60`. |
| D5 | Respaldo de V60 (respuesta a P4) | En `grinder/GrindModels.kt`: `fun Grinder.rangeFor(method: BrewMethod): GrindRange? = ranges[method] ?: if (method == BrewMethod.V60_NEO) ranges[BrewMethod.V60] else null` (nueva). La usan `GrindConverter.suggested` y `GrindRuler` en lugar de `grinder.ranges[it]`. No cambian `GrinderDetailScreen` (lista los rangos guardados), la curva implícita de `GrindCurve` ni el editor (que ya ofrece un rango `V60_NEO` propio porque itera `BrewMethod.entries`). | Un molino propio sin rango `V60_NEO` sugiere con el de V60 (P4). Los del catálogo ya lo traen (D3), así que la regla solo actúa en la práctica sobre los propios. Un rango `V60_NEO` propio manda sobre el de V60. |

### 2.2 Modelo, historial y copia de seguridad

| ID | Tema | Decisión | Motivo |
|---|---|---|---|
| D6 | `FinishReason.DRIPPER_LIFTED` (concreta §3.5) | Al final del enumerado. `FinishReason.textRes()` → `R.string.brew_reason_dripper_lifted`. | Se guarda por nombre; el `when` de `textRes` es exhaustivo y obliga a darle texto en la misma fase. |
| D7 | `beverageG` en el resumen (concreta §3.5) | `BrewSummary(…, val beverageG: Double? = null)` como último campo; `summarize(…, config: BrewConfig = BrewConfig(), beverageG: Double? = null)` lo copia. | Con valor por defecto no cambian las llamadas existentes (`TimedSession`, `BrewRepository.toRecord`, tests). |
| D8 | Room 9 (concreta §3.5) | `BrewEntity(…, val beverageG: Double? = null)` al final, sin `@ColumnInfo(defaultValue)`. `val MIGRATION_8_9 = object : Migration(8, 9) { … ALTER TABLE \`brews\` ADD COLUMN \`beverageG\` REAL }`. `HistoryDatabase.VERSION = 9`, el KDoc con la versión 9, y `fun historyMigrations(texts: RecipeTexts): Array<Migration>` (nueva, en `HistoryDatabase.kt`) con las ocho migraciones, que usan `HistoryDatabase` y `HistoryMigrationTest`. `app/schemas/dev.josueamaya.pourline.history.HistoryDatabase/9.json` lo genera Room. | Columna nullable sin valor por defecto, como pide el spec; el `ALTER` sin `DEFAULT` deja `NULL` en las filas existentes y coincide con el esquema que valida `MigrationTestHelper`. La función evita actualizar siete listas a mano ahora y en cada migración futura. |
| D9 | Escribir la bebida (concreta §3.7) | `BrewDao`: `@Query("UPDATE brews SET beverageG = :beverageG WHERE id = :id") protected abstract suspend fun updateBeverage(id: Long, beverageG: Double?): Int` y `@Transaction open suspend fun applyEdit(id: Long, details: BrewDetails, amounts: PlannedAmounts?, beverageG: Double?)` (llama a `applyDetails` y a `updateBeverage`). `BrewRepository.updateEdit(id: Long, details: BrewDetails, amounts: PlannedAmounts?, beverageG: Double?)` (nueva, `NonCancellable` como `updateDetails`). `updateDetails` no cambia y no toca la bebida. `BrewRepository.brewEntity` copia `finished.summary.beverageG` y `toRecord` lo devuelve en `BrewSummary.beverageG`. | `updateDetails(id, details)` tiene ocho llamadas en tests que no saben de la bebida: un parámetro con valor por defecto `null` la borraría. La edición escribe siempre el valor del formulario en la misma transacción. |
| D10 | Copia de seguridad (concreta §3.5, regla de SPEC-011 §3.8) | `BrewDto(…, val beverageG: Double? = null)`; `toDto`/`toEntity` lo copian. `FORMAT_VERSION` 2 → 3, con el KDoc «3: `beverageG` y `V60_NEO` (SPEC-014)». El lector sigue aceptando 1 y 2. | §3.8 de SPEC-011: «cualquier campo nuevo en los DTOs, aunque sea opcional, obliga a subir `formatVersion`». El lector rechaza claves desconocidas (`ignoreUnknownKeys = false`): sin subirla, una versión anterior diría `CORRUPT`; con la subida, `NEWER_FORMAT`. También evita que una versión anterior importe `V60_NEO` como `OTHER` (su conversor cae en `OTHER`) o falle con un rango de molino `V60_NEO`. Con `explicitNulls = false`, una copia de formato 2 se lee con `beverageG = null`. Es el mismo criterio que D25 de SPEC-012. **Tras fusionar SPEC-015**, que se quedó el formato 3 (espresso), la bebida y `V60_NEO` pasan al formato 4 (arreglo del code-review). |

### 2.3 Pasos previos (`PrepFlow`)

| ID | Tema | Decisión | Motivo |
|---|---|---|---|
| D11 | Estado y numeración (concreta §3.2) | `enum class PrepStep { TARE, DRIPPER, DOSE, TARE_FOR_POUR, POUR }`. `PrepState` gana `dripperFlow: Boolean = false`, `dripperG: Double? = null`, `dripperSkipped: Boolean = false` y `tareOffsetG: Double? = 0.0` (lo tarado tras la tara de la jarra: 0 sin segunda tara, `null` si hubo una sin lectura válida previa, D16), y los getters `val steps: List<PrepStep>` (con gotero `TARE, DRIPPER, DOSE, POUR`; sin él `TARE, DOSE, TARE_FOR_POUR, POUR`) y `val stepNumber: Int = steps.indexOf(step) + 1`. Todo lo que usaba `ordinal` pasa a `stepNumber` y `steps`. `PrepConfig` gana `minDripperG: Double = 10.0`. | Los dos flujos tienen cuatro pasos («Paso N de 4», §3.7) pero distintos. Un solo enumerado mantiene exhaustivos los `when` de la interfaz. |
| D12 | Elegir el flujo (concreta §3.1) | `class PrepFlow(objectiveDoseG: Double, config: PrepConfig = PrepConfig(), private val dripperFlow: Boolean = false)`; `start()` publica `dripperFlow` en el estado y `onDisconnected`/`onReconnected` lo conservan. `ScaleSessionManager.startSession` pasa `dripperFlow = _ui.value.target?.prefill?.method?.liftsDripper == true`. | El método sale de `BrewDetails.method` de la referencia resuelta (`resolveRecipe`, `resolveCatalog`, `resolveBrew`), que ya está en `ActiveTarget.prefill`. Sin receta, `false`. Con el valor por defecto, `PrepFlowTest` y el gestor siguen como hoy hasta F7. |
| D13 | Paso Gotero (concreta §3.2) | `TARE` confirmada → `DRIPPER` siempre (también con dosis conocida). En `DRIPPER`: `pushReading(grams, nowMs, minG = minDripperG, maxG = MAX)`; estable → `dripperG = round1(media)` y paso `DOSE`. `captureNow(grams)` con `grams > 0` captura el peso actual. `skip()` → `dripperSkipped = true`, `dripperG = null` y paso `DOSE`. Un `Tared` en `DRIPPER` suma su lectura previa a `tareOffsetG` (D16) y vacía la ventana. | Es la ventana de la dosis con otro mínimo (§3.2). «Capturar ahora» pide lo mismo que en la dosis (`> 0`). Si la tara deja la lectura en 0 con el gotero encima, el gotero ya no se puede capturar y el usuario puede saltar el paso; la bebida sigue saliendo bien con el offset. |
| D14 | Paso Dosis con gotero (concreta §3.2; resuelve §6 Q2) | La dosis es la lectura menos una base: `dripperG`, o con el gotero saltado la última lectura válida del paso 2 (0 si no llegó ninguna); una segunda tara la corrige (`base -= lectura previa`, D16). **Sin dosis conocida:** ventana estable ≥ 50 % del objetivo → dosis → `POUR`. «Capturar ahora» → `round1(lectura − base)` si es `> 0`. «Saltar (sin dosis)» → `doseSkipped = true` → `POUR`. **Con dosis conocida** (granos pesados o la dosis conservada al salir antes de `Active`): una ventana estable entre el 50 % y el 150 % del objetivo la recaptura como hoy en `TARE_FOR_POUR` (la sustituye si difiere más de 0,3 g; `beansDose = false` en los dos casos) y pasa a `POUR`. El botón dice «Saltar» y conserva la dosis. Al pasar a `POUR` se emiten `[SetDose(doseG), SetDripper(dripperG, tareOffsetG), Arm]`. | §6 Q2: el spec propone mantener la dosis de los granos y recapturarla como el aumento, «igual que la recaptura actual». En el flujo con gotero no hay `TARE_FOR_POUR` donde recapturar, así que la recaptura de la dosis conocida pasa al paso 3, que también arma la sesión. «Saltar (sin dosis)» con una dosis conocida la borraría, cosa que hoy no pasa. |
| D15 | Recaptura tras armar (concreta «recaptura» del §3.2) | En el flujo con gotero, mientras la `BrewSession` está `Armed`, el gestor sigue pasando los pesos a `PrepFlow` en `POUR`, que aplica `recapture` (50 %–150 %, 0,3 g) sobre la misma base y emite `SetDose`. Se deja de recapturar al pasar a `Active`, con `doseSkipped` o tras una segunda tara en `POUR`. | Hoy, quien añade café tras la captura lo corrige en `TARE_FOR_POUR` antes de tarar. Sin ese paso, el equivalente es el tiempo entre la captura y el primer vertido. Sin esto, una captura al 60 % quedaría fija. |
| D16 | Segunda tara en los pasos (respuesta a P2) | `PrepFlow` guarda la última lectura válida que ve (`lastValidG`, privada). En el flujo con gotero, un `Tared` tras la tara de la jarra toma esa lectura previa `R` (si no hay, `null`): en `DRIPPER` y `DOSE`, `tareOffsetG += R` (pasa a `null` si `R` es `null`) y la ventana se vacía; en `DOSE`, además, `base -= R` (base 0 si `R` es `null`). En `POUR` solo deja de recapturar: la `BrewSession` armada recibe el mismo `Tared` por la compuerta y suma su propio offset (D19), así que `PrepFlow` no lo cuenta dos veces. | Tras tarar en `R`, cada lectura es la anterior menos `R`: restar `R` de la base mantiene la dosis como aumento sobre el gotero, y sumar `R` al offset devuelve la lectura a la escala de la tara de la jarra. Vale para una tara antes o después del café y para varias seguidas. |
| D17 | Efecto nuevo (concreta §3.3) | `data class SetDripper(val grams: Double?, val tareOffsetG: Double?) : PrepEffect`, emitido siempre en el flujo con gotero, justo antes de `Arm`. El gestor llama a `session.setDripper(grams)` y después a `session.addTareOffset(tareOffsetG)` (sumar 0 no cambia nada; `null` marca el offset como desconocido). | Explícito y comprobable en `PrepFlowTest`. Emitirlo también con `null` borra el gotero de una sesión anterior tras una reconexión. |
| D18 | Desconexión (concreta §3.2) | `onDisconnected` vuelve a `TARE` como hoy, conserva la dosis y `dripperFlow`, y borra `dripperG`, `dripperSkipped`, `tareOffsetG` (a 0), la base y `lastValidG`. | Es lo que pide el §3.2; la dosis se conserva como hoy (pasa a ser «conocida», D14). Tras reconectar se vuelve a tarar la jarra, así que el offset anterior ya no vale. |

### 2.4 Detección del levantamiento (`BrewSession`)

| ID | Tema | Decisión | Motivo |
|---|---|---|---|
| D19 | API (concreta §3.3; respuesta a P2) | `fun setDripper(dripperG: Double?)` (también pone `tareOffsetG` a 0 y borra el estado de la detección) y `fun addTareOffset(grams: Double?)` (suma; con `null` el offset pasa a desconocido hasta el siguiente `setDripper`). `onTared` en `ARMED` o `ACTIVE` con `dripperG != null` → `addTareOffset(lastValidWeightG)` con la lectura válida anterior a la tara (antes de que `ARMED` la borre), se descarta la candidata y se reinicia la referencia. `reset()` lo borra todo. `BrewConfig` gana `liftDropShare = 0.7`, `liftStableMs = 2_000L` y `liftToleranceG = 0.3`. El umbral de la caída sigue siendo `X = dripperG + (doseG ?: 0.0)`, con la dosis vigente al evaluar. | `setDripper` es el nombre del spec; `addTareOffset` sustituye a `markExtraTare` porque ahora lleva el peso. Usar la última lectura válida antes de `Tared` es la misma suposición que ya hace `ACTIVE` al corregir `baselineG` con `lastRawWeightG`. Reiniciar la referencia en la tara evita que el salto a 0 parezca una caída. |
| D20 | «Última lectura estable» (concreta §3.3) | Una ventana móvil de lecturas válidas en `ACTIVE`, como `PrepFlow.pushReading`: salen las antiguas si la dispersión supera `liftToleranceG`; es estable si abarca `liftStableMs` con al menos `LIFT_MIN_SAMPLES = 3` lecturas (constante privada). La referencia es su media y empieza en `baselineG` al entrar en `Active`. | "Estable" significa lo mismo antes y después de la caída: una sola definición que calibrar. Durante el drawdown el peso total no cambia (el agua solo pasa del gotero a la jarra), así que la referencia queda en el nivel final. Empezar en la línea base cubre un levantamiento antes de cualquier pausa. |
| D21 | Caída (concreta §3.3 paso 1) | Una lectura válida con `referencia − lectura ≥ liftDropShare × X` abre una candidata: `liftStartMs` = su `tMs`; `waterBeforeG` = `lastValidWaterG` (el agua de la última muestra válida antes de la caída). Mientras dura la candidata, cada lectura se guarda como `BrewSample(…, stability = null, valid = false)`: no abre vertidos, no entra en la ventana de estabilidad y no cambia `lastValidWaterG`. | Es la regla del spec. Marcar esas muestras como no válidas cumple «no abren vertidos ni cuentan para la estabilidad del chorro» y deja el agua total y el último vertido en el valor de antes de la caída si la sesión acaba por otro motivo. |
| D22 | Estable o devuelto (concreta §3.3 pasos 2 y 5) | Tras la caída, otra ventana móvil igual que la de D20. Una lectura no válida la vacía. Una lectura válida que ya no cumple la caída (`referencia − lectura < liftDropShare × X`) es un gotero devuelto: se descarta la candidata, se reinicia la referencia y no se abren vertidos hasta que el flujo baje de `pourThresholdGps`. | Volver a poner el gotero da un salto de peso con flujo alto que abriría un vertido fantasma. |
| D23 | Bebida (concreta §3.3 paso 3; respuesta a P2) | `bebida = round1(media + tareOffsetG)` (sin segunda tara, `tareOffsetG = 0` y es la media). Es válida si `0 < bebida ≤ waterBeforeG + liftToleranceG`. Si no lo es, se descarta y la referencia pasa a ser esa media (el nivel nuevo). | La "tolerancia" del spec es `liftToleranceG`: la bebida no puede superar el agua vertida (el café retiene agua). El offset devuelve la lectura a la escala de la tara de la jarra, sea cual sea el momento de la segunda tara. Tomar el nivel nuevo como referencia evita volver a evaluar la misma caída en cada lectura. |
| D24 | Fin (concreta §3.3 paso 4) | `finishWith(reason, totalTimeMs, keepUntilMs: Long = totalTimeMs + config.pourGapMs, beverageG: Double? = null)`; el levantamiento llama con `DRIPPER_LIFTED`, `liftStartMs`, `liftStartMs - 1` y la bebida. La confirmación corta `appendSample` sin añadir la muestra. `DRIPPER_LIFTED` pausa el temporizador de la báscula, como `INACTIVITY`, `MANUAL` y `MAX_DURATION`. | El spec recorta en la caída; hoy `finishWith` deja 2 s más. El temporizador debe parar al acabar la preparación. |
| D25 | Inactividad (concreta §3.4) | En `onTick`, con `dripperG != null` no se calcula el fin por inactividad; la duración máxima sigue igual. | Es el §3.4. |
| D26 | Offset desconocido (resuelve §6 Q3 tras P2) | Con segunda tara y sin dosis, la bebida se calcula igual (D23): el offset no depende de la dosis y el umbral usa solo el gotero (§4). `beverageG = null` solo si `tareOffsetG` es `null` (una tara sin lectura válida previa): entonces la validez se estima con `media + X` y la sesión termina con `DRIPPER_LIFTED` y sin bebida. | Sin la lectura previa no se sabe cuánto se taró y cualquier cifra sería inventada. El tiempo total sí es correcto, y la bebida se puede escribir a mano en el historial. |
| D27 | Log de calibración (amplía; para §6 Q1) | `enum class LiftOutcome { REFERENCE, CANDIDATE, RETURNED, INVALID, CONFIRMED }` y `data class LiftEvent(outcome, tMs, referenceG, readingG, thresholdG, beverageG, waterBeforeG)` en `brew/BrewModels.kt`. `BrewSession(config, private val onLift: (LiftEvent) -> Unit = {})` los emite (`REFERENCE` solo cuando la referencia cambia más de `liftToleranceG`). El gestor los registra con `Log.d("BrewLift", …)`. Los valores por defecto son los del spec. | Sin ese log no se pueden calibrar el 70 %, los 2 s y los 0,3 g con la DOT, ni medir los ≤ 3 s del criterio. El callback mantiene `BrewSession` pura y fuera de `BrewEffect`. |

### 2.5 Gestor y báscula simulada

| ID | Tema | Decisión | Motivo |
|---|---|---|---|
| D28 | Gestor (concreta §3.1 y §3.9) | `startSession` elige el flujo (D12). `applyPrep` atiende `SetDripper` (D17) antes de `Arm`, en el orden de la lista. `prepEffects` pasa los pesos en `POUR` si `flow.state.dripperFlow && session.state.phase is BrewPhase.Armed` (D15). `private val session = BrewSession(onLift = { Log.d(LIFT_TAG, it.toString()) })` con `LIFT_TAG = "BrewLift"`. | Mínimo cambio sobre la compuerta y los efectos que ya existen. |
| D29 | Simulada (concreta §3.8) | `suspend fun SimulatedScaleConnection.liftDripper(grams: Double)` resta `grams` de `grossGrams` de golpe (bajo `lock`) y pone el flujo a 0. `fun simulatedLiftGrams(dripperG: Double, doseG: Double?): Double = dripperG + 3 * (doseG ?: 0.0)` (nueva, en `sim/SimulatedLift.kt`). `ScaleSessionManager.simulateLiftDripper()` la usa con `prep.dripperG` y `prep.doseG`; sin gotero no hace nada. | §3.8: gotero + dosis + agua retenida (≈ 2 × dosis). Una caída de golpe es determinista; las rampas se prueban en JVM con `FakeScale`. |

### 2.6 Interfaz

| ID | Tema | Decisión | Motivo |
|---|---|---|---|
| D30 | Numeración (concreta §3.7) | `PrepStepper(steps: List<PrepStep>, current: PrepStep)` dibuja `prep.steps`; la etiqueta y la descripción usan `prep.stepNumber`. `BrewNotice` gana `prepStepNumber: Int?` y `BrewService` lo usa en `prep_step_label`; `PrepStep.label()` gana `DRIPPER`. | Sustituye a `ordinal` (D11). |
| D31 | Paso Gotero (concreta §3.7) | Título `prep_step_dripper`, instrucción `prep_instruction_dripper`, la barra de estabilidad (`prep_stability`) y los botones «Capturar ahora» (`prep_capture`, llama a `prepCaptureNow`) y «Saltar» (`prep_skip`, llama a `prepSkip`), con los mismos `testTag` que en los otros pasos. En `DOSE` y `POUR` del flujo con gotero, la línea «Gotero: 312 g» (`prep_dripper_value`, tag `prep_dripper`) si hay gotero. | Mismos controles que la dosis. |
| D32 | Pasos 1, 3 y 4 con gotero (concreta §3.7) | Paso 1: `prep_instruction_tare_jug` («Pon la jarra y tara»). Paso 3: la instrucción de la dosis de hoy (`prep_instruction_dose_target` / `prep_instruction_dose`), la barra y la tarjeta de molienda; con dosis conocida, la línea `prep_beans_value` o `prep_dose_value` (tag `prep_dose`) y el botón `prep_skip` con el tag `prep_skip_dose`. Paso 4: `prep_instruction_pour`, el gotero y la dosis (`prep_dose_value` o `prep_no_dose`). | `prep_instruction_add_ground` dice «tara y empieza a verter» y no sirve sin segunda tara. |
| D33 | Resumen (concreta §3.7) | Básico (`SessionSummary`): una línea `summary_beverage` (tag `summary_beverage`) con `if (entity != null) entity.beverageG else summary.beverageG`, en la unidad de la sesión, solo si no es `null`. Experto: `BrewSummaryCard` añade `AntStatistic` «Bebida» (`brew_summary_beverage`, tag `brew_summary_beverage`) si `summary.beverageG != null`; el motivo «Gotero levantado» sale en `summary_reason` y en la etiqueta de la tarjeta, por `textRes`. | Con el registro guardado manda la entidad, para que una edición desde «Añadir detalles» se vea al volver. |
| D34 | Textos que cambian (concreta §3.7; amplía con el segundo) | `tour_session_prep_stepper_body` pasa a un texto sin segunda tara (§3.1). `weigh_beans_footnote` deja de decir que se salta el paso de la dosis. | El pie de «Pesar granos» sería falso en el flujo con gotero, donde el paso 3 sí aparece (D14). |
| D35 | Botón de simulación (concreta §3.8) | `SimulationActions` gana `onLiftDripper: (() -> Unit)? = null`; con valor, `SimulationSection` muestra «Levantar gotero» (`sim_lift_dripper`). `SessionScreen` lo pasa solo con `ui.prep?.dripperG != null` y la sesión en `Active`. | Solo tiene sentido con un gotero capturado y vertiendo. |
| D36 | Detalle (concreta §3.7) | `BrewFactsCard` (Básico y sin báscula): `entity.beverageG?.let { FactRow(stringResource(R.string.brew_summary_beverage), grams(it), "beverage") }` tras el agua. Experto: `BrewSummaryCard` (D33), con `record.summary` que ya trae la bebida de la entidad (D9). | Los dos caminos del detalle, sin pantalla nueva. |
| D37 | Edición (concreta §3.7) | `BrewEditForm` gana `beverage: String = ""`, `val beverageInvalid = beverage.isNotBlank() && parseBrewWater(beverage) == null`, `fun beverageG(): Double? = parseBrewWater(beverage)` y `isValid` la incluye. `from(details, coffee, amounts, beverageG: Double? = null)` la carga con un decimal. Campo «Bebida (g)» (`brew_edit_beverage`, tag `brew_edit_beverage`, error `brew_edit_beverage_error` con el texto de `brew_edit_water_error`) para todas las preparaciones, con o sin báscula, tras el agua. `BrewEditViewModel` la carga de `entity.beverageG` y guarda con `repository.updateEdit`. | US-6: también para preparaciones antiguas o sin báscula. El rango del agua (> 0 y ≤ 1 000 g, un decimal) vale para la bebida y su mensaje ya está traducido. |

### 2.7 Pruebas

| ID | Tema | Decisión | Motivo |
|---|---|---|---|
| D38 | Helpers conscientes del flujo (amplía) | `ScaleTestFakes.beginArmedSession`, `ScaleSessionManagerSessionTest.armed()` y `ScaleSessionManagerCountdownTest.armedWithScale()` recorren los pasos según `prep.step` hasta `POUR`: `TARE`, `DRIPPER` y `TARE_FOR_POUR` con `prepSkip()`, `DOSE` con `prepSkipDose()`. `SessionDriver` gana `tareToDose()` (tara y, si aparece `DRIPPER`, «Saltar», hasta `DOSE`) y `reachPourStep(dose: Double = 15.0, dripper: Double? = null)`: con `DRIPPER`, pone `dripper` o salta el paso, y luego la dosis hasta `POUR`; sin él, como hoy. | Con el gotero saltado la sesión se comporta como hoy (inactividad incluida), así que los tests que no son de este spec mantienen sus expectativas sin cambiar de receta. |
| D39 | Tests del flujo clásico (amplía) | En `SessionScreenTest`, `thePrepStepsAdvanceByThemselves`, `everyPrepStepCanBeSkipped` y `captureNowTakesTheCurrentWeightAsTheDose` pasan a `showWith(classicRecipe())`, con `classicRecipe() = v60Classic(texts).copy(name = "Chemex clásica", method = BrewMethod.CHEMEX)`, y conservan sus expectativas. `aDisconnectionShowsTheNoticeWithRetryAndTheStepsStartOver`, `theGrindCardShowsOnlyInTheDoseStepWithTheSameChoiceAsPrepare` (sin `TARE_FOR_POUR`: tras la dosis, `POUR`) e `inBasicModeTheDoseStepCardHasNoRuler` usan `tareToDose()`. `TabsNavigationTest.fromTheDoseStep…` usa `tareToDose()`. `SessionScreenshotCapture` recorre el flujo con gotero y captura el paso 2. | Los tests del flujo clásico siguen probando el flujo clásico; los de la tarjeta de molienda dependen de los rangos V60 de los molinos de prueba y se adaptan al flujo nuevo. |
| D40 | Test instrumentado nuevo (concreta §5) | `androidTest/.../ui/session/DripperFlowTest.kt`, con `TestApp`, la simulada y `SessionDriver`. | Criterio 12 del §5. |
| D41 | Dispositivo | Instrumentados con `ANDROID_SERIAL=emulator-5556` (AVD `SG_API34`, `en-US`). Nunca en el móvil del usuario: `connectedDebugAndroidTest` desinstala la app al terminar y borra sus datos. | Como en los planes anteriores. |

## 3. Fases

Orden: F0 → F1 → F2 → F3 → F4 → F5 → F6 → F7 → F8 → F9 → F10 → F11. F2 depende de F1. F3 no depende de F1 ni de F2.
F4 necesita F1 y F3. F5 necesita F3. F6 necesita F5 (el gestor llama a `setDripper`). F7 necesita F1, F5 y F6. F8
necesita F7. F9 necesita F7 y F8. F10 necesita F3 y puede ir en paralelo con F5–F9.

| Fase | Contenido | Tamaño | Estado |
|---|---|---|---|
| F0 | Línea base: dispositivos, tests de las clases que se tocan, lint y cambios sin commitear | S | Hecha |
| F1 | Método V60 NEO: enumerado, métodos con gotero, nombre, QR 10, nivel de molienda, catálogo de molinos 3 y respaldo del rango de V60 | S | Hecha |
| F2 | Catálogo de recetas: las 5 recetas NEO, `revision` 6, README, script y skill | S | Hecha |
| F3 | Modelo e historial: `DRIPPER_LIFTED`, `beverageG` en el resumen y la entidad, Room 9 y escritura desde la edición | M | Hecha |
| F4 | Copia de seguridad: `beverageG` en el DTO y `FORMAT_VERSION` 3 | S | Hecha |
| F5 | `BrewSession`: detección del levantamiento, segunda tara, inactividad y log | L | Hecha |
| F6 | `PrepFlow` con gotero, efecto `SetDripper` y numeración de los pasos | M | Hecha |
| F7 | Gestor: flujo por método, recaptura tras armar, log `BrewLift` y helpers de test | M | Hecha |
| F8 | Báscula simulada: levantar el gotero | S | Hecha |
| F9 | Interfaz de la sesión, resumen, textos y tests instrumentados de la sesión | L | Hecha |
| F10 | Historial: la bebida en el detalle y en la edición | M | Hecha |
| F11 | Verificación: tests del spec, lint, E2E por adb, guía de la prueba con la DOT y aviso de fusión antes de alpha.5 | M | Hecha |

Cada fase deja `:app` compilando y sus tests en verde. Se compila y se prueba solo `:app`
(`:app:compileDebugKotlin`, `:app:testDebugUnitTest --tests …`), nunca con `./gradlew build` ni con builds limpios.
Solo se ejecutan los tests del spec y los de las clases que cambian, nunca la batería completa. `:protocol` no cambia.

Las rutas de `main` son relativas a `app/src/main/kotlin/dev/josueamaya/pourline/`; `test/...` y `androidTest/...` son
`app/src/test/kotlin/dev/josueamaya/pourline/` y `app/src/androidTest/kotlin/dev/josueamaya/pourline/`; `res/...` es
`app/src/main/res/`. Toda cadena nueva va en `values` y `values-en` (§3.1).

- **Tests instrumentados:** con `ANDROID_SERIAL=emulator-5556` (AVD `SG_API34`, en `en-US`). El `emulator-5554` es
  del usuario y no se usa; si `adb devices -l` muestra otro dispositivo, se pregunta antes. Antes de cada tanda:
  `adb -s emulator-5556 shell input keyevent KEYCODE_WAKEUP` y `adb -s emulator-5556 shell svc power stayon true`;
  después, `adb -s emulator-5556 shell svc power stayon false`. Sin esto, la pantalla se duerme a mitad y los tests de
  Compose fallan con "No compose hierarchies found".
- **Sin ARTEMIS.** Los tests de interfaz localizan por `testTag` y leen los textos esperados con `getString` del
  contexto de la app, por el idioma del emulador.
- **Lint:** `./gradlew :app:lintDebug` sin errores ni avisos nuevos respecto a F0 antes de dar una fase por terminada.
- **Commits:** uno por fase, en Conventional Commits y en inglés, sin `Co-Authored-By` ni atribución, y solo si se
  piden.

### F0. Línea base

**Objetivo:** conocer el punto de partida de las clases que se van a tocar, sin cambiar código.

**Pasos:**

1. `git status` y `git branch --show-current`: la rama debe ser `feat/beverage-yield`, con el spec y este plan.
   `git merge develop` (aprobado en P6) trae `4c7620f`, con el arreglo `47005e2` de `BrewEditForm`. Si hay
   conflictos, parar y preguntar. `app/release/` no se toca ni se commitea.
2. `adb devices -l`: confirmar `emulator-5556`. Si hay más dispositivos además de `emulator-5554`, preguntar.
3. `./gradlew :app:testDebugUnitTest --tests "dev.josueamaya.pourline.session.PrepFlowTest" --tests "dev.josueamaya.pourline.session.ScaleSessionManager*" --tests "dev.josueamaya.pourline.session.BrewKeepAliveTest" --tests "dev.josueamaya.pourline.brew.BrewSessionTest" --tests "dev.josueamaya.pourline.brew.BrewSummaryCalculatorTest" --tests "dev.josueamaya.pourline.history.*" --tests "dev.josueamaya.pourline.backup.*" --tests "dev.josueamaya.pourline.recipe.share.RecipeShareCodecTest" --tests "dev.josueamaya.pourline.recipe.catalog.*" --tests "dev.josueamaya.pourline.grinder.MethodLevelsTest" --tests "dev.josueamaya.pourline.grinder.GrinderCatalogFileTest" --tests "dev.josueamaya.pourline.grinder.GrindConverterTest" --tests "dev.josueamaya.pourline.sim.*" --tests "dev.josueamaya.pourline.ui.history.BrewEditFormTest"`.
4. Con la pantalla despierta:
   `ANDROID_SERIAL=emulator-5556 ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=dev.josueamaya.pourline.ui.session.SessionScreenTest,dev.josueamaya.pourline.ui.TabsNavigationTest,dev.josueamaya.pourline.history.HistoryMigrationTest,dev.josueamaya.pourline.history.BrewDaoTest,dev.josueamaya.pourline.ui.history.BrewEditScreenTest,dev.josueamaya.pourline.ui.history.BrewDetailScreenTest,dev.josueamaya.pourline.backup.BackupManagerTest,dev.josueamaya.pourline.grinder.RealCatalogSeedTest`.
5. `./gradlew :app:lintDebug`: anotar los errores y los avisos.

Las cifras y los fallos previos van a la cabecera del plan. El único commit de F0 es el del merge.

### F1. Método V60 NEO

**Objetivo:** `BrewMethod.V60_NEO` en todas partes donde el spec lo pide, salvo el catálogo de recetas (F2) y la copia
(F4), el conjunto de métodos con gotero y el respaldo del rango de V60 (P4).

**Archivos:**

| Archivo | Cambio |
|---|---|
| `history/HistoryModels.kt` | `V60_NEO` tras `V60`; `DRIPPER_METHODS` y `BrewMethod.liftsDripper` (D1, D2). |
| `ui/history/HistoryFormatters.kt` | `BrewMethod.V60_NEO -> "V60 NEO"` en `fixedName`. |
| `recipe/share/RecipeShareBinary.kt` | `BrewMethod.V60_NEO to 10` en `methodCodes`. |
| `grinder/GrindCurve.kt` | `BrewMethod.V60_NEO to 2.25` en `METHOD_LEVELS`. |
| `grinder/GrindModels.kt` | `Grinder.rangeFor(method)` (D5). |
| `grinder/GrindConverter.kt` | `suggested` usa `grinder.rangeFor(it)`. |
| `ui/grinders/GrindRuler.kt` | El rango que dibuja la regla usa `grinder.rangeFor(it)`. |
| `app/src/main/assets/grinders/catalog.json` | `"V60_NEO"` copia de `"V60"` en los 11 molinos; `"version": 3` (D3). Se edita con un script de un solo uso en el scratchpad (no se commitea) y se comprueba con `git diff` que solo cambian esas líneas. |

**Tests:**

| Archivo | Casos |
|---|---|
| `test/.../history/HistoryModelsTest.kt` | `` `only V60, V60 NEO, Kalita Wave and Origami lift the dripper` ``: recorre `BrewMethod.entries`. |
| `test/.../recipe/share/RecipeShareCodecTest.kt` | `` `V60 NEO travels with method code 10` ``: ida y vuelta y `methodCode(V60_NEO) == 10`. `` `an unknown method code is corrupt` `` pasa a usar el código 11 (expectativa que cambia por el spec). |
| `test/.../grinder/GrinderCatalogFileTest.kt` | `theCatalogHoldsExactlyTheApprovedGrinders`: `version == 3`. `theFemobookA2HasTheApprovedScaleRanges…`: el mapa esperado gana `V60_NEO to GrindRange(50.0, 80.0)`. Nuevo `everyGrinderWithAV60RangeHasTheSameRangeForV60Neo`. |
| `test/.../grinder/GrindConverterTest.kt` | `` `a V60 NEO recipe suggests with the V60 range of a grinder without a V60 NEO range` ``. `` `a V60 NEO range of its own wins over the V60 one` ``. `` `other methods have no fallback` `` (por ejemplo, Kalita sin rango sigue sin sugerencia). |
| `test/.../grinder/GrindCardStateTest.kt` | `` `the card suggests the V60 setting for a V60 NEO recipe with an own grinder without that range` ``. |
| `test/.../grinder/MethodLevelsTest.kt` | Sin cambios: pasa con la entrada nueva. |
| `test/.../history/HistoryConvertersTest.kt` | Sin cambios: ya recorre `BrewMethod.entries`. |
| `androidTest/.../grinder/RealCatalogSeedTest.kt` | `catalogVersion == 3`. |

**Verificación:** `./gradlew :app:compileDebugKotlin`,
`./gradlew :app:testDebugUnitTest --tests "dev.josueamaya.pourline.history.HistoryModelsTest" --tests "dev.josueamaya.pourline.history.HistoryConvertersTest" --tests "dev.josueamaya.pourline.recipe.share.RecipeShareCodecTest" --tests "dev.josueamaya.pourline.grinder.GrinderCatalogFileTest" --tests "dev.josueamaya.pourline.grinder.MethodLevelsTest" --tests "dev.josueamaya.pourline.grinder.GrindConverterTest" --tests "dev.josueamaya.pourline.grinder.GrindCardStateTest" --tests "dev.josueamaya.pourline.grinder.GrindRulerModelTest"`
y, con la pantalla despierta,
`ANDROID_SERIAL=emulator-5556 ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=dev.josueamaya.pourline.grinder.RealCatalogSeedTest,dev.josueamaya.pourline.ui.grinders.GrinderEditScreenTest`
(la lista de rangos del editor gana una fila).

Commit sugerido: `feat(history): add the V60 NEO brew method`.

### F2. Catálogo de recetas

**Objetivo:** las 5 recetas NEO con `V60_NEO` y las herramientas del catálogo al día.

**Archivos:**

| Archivo | Cambio |
|---|---|
| `catalog/recipes.json` | Las 5 recetas a `"method": "V60_NEO"`; `"revision": 6` (D4). |
| `catalog/README.md` | `V60_NEO` en la lista de `method`; la sección «Cuándo subir `schemaVersion`» dice que un método nuevo no la sube: las versiones anteriores descartan solo esas recetas. |
| `scripts/catalog_recipe.py` | `"V60_NEO"` en `METHODS` y `METHOD_KEYWORDS["V60_NEO"]`. |
| `.claude/skills/receta-catalogo/SKILL.md` | La lista de métodos con `V60_NEO`; la V60 NEO deja de ser «`V60` con "V60 NEO" en el nombre». |

**Tests:**

| Archivo | Casos |
|---|---|
| `test/.../recipe/catalog/RecipeCatalogParserTest.kt` | `` `a V60_NEO recipe keeps its method` ``. |
| `test/.../recipe/catalog/RecipeCatalogFileTest.kt` | `` `the five NEO recipes use the V60 NEO method` ``: por clave. El resto (`the repository catalog is valid in both languages`, proporción de tueste, redacción) sin cambios. |
| `test/.../recipe/catalog/CatalogFilterTest.kt` | `` `V60 NEO is offered after V60 when the catalog has it` ``. |

**Verificación:** `python3 scripts/catalog_recipe.py summary V60_NEO` lista las 5 recetas y
`python3 scripts/catalog_recipe.py summary V60` ya no las incluye;
`./gradlew :app:testDebugUnitTest --tests "dev.josueamaya.pourline.recipe.catalog.*"`.

Commit sugerido: `feat(catalog): move the NEO recipes to the V60 NEO method`.

### F3. Modelo e historial

**Objetivo:** el motivo de fin nuevo, la bebida en el resumen y en Room 9, y su escritura desde la edición.

**Archivos:**

| Archivo | Cambio |
|---|---|
| `brew/BrewModels.kt` | `FinishReason.DRIPPER_LIFTED`; `BrewSummary.beverageG` (D6, D7). |
| `brew/BrewSummaryCalculator.kt` | Parámetro `beverageG` (D7). |
| `ui/scale/BrewSummaryCard.kt` | `FinishReason.DRIPPER_LIFTED -> R.string.brew_reason_dripper_lifted`. |
| `history/BrewEntities.kt` | `BrewEntity.beverageG` (D8). |
| `history/Migrations.kt` | `MIGRATION_8_9`. |
| `history/HistoryDatabase.kt` | `VERSION = 9`, KDoc, `historyMigrations(texts)` y su uso en la construcción. |
| `history/BrewDao.kt` | `updateBeverage` y `applyEdit` (D9). |
| `history/BrewRepository.kt` | `brewEntity` y `toRecord` con la bebida; `updateEdit` (D9). |
| `app/schemas/dev.josueamaya.pourline.history.HistoryDatabase/9.json` | Nuevo, generado por Room. |
| `res/values*/strings.xml` | `brew_reason_dripper_lifted`. |

**Tests:**

| Archivo | Casos |
|---|---|
| `test/.../brew/BrewSummaryCalculatorTest.kt` | `` `the beverage goes to the summary and is null by default` ``. |
| `test/.../history/BrewRepositoryMappingTest.kt` | `` `the beverage goes from the finished brew to the entity and back to the summary` ``; `` `a dripper lifted brew keeps its reason` ``. |
| `androidTest/.../history/HistoryMigrationTest.kt` | Nuevo `migrates8To9AddsTheBeverageAsNull` (una fila de v8 queda con `beverageG` `NULL` y el esquema se valida). `aFreshInstallIsCreatedAtVersion8WithoutRecipes` pasa a `…Version9…` y `migrates1To8ThenRoomReadsEverything` a `migrates1To9ThenRoomReadsEverything` (expectativas que cambian por el spec). Las siete llamadas a `addMigrations` usan `*historyMigrations(texts)`. |
| `androidTest/.../history/BrewDaoTest.kt` | `applyEditWritesAndClearsTheBeverageWithTheDetails`; `applyDetailsKeepsTheBeverage`; `aDripperLiftedBrewStoresItsReasonAndBeverage`. |

**Verificación:** `./gradlew :app:compileDebugKotlin` y comprobar que existe `9.json` y que `8.json` no cambia
(`git status app/schemas`);
`./gradlew :app:testDebugUnitTest --tests "dev.josueamaya.pourline.brew.BrewSummaryCalculatorTest" --tests "dev.josueamaya.pourline.brew.TimedSessionTest" --tests "dev.josueamaya.pourline.history.*"`
y, con la pantalla despierta,
`ANDROID_SERIAL=emulator-5556 ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=dev.josueamaya.pourline.history.HistoryMigrationTest,dev.josueamaya.pourline.history.BrewDaoTest`.

Commit sugerido: `feat(history): store the beverage weight of a brew`.

### F4. Copia de seguridad

**Objetivo:** la bebida y `V60_NEO` viajan en la copia, con el formato 3.

**Archivos:**

| Archivo | Cambio |
|---|---|
| `backup/BackupDtos.kt` | `BrewDto.beverageG: Double? = null` (D10). |
| `backup/BackupMapping.kt` | `toDto` y `toEntity` de `BrewEntity` con `beverageG`. |
| `backup/BackupFormat.kt` | `FORMAT_VERSION = 3` y su KDoc. |

**Tests:**

| Archivo | Casos |
|---|---|
| `test/.../backup/BackupFixtures.kt` | `fullRows`: una preparación con `beverageG = 238.4` y `method = V60_NEO`, y un rango de molino `V60_NEO`. |
| `test/.../backup/BackupFormatTest.kt` | `FORMAT_VERSION == 3` (expectativa que cambia por el spec). |
| `test/.../backup/BackupMappingTest.kt` | `` `the beverage and the V60 NEO method round trip` ``. `every table round trips…` cubre las filas nuevas. |
| `test/.../backup/BackupArchiveTest.kt` | Nuevo `` `a format 2 backup without the beverage is read with null` ``. Si `a format 1 backup without the new fields…` filtra claves con `newKeys`, se añade `beverageG`. `a newer format is rejected…` sigue con `FORMAT_VERSION + 1`. |
| `androidTest/.../backup/BackupTestData.kt` | Igual que `BackupFixtures`. `BackupManagerTest` (sin casos nuevos) comprueba la ida y vuelta en el dispositivo. |

**Verificación:** `./gradlew :app:testDebugUnitTest --tests "dev.josueamaya.pourline.backup.*"` y, con la pantalla
despierta,
`ANDROID_SERIAL=emulator-5556 ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=dev.josueamaya.pourline.backup.BackupManagerTest`.

Commit sugerido: `feat(backup): export and import the beverage weight in format 3`.

### F5. Detección del levantamiento en `BrewSession`

**Objetivo:** las reglas del §3.3 y el §3.4 en la máquina pura, con el log de calibración.

**Archivos:**

| Archivo | Cambio |
|---|---|
| `brew/BrewConfig.kt` | `liftDropShare`, `liftStableMs`, `liftToleranceG` (D19). |
| `brew/BrewModels.kt` | `LiftOutcome` y `LiftEvent` (D27). |
| `brew/BrewSession.kt` | Constructor con `onLift`; `setDripper`, `addTareOffset`; estado privado (`dripperG`, `tareOffsetG: Double?`, ventana y valor de la referencia, candidata con `startMs`, `waterBeforeG` y su ventana, `suppressPours`); la detección al principio de `appendSample` (D20–D23); `onTared` (D19); `onTick` (D25); `finishWith` con `keepUntilMs` y `beverageG` y la pausa del temporizador (D24); `beginActive` inicia la referencia en `baselineG`; `reset()` lo borra. |

**Tests:**

| Archivo | Casos |
|---|---|
| `test/.../brew/BrewTestFixtures.kt` | `FakeScale(…, onLift: (LiftEvent) -> Unit = {})`; `fun lift(grams: Double)` (resta de `grossG`) y `fun setDripper(dripperG: Double?, doseG: Double? = null)`. |
| `test/.../brew/BrewSessionTest.kt` | Escenario base: tara con la jarra, gotero 100 g y dosis 15 g (lectura 115), vertido de 250 g, 3 s quieto, `lift(145)` y 2,1 s quieto (lectura 220). `` `with the dripper a drop of 70 percent held 2 s ends the brew as dripper lifted` `` (motivo, `beverageG == 220.0`, `totalTimeMs` = `tMs` de la primera lectura tras la caída). `` `the curve has no samples from the lift on and the water is the one before it` ``. `` `the brew ends within liftStableMs plus one reading of the drop` ``. `` `a drop under 70 percent of dripper and dose is not a lift` ``. `` `without a dose the threshold uses only the dripper` ``. `` `a dripper put back before 2 s cancels the lift and opens no pour` ``. `` `a drop whose reading is above the poured water is discarded and the brew goes on` `` (vertido de 50 g y `lift(98)`). `` `lifting jug and dripper together gives invalid readings and no lift` ``. `` `out of range readings after the drop restart the stable window` ``. `` `a tare while armed adds the reading before it to the beverage` `` (tara con lectura 115: bebida = 105 + 115 = 220). `` `a tare during the pour adds the reading before it to the beverage` ``. `` `two tares add up their offsets` ``. `` `a tare during the brew is not a lift` ``. `` `with a second tare and no dose the beverage is still the reading plus the offset` `` (D26). `` `a tare without a valid reading before it ends the brew without beverage` `` (D26). `` `the drop threshold ignores the tare offset` ``. `` `with the dripper the brew does not end by inactivity` ``. `` `without the dripper inactivity ends the brew as before` ``. `` `max duration still ends a brew with the dripper` ``. `` `no lift is detected while armed` ``. `` `a dripper lifted brew pauses the running timer` ``. `` `reset and setDripper forget the tare offset` ``. `` `the lift reports candidate, returned, invalid and confirmed events` ``. Los casos existentes no cambian. |

**Verificación:**
`./gradlew :app:testDebugUnitTest --tests "dev.josueamaya.pourline.brew.BrewSessionTest" --tests "dev.josueamaya.pourline.brew.BrewSummaryCalculatorTest" --tests "dev.josueamaya.pourline.brew.StabilityTest" --tests "dev.josueamaya.pourline.session.ScaleSessionManager*"`
(el gestor aún no llama a `setDripper`: sus tests no cambian).

Commit sugerido: `feat(brew): end the brew when the dripper is lifted`.

### F6. `PrepFlow` con gotero y numeración de los pasos

**Objetivo:** los pasos del §3.2 en la máquina pura, con la numeración desde `PrepState` y lo mínimo de interfaz para
que compile. El gestor aún no activa el flujo.

**Archivos:**

| Archivo | Cambio |
|---|---|
| `session/PrepFlow.kt` | `PrepStep.DRIPPER`; `PrepState` con los campos y getters de D11; `PrepConfig.minDripperG`; `PrepEffect.SetDripper` (D17); `PrepFlow(…, dripperFlow)` (D12) con D13–D16 y D18; base de la dosis y última lectura válida privadas. El KDoc de la clase describe los dos flujos. |
| `session/ScaleSessionManager.kt` | `applyPrep`: rama `is PrepEffect.SetDripper` con `session.setDripper` y `session.addTareOffset` (D17). `startSession` aún crea `PrepFlow(objective)`. |
| `session/BrewKeepAlive.kt` | `BrewNotice.prepStepNumber` (D30). |
| `session/BrewService.kt` | `prep_step_label` con `prepStepNumber`; `PrepStep.DRIPPER -> R.string.prep_step_dripper`. |
| `ui/session/SessionScreen.kt` | `stepNumber = prep.stepNumber`; `PrepStepper(prep.steps, prep.step)`; ramas `DRIPPER` en el título, la instrucción, el contenido (barra) y `PrepButtons` (D31); paso 1 con `prep_instruction_tare_jug` si `prep.dripperFlow` (D32). |
| `res/values*/strings.xml` | `prep_step_dripper`, `prep_instruction_tare_jug`, `prep_instruction_dripper`. |

**Tests:**

| Archivo | Casos |
|---|---|
| `test/.../session/PrepFlowTest.kt` | Helpers `dripperFlow(objective = 15.0)`, `toDripperStep()`, `toDripperDoseStep(dripper = 100.0)`. `` `the classic flow keeps its steps and numbers` ``. `` `the dripper flow goes tare, dripper, dose and pour with numbers 1 to 4` ``. `` `the dripper is captured after 2 stable seconds at 10 g or more` ``. `` `a stable weight under 10 g is not a dripper` ``. `` `capture now in the dripper step takes the current weight` ``. `` `skipping the dripper uses the current weight as the base and captures no dripper` ``. `` `the dose is the stable increase over the dripper and arms without a second tare` `` (`[SetDose(15.0), SetDripper(100.0, 0.0), Arm]`). `` `capture now in the dose step subtracts the dripper` ``. `` `skipping the dose arms without dose` ``. `` `a known dose is recaptured as the increase when it differs by more than 0_3 g` `` y `` `…and kept when it does not` `` (§6 Q2). `` `with a known dose skip keeps it and arms` ``. `` `in the pour step the dose is recaptured up to 150 percent` ``. `` `a tare in the dose step moves the base and the offset by the reading before it` `` (tara con 105 g encima tras un gotero de 100: la dosis sigue siendo el aumento y `SetDripper(100.0, 105.0)`). `` `a tare in the dripper step adds to the offset and restarts the window` ``. `` `a tare without a valid reading before it leaves the offset unknown` `` (`SetDripper(…, null)`). `` `a tare in the pour step stops the recapture and adds nothing` ``. `` `a disconnection goes back to tare, forgets the dripper and keeps the dose` ``. Los casos existentes no cambian (flujo clásico por defecto). |
| `test/.../session/BrewKeepAliveTest.kt` | `` `the notice carries the step number of the flow` `` (`DOSE` es 2 en el clásico y 3 con gotero). |

**Verificación:** `./gradlew :app:compileDebugKotlin`,
`./gradlew :app:testDebugUnitTest --tests "dev.josueamaya.pourline.session.PrepFlowTest" --tests "dev.josueamaya.pourline.session.BrewKeepAliveTest" --tests "dev.josueamaya.pourline.session.ScaleSessionManager*"`
y `./gradlew :app:lintDebug`.

Commit sugerido: `feat(session): weigh the dripper before the dose without a second tare`.

### F7. Gestor

**Objetivo:** activar el flujo con gotero por método, armar la sesión con el gotero, recapturar tras armar y
registrar el log de calibración.

**Archivos:**

| Archivo | Cambio |
|---|---|
| `session/ScaleSessionManager.kt` | `startSession` con `dripperFlow` (D12); `prepEffects` en `POUR` mientras `Armed` (D15); `BrewSession(onLift = …)` y `LIFT_TAG = "BrewLift"` (D27, D28). |
| `test/.../session/ScaleTestFakes.kt` | `beginArmedSession` consciente del flujo (D38). |
| `test/.../session/ScaleSessionManagerSessionTest.kt` | `armed()` consciente del flujo. |
| `test/.../session/ScaleSessionManagerCountdownTest.kt` | `armedWithScale()` consciente del flujo. |

**Tests:**

| Archivo | Casos |
|---|---|
| `test/.../session/ScaleSessionManagerDripperTest.kt` (nuevo) | Con `targets.putRecipe(1, v60Classic().copy(method = …))`, como `selectRecipe()` en `ScaleSessionManagerSessionTest`. `` `a recipe with V60, V60 NEO, Kalita Wave or Origami opens the dripper steps` ``. `` `another method or a free session keeps the classic steps` ``. `` `capturing the dose arms the session with the dripper and the dose` ``. `` `a pour and a lift end the brew as dripper lifted and the saved brew keeps the beverage` `` (pesos por la conexión falsa y `advanceTimeBy`). `` `with the dripper the tick does not end the brew by inactivity` ``. `` `skipping the dripper leaves inactivity as before` ``. `` `the dose is recaptured in the pour step until the brew starts` ``. `` `a tare frame in the dose step reaches the session as a tare offset` `` (el `Tared` en `DOSE` va a `PrepFlow` y no a la `BrewSession`, que lo recibe por `SetDripper`; uno en `POUR` lo recibe solo la `BrewSession`). `` `a disconnection in the prep steps forgets the dripper` ``. |

**Verificación:**
`./gradlew :app:testDebugUnitTest --tests "dev.josueamaya.pourline.session.ScaleSessionManager*" --tests "dev.josueamaya.pourline.session.PrepFlowTest" --tests "dev.josueamaya.pourline.brew.BrewSessionTest"`.
Todos los `ScaleSessionManager*Test` existentes siguen en verde con los helpers nuevos y sin cambiar sus expectativas.

Commit sugerido: `feat(session): use the dripper steps for V60, V60 NEO, Kalita and Origami`.

### F8. Báscula simulada

**Objetivo:** simular el levantamiento (§3.8) para los tests y las pruebas sin la DOT.

**Archivos:**

| Archivo | Cambio |
|---|---|
| `sim/SimulatedScaleConnection.kt` | `suspend fun liftDripper(grams: Double)` (D29). |
| `sim/SimulatedLift.kt` (nuevo) | `simulatedLiftGrams(dripperG, doseG)`. |
| `session/ScaleSessionManager.kt` | `fun simulateLiftDripper()`, junto a `simulateAdd`. |
| `ui/session/SessionOptionsSheet.kt` | `SimulationActions.onLiftDripper` y el botón `sim_lift_dripper` (D35). |
| `ui/session/SessionScreen.kt` | Pasa `onLiftDripper` con gotero capturado y sesión `Active`. |
| `res/values*/strings.xml` | `sim_lift_dripper`. |

**Tests:**

| Archivo | Casos |
|---|---|
| `test/.../sim/SimulatedLiftTest.kt` (nuevo) | Con el patrón de `SimulatedScaleDeviceTest`. `` `lifting the dripper lowers the net weight by the given grams and it stays there` ``. `` `the simulated lift is the dripper plus three times the dose` `` (y sin dosis, solo el gotero). |

**Verificación:** `./gradlew :app:compileDebugKotlin` y
`./gradlew :app:testDebugUnitTest --tests "dev.josueamaya.pourline.sim.*"`.

Commit sugerido: `feat(sim): simulate lifting the dripper`.

### F9. Interfaz de la sesión

**Objetivo:** el resto de la interfaz del §3.7 en la sesión y el resumen, y los tests instrumentados de la sesión.

**Archivos:**

| Archivo | Cambio |
|---|---|
| `ui/session/SessionScreen.kt` | Línea del gotero en `DOSE` y `POUR`; paso 3 con dosis conocida y botón «Saltar»; paso 4 con gotero y dosis (D31, D32). |
| `ui/session/SessionSummary.kt` | Línea `summary_beverage` (D33). |
| `ui/scale/BrewSummaryCard.kt` | `AntStatistic` de la bebida (D33). |
| `res/values*/strings.xml` | `prep_dripper_value`, `summary_beverage`, `brew_summary_beverage`; `tour_session_prep_stepper_body` y `weigh_beans_footnote` cambian (D34). |
| `androidTest/.../ui/session/SessionDriver.kt` | `tareToDose()` y `reachPourStep(dose, dripper)` (D38). |
| `androidTest/.../ui/session/SessionScreenTest.kt` | `classicRecipe()` y los cambios de D39. |
| `androidTest/.../ui/TabsNavigationTest.kt` | `tareToDose()` (D39). |
| `androidTest/.../ui/session/SessionScreenshotCapture.kt` | Recorrido con gotero (D39). |

**Tests:**

| Archivo | Casos |
|---|---|
| `androidTest/.../ui/session/DripperFlowTest.kt` (nuevo) | `aV60RecipeShowsTareDripperDoseAndPour`: «Step 1 of 4» con «Place the carafe and tare»; tara; «Step 2 of 4 · Dripper»; `addWeight(100.0)`; paso 3 con «Dripper: 100 g»; `addWeight(15.0)`; paso 4 sin pasar por `TARE_FOR_POUR`; `prep.dripperG == 100.0` y dosis 15. `captureNowAndSkipWorkInTheDripperStep`. `aChemexRecipeKeepsTheClassicSteps`. `liftingTheDripperEndsTheBrewWithTheBeverage` (Experto): `reachPourStep(dose = 15.0, dripper = 100.0)`, «Empezar timer», `addWeight(150.0)`, 3 s, «Levantar gotero» desde el menú; en ≤ 5 s el resumen con «Beverage: 120 g» y «Dripper lifted», y la preparación guardada con `beverageG` 120 ± 0,1 y `DRIPPER_LIFTED`. `theLiftButtonOnlyShowsWithACapturedDripper`. |
| `androidTest/.../ui/session/SessionScreenTest.kt` | Los casos de D39 en verde con sus expectativas. |

**Verificación:** `./gradlew :app:compileDebugKotlin`, `./gradlew :app:lintDebug` y, con la pantalla despierta,
`ANDROID_SERIAL=emulator-5556 ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=dev.josueamaya.pourline.ui.session.DripperFlowTest,dev.josueamaya.pourline.ui.session.SessionScreenTest,dev.josueamaya.pourline.ui.TabsNavigationTest,dev.josueamaya.pourline.ui.tour.SessionTourTest,dev.josueamaya.pourline.ui.prepare.PrepareCoffeeTest,dev.josueamaya.pourline.ui.session.GrindBrewFlowTest,dev.josueamaya.pourline.ui.session.NewUserJourneyTest,dev.josueamaya.pourline.ui.session.CountdownSessionTest`
(todos usan `SessionDriver` o la receta V60 sembrada).

Commit sugerido: `feat(session): show the dripper step and the beverage weight`.

### F10. Historial

**Objetivo:** la bebida en el detalle (Básico, Experto y sin báscula) y su edición (§3.7, US-6).

**Archivos:**

| Archivo | Cambio |
|---|---|
| `ui/history/BrewFactsCard.kt` | Fila `beverage` (D36). |
| `ui/history/BrewEditForm.kt` | `beverage`, `beverageInvalid`, `beverageG()`, `isValid` y `from(…, beverageG)` (D37). |
| `ui/history/BrewEditViewModel.kt` | Carga `entity.beverageG`; `save()` con `repository.updateEdit`. |
| `ui/history/BrewEditScreen.kt` | Campo y error (D37). |
| `res/values*/strings.xml` | `brew_edit_beverage` y `brew_edit_beverage_error`. |

**Tests:**

| Archivo | Casos |
|---|---|
| `test/.../ui/history/BrewEditFormTest.kt` | `` `an empty beverage is valid and saves null` ``. `` `the beverage takes more than 0 and up to 1000 g with one decimal` ``. `` `the beverage loads with one decimal` ``. `` `changing the beverage makes the form dirty` ``. |
| `androidTest/.../ui/history/BrewEditScreenTest.kt` | `theBeverageIsLoadedEditedAndCleared` (con báscula). `aScalelessBrewAlsoEditsTheBeverage`. `anInvalidBeverageShowsTheErrorAndDisablesSave`. `theMethodSelectorOffersTheNewMethodsAndSavesTheChosenOne` también elige «V60 NEO». |
| `androidTest/.../ui/history/BrewDetailScreenTest.kt` | `theBeverageShowsInTheFactsInBasicAndInTheSummaryInExpert`; `withoutBeverageThereIsNoBeverageRow`; `aDripperLiftedBrewShowsItsReasonInExpert`. |

**Verificación:**
`./gradlew :app:testDebugUnitTest --tests "dev.josueamaya.pourline.ui.history.BrewEditFormTest"`,
`./gradlew :app:lintDebug` y, con la pantalla despierta,
`ANDROID_SERIAL=emulator-5556 ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=dev.josueamaya.pourline.ui.history.BrewEditScreenTest,dev.josueamaya.pourline.ui.history.BrewDetailScreenTest`.

Commit sugerido: `feat(history): show and edit the beverage weight`.

### F11. Verificación

Los pasos del §7. La prueba con la DOT (§7.5) la hace el usuario y no bloquea el "terminado" del código; sus
resultados pueden traer un commit de calibración aparte. **Aviso (P5):** la rama se fusiona a `develop` justo antes de
publicar `v1.0.0-alpha.5`, no al terminar F11 (§7.6).

## 3.1 Cadenas nuevas (`values` / `values-en`)

| Clave | Español | Inglés | Fase |
|---|---|---|---|
| `brew_reason_dripper_lifted` | Gotero levantado | Dripper lifted | F3 |
| `prep_step_dripper` | Gotero | Dripper | F6 |
| `prep_instruction_tare_jug` | Pon la jarra y tara | Place the carafe and tare | F6 |
| `prep_instruction_dripper` | Pon el gotero con el filtro enjuagado | Place the dripper with the rinsed filter | F6 |
| `sim_lift_dripper` | Levantar gotero | Lift dripper | F8 |
| `prep_dripper_value` | Gotero: %1$s | Dripper: %1$s | F9 |
| `summary_beverage` | Bebida: %1$s | Beverage: %1$s | F9 |
| `brew_summary_beverage` | Bebida | Beverage | F9 |
| `brew_edit_beverage` | Bebida (g) | Beverage (g) | F10 |
| `brew_edit_beverage_error` | Más de 0 y hasta 1000 g, con un decimal como máximo. | Above 0 and up to 1000 g, with at most one decimal. | F10 |

Cambian (F9):

| Clave | Español | Inglés |
|---|---|---|
| `tour_session_prep_stepper_body` | Cuatro pasos antes de verter. Cada uno avanza solo al tarar o al detectar el peso. | Four steps before you pour. Each one moves on by itself when you tare or when it detects the weight. |
| `weigh_beans_footnote` | Lo que peses pasa a ser la dosis de Preparar. En la sesión, cuando te pida el café molido, añádelo y la app tomará su peso. | What you weigh becomes the Prepare dose. In the session, when it asks for the ground coffee, add it and the app will take its weight. |

`brew_edit_beverage_error` copia el texto de `brew_edit_water_error` en los dos idiomas. «V60 NEO» no es una cadena:
va en `fixedName` (D2).

## 4. Trazabilidad con el §5 del spec

| Criterio | Fase | Prueba |
|---|---|---|
| Con un método del alcance, los pasos son Tara (jarra) → Gotero → Dosis → Vertido, sin segunda tara; con otro método o sin método, los de hoy | F6, F7, F9 | `PrepFlowTest` (`the classic flow keeps…`, `the dripper flow goes…`), `ScaleSessionManagerDripperTest` (`a recipe with V60, V60 NEO…`, `another method or a free session…`), `DripperFlowTest` (`aV60RecipeShowsTareDripperDoseAndPour`, `aChemexRecipeKeepsTheClassicSteps`) |
| `PrepFlow` captura el gotero (2 s, ≥ 10 g) y la dosis como aumento; «Capturar ahora» y «Saltar» en el paso del gotero | F6, F9 | `PrepFlowTest` (`the dripper is captured…`, `…under 10 g…`, `capture now in the dripper step…`, `skipping the dripper…`, `the dose is the stable increase…`) y `DripperFlowTest.captureNowAndSkipWorkInTheDripperStep` |
| `BrewSession` termina con `DRIPPER_LIFTED` ante una caída ≥ 70 % estable 2 s; `totalTimeMs` = caída; `beverageG` = lectura estable | F5, F7 | `BrewSessionTest` (`with the dripper a drop of 70 percent…`, `the curve has no samples…`, `the brew ends within…`) y `ScaleSessionManagerDripperTest.a pour and a lift end the brew…` |
| Una caída revertida antes de 2 s, o con bebida ≤ 0 o mayor que el agua, no termina | F5 | `BrewSessionTest` (`a dripper put back…`, `a drop whose reading is above the poured water…`, `lifting jug and dripper together…`, `out of range readings…`) |
| Con gotero no termina por inactividad; sin gotero, como hoy | F5, F7 | `BrewSessionTest` (`…does not end by inactivity`, `without the dripper inactivity…`, `max duration still…`) y `ScaleSessionManagerDripperTest` (`with the dripper the tick…`, `skipping the dripper leaves inactivity…`) |
| Con una segunda tara, la bebida suma la lectura válida previa a cada tara (criterio revisado con P2); sin lectura previa, `beverageG = null` | F5, F6, F7 | `BrewSessionTest` (`a tare while armed adds…`, `a tare during the pour adds…`, `two tares add up…`, `with a second tare and no dose the beverage is still…`, `a tare without a valid reading before it…`, `the drop threshold ignores the tare offset`), `PrepFlowTest` (`a tare in the dose step moves the base and the offset…`, `a tare in the dripper step adds to the offset…`, `a tare without a valid reading before it leaves the offset unknown`, `a tare in the pour step stops the recapture…`) y `ScaleSessionManagerDripperTest.a tare frame in the dose step reaches the session as a tare offset` |
| `beverageG` en `BrewEntity` (migración 8 → 9 probada), en el resumen, en el detalle y editable o vaciable | F3, F9, F10 | `HistoryMigrationTest.migrates8To9…`, `BrewRepositoryMappingTest`, `BrewDaoTest.applyEdit…`, `DripperFlowTest.liftingTheDripper…`, `BrewDetailScreenTest.theBeverageShows…`, `BrewEditScreenTest.theBeverageIsLoadedEditedAndCleared`, `BrewEditFormTest` |
| La copia exporta e importa `beverageG` y `V60_NEO`; una copia antigua se importa con `null` | F4 | `BackupMappingTest.the beverage and the V60 NEO method round trip`, `BackupArchiveTest.a format 2 backup without the beverage…`, `BackupManagerTest` |
| `V60_NEO` en los selectores, los filtros, el QR 10 y el rango de V60 (con respaldo de V60 en los molinos propios, P4); las 5 recetas NEO con `V60_NEO` | F1, F2, F10 | `HistoryModelsTest`, `RecipeShareCodecTest.V60 NEO travels…`, `GrinderCatalogFileTest.everyGrinderWithAV60Range…`, `GrindConverterTest` (`a V60 NEO recipe suggests with the V60 range…`, `a V60 NEO range of its own wins…`), `GrindCardStateTest.the card suggests the V60 setting…`, `MethodLevelsTest`, `RecipeCatalogFileTest.the five NEO recipes…`, `CatalogFilterTest.V60 NEO is offered…`, `BrewEditScreenTest.theMethodSelectorOffers…`; filtros del historial y de molinos en el E2E (§7.4) |
| La báscula simulada simula el levantamiento | F8, F9 | `SimulatedLiftTest` y `DripperFlowTest.liftingTheDripper…` |
| Tests JVM en verde: `PrepFlow`, `BrewSession`, migración y mapeo, backup, `RecipeShareBinary` y `RecipeCatalogParser` con `V60_NEO` | F1–F8, F10 | §7.1 |
| Tests instrumentados de la sesión con el paso del gotero, solo los del spec | F9 | `DripperFlowTest` y las clases de F9; §7.1 |
| Lint limpio | Todas, F11 | `:app:lintDebug` (§7.2) |
| Verificación manual con la DOT: bebida ±1 g y fin ≤ 3 s tras levantar | F5 (log), F11 | §7.5, la hace el usuario |
| (§3.2) Desconexión: vuelve a `TARE` y borra el gotero | F6, F7 | `PrepFlowTest.a disconnection goes back to tare…` y `ScaleSessionManagerDripperTest.a disconnection in the prep steps…` |
| (§3.7) Texto del recorrido sin segunda tara | F9 | §3.1; `SessionTourTest` en verde |
| (§6 Q1) Calibración | F5 (log), F11 | §7.5, pasos 3 y 9 |

## 5. Riesgos

| ID | Riesgo | Mitigación |
|---|---|---|
| R1 | Levantar el gotero justo después de verter, antes de que haya una referencia estable con el nivel final: la caída no llega al 70 % y la sesión no termina. Como no hay fin por inactividad, sigue hasta «Terminar» o los 15 min. | La referencia empieza en la línea base (D20). La instrucción y la experiencia normal (esperar el drawdown) lo evitan. Paso 6 del §7.5; si pasa a menudo, se acorta `liftStableMs` para la referencia en la calibración. |
| R2 | Ruido de la DOT durante el drawdown (gotas que caen en la jarra) por encima de 0,3 g: la referencia no se fija o la ventana tras la caída no se cumple. | Log `REFERENCE` y `CANDIDATE` (D27). Se calibra `liftToleranceG` con los datos del §7.5, en un commit aparte. |
| R3 | La confirmación tarda más de 3 s (2 s de ventana más el gesto de levantar y la latencia BLE). | Se mide con las marcas de tiempo del log entre `CANDIDATE` y `CONFIRMED` (§7.5 paso 3). Si no cumple, se baja `liftStableMs` tras ver la estabilidad real. |
| R4 | Vertido fantasma al devolver el gotero. | `suppressPours` hasta que el flujo baje del umbral (D22); `BrewSessionTest.a dripper put back…`. |
| R5 | Falso levantamiento: un golpe a la báscula o apoyarse en el gotero. | Hace falta una caída ≥ 70 % de gotero + dosis, 2 s estable y una bebida entre 0 y el agua vertida (D23). |
| R6 | «Capturar ahora» o una pausa al echar el café capturan una dosis parcial y arman la sesión. | Recaptura en el paso 4 mientras la sesión está armada (D15). |
| R7 | Con el gotero saltado y puesto después, el paso 3 toma el gotero como dosis (no hay tope en la primera captura, como hoy). | La instrucción del paso 3 pide el café; el usuario saltó el paso a propósito. Se acepta. |
| R8 | Los tests existentes que usan las recetas V60 sembradas se rompen. | Helpers conscientes del flujo y receta Chemex para el flujo clásico (D38 y D39); F7 y F9 ejecutan esas clases. |
| R9 | El catálogo se publica desde `develop`: al fusionar, las versiones hasta `v1.0.0-alpha.4` descartan las 5 recetas NEO y una preparación o copia que apunte a una de ellas queda con el origen borrado. | Es la compatibilidad aceptada en el §3.6. Se fusiona a `develop` justo antes de publicar `v1.0.0-alpha.5` (P5, §7.6). |
| R10 | La migración 8 → 9 falla en un dispositivo con datos. | `MigrationTestHelper` con el esquema 9 exportado; en el móvil del usuario, exportar una copia antes de instalar (§7.5, paso 0). |
| R11 | Una versión anterior de la app rechaza las copias nuevas (`NEWER_FORMAT`). | Es la regla de SPEC-011 §3.8 y el mensaje es claro. |
| R12 | Una segunda tara con la DOT no llega a la sesión: la tara de la app recibe un `Ack` y la DOT no tiene botones. Ese camino solo se prueba en JVM. Además, si una báscula notifica `Tared` después de mandar ya una lectura en cero, la lectura previa es 0 y el offset sale corto. | Aceptado (P1): no hay «Tarar» en los pasos 3 y 4 y la segunda tara es solo una defensa. Es la misma suposición que ya hace `BrewSession` al corregir `baselineG` en `ACTIVE`. |
| R13 | Con segunda tara y una lectura previa a la tara mayor que la bebida, la lectura tras levantar es negativa (`valid = false`) y no se detecta. | Es lo que dice el §4 del spec. La sesión termina con «Terminar» o a los 15 min. |
| R14 | La pantalla del emulador se duerme o el `en-US` rompe comparaciones de textos. | `KEYCODE_WAKEUP` y `svc power stayon true` (§3); `testTag` y `getString`. |
| R15 | F10 choca con el arreglo de `BrewEditForm` que ya está en `develop` y no en la rama. | F0 trae `develop` con un merge (P6). |

## 6. Preguntas para el usuario

Todas respondidas por el usuario el 2026-12-04. Las decisiones ya están en este plan; el usuario actualiza el spec con
las mismas.

| Pregunta | Respuesta | Dónde queda |
|---|---|---|
| P1. «Tarar» en los pasos 3 y 4 (el §3.2 lo nombra, pero no existe; la DOT no tiene botones y la tara de la app recibe un `Ack`). | No se añade el botón. La segunda tara solo llega por `Tared` y es solo una defensa. | §1.3 #1; D16, D19; R12 |
| P2. Fórmula de la segunda tara (`lectura + gotero + dosis` falla si se tara antes del café o durante el vertido). | Se adopta la alternativa: un `tareOffsetG` acumulado con la última lectura válida antes de cada `Tared` desde la tara de la jarra; `bebida = media + tareOffsetG`. En `PrepFlow`, `base -= lectura previa`. El umbral de la caída sigue siendo gotero + dosis (o solo el gotero). Con segunda tara y sin dosis la bebida se calcula; `beverageG = null` solo sin lectura previa válida. `markExtraTare()` pasa a `addTareOffset(grams)` y `SetDripper` lleva `tareOffsetG`. | §1.3 #2; D11, D14–D17, D19, D23, D26; F5, F6, F7; §4; R12, R13 |
| P3. Ajuste al objetivo con el drawdown en el tiempo total. | No se toca `BrewFit`. | — |
| P4. Molinos propios sin rango `V60_NEO`. | Usan el rango de `V60` como respaldo. | D5; F1 (`Grinder.rangeFor`, `GrindConverter`, `GrindRuler`); §4; §7.4 paso 10 |
| P5. Publicación del catálogo y versiones ≤ `v1.0.0-alpha.4`. | Se fusiona a `develop` justo antes de publicar `v1.0.0-alpha.5`. | R9; §7.6 |
| P6. Arreglo `47005e2` de `BrewEditForm` en `develop` y no en la rama. | F0 trae `develop` a la rama con un merge. | F0 paso 1; R15 |

## 7. Verificación final

### 7.1 Clases afectadas

JVM (`./gradlew :app:testDebugUnitTest --tests …`):

- Nuevas: `session.ScaleSessionManagerDripperTest` y `sim.SimulatedLiftTest`.
- Con casos nuevos o expectativas que cambian: `brew.BrewSessionTest`, `brew.BrewSummaryCalculatorTest`,
  `session.PrepFlowTest`, `session.BrewKeepAliveTest`, `history.HistoryModelsTest`,
  `history.BrewRepositoryMappingTest`, `backup.BackupFormatTest`, `backup.BackupMappingTest`,
  `backup.BackupArchiveTest`, `recipe.share.RecipeShareCodecTest`, `recipe.catalog.RecipeCatalogParserTest`,
  `recipe.catalog.RecipeCatalogFileTest`, `recipe.catalog.CatalogFilterTest`, `grinder.GrinderCatalogFileTest`,
  `grinder.GrindConverterTest`, `grinder.GrindCardStateTest` y `ui.history.BrewEditFormTest`.
- Que deben seguir en verde porque sus clases o helpers cambian: `session.ScaleSessionManager*` (todas),
  `history.HistoryConvertersTest`, `grinder.MethodLevelsTest`, `grinder.GrindRulerModelTest`, `brew.TimedSessionTest`,
  `brew.StabilityTest`, `backup.*` y `sim.*`.

Instrumentados (`ANDROID_SERIAL=emulator-5556`, con la pantalla despierta, en una sola orden con
`-Pandroid.testInstrumentationRunnerArguments.class=…`): `ui.session.DripperFlowTest`, `ui.session.SessionScreenTest`,
`ui.TabsNavigationTest`, `ui.tour.SessionTourTest`, `ui.prepare.PrepareCoffeeTest`, `ui.session.GrindBrewFlowTest`,
`ui.session.NewUserJourneyTest`, `ui.session.CountdownSessionTest`, `history.HistoryMigrationTest`,
`history.BrewDaoTest`, `ui.history.BrewEditScreenTest`, `ui.history.BrewDetailScreenTest`, `backup.BackupManagerTest`,
`grinder.RealCatalogSeedTest` y `ui.grinders.GrinderEditScreenTest`.

Los resultados se comparan con F0: solo suben los totales, por los tests nuevos, y los fallos previos siguen siendo
los mismos.

### 7.2 Comprobaciones

- `./gradlew :app:lintDebug`: sin errores ni avisos nuevos respecto a F0; `MissingTranslation`, `ExtraTranslation` y
  `UnusedResources` a cero en las cadenas nuevas.
- `grep -rn "\.ordinal" app/src/main/kotlin/dev/josueamaya/pourline/ui/session app/src/main/kotlin/dev/josueamaya/pourline/session/BrewService.kt`
  no encuentra usos de `PrepStep.ordinal`.
- `git diff develop --stat -- protocol/` está vacío.
- `app/schemas/…/9.json` está en el árbol y `8.json` no cambia.
- `python3 -c` sobre `assets/grinders/catalog.json`: `version == 3` y, en cada molino, `ranges["V60_NEO"] == ranges["V60"]`.
- `python3 -c` sobre `catalog/recipes.json`: `revision == 6`, `schemaVersion == 1` y las 5 claves con `V60_NEO`.
- Las claves nuevas del §3.1 son las mismas en `values` y `values-en`.

### 7.3 Rendimiento

El spec no pide medidas. La detección añade a cada lectura (10 Hz) dos ventanas de unas 20 lecturas como mucho, solo
en `Active` y con gotero. No se mide aparte; si el usuario lo pide, una pasada de `SessionPerformanceTest` con los
umbrales de SPEC-005.

### 7.4 E2E por adb (sin ARTEMIS, `emulator-5556`, báscula simulada)

**Antes de empezar:** `ANDROID_SERIAL=emulator-5556 ./gradlew :app:installDebug`;
`adb -s emulator-5556 shell pm clear dev.josueamaya.pourline` (solo en este emulador, que no tiene datos del usuario);
`pm grant` de `BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT` y `POST_NOTIFICATIONS`. Localizar con `uiautomator dump`, tocar
con `input tap` y capturar con `screencap -d <display id>`. En otra terminal, `adb -s emulator-5556 logcat -s BrewLift`.
El emulador está en inglés.

| Paso | Recorrido | Comprobaciones |
|---|---|---|
| 1 | Primer arranque (Experto, "With scale") → Prepare → "Use simulated scale" | La simulada conectada. |
| 2 | Recipes → Recommended → filtro de método | «V60 NEO» aparece en el filtro y lista las 5 recetas NEO. |
| 3 | Elegir «Coffee Samurai» (V60 NEO) → Start | «Step 1 of 4 · Tare», «Place the carafe and tare». Captura. |
| 4 | Tare → ⋯ «+100 g» | «Step 2 of 4 · Dripper»; tras unos 2 s, paso 3 con «Dripper: 100 g». Captura. |
| 5 | ⋯ «+15 g» | Paso 4 sin una segunda tara. |
| 6 | Seguir el objetivo desde el menú y esperar a que termine el vertido; esperar más de `autoFinishSeconds` | La sesión no termina por inactividad. En el log, una `REFERENCE`. |
| 7 | ⋯ «Lift dripper» | En ≤ 3 s, el resumen con «Beverage: N g» y «Dripper lifted»; `CANDIDATE` y `CONFIRMED` en el log. Captura. |
| 8 | History → la preparación | «Beverage» en el resumen (Experto) y, en Básico, en los datos. Edit → vaciar la bebida → Save: la fila desaparece; escribir 230 → aparece. |
| 9 | Una receta AeroPress o Chemex → Start | Los cuatro pasos clásicos con «Tare again» (segunda tara). |
| 10 | Grinders → un molino del catálogo; después, un molino propio con rango V60 y sin V60 NEO, elegido en Prepare con la receta NEO | El del catálogo muestra «V60 NEO» con el mismo rango que V60. El propio sugiere el punto medio de su rango V60 (P4). |
| 11 | Todo el recorrido | `adb -s emulator-5556 logcat -b crash -d` vacío. |

Las capturas, en claro y en oscuro, van fuera del repo (`adb pull` a una carpeta del usuario). Se revisa a ojo que los
textos nuevos no se corten a 360 dp ni con la escala de letra a 1,3 (`adb shell settings put system font_scale 1.3` y
luego `1.0`).

### 7.5 Prueba con la DOT real (la hace el usuario; no bloquea el "terminado")

Con el Xiaomi y `adb logcat -s BleScale BrewLift` abierto:

0. Antes de instalar la versión con la migración 8 → 9: exportar una copia de seguridad desde Ajustes. Instalar con
   `./gradlew :app:installDebug` (conserva los datos; nunca `connectedDebugAndroidTest` en el móvil).
1. Pesar la jarra vacía aparte y anotarlo.
2. Receta V60. Paso 1: jarra y tara. Paso 2: gotero con el filtro enjuagado; anotar «Gotero» y compararlo con pesarlo
   aparte. Paso 3: el café; anotar la dosis y compararla con la pesada en «Pesar granos» si se usó.
3. Verter, esperar al drawdown sin tocar nada y levantar el gotero. Cronometrar del gesto al resumen (≤ 3 s) y anotar
   las marcas de tiempo de `CANDIDATE` y `CONFIRMED`.
4. Pesar la jarra llena aparte; restar la jarra vacía y comparar con «Bebida» (±1 g).
5. Repetir al menos tres veces con V60 (y con NEO, Kalita u Origami si los hay). Tabla: gotero, dosis, agua, bebida de
   la app, bebida real, diferencia, segundos hasta el fin.
6. Levantar el gotero menos de 2 s (para remover) y devolverlo: la sesión sigue y no aparece un vertido de más en la
   curva. Levantarlo también justo al terminar de verter (R1) y anotar qué pasa.
7. Un drawdown más largo que el fin por inactividad configurado: no termina antes de levantar.
8. Saltar el paso del gotero: la sesión termina por inactividad como antes y sin bebida.
9. Calibración (§6 Q1): si algo falla o tarda, ajustar `liftDropShare`, `liftStableMs` o `liftToleranceG` en
   `BrewConfig` con los datos del log, en un commit aparte (`fix(brew): calibrate the dripper lift detection with a
   DOT`), y anotar los valores finales en el spec.

### 7.6 Fusión y publicación (P5)

1. Revisar la rama con `/code-review` antes de fusionar.
2. Fusionar `feat/beverage-yield` en `develop` **justo antes de publicar `v1.0.0-alpha.5`**, no antes: `develop` sirve
   el catálogo de recetas en vivo, y desde ese momento las versiones hasta `v1.0.0-alpha.4` dejan de ver las 5 recetas
   NEO (R9).
3. Publicar `v1.0.0-alpha.5` en cuanto la fusión esté en `develop`. La fusión y el push solo se hacen si el usuario los
   pide.

## 8. Seguimiento fuera de este plan

- **README:** una línea sobre la bebida en "Qué hace", si el usuario lo quiere.
- **Fuera del alcance (§1 del spec):** retención, ratio de bebida, rendimiento en %, TDS y EY; la bebida en
  `BrewShareCard`; recordar el gotero entre sesiones; el modo sin báscula.
