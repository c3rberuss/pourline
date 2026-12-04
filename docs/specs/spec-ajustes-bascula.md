# SPEC-013: Ajustes de la báscula

| Campo | Valor |
|---|---|
| Estado | Fusionado a `develop` (4a769a2, 2026-11-30). Probado con la DOT real el 2026-12-04: tres arreglos en `fix/dot-hardware` (sonido oculto en la DOT, relectura solo sin `Ack`, emparejamiento). Plan [`plan-ajustes-bascula.md`](plan-ajustes-bascula.md) |
| Fecha | 2026-11-27 |
| Rama | `feat/scale-settings` (desde `develop` 39d8c57) |
| Deriva de | Comparación con la app oficial `com.timemore.blackmirror` v2.6.0 (`ui.device.DeviceDetailsActivity`): mejora 1 de la lista acordada |
| Módulos afectados | `:protocol` (`ScaleCommands`, handshake); `:app`: `session`, `settings`, `sim`, `ui/settings`, pantalla nueva; `docs/PROTOCOL.md` |
| Specs relacionados | [SPEC-005](spec-navegacion-modos.md) (modos Básico/Experto), [SPEC-011](spec-exportar-datos.md) (copia de seguridad), SPEC-014 (ratio en la báscula y rendimiento, por escribir) |

## 1. Resumen y Contexto

- **Problema:**
  - Para configurar la báscula hay que usar la app oficial, que solo está en chino y fuera de
    Google Play.
  - Pourline solo envía tara, temporizador y unidad (`ScaleSessionManager.tare()`,
    `toggleTimer()`, `resetTimer()`, `toggleUnit()`).
  - El módulo `protocol` ya sabe construir `setSound`, `setDeviceName`, `setSensitivity` y
    `setPrecision` e interpretar sus respuestas, pero ninguna pantalla los usa.
  - El handshake (`ScaleCommands.handshake`) no lee el número de serie, el sonido, la sensibilidad
    ni el tiempo de auto-apagado.
- **Solución:** una pantalla **Ajustes > Báscula > Mi báscula** que lee y cambia los ajustes de la
  báscula conectada, muestra su información y permite olvidarla. Sin conexión muestra la última
  información conocida.
- **Éxito:** se puede configurar la báscula por completo sin abrir la app oficial, salvo apagar y
  restablecer de fábrica, que quedan fuera hasta verificarlos con hardware.
- **Alcance (dentro):**
  - Información: nombre, modelo, versión de firmware, número de serie y batería.
  - Ajustes:
    - sonido de los botones (`0x07`);
    - sensibilidad (`0x17`), solo en modo Experto;
    - precisión (`0x18`), solo en modo Experto;
    - tiempo de auto-apagado (`0x16`);
    - unidad g/oz (`0x06`).
  - Renombrar la báscula (`0x0C`).
  - Olvidar la báscula (`0x1A`).
  - Vista sin conexión con la última información guardada y un botón para conectar.
  - La báscula simulada responde a todos estos comandos.
  - Actualizar `docs/PROTOCOL.md` con lo aprendido de la APK.
- **Alcance (fuera):**
  - Apagar la báscula (`0x0B`) y restablecer de fábrica (`0x19`). La APK muestra que la app oficial
    los envía con payload vacío, pero falta verificarlos con hardware y un restablecimiento es
    irreversible. Se documentan en `PROTOCOL.md` como «Código, sin verificar».
  - Brillo (`0x25`) y preinfusión (`0x09`): solo ESPRO.
  - Actualización de firmware (OTA).
  - Incluir la información de la báscula en la copia de seguridad (SPEC-011).
  - Un paso nuevo del recorrido guiado (SPEC-008).
  - Ratio en la báscula, fin al levantar el gotero y rendimiento: SPEC-014.

## 2. Historias de Usuario y Casos de Uso

- **US-1:** Como usuario con la báscula conectada, quiero activar o desactivar el sonido de sus
  botones desde Pourline para no depender de la app oficial.
- **US-2:** Como usuario, quiero elegir cuántos minutos tarda la báscula en apagarse sola para
  ahorrar batería o evitar que se apague a mitad de una preparación larga.
- **US-3:** Como usuario en modo Experto, quiero cambiar la sensibilidad y la precisión de la
  báscula.
- **US-4:** Como usuario, quiero cambiar la unidad g/oz también desde los ajustes de la báscula,
  no solo desde la sesión.
- **US-5:** Como usuario, quiero cambiar el nombre de la báscula para reconocerla al conectar.
- **US-6:** Como usuario, quiero ver el modelo, el firmware, el número de serie y la batería de mi
  báscula, aunque ahora no esté conectada (salvo la batería).
