package com.example.taskprocessmanager

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private enum class Kind { INTERNAL, EXTERNAL, BLUETOOTH }

private data class AudioDev(
    val id: Int,
    val name: String,
    val kind: Kind,
    @DrawableRes val icon: Int,
    val address: String,
    val detail: String,
    val active: Boolean,
    /** Tingkat volume jalur yang dipakai perangkat ini; -1 bila bukan perangkat aktif. */
    val volNow: Int = -1,
    val volMax: Int = -1,
    // Bahan untuk jendela Properti
    val typeName: String = "",
    val channels: List<Int> = emptyList(),
    val rates: List<Int> = emptyList(),
    val formats: List<String> = emptyList(),
)

private class Volume(val labelRes: Int, val now: Int, val max: Int)

private val BT_TYPES = setOf(7, 8, 23, 26, 27, 30)
private val INTERNAL_TYPES = setOf(1, 2, 18, 21, 24, 25)

private fun kindOf(type: Int) = when {
    type in BT_TYPES -> Kind.BLUETOOTH
    type in INTERNAL_TYPES -> Kind.INTERNAL
    else -> Kind.EXTERNAL
}

@DrawableRes
private fun iconOf(type: Int): Int = when (type) {
    1, 2, 18, 21, 24 -> R.drawable.ic_audio_speaker
    3, 22 -> R.drawable.ic_audio_headset
    4 -> R.drawable.ic_audio_headphone
    9, 10, 29 -> R.drawable.ic_audio_hdmi
    7, 8, 23, 26, 27, 30 -> R.drawable.ic_audio_bt
    5, 6, 11, 12, 13, 19 -> R.drawable.ic_audio_usb
    else -> R.drawable.ic_audio_unknown
}

private fun defaultName(ctx: Context, type: Int): String = ctx.getString(
    when (type) {
        2 -> R.string.audio_name_speaker
        24 -> R.string.audio_name_speaker_safe
        18 -> R.string.audio_name_telephony
        21 -> R.string.audio_name_bus
        25 -> R.string.audio_name_submix
        1 -> R.string.audio_name_earpiece
        4 -> R.string.audio_name_headphones
        3, 22 -> R.string.audio_name_headset
        7, 8, 23, 26, 27, 30 -> R.string.audio_name_bluetooth
        9, 10, 29 -> R.string.audio_name_hdmi
        11, 12, 13, 19, 5, 6 -> R.string.audio_name_usb
        else -> R.string.audio_name_unknown
    },
)

private fun encodingName(e: Int): String? = when (e) {
    2 -> "PCM 16-bit"
    3 -> "PCM 8-bit"
    4 -> "PCM float"
    21 -> "PCM 24-bit"
    22 -> "PCM 32-bit"
    5 -> "AC3"
    6 -> "E-AC3"
    7 -> "DTS"
    8 -> "DTS-HD"
    else -> null
}

/** Perangkat yang sedang dipakai untuk media (Android 13 ke atas), atau perkiraan dari urutan prioritas. */
private fun activeIds(am: AudioManager, devs: List<AudioDeviceInfo>): Set<Int> {
    if (Build.VERSION.SDK_INT >= 33) {
        try {
            val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
            val ids = am.getAudioDevicesForAttributes(attrs).map { it.id }.toSet()
            if (ids.isNotEmpty()) return ids
        } catch (e: Exception) {
            // jatuh ke perkiraan
        }
    }
    val groups = listOf(
        setOf(3, 4, 22, 11, 12, 5, 6),
        setOf(8, 26, 27, 23, 30),
        setOf(9, 10, 29),
        setOf(2, 24),
    )
    for (g in groups) {
        val d = devs.firstOrNull { it.type in g }
        if (d != null) return setOf(d.id)
    }
    return emptySet()
}

