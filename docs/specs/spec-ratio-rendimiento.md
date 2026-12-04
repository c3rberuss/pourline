# SPEC-014: Peso real de la bebida al levantar el gotero

| Campo | Valor |
|---|---|
| Estado | Aprobado (2026-12-04), en implementación. Plan [`plan-ratio-rendimiento.md`](plan-ratio-rendimiento.md) |
| Fecha | 2026-12-04 |
| Rama | `feat/beverage-yield` (desde `develop` e4c6dba) |
| Deriva de | Mejora 2 de la lista acordada tras comparar con la app oficial `com.timemore.blackmirror`. Rehace un primer borrador del 2026-11-30 que se perdió sin commitear |
| Módulos afectados | `:app`: `session` (`PrepFlow`, `ScaleSessionManager`), `brew` (`BrewSession`, `BrewConfig`, `BrewModels`), `history` (entidad, migración), `backup`, `recipe/share` (`RecipeShareBinary`), `recipe/catalog`, `sim`, `ui/scale`, `ui/history`; `catalog/recipes.json`; `assets/grinders/catalog.json` |
| Specs relacionados | [SPEC-007](spec-sin-bascula.md) (preparar sin báscula, cuenta regresiva), [SPEC-011](spec-exportar-datos.md) (copia de seguridad), [SPEC-012](spec-catalogo-recetas.md) (catálogo de recetas), [SPEC-013](spec-ajustes-bascula.md) (ajustes de la báscula) |

## 1. Resumen y Contexto

- **Problema:**
  - Pourline guarda el agua vertida, pero no cuánta bebida queda en la jarra.
  - El tiempo total no incluye el drawdown. El fin por inactividad (`FinishReason.INACTIVITY`)
    fecha el final en el último vertido (`lastAboveMs`). Además, durante el drawdown el peso total
    no cambia, porque el agua solo pasa del gotero a la jarra. Por eso la inactividad salta antes
    de que el agua termine de filtrar.
  - Hoy el paso 1 de los pasos previos dice «Coloca el filtro y la jarra y tara»
    (`prep_instruction_tare`), así que gotero y filtro quedan dentro de la tara. Al levantar el
    gotero, la báscula marca `bebida − (gotero + filtro + café seco)`. Sin conocer ese peso no se
    puede saber la bebida.
- **Solución:**
  - Los pasos previos cambian a: tarar con la jarra sola, capturar el peso del gotero con el
    filtro, capturar la dosis como aumento de peso y verter sin una segunda tara.
  - Durante la sesión, la app detecta que se levanta el gotero (una caída brusca y estable de
    peso), termina la preparación en ese instante y guarda el peso real de la bebida.
  - De paso se añade el método **V60 NEO** (`BrewMethod.V60_NEO`).
- **Éxito:** en preparaciones reales con la DOT, la bebida que guarda la app coincide ±1 g con
  pesar la jarra sola, y la sesión termina como mucho 3 s después de levantar el gotero.
- **Alcance (dentro):**
  - Métodos V60, V60 NEO, Kalita Wave y Origami (`BrewMethod.V60`, `V60_NEO`, `KALITA_WAVE`,
    `ORIGAMI`).
  - Modos Básico y Experto por igual (SPEC-005).
  - El paso nuevo «Gotero» en los pasos previos, con captura automática y la opción de saltarlo.
  - Fin automático al levantar el gotero, con `FinishReason.DRIPPER_LIFTED` nuevo.
  - El campo `beverageG` en el historial, que se puede editar a mano en el detalle.
  - El peso de la bebida en el resumen de la sesión y en el detalle del historial.
  - `BrewMethod.V60_NEO`: enumerado, textos, código QR, rango de molienda, copia de seguridad y
    las 5 recetas NEO del catálogo.
  - La báscula simulada puede simular el levantamiento del gotero.
- **Alcance (fuera):**
  - Retención de agua del café, ratio de bebida, rendimiento en %, TDS y EY.
  - Chemex, AeroPress, prensa francesa, espresso, cold brew, moka, `OTHER` y preparaciones sin
    método.
  - El ratio en la pantalla de la báscula (`0x04`): la DOT no tiene pantalla.
  - El modo sin báscula (SPEC-007). Su bebida solo se puede escribir a mano en el historial.
  - El peso de la bebida en la tarjeta para compartir (`BrewShareCard`).
  - Guardar el peso del gotero en el historial o recordarlo entre sesiones.

## 2. Historias de Usuario y Casos de Uso

