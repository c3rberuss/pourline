# Plan de implementación: SPEC-013 Ajustes de la báscula

| Campo | Valor |
|---|---|
| Spec | [`spec-ajustes-bascula.md`](spec-ajustes-bascula.md) (SPEC-013), "Aprobado, pendiente de plan" (2026-11-27) |
| Estado | **Implementado en `feat/scale-settings` (2026-11-27), sin fusionar.** F0 a F9 hechas y F10 parcial: faltan los tests instrumentales y el E2E por adb (no había emulador libre), la prueba con la DOT real y /code-review. P1 a P7 resueltas por el usuario (§6) |
| Fecha | 2026-11-27 |
| Rama | `feat/scale-settings`, desde `develop` (`39d8c57`) |
| Módulos | `:protocol` (`ScaleCommands`); `:app` (`scale`, `session`, `settings`, `sim`, `ble`, `ui/settings`, navegación); `docs/PROTOCOL.md` y `docs/API.md` |
| Base de datos | Sin cambios. Room no se toca; la báscula recordada sigue en las `SharedPreferences` `"settings"` |
| Pregunta 6.1 | Resuelta con la APK (§1.4) y recogida en el §3.1 del spec: al leer `0x16`, el primer `u16` son **segundos** y la app oficial muestra `a / 60` minutos; el segundo `u16` (`normal_standby`) no lo usa |

El spec no trae fases, así que este plan las define. El orden va de dentro afuera: primero el protocolo (F1), luego
la báscula recordada (F2), la petición con confirmación (F3) y la báscula simulada (F4); después el estado y las
operaciones en el gestor (F5 y F6), la navegación y el ViewModel (F7), la pantalla (F8) y la documentación (F9). F0
mide la línea base y F10 es la verificación. Cada capa se prueba antes de que la siguiente la use.

Al recorrer el código y la APK salieron siete cosas que condicionan el plan:

- **`BleScaleConnection` pasa a `Ready` justo después de *enviar* el handshake** (`ScaleCommands.handshake.forEach
  { send(it) }` y luego `_state.value = ConnectionState.Ready`), no al recibir las respuestas. Al llegar a `Ready`,
  el modelo, el firmware y el número de serie pueden no haber llegado todavía. La báscula recordada se actualiza
  también cuando llegan después (D12).
- **La app oficial no espera el `Ack` del protocolo.** Sus escrituras se dan por buenas en `q2.e.onWriteSuccess`, que
  es la confirmación GATT de fastble, y luego releen el valor. Por eso el spec (§3.2) confirma una escritura con lo
  primero que llegue: el `Ack` correcto o la relectura con el valor pedido. Una relectura con otro valor no decide
  sola: se espera al final del plazo (P7). Para comparar la relectura con lo pedido, `request()` saca el valor pedido
  de la propia trama (D4).
- **La app oficial oculta el sonido en la DOT por modelo, no por falta de respuesta.** Su tabla de capacidades
  (`g5.a` / `f5.b`, `ScaleCapabilities`) dice `hasScreen=false` para la DOT, y `DeviceDetailsActivity.D()` solo lee
  `0x07` con `hasScreen`. El spec (§4) lo lee también en la DOT y lo oculta solo por la regla de los 3 s (R2).
- **Los comandos de apagar y restablecer sí están en la APK** (§1.4): `write(0x0B, [])` y `write(0x19, [])`. Siguen
  fuera de alcance, como dice el spec; se documentan en `PROTOCOL.md`, con `0x1C`, como "Código, sin verificar" (F9).
- **Tras olvidar, el destino del gestor sigue apuntando a la báscula olvidada.** `ScaleSessionManager.target` se
  conserva tras `disconnect()` para "Reintentar", y la tarjeta de Preparar nombra `target?.name ?: remembered?.name`.
  `forgetScale()` lo borra (D15).
- **Hoy no hay forma de abrir Ajustes con una preparación en curso:** Ajustes solo se abre desde la raíz de Preparar
  y la sesión tapa la barra inferior. La regla del §4 se implementa igual en el gestor y en la pantalla, y se prueba
  abriendo la sesión desde el test (F6 y F8).
- **Los logs de `BleScale` no muestran los `Ack`:** solo registran `TX` y `RX sin interpretar`. La verificación manual
  del §5 ("se ve si llega `Ack`, la relectura o las dos") necesita registrar las respuestas (D5).

No hay detekt ni ktlint en el proyecto. Como en los planes anteriores, el control es `:app:lintDebug`, y el estilo es
el del código que rodea a cada cambio (dos espacios, KDoc en español).

## 1. Punto de partida

### 1.1 Se reutiliza

| Pieza | Uso |
|---|---|
| `protocol/ScaleCommands.kt`: `read`, `write`, `setSound`, `setDeviceName`, `setSensitivity(level)` (suma 1), `setPrecision`, `setWeightUnit` | Las tramas de los cambios. Solo se añaden `setStandbyTime` y `forgetDevice` y se amplía `handshake`. |
| `protocol/ScaleMessageParser.kt` | Ya interpreta `Sound`, `SerialNumber`, `StandbyTime(first, second)`, `Sensitivity` (byte 0 con `len == 1`, byte 1 con `len >= 2`, igual que la APK), `Precision`, `ForgetDevice` y `Ack`. **No cambia.** `request()` usa una instancia nueva para sacar el valor pedido de una escritura (D4). |
| `scale/ScaleConnection.kt` (`state`, `messages`, `send`) | La base de `request()`. Solo gana `mtuNegotiated` con valor por defecto (D5). |
| `session/ScaleSessionManager.kt`: `connection`, `_target`, `onMessage`, el colector de estado de `init`, `rememberRealScale`, `disconnect`, `closeConnection` | El gestor sigue siendo el dueño de la conexión y publica el estado nuevo (§3.3). La lógica nueva va en una clase aparte (D8). |
| `session/ScaleUiState.kt`: `deviceName`, `model`, `firmware`, `unit`, `batteryPercent`, `isSimulated`, `hasSession`, `scaleless`, `countdownS`, `reduce` | La información y la unidad de la pantalla (§3.3), y la base de `brewInProgress` (D11). |
| `settings/ConnectionSettings.kt` (`remember`, `exportInto`, `restoreFrom`, `read`) y `SettingsSnapshot` | La persistencia de la báscula recordada. `SettingsSnapshot` no cambia: los campos nuevos no viajan en la copia. |
| `ble/BluetoothEnvironment.kt` (`permissionsGranted`, `enabled`) y `BLUETOOTH_PERMISSIONS` | El botón "Conectar" sin conexión, como en Preparar (D24). |
| `ui/components`: `AntCard`, `AntListItem`, `AntSwitch(loading)`, `AntSegmented(enabled)`, `AntSelect(enabled, testTag)`, `AntModal(danger, testTag)`, `AntFormItem(error, errorTag, help)`, `AntInput(status)`, `AntMessageHost` / `showAntMessage`, `AntIcons.Edit`, `AntIcons.Right` | Todos los controles de la pantalla. No hace falta ningún componente nuevo. |
| `settings/ExperienceMode.kt` (`ExpertFeature`, `ExperienceMode.shows`, `LocalExperienceMode`) | Sensibilidad y precisión solo en Experto (D21). |
| `test/.../session/ScaleTestFakes.kt` (`FakeScaleConnection`, `RecordingConnectionFactory`, `FakeScaleMemory`, `FakeNotifier`) y `test/.../settings/FakeSharedPreferences.kt` | La base de los tests JVM. |
| `androidTest/.../ui/TestAppDependencies.kt` (`TestApp`, `FakeBluetoothEnvironment`, `connectionFor`, `connectionsMade`, `skipOnboarding(mode)`) | La base del test instrumentado. Toda conexión, también la "real", es una `SimulatedScaleConnection`. |

### 1.2 Falta o hay que corregir

- `ScaleCommands` no tiene `setStandbyTime` ni `forgetDevice`, y `handshake` no lee `0x12`, `0x07`, `0x17` ni `0x16`.
- No existe ningún helper de petición con respuesta en `:app` (solo el ejemplo de `docs/API.md` §6).
- `ScaleConnection` no expone si se negoció el MTU. `BleScaleConnection.onMtuChanged` solo lo registra en el log.
- `RememberedScale` solo tiene `address` y `name`; `ScaleMemory` no tiene forma de olvidar.
- `SimulatedScaleConnection.connect()` envía su propia lista de lecturas (sin precisión, número de serie, sonido,
  sensibilidad ni auto-apagado). `respondRead` no contesta a esos comandos y `handleWrite` solo guarda la tara, el
  temporizador y la unidad (al resto le manda el `Ack` sin guardar nada).
- `ScaleSessionManager` no tiene estado de los ajustes ni operaciones para cambiarlos. `ScaleUiState` no sabe si hay
  una "preparación en curso" en el sentido del §4.
- `SettingsScreen` no tiene la fila "Mi báscula" y no existe la clave de navegación ni la pantalla.
- `BluetoothEnvironment` no sabe si el teléfono tiene una báscula emparejada.

### 1.3 Discrepancias entre el spec y el código o la APK

Las diferencias con la app oficial que salieron en la primera versión del plan (confirmación sin `Ack`, sonido
oculto en la DOT, olvidar sin conexión, motivo de dejar fuera apagar y restablecer, estado `Reading` y parámetro
`reread`) ya están recogidas en el spec. Quedan estas, que son del código:

| # | Spec | Código real | Ajuste que propone el plan |
|---|---|---|---|
| 1 | §3.4: los campos nuevos "se actualizan cada vez que la báscula real llega a `Ready`". | `BleScaleConnection` llega a `Ready` antes de recibir las respuestas del handshake. | Se recuerdan al llegar a `Ready` y también cuando llegan el modelo, el firmware o el número de serie después (D12). |
| 2 | §3.4: los campos "no entran en la copia de seguridad". | `ConnectionSettings.restoreFrom` reescribe la dirección y el nombre; si la copia trae otra báscula, el modelo, el firmware y el número de serie guardados serían de la anterior. | `restoreFrom` los borra si la dirección restaurada no es la guardada (D14). |
| 3 | — | `ExperienceModeTest.the table covers the features…` espera 17 funciones de Experto. | Es la única expectativa existente que cambia: pasa a 18 con la nueva (D21). |

### 1.4 Hallazgos en la APK (`com.timemore.blackmirror` v2.6.0)

El parser de la app oficial (`ble.BleService$15.onCharacteristicChanged`) no se descompila con las opciones normales
("Method dump skipped"). Se leyó con
`jadx --no-imports --show-bad-code --comments-level debug --single-class com.timemore.blackmirror.ble.BleService`,
sobre la APK y en un directorio del scratchpad, sin ejecutar nada de ella.

