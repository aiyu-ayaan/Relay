package com.aiyu.relay.feature.screen

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScreenInputTest {
    @Test
    fun parsesAndClampsTapAndDrag() {
        val tap = ScreenInput.parse(
            JsonObject(
                mapOf(
                    "kind" to JsonPrimitive("tap"),
                    "x" to JsonPrimitive(-0.2),
                    "y" to JsonPrimitive(1.5),
                    "ms" to JsonPrimitive(3),
                ),
            ),
        )
        assertEquals(ScreenInput.Tap(0f, 1f, 10L), tap)

        val drag = ScreenInput.parse(
            JsonObject(
                mapOf(
                    "kind" to JsonPrimitive("drag"),
                    "x" to JsonPrimitive(0.1),
                    "y" to JsonPrimitive(0.2),
                    "x2" to JsonPrimitive(0.8),
                    "y2" to JsonPrimitive(0.9),
                    "ms" to JsonPrimitive(9999),
                ),
            ),
        )
        assertEquals(ScreenInput.Drag(0.1f, 0.2f, 0.8f, 0.9f, 2000L), drag)
    }

    @Test
    fun parsesScrollNavTextAndKey() {
        assertNull(
            ScreenInput.parse(
                JsonObject(
                    mapOf(
                        "kind" to JsonPrimitive("scroll"),
                        "x" to JsonPrimitive(0.5),
                        "y" to JsonPrimitive(0.5),
                        "dx" to JsonPrimitive(0.0),
                        "dy" to JsonPrimitive(0.0),
                    ),
                ),
            ),
        )
        assertEquals(
            ScreenInput.Scroll(0.5f, 0.5f, 0.8f, -0.8f),
            ScreenInput.parse(
                JsonObject(
                    mapOf(
                        "kind" to JsonPrimitive("scroll"),
                        "x" to JsonPrimitive(0.5),
                        "y" to JsonPrimitive(0.5),
                        "dx" to JsonPrimitive(2.0),
                        "dy" to JsonPrimitive(-2.0),
                    ),
                ),
            ),
        )

        assertEquals(
            ScreenInput.Nav("back"),
            ScreenInput.parse(JsonObject(mapOf("kind" to JsonPrimitive("nav"), "action" to JsonPrimitive("back")))),
        )
        assertNull(
            ScreenInput.parse(JsonObject(mapOf("kind" to JsonPrimitive("nav"), "action" to JsonPrimitive("power")))),
        )

        assertEquals(
            ScreenInput.Text("hello!"),
            ScreenInput.parse(JsonObject(mapOf("kind" to JsonPrimitive("text"), "text" to JsonPrimitive("hello\u0007!")))),
        )
        assertNull(
            ScreenInput.parse(JsonObject(mapOf("kind" to JsonPrimitive("text"), "text" to JsonPrimitive("\u0000")))),
        )

        assertEquals(
            ScreenInput.Key("backspace"),
            ScreenInput.parse(JsonObject(mapOf("kind" to JsonPrimitive("key"), "key" to JsonPrimitive("backspace")))),
        )
        assertNull(
            ScreenInput.parse(JsonObject(mapOf("kind" to JsonPrimitive("key"), "key" to JsonPrimitive("escape")))),
        )
    }

    @Test
    fun editsTextAndBackspaceAtCursorOrSelection() {
        assertEquals("abXYcd" to 4, RelayControlService.applyTextInsert("abcd", 2, 2, "XY"))
        assertEquals("aXYd" to 3, RelayControlService.applyTextInsert("abcd", 1, 3, "XY"))
        assertEquals("abcdZ" to 5, RelayControlService.applyTextInsert("abcd", -1, -1, "Z"))

        assertEquals("abd" to 2, RelayControlService.applyBackspace("abcd", 3, 3))
        assertEquals("ad" to 1, RelayControlService.applyBackspace("abcd", 1, 3))
        assertEquals("abc" to 3, RelayControlService.applyBackspace("abcd", -1, -1))
        assertNull(RelayControlService.applyBackspace("", 0, 0))
    }
}
