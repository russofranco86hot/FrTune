package com.frtune.toolkit

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.frtune.toolkit.ui.Panel
import com.frtune.toolkit.ui.Screen
import com.frtune.toolkit.ui.Scrolling

/** Una herramienta: título y explicación (en qué consiste y para qué sirve). */
private data class ToolInfo(val title: String, val body: String)

private val TOOLS: List<ToolInfo> = listOf(
    ToolInfo(
        "Acceso y privilegios",
        "Es el centro de permisos de FrTune. Muchas herramientas potentes (ejecutar comandos del sistema, conceder permisos a otras apps, cambiar ajustes ocultos) necesitan privilegios de ADB o root. Aquí los activas de tres formas, todas sin PC:\n" +
            "• Shizuku: una app aparte que, una vez activa, le presta a FrTune privilegios de ADB.\n" +
            "• ADB inalámbrico propio: FrTune se conecta a la «Depuración inalámbrica» de este mismo teléfono y se auto‑concede ADB, sin Shizuku ni ordenador.\n" +
            "• Root: si el teléfono está rooteado, se usa directamente.\n" +
            "En Android 16/17 hace falta conceder además el permiso de «acceso a la red local» para que la app pueda conectarse a la depuración de su propio teléfono."
    ),
    ToolInfo(
        "Emparejar ADB (sin Shizuku)",
        "La «Depuración inalámbrica» de Android (11+) exige emparejar una vez el cliente con un código de 6 dígitos antes de poder conectarse. Esta pantalla hace ese emparejamiento dentro de FrTune (protocolo SPAKE2, igual que el adb de un PC): abres en Ajustes «Vincular dispositivo con código», copias el código y el puerto de vinculación, y FrTune queda emparejado. Es el paso previo para que FrTune pueda darse ADB a sí mismo sin ordenador."
    ),
    ToolInfo(
        "Shell / Consola ADB inalámbrico",
        "Una vez emparejado y conectado por «Depuración inalámbrica», aquí ejecutas comandos ADB como si tuvieras el teléfono enchufado a un PC: `pm` (gestión de paquetes y permisos), `settings`, `dumpsys`, `cmd`, `input`, etc. Sirve para conceder permisos especiales, inspeccionar el sistema o automatizar, todo desde el propio móvil. La «Consola ADB» es la terminal interactiva sobre esa conexión."
    ),
    ToolInfo(
        "Terminal local",
        "Un intérprete de comandos (shell) del sistema dentro de FrTune, sin Termux ni root. Corre con los permisos normales de la app, así que ves tu parte del sistema de archivos y ejecutas utilidades estándar de Android (toybox): `ls`, `ps`, `cat`, `ping`, etc. Útil para inspección rápida sin instalar nada."
    ),
    ToolInfo(
        "Linux (proot)",
        "Instala y ejecuta una distribución Linux completa (Kali, Debian…) DENTRO de FrTune, sin root y sin Termux. Usa proot, que simula el superusuario y redirige las rutas del sistema de archivos en espacio de usuario (sin modificar el teléfono). Así obtienes un entorno Linux real donde instalar paquetes con apt y correr herramientas de escritorio (Python, nmap, etc.).\n" +
            "Limitación: al no haber un kernel propio ni root auténtico, algunas herramientas que necesitan módulos del kernel o acceso crudo al hardware no funcionan. En teléfonos muy nuevos (páginas de 16 KB, Android reciente) proot puede no arrancar."
    ),
    ToolInfo(
        "Pentest · Kali & Frida",
        "Un panel que reúne herramientas de auditoría de seguridad (pentesting) para usar sin PC:\n" +
            "• Kali rootless: despliega el entorno de Kali Linux sobre proot para tener su arsenal (nmap, sqlmap, etc.) en el móvil.\n" +
            "• Frida / Objection: motor de instrumentación dinámica para analizar y modificar apps en tiempo de ejecución.\n" +
            "• Unpinning (anti SSL‑Pinning): desactiva las protecciones que impiden ver el tráfico cifrado de una app, para poder interceptarlo y analizarlo.\n" +
            "Pensado para desarrolladores, auditores y curiosos que estudian cómo funcionan las apps y su seguridad."
    ),
    ToolInfo(
        "Parchear con Frida",
        "Normalmente, para usar Frida (una herramienta de ingeniería inversa e instrumentación dinámica) necesitas instalar un servidor en el teléfono y tener permisos de superusuario (root).\n" +
            "El Frida Gadget es una librería compartida (.so en Android) que se incrusta directamente dentro del archivo instalador de la aplicación (el APK). Al hacer esto (lo que se llama «parchear»), la aplicación carga el motor de Frida automáticamente cada vez que se abre, saltándose la necesidad de tener root.\n\n" +
            "¿Para qué se usa en la práctica?\n" +
            "Desarrolladores, auditores de seguridad (pentesters) y curiosos lo utilizan principalmente para:\n" +
            "• Saltarse el SSL Pinning: muchas apps bloquean el monitoreo del tráfico de red para que no veas qué datos envían a sus servidores. Con Frida puedes desactivar esa protección e interceptar el tráfico (con Burp Suite o HTTP Toolkit).\n" +
            "• Evadir detecciones de seguridad: engañar a una app para que no detecte que el teléfono está rooteado, que tiene la depuración activada o que corre en un emulador.\n" +
            "• Modificar la lógica de la app en vivo: cambiar lo que devuelve una función (por ejemplo, que esUsuarioPremium() siempre devuelva true en memoria, sin tocar el código original).\n" +
            "• Analizar tráfico cifrado: leer los datos justo antes de que la app los encripte para enviarlos, o justo después de desencriptarlos al recibirlos."
    ),
    ToolInfo(
        "Compartir internet (Hotspot)",
        "Comparte la conexión de este teléfono con otros dispositivos y, opcionalmente, oculta que lo estás haciendo.\n" +
            "• Crear la red: abre la «Zona Wi‑Fi y módem» del sistema. Puedes compartir los datos móviles o —en Samsung— activar «Compartir Wi‑Fi» para repartir la MISMA red Wi‑Fi a la que estás conectado (útil en redes gestionadas de hoteles o cruceros, donde cada dispositivo pagaría aparte). Todos los que se unan quedan en tu misma red.\n" +
            "• Modo invisible (requiere root): normaliza el TTL/Hop‑Limit de todo el tráfico reenviado para que el operador o la red gestionada vea los paquetes de tus dispositivos como si salieran de este mismo teléfono, sin delatar el tethering. Usa iptables/ip6tables y desactiva el offload por hardware (si no, las reglas no se aplican).\n" +
            "• Compartir SIN root (como NetShare): FrTune crea un grupo Wi‑Fi Direct (WifiP2pManager, SSID DIRECT‑GO‑FrTune, dueño en 192.168.49.1) y levanta un proxy HTTP (8282) y SOCKS5 (8181); los dispositivos salen a través del teléfono, que reenvía su tráfico como propio (mismo TTL/IP) → invisible, sin root. Wi‑Fi Direct convive con tu Wi‑Fi, así que sirve para compartir la Wi‑Fi de un hotel/crucero o los datos móviles. En cada dispositivo hay que poner el proxy (192.168.49.1:8282) en los ajustes de esa Wi‑Fi. Si hay Shizuku/ADB, FrTune se concede solo el permiso de ubicación/Wi‑Fi cercano que Wi‑Fi Direct necesita.\n" +
            "• Recibir transparente (FrTune en ambos equipos): el equipo que recibe instala FrTune y activa una VpnService con tun2socks (librería nativa hev‑socks5‑tunnel, MIT) que captura TODO el tráfico (TCP y UDP, DNS incluido) y lo reenvía al SOCKS5 del anfitrión (192.168.49.1:8181). Así funcionan TODAS las apps (WhatsApp, llamadas, etc.) sin configurar proxy y sin root; el anfitrión re‑origina el tráfico (mismo TTL/IP).\n" +
            "Límites: sin root, una app normal no puede crear el hotspot ni tocar el TTL (solo abrir los ajustes). Algunos kernels no incluyen los módulos xt_TTL/xt_HL. Comparte tu propia conexión entre tus dispositivos respetando las condiciones de la red a la que te conectas."
    ),
    ToolInfo(
        "Inspector de APK",
        "Abre cualquier APK (instalado o un archivo) y lo examina por dentro sin instalarlo:\n" +
            "• Permisos que declara y por qué pueden ser sensibles.\n" +
            "• Firma del certificado (quién lo publicó) e integridad.\n" +
            "• Contenido: manifiesto, recursos y archivos del paquete.\n" +
            "• Clases y código: descompila a smali/Java (vía jadx) para leer su lógica.\n" +
            "Sirve para auditar qué hace una app, detectar permisos abusivos o estudiar su funcionamiento."
    ),
    ToolInfo(
        "Monitor de red",
        "Observa en vivo el tráfico de red del teléfono: conexiones activas, peticiones HTTP/S, a qué servidores habla cada app, con volcado de paquetes y un cortafuegos para bloquear apps. Con la interceptación TLS (certificado propio) puedes ver el contenido del tráfico cifrado de las apps que lo permitan. Útil para privacidad y análisis."
    ),
    ToolInfo(
        "DevTools web",
        "Un navegador con herramientas de desarrollador integradas: inspeccionar el DOM, consola JavaScript, y ver la actividad de red de la página. Como las DevTools de un navegador de escritorio, pero en el móvil."
    ),
    ToolInfo(
        "Batería y datos",
        "Muestra qué aplicaciones consumen más batería y más datos, separando el gasto por red móvil y por Wi‑Fi, para identificar apps que gastan de más en segundo plano."
    ),
    ToolInfo(
        "Etiquetas NFC",
        "Lee y escribe etiquetas NFC, y permite automatizar tareas al acercar una etiqueta (por ejemplo, activar/desactivar ajustes). Útil para accesos rápidos y automatizaciones físicas."
    ),
    ToolInfo(
        "Ubicación simulada",
        "Fija una ubicación falsa (mock location) para el teléfono: un punto fijo, rutas simuladas o un mando flotante para moverte. Requiere activar FrTune como «app de ubicación simulada» en Opciones de desarrollador. Útil para pruebas de apps que dependen del GPS."
    ),
    ToolInfo(
        "PDF",
        "Suite para PDF: editar texto y contenido, firmar (con certificado), OCR para reconocer texto en escaneos, y organizar páginas (unir, dividir, rotar, reordenar). Todo en el móvil, sin subir el documento a ningún servidor."
    ),
    ToolInfo(
        "Códigos QR",
        "Crea códigos QR con estilo (colores, logo) y los lee con la cámara. Para compartir enlaces, Wi‑Fi, texto, etc."
    ),
    ToolInfo(
        "Ajustes root / del sistema",
        "Cambia ajustes ocultos del sistema (los que normalmente requieren `adb shell settings` o root) desde una interfaz. Necesita privilegios de ADB o root. Úsalo con cuidado: tocar ajustes del sistema puede afectar al funcionamiento del teléfono."
    ),
    ToolInfo(
        "Monitor / Dispositivo / Procesos / Red (sistema)",
        "Herramientas de diagnóstico: Monitor muestra el estado del sistema en tiempo real; Dispositivo, las características del teléfono; Procesos, lo que se está ejecutando y su memoria; Red, el estado de la conectividad. Para ver de un vistazo cómo está el equipo."
    ),
)

@Composable
fun InfoScreen() {
    Screen("Guía de herramientas") {
        Scrolling {
            Text(
                "Qué hace cada herramienta de FrTune y para qué sirve. Muchas funciones avanzadas requieren activar ADB o root en «Acceso y privilegios».",
                color = com.frtune.toolkit.ui.Ash,
                style = MaterialTheme.typography.bodyMedium,
            )
            TOOLS.forEach { t ->
                Panel(t.title) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(t.body, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            Text(
                "FrTune es una herramienta para auditoría de seguridad, desarrollo y análisis en tus propios dispositivos o con autorización. Úsala de forma responsable y legal.",
                color = com.frtune.toolkit.ui.Ash,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}
