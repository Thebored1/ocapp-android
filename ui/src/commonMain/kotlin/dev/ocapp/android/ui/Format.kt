package dev.ocapp.android.ui

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToLong

/** 3.14159.fixed(2) = "3.14": String.format("%.2f") that also works in the browser. */
fun Double.fixed(decimals: Int): String {
    val factor = 10.0.pow(decimals)
    val scaled = (abs(this) * factor).roundToLong()
    val whole = scaled / factor.toLong()
    val frac = (scaled % factor.toLong()).toString().padStart(decimals, '0')
    val sign = if (this < 0 && scaled != 0L) "-" else ""
    return if (decimals == 0) "$sign$whole" else "$sign$whole.$frac"
}

/** "2026-11-25  14:32" in the device's time zone. */
expect fun formatStamp(millis: Long): String

/** Host of a URL without "www.", or null. */
fun hostOf(url: String): String? = runCatching { io.ktor.http.Url(url).host.removePrefix("www.").ifBlank { null } }.getOrNull()
