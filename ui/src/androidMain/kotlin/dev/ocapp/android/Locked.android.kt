package dev.ocapp.android

actual inline fun <T> locked(lock: Any, block: () -> T): T = synchronized(lock, block)