private fun loadDevices(ctx: Context): List<AudioDev> {
    val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    val raw = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
    val active = activeIds(am, raw)
    return raw.map { d ->
        // Perangkat internal diberi nama menurut jenisnya; nama produknya hanya nama model HP.
        val name = if (d.type in INTERNAL_TYPES || d.type == 3 || d.type == 4) {
            defaultName(ctx, d.type)
        } else {
            d.productName?.toString()?.trim().orEmpty().ifEmpty { defaultName(ctx, d.type) }
        }
        val parts = ArrayList<String>()
        val ch = d.channelCounts.maxOrNull()
        if (ch != null && ch > 0) parts.add(ctx.getString(R.string.audio_channels, ch))
        val rates = d.sampleRates.filter { it > 0 }.sorted()
        if (rates.isNotEmpty()) {
            val top = rates.last()
            parts.add(if (top % 1000 == 0) "${top / 1000} kHz" else "%.1f kHz".format(top / 1000f))
        }
        val enc = d.encodings.toList().mapNotNull { encodingName(it) }.distinct().take(2)
        if (enc.isNotEmpty()) parts.add(enc.joinToString(" / "))
        val isActive = d.id in active
        val stream = if (d.type == 1) AudioManager.STREAM_VOICE_CALL else AudioManager.STREAM_MUSIC
        AudioDev(
            volNow = if (isActive) am.getStreamVolume(stream) else -1,
            volMax = if (isActive) am.getStreamMaxVolume(stream) else -1,
            id = d.id,
            name = name,
            kind = kindOf(d.type),
            icon = iconOf(d.type),
            address = try { d.address.orEmpty() } catch (e: Exception) { "" },
            detail = parts.joinToString(" · "),
            active = d.id in active,
            typeName = defaultName(ctx, d.type),
            channels = d.channelCounts.filter { it > 0 }.sorted(),
            rates = rates,
            formats = d.encodings.toList().mapNotNull { encodingName(it) }.distinct(),
        )
    }.sortedWith(compareByDescending<AudioDev> { it.active }.thenBy { it.name.lowercase() })
}

private fun loadVolumes(ctx: Context): List<Volume> {
    val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    return listOf(
        R.string.vol_media to AudioManager.STREAM_MUSIC,
        R.string.vol_ring to AudioManager.STREAM_RING,
        R.string.vol_call to AudioManager.STREAM_VOICE_CALL,
        R.string.vol_alarm to AudioManager.STREAM_ALARM,
        R.string.vol_notif to AudioManager.STREAM_NOTIFICATION,
    ).map { (res, stream) ->
        Volume(res, am.getStreamVolume(stream), am.getStreamMaxVolume(stream))
    }
}

private val PLAYER_PID = Regex("u/pid:\\d+/(\\d+)")
private val PLAYER_DEV = Regex("deviceIds?:\\[?([\\d, ]*)\\]?")

/** Yang sedang memutar suara: (pid, id perangkat atau null). */
private fun parsePlayers(raw: String): List<Pair<Int, Int?>> {
    val out = ArrayList<Pair<Int, Int?>>()
    raw.lineSequence().forEach { l ->
        if (!l.contains("state:started")) return@forEach
        val pid = PLAYER_PID.find(l)?.groupValues?.get(1)?.toIntOrNull() ?: return@forEach
        val dev = PLAYER_DEV.find(l)?.groupValues?.get(1)?.split(',')?.firstOrNull()?.trim()?.toIntOrNull()
        out.add(pid to dev)
    }
    return out
}

