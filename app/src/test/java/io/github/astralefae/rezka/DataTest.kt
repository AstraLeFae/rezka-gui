package io.github.astralefae.rezka

import io.github.astralefae.rezka.data.EpisodeKey
import io.github.astralefae.rezka.data.HistoryStore
import io.github.astralefae.rezka.data.Progress
import io.github.astralefae.rezka.data.Quality
import io.github.astralefae.rezka.data.Season
import io.github.astralefae.rezka.data.Settings
import io.github.astralefae.rezka.data.light
import io.github.astralefae.rezka.data.pick
import io.github.astralefae.rezka.player.Ladder
import io.github.astralefae.rezka.player.Warm
import io.github.astralefae.rezka.data.resumeTarget
import io.github.astralefae.rezka.data.startPosition
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class DataTest {
    private val seasons = listOf(Season(1, listOf(1, 2)), Season(2, listOf(1)))
    private fun store() = HistoryStore(File.createTempFile("history", ".json").apply { delete() })
    private fun HistoryStore.watch(key: EpisodeKey, ms: Long, host: String = "a.tv", now: Long = 1) =
        save("https://$host/series/1-x.html", "X", "", "Дубляж", key, Progress(ms, 1000), now)

    @Test
    fun resumesUnfinishedEpisodeAndMovesOnAfterFinished() {
        val store = store()
        assertEquals(EpisodeKey(1, 1), resumeTarget(null, seasons))
        store.watch(EpisodeKey(1, 2), 400)
        val url = "https://b.tv/series/1-x.html" // another mirror, same title
        assertEquals(EpisodeKey(1, 2), resumeTarget(store.find(url), seasons))
        assertEquals(400, store.find(url).startPosition(EpisodeKey(1, 2)))
        store.watch(EpisodeKey(1, 2), 990)
        assertEquals(EpisodeKey(2, 1), resumeTarget(store.find(url), seasons))
        assertEquals(0, store.find(url).startPosition(EpisodeKey(1, 2)))
        store.watch(EpisodeKey(2, 1), 990)
        assertEquals(EpisodeKey(2, 1), resumeTarget(store.find(url), seasons))
        assertEquals(EpisodeKey.Film, resumeTarget(null, emptyList()))
    }

    @Test
    fun historyKeepsOneEntryPerTitleAcrossMirrorsAndSurvivesEncoding() {
        val store = store()
        store.watch(EpisodeKey(1, 1), 100)
        store.watch(EpisodeKey(1, 2), 200, host = "b.tv", now = 2)
        val entry = store.entries.value.single()
        assertEquals(2, entry.episodes.size)
        assertEquals(store.entries.value, HistoryStore.decode(HistoryStore.encode(store.entries.value)))
        store.remove(entry.url)
        assertEquals(0, store.entries.value.size)
        store.restore(entry)
        assertEquals(entry, store.entries.value.single())
    }

    @Test
    fun picksClosestQualityNotAboveWanted() {
        val list = listOf("4K", "2K", "1080p Ultra", "1080p", "480p").map { Quality(it, "h", "m") }
        assertEquals("1080p", list.pick("1080p").name)
        assertEquals("480p", list.pick("720p").name)
        assertEquals("480p", list.pick("360p").name)
        assertEquals("1080p", list.drop(3).pick("4K").name)
    }

    @Test
    fun putsAllQualitiesInOnePlaylist() {
        val list = listOf("1080p Ultra", "1080p", "720p", "480p", "360p").map { Quality(it, "https://v/$it.m3u8", "") }
        val ladder = Ladder(list)
        assertEquals(5, ladder.text("480p").lines().count { it.startsWith("#EXT-X-STREAM-INF") })
        assertEquals(5, list.map { ladder.bitrate(it.name) }.toSet().size)
        list.forEach { assertEquals(it.name, ladder.name(ladder.bitrate(it.name)!!)) }
        assertEquals("480p", list.light().name)
        assertEquals("https://v/480p.m3u8", ladder.text("480p").lines()[2])
        assertNull(Ladder(listOf(Quality("480p", "", "https://v/a.mp4"))).bitrate("480p"))
    }

    @Test
    fun findsThePieceToFetchAhead() {
        val playlist = "#EXTM3U\n#EXTINF:6.0,\na.ts\n#EXTINF:6.0,\nb.ts\n#EXTINF:4,\nc.ts\n#EXT-X-ENDLIST"
        assertEquals("a.ts", Warm.segmentAt(playlist, 0.0))
        assertEquals("b.ts", Warm.segmentAt(playlist, 6.0))
        assertEquals("c.ts", Warm.segmentAt(playlist, 13.5))
        assertNull(Warm.segmentAt(playlist, 99.0))
    }

    @Test
    fun normalizesMirrors() {
        assertEquals("https://example.tv", Settings.normalizeMirror(" example.tv/ "))
        assertEquals("https://example.tv", Settings.normalizeMirror("https://example.tv/films/"))
        assertEquals("", Settings.normalizeMirror("  "))
        assertNull(Settings.normalizeMirror("http://example.tv"))
        assertNull(Settings.normalizeMirror("что-то не то"))
    }
}
