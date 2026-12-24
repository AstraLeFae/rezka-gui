package io.github.astralefae.rezka.data

import android.util.AtomicFile
import java.io.File
import java.net.URI
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

data class Progress(val positionMs: Long, val durationMs: Long) {
    val fraction get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val finished get() = fraction >= 0.95f
}

data class HistoryEntry(
    val url: String,
    val title: String,
    val cover: String,
    val voice: String,
    val last: EpisodeKey,
    val updatedAt: Long,
    val episodes: Map<EpisodeKey, Progress>,
) {
    val lastProgress get() = episodes[last] ?: Progress(0, 0)
}

/** Mirrors differ only in host, so a title is identified by its path. */
fun titleId(url: String): String = runCatching { URI(url).path }.getOrNull()?.takeIf { it.isNotEmpty() } ?: url

/** What the "watch" button should open: the unfinished episode, or the one after a finished episode. */
fun resumeTarget(entry: HistoryEntry?, seasons: List<Season>): EpisodeKey {
    val order = seasons.order()
    if (order.isEmpty()) return EpisodeKey.Film
    val index = order.indexOf(entry?.last)
    if (entry == null || index < 0) return order.first()
    return if (entry.lastProgress.finished) order.getOrElse(index + 1) { order[index] } else order[index]
}

/** Position to start from; finished videos start over. */
fun HistoryEntry?.startPosition(key: EpisodeKey): Long =
    this?.episodes?.get(key)?.takeUnless { it.finished }?.positionMs ?: 0

class HistoryStore(file: File) {
    private val file = AtomicFile(file)
    private val writer = Executors.newSingleThreadExecutor()
    private val state = MutableStateFlow(load())

    /** Newest first. */
    val entries: StateFlow<List<HistoryEntry>> = state

    fun find(url: String): HistoryEntry? = titleId(url).let { id -> state.value.find { titleId(it.url) == id } }

    fun save(
        url: String, title: String, cover: String, voice: String,
        key: EpisodeKey, progress: Progress, now: Long = System.currentTimeMillis(),
    ) {
        state.update { list ->
            val id = titleId(url)
            val old = list.find { titleId(it.url) == id }
            val entry = HistoryEntry(url, title, cover, voice, key, now, old?.episodes.orEmpty() + (key to progress))
            listOf(entry) + list.filterNot { titleId(it.url) == id }
        }
        persist()
    }

    fun remove(url: String) {
        state.update { list -> list.filterNot { titleId(it.url) == titleId(url) } }
        persist()
    }

    fun restore(entry: HistoryEntry) {
        state.update { list -> (list.filterNot { titleId(it.url) == titleId(entry.url) } + entry).sortedByDescending { it.updatedAt } }
        persist()
    }

    private fun persist() {
        writer.execute {
            val out = file.startWrite()
            try {
                out.write(encode(state.value).toByteArray())
                file.finishWrite(out)
            } catch (e: Exception) {
                file.failWrite(out)
            }
        }
    }

    private fun load(): List<HistoryEntry> = runCatching { decode(String(file.readFully())) }.getOrDefault(emptyList())

    companion object {
        fun encode(entries: List<HistoryEntry>): String = JSONArray(entries.map { e ->
            JSONObject()
                .put("url", e.url).put("title", e.title).put("cover", e.cover).put("voice", e.voice)
                .put("season", e.last.season).put("episode", e.last.episode).put("updated_at", e.updatedAt)
                .put("episodes", JSONArray(e.episodes.map { (key, p) ->
                    JSONObject().put("season", key.season).put("episode", key.episode)
                        .put("position", p.positionMs).put("duration", p.durationMs)
                }))
        }).toString()

        fun decode(raw: String): List<HistoryEntry> = JSONArray(raw).mapObjects { e ->
            HistoryEntry(
                url = e.getString("url"),
                title = e.getString("title"),
                cover = e.getString("cover"),
                voice = e.getString("voice"),
                last = EpisodeKey(e.getInt("season"), e.getInt("episode")),
                updatedAt = e.getLong("updated_at"),
                episodes = e.getJSONArray("episodes").mapObjects {
                    EpisodeKey(it.getInt("season"), it.getInt("episode")) to
                        Progress(it.getLong("position"), it.getLong("duration"))
                }.toMap(),
            )
        }
    }
}
