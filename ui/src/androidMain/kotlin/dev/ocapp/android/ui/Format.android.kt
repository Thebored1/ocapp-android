package dev.ocapp.android.ui

actual fun formatStamp(millis: Long): String =
    java.text.SimpleDateFormat("yyyy-MM-dd  HH:mm", java.util.Locale.US).format(java.util.Date(millis))
