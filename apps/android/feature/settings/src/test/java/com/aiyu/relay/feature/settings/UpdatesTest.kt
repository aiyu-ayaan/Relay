package com.aiyu.relay.feature.settings

import com.aiyu.relay.core.data.UpdateChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpdatesTest {
    private fun release(tag: String, apk: Boolean = true) =
        """{"tag_name":"$tag","body":"notes $tag","assets":[{"browser_download_url":"https://x/Relay-${tag.removePrefix("v")}${if (apk) ".apk" else "-linux.tar.gz"}"}]}"""

    private val releases = "[" + listOf(
        release("v0.2.0-alpha.1"),
        release("v0.1.1", apk = false),
        release("v0.1.0"),
        release("v0.1.0-beta.2"),
        release("v0.1.0-alpha.3"),
    ).joinToString(",") + "]"

    @Test fun ordersStagesAndNumbers() {
        assertEquals(listOf(0, 1, 0, 0, 3), Updates.versionKey("0.1.0-alpha.3"))
        assertEquals(listOf(0, 1, 0, 2, Int.MAX_VALUE), Updates.versionKey("v0.1.0"))
        assertNull(Updates.versionKey("0.1.0-dev"))
    }

    @Test fun channelOfInstalledBuild() {
        assertEquals(UpdateChannel.Alpha, Updates.channelOf("0.1.0-alpha.3"))
        assertEquals(UpdateChannel.Beta, Updates.channelOf("0.1.0-beta.1"))
        assertEquals(UpdateChannel.Stable, Updates.channelOf("0.1.0"))
    }

    @Test fun stableSkipsPreReleasesAndApklessReleases() {
        assertEquals("0.1.0", Updates.pick(releases, "0.1.0-beta.1", UpdateChannel.Stable)?.version)
        assertNull(Updates.pick(releases, "0.1.0", UpdateChannel.Stable))
    }

    @Test fun alphaTakesNewestOfAnyStage() {
        val update = Updates.pick(releases, "0.1.0-alpha.3", UpdateChannel.Alpha)
        assertEquals("0.2.0-alpha.1", update?.version)
        assertEquals("https://x/Relay-0.2.0-alpha.1.apk", update?.url)
        assertEquals("notes v0.2.0-alpha.1", update?.notes)
    }

    @Test fun devBuildNeverUpdatesButShowsItsNotes() {
        assertNull(Updates.pick(releases, "0.1.0-dev", UpdateChannel.Alpha))
        assertEquals("notes v0.1.0", Updates.notesOf(releases, "0.1.0-dev"))
        assertNull(Updates.notesOf(releases, "9.9.9"))
    }
}
