# SPEC-015: Modo espresso

| Campo | Valor |
|---|---|
| Estado | Aprobado, implementado en `feat/espresso`. Enmienda 1 (solo con báscula, revisión 2) aprobada e implementada el 2026-12-04, con E2E por adb en el móvil; pendiente la prueba con la DOT |
| Fecha | 2026-12-04 |
| Rama | `feat/espresso` (desde `develop` 4c7620f) |
| Deriva de | Mejora 8 de la lista acordada tras comparar con la app oficial `com.timemore.blackmirror` |
| Módulos afectados | `:app`: `brew` (`EspressoSession` nueva, `BrewModels`), `session` (`ScaleSessionManager`), `recipe` (`Recipe`, `RecipeEntities`, `RecipeValidator`, `recipe/share`), `history` (entidad, migración), `backup`, `settings` (`BrewSettings`), `ui/prepare` (`FreeBrewInput`, `PrepareScreen`), `ui/session`, `ui/scale` (gráfica), `ui/recipes`, `ui/history` |
| Specs relacionados | [SPEC-001](spec-grafica-vertido.md) (gráfica de vertido), [SPEC-002](spec-historial.md) (historial y comparación), [SPEC-005](spec-navegacion-modos.md) (modos Básico y Experto), [SPEC-007](spec-sin-bascula.md) (preparar sin báscula), [SPEC-011](spec-exportar-datos.md) (copia de seguridad), [SPEC-014](spec-ratio-rendimiento.md) (también sube la versión de la base de datos) |
| Revisión 1 | 2026-12-04. Recoge las respuestas del usuario a las preguntas del plan ([`plan-espresso.md`](plan-espresso.md), P1 a P7) y las correcciones que salieron al recorrer el código: las recetas con método Espresso y pasos que ya existen se tratan como espresso; la migración se prueba solo en la JVM; sin báscula, el rendimiento vacío se guarda como 0; la regla del rendimiento con la taza retirada (`CUP_REMOVED`); un QR antiguo con método Espresso y pasos se rechaza; «Guardar como receta» se oculta en los espressos; la entrada libre de espresso no se guarda (18 g al empezar); «Primeras gotas» sin báscula solo en Experto; la preinfusión va de 0 a 60 s. Cambia §1, §3.3, §3.4, §3.5, §3.6, §3.8, §4, §5 y §6 |
| Revisión 2 | 2026-12-04. **Espresso solo con báscula**, por decisión del usuario tras implementar F1 a F13. Con el ajuste «Sin báscula», Preparar oculta el selector «Filtrado / Espresso» y no ofrece recetas de espresso; en Recetas siguen visibles y editables. Con «Con báscula» y la báscula sin conectar, un espresso no ofrece «Empezar sin báscula», y «Empezar» abre la hoja de conexión. Se quita la variante sin báscula: el cronómetro del shot, el botón «Primeras gotas», el rendimiento escrito al terminar y el rendimiento vacío guardado como `0` y mostrado como «—». Nunca se guardó ningún shot sin báscula, así que no hay datos que migrar. Deja sin efecto lo que la revisión 1 decía de eso (el rendimiento vacío como 0, P5 y la parte sin báscula de P4). Cambia §1, §2 (US-8), §3.1, §3.4, §3.8, §4, §5 y §6. El plan lo recoge en su enmienda 1 ([`plan-espresso.md`](plan-espresso.md) §10), aprobada el 2026-12-04 junto con las decisiones P8, P9 y P10 (§6) |

## 1. Resumen y Contexto

