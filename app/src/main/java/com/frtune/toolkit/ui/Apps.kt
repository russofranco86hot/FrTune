package com.frtune.toolkit.ui

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Android
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.frtune.toolkit.App
import java.util.concurrent.ConcurrentHashMap

class AppRef(val pkg: String, val label: String, val uid: Int, val system: Boolean)

/** Resolución de UID/paquete a nombre e icono, con caché. */
object Apps {
    private val pm: PackageManager get() = App.ctx.packageManager
    private val byUid = ConcurrentHashMap<Int, AppRef>()
    private val icons = LruCache<String, ImageBitmap>(200)

    fun uid(uid: Int): AppRef = byUid.getOrPut(uid) {
        val pkgs = pm.getPackagesForUid(uid)
        when {
            uid == -1 -> AppRef("", "Desconocida", uid, true)
            uid == 0 -> AppRef("root", "Sistema (root)", uid, true)
            pkgs.isNullOrEmpty() -> AppRef("uid:$uid", if (uid == 1000) "Sistema Android" else "Sistema (UID $uid)", uid, true)
            else -> {
                val infos = pkgs.mapNotNull { runCatching { pm.getApplicationInfo(it, 0) }.getOrNull() }
                val ai = infos.minByOrNull { it.packageName.length }
                if (ai == null) AppRef(pkgs[0], pkgs[0], uid, true)
                else AppRef(ai.packageName, if (uid == 1000) "Sistema Android" else pm.getApplicationLabel(ai).toString() + if (infos.size > 1) " (+${infos.size - 1})" else "", uid, isSystem(ai))
            }
        }
    }

    fun isSystem(ai: ApplicationInfo) = ai.flags and ApplicationInfo.FLAG_SYSTEM != 0 && ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP == 0
    fun label(pkg: String) = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
    fun installed(): List<AppRef> = pm.getInstalledApplications(0)
        .map { AppRef(it.packageName, pm.getApplicationLabel(it).toString(), it.uid, isSystem(it)) }.sortedBy { it.label.lowercase() }

    fun icon(pkg: String): ImageBitmap? = icons[pkg] ?: runCatching { pm.getApplicationIcon(pkg).toBitmap(96, 96).asImageBitmap() }.getOrNull()?.also { icons.put(pkg, it) }
}

@Composable
fun AppIcon(pkg: String, size: Dp = 40.dp) {
    val b by produceState<ImageBitmap?>(null, pkg) { value = io { Apps.icon(pkg) } }
    Box(Modifier.size(size)) { b?.let { Image(it, null, Modifier.size(size)) } ?: Icon(Icons.Default.Android, null, Modifier.size(size), tint = Ash) }
}
