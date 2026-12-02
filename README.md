# Radio en Vivo — Babymetal Radio

App Android para transmitir **en vivo** el micrófono del teléfono a la
estación de **Zeno.fm** de Babymetal Radio. El 24/7 ya corre en el
AutoDJ de Zeno; esta app es la otra pieza: cuando el locutor se
conecta, Zeno detiene el AutoDJ solo, y cuando se desconecta, el
AutoDJ vuelve solo.

## Qué hace

- Captura el micrófono (44.1 kHz, mono).
- Lo codifica a **MP3, 128 kbps, 44.1 kHz, estéreo** con **LAME 3.100**
  compilado con el NDK (Android no trae codificador MP3 en MediaCodec).
- Lo manda por el protocolo fuente de Icecast a Zeno (`SOURCE
  <mountpoint>`, autenticación Basic con la contraseña de fuente).
- Corre en un **servicio en primer plano** con notificación persistente
  para que Android no mate la transmisión.
- Si se cae la conexión, **reintenta solo** (2 s, 4 s, 8 s… hasta 30 s).
- Pantalla en español: estado, temporizador al aire, medidor de nivel
  del micrófono y botón grande TRANSMITIR / DETENER.

## Cómo se llena (datos de Zeno)

En la app: **Ajustes de Zeno**. Los datos están en el panel de Zeno:

> Stations → tu estación → **Broadcast Settings**

| Campo | Valor |
|---|---|
| Host | `stream.zeno.fm` (viene por defecto) |
| Puerto | `80` (viene por defecto) |
| Mountpoint | El de tu estación, **con `/` al inicio** (ej. `/babymetalradio`) |
| Contraseña | La **contraseña de fuente** (source password), no la de tu cuenta de Zeno |

La contraseña y los demás datos se guardan **solo en el teléfono**
(SharedPreferences local). No hay ninguna credencial en el código ni en
el repo.

## Cómo se arma el APK (GitHub Actions)

Igual que GuerraDeGusanos y DatGarScanApp: al hacer push a `main`
(o con *Run workflow* a mano) corre `.github/workflows/build.yml`:

1. Java 17 (Temurin) + Gradle 8.9.
2. Instala NDK `27.0.12077973` y CMake `3.22.1` (para compilar LAME).
3. `./gradlew assembleDebug`.
4. Sube el APK como artifact **`radio-en-vivo-debug-apk`**.

No hay que instalar el Android SDK en esta máquina: el build corre en
Actions.

## Probar en vivo

1. Instala el APK de depuración en el teléfono.
2. Abre la app, ve a **Ajustes de Zeno** y llena host, puerto,
   mountpoint y la contraseña de fuente.
3. Dale a **TRANSMITIR** y acepta el permiso de micrófono.
4. Habla: el estado debe decir **EN VIVO** y el medidor moverse.
5. Escucha tu estación de Zeno en otro aparato: debe sonar tu voz.
6. Dale a **DETENER**: el AutoDJ de Zeno vuelve solo.

## Arquitectura (archivos clave)

- `app/src/main/java/com/babymetalradio/live/MainActivity.kt` — pantalla
  principal (estado, temporizador, medidor, botón).
- `app/src/main/java/com/babymetalradio/live/LiveService.kt` — servicio
  en primer plano: micrófono + codificación + envío + reconexión.
- `app/src/main/java/com/babymetalradio/live/IcecastClient.kt` —
  protocolo fuente de Icecast (handshake `SOURCE` + MP3 continuo).
- `app/src/main/java/com/babymetalradio/live/Mp3Encoder.kt` — puente
  JNI al codificador.
- `app/src/main/java/com/babymetalradio/live/SettingsManager.kt` —
  ajustes en SharedPreferences local.
- `app/src/main/cpp/native-lib.cpp` — JNI: `lame_init`,
  `lame_encode_buffer` (mismo buffer mono como canal L y R),
  `lame_encode_flush`, `lame_close`.
- `app/src/main/cpp/lame/` — LAME 3.100 vendoreado (solo el
  codificador; sin el decodificador mpglib) + `config.h` escrito a
  mano para el NDK. Licencia LGPL en `lame/LICENSE-LAME.txt`.

## Decisiones de diseño

- **MP3 con LAME, no AAC**: Zeno documenta MP3 como formato
  principal y el AutoDJ/escucha es MP3. MediaCodec de Android no
  tiene codificador MP3, así que se compila LAME con el NDK.
- **Micrófono mono, salida estéreo**: el mic del teléfono es mono;
  LAME se configura a 2 canales y se le pasa el mismo buffer como L
  y R. El MP3 sale estéreo, como pide Zeno.
- **Servicio en primer plano + `START_STICKY`**: si Android mata el
  servicio, se reinicia y reanuda la transmisión solo (queda
  registrado que estaba en vivo).
- **Sin credenciales en el repo**: host/puerto/mount/contraseña solo
  viven en el teléfono. El workflow no usa secretos.
- **Versiones iguales a GuerraDeGusanos**: AGP 8.5.2, Kotlin 2.0.21,
  Gradle 8.9, compileSdk/targetSdk 35, minSdk 26, Java 17.

## Lo que falta por verificar

- **El build de NDK nunca corrió en esta máquina** (no hay Android SDK
  local). El primer build de GitHub Actions es el que confirma que
  LAME + el JNI compilan bien. El código C sí se verificó aparte:
  los 19 archivos de LAME compilan y enlazan con el `config.h` que se
  incluye aquí (probado con gcc en esta máquina; el NDK es Clang para
  ARM, no gcc x86, así que queda esa última confirmación pendiente).
- **Prueba en vivo con la estación real**: necesita la contraseña de
  fuente de Zeno puesta en el teléfono; no se puede probar desde aquí.
- **Latencia y calidad en un teléfono real**: el tamaño de bloque
  (4096 muestras ≈ 93 ms) y la calidad LAME 2 son valores razonables
  para empezar; si se oye cortado o con retraso, se ajustan.
- **Permiso de micrófono en segundo plano**: en Android 14+ el
  servicio declara `foregroundServiceType="microphone"`; si el sistema
  lo restringe, la pantalla lo muestra como error al abrir el micrófono.
