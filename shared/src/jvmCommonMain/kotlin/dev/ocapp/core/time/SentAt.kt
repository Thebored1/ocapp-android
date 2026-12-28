package dev.ocapp.core.time

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

private val FORMAT = DateTimeFormatter.ofPattern("EEE d MMM yyyy, HH:mm z (O)", Locale.ENGLISH)

/** "Wed 25 Nov 2026, 14:32 IST (GMT+5:30)": the stamp put on each question. */
fun sentAtNow(now: ZonedDateTime = ZonedDateTime.now()): String = FORMAT.format(now)
