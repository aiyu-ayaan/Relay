package com.aiyu.relay.feature.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class PermissionsSummaryTest {
    private fun format(missing: List<String>) = formatMissingPermissionsSummary(
        missingTitles = missing,
        allAllowed = "All permissions allowed",
        oneMissing = { a -> "Missing: $a" },
        twoMissing = { a, b -> "Missing: $a, $b" },
        manyMissing = { a, b, rest -> "Missing: $a, $b and $rest more" },
    )

    @Test fun allAllowed() {
        assertEquals("All permissions allowed", format(emptyList()))
    }

    @Test fun singleMissing() {
        assertEquals("Missing: Control your phone from computer", format(listOf("Control your phone from computer")))
    }

    @Test fun twoMissing() {
        assertEquals("Missing: Notifications, Camera", format(listOf("Notifications", "Camera")))
    }

    @Test fun threeOrMoreMissing() {
        assertEquals("Missing: Notifications, Photos and 1 more", format(listOf("Notifications", "Photos", "Camera")))
        assertEquals("Missing: A, B and 3 more", format(listOf("A", "B", "C", "D", "E")))
    }
}