| Tema | Lo que hace la app oficial | Dónde (nombres de jadx) |
|---|---|---|
| **Lectura de `0x16` (pregunta 6.1)** | Si `len >= 2`, `a = u16 BE` de los bytes 0–1; si `len == 4`, `b = u16 BE` de los bytes 2–3. `ble.a.toString()` los llama `timing_standby` (a) y `normal_standby` (b). La pantalla guarda `a / 60` (división entera) como minutos. `M()` oculta la fila si vale `-1` y solo pinta "N min" si es mayor que 0; si no, registra "待机时长获取失败，无需更新" (no se actualiza). `b` no se usa. | `BleService$15` (bloque `L24c`), `ble.a`, `DeviceDetailsActivity.onMessageEvent` (`"updateUIStandbyTime"`: `f10631c = aVar2.f9725a / 60`), `DeviceDetailsActivity.M()` |
| Escritura de `0x16` | Los botones − y + llaman a `G(min ± 1)` solo dentro de 1–99. `G(min)` escribe `[u16 BE (min × 60), 0, 0]` y, al confirmarse la escritura GATT, relee `0x16`. | `DeviceDetailsActivity.k()`, `l()` y `G()` |
| Sensibilidad y precisión | Sensibilidad: opciones Alta, Media y Baja; escribe `0x17 [5, índice + 1]`. Precisión: Alta y Baja; escribe `0x18 [índice == 1 ? 10 : 1]`. Lectura: sensibilidad 1 Alta, 2 Media, otro Baja; precisión 1 Alta, 10 Baja, otro se ignora. Tras escribir, relee todo (`D()`). | `ui.device.d.onItemClick`, `DeviceDetailsActivity.N()`, `n()`, `m()` |
| Nombre | Máximo 20 bytes UTF-8 en las básculas 2025 (14 en la doble antigua); vacío no. Escribe `0x0C` y relee `0x0C` para comparar. No baja el límite sin MTU. | `ui.device.d.onResult` |
| Número de serie | Se lee `0x12` en la pantalla de información. | `DeviceInfoActivity` (`c.p(18)`) |
| Capacidades | DOT: `requiresBond=true`, `hasScreen=false`, `supportsBrightness=false`. Basic 3: `hasScreen=true`. ESPRO: `hasScreen=true`, `supportsBrightness=true`. `D()` lee `0x17`, `0x16`, `0x18` y `0x10` en todas las básculas 2025, `0x07` solo con pantalla y `0x25` solo con brillo. | `g5.a`, `f5.b`, `DeviceDetailsActivity.D()` |
| Olvidar | Conectada: `write(0x1A, [])`; al confirmarse la escritura espera 1,5 s y quita el vínculo. Si no puede, pide desvincularla a mano y abre `android.settings.BLUETOOTH_SETTINGS`. Desconectada: quita el vínculo y el registro sin enviar nada. | `ui.device.f` (caso 1), `DeviceDetailsActivity.x()` y `z()` |
| Apagar *(fuera de alcance)* | `write(0x0B, [])`, solo con la báscula conectada. | `ui.device.g` (caso 0) |
| Restablecer *(fuera de alcance)* | `write(0x19, [])`; al confirmarse, a los 1,5 s se desconecta. | `ui.device.f` (caso 0) |
| `0x1C` *(fuera de alcance)* | "Desconectar": `write(0x1C, [])` antes de cerrar la conexión a mano o al cambiar de báscula; espera a que la báscula corte. `ble.c.r` agrupa `0x0B`, `0x19`, `0x1A` y `0x1C` como comandos "terminales". | `BleService` ("manual disconnect: enqueue command 0x1C"), `ble.c.r` |

## 2. Decisiones que completan el spec

Marcadas como "(concreta)" si eligen entre opciones que el spec deja abiertas, y como "(amplía)" si añaden algo que
el spec no dice.

### 2.1 Protocolo

| ID | Tema | Decisión | Motivo |
|---|---|---|---|
| D1 | Comandos nuevos (concreta §3.1) | `fun setStandbyTime(minutes: Int): Frame` con `require(minutes in STANDBY_MIN_MINUTES..STANDBY_MAX_MINUTES)` (1 y 99, constantes públicas de `ScaleCommands`) y payload `[(s ushr 8), s, 0, 0]` con `s = minutes * 60`. `fun forgetDevice(): Frame = write(Cmd.FORGET_DEVICE, ByteArray(0))`. KDoc con el origen en la APK. | Es la trama de `DeviceDetailsActivity.G()` y de `ui.device.f`. El rango es el de los botones − y + de la app oficial. |
| D2 | Handshake (concreta §3.1) | Las 8 lecturas actuales, en su orden, y al final `SERIAL_NUMBER`, `SOUND`, `SENSITIVITY` y `STANDBY_TIME`. El KDoc pasa a decir de dónde sale cada lectura (`BleService.a0()`, `DeviceDetailsActivity.D()` y `DeviceInfoActivity`). | Al final no retrasan las lecturas que ya se usaban (batería, modelo, unidad). |
| D3 | Lectura de `0x16` (resuelve 6.1) | `fun standbyMinutes(message: ScaleMessage.StandbyTime): Int?` (nueva, en `session/ScaleDeviceSettings.kt`) devuelve `message.first / 60` (división entera) si es al menos 1, y `null` si no. `second` se ignora. El parser no cambia. | Es exactamente lo que hace la app oficial (§1.4). Un valor de menos de un minuto no actualiza el control, como en `M()`. |

### 2.2 Petición con confirmación y conexión

| ID | Tema | Decisión | Motivo |
|---|---|---|---|
| D4 | `request()` (concreta §3.2) | En `scale/ScaleRequest.kt` (nuevo): `const val REQUEST_TIMEOUT_MS = 3_000L`; `suspend fun ScaleConnection.request(frame: Frame, timeoutMs: Long = REQUEST_TIMEOUT_MS, reread: Boolean = frame.op == Op.WRITE): RequestResult`; `sealed interface RequestResult { data class Confirmed(val value: ScaleMessage? = null); data object Rejected; data object NoResponse; data object Disconnected }`, donde `value` es la relectura si fue ella la que confirmó y `null` si confirmó el `Ack`. Comportamiento: (1) si `state.value != Ready`, `Disconnected` sin enviar nada; (2) se suscribe a `messages` con `launch(start = CoroutineStart.UNDISPATCHED)` hacia un `Channel(UNLIMITED)` **antes** de enviar, y vigila `state`; (3) un único `withTimeoutOrNull(timeoutMs)` cubre todo el intercambio; al vencer da `NoResponse`, salvo el caso de (5); (4) una **lectura** se confirma con el primer mensaje cuyo `valueCmd` es el de la trama; (5) una **escritura con `reread`** calcula `requested = requestedValue(frame)` (con `require`: una trama sin valor que releer, como `forgetDevice()`, lanza `IllegalArgumentException`), envía la escritura y, **justo después y sin esperar al `Ack`**, `ScaleCommands.read(frame.cmd)`. Mientras dura el plazo, con cada mensaje de ese `cmd`: `Ack(success = true)` → `Confirmed(null)` en el acto; `Ack(success = false)` → `Rejected` en el acto; un valor (relectura o notificación) que cumple `sameSetting(valor, requested)` → `Confirmed(valor)` en el acto; un valor distinto **no decide**: se anota (`sawOtherValue = true`) y se sigue esperando. Al vencer el plazo sin decisión: `Rejected` si `sawOtherValue`, y `NoResponse` si no llegó nada; (6) una **escritura sin `reread`** solo la decide su `Ack`: `true` → `Confirmed(null)`, `false` → `Rejected`; los valores, `ForgetDevice(code)` incluido, se ignoran; (7) si `state` deja `Ready`, `Disconnected`; (8) si lanza el envío de la escritura, `Disconnected` si la conexión ya no está en `Ready` y `NoResponse` si sigue; si solo falla el envío de la relectura, se sigue esperando el `Ack` hasta el plazo. En el mismo archivo: `internal val ScaleMessage.valueCmd: Int?` (asocia cada mensaje de valor a su `Cmd`: `Sound` → `SOUND`, `UnitChanged` → `WEIGHT_UNIT`, `DeviceName` → `DEVICE_NAME`, etc.); `internal fun requestedValue(frame: Frame): ScaleMessage?` (interpreta el payload de la escritura con un `ScaleMessageParser()` nuevo como si fuera la respuesta a una lectura, `Frame(Op.READ, frame.cmd, frame.payload)`, y da `null` si sale `Unknown`); `internal fun sameSetting(a: ScaleMessage, b: ScaleMessage): Boolean` (`StandbyTime` compara solo `first`; `DeviceName` compara `cleanDeviceText` de los dos; el resto, `==`); y `fun cleanDeviceText(text: String?): String?` (quita los `\u0000`, recorta y da `null` si queda vacío). | Es la regla del §3.2: confirma lo primero que llegue, `Ack` o relectura, porque no se sabe si la DOT manda `Ack`. Una relectura con el valor viejo no rechaza en el acto (P7): si la báscula aplica el cambio con retraso, o manda el `Ack` después de contestar a la lectura, el `Ack` o el valor nuevo aún pueden llegar dentro del plazo. La relectura sale sin esperar al `Ack`; si no, sin `Ack` habría que agotar el plazo. Sacar el valor pedido de la trama mantiene la firma del spec y evita que el gestor y `request()` tengan dos ideas distintas de "lo pedido": el payload de cada escritura de ajuste se interpreta igual que su respuesta (`[5, nivel]` da `Sensitivity(nivel)`, `[hi, lo, 0, 0]` da `StandbyTime(s, 0)`). La relectura del auto-apagado puede traer otro `normal_standby`, y el nombre releído, bytes nulos; por eso `sameSetting` no compara esos detalles. Un plazo único se prueba con un solo `advanceTimeBy(3_000)`. `valueCmd`, `requestedValue` y `sameSetting` van en `:app` para no tocar `:protocol` más de lo que pide el spec. |
| D5 | MTU y logs (concreta §3.6; amplía con los logs) | `ScaleConnection` gana `val mtuNegotiated: Boolean get() = true`. `BleScaleConnection` guarda el MTU de `onMtuChanged` cuando `status == GATT_SUCCESS` y devuelve `true` si es al menos `MIN_MTU_FOR_LONG_NAME = 31` (3 de ATT + 8 de trama + 20 de nombre). En `onNotification`, registra con `Log.d(TAG, "RX $message")` todo mensaje que no sea `Weight` ni `Unknown` (el peso llega a 10 Hz). | El límite de 12 bytes del §3.6 depende del MTU, y solo la conexión BLE lo sabe. El valor por defecto deja intactas la simulada y las conexiones de los tests. Sin el log de `RX`, la verificación manual no puede ver si llega el `Ack`, la relectura o las dos, ni en qué orden. |

**Criterio de confirmación por operación.** Todas tienen un único plazo de 3 s. Confirman y rechazan en el acto los
mensajes de las columnas; un valor distinto del pedido no decide solo. Al vencer el plazo sin decisión, el resultado
es `Rejected` si llegó algún valor distinto del pedido, y `NoResponse` si no llegó nada:

| Operación | Escritura | Relectura | Confirmada con | Rechazada con |
|---|---|---|---|---|
| `setSound`, `setSensitivity`, `setPrecision`, `setUnit` | `0x07`, `0x17`, `0x18`, `0x06` | Sí, del mismo comando | `Ack` correcto, o un valor (relectura o notificación) igual al pedido | `Ack` con `success = false`; o, al vencer el plazo, un valor distinto del pedido sin `Ack` correcto ni valor pedido después |
| `setStandbyMinutes` | `0x16 [u16 s, 0, 0]` | Sí, `0x16` | `Ack` correcto, o `StandbyTime` con el mismo `first` (segundos); el segundo `u16` no cuenta | `Ack` con error; o, al vencer el plazo, `StandbyTime` con otros segundos sin `Ack` correcto ni valor pedido después |
| `rename` | `0x0C` con el nombre recortado | Sí, `0x0C`, como hace la app oficial | `Ack` correcto, o el `DeviceName` releído igual al pedido tras quitar bytes nulos y espacios | `Ack` con error; o, al vencer el plazo, otro nombre releído sin `Ack` correcto ni el nombre pedido después |
| `forgetScale` | `0x1A []` | No (`reread = false`): no hay valor que releer | Solo el `Ack` correcto | Solo el `Ack` con error. El gestor desconecta y olvida con cualquier resultado (§3.6), así que el resultado solo cambia el log |

Si confirma el `Ack` y la relectura llega después con otro valor (la báscula aceptó pero no aplicó), el gestor la
recibe por `onMessage` como cualquier otro valor y el control pasa a mostrarlo, sin error (D9).

### 2.3 Estado y gestor