- **US-7:** Como usuario que cambia de báscula o la regala, quiero olvidarla en la app.
- **US-8:** Como usuario, si cambio un ajuste con los botones físicos de la báscula, quiero verlo
  reflejado en la pantalla.

## 3. Especificación Técnica

### 3.1 Protocolo (`:protocol`)

Comandos que se añaden a `ScaleCommands`:

| Función | Trama | Origen |
|---|---|---|
| `setStandbyTime(minutes: Int)` | `write(0x16, [u16 BE (minutes × 60), 0x00, 0x00])` | `DeviceDetailsActivity.G()` en la APK: `i7 = i2 * 60`, payload `{hi, lo, 0, 0}` |
| `forgetDevice()` | `write(0x1A, [])` | La app oficial lo envía con payload vacío antes de desvincular |

`setStandbyTime` acepta solo minutos de 1 a 99, como la app oficial. Fuera de ese rango lanza
`IllegalArgumentException`.

El handshake pasa a leer también estos comandos:

| Comando | Para qué |
|---|---|
| `Cmd.SERIAL_NUMBER` (`0x12`) | Número de serie |
| `Cmd.SOUND` (`0x07`) | Sonido de los botones |
| `Cmd.SENSITIVITY` (`0x17`) | Sensibilidad |
| `Cmd.STANDBY_TIME` (`0x16`) | Tiempo de auto-apagado |

Valores que confirma la APK y que se documentan en `PROTOCOL.md`:

| Ajuste | Escritura | Lectura → etiqueta |
|---|---|---|
| Sensibilidad | `[0x05, nivel]` con `nivel` 1 = Alta, 2 = Media, 3 = Baja (`setSensitivity(index)` ya suma 1) | 1 = Alta, 2 = Media, 3 (u otro) = Baja |
| Precisión | `[1]` = Alta, `[10]` = Baja | 1 = Alta, 10 = Baja |
| Auto-apagado | `[u16 segundos, 0, 0]` | Primer `u16` = segundos; minutos = `segundos / 60` (división entera). Si es menor de 60 s se ignora. El segundo `u16` no se usa (la APK lo llama `normal_standby`) |

`ScaleMessageParser` ya interpreta `Sound`, `SerialNumber`, `StandbyTime`, `Sensitivity`,
`Precision`, `ForgetDevice` y `Ack`: no hace falta tocarlo, salvo para corregir algo que salga
al revisar la APK.

### 3.2 Petición con confirmación (`:app`)

Un helper sobre `ScaleConnection`, basado en el de `docs/API.md` §6:

```kotlin
suspend fun ScaleConnection.request(
  frame: Frame,
  timeoutMs: Long = 3_000,
  reread: Boolean = frame.op == Op.WRITE,
): RequestResult
```

- Se suscribe a `messages` **antes** de enviar.
- Con `reread`, se espera el `Ack` hasta 1 s (`ACK_GRACE_MS`) y, si no ha llegado nada que decida,
  se envía la lectura del mismo `cmd`. La DOT contesta a una relectura inmediata de la unidad y del
  auto-apagado con el valor **anterior** (prueba del 2026-12-04), y ese valor volvía a la pantalla.
- Una escritura se da por **confirmada** con lo primero que llegue, dentro de un único plazo:
  - un `ScaleMessage.Ack` del mismo `cmd` con `success = true`;
  - o la relectura con el valor nuevo.
- El motivo de aceptar las dos: la app oficial no espera el `Ack` del protocolo. Da el cambio por
  bueno con la confirmación de la escritura GATT y luego relee. La DOT sí manda `Ack` a cada
  escritura; la relectura queda de respaldo para una báscula que no lo mande.
- Un cambio de unidad confirmado por el `Ack` también cambia la unidad con la que se leen los pesos
  (`ScaleMessageParser.onSent`): la DOT no notifica la unidad nueva.
- El resultado distingue:
  - confirmado, con el valor releído si llegó;
  - rechazado: un `Ack` con `success = false`, que decide en el acto, o una relectura con un valor
    distinto del pedido si al vencer el plazo no llegó ningún `Ack` correcto ni el valor pedido.
    Una relectura con otro valor no decide sola, porque la báscula puede aplicar el cambio con
    retraso;
  - sin respuesta, pasado el plazo;
  - desconectado.

### 3.3 Estado de los ajustes

`ScaleSessionManager` es el dueño de la conexión, así que expone el estado nuevo junto a
`ScaleUiState`:

