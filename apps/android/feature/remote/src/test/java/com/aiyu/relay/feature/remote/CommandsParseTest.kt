package com.aiyu.relay.feature.remote

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import org.junit.Assert.assertEquals
import org.junit.Test

class CommandsParseTest {
    @Test
    fun keepsWellFormedEntriesOnly() {
        val arr = Json.parseToJsonElement(
            """[{"id":1,"name":" Sleep "},{"id":"x","name":"Bad id"},{"id":2},{"id":3,"name":""},"junk",{"id":4,"name":"${"n".repeat(80)}"}]""",
        ).jsonArray
        val list = CommandsHandler.parse(arr)
        assertEquals(listOf(1L, 4L), list.map { it.id })
        assertEquals("Sleep", list[0].name)
        assertEquals(64, list[1].name.length)
    }

    @Test
    fun missingListIsEmpty() {
        assertEquals(emptyList<RemoteCommand>(), CommandsHandler.parse(null))
    }
}