- **Problema:**
  - El usuario prepara espresso, pero Pourline solo sabe registrar pour-over. No hay forma de
    registrar un shot, ver su gráfica de extracción ni compararlo con otros.
  - `BrewMethod.ESPRESSO` existe, pero solo como etiqueta del historial. El motor de la sesión
    (`BrewSession`) está pensado para pour-over y no sirve para un shot:
    - El fin por inactividad necesita al menos 30 s sin flujo (`BrewSettings`, opciones 30–120 s).
    - La métrica de estabilidad (CV del flujo en 3 s) castiga el flujo creciente del espresso.
    - La puntuación de ajuste (`BrewFit`) y las bandas de desviación (±5 % / ±10 % del agua final)
      son demasiado duras para 36 g.
    - Los ejes de la gráfica tienen mínimos de 60 s, 60 g y 8 g/s (`ChartAxis`): un flujo de
      ~2 g/s se ve plano.
    - `PrepFlow` captura la dosis como peso sobre la báscula. En espresso lo que está en la báscula
      es la taza.
  - Una receta es una lista de tramos de vertido. No puede expresar un rendimiento con un rango de
    tiempo (por ejemplo, 18 g → 36 g en 25–30 s).
  - La entrada libre de Preparar solo admite ratios de 10 a 20 (`FreeBrewDefaults`).
- **Solución:**
  - Un motor nuevo, `EspressoSession`, que detecta las primeras gotas y el fin del shot con los
    pesos de `0x01`, sin usar el modo espresso nativo de la báscula.
  - Recetas de espresso con campos propios: dosis, rendimiento y rango de tiempo.
  - Una pantalla de shot con gráfica de peso y flujo, el rendimiento objetivo como línea y el rango
    de tiempo como franja.
  - En el historial, el tiempo hasta las primeras gotas y la preinfusión, y la comparación entre
    espressos.
  - El espresso necesita la báscula: sin ella no se ofrece (revisión 2).
- **Éxito:** en 5 shots reales con la DOT, el rendimiento guardado coincide ±0,5 g con pesar la
  taza, y el shot termina como mucho 3 s después de que deje de caer café.
- **Alcance (dentro):**
  - Iniciar un espresso desde Preparar con una receta de espresso o con la entrada libre (selector
    «Filtrado / Espresso»).
  - Inicio por botón al activar la bomba, o automático con las primeras gotas.
  - Fin automático por flujo parado (`FinishReason.FLOW_STOPPED`), por taza retirada, por tope de
    duración, manual o por desconexión. Cancelación sin guardar si no caen gotas en 60 s.
  - Rendimiento objetivo y rango de tiempo opcionales, con aviso unos gramos antes (ajustable).
  - Recetas de espresso: crear, editar, borrar y elegir en Preparar.
  - Historial: tiempo hasta las primeras gotas, preinfusión (escrita a mano), detalle y
    comparación solo entre espressos.
  - Modos Básico (simplificado) y Experto.
  - Espresso solo con báscula: con el ajuste «Sin báscula» Preparar no lo ofrece, y con la báscula
    sin conectar «Empezar» pide conectarla (§3.4, revisión 2).
  - Copia de seguridad (SPEC-011) de todo lo nuevo, incluido el ajuste del aviso.
- **Alcance (fuera):**
  - El modo espresso nativo de la báscula (`0x08` modo 3) y la preinfusión de `0x09` (solo ESPRO).
  - Compartir o importar recetas de espresso por QR. El QR de una receta de espresso se bloquea.
  - La tarjeta para compartir el shot como imagen (`BrewShareCard`).
  - Recetas de espresso en el catálogo (`catalog/recipes.json`).
  - Presión, máquina y cesta.
  - TDS y EY.
  - Simular un shot en la báscula simulada (`sim/`).
  - Espresso sin báscula (SPEC-007): cronómetro, «Primeras gotas» marcadas a mano y rendimiento
    escrito al terminar (quitado en la revisión 2).
  - Tests instrumentados, también para la migración de Room, que se prueba solo en la JVM (§5).

## 2. Historias de Usuario y Casos de Uso

- **US-1:** Como usuario que prepara espresso, quiero elegir Espresso en Preparar (con receta o
  escribiendo la dosis), para registrar un shot con la DOT.
