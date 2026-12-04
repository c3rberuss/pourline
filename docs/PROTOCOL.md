# Protocolo BLE de las básculas TIMEMORE Black Mirror

Especificación del protocolo de comunicación entre la app y las básculas TIMEMORE Black Mirror
**DOT**, **Basic 3** y **ESPRO** (el que la app oficial llama internamente "Ble2025").

No depende de ningún lenguaje: con este documento se puede implementar un cliente en Android, iOS,
Web Bluetooth, Python (`bleak`), ESP32, etc. La implementación de referencia está en el módulo
[`protocol`](../protocol/src/main/kotlin/dev/josueamaya/pourline/protocol); su uso se explica en [API.md](API.md).

## Contenido

1. [Origen y fiabilidad](#1-origen-y-fiabilidad)
2. [Modelos compatibles](#2-modelos-compatibles)
3. [Descubrimiento (anuncio BLE)](#3-descubrimiento-anuncio-ble)
4. [Servicio GATT](#4-servicio-gatt)
5. [Secuencia de conexión](#5-secuencia-de-conexión)
6. [Formato de trama](#6-formato-de-trama)
7. [CRC-16/MODBUS](#7-crc-16modbus)
8. [Tipos de operación](#8-tipos-de-operación)
9. [Tabla de comandos](#9-tabla-de-comandos)
10. [Detalle de cada comando](#10-detalle-de-cada-comando)
11. [Recepción y separación de tramas](#11-recepción-y-separación-de-tramas)
12. [Ejemplos completos](#12-ejemplos-completos)
13. [Pendiente de verificar](#13-pendiente-de-verificar)
14. [Cómo verificar con hardware](#14-cómo-verificar-con-hardware)

---

## 1. Origen y fiabilidad

El protocolo se obtuvo por ingeniería inversa de la app oficial `com.timemore.blackmirror`
**v2.6.0** (versionCode 132), con el único fin de lograr interoperabilidad con una báscula propia.
Clases de origen (nombres de jadx):

| Clase original | Contenido |
|---|---|
| `ble.BleService$15.onCharacteristicChanged` (`Scale2025DataParser`) | Separación de tramas y parser de respuestas |
| `ble.c` (`Ble2025DeviceUtils`) | Construcción de tramas, CRC y envío de comandos |
| `ble.BleService` | Secuencia de conexión, emparejamiento, MTU y handshake |
| `c5.a`, `ble.model.ScaleModel` | Anuncio BLE e identificación del modelo |
| `ble.BrewModeStageBean` | Modos y etapas de preparación |
| `DeviceDetailsActivity` | Pantalla de ajustes de la báscula: auto-apagado, sensibilidad, precisión, nombre y olvidar |

A lo largo del documento cada dato lleva su nivel de confianza:

| Nivel | Significado |
|---|---|
| **Código** | Se ve explícitamente en el código de la app oficial |
| **Inferido** | Se deduce del uso que hace la app, pero no aparece explícito |
| **Desconocido** | Se sabe que existe, pero no se conoce su significado |

> Lo marcado como **Verificado con la DOT** se probó el 2026-12-04 con una DOT real (firmware `v1.0.4`,
> Android 15) y Pourline; el resto sigue sin probar con hardware. Ver [§13](#13-pendiente-de-verificar).

El parser (`BleService$15.onCharacteristicChanged`) no se descompila con las opciones normales
("Method dump skipped"). Se lee con esta orden de `jadx`, sobre la APK y sin ejecutar nada de ella:

```bash
jadx --no-imports --show-bad-code --comments-level debug \
  --single-class com.timemore.blackmirror.ble.BleService <apk>
```

> La clase `Commands$Scales` de la app oficial pertenece al protocolo **antiguo** (báscula doble
> TES08) y usa otros números de comando. **No** aplica a este protocolo.

## 2. Modelos compatibles

| Modelo | Nombre de firmware (cmd `0x13`) | Código en el anuncio | `scaleType` interno | Valida CRC* |
|---|---|---|---|---|
| Black Mirror **DOT** | `TES017` | `1` | `1` | No |
| Black Mirror **Basic 3** | `TES016` | `2` | `3` | Sí |
| Black Mirror **ESPRO** | `TES015` | `3` | `2` | Sí |
| Black Mirror doble (antigua) | `TES08` | — | `0` | Otro protocolo |

\* La app oficial solo comprueba el CRC de las tramas recibidas en Basic 3 y ESPRO (`isBasic3FamilyScale() && !isDotScale()`).
Con la DOT no lo comprueba porque su firmware envía el CRC mal: **Verificado con la DOT** (2026-12-04), **todas** las tramas
que manda la DOT (peso, respuestas y `ACK`) llevan un CRC inválido. La DOT sí acepta las tramas con el CRC correcto.
**Recomendación:** comprobar el CRC, registrar los fallos y no descartar la trama. (Confianza: Código)

**Capacidades por modelo.** La app oficial decide qué ajustes enseña con una tabla de capacidades
(`g5.a` / `f5.b`). Con ella, la pantalla de ajustes de la **DOT** no muestra el sonido de los botones,
aunque el protocolo tenga `0x07`. **Verificado con la DOT** (2026-12-04): la DOT contesta a la lectura de `0x07` (`0`) pero
rechaza la escritura con `ACK` de error, así que Pourline también oculta el sonido con la DOT.
(Confianza: Código para la tabla.)

La DOT **no tiene pantalla ni botones** de tara, unidad o temporizador: solo el de encendido, que también
sirve para el restablecimiento de fábrica y el modo de emparejamiento. Todo lo que mide se lee en la app.

## 3. Descubrimiento (anuncio BLE)

La báscula publica **manufacturer specific data** con *company ID* `0xFFFF`.
Android (`ScanRecord.getManufacturerSpecificData(0xFFFF)`) y la mayoría de stacks devuelven el payload
**sin** los 2 bytes del company ID:

| Byte | Campo | Valores |
|---|---|---|
| 0 | Tipo de anuncio | `1` o `2` (con cualquier otro valor, el dispositivo no es una báscula compatible) |
| 1 | Código de modelo | `1` DOT · `2` Basic 3 · `3` ESPRO |
| 2 | Versión de protocolo (opcional) | Desconocido |

(Confianza: Código.) La app oficial también muestra dispositivos que no tienen estos datos pero sí
un nombre anunciado. Como respaldo de la identificación se puede usar el servicio `FFF0` o que el
nombre contenga `TIMEMORE`.

## 4. Servicio GATT

| Elemento | UUID | Propiedad | Uso |
|---|---|---|---|
| Servicio | `0000fff0-0000-1000-8000-00805f9b34fb` | — | Servicio principal |
| Notify | `0000fff1-0000-1000-8000-00805f9b34fb` | Notify | Báscula → app |
| Write | `0000fff2-0000-1000-8000-00805f9b34fb` | Write | App → báscula |
| CCCD | `00002902-0000-1000-8000-00805f9b34fb` | — | Descriptor para activar las notificaciones de `FFF1` |

La app oficial también conoce el *Weight Scale Service* estándar (`0x181D`, característica `0x2A9D`)
y el *Device Information Service* (`0x180A`), pero el tráfico del protocolo 2025 va por `FFF0`.

## 5. Secuencia de conexión

Orden que sigue `BleService` (Confianza: Código):

```mermaid
sequenceDiagram
    participant App
    participant Báscula
    App->>Báscula: connectGatt (transporte LE)
    Báscula-->>App: conectado
    App->>Báscula: discoverServices
    alt bondState == BOND_NONE
        App->>Báscula: createBond()
        Báscula-->>App: BOND_BONDED
    end
    App->>Báscula: requestMtu(247)
    App->>Báscula: CCCD de FFF1 = ENABLE_NOTIFICATION
    Note over App: esperar 500 ms
    App->>Báscula: READ 0x05 batería
    App->>Báscula: READ 0x13 modelo
    App->>Báscula: READ 0x08 modo de preparación
    App->>Báscula: READ 0x02 temporizador
    App->>Báscula: READ 0x18 precisión
    App->>Báscula: READ 0x0C nombre
    Note over App: Pourline sigue con 0x06, 0x10, 0x12, 0x07, 0x17 y 0x16
    Báscula-->>App: respuestas + notificaciones de peso (0x01)
```

Notas:

- La conexión se considera lista cuando llega una respuesta válida al **modelo** (`0x13`).
  Si el modelo es inválido (`-1`), la app oficial no entra en estado *Ready*.
- Si el MTU falla, se puede seguir con el MTU por defecto (23): todas las tramas habituales caben en 20 bytes.
  La excepción es un nombre largo con `0x0C`.
- Las operaciones GATT deben ejecutarse de **una en una** (limitación de Android).
- La app oficial además lee la unidad (`0x06`) y el firmware (`0x10`) desde otras pantallas, y el
  resto de ajustes cuando se abre `DeviceDetailsActivity`.
- El handshake de **Pourline** (`ScaleCommands.handshake`) hace 12 lecturas, en este orden:
  `0x05` batería, `0x13` modelo, `0x08` modo, `0x02` temporizador, `0x18` precisión, `0x0C` nombre,
  `0x06` unidad, `0x10` firmware, `0x12` número de serie, `0x07` sonido, `0x17` sensibilidad y
  `0x16` tiempo de espera. Así la pantalla «Mi báscula» tiene todos los valores al abrirse.
- **Verificado con la DOT** (2026-12-04): la DOT ya está emparejada tras el primer uso; MTU 247; contesta a las 12 lecturas
  menos a `0x12` (número de serie), todas en unos 0,4 s. La app oficial tampoco muestra un número de serie.

## 6. Formato de trama

Todas las tramas, en ambos sentidos, tienen este formato. Los enteros multibyte van en **big-endian**.

```
 0      1      2      3      4      5      6 … 6+N-1     6+N    6+N+1
┌──────┬──────┬──────┬──────┬─────────────┬───────────┬─────────────┐
│ 0xA5 │ 0x5A │  op  │ cmd  │ len (u16 BE)│ payload   │ CRC (u16 BE)│
└──────┴──────┴──────┴──────┴─────────────┴───────────┴─────────────┘
```

| Offset | Tamaño | Campo | Descripción |
|---|---|---|---|
| 0 | 2 | Cabecera | Siempre `A5 5A` |
| 2 | 1 | `op` | Tipo de operación ([§8](#8-tipos-de-operación)) |
| 3 | 1 | `cmd` | Comando ([§9](#9-tabla-de-comandos)) |
| 4 | 2 | `len` | Longitud del payload, N (0–1024) |
| 6 | N | `payload` | Datos del comando |
| 6+N | 2 | `crc` | CRC-16/MODBUS de los bytes `0 … 6+N-1` |

Tamaño total: `N + 8` bytes. Una trama con `len > 1024` se considera inválida.

## 7. CRC-16/MODBUS

| Parámetro | Valor |
|---|---|
| Polinomio | `0x8005` (reflejado: `0xA001`) |
| Valor inicial | `0xFFFF` |
| Entrada/salida reflejadas | Sí |
| XOR final | `0x0000` |
| Valor de comprobación (`"123456789"`) | `0x4B37` |
| Orden en la trama | Big-endian: byte alto primero |

```python
def crc16_modbus(data: bytes) -> int:
    crc = 0xFFFF
    for b in data:
        crc ^= b
        for _ in range(8):
            crc = (crc >> 1) ^ 0xA001 if crc & 1 else crc >> 1
    return crc
```

## 8. Tipos de operación

| `op` | Sentido | Significado | Payload | Confianza |
|---|---|---|---|---|
| `0x02` | App → báscula | **Lectura**: pide el valor de `cmd` | Vacío (`len = 0`) | Código |
| `0x02` | Báscula → app | Respuesta a una lectura | Según el comando | Verificado con la DOT |
| `0x03` | App → báscula | **Escritura** de un valor | Según el comando | Código |
| `0x03` | Báscula → app | **ACK** de la escritura | 1 byte: `1` = OK, otro valor = error | Verificado con la DOT |
| `0x01` | Báscula → app | Notificación espontánea (peso; batería cada 30 s) | Según el comando | Verificado con la DOT |

**Confirmación de una escritura.** La app oficial no espera el `ACK` del protocolo: da el cambio por
bueno cuando Android confirma la escritura GATT y después relee el valor (Confianza: Código).

**Verificado con la DOT** (2026-12-04): la DOT manda `ACK` a cada escritura, en unos 100–200 ms. Si se relee justo después de
escribir, contesta a la lectura con el valor **anterior** en la unidad (`0x06`) y el auto-apagado (`0x16`);
la precisión, la sensibilidad y el nombre sí se releen con el valor nuevo. Por eso Pourline (`request()`, ver
[API.md §6](API.md#6-recetas)) espera el `ACK` hasta 1 s (`ACK_GRACE_MS`) y solo relee si no llega.
Confirma con lo **primero que llegue**, dentro de un único plazo de 3 s:

| Llega | Resultado |
|---|---|
| `ACK` del mismo `cmd` con `1` | Confirmado |
| Relectura (o notificación) con el valor pedido | Confirmado |
| `ACK` del mismo `cmd` con otro valor | Rechazado, en el acto |
| Relectura con un valor distinto, y al vencer el plazo ni `ACK` correcto ni valor pedido | Rechazado |
| Nada en el plazo | Sin respuesta |
| La conexión se pierde | Desconectado |

Un valor distinto no decide solo: la báscula puede aplicar el cambio con retraso. Las escrituras sin
valor que releer (`0x1A`) se deciden solo por su `ACK`. (Confianza: Inferido, es una decisión de
Pourline.)

El parser de la app oficial trata `op = 0x03` como ACK. Cualquier otro valor de `op` lo interpreta
según `cmd`, sin distinguir entre respuesta y notificación. Un cliente robusto debe hacer lo mismo
y no depender del valor exacto de `op` en las tramas recibidas.

## 9. Tabla de comandos

L = lectura (`op 0x02`) · E = escritura (`op 0x03`) · N = la báscula lo notifica.

| `cmd` | Nombre | L | E | N | Modelos | Resumen |
|---|---|---|---|---|---|---|
| `0x01` | Peso | | | ✓ | Todos | Peso, flujo, tiempo |
| `0x02` | Temporizador | ✓ | ✓ | ✓ | Todos | Iniciar, pausar, reiniciar |
| `0x03` | Ratio café:agua | ✓ | | ✓ | Basic 3 / DOT | u16 |
| `0x04` | Control de ratio/dosis | ✓ | ✓ | ✓ | Basic 3 / DOT | Dosis objetivo |
| `0x05` | Batería | ✓ | | ✓ | Todos | Porcentaje |
| `0x06` | Unidad de peso | ✓ | ✓ | ✓ | Todos | g / oz |
| `0x07` | Sonido de botones | ✓ | ✓ | ✓ | Todos | On/off |
| `0x08` | Modo y etapa | ✓ | ✓ | ✓ | Todos | Estándar, pour-over, espresso |
| `0x09` | Tiempo de preinfusión | | | ✓ | ESPRO | Etapa + segundos |
| `0x0B` | Apagado | | ✓ | ✓ | Todos | Aviso de apagado; la app oficial lo escribe vacío para apagar |
| `0x0C` | Nombre | ✓ | ✓ | | Todos | Texto UTF-8 |
| `0x0D` | Tara | | ✓ | ✓ | Todos | Poner a cero |
| `0x10` | Versión de firmware | ✓ | | | Todos | Texto |
| `0x12` | Número de serie | ✓ | | | Todos | Texto |
| `0x13` | Modelo | ✓ | | | Todos | `TES0xx` |
| `0x16` | Tiempo de espera | ✓ | ✓ | ✓ | Todos | 2 × u16 (segundos, `normal_standby`) |
| `0x17` | Sensibilidad | ✓ | ✓ | ✓ | Todos | Nivel |
| `0x18` | Precisión | ✓ | ✓ | ✓ | Todos | `1` o `10` |
| `0x19` | Restablecer de fábrica | | ? | ✓ | Todos | Escritura vacía; código de resultado |
| `0x1A` | Olvidar dispositivo | | ✓ | ✓ | Todos | Escritura vacía; desvincular |
| `0x25` | Brillo de pantalla | ✓ | | ✓ | ESPRO | 0–100 |

`0x1C` aparece en la app oficial como comando "terminal" junto a `0x0B`, `0x19` y `0x1A`. La app
oficial lo envía antes de desconectar a mano (Código, sin verificar); su efecto es Desconocido.

## 10. Detalle de cada comando

### `0x01` Peso (notificación)

La báscula lo envía de forma continua mientras está conectada.

| Offset | Tipo | Campo | Escala |
|---|---|---|---|
| 0 | **i32** BE (con signo) | Peso | g ×10 · oz ×100 |
| 4 | **i16** BE (con signo) | Flujo | (g ×10 · oz ×100) por segundo |
| 6 | u16 BE | Tiempo del temporizador | segundos |
| 8 | u8 (opcional) | Fuera de rango | `1` = sobrepeso o peso negativo excesivo |

- La escala depende de la **unidad actual** de la báscula ([`0x06`](#0x06-unidad-de-peso)):
  `peso = valor / 10` en gramos y `valor / 100` en onzas. Un cliente debe recordar la última
  unidad recibida (Confianza: Código), y también la que escribió cuando llega su `ACK` correcto (ver `0x06`).
- El peso y el flujo pueden ser **negativos**, por ejemplo al retirar la taza tras hacer tara.
- Un payload de menos de 8 bytes se descarta.

### `0x02` Temporizador

| Código | Estado / acción |
|---|---|
| `1` | En marcha / **iniciar** |
| `2` | En pausa / **pausar** |
| `3` | Reiniciado / **reiniciar** |

- Escritura: `[código]`. Ejemplo: iniciar = `A5 5A 03 02 00 01 01 18 67`.
- Lectura / notificación: `[código]`.
- La app oficial vuelve a leer `0x02` tras cada escritura para sincronizar el estado.

### `0x03` Ratio café:agua

- Respuesta: `u16` (exactamente 2 bytes). La escala no está confirmada; probablemente ratio ×10
  (`150` = 1:15) (Inferido).

### `0x04` Control de ratio / dosis

| Escritura | Payload | Significado (Inferido) |
|---|---|---|
| Abrir | `FF 00 00 00 00` | Activar el modo ratio |
| Cerrar | `01 00 00 00 00` | Desactivar el modo ratio |
| Fijar dosis | `04` + `i32(dosis_g × 10)` | Dosis de café objetivo |
| Borrar dosis | `02` + `i32(0)` | La app la envía cuando la dosis es ≤ 0 |
| — | `03` | Aparece en la pantalla de datos de preparación. Desconocido |

- Respuesta: exactamente 5 bytes, `[modo u8][valor i32]`. La app oficial lo considera "cerrado"
  cuando `modo == 1 && valor == 0`.

### `0x05` Batería

| Offset | Campo |
|---|---|
| 0 | Estado (Desconocido; probablemente si está cargando). Con la DOT al 100 % llega `3` |
| 1 | Porcentaje 0–100 (la app oficial lo limita a ese rango) |

### `0x06` Unidad de peso

- `0` = gramos · `1` = onzas. Escritura: `[código]`. Lectura / notificación: `[código]`.
- **Verificado con la DOT** (2026-12-04): la DOT contesta a la escritura solo con el `ACK`, sin notificar la unidad nueva. El
  cliente debe adoptar la unidad escrita al recibir el `ACK` correcto: si no, sigue leyendo los pesos con la
  escala anterior (Pourline: `ScaleMessageParser.onSent`).
- Al cambiar la unidad, cambia la escala de los valores de [`0x01`](#0x01-peso-notificación).

### `0x07` Sonido de botones

- `0` = apagado · `1` = encendido. Escritura y lectura: `[valor]`.
- **Verificado con la DOT** (2026-12-04): la DOT contesta a la lectura con `0` y rechaza la escritura con `ACK` de error.

### `0x08` Modo y etapa de preparación

- Escritura: `[modo, etapa]`. Respuesta: `[modo, etapa, (i32 parámetro)]`. El parámetro solo
  viene si `len ≥ 6` y su significado es Desconocido.

| Modo | Etapa | Descripción (traducida de la app oficial) |
|---|---|---|
| `1` Estándar | `0` | Modo estándar |
| `2` Pour-over | `0` | Estado inicial |
| | `1` | Antes de preparar: pesando la dosis de café |
| | `2` | Esperando; tras una cuenta atrás de 3 s muestra `--`; al detectar peso pasa a la etapa 3 |
| | `3` | Preparando (primeros 40 s) |
| | `4` | Pasados 40 s: esperando que se retire la taza o se termine manualmente |
| | `5` | Taza retirada: pausa; peso y tiempo parpadean a 1 Hz |
| `3` Espresso | `0` | Estado inicial |
| | `1` | Esperando las primeras gotas |
| | `2` | Hasta 12 s: tiempo en marcha, flujo y peso normales |
| | `3` | Esperando que deje de caer líquido |
| | `4` | Basic 3 / DOT: resultado parpadeando · ESPRO: esperando que deje de caer |
| | `5` | ESPRO: peso y tiempo parpadeando a 1 Hz |

Escrituras que usa la app oficial: `[2, 0]` (iniciar pour-over), `[2, 1]`, `[2, 2]` y `[3, 1]` (iniciar espresso).

### `0x09` Tiempo de preinfusión (solo ESPRO)

- `[etapa u8 (1–3), segundos u16 (≤ 599)]`. Fuera de esos rangos se ignora.

### `0x0B` Apagado

- Notificación `[código]` cuando la báscula se apaga.
- La app oficial la apaga con una escritura de payload vacío, `write(0x0B, [])`, y solo con la
  báscula conectada. **Verificado con la DOT** (2026-12-04): la báscula se apaga.
- Pourline la envía desde "Apagar báscula" (Mi báscula y el menú de la tarjeta de Preparar) con
  `request(..., reread = false)` y, con cualquier resultado, desconecta sin reconexión automática.

### `0x0C` Nombre del dispositivo

- Lectura: texto UTF-8. Escritura: el nuevo nombre en UTF-8, sin terminador.
- Con el MTU por defecto, la trama entera debe caber en 20 bytes (nombre de 12 bytes como máximo).
  Con el MTU negociado (247) caben 20 bytes de nombre: Pourline no deja pasar de 12 bytes si el MTU no
  se negoció (`ScaleConnection.mtuNegotiated`).
- La app oficial relee el nombre (`0x0C`) tras escribirlo. (Confianza: Código)
- **Verificado con la DOT** (2026-12-04): `ACK` correcto, la relectura trae el nombre nuevo y aparece al volver a escanear,
  también en la app oficial.

### `0x0D` Tara

- Escritura: `[0x00, 0x00]` → `A5 5A 03 0D 00 02 00 00 7B FC`.
- Notificación: `[1]` cuando se ha hecho tara, también si se pulsa el botón físico.

### `0x10` Firmware · `0x12` Número de serie · `0x13` Modelo

- Texto. El modelo es ASCII (`TES017`, …) y puede incluir bytes nulos que hay que eliminar.
- **Verificado con la DOT** (2026-12-04): modelo `TES017` y firmware `v1.0.4`. La DOT **no contesta** a `0x12`.

### `0x16` Tiempo de espera (auto-apagado)

- Lectura: `[u16 a]` o `[u16 a, u16 b]`, big-endian. `a` son los **segundos** de espera
  (`timing_standby` en la APK) y `b` es `normal_standby`, que la app oficial no usa. Los minutos son
  `a / 60` (división entera); si `a` es menor de 60 s se ignora. (Código)
- Escritura: `[u16 segundos, 0x00, 0x00]`, con los segundos = minutos × 60. Rango de la app oficial:
  1–99 min. Ejemplos de `ProtocolTest`: 5 min → `A5 5A 03 16 00 04 01 2C 00 00 17 E2`;
  1 min → `... 00 3C 00 00 2E E2`; 99 min → `... 17 34 00 00 58 66`. (Código)
- **Verificado con la DOT** (2026-12-04): la DOT contesta con un solo `u16` (`03 84` = 900 s = 15 min de fábrica); no hay
  `normal_standby`. Acepta la escritura con `ACK`, pero una relectura inmediata trae el valor anterior (§8).
  El valor escrito se conserva y la app oficial lo muestra igual.

### `0x17` Sensibilidad

- Escritura: `[0x05, nivel + 1]`, donde `nivel` es el índice (empezando en 0) de la opción elegida en la app oficial.
- Respuesta: si `len == 1`, el nivel es el byte 0; si `len ≥ 2`, el byte 1.
- Etiquetas (Código): `1` = Alta, `2` = Media, cualquier otro valor = Baja.
- **Verificado con la DOT** (2026-12-04): la DOT contesta `[0x05, nivel]` (de fábrica `05 01`, Alta) y acepta los niveles 1, 2 y 3.

### `0x18` Precisión

- Valores válidos: `1` o `10`. La app oficial ignora cualquier otro.
- Escritura: `[10]` si se elige la 2.ª opción del selector y `[1]` en otro caso.
- **Verificado con la DOT** (2026-12-04): con `1` el peso se muestra con decimales; con `10`, en gramos enteros redondeados.
- Etiquetas (Código): `1` = Alta, `10` = Baja.

### `0x19` Restablecer de fábrica · `0x1A` Olvidar dispositivo · `0x1C`

- Respuesta / notificación: `[código]`.
- `0x1A`: escritura de payload vacío, `A5 5A 03 1A 00 00 60 61`. La app oficial la envía, espera 1,5 s
  y desvincula la báscula del teléfono. Pourline la envía sin relectura (se decide por su `ACK`) y
  después olvida la báscula y desconecta; el vínculo de Android lo quita el usuario en los ajustes
  de Bluetooth. (Código)
- **Verificado con la DOT** (2026-12-04): tras `0x1A` la DOT corta la conexión ella misma. Después de quitar el vínculo en
  Android, se vuelve a emparejar y conectar sin problemas.
- `0x19`: escritura de payload vacío; tras restablecer, la app oficial se desconecta a los 1,5 s.
  **Código, sin verificar.** Pourline no la envía.
- `0x1C`: la app oficial la envía antes de desconectar a mano. **Código, sin verificar.** Pourline no
  la envía.

### `0x25` Brillo (solo ESPRO)

- `[porcentaje]` de 0 a 100. Un valor mayor de 100 se considera inválido.

## 11. Recepción y separación de tramas

Una notificación BLE puede contener **varias tramas** seguidas o **solo una parte** de una trama. Algoritmo recomendado:

1. Añadir los bytes recibidos a un buffer.
2. Buscar `A5 5A`; descartar los bytes anteriores.
3. Si no hay al menos 6 bytes desde la cabecera, esperar a la siguiente notificación.
4. Leer `len`. Si `len > 1024`, era un falso positivo: avanzar 1 byte y volver al paso 2.
5. Si no hay `len + 8` bytes, esperar a la siguiente notificación.
6. Extraer la trama, comprobar el CRC (marcarlo, no descartar) y continuar después de ella.

La app oficial no guarda en buffer las tramas incompletas: las descarta. La implementación de
referencia (`FrameDecoder`) sí lo hace.

## 12. Ejemplos completos

Vectores calculados de forma independiente; los tests del módulo `protocol` los usan.

| Descripción | Bytes |
|---|---|
| Leer batería | `A5 5A 02 05 00 00 5A 51` |
| Tara | `A5 5A 03 0D 00 02 00 00 7B FC` |
| Iniciar temporizador | `A5 5A 03 02 00 01 01 18 67` |
| ACK de la tara (OK) | `A5 5A 03 0D 00 01 01 0C 64` |
| Batería 87 % | `A5 5A 02 05 00 02 00 57 95 5D` |
| Modelo `TES017` (DOT) | `A5 5A 02 13 00 06 54 45 53 30 31 37 FA 50` |
| Peso 18,5 g · 2,3 g/s · 42 s | `A5 5A 01 01 00 09 00 00 00 B9 00 17 00 2A 00 8E 50` |
| Peso −1,2 g · −0,5 g/s · 0 s | `A5 5A 01 01 00 08 FF FF FF F4 FF FB 00 00 35 EC` |

Desglose del peso de 18,5 g:

```
A5 5A        cabecera
01           op (notificación, supuesto)
01           cmd = peso
00 09        len = 9
00 00 00 B9  peso   = 185  → 18,5 g
00 17        flujo  = 23   → 2,3 g/s
00 2A        tiempo = 42 s
00           fuera de rango = no
8E 50        CRC-16/MODBUS
```

## 13. Pendiente de verificar

Prueba con una DOT real (firmware `v1.0.4`) el 2026-12-04, con Pourline y la app oficial 2.6.0 como referencia:

| # | Duda | Resultado |
|---|---|---|
| 1 | Valor de `op` en las notificaciones de peso | **Verificado**: `0x01`, igual que la batería que llega sola cada 30 s |
| 2 | Si la DOT exige emparejamiento | **Sin verificar**: Pourline y la app oficial siempre emparejan; con el vínculo, todo funciona |
| 3 | Propiedad de escritura de `FFF2` (con o sin respuesta) | **Sin verificar**: el cliente se adapta y las escrituras funcionan |
| 4 | Significado de `0x18` (1 / 10) | **Verificado**: `1` muestra decimales; `10`, gramos enteros redondeados |
| 5 | Payload completo de `0x04` y escala de `0x03` | **Sin verificar**: la DOT no tiene pantalla, así que el modo ratio solo existe dentro de la app oficial |
| 6 | Byte 0 de la batería | **Sin verificar**: al 100 % llega siempre `3` |
| 7 | Si la DOT envía un CRC válido | **Verificado**: nunca; todas sus tramas llevan el CRC mal |
| 8 | Si la DOT contesta a las lecturas de `0x07`, `0x12`, `0x16` y `0x17` | **Verificado**: a todas menos a `0x12` |
| 9 | Si la DOT manda `ACK` a cada escritura, la relectura, o las dos | **Verificado**: siempre `ACK`; la relectura inmediata de `0x06` y `0x16` trae el valor anterior (§8) |
| 10 | Qué representa el segundo `u16` de `0x16` (`normal_standby`) | **Verificado**: la DOT no lo manda |
| 11 | Si olvidar (`0x1A`) deja la DOT lista para emparejarla de nuevo | **Verificado**: sí; la DOT corta la conexión ella misma |
| 12 | Si el nombre nuevo (`0x0C`) aparece al volver a escanear | **Verificado**: sí, también en la app oficial |
| 13 | Efecto de `0x0B`, `0x19` y `0x1C` | `0x0B` **verificado**: apaga la DOT. `0x19` y `0x1C` sin verificar: Pourline no los envía |
| 14 | Si la DOT admite el sonido de botones (`0x07`) | **Verificado**: no; rechaza la escritura con `ACK` de error |

## 14. Cómo verificar con hardware

**Opción A — log de la app propia.** Conectar la báscula y ejecutar:

```bash
adb logcat -s BleScale
```

Se registran todas las tramas enviadas (`TX`), las tramas recibidas que no se saben interpretar
(`RX sin interpretar`) y los fallos de CRC.

**Opción B — captura del tráfico de la app oficial** (para comparar con lo que hace la app original):

1. En el teléfono: *Opciones de desarrollador* → activar **Registro de Bluetooth HCI snoop**.
2. Apagar y encender el Bluetooth.
3. Usar la app oficial: conectar, hacer tara, iniciar/pausar el temporizador, cambiar la unidad, etc.
   Apuntar a qué hora se hace cada acción.
4. `adb bugreport bugreport.zip` y extraer `FS/data/misc/bluetooth/logs/btsnoop_hci.log`.
5. Abrirlo en Wireshark con el filtro `btatt` y buscar los valores que empiezan por `a5 5a`.