| ID | Tema | Decisión | Motivo |
|---|---|---|---|
| D6 | Tipos (concreta §3.3) | En `session/ScaleDeviceSettings.kt` (nuevo): `sealed interface DeviceSetting<out T> { data object Reading; data object Unsupported; data class Known<T>(val value: T, val pending: T? = null, val error: SettingError? = null) }`; `enum class SettingError { REJECTED, NO_RESPONSE }`; `data class ControlChange<out T>(val pending: T? = null, val error: SettingError? = null)`; `data class ScaleDeviceSettings(sound, sensitivity, precision, standbyMinutes: DeviceSetting<…> = Reading, serialNumber: String? = null, unitChange: ControlChange<WeightUnit> = ControlChange(), renameChange: ControlChange<String> = ControlChange(), nameMaxBytes: Int = NAME_MAX_BYTES, forgetting: Boolean = false)`. | `Reading` es el del §3.3 y distingue "todavía no" de "no contesta". Los campos de cambio son los que el §3.3 deja añadir al plan. Los valores de la unidad y el nombre siguen en `ScaleUiState`, como pide el §3.3; solo su cambio en curso y su error van aquí. |
| D7 | Sensibilidad y precisión (concreta §3.1) | En el mismo archivo: `enum class Sensitivity(val level: Int) { HIGH(1), MEDIUM(2), LOW(3) }` con `fromLevel(level)` (1 Alta, 2 Media, otro Baja) y `enum class Precision(val value: Int) { HIGH(1), LOW(10) }` con `fromValue(value): Precision?` (`null` con otro valor, que se ignora). La escritura usa `ScaleCommands.setSensitivity(s.level - 1)` y `ScaleCommands.setPrecision(p.value)`. | Las etiquetas y los valores de la tabla del §3.1, confirmados en la APK. |
| D8 | Controlador aparte (concreta §3.3) | Clase nueva `session/ScaleDeviceController.kt` (`internal class ScaleDeviceController(scope: CoroutineScope, unsupportedAfterMs: Long = UNSUPPORTED_AFTER_MS)`, con `UNSUPPORTED_AFTER_MS = 3_000L`). Publica `settings: StateFlow<ScaleDeviceSettings>` y tiene `reset()`, `onReady(mtuNegotiated: Boolean)`, `onLost()`, `onMessage(message)`, `begin(control: DeviceControl, pending: Any)`, `complete(control: DeviceControl, result: RequestResult)` y `setForgetting(Boolean)`, con `enum class DeviceControl { SOUND, SENSITIVITY, PRECISION, STANDBY, UNIT, NAME }`. El gestor lo crea, expone `val deviceSettings: StateFlow<ScaleDeviceSettings>` y le reenvía: `reset()` en `connect()`, `onReady` y `onLost` desde el colector de estado de `init` (con el mismo `lost` que ya calcula), y cada mensaje desde `onMessage`. | El gestor tiene más de 1 000 líneas. La máquina de estados de los ajustes se prueba aparte y no toca el camino de la sesión. |
| D9 | Ciclo de un ajuste (concreta §3.6 y §4) | `reset()` deja todo en `Reading`. `onReady` fija `nameMaxBytes` (20, o 12 sin MTU) y arranca un `Job` que, a los 3 s, pasa a `Unsupported` lo que siga en `Reading`. Cada valor que llega, sea respuesta o notificación, pasa a `Known(value)` y conserva el `pending` que hubiera. `onLost()` cancela el `Job` y borra los `pending` sin error. Los valores `Known` se quedan hasta el siguiente `reset()`, que hace `connect()`. La pantalla muestra `pending ?: value`. | La notificación espontánea (US-8) siempre manda, también durante un cambio. Si el cambio falla, el control vuelve al último valor que dio la báscula, que es "el valor anterior" cuando nada lo cambió entre medias. |
| D10 | Resultado de un cambio (concreta §3.6) | `complete` con `Rejected` o `NoResponse` borra el `pending` y pone el `error`; con `Disconnected` lo borra sin error (la pantalla pasa a la vista sin conexión, §4). Con `Confirmed(value)`, el gestor pasa antes por `onMessage` `value ?: requestedValue(frame)`: la relectura si fue ella la que confirmó, o el valor pedido si confirmó el `Ack` (idempotente si la relectura llega después con el mismo valor); luego el controlador borra `pending` y `error`. `begin` borra el error anterior de ese control. El ViewModel convierte cada error nuevo en un snackbar con `newSettingErrors(old, new): List<SettingError>` (D26). | El `error` del §3.3 queda como estado y se prueba en la JVM. El snackbar sale una sola vez por fallo, también al volver a la pantalla, porque el ViewModel solo compara desde su primera observación. Pasar el valor por `onMessage` evita un parpadeo del valor viejo, actualiza el nombre y la unidad de `ScaleUiState` también cuando solo llegó el `Ack`, y conserva el borrado de la dosis al cambiar de unidad. Con un rechazo por relectura, el valor releído ya pasó por `onMessage` y es el que queda. |
| D11 | Preparación en curso (concreta §4) | `ScaleUiState` gana `val brewInProgress: Boolean get() = countdownS != null \|\| brew.phase is BrewPhase.Active \|\| (hasSession && (scaleless \|\| brew.phase is BrewPhase.Armed))`. | Es la lista del §4: pasos previos (`Armed` con sesión), cuenta atrás, `Armed` o `Active` con báscula y cualquier sesión sin báscula. El resumen con báscula (`Finished`) no cuenta. Es un getter: `ScaleUiState` no gana campos ni trabajo en `publish()`. |
| D18 | Guardas de las operaciones (concreta §3.6 y §4) | `setSound(enabled: Boolean)`, `setSensitivity(level: Sensitivity)`, `setPrecision(precision: Precision)`, `setStandbyMinutes(minutes: Int)`, `setUnit(unit: WeightUnit)` y `rename(name: String)` no envían nada si: la conexión no está en `Ready`, `brewInProgress`, `forgetting`, ese control tiene un `pending`, el ajuste no es `Known` (o la unidad ya es esa), el valor es el actual, o los minutos están fuera de 1–99. Si pasan, `begin(...)` y `scope.launch { complete(control, connection.request(frame)) }`. | Sin cola de cambios (§4) y sin escrituras inútiles. Los minutos fuera de rango harían lanzar a `setStandbyTime`. |
| D16 | Renombrar (concreta §3.6) | `fun checkScaleName(text: String, maxBytes: Int): ScaleNameCheck` (nueva, en `ScaleDeviceSettings.kt`), con `data class ScaleNameCheck(val name: String, val bytes: Int, val maxBytes: Int, val error: NameError?)`, `remaining = maxBytes - bytes` y `enum class NameError { EMPTY, TOO_LONG }`. Recorta con `trim()` y cuenta `encodeToByteArray().size`. `rename` vuelve a comprobarlo con `deviceSettings.nameMaxBytes` y no envía nada si no vale. Al confirmarse (por `Ack` o por la relectura de `0x0C`, tabla de D4), con un destino `ScaleTarget.Real`: `memory.remember(…copy(name = nuevo))` y `_target.value = real.copy(name = nuevo)`. Con la simulada no se toca ni la memoria ni el destino. | La misma regla en el diálogo y en el gestor. Actualizar el destino hace que la tarjeta de Preparar muestre el nombre nuevo sin reconectar. |
| D17 | Unidad (concreta §3.6) | `setUnit` usa `ScaleCommands.setWeightUnit(unit)` con `request()`; la relectura es `UnitChanged`. `toggleUnit()` no cambia. | Al pasar el valor por `onMessage` (D10) se borra la dosis capturada, como hoy al cambiar de unidad. |

### 2.4 Báscula recordada y olvidar

| ID | Tema | Decisión | Motivo |
|---|---|---|---|
| D12 | Campos y actualización (concreta §3.4) | `data class RememberedScale(val address: String, val name: String, val model: ScaleModel? = null, val firmware: String? = null, val serialNumber: String? = null)`. `rememberRealScale()` mezcla con la recordada si la dirección es la misma (un campo `null` conserva el guardado) y solo escribe si algo cambia. Se llama al llegar a `Ready` y cuando llega `Model`, `FirmwareVersion` o `SerialNumber` con la conexión en `Ready` y un destino `Real`. Los textos pasan por `cleanDeviceText` (D4, en `scale/ScaleRequest.kt`). | Discrepancia 1. Sin la mezcla, cada conexión borraría la información hasta que volviera a llegar. Los textos de firmware pueden traer bytes nulos, como el modelo. |
| D13 | Persistencia y olvidar (concreta §3.4) | `ConnectionSettings` gana `KEY_MODEL = "last_scale_model"` (el `name` del enum; uno desconocido se lee como `null`), `KEY_FIRMWARE = "last_scale_firmware"` y `KEY_SERIAL = "last_scale_serial"`. `remember` escribe los cinco con `putOrRemove`. `ScaleMemory` gana `fun forget()`: `ConnectionSettings.forget()` borra las cinco claves y publica `null`; `use_scale` no cambia. `NoScaleMemory` y `FakeScaleMemory` lo implementan. | El §3.4 pide borrar la báscula entera. El modo con o sin báscula es una elección del usuario y no depende de tener una recordada. |
| D14 | Copia de seguridad (concreta §3.4) | `exportInto` no cambia: no exporta las claves nuevas (`SettingsSnapshot` no tiene campos para ellas). `restoreFrom` borra las tres en la misma edición si `snapshot.lastScaleAddress` no es la dirección guardada. | Discrepancia 2: una copia de otro teléfono no deja el número de serie de una báscula con el nombre de otra. |
| D15 | Olvidar (concreta §3.6) | `fun forgetScale(): Deferred<Unit>?` en el gestor; devuelve `null` si las guardas de D18 lo impiden. Con un destino `Real`: `setForgetting(true)` y `scope.async` con `request(ScaleCommands.forgetDevice(), reread = false)`. Con cualquier resultado: `disconnect()`, `memory.forget()`, `_target.value = null` y `setForgetting(false)`. Con la simulada: solo `disconnect()`, sin enviar `0x1A` ni tocar la memoria ni el destino. | El §3.6 y el §4: se olvida haya `Ack` o no. Corre en el `scope` del gestor, así que salir de la pantalla no lo corta. Sin destino, Preparar ya no ofrece "Conectar" con la báscula olvidada. |
| D19 | Vínculo del teléfono (concreta §3.6) | `BluetoothEnvironment` gana `fun isBonded(address: String): Boolean = false`. `AndroidBluetoothEnvironment` lo implementa con `adapter.getRemoteDevice(address).bondState == BOND_BONDED`, solo con `permissionsGranted()`, y captura `SecurityException` e `IllegalArgumentException` (devuelve `false`). El ViewModel captura la dirección antes de olvidar y, al terminar, lo consulta. | El valor por defecto no rompe los dos falsos que ya existen. Sin permiso no se puede saber, y entonces no se avisa. |

### 2.5 Báscula simulada

| ID | Tema | Decisión | Motivo |
|---|---|---|---|
| D20 | Respuestas y escrituras (concreta §3.5) | `connect()` envía `ScaleCommands.handshake` en lugar de su lista propia. Estado nuevo en memoria: `sound = true`, `sensitivityLevel = 2`, `precision = 10` (la de hoy), `standbySeconds = 600`, `name = "DOT simulada"` y `const val SERIAL = "SIM-0001"`. `respondRead`: `SOUND` → `[0/1]`, `SENSITIVITY` → `[nivel]`, `PRECISION` → `[precisión]`, `STANDBY_TIME` → `[u16 segundos, 0, 0]`, `DEVICE_NAME` → el nombre guardado y `SERIAL_NUMBER` → `SIM-0001`. `handleWrite`: `SOUND`, `SENSITIVITY` (byte 1), `PRECISION` (solo 1 o 10), `STANDBY_TIME` y `DEVICE_NAME` guardan el valor; los cuatro primeros lo notifican con `Op.NOTIFY` antes del `Ack` genérico, como ya hacen la unidad y el temporizador. `FORGET_DEVICE` solo recibe el `Ack`. | El §3.5. El nombre no se notifica porque la tabla del §9 de `PROTOCOL.md` no marca `0x0C` como notificable. Con la regla de D4, en la simulada confirma la notificación del valor nuevo, que llega antes que el `Ack`; el nombre lo confirma el `Ack`. Con 10 min, el valor inicial está en la lista, y los tests eligen otro. |

### 2.6 Interfaz

