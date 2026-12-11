<div align="center">

<img src="docs/images/icon.svg" width="112" alt="Icono de Pourline">

# Pourline

**Café de filtro, vertido a vertido.**

App Android para preparar café de filtro y espresso con las básculas TIMEMORE Black Mirror por Bluetooth. El café de filtro también se prepara sin báscula.

[![Licencia: GPL v3](https://img.shields.io/badge/licencia-GPL--3.0-1668E8.svg)](LICENSE)
![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.3-7F52FF?logo=kotlin&logoColor=white)
![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?logo=jetpackcompose&logoColor=white)

</div>

---

## Capturas

<table>
  <tr>
    <td align="center"><img src="docs/images/screenshots/01-preparar.png" width="200" alt="Pantalla Preparar"><br><sub><b>Preparar</b><br>Receta, café, dosis y molienda sugerida para tu molino</sub></td>
    <td align="center"><img src="docs/images/screenshots/02-sesion-grafica.png" width="200" alt="Sesión con gráfica en tiempo real"><br><sub><b>Sesión con báscula</b><br>Peso y flujo en tiempo real frente a la curva objetivo</sub></td>
    <td align="center"><img src="docs/images/screenshots/03-resumen.png" width="200" alt="Resumen de la preparación"><br><sub><b>Resumen</b><br>Flujo, estabilidad del chorro y ajuste a la receta</sub></td>
    <td align="center"><img src="docs/images/screenshots/04-sin-bascula.png" width="200" alt="Sesión sin báscula"><br><sub><b>Sin báscula</b><br>Temporizador guiado paso a paso</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/images/screenshots/05-editor-receta.png" width="200" alt="Editor de recetas"><br><sub><b>Editor de recetas</b><br>Pasos de Verter, Remover, Esperar y Acción</sub></td>
    <td align="center"><img src="docs/images/screenshots/06-metodo-4-6.png" width="200" alt="Generador del método 4:6"><br><sub><b>Método 4:6</b><br>Sabor, intensidad y ritmo de vertido</sub></td>
    <td align="center"><img src="docs/images/screenshots/07-leer-etiqueta.png" width="200" alt="Lectura de la etiqueta del café"><br><sub><b>Leer etiqueta</b><br>Los datos del café salen de una foto de la bolsa</sub></td>
    <td align="center"><img src="docs/images/screenshots/08-ficha-cafe.png" width="200" alt="Ficha del café"><br><sub><b>Ficha del café</b><br>Lo que queda en la bolsa y la bitácora de cata</sub></td>
  </tr>
</table>

## Qué hace

### Preparar
- **Recetas paso a paso** con cuatro tipos de paso: Verter, Remover, Esperar y Acción. Cada tipo tiene su color, y el cambio de paso se avisa con sonido y vibración.
- **Recetas recomendadas**: recetas de baristas y campeonatos en Recetas > Recomendadas. Se preparan tal cual, sin guardarlas, o se guarda una copia para ajustarla. El catálogo vive en [`catalog/recipes.json`](catalog/README.md) y se actualiza sin publicar una versión nueva.
- **Cuenta atrás de inicio** y tiempo total de la receta a la vista.
- **Pasos previos guiados**: tara, dosis y vertido. Con V60, V60 NEO, Kalita Wave u Origami, la app pesa el gotero antes del café y no hace falta una segunda tara. Tras la dosis, la sesión espera a «Listo para verter», así puedes nivelar el café con WDT sin que arranque el reloj. «Reiniciar» deshace un arranque en falso y conserva la dosis.
- **Pesar los granos** antes de moler y usar ese peso como dosis.
- **Gráfica de vertido en tiempo real**: peso, flujo y regularidad del chorro, comparados con la curva objetivo de la receta.
- **Bebida real**: al levantar el gotero, la preparación termina sola y guarda el peso de la bebida que quedó en la jarra. Se puede corregir después en el historial.
- **Con o sin báscula**: sin báscula, la app te guía con el temporizador de cada paso.

### Espresso
- **Tiros con la báscula**: elige «Espresso» en Preparar o una receta de espresso. El tiro empieza con un botón al activar la bomba o solo con las primeras gotas, y termina solo cuando deja de caer café o al retirar la taza.
- **Gráfica del tiro** con peso y flujo, el rendimiento objetivo como línea y el rango de tiempo como franja. Un aviso suena unos gramos antes del rendimiento (ajustable en Ajustes).
- **Recetas de espresso** con dosis, rendimiento y rango de tiempo.
- **Historial de tiros** con el tiempo hasta las primeras gotas, la preinfusión y la comparación entre espressos.

### Registrar
- **Historial** de cada preparación, con su gráfica, notas de cata y comparación con preparaciones anteriores.
- **Catálogo de cafés**: tostador, origen, proceso y fecha de tueste. Los datos se leen de la etiqueta con la cámara mediante OCR en el propio dispositivo, sin conexión.
- **Molinos** con conversión de molienda entre ellos a partir de pares de calibración.

### Herramientas
- **Calculadora de ratio** café/agua.
- **Generador del método 4:6** (Tetsu Kasuya): elige sabor, intensidad y ritmo de vertido, y guárdalo como receta.
- **Compartir recetas** como imagen con un código QR que otra instalación de Pourline puede importar.

### Mi báscula
- **Configura la báscula sin la app oficial** desde Ajustes > Báscula > Mi báscula: sonido de los botones, apagado automático y unidad g/oz. En modo Experto, también la sensibilidad y la precisión.
- **Cambia el nombre** de la báscula y consulta su modelo, firmware, número de serie y batería. Sin conexión se muestra la última información conocida.
- **Apaga la báscula** desde la app al terminar, aquí o desde el menú de la báscula en Preparar.
- **Olvida la báscula** cuando la cambias o la regalas.

### Y además
- Modos **Básico** y **Experto** según cuánto detalle quieras ver.
- **Recorrido guiado** la primera vez que abres la app.
- Disponible en **español** e **inglés**.

## Privacidad y red

- La app solo se conecta a internet para descargar [`catalog/recipes.json`](catalog/recipes.json) de `raw.githubusercontent.com`: al abrir **Recomendadas**, como mucho una vez al día, o al deslizar para actualizar. Funciona sin conexión con la copia incluida en el APK.
- Sin cuentas, sin publicidad y sin telemetría. La de ML Kit, que usa el OCR de las etiquetas, está desactivada en el manifiesto.
- Tus recetas, cafés, fotos y preparaciones no salen del teléfono, salvo en la copia de seguridad o la receta que tú exportes o compartas.
- El escáner de QR lo da Google Play services, que es otra app con sus propias reglas.

## Básculas compatibles

| Modelo | Estado |
|---|---|
| TIMEMORE Black Mirror **DOT** | Objetivo principal, probada con hardware (firmware v1.0.4) |
| TIMEMORE Black Mirror **Basic 3** | Mismo protocolo, sin probar con hardware |
| TIMEMORE Black Mirror **ESPRO** | Mismo protocolo, sin probar con hardware |

¿No tienes báscula? Hay una **báscula simulada** para probar la app de punta a punta.

El protocolo BLE está documentado en [`docs/PROTOCOL.md`](docs/PROTOCOL.md), independiente del lenguaje, para que cualquiera pueda implementar su propio cliente (iOS, Web Bluetooth, Python, ESP32…).

## Stack

| Área | Tecnología |
|---|---|
| Lenguaje | Kotlin 2.3 |
| UI | Jetpack Compose + Material 3 |
| Navegación | Navigation 3 |
| Persistencia | Room |
| Serialización | kotlinx.serialization |
| OCR | ML Kit Text Recognition (modelo incluido en el APK) |
| QR | ZXing (generar) + Google Code Scanner (leer) |
| Build | Android Gradle Plugin 9, R8 en release |

### Módulos

```
Pourline
├── protocol/   Protocolo BLE en Kotlin/JVM puro: tramas, CRC-16/MODBUS, comandos y parser
└── app/        App Android: conexión BLE, UI, recetas, historial, cafés y molinos
```

`:protocol` no depende de Android, así que se puede probar con tests JVM y reutilizar en otros proyectos.

## Compilar

**Requisitos:** JDK 17 y Android SDK con la plataforma 37 (Android Studio reciente).

```bash
git clone git@github.com:c3rberuss/pourline.git
cd pourline

# APK de debug
./gradlew :app:assembleDebug

# APK de release (reducido y ofuscado con R8)
./gradlew :app:assembleRelease
```

#### Firma de release

El release se firma con tu propio keystore. Crea `keystore.properties` en la raíz del proyecto (está en `.gitignore`):

```properties
storeFile=/ruta/absoluta/a/pourline-release.jks
storePassword=…
keyAlias=…
keyPassword=…
```

En CI se usan las variables de entorno `POURLINE_KEYSTORE_FILE`, `POURLINE_KEYSTORE_PASSWORD`, `POURLINE_KEY_ALIAS` y `POURLINE_KEY_PASSWORD`, que tienen prioridad sobre el archivo. Sin credenciales, `assembleRelease` genera `app-release-unsigned.apk`, que no se puede instalar.

#### Publicar una versión

Al subir un tag `vX.Y.Z`, el workflow `.github/workflows/release.yml` compila el APK firmado y lo publica en GitHub Releases como `pourline-X.Y.Z.apk`. La versión sale del tag: `versionName` es el tag sin la `v` y `versionCode = X·1000000 + Y·10000 + Z·100 + etapa`. Los tags `vX.Y.Z-alpha.N`, `-beta.N` y `-rc.N` (N de 1 a 29) se publican como pre-release, con etapa N, 30 + N y 60 + N; la versión final usa 99, así que siempre queda por encima de sus pre-releases. Obtainium solo instala pre-releases si se activa «Incluir pre-releases» en la app.

```bash
git tag v1.0.0
git push origin v1.0.0
```

Necesita estos secretos en el repositorio: `POURLINE_KEYSTORE_BASE64` (el keystore en base64), `POURLINE_KEYSTORE_PASSWORD`, `POURLINE_KEY_ALIAS` y `POURLINE_KEY_PASSWORD`.

### Tests

```bash
./gradlew :protocol:test                  # protocolo
./gradlew :app:testDebugUnitTest          # tests JVM de la app
./gradlew :app:connectedDebugAndroidTest  # tests instrumentados (requiere dispositivo o emulador)
```

## Documentación

- [`docs/PROTOCOL.md`](docs/PROTOCOL.md): protocolo BLE de las básculas Black Mirror.
- [`docs/API.md`](docs/API.md): cómo usar las clases Kotlin para conectarse, leer y controlar la báscula.
- [`docs/specs/`](docs/specs): especificaciones y planes de cada funcionalidad.

## Licencia

Pourline es software libre bajo la [GNU General Public License v3.0](LICENSE).

Según el término adicional de la sección 7(b) (ver [`NOTICE`](NOTICE)), cualquier obra derivada debe conservar esta atribución en su código y en los avisos legales de su interfaz (por ejemplo, una pantalla "Acerca de"):

> Based on Pourline by Josué Amaya — https://github.com/c3rberuss/pourline

---

<sub>Pourline es un proyecto independiente. No está afiliado, respaldado ni patrocinado por TIMEMORE. TIMEMORE, Black Mirror y DOT son marcas de sus respectivos propietarios.</sub>
