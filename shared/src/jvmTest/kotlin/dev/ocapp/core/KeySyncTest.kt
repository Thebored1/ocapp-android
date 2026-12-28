package dev.ocapp.core

import dev.ocapp.core.sync.KeySync
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class KeySyncTest {
    private val names = listOf("opencode_go", "search_tinyfish", "search_brave")

    @Test
    fun newDeviceRestoresFromAccount() {
        val r = KeySync.merge(local = emptyMap(), remote = mapOf("opencode_go" to "k1", "search_tinyfish" to "t1"), names)
        assertEquals(mapOf("opencode_go" to "k1", "search_tinyfish" to "t1"), r.restore)
        assertNull(r.upload)                                   // account already has exactly this
    }

    @Test
    fun firstDeviceUploadsItsKeys() {
        val r = KeySync.merge(local = mapOf("opencode_go" to "k1"), remote = null, names)
        assertEquals(emptyMap(), r.restore)
        assertEquals(mapOf("opencode_go" to "k1"), r.upload)
    }

    @Test
    fun localChangeWinsAndMissingOnesAreFilled() {
        val r = KeySync.merge(
            local = mapOf("opencode_go" to "new"),
            remote = mapOf("opencode_go" to "old", "search_brave" to "b"),
            names,
        )
        assertEquals(mapOf("search_brave" to "b"), r.restore)
        assertEquals(mapOf("opencode_go" to "new", "search_brave" to "b"), r.upload)
    }

    @Test
    fun ignoresUnknownNamesAndBlankValues() {
        val r = KeySync.merge(local = emptyMap(), remote = mapOf("other" to "x", "search_brave" to " "), names)
        assertEquals(emptyMap(), r.restore)
        assertEquals(emptyMap(), r.upload ?: emptyMap())
    }
}

class KeySyncLwwTest {
    private val names = listOf("opencode_go", "search_brave", "instructions", "settings")
    private fun v(at: Long, vararg kv: Pair<String, String>) = mapOf(*kv) + (KeySync.UPDATED_AT to at.toString())

    @Test
    fun newerAccountReplacesThisDevice_includingRemovals() {
        val p = KeySync.sync(mapOf("opencode_go" to "old", "search_brave" to "b"), 100, v(200, "opencode_go" to "new"), names, now = 300)
        assertEquals(mapOf("opencode_go" to "new"), p.local)
        assertNull(p.upload)
        assertEquals(200, p.updatedAt)
    }

    @Test
    fun newerDeviceIsUploaded() {
        val p = KeySync.sync(mapOf("instructions" to "be brief"), 300, v(200, "instructions" to "old"), names, now = 400)
        assertNull(p.local)
        assertEquals(v(300, "instructions" to "be brief"), p.upload)
    }

    @Test
    fun sameVersionDoesNothing() {
        val p = KeySync.sync(mapOf("opencode_go" to "k"), 200, v(200, "opencode_go" to "k"), names, now = 400)
        assertNull(p.local); assertNull(p.upload)
    }

    @Test
    fun unversionedSetsMergeOnceThenGetAVersion() {
        val p = KeySync.sync(mapOf("opencode_go" to "mine"), 0, mapOf("opencode_go" to "theirs", "search_brave" to "b"), names, now = 500)
        assertEquals(mapOf("opencode_go" to "mine", "search_brave" to "b"), p.local)
        assertEquals(v(500, "opencode_go" to "mine", "search_brave" to "b"), p.upload)
        assertEquals(500, p.updatedAt)
    }

    @Test
    fun settingsRoundTripKeepsHelperOff() {
        val s = dev.ocapp.core.sync.SyncedSettings(defaultModel = "m", helperModel = null, shownModels = setOf("a", "b"), theme = "dark")
        assertEquals(s, dev.ocapp.core.sync.SyncedSettings.decode(s.encode()))
    }
}