| ID | Tema | Decisión | Motivo |
|---|---|---|---|
| D21 | Experto (concreta §3.6) | `ExpertFeature.SCALE_TUNING` (nueva: "sensibilidad y precisión de la báscula"). La pantalla lee `LocalExperienceMode.current.shows(ExpertFeature.SCALE_TUNING)`. | Las reglas del modo viven en `ExperienceMode.shows`, como en SPEC-005. Discrepancia 3. |
| D22 | Navegación y fila (concreta §3.6) | `@Serializable data object ScaleDevice : NavKey` en `NavigationKeys.kt`. `tabEntry<ScaleDevice>` en `Navigation.kt`, con `ScaleDeviceScreen(viewModel { ScaleDeviceViewModel(deps.scaleSession, deps.scaleMemory, deps.bluetooth) }, onBack = ::back, onOpenPrepare = { stack.popToRoot() })`. `SettingsScreen` gana `onOpenScaleDevice: (() -> Unit)? = null` y, dentro de la tarjeta "Báscula" y solo con `useScale`, un `AntListItem` con `settings_scale_device`, la descripción `settings_scale_device_hint`, el icono `AntIcons.Right` y `testTag("settings_scale_device")`. `Navigation.kt` pasa `{ stack.add(ScaleDevice) }`. | La fila es parte de la sección "Báscula" (§3.6). El parámetro opcional no cambia `SettingsScreenTest`. Ajustes solo se abre desde Preparar, así que `popToRoot()` vuelve a Preparar. |
| D23 | Diseño (concreta §3.6) | **Conectada** (`testTag("scale_device_connected")`): tarjeta "Información" con filas nombre (con un `AntIconButton(AntIcons.Edit)`, `scale_device_rename`), modelo, firmware, número de serie y batería (`scale_battery_short`); tarjeta "Ajustes" con sonido (`AntSwitch`, `loading` mientras aplica), unidad (`AntSegmented` g/oz), auto-apagado (`AntSelect` con `standbyOptions`) y, en Experto, sensibilidad (`AntSegmented` Alta/Media/Baja) y precisión (`AntSegmented` Alta/Baja); un ajuste `Reading` muestra la fila con `AntSpin` pequeño y uno `Unsupported` no se compone; debajo de un control que aplica va `scale_device_applying`. Tarjeta "Acciones" con `AntButton(danger)` "Olvidar esta báscula". Con `busy`, todos los controles, el lápiz y "Olvidar" se deshabilitan y arriba va una `AntAlert` informativa con `scale_device_busy`. **Sin conexión** (`scale_device_offline`): la tarjeta de la recordada (nombre, modelo, firmware y número de serie; sin batería), la nota `scale_device_offline_hint` y el botón de D24 (con `scale_device_connecting` y deshabilitado mientras conecta). **Sin báscula** (`scale_device_none`): `AntEmpty` con `scale_device_none_title`, `scale_device_none_hint` y "Ir a Preparar". Un valor desconocido se muestra como `scale_device_value_unknown` ("—"); el modelo `UNKNOWN`, como `scale_device_model_unknown`, y el resto con `ScaleModel.displayName`. | El §3.6 tabla por tabla. `displayName` de `UNKNOWN` está en español en `:protocol`. |
| D24 | "Conectar" sin conexión (concreta §3.6) | `enum class OfflineAction { GRANT, ENABLE, CONNECT }` según permisos y Bluetooth. La pantalla lanza `BLUETOOTH_PERMISSIONS` con `RequestMultiplePermissions` (y conecta si se conceden), `BluetoothAdapter.ACTION_REQUEST_ENABLE`, o `viewModel.connect()`, que conecta a `ScaleTarget.Real(address, name)` de la recordada. `LifecycleEventEffect(ON_RESUME)` relee los permisos. Reutiliza `scale_card_grant`, `scale_card_enable` y `scale_card_connect`. | Es el mismo camino que la tarjeta de Preparar; sin permisos ni Bluetooth, la conexión fallaría. |
| D25 | Diálogos (concreta §3.6) | **Renombrar** (`ui/settings/ScaleRenameDialog.kt`, nuevo): `Dialog` + `AntCard` como `AntModal`, con `AntFormItem` + `AntInput` (`scale_rename_input`), el contador `scale_device_rename_bytes_left` (`scale_rename_counter`), el error (`scale_rename_error`, `scale_device_rename_empty` o `scale_device_rename_too_long`) y "Guardar" (`scale_rename_save`) deshabilitado si `checkScaleName` no vale. **Olvidar**: `AntModal(danger = true, testTag = "scale_forget_dialog")`; el botón queda en "Olvidando…" mientras `forgetting`. **Desvincular**: si `isBonded`, `AntModal(testTag = "scale_unpair_notice")` con `scale_device_unpair_text`, "Abrir ajustes de Bluetooth" (`Settings.ACTION_BLUETOOTH_SETTINGS`) y "Entendido". | El §3.6, con el botón a los ajustes de Bluetooth que pide el paso 3 de "Olvidar" (P5, aceptada). |
| D26 | ViewModel y estado puro (concreta §3.6) | `ui/settings/ScaleDeviceState.kt` (nuevo, JVM): `sealed interface ScaleDeviceView { data class Connected(name, model, firmware, serial, batteryPercent, unit, simulated, settings, busy); data class Offline(scale: RememberedScale, connecting: Boolean, action: OfflineAction); data object NoScale }` y `fun scaleDeviceView(scale: ScaleUiState, settings: ScaleDeviceSettings, remembered: RememberedScale?, target: ScaleTarget?, permissions: Boolean, bluetoothOn: Boolean): ScaleDeviceView`; `data class StandbyOption(val minutes: Int, val current: Boolean)`, `val STANDBY_PRESETS = listOf(3, 5, 10, 15, 30, 60)` y `fun standbyOptions(currentMinutes: Int?): List<StandbyOption>` (los fijos y, si el actual no está, el actual marcado, todo ordenado); `fun newSettingErrors(old: ScaleDeviceSettings, new: ScaleDeviceSettings): List<SettingError>`. `ui/settings/ScaleDeviceViewModel.kt` (nuevo): `ui: StateFlow<ScaleDeviceView>` (combina `manager.ui`, `manager.deviceSettings`, `memory.lastScale`, `manager.target`, permisos y Bluetooth), `events: Flow<ScaleDeviceEvent>` (`Error(SettingError)` y `Unpair(name)`), y las acciones que delegan en el gestor más `forget()`, `connect()` y `refreshPermissions()`. | La lógica que se puede probar sin Android queda en funciones puras, como `scaleCardState`. El proyecto no tiene tests JVM de ViewModels; el ViewModel se cubre con el test instrumentado. El nombre conectado es `deviceName ?: target.name`, y `busy = brewInProgress \|\| forgetting`. |
| D27 | Cadenas (concreta §3.6) | Las del §3.1, en `values` y `values-en`. `scale_device_value_unknown` solo en `values`, con `translatable="false"`. | Como el resto de la app. Se reutilizan `scale_battery_short`, `scale_back`, `scale_card_grant`, `scale_card_enable` y `scale_card_connect`. |

### 2.7 Pruebas

| ID | Tema | Decisión | Motivo |
|---|---|---|---|
| D28 | Falsos (amplía) | `FakeScaleConnection` gana `override var mtuNegotiated = true` y `var respond: (Frame) -> List<ScaleMessage> = { emptyList() }`, que emite en `messages` dentro de `send`, después de registrar la trama. `FakeScaleMemory` implementa `forget()` y cuenta las llamadas. El `FakeBluetoothEnvironment` de `androidTest` gana `@Volatile var bonded = false` y su `isBonded`. | Con `respond`, un test contesta con el `Ack`, con la relectura o con los dos, en el orden que quiera, en una línea, y comprueba que `request()` se suscribe antes de enviar. |
| D29 | Reloj de los tests | Los tests del gestor siguen el patrón de `ScaleSessionManagerConnectionTest`: `TestCoroutineScheduler`, `UnconfinedTestDispatcher` y `scheduler.advanceTimeBy(…)` para los 3 s. El test de la simulada usa tiempo real (`runBlocking` y `withTimeout(5_000)`), porque la simulada corre en `Dispatchers.Default`. | `withTimeoutOrNull` y `delay` usan el reloj virtual dentro de `scope`. La simulada tarda unos 700 ms en conectar. |

## 3. Fases

Orden: F0 → F1 → F2 → F3 → F4 → F5 → F6 → F7 → F8 → F9 → F10. F2 y F3 dependen solo de F1 y no entre sí; F4, de F1
y F3 (su test usa `request()`). F5 necesita F1, F2 y F3 (`cleanDeviceText`); F6, F3 y F5; F7, F6; F8, F4 y F7. F9
puede ir en cualquier momento después de F3.

| Fase | Contenido | Tamaño | Estado |
|---|---|---|---|
| F0 | Línea base: dispositivos, tests de las clases que se tocan y lint | S | Hecha |
| F1 | Protocolo: `setStandbyTime`, `forgetDevice` y el handshake | S | Hecha |
| F2 | Báscula recordada: modelo, firmware, número de serie, olvidar y copia de seguridad | S | Hecha |
| F3 | Petición con confirmación (`Ack` o relectura), MTU y logs de `RX` | M | Hecha |
| F4 | Báscula simulada: lecturas y escrituras de los ajustes | S | Hecha |
| F5 | Estado de los ajustes en el gestor: lecturas, `Unsupported`, notificaciones e información recordada | M | Hecha |
| F6 | Operaciones: cambios, renombrar, olvidar y preparación en curso | M | Hecha |
| F7 | Navegación, fila en Ajustes, ViewModel, estado puro y vínculo Bluetooth | M | Hecha |
| F8 | Pantalla "Mi báscula", diálogos, textos y test instrumentado | L | Hecha; test instrumental compilado, sin ejecutar |
| F9 | Documentación: `PROTOCOL.md` y `API.md` | S | Hecha |
| F10 | Verificación: tests del spec, lint, E2E por adb y guía de la prueba con la DOT | M | Parcial: JVM y lint en verde; instrumentales y E2E sin ejecutar |

Cada fase deja `:protocol` y `:app` compilando y sus tests en verde. Se compila y se prueba solo el módulo afectado
(`:protocol:test`, `:app:compileDebugKotlin`, `:app:testDebugUnitTest --tests …`), nunca con `./gradlew build` ni con
builds limpios. Solo se ejecutan los tests del spec y los de las clases que cambian, nunca la batería completa.

Las rutas de `main` son relativas a `app/src/main/kotlin/dev/josueamaya/pourline/` (o a
`protocol/src/main/kotlin/dev/josueamaya/pourline/protocol/` en F1); `test/...` y `androidTest/...` son
`app/src/test/kotlin/dev/josueamaya/pourline/` y `app/src/androidTest/kotlin/dev/josueamaya/pourline/`.

- **Tests instrumentados:** con `ANDROID_SERIAL=emulator-5556` (AVD `SG_API34`, en `en-US`). El `emulator-5554` es
  del usuario y no se usa; si `adb devices -l` muestra otro dispositivo, se pregunta. Antes de cada tanda:
  `adb -s emulator-5556 shell input keyevent KEYCODE_WAKEUP` y `adb -s emulator-5556 shell svc power stayon true`;
  después, `adb -s emulator-5556 shell svc power stayon false`. Sin esto, la pantalla se duerme a mitad y los tests de
  Compose fallan con "No compose hierarchies found".
- **Sin ARTEMIS.** Los tests de interfaz localizan por `testTag` y leen los textos esperados con `getString` del
  contexto de la app, por el idioma del emulador.
- **Commits:** uno por fase, en Conventional Commits y en inglés, sin `Co-Authored-By` ni atribución, y solo si se
  piden.

### F0. Línea base

**Objetivo:** conocer el punto de partida de las clases que se van a tocar, sin cambiar código.

**Pasos:**

1. `adb devices -l`: confirmar `emulator-5556`. Si hay más dispositivos además de `emulator-5554`, preguntar.
2. `./gradlew :protocol:test --tests "dev.josueamaya.pourline.protocol.ProtocolTest"`.
3. `./gradlew :app:testDebugUnitTest --tests "dev.josueamaya.pourline.session.ScaleSessionManager*" --tests "dev.josueamaya.pourline.session.ScaleUiStateTest" --tests "dev.josueamaya.pourline.session.AutoReconnectTest" --tests "dev.josueamaya.pourline.settings.ConnectionSettingsTest" --tests "dev.josueamaya.pourline.settings.SettingsSnapshotTest" --tests "dev.josueamaya.pourline.settings.ExperienceModeTest" --tests "dev.josueamaya.pourline.backup.BackupMappingTest"`.
4. Con la pantalla despierta: `ANDROID_SERIAL=emulator-5556 ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=dev.josueamaya.pourline.ui.SettingsScreenTest,dev.josueamaya.pourline.ui.prepare.PrepareScreenTest,dev.josueamaya.pourline.backup.BackupManagerTest`.
5. `./gradlew :app:lintDebug`: anotar los errores y los avisos.

