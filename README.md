# FrTune

Toolkit avanzado para Android 8 o superior. Todo se procesa en el teléfono, sin anuncios, cuentas ni pagos.

| Módulo | Qué hace |
| --- | --- |
| **Monitor de red** | Conexiones por app en tiempo real mediante VPN local (sin root), dominio por SNI/DNS/HTTP, peticiones y respuestas HTTP, datos sin procesar en hexadecimal o texto, volcado PCAP, exportación CSV y cortafuegos por app y dominio, y descifrado de HTTPS con CA propia por app |
| **Batería y datos** | Consumo por app en datos móviles y Wi‑Fi (hoy, 7 y 30 días), actividad de batería por app, corriente, temperatura y capacidad |
| **NFC** | Lectura de NFC‑A/B/F/V, volcado de memoria, 13 tipos de registro, 42 tareas y condiciones, copia, borrado, contraseña NTAG21x, bloqueo y comandos directos |
| **Ubicación simulada** | Punto fijo, rutas con velocidad, mando flotante, botón de ubicación real, altitud, precisión, variación, favoritos y recientes; detecta y guía la autorización como app de ubicación de prueba |
| **PDF** | Editar texto existente, añadir texto, imágenes y dibujos, resaltar, formas, firma manuscrita y digital, censura irreversible, OCR, formularios, organizar páginas, unir, dividir, comprimir, proteger, marca de agua, numeración, exportar a imágenes o texto, crear desde fotos, texto o escáner |
| **Parchear con Frida** | Inyecta frida-gadget en un APK (estilo objection patchapk) y lo vuelve a firmar, en el dispositivo y sin root: añade System.loadLibrary del gadget a la clase de entrada, descarga el gadget oficial de Frida, reconstruye y firma (v1/v2/v3) el APK listo para reinstalar; para tus apps o pruebas autorizadas |
| **Linux (proot)** | Kali/Debian/Alpine **rootless** dentro de FrTune (sin Termux, sin root, sin PC): proot y su loader compilados desde fuente con el NDK (viajan en `nativeLibraryDir`); se instala un rootfs importando o descargando un `.tar.xz` y se abre una shell de Linux donde `apt install` trae las herramientas de Kali |
| **Terminal local** | Shell del sistema (`/system/bin/sh`) ejecutándose dentro del sandbox de FrTune, sin Termux ni root ni PC, con entrada/salida en vivo; primer paso hacia un entorno Linux propio (siguiente: Kali rootless por proot) |
| **Shell ADB inalámbrico** | Tras emparejar, conecta al puerto de depuración por TCP+TLS 1.3 con la clave ya autorizada y ejecuta comandos en el móvil (modo comando único o **terminal interactivo shell v2/PTY** con stdin, ⌃C y salida en vivo), replicando el transporte de AOSP (CNXN/STLS/OPEN/shell,v2); autodescubrimiento mDNS en la red (sin teclear IP/puerto), autocompletado (lista curada + binarios del dispositivo + historial), logcat en vivo, captura de pantalla (PNG) e instalación de APK por red en streaming (cmd package install); cierra el flujo completo sin Shizuku ni PC: emparejar → conectar → operar |
| **Emparejar ADB (sin Shizuku)** | Vinculación de depuración inalámbrica de Android 11+ hecha por completo en el dispositivo, sin Shizuku ni PC: TLS 1.3, SPAKE2 (BoringSSL compilado en el dispositivo con el código de 6 cifras) y AES-128-GCM, replicando el protocolo de AOSP; registra la clave de FrTune en el dispositivo objetivo |
| **Pentest · Kali & Frida** | Guía de Kali NetHunter rootless (Termux + proot), detección del entorno, comandos de Frida/Objection, script universal de desanclado de SSL y runner de órdenes en el dispositivo; para auditar tus equipos y apps o pruebas autorizadas |
| **DevTools web** | Navegador con consola (y evaluación de JavaScript), registro de red por recurso (tipo, estado, tamaño y tiempo), código fuente del DOM e inspección de elementos tocándolos, al estilo de las DevTools de Chrome |
| **QR** | 11 tipos de contenido, 10 plantillas, 8 formas de módulo, degradados, imagen de fondo, logotipo, comprobación de lectura, escáner por cámara o imagen e historial |
| **Inspector de APK** | Inspecciona el APK de una app instalada o de un archivo: identidad, versión, SDKs, permisos, componentes (actividades, servicios, receptores, proveedores), firma (SHA‑256), manifiesto descodificado, contenido del paquete y código de sus clases en smali (dexlib2/baksmali) o descompilado a Java (Jadx), en el dispositivo |
| **Acceso** | Privilegios ADB sin PC con Shizuku (o root): se concede permisos a sí misma, captura el dispositivo entero, gestiona apps y lee el registro, sin ordenador |
| **Sistema** | Monitor de CPU, RAM y temperaturas, gestor de apps y APK, archivos con análisis de espacio y ZIP, red (ping, traceroute, puertos, LAN, whois), procesos, terminal, consola ADB en el dispositivo, registro, información del dispositivo y ajustes root |