```kotlin
val deviceSettings: StateFlow<ScaleDeviceSettings>

data class ScaleDeviceSettings(
  val sound: DeviceSetting<Boolean>,
  val sensitivity: DeviceSetting<Sensitivity>,     // HIGH, MEDIUM, LOW
  val precision: DeviceSetting<Precision>,         // HIGH (1), LOW (10)
  val standbyMinutes: DeviceSetting<Int>,
  val serialNumber: String?,
)

sealed interface DeviceSetting<out T> {
  data object Reading : DeviceSetting<Nothing>               // esperando la lectura (primeros 3 s tras Ready)
  data object Unsupported : DeviceSetting<Nothing>           // la báscula no respondió a la lectura
  data class Known<T>(val value: T, val pending: T? = null, val error: SettingError? = null) : DeviceSetting<T>
}
```

- El nombre, el modelo, el firmware, la unidad y la batería siguen en `ScaleUiState`
  (`deviceName`, `model`, `firmware`, `unit`, `batteryPercent`).
- Nuevas operaciones de `ScaleSessionManager`:
  - `setSound(Boolean)`
  - `setSensitivity(Sensitivity)`
  - `setPrecision(Precision)`
  - `setStandbyMinutes(Int)`
  - `setUnit(WeightUnit)`
  - `rename(String)`
  - `forgetScale()`
- El plan puede añadir a `ScaleDeviceSettings` el estado de los cambios que no son un
  `DeviceSetting`: unidad, renombrado, límite de bytes del nombre y «olvidando».
- Los nombres exactos los decide el plan; el contrato es el comportamiento de §3.6 y §4.

### 3.4 Báscula recordada

- `RememberedScale(address, name)` pasa a guardar también `model`, `firmware` y `serialNumber`,
  todos opcionales.
- `ConnectionSettings` los persiste en sus `SharedPreferences` junto a la dirección y el nombre.
- Se actualizan cada vez que la báscula real llega a `Ready` y cuando un renombrado se confirma.
- Los ajustes (sonido, sensibilidad, precisión, auto-apagado, unidad) **no** se guardan: solo se
  muestran con conexión.
- Estos campos **no** entran en la copia de seguridad.
- `forgetScale()` borra la báscula recordada entera. `ScaleMemory` necesita una operación para
  eso; hoy solo tiene `remember`.

### 3.5 Báscula simulada

`SimulatedScaleConnection`:
- Responde a las lecturas de sonido, sensibilidad, precisión, auto-apagado, nombre, número de serie
  y firmware.
- Acepta sus escrituras: guarda el valor en memoria, contesta con un `Ack` correcto y notifica el
  valor nuevo.
- No tiene modo de fallo. Los fallos se prueban con una conexión falsa en los tests.

### 3.6 Pantalla `ScaleDeviceScreen`

Se abre desde Ajustes, en la sección «Báscula», con una fila «Mi báscula». La fila solo aparece con
el ajuste «Con báscula». Tiene su propio ViewModel.

**Con la báscula conectada (`ConnectionState.Ready`):**

| Bloque | Contenido |
|---|---|
| Información | Nombre (editable), modelo, firmware, número de serie, batería |
| Ajustes | Sonido (interruptor), unidad g/oz, auto-apagado (lista), sensibilidad y precisión (solo en modo Experto) |
| Acciones | «Olvidar esta báscula» |

- **Auto-apagado:** lista de 3, 5, 10, 15, 30 y 60 min. Si la báscula informa otro valor (por
  ejemplo, 7 min puesto desde la app oficial), se añade a la lista como «7 min (actual)» hasta que
  se elija otro.
- **Sensibilidad:** Alta, Media y Baja. **Precisión:** Alta y Baja.

**Sin conexión:** muestra el nombre, el modelo, el firmware y el número de serie de la báscula
recordada, y un botón «Conectar» que lanza la conexión con ella. Sin báscula recordada, invita a
conectar una desde Preparar.

**Flujo de un cambio:**
1. El control muestra el valor que confirmó la báscula.
2. Al tocarlo, el control pasa a «aplicando…», queda deshabilitado y se envía la escritura con
   `request()`.
3. Si se confirma, el control muestra el valor releído.
4. Si falla o pasa el plazo, vuelve al valor anterior y se muestra un error (snackbar).
5. Las notificaciones espontáneas de la báscula (por ejemplo, un cambio hecho con los botones
   físicos) actualizan el control.

**Renombrar:** diálogo con un campo de texto.
- Se recorta el texto y no se admite vacío.
- El límite es de 20 bytes UTF-8, como la app oficial para la DOT y la Basic 3. Si el MTU no se
  negoció, baja a 12 bytes (`PROTOCOL.md` §10, `0x0C`).