Las cifras y los fallos previos van a la cabecera del plan. No hay commit.

### F1. Protocolo

**Objetivo:** las tramas nuevas y el handshake ampliado, con sus vectores calculados aparte.

**Archivos:**

| Archivo | Cambio |
|---|---|
| `ScaleCommands.kt` | `STANDBY_MIN_MINUTES`, `STANDBY_MAX_MINUTES`, `setStandbyTime(minutes)` y `forgetDevice()` (D1); `handshake` con las cuatro lecturas al final y el KDoc nuevo (D2). |

**Tests:**

| Archivo | Casos |
|---|---|
| `protocol/src/test/.../ProtocolTest.kt` | `` `standby time writes the seconds in big endian followed by two zeros` ``: `setStandbyTime(5)` → `a5 5a 03 16 00 04 01 2c 00 00 17 e2`; `setStandbyTime(1)` → `a5 5a 03 16 00 04 00 3c 00 00 2e e2`; `setStandbyTime(99)` → `a5 5a 03 16 00 04 17 34 00 00 58 66`. `` `standby time outside 1 to 99 minutes is rejected` `` (0, 100 y −1 lanzan `IllegalArgumentException`). `` `forget device is an empty write of 0x1A` ``: `a5 5a 03 1a 00 00 60 61`. `` `the handshake also reads serial number, sound, sensitivity and standby time` ``: las 8 lecturas de antes en su orden, y después `0x12`, `0x07`, `0x17` y `0x16`, todas con `op = READ` y sin payload. |

Los vectores se calcularon con el script de CRC-16/MODBUS de `PROTOCOL.md` §7, que da `7B FC` para la tara del §12.

**Verificación:** `./gradlew :protocol:test --tests "dev.josueamaya.pourline.protocol.ProtocolTest"` y
`./gradlew :app:compileDebugKotlin` (la simulada y la conexión BLE usan `handshake`).

Commit sugerido: `feat(protocol): add the standby time and forget device commands and read the device settings on connect`.

### F2. Báscula recordada

**Objetivo:** guardar, recuperar y olvidar el modelo, el firmware y el número de serie, sin que viajen en la copia.

**Archivos:**

| Archivo | Cambio |
|---|---|
| `session/ScaleMemory.kt` | `RememberedScale` con `model`, `firmware` y `serialNumber` (D12); `fun forget()` en `ScaleMemory` y en `NoScaleMemory` (D13). |
| `settings/ConnectionSettings.kt` | `KEY_MODEL`, `KEY_FIRMWARE` y `KEY_SERIAL`; `remember` y `read` con los campos nuevos; `forget()`; `restoreFrom` con el borrado de D14. `exportInto` no cambia. |
| `test/.../session/ScaleTestFakes.kt` | `FakeScaleMemory.forget()` (D28). |

**Tests:**

| Archivo | Casos |
|---|---|
| `test/.../settings/ConnectionSettingsTest.kt` | `` `the remembered scale keeps model, firmware and serial number across instances` ``. `` `missing fields are read as null and an unknown model as null` ``. `` `remembering without the new fields removes them` ``. `` `forget removes the whole remembered scale and keeps the scale mode` ``: `lastScale` es `null` y `useScale` no cambia. |
| `test/.../settings/SettingsSnapshotTest.kt` | `` `the model, firmware and serial number are not exported` ``: con una recordada completa, `export()` solo lleva `lastScaleAddress` y `lastScaleName`, y `toDto()` serializado no contiene el número de serie. `` `restoring another scale clears its model, firmware and serial number` ``. `` `restoring the same scale keeps them` ``. Los casos existentes no cambian. |

**Verificación:** `./gradlew :app:compileDebugKotlin`,
`./gradlew :app:testDebugUnitTest --tests "dev.josueamaya.pourline.settings.ConnectionSettingsTest" --tests "dev.josueamaya.pourline.settings.SettingsSnapshotTest" --tests "dev.josueamaya.pourline.backup.BackupMappingTest" --tests "dev.josueamaya.pourline.session.AutoReconnectTest" --tests "dev.josueamaya.pourline.session.ScaleSessionManagerConnectionTest"`
y, con la pantalla despierta,
`ANDROID_SERIAL=emulator-5556 ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=dev.josueamaya.pourline.backup.BackupManagerTest`.

Commit sugerido: `feat(settings): remember the scale model, firmware and serial number and forget the scale`.

### F3. Petición con confirmación, MTU y logs

**Objetivo:** `request()` con sus cuatro resultados y la regla de confirmación del §3.2 (D4), el MTU expuesto y
los `Ack` y las relecturas visibles en `BleScale`.

**Archivos:**

| Archivo | Cambio |
|---|---|
| `scale/ScaleRequest.kt` (nuevo) | `REQUEST_TIMEOUT_MS`, `RequestResult`, `request(frame, timeoutMs, reread)`, `valueCmd`, `requestedValue`, `sameSetting` y `cleanDeviceText` (D4). |
| `scale/ScaleConnection.kt` | `val mtuNegotiated: Boolean get() = true` (D5). |
| `ble/BleScaleConnection.kt` | El MTU de `onMtuChanged`, `mtuNegotiated` con `MIN_MTU_FOR_LONG_NAME = 31` y el log `RX` (D5). |
| `test/.../session/ScaleTestFakes.kt` | `FakeScaleConnection.mtuNegotiated` y `respond` (D28). |

**Tests:**

| Archivo | Casos |
|---|---|
| `test/.../scale/ScaleRequestTest.kt` (nuevo; `runTest`) | `` `a read is confirmed with the first value of its command` `` (un `Battery` antes no cuenta; un `Ack` no decide una lectura). `` `a write sends the reread right after it without waiting for the ack` ``: `sent` es la escritura y `read(cmd)` antes de cualquier respuesta. `` `a write is confirmed by its ack alone` ``: `Confirmed(null)` sin relectura. `` `a write is confirmed by the reread alone` ``: sin `Ack`, la relectura con el valor pedido da `Confirmed(valor)`. `` `with both the first one decides` ``: relectura y después `Ack` da `Confirmed(valor)`; `Ack` y después relectura da `Confirmed(null)` sin esperar a la relectura. `` `a reread with another value does not decide on its own` ``: a los 2 999 ms sigue esperando. `` `a reread with another value and no ack is rejected at the deadline` ``: a los 3 000 ms, `Rejected` (no `NoResponse`). `` `a late correct ack after an old-value reread confirms` ``. `` `a late value equal to the request after an old-value reread confirms` `` (una notificación con el valor pedido). `` `a failed ack is rejected at once` ``, también después de una relectura con otro valor. `` `a value or an ack of another command does not decide` ``. `` `the standby reread compares only the seconds` `` (`StandbyTime(300, 600)` confirma `setStandbyTime(5)`; `StandbyTime(600, 0)` no decide y, sin más, da `Rejected` al vencer el plazo). `` `the name reread ignores null bytes and spaces` `` (`"Mi DOT\u0000\u0000"` confirma `setDeviceName("Mi DOT")`; `"DOT"` da `Rejected` al vencer el plazo). `` `a write without reread is decided only by its ack` `` (`forgetDevice()` con `reread = false`: no envía lectura, `ForgetDevice(0)` no decide, el `Ack` correcto confirma, el `Ack` con error rechaza y sin `Ack`, `NoResponse`). `` `rereading a frame without a value throws` `` (`request(forgetDevice())` con el `reread` por defecto lanza `IllegalArgumentException`). `` `no answer within the timeout is no response` `` (a los 2 999 ms sigue esperando; a los 3 000, `NoResponse`). `` `losing the connection while waiting is disconnected` ``, también después de una relectura con otro valor. `` `without a ready connection nothing is sent` ``. `` `a send failure is no response while connected and disconnected otherwise` `` y `` `a failed reread send still accepts the ack` ``. `` `it subscribes before sending` ``: `respond` contesta dentro de `send` y se confirma igual. `` `the requested value is read from the write payload` ``: sonido, sensibilidad (`[5, 3]` da `Sensitivity(3)`), precisión, auto-apagado, unidad y nombre; `null` para `forgetDevice()` y la tara. `cleanDeviceText`: bytes nulos, espacios y vacío (`null`). |

**Verificación:** `./gradlew :app:compileDebugKotlin` y
`./gradlew :app:testDebugUnitTest --tests "dev.josueamaya.pourline.scale.ScaleRequestTest"`.

Commit sugerido: `feat(scale): add a confirmed request helper and expose the negotiated MTU`.

### F4. Báscula simulada

**Objetivo:** la simulada contesta a todas las lecturas del handshake y acepta las escrituras de los ajustes.

**Archivos:**

| Archivo | Cambio |
|---|---|
| `sim/SimulatedScaleConnection.kt` | D20. |

**Tests:**

| Archivo | Casos |
|---|---|
| `test/.../sim/SimulatedScaleDeviceTest.kt` (nuevo; tiempo real, D29) | `` `the handshake answers every device setting read` ``: tras `connect()` llegan `Sound(true)`, `Sensitivity(2)`, `Precision(10)`, `StandbyTime(600, 0)`, `SerialNumber("SIM-0001")`, `FirmwareVersion("SIM-1.0")` y `DeviceName("DOT simulada")`. `` `settings writes are stored, notified and acked` ``: para sonido, sensibilidad, precisión y auto-apagado, la notificación con el valor nuevo llega antes del `Ack(success = true)`, y una lectura posterior lo devuelve. `` `a new name is stored and acked without a notification` ``. `` `forget device is acked` ``. `` `an invalid precision is acked but not stored` ``. `` `request confirms every settings write against the simulated scale` ``: `request()` (F3) da `Confirmed` para sonido, sensibilidad, precisión, auto-apagado, unidad y nombre, y `Confirmed(null)` para `forgetDevice()` con `reread = false`. |

**Verificación:** `./gradlew :app:testDebugUnitTest --tests "dev.josueamaya.pourline.sim.*"`.

Commit sugerido: `feat(sim): answer the scale settings commands in the simulated scale`.

### F5. Estado de los ajustes en el gestor

**Objetivo:** `deviceSettings` sigue las lecturas, la regla de los 3 s y las notificaciones, y la báscula recordada se
actualiza con la información que llega.

**Archivos:**

| Archivo | Cambio |
|---|---|
| `session/ScaleDeviceSettings.kt` (nuevo) | Los tipos de D6 y D7, `NAME_MAX_BYTES = 20`, `NAME_MAX_BYTES_DEFAULT_MTU = 12`, `standbyMinutes` (D3), y `checkScaleName` (D16). `cleanDeviceText` está en `scale/ScaleRequest.kt` (F3). |
| `session/ScaleDeviceController.kt` (nuevo) | D8 y D9 (las lecturas); `begin` y `complete` con D10. |
| `session/ScaleUiState.kt` | `brewInProgress` (D11). |
| `session/ScaleSessionManager.kt` | El controlador y `deviceSettings`; `reset()` en `connect()`; `onReady(connection.mtuNegotiated)` y `onLost()` en el colector de estado; `onMessage` reenvía al controlador; `rememberRealScale()` con la mezcla de D12 y la llamada al llegar `Model`, `FirmwareVersion` o `SerialNumber` en `Ready`. |

**Tests:**