- **US-2:** Como usuario, quiero pulsar Iniciar al activar la bomba y que la app anote cuándo caen
  las primeras gotas, para conocer el tiempo total y el de preinfusión real.
- **US-3:** Como usuario, quiero que el shot empiece solo con las primeras gotas si no pulso
  Iniciar.
- **US-4:** Como usuario, quiero que el shot termine solo cuando deja de caer café, para no tener
  que tocar el móvil con las manos ocupadas.
- **US-5:** Como usuario, quiero ver en vivo la gráfica de peso y flujo, con mi rendimiento
  objetivo y mi rango de tiempo, y un aviso unos gramos antes del objetivo para parar la bomba a
  tiempo.
- **US-6:** Como usuario, quiero guardar recetas de espresso (dosis, rendimiento, rango de tiempo,
  molienda y temperatura), para repetir mis shots.
- **US-7:** Como usuario, quiero ver cada shot en el historial con su gráfica y compararlo con
  otros espressos, para ajustar la molienda.
- **US-8:** Como usuario sin la báscula conectada, quiero que «Empezar» me pida conectarla en un
  espresso, y que con el ajuste «Sin báscula» Preparar no me ofrezca el espresso, porque un shot
  sin pesos no se puede medir (revisión 2).

## 3. Especificación Técnica

### 3.1 Cuándo aplica

Una sesión es de espresso cuando su método es `BrewMethod.ESPRESSO`:

- Con una receta: `Recipe.method == ESPRESSO`.
- Con la entrada libre: el selector «Filtrado / Espresso» en Espresso.
- Al repetir una preparación del historial con método `ESPRESSO`.

`ScaleSessionManager` usa entonces `EspressoSession` en lugar de `BrewSession`. Un espresso solo se
prepara con báscula: el gestor no abre una sesión sin báscula de espresso (§3.4). Con cualquier otro
método, todo queda como hoy.

### 3.2 Pasos previos

Un solo paso: «Pon la taza y tara». Al confirmarse la tara, la sesión queda armada (`Armed`).

- No hay captura de dosis en la báscula. La dosis viene de la receta, de la entrada libre o de
  «Pesar granos» (que ya existe).
- La dosis es obligatoria para empezar (hace falta para el ratio). El rendimiento objetivo y el
  rango de tiempo son opcionales.

### 3.3 Motor del shot (`EspressoSession`)

Clase nueva en `brew/`. Reutiliza `BrewSample`, `FinishedBrew` y el códec de curvas
(`BrewCurveCodec`). No calcula estabilidad (`BrewSample.stability = null`) ni vertidos.

**Estados:** `Armed` → `Pumping` (botón pulsado, sin gotas aún) → `Extracting` → `Finished`, o
`Cancelled`.

**Inicio:**

- **Botón Iniciar** (al activar la bomba): `t0 = ahora`, estado `Pumping`. Se pone en marcha el
  temporizador de la báscula como hoy (`StartTimer`, o `Reset` + `Start`).
- **Primeras gotas:** el peso sube al menos `firstDropMinG` (0,3 g) sobre la línea base (la tara) y
  sigue subiendo durante `firstDropConfirmMs` (1 s), sin que ninguna lectura salte más de
  `handlingStepG` (1 g) desde la anterior: un salto así es la taza al ponerla o una mano, no café, y
  la línea base pasa a ser el peso nuevo. El instante es la primera lectura de esa subida.
  - Desde `Pumping`: se guarda `firstDropMs` = primeras gotas − `t0`. Estado `Extracting`.
  - Desde `Armed` (sin botón): `t0` = las primeras gotas y `firstDropMs = 0`. Estado `Extracting`.
- **Sin gotas:** en `Pumping`, si pasan `noDropTimeoutMs` (60 s) sin primeras gotas, el shot se
  cancela sin guardarse y se vuelve a Preparar con un aviso. Terminar (o salir) antes de las gotas
  también lo cancela sin guardarlo, pero sin aviso.

