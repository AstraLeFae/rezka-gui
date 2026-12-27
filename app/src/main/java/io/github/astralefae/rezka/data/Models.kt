package io.github.astralefae.rezka.data

import org.json.JSONArray
import org.json.JSONObject

data class Title(
    val title: String,
    val url: String,
    val cover: String = "",
    val subtitle: String = "",
    val info: String = "",
)

data class Voice(val index: Int, val name: String, val premium: Boolean = false, val default: Boolean = false)

data class Details(
    val url: String,
    val title: String,
    val originalTitle: String = "",
    val cover: String = "",
    val description: String = "",
    val year: String = "",
    val duration: String = "",
    val age: String = "",
    val genres: List<String> = emptyList(),
    val countries: List<String> = emptyList(),
    val imdb: Double = 0.0,
    val kinopoisk: Double = 0.0,
    val voices: List<Voice> = emptyList(),
)

data class Season(val number: Int, val episodes: List<Int>)

/** Season 0 stands for a film or another single video. */
data class EpisodeKey(val season: Int, val episode: Int) {
    val isFilm get() = season == 0
    val label get() = if (isFilm) "" else "Сезон $season, серия $episode"
    val short get() = if (isFilm) "" else "S$season E$episode"

    companion object {
        val Film = EpisodeKey(0, 0)
    }
}

data class Quality(val name: String, val hls: String, val mp4: String)

data class Subtitle(val name: String, val lang: String, val url: String)

data class Playback(val qualities: List<Quality>, val subtitles: List<Subtitle>)

fun List<Season>.order(): List<EpisodeKey> = flatMap { s -> s.episodes.map { EpisodeKey(s.number, it) } }

/** Exact match first, then the best quality not above the wanted one, then the lowest available. */
fun List<Quality>.pick(wanted: String): Quality {
    firstOrNull { it.name == wanted }?.let { return it }
    val limit = wanted.resolution()
    return firstOrNull { it.name.resolution() <= limit } ?: last()
}

/** What to begin with while the speed of the connection is unknown; the list is best first. */
fun List<Quality>.light(): Quality = firstOrNull { it.name.resolution() <= 480 } ?: last()

internal fun String.resolution(): Int = when {
    startsWith("4K", ignoreCase = true) -> 2160
    startsWith("2K", ignoreCase = true) -> 1440
    else -> takeWhile { it.isDigit() }.toIntOrNull() ?: 0
}

internal inline fun <T> JSONArray.mapObjects(block: (JSONObject) -> T): List<T> =
    (0 until length()).map { block(getJSONObject(it)) }

internal fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }

internal fun parseTitles(raw: String) = JSONArray(raw).mapObjects {
    Title(it.getString("title"), it.getString("url"), it.getString("cover"), it.getString("subtitle"), it.getString("info"))
}

internal fun parseDetails(raw: String) = JSONObject(raw).run {
    Details(
        url = getString("url"),
        title = getString("title"),
        originalTitle = getString("original_title"),
        cover = getString("cover"),
        description = getString("description"),
        year = getString("year"),
        duration = getString("duration"),
        age = getString("age"),
        genres = getJSONArray("genres").strings(),
        countries = getJSONArray("countries").strings(),
        imdb = getDouble("imdb"),
        kinopoisk = getDouble("kinopoisk"),
        voices = getJSONArray("voices").mapObjects {
            Voice(it.getInt("index"), it.getString("name"), it.getBoolean("premium"), it.getBoolean("default"))
        },
    )
}

internal fun parseSeasons(raw: String) = JSONArray(raw).mapObjects { s ->
    val episodes = s.getJSONArray("episodes")
    Season(s.getInt("number"), (0 until episodes.length()).map { episodes.getInt(it) })
}

internal fun parsePlayback(raw: String) = JSONObject(raw).run {
    Playback(
        qualities = getJSONArray("qualities").mapObjects { Quality(it.getString("name"), it.getString("hls"), it.getString("mp4")) },
        subtitles = getJSONArray("subtitles").mapObjects { Subtitle(it.getString("name"), it.getString("lang"), it.getString("url")) },
    )
}