| Archivo | Casos |
|---|---|
| `test/.../session/ScaleDeviceSettingsTest.kt` (nuevo) | `standbyMinutes`: 300 s → 5, 420 → 7, 90 → 1, 59 → `null`, 0 → `null`, y el segundo `u16` no influye. `Sensitivity.fromLevel` (1, 2, 3, 0 y 7). `Precision.fromValue` (1, 10 y 5 → `null`). `checkScaleName`: vacío y solo espacios → `EMPTY`; 20 bytes vale y 21 no (`TOO_LONG`); con 12, 12 vale y 13 no; "Báscula ñ" cuenta los bytes UTF-8; recorta. |
| `test/.../session/ScaleSessionManagerDeviceTest.kt` (nuevo; patrón de D29) | `` `before ready every setting is reading` ``. `` `values from the handshake become known` `` (sonido, sensibilidad de 1 y de 2 bytes, precisión 1 y 10, 300 s → 5 min y el número de serie limpio). `` `a setting without an answer 3 s after ready is unsupported` `` (a los 2 999 ms sigue en `Reading`). `` `an unsupported setting becomes known when its value arrives later` ``. `` `a spontaneous notification updates the setting` `` (sonido, auto-apagado y `UnitChanged` en `ui.unit`). `` `a standby outside the presets is exposed as it is` `` (420 s → `Known(7)`). `` `a standby under a minute or an unknown precision leaves the setting as it was` ``. `` `a new connection resets the settings and the name limit follows the MTU` `` (`mtuNegotiated = false` → 12). `` `a real scale remembers model, firmware and serial number even when they arrive after ready` ``. `` `reconnecting keeps the remembered info until new values arrive` ``. `` `the simulated scale is never remembered` ``. |
| `test/.../session/ScaleUiStateTest.kt` | `` `a brew is in progress during the prep steps, the countdown, an active brew and any scaleless session` ``. `` `no session or a finished scale brew is not in progress` ``. |

**Verificación:** `./gradlew :app:compileDebugKotlin` y
`./gradlew :app:testDebugUnitTest --tests "dev.josueamaya.pourline.session.ScaleDeviceSettingsTest" --tests "dev.josueamaya.pourline.session.ScaleSessionManager*" --tests "dev.josueamaya.pourline.session.ScaleUiStateTest"`.
Todos los `ScaleSessionManager*Test` existentes pasan sin tocarlos.

Commit sugerido: `feat(session): track the scale device settings and keep the remembered scale info up to date`.

### F6. Operaciones

**Objetivo:** cambiar, renombrar y olvidar desde el gestor, con todas las guardas del §4.

**Archivos:**

| Archivo | Cambio |
|---|---|
| `session/ScaleSessionManager.kt` | `setSound`, `setSensitivity`, `setPrecision`, `setStandbyMinutes`, `setUnit` y `rename` con las guardas de D18 y `request()`; el valor confirmado por `onMessage` (D10); el renombrado en la memoria y el destino (D16); `forgetScale()` (D15). |
| `session/ScaleDeviceController.kt` | `setForgetting`. |

**Tests:**

| Archivo | Casos |
|---|---|
| `test/.../session/ScaleSessionManagerDeviceTest.kt` | `` `a change confirmed by its ack alone, its reread alone or both becomes the setting value` ``, para cada control: la trama (sonido `[0]`, sensibilidad baja `[5, 3]`, precisión baja `[10]`, auto-apagado de 5 min `[01 2C 00 00]`, onzas `[1]` y nombre), seguida de su `read(cmd)`, y `Known(nuevo)` sin `pending` ni error en los tres casos; con solo el `Ack`, la unidad de `ui.unit` y el nombre de `ui.deviceName` cambian igual. `` `an ack followed by a reread with another value shows the reread without an error` ``. `` `while applying the control is pending and a second change is ignored` ``. `` `a rejected ack restores the previous value and reports rejected` ``. `` `a reread with another value and no ack restores the previous value and reports rejected at the deadline` `` (a los 2 999 ms el control sigue aplicando). `` `a late correct ack after an old-value reread confirms the change` ``. `` `without an answer in 3 s the previous value is restored and no response is reported` ``. `` `losing the connection with a pending change restores the previous value without an error` ``. `` `a change to the current value or to an unsupported setting sends nothing` ``. `` `a standby outside 1 to 99 minutes sends nothing` ``. `` `a unit change clears the captured dose` `` (confirmada por `Ack` y por relectura). `` `with a brew in progress no change, rename or forget is sent` ``: pasos previos, cuenta atrás, `Active` y sesión sin báscula. `` `after a scale brew finishes the settings can change again` ``. `` `rename trims, sends and updates the name, the remembered scale and the target` `` (confirmado por `Ack` y, aparte, por la relectura de `0x0C` con bytes nulos). `` `an empty or too long name is rejected without sending anything` `` (21 bytes; 13 con `mtuNegotiated = false`). `` `a rename rejected by ack, or at the deadline by a reread with another name, keeps the old name` ``. `` `forget sends 0x1A without a reread, disconnects and forgets the real scale on ack` ``. `` `forget with a failed ack or without an ack disconnects and forgets` `` (sin `Ack`, a los 3 s). `` `forgetting is published while it waits` ``. `` `forgetting the simulated scale only disconnects` ``. `` `after forgetting the target is cleared` ``. |

**Verificación:** `./gradlew :app:compileDebugKotlin` y
`./gradlew :app:testDebugUnitTest --tests "dev.josueamaya.pourline.session.ScaleSessionManager*" --tests "dev.josueamaya.pourline.scale.ScaleRequestTest"`.

Commit sugerido: `feat(session): change, rename and forget the scale from the session manager`.

### F7. Navegación, fila en Ajustes y ViewModel

**Objetivo:** la entrada "Mi báscula" en Ajustes, la clave de navegación, el ViewModel con su estado puro y el
vínculo Bluetooth. La pantalla de esta fase es un esqueleto que F8 completa.

**Archivos:**

| Archivo | Cambio |
|---|---|
| `ble/BluetoothEnvironment.kt` | `isBonded(address)` (D19). |
| `settings/ExperienceMode.kt` | `ExpertFeature.SCALE_TUNING` (D21). |
| `NavigationKeys.kt`, `Navigation.kt` | `ScaleDevice` y su `tabEntry`; `onOpenScaleDevice` hacia `SettingsScreen` (D22). |
| `ui/settings/SettingsScreen.kt` | La fila de D22. |
| `ui/settings/ScaleDeviceState.kt` (nuevo) | D24 (`OfflineAction`) y D26. |
| `ui/settings/ScaleDeviceViewModel.kt` (nuevo) | D26: `ui`, `events`, las acciones y `forget()` con el aviso de D19. |
| `ui/settings/ScaleDeviceScreen.kt` (nuevo) | Esqueleto: `Scaffold` con `AntTopBar` (`scale_device_title` y volver) y las tres vistas con sus `testTag`, sin controles todavía. |
| `res/values/strings.xml`, `res/values-en/strings.xml` | `settings_scale_device`, `settings_scale_device_hint` y `scale_device_title`. |
| `androidTest/.../ui/TestAppDependencies.kt` | `FakeBluetoothEnvironment.bonded` (D28). |

**Tests:**

| Archivo | Casos |
|---|---|
| `test/.../ui/settings/ScaleDeviceStateTest.kt` (nuevo) | `scaleDeviceView`: en `Ready`, `Connected` con `deviceName`, o el nombre del destino si falta; sin conexión y con recordada, `Offline` con `connecting` solo si conecta a esa dirección; sin recordada, `NoScale`; la simulada conectada es `Connected(simulated = true)`; `busy` con `brewInProgress` o `forgetting`; `OfflineAction` sin permisos, con el Bluetooth apagado y con todo listo. `standbyOptions`: sin valor, los seis; con 10, los seis sin marca; con 7, siete ordenados y el 7 marcado; con 90, al final. `newSettingErrors`: un error nuevo sale una vez; el mismo error que sigue no repite; borrado y vuelto a poner sale otra vez; cubre los seis controles. |
| `test/.../settings/ExperienceModeTest.kt` | La cuenta pasa a 18 y el conjunto incluye `SCALE_TUNING` (discrepancia 3). |
| `androidTest/.../ui/SettingsScreenTest.kt` | `theMyScaleRowOnlyShowsWithScaleAndOpens`: con báscula, `settings_scale_device` existe y llama a `onOpenScaleDevice`; tras "Sin báscula" desaparece. Los casos existentes no cambian. |

**Verificación:** `./gradlew :app:compileDebugKotlin`,
`./gradlew :app:testDebugUnitTest --tests "dev.josueamaya.pourline.ui.settings.ScaleDeviceStateTest" --tests "dev.josueamaya.pourline.settings.ExperienceModeTest" --tests "dev.josueamaya.pourline.session.AutoReconnectTest"`
y, con la pantalla despierta,
`ANDROID_SERIAL=emulator-5556 ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=dev.josueamaya.pourline.ui.SettingsScreenTest`.

Commit sugerido: `feat(settings): add the my scale entry, its view model and navigation`.

### F8. Pantalla "Mi báscula"

**Objetivo:** la pantalla completa del §3.6, con sus diálogos y textos, probada con la báscula simulada.

**Archivos:**

| Archivo | Cambio |
|---|---|
| `ui/settings/ScaleDeviceScreen.kt` | D23, D24 y los snackbars de `events` (`scale_device_rejected` y `scale_device_no_response`) en un `AntMessageHost`. |
| `ui/settings/ScaleRenameDialog.kt` (nuevo) | D25. |
| `res/values/strings.xml`, `res/values-en/strings.xml` | El resto del §3.1. |

`testTag` de la pantalla: `scale_device_connected`, `scale_device_offline`, `scale_device_none`,
`scale_device_name`, `scale_device_rename`, `scale_device_model`, `scale_device_firmware`, `scale_device_serial`,
`scale_device_battery`, `scale_device_sound`, `scale_device_unit`, `scale_device_standby`,
`scale_device_sensitivity`, `scale_device_precision`, `scale_device_applying`, `scale_device_busy`,
`scale_device_forget`, `scale_device_connect` y `scale_device_go_prepare`; en los diálogos, `scale_rename_dialog`,
`scale_rename_input`, `scale_rename_counter`, `scale_rename_error`, `scale_rename_save`, `scale_forget_dialog`,
`scale_forget_confirm` y `scale_unpair_notice`.

**Tests:**

| Archivo | Casos |
|---|---|
| `androidTest/.../ui/settings/ScaleDeviceScreenTest.kt` (nuevo; `TestApp(env)`, la simulada conectada en el `setUp` y espera a `Ready`; se llega por `prepare_settings` → `settings_scale_device`) | `opensFromSettingsAndShowsTheSimulatedScaleInfo`: "DOT simulada", `Black Mirror DOT`, `SIM-1.0`, `SIM-0001` y "87%". `changingSoundStandbyAndUnitIsReflected`: el sonido queda apagado, el auto-apagado en "30 min" y la unidad en oz, también en `env.scaleSession.ui.value.unit`. `basicHidesSensitivityAndPrecision`. `expertShowsAndChangesSensitivityAndPrecision`. `renamingUpdatesTheName`: "Mi DOT" en `scale_device_name`. `anEmptyOrTooLongNameDisablesSaveAndShowsTheError` (con el contador). `forgettingShowsTheViewWithoutARememberedScale`: con un destino `ScaleTarget.Real` (conectado a la simulada), confirmar → `scale_device_none` y `env.connectionSettings.lastScale.value == null`. `forgettingABondedScaleShowsTheUnpairNotice` (`env.bluetooth.bonded = true`). `offlineShowsTheRememberedInfoAndConnects`: con una recordada completa y sin conexión, sus datos sin batería; "Conectar" añade su `ScaleTarget.Real` a `env.connectionsMade` y pasa a conectada. `aBrewInProgressDisablesEverythingWithANote`: `env.scaleSession.startSession(…)` con la pantalla abierta → `scale_device_busy` y los controles, el lápiz y "Olvidar" deshabilitados. `withoutARememberedScaleItInvitesToConnectFromPrepare`: "Ir a Preparar" vuelve a Preparar. |

**Verificación:** `./gradlew :app:compileDebugKotlin` y, con la pantalla despierta,
`ANDROID_SERIAL=emulator-5556 ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=dev.josueamaya.pourline.ui.settings.ScaleDeviceScreenTest,dev.josueamaya.pourline.ui.SettingsScreenTest,dev.josueamaya.pourline.ui.prepare.PrepareScreenTest`.

Commit sugerido: `feat(settings): add the my scale screen to read and change the scale settings`.

