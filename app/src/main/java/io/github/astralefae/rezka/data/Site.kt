package io.github.astralefae.rezka.data

import io.github.astralefae.rezka.core.Client
import io.github.astralefae.rezka.core.Core
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

const val USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

/** Talks to the site through the Go core. Connects on first use and after the mirror changes. */
class Site(private val settings: Settings) {
    private val client: Client by lazy { Core.newClient() }
    private val connecting = Mutex()

    /** Base URL of the mirror in use; also the Referer for covers. */
    @Volatile
    var base: String? = null
        private set

    fun disconnect() {
        base = null
    }

    /** Finds a working mirror unless one is already in use. */
    suspend fun connect(): String = withContext(Dispatchers.IO) {
        base ?: connecting.withLock {
            base ?: client.apply { setDirect(settings.direct) }.connect(settings.mirrorCandidates().joinToString("\n")).also {
                settings.lastMirror = it
                base = it
            }
        }
    }

    private suspend fun <T> call(block: Client.() -> T): T = withContext(Dispatchers.IO) {
        val used = connect()
        try {
            client.block()
        } catch (e: Exception) {
            // The mirror may have become unreachable (VPN toggled, network changed): probe again next time.
            if (e.isConnectionProblem() && base == used) disconnect()
            throw e
        }
    }

    suspend fun browse(genre: String, filter: String): List<Title> =
        parseTitles(call { browse(genre, filter, PAGE) })

    suspend fun search(query: String): List<Title> = parseTitles(call { search(query, PAGE) })

    suspend fun details(url: String): Details = parseDetails(call { details(url) })

    suspend fun seasons(url: String, voice: Int): List<Season> = parseSeasons(call { episodes(url, voice.toLong()) })

    suspend fun playback(url: String, voice: Int, key: EpisodeKey): Playback =
        parsePlayback(call { stream(url, voice.toLong(), key.season.toLong(), key.episode.toLong()) })

    private companion object {
        const val PAGE = 36L // one page of the site
    }
}

private val CONNECTION_PROBLEMS =
    listOf("status code error", "anti-bot", "Client.Timeout", "deadline exceeded", "no such host", "dial tcp", "connection reset", "EOF", "tls:")

private fun Throwable.isConnectionProblem() = CONNECTION_PROBLEMS.any { it in message.orEmpty() }

fun Throwable.userMessage(): String {
    val text = message.orEmpty()
    val code = Regex("status code error: (\\d+)").find(text)?.groupValues?.get(1)
    return when {
        code != null -> "Сайт отклонил запрос (код $code). Попробуйте другое зеркало или VPN."
        "anti-bot" in text -> "Зеркало требует проверку браузера. Укажите другое в настройках."
        "no working mirrors" in text -> "Ни одно зеркало не отвечает. Проверьте интернет, VPN или адрес зеркала."
        "Client.Timeout" in text || "deadline exceeded" in text -> "Сайт отвечает слишком долго."
        "no such host" in text || "dial tcp" in text -> "Нет соединения с сайтом."
        text.isBlank() -> "Неизвестная ошибка"
        else -> text
    }
}
