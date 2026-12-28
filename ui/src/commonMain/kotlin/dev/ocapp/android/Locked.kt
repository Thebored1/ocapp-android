package dev.ocapp.android

/** synchronized() on the JVM; the browser has one thread, so it just runs the block. */
expect inline fun <T> locked(lock: Any, block: () -> T): T