- Se muestra el contador de bytes restantes.
- Al confirmarse, se actualiza también el nombre de la báscula recordada.

**Olvidar:**
1. Diálogo de confirmación.
2. Se envía `forgetDevice()`. Haya ACK o no (plazo de 3 s), se desconecta y se borra la báscula
   recordada.
3. Si el sistema tiene la báscula emparejada (`BluetoothDevice.bondState == BOND_BONDED`), se
   avisa de que hay que desvincularla en los ajustes de Bluetooth del teléfono. El aviso tiene un
   botón que abre esos ajustes (`Settings.ACTION_BLUETOOTH_SETTINGS`).
4. Solo se puede olvidar con la báscula conectada. La app oficial también deja hacerlo sin
   conexión, pero aquí se mantiene esta restricción.

**Textos:** en español e inglés, como el resto de la app.

## 4. Casos Límite y Manejo de Errores

- La báscula no responde a la lectura de un ajuste -> el handshake envía las lecturas sin esperar
  respuesta (`BleScaleConnection` hace `ScaleCommands.handshake.forEach { send(it) }`). Si 3 s
  después de llegar a `Ready` no ha llegado el valor, el ajuste es `Unsupported` y su control se
  oculta, igual que en la app oficial. Si el valor llega más tarde, pasa a `Known`.
- Hay una preparación en curso -> la pantalla se puede abrir, pero todos los controles de ajustes,
  renombrar y olvidar están deshabilitados, con una nota que explica por qué. Cuenta como
  preparación en curso:
  - los pasos previos de tara y dosis (`PrepFlow`);
  - la cuenta atrás de inicio;
  - una sesión con báscula en `BrewPhase.Armed` o `BrewPhase.Active`;
  - una sesión sin báscula.
- Toques rápidos sobre un control -> mientras está «aplicando…» queda deshabilitado; no hay cola de
  cambios.
- Se pierde la conexión con un cambio pendiente -> el control vuelve al valor anterior y la
  pantalla pasa a la vista sin conexión.
- `Ack` con `success = false` -> vuelve al valor anterior en el acto y muestra «La báscula rechazó
  el cambio».
- Una relectura con el valor viejo -> se sigue esperando. Si dentro del plazo llega un `Ack`
  correcto o el valor pedido, se confirma; si no, al vencer el plazo vuelve al valor anterior y
  muestra «La báscula rechazó el cambio».
- La báscula no manda `Ack` pero la relectura trae el valor nuevo -> el cambio se da por
  confirmado (§3.2).
- Sonido en la DOT -> la app oficial lo oculta en la DOT y ni siquiera lee `0x07`. La DOT contesta a
  la lectura pero rechaza la escritura con `Ack` de error (prueba del 2026-12-04), así que la fila
  se oculta con el modelo DOT. Con otros modelos, solo si la báscula no responde (regla de los 3 s).
- Sin respuesta en 3 s -> vuelve al valor anterior y muestra «La báscula no respondió».
- La báscula informa un auto-apagado que no está en la lista -> se muestra como «N min (actual)».
- Nombre vacío o que supera el límite de bytes -> el botón de guardar queda deshabilitado y el campo
  muestra el error.
- Olvidar sin respuesta de la báscula -> desconecta y la olvida igualmente.
- La báscula es la simulada -> la pantalla funciona igual. «Olvidar» solo desconecta, porque la
  simulada no se recuerda.
- Permisos -> no hace falta ninguno nuevo. El número de serie solo se guarda en el almacenamiento
  local de la app y no sale del teléfono.

## 5. Criterios de Aceptación (Definition of Done)

**`:protocol` (tests JVM):**
- [ ] `setStandbyTime(5)` produce `write(0x16, [0x01, 0x2C, 0x00, 0x00])` con su CRC (vector en el
      test), y valores fuera de 1–99 lanzan `IllegalArgumentException`.
- [ ] `forgetDevice()` produce `write(0x1A, [])` con su CRC.
- [ ] `ScaleCommands.handshake` incluye las lecturas de `SERIAL_NUMBER`, `SOUND`, `SENSITIVITY` y
      `STANDBY_TIME`.

**`:app` (tests JVM, con una `ScaleConnection` falsa):**
- [ ] Un cambio confirmado solo por `Ack`, solo por la relectura o por los dos queda como valor
      del ajuste.