### F9. Documentación

**Objetivo:** `PROTOCOL.md` con lo aprendido de la APK y el handshake nuevo, y `API.md` con `request()` y los
comandos nuevos (§5 del spec).

**Archivos:**

| Archivo | Cambio |
|---|---|
| `docs/PROTOCOL.md` | §1: la orden de `jadx` de §1.4 para leer el parser. §2: la tabla de capacidades (`g5.a` / `f5.b`) y que la app oficial no muestra el sonido en la DOT. §5: el handshake de Pourline (las 12 lecturas) y qué lee la app oficial en cada pantalla. §8: la app oficial confirma con el callback GATT y relee; Pourline confirma con lo primero que llegue, el `Ack` correcto o la relectura con el valor pedido (tabla de D4). §9: `0x16` con escritura; `0x1A` como escritura de payload vacío; `0x0B`, `0x19` y `0x1C` como escrituras de payload vacío con confianza "Código, sin verificar". §10: `0x16` (escritura, lectura `a` en segundos y `b` = `normal_standby`, rango 1–99 min), `0x17` (etiquetas 1 Alta, 2 Media, otro Baja), `0x18` (1 Alta, 10 Baja), `0x0C` (20 bytes; 12 sin MTU; la app oficial relee el nombre), `0x1A` (payload vacío, la espera de 1,5 s y el vínculo), y `0x0B`, `0x19` y `0x1C` como "Código, sin verificar" (apagar solo conectada; restablecer desconecta a los 1,5 s; `0x1C` antes de desconectar a mano; Pourline no los envía). §13: filas nuevas: si la DOT contesta a `0x07`, `0x12`, `0x16` y `0x17`; si manda `Ack` a cada escritura; qué es el segundo `u16` de `0x16`; y una columna "Verificado" para la prueba con la DOT. Todo lo nuevo con su nivel de confianza (Código, Inferido o Desconocido). |
| `docs/API.md` | §3, `ScaleCommands`: `handshake` con las 12 lecturas, `setStandbyTime(minutes)` (1–99) y `forgetDevice()`. §4, `ScaleConnection`: `mtuNegotiated`. §6, "Leer un valor y esperar la respuesta" y "Comprobar que una escritura se aplicó": pasan a usar `request()` de `scale/ScaleRequest.kt`, con su firma, los cuatro `RequestResult` y la regla de confirmación (`Ack` o relectura, un único plazo, `reread = false` para `forgetDevice()`). |

**Verificación:** lectura completa de los dos documentos; los vectores citados coinciden con los de `ProtocolTest`.

Commit sugerido: `docs(protocol): document the scale settings commands learned from the official app`.

### F10. Verificación

**Objetivo:** el §7 completo y la guía de la prueba con la DOT real.

**Pasos:** el §7. Si aparece algún fallo, se arregla en la fase que corresponde y se repiten solo sus tests.

## 3.1 Cadenas nuevas (`values` / `values-en`)

| Clave | Español | Inglés |
|---|---|---|
| `settings_scale_device` | Mi báscula | My scale |
| `settings_scale_device_hint` | Nombre, ajustes e información de la báscula | Scale name, settings and info |
| `scale_device_title` | Mi báscula | My scale |
| `scale_device_info` | Información | Information |
| `scale_device_name` | Nombre | Name |
| `scale_device_rename` | Cambiar el nombre | Rename |
| `scale_device_model` | Modelo | Model |
| `scale_device_model_unknown` | Desconocido | Unknown |
| `scale_device_firmware` | Firmware | Firmware |
| `scale_device_serial` | Número de serie | Serial number |
| `scale_device_battery` | Batería | Battery |
| `scale_device_value_unknown` | — (`translatable="false"`) | — |
| `scale_device_settings` | Ajustes | Settings |
| `scale_device_sound` | Sonido de los botones | Button sound |
| `scale_device_unit` | Unidad | Unit |
| `scale_device_standby` | Apagado automático | Auto power-off |
| `scale_device_standby_value` | %1$d min | %1$d min |
| `scale_device_standby_current` | %1$d min (actual) | %1$d min (current) |
| `scale_device_sensitivity` | Sensibilidad | Sensitivity |
| `scale_device_precision` | Precisión | Precision |
| `scale_device_high` / `_medium` / `_low` | Alta / Media / Baja | High / Medium / Low |
| `scale_device_applying` | Aplicando… | Applying… |
| `scale_device_rejected` | La báscula rechazó el cambio | The scale rejected the change |
| `scale_device_no_response` | La báscula no respondió | The scale did not respond |
| `scale_device_busy` | Hay una preparación en curso. Podrás cambiar la báscula cuando termine. | A brew is in progress. You can change the scale when it ends. |
| `scale_device_forget` | Olvidar esta báscula | Forget this scale |
| `scale_device_forget_title` | ¿Olvidar esta báscula? | Forget this scale? |
| `scale_device_forget_text` | Pourline se desconectará y no volverá a conectarse a ella sola. | Pourline will disconnect and stop reconnecting to it. |
| `scale_device_forget_confirm` / `_cancel` | Olvidar / Cancelar | Forget / Cancel |
| `scale_device_forgetting` | Olvidando… | Forgetting… |
| `scale_device_unpair_title` | Desvincúlala del teléfono | Unpair it from the phone |
| `scale_device_unpair_text` | El teléfono sigue emparejado con %1$s. Desvincúlala en los ajustes de Bluetooth para poder emparejarla de nuevo. | The phone is still paired with %1$s. Unpair it in the Bluetooth settings so you can pair it again. |
| `scale_device_unpair_open` / `_close` | Abrir ajustes de Bluetooth / Entendido | Open Bluetooth settings / Got it |
| `scale_device_offline` | Sin conexión | Not connected |
| `scale_device_offline_hint` | Última información conocida de la báscula. | Last known scale info. |
| `scale_device_connecting` | Conectando… | Connecting… |
| `scale_device_none_title` | No hay ninguna báscula recordada | No scale remembered |
| `scale_device_none_hint` | Conecta una báscula desde Preparar. | Connect a scale from Prepare. |
| `scale_device_go_prepare` | Ir a Preparar | Go to Prepare |
| `scale_device_rename_title` | Cambiar el nombre | Rename the scale |
| `scale_device_rename_save` / `_cancel` | Guardar / Cancelar | Save / Cancel |
| `scale_device_rename_empty` | Escribe un nombre. | Enter a name. |
| `scale_device_rename_too_long` | El nombre es demasiado largo. | The name is too long. |
| `scale_device_rename_bytes_left` (plurals) | one: Queda %d byte · other: Quedan %d bytes | one: %d byte left · other: %d bytes left |

## 4. Trazabilidad con el §5 del spec

| Criterio | Fase | Prueba |
|---|---|---|
| `setStandbyTime(5)` produce `write(0x16, [01 2C 00 00])` con su CRC, y fuera de 1–99 lanza `IllegalArgumentException` | F1 | `ProtocolTest.standby time writes…` y `…outside 1 to 99 minutes is rejected` |
| `forgetDevice()` produce `write(0x1A, [])` con su CRC | F1 | `ProtocolTest.forget device is an empty write of 0x1A` |
| El handshake incluye `SERIAL_NUMBER`, `SOUND`, `SENSITIVITY` y `STANDBY_TIME` | F1 | `ProtocolTest.the handshake also reads…` |
| Un cambio confirmado solo por `Ack`, solo por la relectura o por los dos queda como valor | F3, F6 | `ScaleRequestTest` (`…confirmed by its ack alone`, `…confirmed by the reread alone`, `with both the first one decides`) y `ScaleSessionManagerDeviceTest.a change confirmed by its ack alone, its reread alone or both…` |
| Una relectura con un valor distinto del pedido y sin `Ack` correcto cuenta como rechazo | F3, F6 | `ScaleRequestTest` (`…does not decide on its own`, `…is rejected at the deadline`, `a late correct ack after an old-value reread confirms`, y los de auto-apagado y nombre) y `ScaleSessionManagerDeviceTest` (`a reread with another value and no ack…at the deadline`, `a late correct ack…`) |
| Un `Ack` con error o sin respuesta en 3 s devuelven el valor anterior y emiten el error | F3, F6 | `ScaleRequestTest` (`rejected`, `no response`) y `ScaleSessionManagerDeviceTest` (`a rejected ack…`, `without an answer in 3 s…`) |
| Perder la conexión con un cambio pendiente lo devuelve al valor anterior | F3, F6 | `ScaleRequestTest.losing the connection…` y `ScaleSessionManagerDeviceTest.losing the connection with a pending change…` |
| Un ajuste sin respuesta 3 s después de `Ready` es `Unsupported` y pasa a `Known` si llega más tarde | F5 | `ScaleSessionManagerDeviceTest.a setting without an answer 3 s after ready…` y `…becomes known when its value arrives later` |
| Una notificación espontánea actualiza el ajuste | F5 | `ScaleSessionManagerDeviceTest.a spontaneous notification updates the setting` |
| Un auto-apagado fuera de la lista se expone como «actual» | F5, F7 | `ScaleSessionManagerDeviceTest.a standby outside the presets…` y `ScaleDeviceStateTest` (`standbyOptions` con 7) |
| El nombre vacío o de más de 20 bytes (12 sin MTU) se rechaza sin enviar nada | F5, F6 | `ScaleDeviceSettingsTest` (`checkScaleName`) y `ScaleSessionManagerDeviceTest.an empty or too long name…` |
| Con una preparación en curso, las operaciones no envían nada | F5, F6 | `ScaleUiStateTest.a brew is in progress…` y `ScaleSessionManagerDeviceTest.with a brew in progress…` |
| Olvidar desconecta y borra la recordada aunque no llegue el `Ack` | F2, F6 | `ConnectionSettingsTest.forget removes…` y `ScaleSessionManagerDeviceTest.forget with a failed ack or without an ack…` |
| La recordada guarda y recupera el modelo, el firmware y el número de serie, y no aparece en la copia | F2, F5 | `ConnectionSettingsTest`, `SettingsSnapshotTest.the model, firmware and serial number are not exported` y `ScaleSessionManagerDeviceTest.a real scale remembers…` |
| Desde Ajustes se abre «Mi báscula» y muestra la información de la simulada | F7, F8 | `SettingsScreenTest.theMyScaleRowOnlyShowsWithScaleAndOpens` y `ScaleDeviceScreenTest.opensFromSettings…` |
| Cambiar el sonido, el auto-apagado y la unidad se refleja en la pantalla | F4, F8 | `SimulatedScaleDeviceTest` y `ScaleDeviceScreenTest.changingSoundStandbyAndUnitIsReflected` |
| En Básico no aparecen la sensibilidad ni la precisión; en Experto sí | F7, F8 | `ExperienceModeTest` y `ScaleDeviceScreenTest.basicHides…` / `expertShowsAndChanges…` |
| Renombrar actualiza el nombre en la pantalla | F8 | `ScaleDeviceScreenTest.renamingUpdatesTheName` |
| Olvidar muestra la vista sin báscula recordada | F8 | `ScaleDeviceScreenTest.forgettingShowsTheViewWithoutARememberedScale` |
| Textos en español e inglés | F7, F8, F10 | §3.1 y `:app:lintDebug` sin `MissingTranslation` ni `ExtraTranslation` nuevos (§7.2) |
| `PROTOCOL.md` actualizado: escritura y lectura de `0x16`, etiquetas, `0x1A` vacío, el handshake nuevo, y `0x0B`, `0x19` y `0x1C` como «Código, sin verificar» | F9 | Revisión del documento (§7.2) |
| `API.md` actualizado con `request()` y los comandos nuevos | F9 | Revisión del documento (§7.2) |
| Solo se ejecutan los tests del spec | Todas | Cada fase filtra por clase; §7.1 |
| Verificación manual con la DOT (no bloquea): `TX` de cada cambio y, en `RX`, si llega el `Ack`, la relectura o las dos; los ajustes en la báscula; el nombre al volver a escanear; volver a emparejar tras olvidar; marcar en `PROTOCOL.md` §13 | F3 (log `RX`), F9 (§13), F10 | §7.5, la hace el usuario |
| (§1) La báscula simulada responde a todos estos comandos | F4 | `SimulatedScaleDeviceTest` |