**Fin:**

| Motivo | Regla | Tiempo del shot | Rendimiento |
|---|---|---|---|
| `FLOW_STOPPED` (nuevo) | En `Extracting`, el peso varía menos de `stableToleranceG` (0,2 g) durante `stableWindowMs` (3 s) | Último instante con flujo ≥ `flowThresholdGps` (0,3 g/s) | Peso estable final (incluye el goteo) |
| `CUP_REMOVED` (nuevo) | En `Extracting`, el peso cae más de `cupRemovedMarginG` (1 g) por debajo de la línea base y sigue ahí durante `cupRemovedConfirmMs` (200 ms) | Instante de la primera lectura bajo la línea base | La última lectura antes de manipular la taza (ver debajo); `interrupted = true` |
| `MAX_DURATION` | `maxDurationMs` (120 s) desde `t0` | 120 s | Último peso válido |
| `MANUAL` | Botón Terminar | Instante de la pulsación | Último peso válido |
| `DISCONNECTED` | Desconexión de la báscula | Como hoy | Último peso válido |

La taza retirada tiene un `FinishReason` propio, `CUP_REMOVED`, que deja el shot interrumpido. Mientras cae café el
peso nunca está estable, así que el rendimiento no es un «peso estable»: en los 2 s anteriores a la primera lectura
bajo la línea base se busca el salto más antiguo entre una lectura y la anterior de más de `handlingStepG` (1 g), hacia
arriba o hacia abajo, y se toma la lectura de antes de ese salto: la última antes de que la mano toque la taza, aunque
la mano se quede quieta un momento apretándola. Un espresso no sube más de unos 0,4 g cada 100 ms, así que un salto
mayor es la mano, tanto al apretar la taza como al levantarla. Si ese salto es el primero de los 2 s (no se sabe si la
lectura de antes ya era la mano), se toma la última lectura válida antes de la caída.

**Tara durante el shot:** en `Extracting`, una tara confirmada no cambia el rendimiento: la línea base baja el peso de
justo antes de que la báscula se pusiera a cero. Ese instante es el salto a cero de las lecturas, y el ACK de la tara y
ese salto pueden llegar en cualquier orden, con hasta `tareMatchMs` (1 s) entre ellos. Si llega antes el ACK, la base se
corre con la primera lectura cerca de cero. Si llega antes el salto (desde una lectura tranquila hasta menos de
`handlingStepG` de cero), el ACK lo aplica hacia atrás, también a la gráfica; mientras tanto el rendimiento ya lo cuenta
como tara y la taza retirada no se confirma (con la taza sin tarar, la báscula a cero queda bajo la línea base). Sin ACK
en ese plazo, el salto se trata como cualquier otra lectura.

**Valores:** todos los umbrales viven en `EspressoConfig` (equivalente a `BrewConfig`) y se
calibrarán con la DOT:

| Campo | Valor inicial |
|---|---|
| `firstDropMinG` | 0,3 g |
| `firstDropConfirmMs` | 1 000 ms |
| `flowThresholdGps` | 0,3 g/s |
| `stableToleranceG` | 0,2 g |
| `stableWindowMs` | 3 000 ms |
| `noDropTimeoutMs` | 60 000 ms |
| `maxDurationMs` | 120 000 ms |
| `cupRemovedMarginG` | 1,0 g |
| `cupRemovedConfirmMs` | 200 ms |
| `handlingStepG` | 1,0 g |
| `tareMatchMs` | 1 000 ms |

**Aviso del objetivo:** con rendimiento objetivo, cuando el peso alcanza `objetivo − N` suena el
aviso de cambio de paso que ya existe (sonido o vibración, `StageNotifier`). Suena una sola vez por
shot. `N` es un ajuste nuevo de `BrewSettings` (`espressoAlertOffsetG`), de 0 a 5 g en pasos de
0,5 g, 2 g por defecto. Con `N = 0` avisa al alcanzar el objetivo.