- **US-1:** Como usuario que prepara con V60, V60 NEO, Kalita u Origami, quiero que la app capture
  el peso del gotero con el filtro al ponerlo sobre la jarra, para poder calcular después la
  bebida sin hacer cuentas.
- **US-2:** Como usuario, quiero tarar una sola vez (con la jarra) y que la dosis se capture como
  el aumento de peso al añadir el café, para no tarar dos veces.
- **US-3:** Como usuario, quiero que levantar el gotero termine la preparación, para no esperar al
  fin por inactividad ni pulsar «Terminar».
- **US-4:** Como usuario, quiero que el tiempo total acabe al levantar el gotero, para que incluya
  el drawdown.
- **US-5:** Como usuario, quiero ver y guardar cuántos gramos de bebida quedaron en la jarra.
- **US-6:** Como usuario, quiero escribir o corregir a mano la bebida en el detalle del historial,
  también en preparaciones antiguas o sin báscula.
- **US-7:** Como usuario de una V60 NEO, quiero elegir «V60 NEO» como método y que las recetas NEO
  del catálogo aparezcan con ese método.

## 3. Especificación Técnica

### 3.1 Cuándo aplica

El flujo con gotero se activa cuando el método de la sesión es uno de los cuatro del alcance. El
método sale de `BrewDetails.method` de la referencia resuelta en `ScaleSessionManager`
(`resolveRecipe`, `resolveCatalog`, `resolveBrew`). Con cualquier otro método, o sin método (una
sesión libre sin receta), los pasos previos y el fin de la sesión quedan como hoy.

Un conjunto único (por ejemplo `BrewMethod.liftsDripper` o `DRIPPER_METHODS`) decide qué métodos
aplican, para no repetir la lista.

### 3.2 Pasos previos (`PrepFlow`)

Flujo con gotero, cuatro pasos:

| # | `PrepStep` | Instrucción | Cómo avanza |
|---|---|---|---|
| 1 | `TARE` | «Pon la jarra y tara» | Tara confirmada, como hoy (D19 de `PrepFlow`) |
| 2 | `DRIPPER` (nuevo) | «Pon el gotero con el filtro enjuagado» | Ventana estable de 2 s, como la dosis, con un peso ≥ `minDripperG` (10 g) y ≥ 150 % de la dosis objetivo (para no tomar el café por el gotero si se taró con el gotero puesto). «Capturar ahora» y «Saltar» |
| 3 | `DOSE` | «Añade el café molido» | La dosis es la lectura estable **menos** el peso del gotero. Mismas reglas que hoy (mínimo 50 % del objetivo, recaptura, «Saltar (sin dosis)») |
| 4 | `POUR` | «Empieza a verter» | Sin segunda tara: se arma la `BrewSession` (`PrepEffect.Arm`) al capturar o saltar la dosis |

- **Sin segunda tara:** la `BrewSession` ya resta la línea base (`baselineG`), así que el agua se
  sigue midiendo bien aunque la báscula marque jarra + gotero + café.
- **Segunda tara (solo defensa):** en los pasos 3 y 4 no hay botón «Tarar» y la DOT no tiene
  botones, así que no se espera una segunda tara. Si una báscula notifica una tara (`Tared`) durante
  `DOSE`, `POUR` o la sesión, se acumula en `tareOffsetG` la última lectura válida anterior a esa
  tara. La base de la dosis se corrige igual (`base -= lectura previa a la tara`), y la bebida pasa
  a ser `lectura + tareOffsetG` (§3.3).
- **Saltar el paso del gotero:** la sesión sigue como hoy, sin detección de levantamiento.
- **Granos pesados (`fromBeans`):** la dosis de los granos se conserva. El paso 3 la recaptura
  como el aumento sobre el gotero si la lectura estable está entre el 50 % y el 150 % del objetivo y
  difiere más de 0,3 g, igual que la recaptura actual. «Saltar» conserva la dosis.
- **Recaptura con la sesión armada:** el café que se añade tras una captura temprana corrige la
  dosis, pero un aumento sobre el gotero mayor que `armedRecaptureMaxShare` (110 %) de la dosis
  objetivo es agua (un chorro corto que aún no arrancó la sesión): desde ahí ya no se recaptura.
- **Desconexión durante los pasos:** se vuelve a `TARE` como hoy (`onDisconnected`) y se borra el
  peso del gotero capturado.
- **Sin gotero en el método:** los pasos siguen siendo los de hoy (`TARE`, `DOSE`,
  `TARE_FOR_POUR`, `POUR`).

`PrepState` añade `dripperG: Double?` (el peso capturado, en gramos; `null` sin captura o saltado)
y `dripperSkipped: Boolean`. `PrepConfig` añade `minDripperG = 10.0`.