- [ ] Una relectura con un valor distinto del pedido y sin `Ack` correcto cuenta como rechazo al
      vencer el plazo, y un `Ack` correcto que llega después de esa relectura confirma el cambio.
- [ ] Un `Ack` con error o la falta de respuesta en 3 s devuelven el valor anterior y emiten el
      error correspondiente.
- [ ] Perder la conexión con un cambio pendiente lo devuelve al valor anterior.
- [ ] Un ajuste sin respuesta 3 s después de `Ready` es `Unsupported`, y pasa a `Known` si su
      valor llega más tarde.
- [ ] Una notificación espontánea actualiza el ajuste.
- [ ] Un auto-apagado fuera de la lista se expone como valor «actual».
- [ ] El nombre vacío o de más de 20 bytes (12 sin MTU) se rechaza sin enviar nada.
- [ ] Con una preparación en curso (§4), las operaciones de ajustes no envían nada.
- [ ] Olvidar desconecta y borra la báscula recordada aunque no llegue el `Ack`.
- [ ] La báscula recordada guarda y recupera el modelo, el firmware y el número de serie, y no
      aparece en la copia de seguridad.

**UI (test instrumentado con la báscula simulada):**
- [ ] Desde Ajustes se abre «Mi báscula» y muestra la información de la simulada.
- [ ] Cambiar el sonido, el auto-apagado y la unidad se refleja en la pantalla.
- [ ] En modo Básico no aparecen la sensibilidad ni la precisión; en modo Experto sí.
- [ ] Renombrar actualiza el nombre en la pantalla.
- [ ] Olvidar muestra la vista sin báscula recordada.

**General:**
- [ ] Textos en español e inglés.
- [ ] `docs/PROTOCOL.md` actualizado:
  - escritura y lectura de `0x16`;
  - etiquetas de sensibilidad y precisión;
  - `0x1A` con payload vacío;
  - el nuevo handshake;
  - `0x0B`, `0x19` y `0x1C` como «Código, sin verificar».
- [ ] `docs/API.md` actualizado con `request()` y los comandos nuevos.
- [ ] Solo se ejecutan los tests de este spec, no la batería completa.

**Verificación manual con la DOT real (no bloquea el «terminado»):**
- [x] Con `adb logcat -s BleScale`, cada cambio se envía (`TX`) y se ve si llega `Ack`, la
      relectura o las dos (`RX`). La DOT siempre manda `Ack`.
- [x] Sensibilidad, precisión y auto-apagado se reflejan en la báscula (vistos en la app oficial,
      porque la DOT no tiene pantalla). El sonido no: la DOT lo rechaza.
- [x] El nombre nuevo aparece al volver a escanear.
- [x] Olvidar deja la báscula lista para emparejarla de nuevo.
- [x] Lo verificado se marca en `PROTOCOL.md` §13.

## 6. Preguntas abiertas

1. **Lectura del auto-apagado:** resuelta en el plan a partir de la APK. El parser
   (`BleService$15.onCharacteristicChanged`) lee `timing_standby` y `normal_standby`, y
   `DeviceDetailsActivity` muestra `timing_standby / 60` minutos. Ver §3.1.
2. **Precisión:** resuelta con la DOT: `1` (Alta) muestra decimales y `10` (Baja), gramos enteros
   redondeados (`PROTOCOL.md` §13 #4).
3. **Apagar y restablecer de fábrica:** la APK los envía como `write(0x0B, [])` y
   `write(0x19, [])`, y tras restablecer se desconecta a los 1,5 s. Apagar se añadió el 2026-12-04
   tras verificarlo con la DOT; restablecer sigue fuera.
4. **`Ack` en la DOT:** resuelta: la DOT manda `Ack` a cada escritura. La relectura inmediata
   trae el valor anterior en la unidad y el auto-apagado, por eso §3.2 relee solo sin `Ack`.

## 7. Alternativas descartadas

- **Selector de 1 a 99 min para el auto-apagado**, como la app oficial: se prefirió una lista corta
  y fácil de leer.
- **Incluir apagar y restablecer de fábrica como experimentales:** los comandos se conocen por la
  APK, pero un restablecimiento es irreversible y no se ha probado con hardware.
- **Confirmar solo con `Ack` del protocolo:** si la DOT no lo manda, todos los cambios acabarían
  en «La báscula no respondió».
- **Olvidar sin conexión**, como la app oficial: se mantiene la restricción del spec.
- **Guardar los ajustes para mostrarlos sin conexión:** podrían no coincidir con los reales si se
  cambian con los botones físicos o con otra app.
- **Simulador con modo de fallo:** los fallos se cubren en los tests con una conexión falsa.
