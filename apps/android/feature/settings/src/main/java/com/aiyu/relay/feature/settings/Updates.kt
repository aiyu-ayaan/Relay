package com.aiyu.relay.feature.settings

import com.aiyu.relay.core.data.UpdateChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** [notes] is the release's description in Markdown; empty when it has none. */
data class AppUpdate(val version: String, val url: String, val notes: String = "")

/** What GitHub said: a newer release if there is one, and the notes of the installed version (null when never released). */
data class UpdateCheck(val update: AppUpdate?, val installedNotes: String?)

/** Order of a channel: alpha < beta < stable. A channel takes its own builds and every steadier one. */
val UpdateChannel.stage: Int
    get() = when (this) {
        UpdateChannel.Alpha -> 0
        UpdateChannel.Beta -> 1
        UpdateChannel.Stable -> 2
    }

/** Finds a newer APK among the GitHub releases (release.yml names them `Relay-<version>.apk`, tags `v<version>`). */
object Updates {
    private const val RELEASES = "https://api.github.com/repos/aiyu-ayaan/Relay/releases?per_page=30"
    private val VERSION = Regex("""^v?(\d+)\.(\d+)\.(\d+)(?:-(alpha|beta)\.(\d+))?$""")

    /** `1.2.3-beta.4` as [major, minor, patch, stage, number]; null for any other shape (a `-dev` build among them). */
    fun versionKey(text: String): List<Int>? {
        val (major, minor, patch, label, number) = VERSION.matchEntire(text.trim())?.destructured ?: return null
        val stage = when (label) { "alpha" -> 0; "beta" -> 1; else -> 2 }
        // A stable release has no pre-release number and still sorts above every one of its pre-releases.
        return listOf(major.toInt(), minor.toInt(), patch.toInt(), stage, number.toIntOrNull() ?: Int.MAX_VALUE)
    }

    private fun newer(a: List<Int>, b: List<Int>): Boolean =
        a.zip(b).firstOrNull { (x, y) -> x != y }?.let { (x, y) -> x > y } ?: false

    /** The channel a build belongs to, the default: whoever installed an alpha wants alphas. */
    fun channelOf(version: String): UpdateChannel =
        UpdateChannel.entries.firstOrNull { it.stage == versionKey(version)?.get(3) } ?: UpdateChannel.Stable

    /** The newest release on [channel] newer than [installed] that carries an APK; desktop-only releases are passed over. */
    fun pick(releasesJson: String, installed: String, channel: UpdateChannel): AppUpdate? {
        val current = versionKey(installed) ?: return null
        var best: Pair<List<Int>, AppUpdate>? = null
        for (release in releases(releasesJson)) {
            val tag = release["tag_name"]?.jsonPrimitive?.contentOrNull ?: continue
            val key = versionKey(tag) ?: continue
            if (key[3] < channel.stage || !newer(key, current) || best?.let { !newer(key, it.first) } == true) continue
            val apk = release["assets"]?.jsonArray
                ?.mapNotNull { it.jsonObject["browser_download_url"]?.jsonPrimitive?.contentOrNull }
                ?.firstOrNull { it.endsWith(".apk") } ?: continue
            best = key to AppUpdate(tag.removePrefix("v"), apk, release["body"]?.jsonPrimitive?.contentOrNull.orEmpty())
        }
        return best?.second
    }

    /** The notes of the release of [version]; a dev build shows those of the release it was built from. */
    fun notesOf(releasesJson: String, version: String): String? {
        val tag = "v" + version.trim().removeSuffix("-dev")
        return releases(releasesJson)
            .firstOrNull { it["tag_name"]?.jsonPrimitive?.contentOrNull == tag }
            ?.get("body")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
    }

    private fun releases(json: String): List<JsonObject> = Json.parseToJsonElement(json).jsonArray.map { it.jsonObject }

    /** Asks GitHub (public API, no key). Throws when it can't be reached. */
    suspend fun check(installed: String, channel: UpdateChannel): UpdateCheck = withContext(Dispatchers.IO) {
        val c = open(RELEASES)
        val releases = try { c.inputStream.use { it.readBytes().decodeToString() } } finally { c.disconnect() }
        UpdateCheck(pick(releases, installed, channel), notesOf(releases, installed))
    }

    /** Downloads [update]'s APK into [directory], replacing any earlier download; [onProgress] hears 0..1. Throws when it fails. */
    suspend fun download(update: AppUpdate, directory: File, onProgress: (Float) -> Unit = {}): File = withContext(Dispatchers.IO) {
        directory.deleteRecursively()
        directory.mkdirs()
        val file = File(directory, "Relay-${update.version}.apk")
        val c = open(update.url)
        try {
            // -1 when the server doesn't say; then nothing is reported and the bar stays at 0.
            val total = c.contentLengthLong
            val buffer = ByteArray(64 * 1024)
            var done = 0L
            c.inputStream.use { input ->
                file.outputStream().use { out ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        done += read
                        if (total > 0) onProgress(done.toFloat() / total)
                    }
                }
            }
        } finally {
            c.disconnect()
        }
        file
    }

    private fun open(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 30_000
        c.setRequestProperty("User-Agent", "Relay") // GitHub rejects requests without one
        c.setRequestProperty("Accept", "application/vnd.github+json")
        if (c.responseCode !in 200..299) {
            c.disconnect()
            throw IOException("GitHub answered ${c.responseCode}")
        }
        return c
    }
}