### 3.4 Sin báscula (revisión 2: el espresso necesita la báscula)

No hay espresso sin báscula. La sesión sin báscula de SPEC-007 (`TimedSession`) sigue siendo solo de
filtrado.

- **Ajuste «Sin báscula»** (`ScaleModeStore.useScale = false`):
  - Preparar oculta el selector «Filtrado / Espresso»: la entrada libre es de filtrado.
  - El selector de referencia no ofrece recetas de espresso ni espressos del historial.
  - En Recetas, las recetas de espresso siguen visibles y se pueden crear, editar y borrar.
- **Ajuste «Con báscula» y la báscula sin conectar** (cualquier estado distinto de `Ready`):
  - Con un espresso (receta de espresso, espresso del historial o la entrada libre en Espresso), no
    aparece «Empezar sin báscula».
  - «Empezar» abre la hoja de conexión, la misma que abre la tarjeta de báscula con «Conecta tu
    báscula». Sin permisos de Bluetooth o con el Bluetooth apagado, antes pide eso, como el botón
    de la tarjeta, porque la hoja no puede buscar sin ellos. Mientras conecta (`Connecting`), queda
    deshabilitado (concreción del plan, D49). Al volver con la báscula conectada, el usuario pulsa «Empezar» otra vez.
  - Con un filtrado, todo queda como hoy («Empezar» deshabilitado con su ayuda y «Empezar sin
    báscula» como respaldo).
- **Gestor:** `startScalelessSession` no abre nada si la sesión sería de espresso (con la regla del
  §3.1: la referencia elegida o, sin ella, la entrada libre).
- Todo shot se guarda con `scaleless = false`.

### 3.5 Recetas de espresso

- `Recipe` y `RecipeEntity` añaden tres columnas que pueden ser `null`: `yieldG: Double?`,
  `shotTimeMinS: Int?` y `shotTimeMaxS: Int?`.
- Una receta de espresso no tiene tramos (`stages` vacío). `Recipe.totalWaterG` y `Recipe.ratio`
  deben usar `yieldG` en ese caso.
- `RecipeValidator`, para `method == ESPRESSO`:
  - Dosis de 5 a 30 g, con un decimal como máximo.
  - `yieldG`: obligatorio, de 5 a 150 g, con un decimal como máximo.
  - Rango de tiempo opcional. Si hay uno de los dos, hacen falta los dos, con
    `5 ≤ min ≤ max ≤ 120` s.
  - Sin tramos.
  - Para cualquier otro método, las reglas de hoy no cambian y las tres columnas nuevas deben ser
    `null`.
- Editor (`ui/recipes`): con método Espresso muestra un formulario propio (dosis, rendimiento,
  tiempo mínimo y máximo, molienda, temperatura, notas) en lugar de la lista de tramos. Cambiar el
  método de una receta con tramos a Espresso (o al revés) debe avisar de que se pierden los datos
  del otro formato.
- Recetas con método Espresso y pasos que ya existen (creadas con el editor antes de este spec, o
  importadas de una copia de seguridad o de un QR antiguo): se usan como espresso, con el último
  vertido como rendimiento y sin rango de tiempo. El editor las abre en el formulario de espresso,
  con el rendimiento ya escrito y un aviso, y quita los pasos al guardar.
- Compartir: el QR (`RecipeShareBinary`) no admite recetas de espresso. La opción de compartir
  queda oculta para ellas. Un QR antiguo con método Espresso y pasos se rechaza al importarlo,
  porque no pasa `RecipeValidator`.
- Guardar una preparación como receta (`RecipeFromBrew`): la opción «Guardar como receta» se
  oculta en los espressos.

### 3.6 Historial y datos

- `FinishReason.FLOW_STOPPED` y `FinishReason.CUP_REMOVED`, con su texto en el resumen y en el
  historial.
