package com.example.taskprocessmanager

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Mengubah nama proses (com.whatsapp:service) menjadi nama label (WhatsApp Messenger).
 * Hanya aplikasi pengguna dan aplikasi bawaan yang punya ikon di layar utama yang dikenali.
 * Proses sistem dibiarkan apa adanya.
 */
class AppResolver(context: Context) {

    private val pm = context.packageManager

    @Volatile
    private var labeledPackages: Set<String> = emptySet()

    private val labels = ConcurrentHashMap<String, String>()
    private val icons = object : LruCache<String, ImageBitmap>(150) {}

    /** Muat ulang daftar aplikasi terpasang (butuh izin QUERY_ALL_PACKAGES). */
    @Suppress("DEPRECATION")
    fun refresh() {
        try {
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val launchable = pm.queryIntentActivities(launcher, 0)
                .map { it.activityInfo.packageName }
                .toSet()

            labeledPackages = pm.getInstalledApplications(0)
                .filter { ai ->
                    val isSystem = ai.flags and ApplicationInfo.FLAG_SYSTEM != 0
                    !isSystem || ai.packageName in launchable
                }
                .map { it.packageName }
                .toSet()
            labels.clear()
        } catch (e: Exception) {
            // biarkan daftar lama
        }
    }

    /** Mengembalikan (paket, label) jika proses ini aplikasi yang dikenali, selain itu null. */
    fun lookup(processName: String): Pair<String, String>? {
        if (processName.isEmpty()) return null
        val first = processName[0]
        if (first == '[' || first == '/') return null
        val pkg = processName.substringBefore(':')
        if (pkg !in labeledPackages) return null
        return pkg to label(pkg)
    }

    fun isLabeled(pkg: String): Boolean = pkg in labeledPackages

    fun label(pkg: String): String = labels.getOrPut(pkg) {
        try {
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        } catch (e: Exception) {
            pkg
        }
    }

    fun cachedIcon(pkg: String): ImageBitmap? = icons.get(pkg)

    fun icon(pkg: String): ImageBitmap? {
        icons.get(pkg)?.let { return it }
        return try {
            val bmp = pm.getApplicationIcon(pkg).toBitmap(96, 96).asImageBitmap()
            icons.put(pkg, bmp)
            bmp
        } catch (e: Exception) {
            null
        }
    }
}

/** Ikon roda gigi empat warna di kotak abu-abu, untuk proses sistem. */
@Composable
fun SystemIcon(size: Dp = 28.dp) {
    Image(painterResource(R.drawable.ic_system), contentDescription = null, modifier = Modifier.size(size))
}

/** Ikon Layanan untuk layanan yang tidak punya ikon aplikasi. */
@Composable
fun ServiceIcon(size: Dp = 32.dp) {
    Image(painterResource(R.drawable.ic_service), contentDescription = null, modifier = Modifier.size(size))
}

/** Ikon aplikasi dengan lencana roda gigi kecil di kanan bawah (untuk layanan milik aplikasi). */
@Composable
fun ServiceAppIcon(pkg: String, resolver: AppResolver, size: Dp = 32.dp) {
    Box(Modifier.size(size)) {
        AppIcon(pkg, resolver, size)
        Image(
            painterResource(R.drawable.ic_service_badge),
            contentDescription = null,
            modifier = Modifier.size(size * 0.5f).align(Alignment.BottomEnd),
        )
    }
}

/** Ikon aplikasi; proses sistem (paket null) memakai ikon roda gigi; kosong jika ikon tidak ada. */
@Composable
fun AppIcon(pkg: String?, resolver: AppResolver, size: Dp = 28.dp) {
    if (pkg == null) {
        SystemIcon(size)
        return
    }
    // Keadaan diikat ke paket (remember(pkg)): kartu yang dipakai ulang untuk aplikasi lain
    // tidak lagi membawa ikon aplikasi sebelumnya.
    var bmp by remember(pkg) { mutableStateOf(resolver.cachedIcon(pkg)) }
    LaunchedEffect(pkg) {
        if (bmp == null) bmp = withContext(Dispatchers.Default) { resolver.icon(pkg) }
    }
    val image = bmp
    if (image != null) {
        Image(bitmap = image, contentDescription = null, modifier = Modifier.size(size))
    } else {
        Spacer(Modifier.size(size))
    }
}