## Permisos que se activan a mano

Con **Shizuku** o root, FrTune se concede estos permisos sola desde la pantalla **Acceso**, sin PC. El modo manual sigue disponible:


- **Datos por app:** Ajustes › Acceso a datos de uso › FrTune.
- **Ubicación simulada:** Opciones de desarrollador › Elegir app de ubicación de prueba › FrTune.
- **Batería medida por Android** (opcional, una sola vez):
  ```
  adb shell pm grant com.frtune.toolkit android.permission.BATTERY_STATS
  ```
- **Registro de todas las apps** (opcional):
  ```
  adb shell pm grant com.frtune.toolkit android.permission.READ_LOGS
  ```

## Límites conocidos

- El contenido de HTTPS puede descifrarse activando «Descifrar HTTPS» e instalando la CA de FrTune (Opciones de captura); funciona en apps que confíen en certificados de usuario y sin *pinning*. Sin descifrar, y en QUIC, se ven app, dominio, tamaño y tiempos.
- Sólo puede haber una VPN activa en Android, así que la captura no convive con otra VPN.
- Desde Android 10 las apps no pueden encender o apagar el Wi‑Fi (ni el Bluetooth desde Android 12). Sin root, esas tareas abren el panel del sistema.
- Las etiquetas RFID de 125 kHz no son compatibles con el hardware NFC de los teléfonos.
- El OCR reconoce alfabetos latinos.

## Compilación y firma

Cada push a `main` ejecuta las pruebas y publica una [release](https://github.com/russofranco86hot/FrTune/releases/latest) con los APK firmados. Descarga directa de la última versión: [FrTune‑arm64‑v8a.apk](https://github.com/russofranco86hot/FrTune/releases/latest/download/FrTune-arm64-v8a.apk) · [FrTune‑universal.apk](https://github.com/russofranco86hot/FrTune/releases/latest/download/FrTune-universal.apk).

Secrets necesarios (entre paréntesis, otros nombres aceptados):

| Secret | Contenido |
| --- | --- |
| `KEYSTORE_BASE64` (`ANDROID_KEYSTORE_BASE64`, `SIGNING_KEYSTORE_BASE64`, `SIGNING_KEY`, `KEYSTORE_FILE`, `KEYSTORE`) | Almacén de claves en base64 |
| `KEYSTORE_PASSWORD` (`ANDROID_KEYSTORE_PASSWORD`, `SIGNING_STORE_PASSWORD`, `KEY_STORE_PASSWORD`, `STORE_PASSWORD`) | Contraseña del almacén |
| `KEY_ALIAS` (`ANDROID_KEY_ALIAS`, `SIGNING_KEY_ALIAS`, `KEYSTORE_ALIAS`, `ALIAS`) | Alias |
| `KEY_PASSWORD` (`ANDROID_KEY_PASSWORD`, `SIGNING_KEY_PASSWORD`) | Contraseña de la clave; si falta se usa la del almacén |

En local, con JDK 17 y el SDK de Android:

```
./gradlew :app:testDebugUnitTest :app:assembleDebug
```