- `BrewEntity` añade columnas que pueden ser `null`:
  - `firstDropMs: Long?`: tiempo desde `t0` hasta las primeras gotas.
  - `preinfusionS: Int?`: segundos de preinfusión configurados en la máquina, escritos a mano.
  - `targetYieldG: Double?`, `targetTimeMinS: Int?`, `targetTimeMaxS: Int?`: el objetivo congelado
    al empezar, para dibujarlo en el detalle.
- El rendimiento del shot se guarda donde hoy se guarda el agua total (`totalWaterG` del resumen),
  y el ratio final se calcula igual (`rendimiento / dosis`).
- `BrewDetails` añade `preinfusionS`, editable en el formulario (`BrewEditForm`) y en el resumen de
  la sesión. Son segundos enteros de 0 a 60, y solo se guardan en un espresso.
- Migración de Room: una sola migración para las columnas de `brews` y de `recipes`. El número de
  versión depende de si SPEC-014 (que también sube de la 8 a la 9) se fusiona antes; lo fija el
  plan.
- Copia de seguridad (SPEC-011): los DTO de `backup` incluyen todos los campos nuevos y
  `espressoAlertOffsetG` en los ajustes. Una copia antigua sin ellos se importa con `null` (o el
  valor por defecto del ajuste). Cambiar o no `FORMAT_VERSION` lo decide el plan, según SPEC-011
  §3.8.

### 3.7 Comparación

- Si la preparación A es un espresso, `ComparePickViewModel` muestra solo espressos (con báscula).
  Si A no es un espresso, tampoco aparecen espressos en la lista.
- `CompareChart` usa los ejes del espresso (§3.8) cuando las dos son espressos.

### 3.8 Interfaz

- **Preparar:**
  - La entrada libre (`FreeBrewInput`) añade el selector «Filtrado / Espresso», solo con el ajuste
    «Con báscula» (§3.4).
  - Con Espresso pide dosis, rendimiento objetivo (opcional) y rango de tiempo (opcional), sin el
    límite de ratio 10–20.
  - La elección «Filtrado / Espresso» y los campos del espresso se recuerdan solo mientras la app
    está abierta; no se guardan en los ajustes ni en la copia. La dosis empieza en 18 g.
  - Las recetas de espresso aparecen en el selector de referencia como las demás, salvo con el
    ajuste «Sin báscula» (§3.4).
  - Con un espresso, «Empezar sin báscula» no aparece y, con la báscula sin conectar, «Empezar»
    abre la hoja de conexión (§3.4).
- **Sesión (panel de espresso nuevo en `SessionScreen`):**
  - Paso previo: «Pon la taza y tara».
  - Armado: botón Iniciar y el texto «Inicia al activar la bomba o espera a las primeras gotas».
  - En marcha: tiempo grande, rendimiento actual / objetivo, ratio en vivo, tiempo hasta las
    primeras gotas (al detectarse) y botón Terminar.
  - Gráfica en vivo de peso y flujo con ejes propios (mínimos orientativos: 40 s, 40 g y 4 g/s;
    los fija el plan), una línea horizontal en el rendimiento objetivo, una franja vertical en el
    rango de tiempo y una marca en las primeras gotas. Sin rampa, sin desviación y sin puntuación de
    ajuste.
- **Resumen:** dosis, rendimiento, ratio, tiempo, primeras gotas, motivo de fin, el resultado frente
  al rango («En rango», «Corto», «Largo») y el campo de preinfusión.
- **Detalle del historial:** la gráfica con el objetivo dibujado, y los mismos datos que el
  resumen.
- **Modo Básico:** solo dosis, rendimiento, ratio y tiempo, en la sesión, el resumen y el detalle.
  La gráfica de flujo, las primeras gotas y la preinfusión solo se ven en Experto (nuevas entradas
  de `ExpertFeature`).
- **Ajustes:** el aviso del espresso («Avisar N g antes del objetivo»).
- Todos los textos nuevos en español e inglés.

