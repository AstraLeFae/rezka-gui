package io.github.astralefae.rezka.data

import android.content.Context
import androidx.core.content.edit
import java.net.URI

class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var customMirror: String
        get() = prefs.getString("mirror", "").orEmpty()
        set(value) = prefs.edit { putString("mirror", value) }

    var lastMirror: String
        get() = prefs.getString("last_mirror", "").orEmpty()
        set(value) = prefs.edit { putString("last_mirror", value) }

    /** Go past a provider that blocks the site by its name; see core/direct.go. */
    var direct: Boolean
        get() = prefs.getBoolean("direct", true)
        set(value) = prefs.edit { putBoolean("direct", value) }

    /** A quality name or [io.github.astralefae.rezka.player.Warm.AUTO]. */
    var quality: String
        get() = prefs.getString("quality", null) ?: "Авто"
        set(value) = prefs.edit { putString("quality", value) }

    /** An id of [io.github.astralefae.rezka.player.Enhance]. */
    var enhance: String
        get() = prefs.getString("enhance", "").orEmpty()
        set(value) = prefs.edit { putString("enhance", value) }

    /** An id of [io.github.astralefae.rezka.player.Smooth]. */
    var smooth: String
        get() = prefs.getString("smooth", "").orEmpty()
        set(value) = prefs.edit { putString("smooth", value) }

    /** The user's mirror, then the one that worked last time, then the built-in list. */
    fun mirrorCandidates(): List<String> =
        (listOf(customMirror, lastMirror) + DEFAULT_MIRRORS).map { it.trimEnd('/') }.filter { it.isNotBlank() }.distinct()

    companion object {
        val DEFAULT_MIRRORS =
            listOf("https://hdrezka-home.tv", "https://hdrezka.ag", "https://rezka.ag", "https://hdrzk.org")

        /** Returns a cleaned HTTPS address, "" for an empty input, or null if it is not a valid address. */
        fun normalizeMirror(input: String): String? {
            val text = input.trim().trimEnd('/')
            if (text.isEmpty()) return ""
            val uri = runCatching { URI(if ("://" in text) text else "https://$text") }.getOrNull() ?: return null
            if (uri.scheme != "https" || uri.host.isNullOrEmpty() || '.' !in uri.host) return null
            return "https://${uri.authority}"
        }
    }
}