### 3.3 Detección del levantamiento (`BrewSession`)

`BrewSession` recibe el peso del gotero y el desplazamiento de las taras, por ejemplo con
`setDripper(dripperG: Double?)` y `addTareOffset(grams: Double)`, de la misma forma que hoy recibe la dosis con
`setDoseGrams`. Solo detecta el levantamiento en `Kind.ACTIVE` y con `dripperG != null`.

Regla, con `X = dripperG + (dosis ?: 0)`:

1. **Caída:** una lectura válida que cae al menos `liftDropShare` (70 %) de `X` por debajo de la
   última lectura estable de la sesión o del máximo de las lecturas de los últimos `liftStableMs`
   (un levantamiento justo tras verter, antes de que la referencia estable se actualice). Su
   instante es `liftStartMs`.
2. **Estable:** durante `liftStableMs` (2 s) las lecturas varían como mucho `liftToleranceG`
   (0,3 g). Si el agua vertida antes de la caída es menor que `liftMinWaterShare` (80 %) del agua
   objetivo, hacen falta `liftEarlyStableMs` (20 s): levantar el gotero un momento a mitad de la
   preparación (para removerlo o mirar el lecho) no la termina. Sin agua objetivo conocida, bastan
   2 s.
3. **Bebida válida:** `bebida = lectura estable + tareOffsetG` (0 sin segunda tara). Debe cumplir
   `0 < bebida ≤ agua vertida + tolerancia`, donde el agua vertida es el `waterG` de la última
   muestra antes de la caída.
4. Si se cumple todo, la sesión termina con `FinishReason.DRIPPER_LIFTED` y `totalTimeMs =
   liftStartMs`. Las muestras posteriores a la caída no entran en la curva (las recorta
   `finishWith`).
5. Si el peso vuelve antes de cumplir el paso 2 (gotero devuelto), o la bebida no es válida (por
   ejemplo, al levantar gotero y jarra juntos), se descarta la caída y la sesión sigue.

Las lecturas posteriores a la caída no abren vertidos ni cuentan para la estabilidad del chorro.

`BrewConfig` añade `liftDropShare = 0.7`, `liftStableMs = 2_000`, `liftToleranceG = 0.3`,
`liftMinWaterShare = 0.8`, `liftEarlyStableMs = 20_000` y `dripperInactivityMs = 300_000`. El
gestor pasa el agua objetivo con `setTargetWater` al armar y cada vez que cambia la dosis.

### 3.4 Fin por inactividad

Con `dripperG != null`, la inactividad normal no termina la sesión: acaba al levantar el gotero,
con «Terminar», al pausar o reiniciar el temporizador, al desconectarse o a la duración máxima
(`maxDurationMs`, 15 min). Como respaldo si no se detecta el levantamiento, la inactividad la
termina tras `dripperInactivityMs` (5 min, o `autoFinishSeconds` si es mayor) sin verter, con
`INACTIVITY` y `beverageG = null`. Sin gotero capturado, la inactividad funciona como hoy
(`autoFinishSeconds` de `BrewSettings`).

### 3.5 Modelo de datos

- `FinishReason.DRIPPER_LIFTED`, con su texto en la UI del historial y del resumen.
- `BrewSummary.beverageG: Double?`: el peso de la bebida si se detectó el levantamiento; `null`
  en otro caso.
- `BrewEntity.beverageG: Double?` (columna nullable, sin valor por defecto). Migración de Room de
  la versión 8 a la 9 (`HistoryDatabase.VERSION`, `Migrations.kt`).
- `BrewMethod.V60_NEO`.
- Copia de seguridad (SPEC-011): los DTO de `backup` incluyen `beverageG` y aceptan `V60_NEO`.
  Una copia antigua sin `beverageG` se importa con `null`. El formato pasa a `FORMAT_VERSION = 4`
  (el 3 es el del espresso, SPEC-015), así una versión que solo conoce el 3 rechaza la copia con
  «versión más nueva» en vez de darla por corrupta (SPEC-011 §3.8).

### 3.6 V60 NEO

- `BrewMethod.V60_NEO`, con su texto en español e inglés («V60 NEO»).
- `RecipeShareBinary.methodCodes`: `V60_NEO to 10`. Los códigos 0–9 no cambian.
- `assets/grinders/catalog.json`: cada molino con rango para `V60` recibe el mismo rango para
  `V60_NEO`.
- Un molino propio sin rango `V60_NEO` usa el de `V60` como respaldo para la sugerencia de
  molienda.
