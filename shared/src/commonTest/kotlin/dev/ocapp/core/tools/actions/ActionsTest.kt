package dev.ocapp.core.tools.actions

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ActionGuardTest {
    private fun cmd(vararg a: String) = ActionGuard.checkCommand(a.toList())
    private fun sh(s: String) = ActionGuard.checkCommand(listOf("bash", "-c", s))

    @Test fun allowsOrdinaryWork() {
        assertNull(cmd("ls", "-la"))
        assertNull(cmd("python", "calc.py"))
        assertNull(sh("rm -rf build && mkdir out"))
        assertNull(sh("rm -r ./tmp/cache"))
        assertNull(cmd("rm", "-rf", "node_modules"))
        assertNull(sh("git status | head"))
        assertNull(sh("cat notes.env.md"))
        assertNull(cmd("dd", "if=/dev/zero", "of=blank.img", "bs=1M", "count=1"))
    }

    @Test fun blocksWipes() {
        assertNotNull(cmd("rm", "-rf", "/"))
        assertNotNull(sh("rm -rf /*"))
        assertNotNull(sh("rm -rf ~"))
        assertNotNull(sh("cd x; rm -fr \$HOME"))
        assertNotNull(sh("rm -r -f /sdcard"))
        assertNotNull(sh("rm -rf ."))
        assertNotNull(sh("rm -rf *"))
        assertNotNull(sh("rm --no-preserve-root -rf /"))
        assertNotNull(sh("rm -rf \"/\""))
    }

    @Test fun blocksRootPowerDevicesAndSecrets() {
        assertNotNull(cmd("sudo", "ls"))
        assertNotNull(cmd("/system/bin/su"))
        assertNotNull(sh("ls && reboot"))
        assertNotNull(sh("dd if=x of=/dev/block/sda"))
        assertNotNull(sh("mkfs.ext4 img"))
        assertNotNull(cmd("cat", "~/.ssh/id_ed25519"))
        assertNotNull(sh("cat .env"))
        assertNotNull(sh("cat ~/.ocapp-bridge/token"))
        assertNotNull(ActionGuard.checkPath("/data/data/dev.ocapp.android/shared_prefs/secure.xml"))
        assertNotNull(ActionGuard.checkPath("project/.env"))
        assertNull(ActionGuard.checkPath("project/env.md"))
        assertNull(ActionGuard.checkPath("~/ocapp-work/calc.py"))
    }

    @Test fun redactsSecrets() {
        val r = Redactor { listOf("sk-supersecretvalue123") }
        val out = r.scrub("HOME=/x\nOPENAI_API_KEY=abc123\nkey is sk-supersecretvalue123 ok\nGITHUB_TOKEN: ghp_x")
        assertTrue("abc123" !in out && "sk-supersecretvalue123" !in out && "ghp_x" !in out, out)
        assertTrue("HOME=/x" in out)
    }

    @Test fun displaysCommands() {
        assertEquals("ls | wc -l", BashTool.display(listOf("bash", "-c", "ls | wc -l")))
        assertEquals("echo 'a b'", BashTool.display(listOf("echo", "a b")))
    }
}

class BridgeClientTest {
    private val json = Json

    /** A fake bridge: answers auth, echoes exec as two stdout events and an exit. */
    private fun pair(scope: CoroutineScope): BridgeClient {
        lateinit var client: BridgeClient
        client = BridgeClient(scope) { text ->
            val f = json.parseToJsonElement(text).jsonObject
            val id = f["id"]!!.jsonPrimitive.long
            val op = f["op"]!!.jsonPrimitive.content
            val args = f["args"]!!.jsonObject
            when (op) {
                "auth" -> client.onFrame(buildJsonObject { put("v", 1); put("id", 0); put("ok", args["token"]!!.jsonPrimitive.content == "t") }.toString())
                "exec" -> {
                    val argv = (args["argv"] as JsonArray).map { it.jsonPrimitive.content }
                    client.onFrame("""{"v":1,"id":$id,"event":"stdout","data":"hel"}""")
                    client.onFrame("""{"v":1,"id":$id,"event":"stdout","data":"lo\n"}""")
                    client.onFrame(buildJsonObject {
                        put("v", 1); put("id", id); put("ok", true)
                        put("data", buildJsonObject { put("code", 0); put("stdout", argv.drop(1).joinToString(" ") + "\n") })
                    }.toString())
                }
                "read" -> client.onFrame("""{"v":1,"id":$id,"ok":false,"error":{"code":"not_found","message":"No such file"}}""")
                "cancel" -> {}
            }
            true
        }
        return client
    }

    @Test fun authExecAndErrors() = runTest { kotlinx.coroutines.withContext(Dispatchers.Default) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val c = pair(scope)
            assertFalse(c.isConnected)
            assertTrue(c.onOpen("t"))
            assertTrue(c.isConnected)
            val events = mutableListOf<String>()
            val tool = BashTool(c, Redactor { emptyList() })
            val out = tool.execute(buildJsonObject { put("argv", JsonArray(listOf("echo", "hi", "there").map { JsonPrimitive(it) })) })
            assertFalse(out.isError, out.text)
            assertTrue("hi there" in out.text, out.text)
            assertEquals("Ran: echo hi there", out.summary)
            val r = ReadFileTool(c, Redactor { emptyList() }).execute(buildJsonObject { put("path", "missing.txt") })
            assertTrue(r.isError && "No such file" in r.text)
            val blocked = tool.execute(buildJsonObject { put("argv", JsonArray(listOf("sudo", "x").map { JsonPrimitive(it) })) })
            assertTrue(blocked.isError && blocked.text.startsWith("Blocked"))
            c.onClosed()
            val down = tool.execute(buildJsonObject { put("argv", JsonArray(listOf("ls").map { JsonPrimitive(it) })) })
            assertTrue(down.isError && "isn't running" in down.text)
            assertTrue(events.isEmpty())
        } finally { scope.cancel() }
    } }

    @Test fun badToken() = runTest { kotlinx.coroutines.withContext(Dispatchers.Default) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val c = pair(scope)
            assertFalse(c.onOpen("wrong"))
            assertEquals(BridgeState.BadToken, c.state.value)
        } finally { scope.cancel() }
    } }
}

class HelperEffortTest {
    private fun info(vararg levels: String) = mapOf("m" to dev.ocapp.core.llm.ModelInfo(id = "m", efforts = levels.toList()))
    private fun eff(use: String, vararg levels: String) = dev.ocapp.core.agent.DeepResearchSetup.efforts(info(*levels))("m", use)

    @Test fun helperThinksLeast() {
        assertEquals("none", eff(dev.ocapp.core.agent.DeepResearchSetup.USE_HELPER, "none", "high"))
        assertEquals("minimal", eff(dev.ocapp.core.agent.DeepResearchSetup.USE_HELPER, "minimal", "low", "high"))
        assertEquals("low", eff(dev.ocapp.core.agent.DeepResearchSetup.USE_HELPER, "low", "high", "max"))
        // Memory's level is unchanged.
        assertEquals("high", eff(dev.ocapp.core.agent.DeepResearchSetup.USE_CHECK, "none", "high"))
    }
}

class CitationWordsTest {
    @Test fun splitsWordsInAnyScript() {
        assertEquals(listOf("Drop", "local", "generation", "32k", "überall", "日本語"),
            dev.ocapp.core.agent.VerifyCitationsTool.words("Drop local-generation (32k) überall, 日本語!"))
    }
}