/** Tab Audio di Performa: hanya melihat perangkat keluaran suara, volume, dan pemutar yang aktif. */
@Composable
fun AudioScreen(ui: UiState, vm: MonitorViewModel) {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    var devices by remember { mutableStateOf<List<AudioDev>>(emptyList()) }
    var volumes by remember { mutableStateOf<List<Volume>>(emptyList()) }
    var players by remember { mutableStateOf<List<Pair<Int, Int?>>?>(null) }
    var level by remember { mutableStateOf<Float?>(null) }
    var levelDb by remember { mutableStateOf(-100f) }
    var selected by remember { mutableStateOf<AudioDev?>(null) }

    val levelOn = ui.settings.effAudioLevel &&
        ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
    LaunchedEffect(levelOn) {
        if (!levelOn) {
            level = null
            return@LaunchedEffect
        }
        var viz: android.media.audiofx.Visualizer? = null
        try {
            withContext(Dispatchers.Default) {
                val v = android.media.audiofx.Visualizer(0)
                viz = v
                v.captureSize = android.media.audiofx.Visualizer.getCaptureSizeRange()[0]
                v.enabled = true
                val buf = ByteArray(v.captureSize)
                val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                var smooth = 0f
                var volFactor = 1f
                var tickN = 0
                var dbSmooth = -100.0
                while (true) {
                    if (tickN++ % 8 == 0) {
                        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                        volFactor = if (max > 0) am.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max else 1f
                    }
                    val r = v.getWaveForm(buf)
                    if (r == android.media.audiofx.Visualizer.SUCCESS) {
                        var sum = 0.0
                        for (b in buf) {
                            val x = ((b.toInt() and 0xFF) - 128) / 128.0
                            sum += x * x
                        }
                        val rms = Math.sqrt(sum / buf.size)
                        // Skala desibel: kosong di -50 dB, penuh di 0 dB; lalu mengikuti volume media.
                        val db = 20.0 * Math.log10(rms.coerceAtLeast(1e-4))
                        val target = (((db + 50.0) / 50.0).coerceIn(0.0, 1.0).toFloat()) * volFactor
                        smooth = if (target > smooth) target else (smooth - 0.04f).coerceAtLeast(target)
                        level = smooth
                        // Angka dB (dBFS) yang sudah memperhitungkan volume media; diperbarui ~4x per detik agar terbaca
                        val dbAdj = if (rms <= 1.5e-4) -100.0 else db + 20.0 * Math.log10(volFactor.toDouble().coerceAtLeast(0.001))
                        dbSmooth = if (dbSmooth <= -99.0 || dbAdj <= -99.0) dbAdj else dbSmooth * 0.7 + dbAdj * 0.3
                        if (tickN % 4 == 0) levelDb = dbSmooth.toFloat()
                    } else {
                        level = null
                    }
                    delay(70)
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            level = null
        } finally {
            try {
                viz?.enabled = false
                viz?.release()
            } catch (e: Throwable) {
                // abaikan
            }
        }
    }

    DisposableEffect(ctx) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                tick++
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                tick++
            }
        }
        am.registerAudioDeviceCallback(cb, null)
        onDispose { am.unregisterAudioDeviceCallback(cb) }
    }

    LaunchedEffect(tick) {
        devices = withContext(Dispatchers.Default) { loadDevices(ctx) }
    }
    LaunchedEffect(Unit) {
        while (true) {
            volumes = withContext(Dispatchers.Default) { loadVolumes(ctx) }
            devices = withContext(Dispatchers.Default) { loadDevices(ctx) }
            delay(2000)
        }
    }
    val ready = ui.shizuku == ShizukuStatus.READY
    LaunchedEffect(ready) {
        if (!ready) {
            players = null
            return@LaunchedEffect
        }
        while (true) {
            val raw = withContext(Dispatchers.IO) { vm.audioPlayersRaw() }
            players = if (raw == null) null else parsePlayers(raw)
            delay(3000)
        }
    }

    selected?.let { PropertiesDialog(it) { selected = null } }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(stringResource(R.string.audio_devices_title), style = MaterialTheme.typography.titleMedium)
        }
        if (devices.isEmpty()) {
            item { Text(stringResource(R.string.audio_no_devices), style = MaterialTheme.typography.bodyMedium) }
        }
        items(devices.size) { i -> DeviceCard(devices[i], level, levelDb = levelDb) { selected = devices[i] } }

        item {
            Text(
                stringResource(R.string.audio_volume_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    volumes.forEach { v ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                stringResource(v.labelRes),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(0.38f),
                            )
                            SegmentedBar(v.now, v.max, Modifier.weight(0.62f))
                        }
                    }
                }
            }
        }

        val pl = players
        if (ready && pl != null) {
            item {
                Text(
                    stringResource(R.string.audio_playing_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            if (pl.isEmpty()) {
                item {
                    Text(stringResource(R.string.audio_playing_none), style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                items(pl.size) { i ->
                    val (pid, devId) = pl[i]
                    val proc = ui.processes.firstOrNull { it.pid == pid }
                    val who = proc?.displayName ?: "PID $pid"
                    val dev = devices.firstOrNull { it.id == devId }?.name ?: "-"
                    Text("$who  →  $dev", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun DeviceCard(d: AudioDev, level: Float?, levelDb: Float? = null, onClick: () -> Unit = {}) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
            Image(painterResource(d.icon), contentDescription = null, modifier = Modifier.size(48.dp))
            Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        d.name,
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f),
                    )
                    if (d.active) {
                        Text(
                            stringResource(R.string.audio_active_badge),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                if (d.address.isNotEmpty() && d.kind == Kind.BLUETOOTH) {
                    Text(
                        stringResource(R.string.audio_address, d.address),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (d.detail.isNotEmpty()) {
                    Text(d.detail, style = MaterialTheme.typography.bodySmall)
                }
                if (d.active && level != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 3.dp)) {
                        Text(
                            stringResource(R.string.audio_level_label),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(0.22f),
                        )
                        LevelMeter(level, Modifier.weight(if (levelDb != null) 0.54f else 0.78f))
                        if (levelDb != null) {
                            Text(
                                if (levelDb <= -80f) "— dB" else String.format(java.util.Locale.US, "%.0f dB", levelDb),
                                style = MaterialTheme.typography.bodySmall,
                                textAlign = androidx.compose.ui.text.style.TextAlign.End,
                                modifier = Modifier.weight(0.24f),
                            )
                        }
                    }
                }
                if (d.volMax > 0) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 3.dp)) {
                        Text(
                            stringResource(R.string.audio_volume_label),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(0.22f),
                        )
                        SegmentedBar(d.volNow, d.volMax, Modifier.weight(0.78f))
                    }
                }
                Text(
                    stringResource(
                        when (d.kind) {
                            Kind.INTERNAL -> R.string.audio_kind_internal
                            Kind.EXTERNAL -> R.string.audio_kind_external
                            Kind.BLUETOOTH -> R.string.audio_kind_bluetooth
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Bar bersegmen: satu garis per tingkat volume, yang terisi sesuai tingkat sekarang. Tanpa angka. */
@Composable
private fun SegmentedBar(now: Int, max: Int, modifier: Modifier = Modifier) {
    val on = MaterialTheme.colorScheme.primary
    val off = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f)
    Row(modifier.height(16.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        for (i in 1..max.coerceAtLeast(1)) {
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .background(if (i <= now) on else off, RoundedCornerShape(2.dp)),
            )
        }
    }
}

/** Meteran level suara: garis tegak tipis yang menyala dari kiri sesuai kerasnya suara (0..1). */
@Composable
private fun LevelMeter(level: Float, modifier: Modifier = Modifier) {
    val on = MaterialTheme.colorScheme.primary
    val off = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f)
    val n = 24
    Row(modifier.height(18.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        for (i in 0 until n) {
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .background(if ((i + 1).toFloat() / n <= level) on else off, RoundedCornerShape(1.dp)),
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Audio Masukan
// ---------------------------------------------------------------------------------------------

private val INPUT_INTERNAL_TYPES = setOf(14, 15, 16, 17, 18, 21, 25, 28)

private fun inputKind(type: Int) = when {
    type in BT_TYPES -> Kind.BLUETOOTH
    type in INPUT_INTERNAL_TYPES -> Kind.INTERNAL
    else -> Kind.EXTERNAL
}

@DrawableRes
private fun inputIcon(type: Int): Int = when (type) {
    15 -> R.drawable.ic_audio_mic
    3, 22 -> R.drawable.ic_audio_headset
    7, 8, 23, 26, 27, 30 -> R.drawable.ic_audio_mic_bt
    11, 12, 13, 5, 6, 19 -> R.drawable.ic_audio_mic_usb
    else -> R.drawable.ic_audio_unknown
}

private fun inputName(ctx: Context, type: Int): String = ctx.getString(
    when (type) {
        15 -> R.string.audio_name_mic
        3, 22 -> R.string.audio_name_mic_headset
        7, 8, 23, 26, 27, 30 -> R.string.audio_name_mic_bt
        11, 12, 13, 5, 6, 19 -> R.string.audio_name_mic_usb
        else -> R.string.audio_name_unknown
    },
)

private fun loadInputs(ctx: Context): List<AudioDev> {
    val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    return am.getDevices(AudioManager.GET_DEVICES_INPUTS).map { d ->
        // Nama produk perangkat bawaan atau berkabel hanya nama model HP atau kode sistem.
        val name = if (d.type in INPUT_INTERNAL_TYPES || d.type == 3 || d.type == 4) {
            inputName(ctx, d.type)
        } else {
            d.productName?.toString()?.trim().orEmpty().ifEmpty { inputName(ctx, d.type) }
        }
        val parts = ArrayList<String>()
        val ch = d.channelCounts.maxOrNull()
        if (ch != null && ch > 0) parts.add(ctx.getString(R.string.audio_channels, ch))
        val rates = d.sampleRates.filter { it > 0 }.sorted()
        if (rates.isNotEmpty()) {
            val top = rates.last()
            parts.add(if (top % 1000 == 0) "${top / 1000} kHz" else "%.1f kHz".format(top / 1000f))
        }
        val enc = d.encodings.toList().mapNotNull { encodingName(it) }.distinct().take(2)
        if (enc.isNotEmpty()) parts.add(enc.joinToString(" / "))
        AudioDev(
            id = d.id,
            name = name,
            kind = inputKind(d.type),
            icon = inputIcon(d.type),
            address = try { d.address.orEmpty() } catch (e: Exception) { "" },
            detail = parts.joinToString(" · "),
            active = false,
            typeName = inputName(ctx, d.type),
            channels = d.channelCounts.filter { it > 0 }.sorted(),
            rates = rates,
            formats = d.encodings.toList().mapNotNull { encodingName(it) }.distinct(),
        )
    }.sortedBy { it.name.lowercase() }
}

private val REC_PID = Regex("u/pid:\\d+/(\\d+)|\\bpid[:=](\\d+)")

/** Tab Audio Masukan: hanya melihat perangkat masukan, status mikrofon, dan yang sedang merekam. */
@Composable
fun AudioInputScreen(ui: UiState, vm: MonitorViewModel) {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    var devices by remember { mutableStateOf<List<AudioDev>>(emptyList()) }
    var muted by remember { mutableStateOf(false) }
    var recorders by remember { mutableStateOf<List<Int>?>(null) }
    var inLevel by remember { mutableStateOf<Float?>(null) }
    var inDb by remember { mutableStateOf(-100f) }
    var selected by remember { mutableStateOf<AudioDev?>(null) }
    var routedId by remember { mutableIntStateOf(-1) }

    // Mikrofon harus ditutup saat aplikasi tidak terlihat (layar mati / pindah aplikasi).
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    var resumed by remember { mutableStateOf(true) }
    DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) resumed = true
            if (e == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) resumed = false
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val levelOn = resumed && ui.settings.effAudioLevel &&
        ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
    // Membuka mikrofon hanya saat halaman ini tampil dan saklar level suara menyala.
    LaunchedEffect(levelOn) {
        if (!levelOn) {
            inLevel = null
            routedId = -1
            return@LaunchedEffect
        }
        var rec: android.media.AudioRecord? = null
        try {
            withContext(Dispatchers.Default) {
                val rate = 16000
                val minBuf = android.media.AudioRecord.getMinBufferSize(
                    rate, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT,
                )
                @Suppress("MissingPermission")
                val r = android.media.AudioRecord(
                    android.media.MediaRecorder.AudioSource.MIC, rate,
                    android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBuf, 4096),
                )
                rec = r
                if (r.state != android.media.AudioRecord.STATE_INITIALIZED) {
                    inLevel = null
                    return@withContext
                }
                r.startRecording()
                val buf = ShortArray(1024)
                var smooth = 0f
                var n = 0
                var dbS = -100.0
                while (true) {
                    val got = r.read(buf, 0, buf.size)
                    if (got > 0) {
                        var sum = 0.0
                        for (i in 0 until got) {
                            val x = buf[i] / 32768.0
                            sum += x * x
                        }
                        val rms = Math.sqrt(sum / got)
                        // Skala desibel: kosong di -60 dB, penuh di -10 dB (suara bicara jarang mendekati 0 dB).
                        val db = 20.0 * Math.log10(rms.coerceAtLeast(1e-5))
                        val target = ((db + 60.0) / 50.0).coerceIn(0.0, 1.0).toFloat()
                        smooth = if (target > smooth) target else (smooth - 0.05f).coerceAtLeast(target)
                        inLevel = smooth
                        val dbIn = if (rms <= 1e-4) -100.0 else db
                        dbS = if (dbS <= -99.0 || dbIn <= -99.0) dbIn else dbS * 0.7 + dbIn * 0.3
                        if (n % 4 == 0) inDb = dbS.toFloat()
                    } else if (got < 0) {
                        inLevel = null
                        delay(200)
                    }
                    if (n++ % 10 == 0) routedId = r.routedDevice?.id ?: -1
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            inLevel = null
        } finally {
            try {
                rec?.stop()
            } catch (e: Throwable) {
                // abaikan
            }
            try {
                rec?.release()
            } catch (e: Throwable) {
                // abaikan
            }
            inLevel = null
            routedId = -1
        }
    }

    DisposableEffect(ctx) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                tick++
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                tick++
            }
        }
        am.registerAudioDeviceCallback(cb, null)
        onDispose { am.unregisterAudioDeviceCallback(cb) }
    }
    LaunchedEffect(tick) {
        devices = withContext(Dispatchers.Default) { loadInputs(ctx) }
    }
    LaunchedEffect(Unit) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        while (true) {
            muted = am.isMicrophoneMute
            delay(2000)
        }
    }
    val ready = ui.shizuku == ShizukuStatus.READY
    LaunchedEffect(ready) {
        if (!ready) {
            recorders = null
            return@LaunchedEffect
        }
        while (true) {
            val raw = withContext(Dispatchers.IO) { vm.audioRecordersRaw() }
            recorders = if (raw == null) {
                null
            } else {
                raw.lineSequence().mapNotNull { l ->
                    val m = REC_PID.find(l) ?: return@mapNotNull null
                    (m.groupValues[1].ifEmpty { m.groupValues[2] }).toIntOrNull()
                }.distinct().toList()
            }
            delay(3000)
        }
    }

    selected?.let { PropertiesDialog(it) { selected = null } }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(
                stringResource(if (muted) R.string.audio_mic_muted else R.string.audio_mic_on),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        item {
            Text(stringResource(R.string.audio_in_devices_title), style = MaterialTheme.typography.titleMedium)
        }
        if (devices.isEmpty()) {
            item { Text(stringResource(R.string.audio_no_inputs), style = MaterialTheme.typography.bodyMedium) }
        }
        items(devices.size) { i ->
            val d = devices[i]
            if (levelOn && d.id == routedId) {
                DeviceCard(d.copy(active = true), inLevel, levelDb = inDb) { selected = d }
            } else {
                DeviceCard(d, null) { selected = d }
            }
        }

        val rec = recorders
        if (ready && rec != null) {
            item {
                Text(
                    stringResource(R.string.audio_recording_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            if (rec.isEmpty()) {
                item { Text(stringResource(R.string.audio_recording_none), style = MaterialTheme.typography.bodyMedium) }
            } else {
                items(rec.size) { i ->
                    val pid = rec[i]
                    val who = ui.processes.firstOrNull { it.pid == pid }?.displayName ?: "PID $pid"
                    Text(who, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Properti perangkat
// ---------------------------------------------------------------------------------------------

private fun khz(r: Int): String = if (r % 1000 == 0) "${r / 1000} kHz" else "%.1f kHz".format(r / 1000f)

@Composable
private fun PropertiesDialog(d: AudioDev, onClose: () -> Unit) {
    val unknown = stringResource(R.string.prop_unknown)
    val mono = stringResource(R.string.prop_mono)
    val stereo = stringResource(R.string.prop_stereo)
    val channels = if (d.channels.isEmpty()) {
        unknown
    } else {
        d.channels.joinToString(", ") { c ->
            when (c) {
                1 -> mono
                2 -> stereo
                else -> "$c"
            }
        }
    }
    val address = when {
        d.kind != Kind.BLUETOOTH -> stringResource(R.string.prop_not_wireless)
        d.address.isNotEmpty() -> d.address
        else -> unknown
    }
    val rows = listOf(
        R.string.prop_name to d.name,
        R.string.prop_type to d.typeName.ifEmpty { unknown },
        R.string.prop_address to address,
        R.string.prop_channels to channels,
        R.string.prop_rates to (if (d.rates.isEmpty()) unknown else d.rates.joinToString(", ") { khz(it) }),
        R.string.prop_formats to (if (d.formats.isEmpty()) unknown else d.formats.joinToString(", ")),
        R.string.prop_kind to stringResource(if (d.kind == Kind.INTERNAL) R.string.prop_internal else R.string.prop_external),
    )
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.prop_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                rows.forEach { (label, value) ->
                    Column {
                        Text(
                            stringResource(label),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(value, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.prop_close)) } },
    )
}