- `catalog/recipes.json`: las 5 recetas NEO pasan a `"method": "V60_NEO"` y sube la `revision`.
  Son `coffee_samurai_v60_neo`, `the_word_v60_neo`, `kawano_v60_neo`, `kasuya_neo_brew` y
  `kurasu_v60_neo`.
- Compatibilidad aceptada:
  - Las versiones de la app hasta `v1.0.0-alpha.4` no conocen `V60_NEO`.
  - `RecipeCatalogParser` descarta esas recetas («unknown method») y el resto del catálogo sigue
    funcionando.
  - Un QR con `V60_NEO` se rechaza en esas versiones con «método desconocido».
- Los filtros por método (historial, catálogo, molinos) muestran V60 NEO como un método más.

### 3.7 Interfaz

- **Pasos previos:** el indicador sigue diciendo «Paso N de 4». Hay textos nuevos para el paso
  «Gotero», su instrucción, el peso capturado («Gotero: 312 g»), «Capturar ahora» y «Saltar». El
  paso 1 dice «Pon la jarra y tara» cuando aplica el flujo con gotero.
- **Resumen de la sesión:** muestra «Bebida: 238 g» cuando `beverageG != null`, y el motivo de fin
  «Gotero levantado».
- **Detalle del historial:** muestra la bebida. El formulario de edición (`BrewEditForm`) añade el
  campo «Bebida (g)», que acepta un valor vacío.
- **Recorrido guiado (SPEC-008):** se actualiza el texto de `tour_session_prep_stepper_body` para
  que no mencione la segunda tara.

### 3.8 Báscula simulada

La sesión simulada (`sim/`) puede simular el levantamiento: una caída de gotero + dosis + agua
retenida (≈ 2 × dosis) que se queda estable en la bebida. Sirve para los tests y para probar sin
la DOT.

### 3.9 Flujo de ejecución

1. El usuario elige una receta V60, V60 NEO, Kalita u Origami y entra en la sesión.
2. Pone la jarra y tara (paso 1).
3. Pone el gotero con el filtro y `PrepFlow` captura `dripperG` (paso 2).
4. Añade el café y `PrepFlow` captura la dosis como el aumento de peso (paso 3). La
   `BrewSession` queda armada con `dripperG` y la dosis.
5. Vierte. La sesión empieza sola o con «Empezar timer», como hoy.
6. Termina de verter y espera el drawdown. La inactividad normal no termina la sesión.
7. Levanta el gotero. Pasados 2 s estables, la sesión termina con `DRIPPER_LIFTED`, tiempo total
   = el instante de la caída y bebida = la lectura estable.
8. El resumen muestra la bebida y al guardar, `BrewEntity.beverageG` la conserva.

## 4. Casos Límite y Manejo de Errores

- Paso del gotero saltado, «Empezar timer» antes de capturarlo, método fuera del alcance o sin
  método: no hay detección de levantamiento. La inactividad funciona como hoy y `beverageG = null`.
- Gotero devuelto antes de 2 s estables (por ejemplo, para remover o mirar el lecho): se ignora la
  caída y la sesión sigue. Antes del 80 % del agua objetivo, el gotero puede estar fuera hasta 20 s
  sin terminar la sesión.
- Gotero y jarra levantados juntos, o cualquier caída cuya bebida resulta ≤ 0 g o mayor que el
  agua vertida: no es levantamiento y la sesión sigue.
- Segunda tara notificada por la báscula (en cualquier momento: antes del café, con el café o
  durante el vertido): `bebida = lectura + tareOffsetG`. Es exacta aunque se haya saltado la dosis.
  Si no hay una lectura válida previa a la tara, `beverageG = null`.
- Dosis saltada sin segunda tara: la lectura tras levantar sigue siendo la bebida, porque la
  báscula se taró con la jarra sola. El umbral de caída usa solo `dripperG`.
- Lecturas fuera de rango, o por debajo de la jarra vacía (`lectura + tareOffsetG < -1 g`) durante
  la caída: no cuentan para la ventana estable. Tras una segunda tara con el gotero encima, la
  lectura al levantarlo es negativa y sí cuenta, porque `lectura + tareOffsetG` es la bebida.
- Desconexión durante el drawdown: termina con `DISCONNECTED` como hoy y `beverageG = null`.
- Duración máxima (15 min) sin levantar el gotero: termina con `MAX_DURATION` y `beverageG = null`.
- Filtro enjuagado después de capturar el gotero: el agua del enjuague queda en la bebida
  calculada. La instrucción del paso 2 pide el filtro ya enjuagado.
