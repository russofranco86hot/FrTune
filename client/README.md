# FrTune Conectar (cliente mínimo)

App aparte (`com.frtune.link`) que solo se conecta al hotspot Wi‑Fi Direct de FrTune y tuneliza TODO
el tráfico (tun2socks, hev-socks5-tunnel) al SOCKS5 del anfitrión (192.168.49.1:8181). Se entrega al
otro dispositivo para no instalar FrTune entero.

Es un proyecto Gradle INDEPENDIENTE (no está en el `settings.gradle` raíz, para no romper el CI, que
hace sparse-checkout de `app/`). Se compila a mano y su APK se commitea como asset de la app:

    ./gradlew -p client :link:assembleDebug
    cp client/link/build/outputs/apk/debug/link-debug.apk app/src/main/assets/frtune-link.apk

Rehacer el asset solo cuando cambie el cliente (LinkVpn/MainActivity) o el .so nativo.
