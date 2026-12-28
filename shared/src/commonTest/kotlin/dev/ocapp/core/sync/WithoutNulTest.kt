package dev.ocapp.core.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class WithoutNulTest {
    @Test
    fun nulIsReplacedEverywhereInARow() {
        val row = Json.parseToJsonElement(
            """{"id":"a","parts":"[{\"type\":\"tool_result\",\"text\":\"ELF\u0000\u0000x\"}]","usage":{"k\u0000":["x\u0000",1,null,true]}}"""
        ) as JsonObject
        val clean = withoutNul(row).toString()
        assertFalse(clean.contains("\\u0000"), clean)
        assertFalse(clean.contains('\u0000'), clean)
        assertEquals(withoutNul(row), withoutNul(withoutNul(row)))
    }

    @Test
    fun rowsWithoutNulAreUnchanged() {
        val row = Json.parseToJsonElement("""{"id":"a","n":3,"b":false,"s":"hi"}""") as JsonObject
        assertEquals(row, withoutNul(row))
    }
}
