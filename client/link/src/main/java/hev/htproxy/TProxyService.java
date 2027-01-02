package hev.htproxy;

/**
 * Enlace JNI de la librería nativa hev-socks5-tunnel (tun2socks), licencia MIT.
 *
 * El .so registra sus funciones nativas EXACTAMENTE a esta clase (hev/htproxy/TProxyService) en
 * JNI_OnLoad. Por eso el paquete y el nombre de la clase no pueden cambiarse sin recompilar la
 * librería con otros PKGNAME/CLSNAME. No renombrar ni mover esta clase.
 *
 * Fuente: https://github.com/heiher/hev-socks5-tunnel  (compilada con el NDK para FrTune).
 */
public final class TProxyService {
    private TProxyService() {
    }

    static {
        System.loadLibrary("hev-socks5-tunnel");
    }

    public static native boolean TProxyStartService(String config_path, int fd);

    public static native boolean TProxyStopService();

    public static native boolean TProxyIsRunning();

    public static native long[] TProxyGetStats();
}