### 3.9 Flujo de ejecución

1. El usuario elige una receta de espresso, o Espresso en la entrada libre, y escribe la dosis.
2. Pone la taza en la DOT y tara.
3. Pulsa Iniciar al activar la bomba (o no pulsa nada).
4. Caen las primeras gotas: la app las marca (o empieza el shot si no se pulsó Iniciar).
5. La gráfica crece. Al llegar a `objetivo − N` suena el aviso y el usuario para la bomba.
6. Deja de caer café. Tras 3 s estables, el shot termina con `FLOW_STOPPED`.
7. El resumen muestra los datos y el resultado frente al rango. El usuario puede escribir la
   preinfusión y guardar.
8. En el historial, el shot se puede abrir y comparar con otro espresso.

## 4. Casos Límite y Manejo de Errores

- Iniciar sin gotas en 60 s → se cancela sin guardar y se vuelve a Preparar con un aviso.
- Taza retirada antes del fin → termina con `CUP_REMOVED`, guarda la última lectura antes de
  manipular la taza (§3.3) y marca `interrupted`.
- La taza se golpea o tiembla (picos breves) → no cuentan como primeras gotas si el peso no sigue
  subiendo 1 s, ni como taza retirada si no cae por debajo de la línea base.
- Goteo lento tras parar la bomba → retrasa el fin hasta que el peso quede estable 3 s; el tiempo
  del shot no incluye el goteo, el rendimiento sí.
- Desconexión durante el shot → termina con `DISCONNECTED` y conserva lo registrado, como hoy.
- Shot más largo de 120 s → termina con `MAX_DURATION`.
- Sin rendimiento objetivo → no hay línea ni aviso. Sin rango de tiempo → no hay franja ni
  resultado «En rango / Corto / Largo».
- Unidad de la báscula en onzas → se muestra en la unidad de la báscula y se guarda como hoy; los
  umbrales de `EspressoConfig` se aplican en gramos.
- Receta con método Espresso y pasos, sin `yieldG` (creada antes de este spec, o de una copia
  antigua) → sí puede existir: se usa como espresso con el último vertido como rendimiento, y el
  editor quita los pasos al guardar (§3.5).
- QR antiguo de una receta con método Espresso y pasos → se rechaza al importarlo como receta no
  válida.
- Ajuste «Sin báscula» con una receta de espresso (o un espresso del historial) ya elegida como
  referencia, de antes de cambiar el ajuste → se conserva (P8, §6): Preparar la muestra, pero
  «Empezar» queda deshabilitado con el aviso «El espresso necesita la báscula».
- Una preparación sin báscula de SPEC-007 cuyo método se cambia a mano a Espresso → se muestra
  como un espresso sin gráfica, con la etiqueta «Sin báscula», como un espresso antiguo.
- Un espresso antiguo (guardado antes de este spec, con `method = ESPRESSO` editado a mano) → se
  muestra con las columnas nuevas vacías.

## 5. Criterios de Aceptación (Definition of Done)

- [ ] Desde Preparar se inicia un espresso con una receta de espresso y con la entrada libre.
- [ ] Con Iniciar, el shot guarda `firstDropMs` > 0; sin pulsar, empieza con las primeras gotas y
      `firstDropMs = 0`.
- [ ] El shot termina solo con `FLOW_STOPPED` tras 3 s de peso estable.
- [ ] Sin gotas en 60 s tras Iniciar, el shot se cancela y no aparece en el historial.
- [ ] Al retirar la taza, el shot termina con `CUP_REMOVED`, guarda la última lectura antes de
      manipular la taza y queda interrumpido.
- [ ] El aviso suena una vez al llegar a `objetivo − N`, con `N` configurable de 0 a 5 g.
- [ ] La gráfica en vivo y la del detalle muestran la línea del rendimiento, la franja del tiempo y
      la marca de primeras gotas.
