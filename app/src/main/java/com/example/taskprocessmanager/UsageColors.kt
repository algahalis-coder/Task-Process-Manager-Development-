package com.example.taskprocessmanager

import androidx.compose.ui.graphics.Color
import kotlin.math.roundToInt

/** Warna latar label angka (hanya latar label, bukan seluruh baris). */
data class Pill(val bg: Color, val fg: Color)

private val BLUE = Pill(Color(0xFF90CAF9), Color(0xFF0D1B2A))
private val DARK_BLUE = Pill(Color(0xFF1565C0), Color.White)
private val YELLOW = Pill(Color(0xFFFFEB3B), Color(0xFF212121))
private val RED = Pill(Color(0xFFE53935), Color.White)
private val DARK_RED = Pill(Color(0xFF7F0000), Color.White)

/**
 * CPU (persen dari satu core): Biru mulai 1%, Biru Tua 26%, Kuning 50%, Merah 61%, Merah Tua 90%.
 * Di bawah 1% tanpa warna. Nilai dibulatkan ke satu desimal supaya cocok dengan angka yang tampil.
 */
fun cpuPill(percent: Float): Pill? {
    val v = (percent * 10f).roundToInt() / 10f
    return when {
        v >= 90f -> DARK_RED
        v >= 61f -> RED
        v >= 50f -> YELLOW
        v >= 26f -> DARK_BLUE
        v >= 1f -> BLUE
        else -> null
    }
}

/**
 * RAM: Biru mulai 50 MB, Biru Tua 201 MB, Kuning 500 MB, Merah 810 MB, Merah Tua 1 GB.
 * Di bawah 50 MB tanpa warna.
 */
fun ramPill(rssKb: Long): Pill? {
    val mb = rssKb / 1024.0
    return when {
        mb >= 1024.0 -> DARK_RED
        mb >= 810.0 -> RED
        mb >= 500.0 -> YELLOW
        mb >= 201.0 -> DARK_BLUE
        mb >= 50.0 -> BLUE
        else -> null
    }
}

/** Warna kecepatan disk atau jaringan (byte per detik); null = tidak diwarnai. */
fun ioPill(bps: Long): Pill? {
    val mb = bps / (1024.0 * 1024.0)
    return when {
        bps < 0L -> null
        mb >= 50.0 -> DARK_RED
        mb >= 10.0 -> RED
        mb >= 1.0 -> YELLOW
        bps >= 100L * 1024L -> DARK_BLUE
        bps >= 10L * 1024L -> BLUE
        else -> null
    }
}

fun ioText(bps: Long): String = if (bps < 0L) "-" else formatSpeed(bps)
