package com.aiyu.relay.feature.share

/**
 * A file name from a computer, made safe (hard rule 3): last path part only,
 * plain characters, no leading dots, bounded. Mirrors `relay-feature::files::safe_name`.
 * Null when nothing usable is left.
 */
internal fun safeName(name: String): String? {
    val base = name.substringAfterLast('/').substringAfterLast('\\')
    val kept = base.filter { it.isLetterOrDigit() || it in " -_.()" }.take(120)
    val s = kept.trimStart('.', ' ').trimEnd(' ', '.')
    val stem = s.substringBefore('.').uppercase()
    val reserved = stem in setOf("CON", "PRN", "AUX", "NUL") ||
        ((stem.startsWith("COM") || stem.startsWith("LPT")) && stem.length == 4)
    return s.takeIf { it.isNotEmpty() && !reserved }
}

/** Only an `http` or `https` link is sent as a link; anything else goes as text. */
internal fun webUrl(text: String): String? {
    val u = text.trim()
    val ok = (u.startsWith("https://", ignoreCase = true) || u.startsWith("http://", ignoreCase = true)) &&
        u.length <= 8 * 1024 && u.none { it.isWhitespace() || it.isISOControl() }
    return u.takeIf { ok }
}

internal fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

internal fun unhex(s: String): ByteArray? {
    if (s.length != 32) return null
    return ByteArray(16) { i -> s.substring(2 * i, 2 * i + 2).toIntOrNull(16)?.toByte() ?: return null }
}