- [ ] Las recetas de espresso se crean, editan y validan con las reglas de §3.5, y no se pueden
      compartir por QR. Una receta antigua con método Espresso y pasos se abre como espresso.
- [ ] La comparación de un espresso solo ofrece otros espressos.
- [ ] En Básico solo se ven dosis, rendimiento, ratio y tiempo.
- [ ] Con el ajuste «Sin báscula», Preparar no ofrece el espresso: ni el selector «Filtrado /
      Espresso» ni recetas de espresso en el selector de referencia (revisión 2).
- [ ] Con «Con báscula» y la báscula sin conectar, un espresso no ofrece «Empezar sin báscula» y
      «Empezar» abre la hoja de conexión; el gestor no abre un espresso sin báscula (revisión 2).
- [ ] La copia de seguridad exporta e importa todos los campos nuevos, y una copia antigua se
      importa sin errores.
- [ ] Tests JVM del motor (`EspressoSession`): primeras gotas con y sin botón, picos breves,
      `FLOW_STOPPED`, taza retirada, cancelación a los 60 s, `MAX_DURATION` y el aviso con varios
      `N`.
- [ ] Tests JVM de datos: `RecipeValidator` de espresso, la migración de Room y la copia de
      seguridad (ida y vuelta, y copia antigua). La migración se prueba solo en la JVM: su SQL se
      aplica a los esquemas que exporta Room y se compara con el nuevo, sin tests instrumentados.
- [ ] Solo se ejecutan los tests del spec, y lint/detekt quedan limpios.
- [ ] Prueba manual con la DOT: en 5 shots reales, el rendimiento guardado coincide ±0,5 g con
      pesar la taza, y el shot termina como mucho 3 s después de que deje de caer café.

## 6. Preguntas abiertas

- Los umbrales de `EspressoConfig` son un punto de partida y se calibrarán con la DOT.
- Sin un shot simulado, la única verificación de punta a punta es la DOT real.
- ~~`RecipeFromBrew` (guardar una preparación como receta) con un espresso: ¿crea una receta de
  espresso o se oculta la opción?~~ Resuelta (revisión 1): se oculta en los espressos (§3.5).
- ~~El `FinishReason` de la taza retirada: uno nuevo o uno existente con `interrupted = true`.~~
  Resuelta (revisión 1): uno nuevo, `CUP_REMOVED` (§3.3).
- ~~Revisión 2: con el ajuste «Sin báscula» y una receta de espresso (o un espresso del historial)
  elegida antes de cambiar el ajuste, ¿Preparar la conserva con «Empezar» deshabilitado y un aviso,
  o la quita de la selección?~~ Resuelta (P8, 2026-12-04): se conserva, con «Empezar» deshabilitado
  y el aviso «El espresso necesita la báscula» (§4).
- ~~Revisión 2: ¿«Empezar» abre la hoja de conexión solo en espresso?~~ Resuelta (P9, 2026-12-04):
  solo en espresso. Si faltan los permisos de Bluetooth o está apagado, los pide antes, y queda
  deshabilitado mientras conecta (§3.4).
- ~~Revisión 2: ¿se comparte la comparación de dos espressos como imagen?~~ Resuelta (P10,
  2026-12-04): la acción «Compartir» se oculta al comparar dos espressos, como en el detalle de un
  shot.

## 7. Alternativas descartadas

- **Usar el modo espresso nativo de la báscula (`0x08` modo 3):** no está verificado con la DOT, que
  no tiene pantalla, y la detección en la app funciona con cualquier báscula.
- **Guardar la receta de espresso como un único tramo `POUR`:** no admite un rango de tiempo.
- **Adaptar `BrewSession`:** la inactividad, la estabilidad y el ajuste están pensados para
  pour-over; un motor propio es más simple y no arriesga lo que ya funciona.
- **Rampa objetivo como en pour-over:** el espresso no fluye de forma lineal, y la puntuación de
  ajuste sería engañosa.