## 5. Riesgos

| ID | Riesgo | Mitigación |
|---|---|---|
| R1 | Un rechazo real sin `Ack` (la báscula no aplica el cambio y la relectura trae el valor viejo) tarda los 3 s del plazo en mostrarse. Que la DOT no mande `Ack` ya no es un riesgo: la relectura confirma (§3.2). | Es la decisión del usuario (P7): esperar al plazo evita dar por rechazado un cambio que se aplica cuando el `Ack` o el valor nuevo llegan tarde. Mientras tanto el control sigue en "aplicando…" y deshabilitado (§3.6). En el paso 3 del §7.5 se anota el orden de los mensajes y cuánto tarda cada cambio. |
| R2 | La DOT no contesta a `0x07`, `0x12`, `0x16` o `0x17`. El sonido, en concreto, la app oficial ni lo pide en la DOT. | El §4 ya lo cubre: el ajuste pasa a `Unsupported` y se oculta (P2: se lee también en la DOT). Se anota en `PROTOCOL.md` §13 tras la prueba. |
| R3 | Las cuatro lecturas nuevas retrasan `Ready` (cuatro escrituras GATT más, unos 100–300 ms) o la DOT reacciona mal a una lectura. | Van al final del handshake (D2), y la app oficial hace las mismas lecturas en sus pantallas de detalle. Se mira en el paso 1 del §7.5. |
| R4 | Un renombrado no cabe en la trama con el MTU por defecto. | `mtuNegotiated` solo con MTU ≥ 31 y límite de 12 bytes si no (D5 y D16). |
| R5 | Regresión en la sesión con báscula por los cambios en el gestor. | La lógica nueva vive en `ScaleDeviceController` (D8). `ScaleUiState` solo gana un getter. Los `ScaleSessionManager*Test` existentes pasan sin cambios en F5 y F6. |
| R6 | Android no deja quitar el vínculo a una app normal (`removeBond` es oculta). | Aviso con el botón a Ajustes de Bluetooth (D19 y D25). Se comprueba en el paso 6 del §7.5. |
| R7 | El snackbar de un error sale dos veces o se pierde al volver a la pantalla. | El ViewModel compara estados desde su primera observación (D10 y D26). Cubierto en `ScaleDeviceStateTest`. |
| R8 | La pantalla del emulador se duerme y los tests de Compose fallan. | `KEYCODE_WAKEUP` y `svc power stayon true` antes de cada tanda (§3). |
| R9 | El emulador en `en-US` hace fallar comparaciones de textos. | `testTag` y `getString` del contexto de la app. |
| R10 | El test de la simulada en tiempo real es inestable. | Plazos de 5 s con `withTimeout`, filtrando por tipo de mensaje e ignorando los pesos (D29). |

## 6. Preguntas para el usuario

Todas resueltas por el usuario el 2026-11-27. Las decisiones ya están en el spec y en este plan:

| Pregunta | Decisión | Dónde queda |
|---|---|---|
| P1. Confirmación sin `Ack` | Una escritura se confirma con lo primero que llegue en un único plazo: el `Ack` correcto o la relectura con el valor pedido. Se rechaza con un `Ack` con error o con una relectura distinta sin `Ack` correcto. | Spec §3.2 y §4; D4 (con la tabla por operación), D10, F3 y F6 |
| P2. Sonido en la DOT | Seguir el spec: se lee también en la DOT y solo se oculta por la regla de los 3 s. | Spec §4; D9 y R2 |
| P3. Olvidar sin conexión | Seguir el spec: solo con la báscula conectada. | Spec §3.6; D15 y D23 |
| P4. Apagar y restablecer | Fuera de alcance. `0x0B`, `0x19` y `0x1C` se documentan como "Código, sin verificar". | Spec §1; F9 |
| P5. Botón a los ajustes de Bluetooth | Aceptado: el aviso de desvincular abre `Settings.ACTION_BLUETOOTH_SETTINGS`. | Spec §3.6; D25 |
| P6. `docs/API.md` | Aceptado: `request()` y los comandos nuevos. | Spec §5; F9 |
| P7. Rechazo por relectura distinta | Esperar al plazo: una relectura con otro valor no decide sola. Un `Ack` correcto o un valor igual al pedido confirman; un `Ack` con error rechaza en el acto; al vencer, `Rejected` si llegó algún valor distinto y `NoResponse` si no llegó nada. | D4 (regla y tabla), F3, F6 y R1 |

## 7. Verificación final

### 7.1 Clases afectadas

JVM (`./gradlew :protocol:test --tests …` y `./gradlew :app:testDebugUnitTest --tests …`):

- `:protocol`: `ProtocolTest`.
- `:app`, nuevas: `scale.ScaleRequestTest`, `sim.SimulatedScaleDeviceTest`, `session.ScaleDeviceSettingsTest`,
  `session.ScaleSessionManagerDeviceTest` y `ui.settings.ScaleDeviceStateTest`.
- `:app`, que cambian o cuyas clases cambian: `session.ScaleSessionManager*` (todas), `session.ScaleUiStateTest`,
  `session.AutoReconnectTest`, `settings.ConnectionSettingsTest`, `settings.SettingsSnapshotTest`,
  `settings.ExperienceModeTest`, `backup.BackupMappingTest`, y `sim.SimulatedPourTest` y
  `sim.SimulatedTargetPourTest` (la simulada cambia su handshake en F4).

Instrumentados (`ANDROID_SERIAL=emulator-5556`, con la pantalla despierta):
`ui.settings.ScaleDeviceScreenTest`, `ui.SettingsScreenTest`, `ui.prepare.PrepareScreenTest` y
`backup.BackupManagerTest`, en una sola orden con `-Pandroid.testInstrumentationRunnerArguments.class=…`.

Los resultados se comparan con F0: solo suben los totales, por los tests nuevos, y los fallos previos siguen siendo
los mismos.

### 7.2 Comprobaciones

- `./gradlew :app:lintDebug`: sin errores ni avisos nuevos respecto a F0; `MissingTranslation`, `ExtraTranslation` y
  `UnusedResources` a cero en las cadenas nuevas.
- `git diff develop -- protocol/src/main/kotlin/dev/josueamaya/pourline/protocol/ScaleMessageParser.kt` está vacío
  (el parser no cambia).
- `grep -rn "import android" protocol/src/main` no encuentra nada.
- Las claves `scale_device_*` y `settings_scale_device*` son las mismas en `values` y `values-en`, salvo
  `scale_device_value_unknown`.
- `PROTOCOL.md` y `API.md` releídos: cada dato nuevo tiene su nivel de confianza y los vectores coinciden con
  `ProtocolTest`.

### 7.3 Rendimiento

El spec no pide medidas. `ScaleUiState` solo gana un getter (`brewInProgress`) y `deviceSettings` es un `StateFlow`
aparte que solo cambia con los mensajes de los ajustes, no con los pesos. No se mide; si el usuario lo pide, una
pasada de `SessionPerformanceTest` con los umbrales de SPEC-005.

### 7.4 E2E por adb (sin ARTEMIS, `emulator-5556`, báscula simulada)

**Antes de empezar:** `adb -s emulator-5556 shell wm size`; `ANDROID_SERIAL=emulator-5556 ./gradlew :app:installDebug`;
`adb -s emulator-5556 shell pm clear dev.josueamaya.pourline`; `pm grant` de `BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT` y
`POST_NOTIFICATIONS`. Si el Bluetooth del emulador está apagado, `adb -s emulator-5556 shell cmd bluetooth_manager enable`.
Localizar con `uiautomator dump`, tocar con `input tap` y capturar con `screencap -d <display id>`. El emulador está en
inglés.

| Paso | Recorrido | Comprobaciones |
|---|---|---|
| 1 | Primer arranque (Básico, "With scale") → Prepare → la tarjeta → "Use simulated scale" | La simulada conectada. |
| 2 | Icono de ajustes (`prepare_settings`) → "My scale" | "DOT simulada", Black Mirror DOT, SIM-1.0, SIM-0001 y la batería. Sonido, unidad y auto-apagado (10 min); ni sensibilidad ni precisión. Captura. |
| 3 | Apagar el sonido, auto-apagado a 30 min y unidad a oz | Cada control pasa por "Applying…" y queda con el valor nuevo. Al volver a Prepare, la tarjeta pesa en oz. Captura. |
| 4 | Ajustes → Expert → "My scale" | Aparecen sensibilidad (Medium) y precisión (Low). Cambiarlas a Low y High. Captura. |
| 5 | Lápiz → 21 caracteres → borrar hasta "Mi DOT" → Save | Con 21, "Save" deshabilitado y el error; con "Mi DOT", el nombre nuevo en la pantalla. |
| 6 | "Forget this scale" → confirmar | Con la simulada, solo se desconecta: la vista sin báscula recordada (instalación limpia) y "Go to Prepare". Captura. |
| 7 | Todo el recorrido | `adb -s emulator-5556 logcat -b crash -d` vacío. |

Las capturas, en claro y en oscuro, van fuera del repo (`adb pull` a una carpeta del usuario). Se revisa a ojo que los
textos no se corten a 360 dp ni con la escala de letra a 1,3 (`adb shell settings put system font_scale 1.3` y luego
`1.0`).

### 7.5 Prueba con la DOT real (la hace el usuario; no bloquea el "terminado")

Con el teléfono del usuario y `adb logcat -s BleScale` abierto:

1. Conectar la DOT en Preparar. En el log, el `TX` de las 12 lecturas del handshake y un `RX` para cada una. Anotar
   las que no contesta y cuánto tarda en llegar a `Ready`.
2. Ajustes → Mi báscula: modelo, firmware, número de serie y batería. Anotar qué ajustes aparecen y cuáles no.
3. Cambiar el sonido, la sensibilidad, la precisión, el auto-apagado, la unidad y el nombre: el `TX` de la escritura
   y, justo después, el de la relectura. En `RX`, anotar qué llega (`Ack(cmd=…, success=…)`, el valor releído o los
   dos), en qué orden y cuánto tarda en confirmarse. Si alguna relectura trae el valor viejo antes del `Ack` o del valor
   nuevo, anotarlo (R1). El control debe quedar con el valor nuevo sin error.
4. Comprobar en la báscula: los pitidos de los botones; con 3 min, que se apaga sola tras unos 3 min sin uso; qué
   cambia en la pantalla con la precisión (§13 #4). Cambiar la unidad con el botón físico y ver que la pantalla de
   Pourline la sigue (US-8).
5. Renombrar y volver a buscar básculas en Preparar: aparece el nombre nuevo (puede hacer falta apagar y encender la
   báscula).
6. Olvidar: el aviso de desvincular, si el teléfono la tiene emparejada. Desvincularla, volver a conectarla desde
   Preparar y comprobar que se empareja de nuevo.
7. Marcar lo verificado en `PROTOCOL.md` §13 (commit aparte: `docs(protocol): mark the scale settings verified with a
   DOT`).

## 8. Seguimiento fuera de este plan

- **Spec:** la lectura de `0x16`, el motivo de dejar fuera apagar y restablecer, `DeviceSetting.Reading`, los campos
  de cambio, `request(…, reread)` y la regla de confirmación ya están en el spec. Tras la prueba con la DOT, si no
  contesta a alguna lectura o el orden de los mensajes aconseja otra regla, se anota en el spec y en `PROTOCOL.md` §13.
- **Nombre recordado:** si se renombra la báscula desde la app oficial, Pourline sigue mostrando el nombre recordado
  sin conexión hasta que se renombre desde aquí. Se podría tomar el nombre de `0x0C` al conectar; queda fuera porque
  el spec solo lo actualiza al renombrar.
- **README:** una línea de "Ajustes de la báscula" en "Qué hace", si el usuario lo quiere.
- **Fuera del alcance (§1 del spec):** apagar, restablecer, `0x1C`, brillo, preinfusión, OTA, la copia de seguridad y
  el recorrido guiado; ratio en la báscula y rendimiento quedan para SPEC-014.
- **Antes de fusionar en `develop`:** revisar la rama con `/code-review`.