- Unidad oz en la báscula: todo se calcula en gramos internamente, como el resto de la sesión.
- Copias de seguridad y QR de versiones antiguas: se importan como hoy (`beverageG = null`). Las
  versiones antiguas no entienden `V60_NEO` (§3.6).

## 5. Criterios de Aceptación (Definition of Done)

- [ ] Con un método del alcance, los pasos previos son Tara (jarra) → Gotero → Dosis → Vertido,
      sin segunda tara. Con otro método o sin método, los pasos son los de hoy.
- [ ] `PrepFlow` captura el gotero con una ventana estable de 2 s, ≥ 10 g y ≥ 150 % de la dosis
      objetivo, y la dosis como el
      aumento sobre el gotero. «Capturar ahora» y «Saltar» funcionan en el paso del gotero.
- [ ] `BrewSession` termina con `DRIPPER_LIFTED` ante una caída ≥ 70 % de (gotero + dosis) que se
      mantiene estable 2 s. `totalTimeMs` es el instante de la caída y `beverageG` la lectura
      estable.
- [ ] Una caída que se revierte antes de 2 s, o cuya bebida es ≤ 0 o mayor que el agua vertida, no
      termina la sesión.
- [ ] Con el gotero capturado, la sesión solo termina por inactividad tras 5 min sin verter
      (respaldo). Sin el gotero capturado, la inactividad se comporta como hoy.
- [ ] Con una segunda tara notificada, `beverageG = lectura + tareOffsetG`, también si la tara
      llega antes del café o durante el vertido.
- [ ] `beverageG` se guarda en `BrewEntity` (migración 8 → 9 probada), sale en el resumen y en el
      detalle, y se puede editar o vaciar desde `BrewEditForm`.
- [ ] La copia de seguridad exporta e importa `beverageG` y `V60_NEO`, y una copia antigua se
      importa con `beverageG = null`.
- [ ] `BrewMethod.V60_NEO` existe en los selectores, en los filtros, con el código QR 10 y con el
      rango de molienda copiado de V60, también como respaldo en los molinos propios. Las 5
      recetas NEO del catálogo usan `V60_NEO`.
- [ ] La báscula simulada puede simular el levantamiento.
- [ ] Tests JVM en verde: `PrepFlow` (pasos con gotero, saltos, recaptura, desconexión),
      `BrewSession` (levantamiento válido, devuelto, inválido, segunda tara, inactividad
      suspendida), migración y mapeo del historial, backup, `RecipeShareBinary` y
      `RecipeCatalogParser` con `V60_NEO`.
- [ ] Tests instrumentados de la sesión (`PrepareScreenTest` o el de la pantalla de la sesión) con
      el paso del gotero, en verde. Solo los tests del spec, no la batería completa.
- [ ] Lint limpio.
- [ ] Verificación manual con la DOT en el Xiaomi, con varias preparaciones V60 reales: la bebida
      de la app coincide ±1 g con pesar la jarra sola (descontando su peso), y la sesión termina
      ≤ 3 s después de levantar el gotero.

## 6. Preguntas abiertas

- Calibrar `liftDropShare` (70 %), `liftStableMs` (2 s) y `liftToleranceG` (0,3 g) con la DOT
  real. La DOT tiene precisión de 0,1 g y no manda una bandera de peso estable. Un log `BrewLift`
  registra cada evento para calibrarlo.

Resueltas el 2026-12-04 al revisar el plan:

- Granos pesados: se conserva la dosis y el paso 3 la recaptura (§3.2).
- Segunda tara: se suma el peso previo a cada tara (`tareOffsetG`), así que la dosis saltada ya no
  deja la bebida corta (§3.3, §4).
- No se añade «Tarar» en los pasos 3 y 4.
- El ajuste al objetivo (`BrewFit`) no cambia, aunque el tiempo total incluya ahora el drawdown.
- La fusión a `develop` se hace justo antes de publicar `v1.0.0-alpha.5`, porque el catálogo se
  publica desde `develop` y las versiones antiguas pierden las recetas NEO (§3.6).

## 7. Alternativas descartadas

- **Peso del gotero guardado por gotero:** no tiene en cuenta el filtro ni los cambios de gotero.
- **Estimar la bebida por retención (≈ 2 × dosis):** solo es una aproximación, y el objetivo es el
  peso real.
- **Seguir midiendo tras el fin por inactividad:** se prefirió no terminar por inactividad mientras
  hay gotero, para que el tiempo total y el fin coincidan con el levantamiento.
- **Confirmar el fin con un diálogo:** se prefirió terminar solo tras 2 s estables.
- **Mantener la segunda tara:** añadía un paso, y sin ella la báscula marca directamente la bebida.
