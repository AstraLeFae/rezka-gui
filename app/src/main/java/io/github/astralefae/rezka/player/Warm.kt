package io.github.astralefae.rezka.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import io.github.astralefae.rezka.data.EpisodeKey
import io.github.astralefae.rezka.data.Playback
import io.github.astralefae.rezka.data.Site
import io.github.astralefae.rezka.data.USER_AGENT
import io.github.astralefae.rezka.data.light
import io.github.astralefae.rezka.data.pick
import io.github.astralefae.rezka.data.Settings
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Fetches the start of the episode a title page offers, so that it begins almost at once. */
@OptIn(UnstableApi::class)
class Warm(context: Context, private val site: Site, private val settings: Settings) {
    private data class Key(val url: String, val voice: Int, val episode: EpisodeKey)

    private val cache by lazy {
        SimpleCache(File(context.cacheDir, "start"), LeastRecentlyUsedCacheEvictor(64L shl 20), StandaloneDatabaseProvider(context))
    }
    private val network = DefaultDataSource.Factory(
        context, DefaultHttpDataSource.Factory().setUserAgent(USER_AGENT).setAllowCrossProtocolRedirects(true),
    )
    private val writing by lazy { CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(network) }

    /** For the player: takes what is ready, but does not write the whole film to the storage. */
    val source: DataSource.Factory by lazy {
        CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(network)
            .setCacheWriteDataSinkFactory(null).setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    private val lock = Mutex()
    private var known: Triple<Key, Long, Playback>? = null

    /** Links to an episode; the ones fetched ahead are good for ten minutes. */
    suspend fun playback(url: String, voice: Int, episode: EpisodeKey, fresh: Boolean = false): Playback = lock.withLock {
        val key = Key(url, voice, episode)
        known?.takeIf { !fresh && it.first == key && System.currentTimeMillis() - it.second < 600_000 }?.third
            ?: site.playback(url, voice, episode).also { known = Triple(key, System.currentTimeMillis(), it) }
    }

    suspend fun prepare(url: String, voice: Int, episode: EpisodeKey, startMs: Long) = withContext(Dispatchers.IO) {
        try {
            val all = playback(url, voice, episode).qualities.filter { it.hls.isNotEmpty() }
            if (all.isEmpty()) return@withContext
            val chosen = if (settings.quality == AUTO) all.light() else all.pick(settings.quality)
            save(chosen.hls)
            val list = DataSourceInputStream(source.createDataSource(), DataSpec(Uri.parse(chosen.hls))).use { it.readBytes().decodeToString() }
            segmentAt(list, startMs / 1000.0)?.let { save(Uri.parse(chosen.hls).resolve(it)) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Only a head start: the player asks for everything itself.
        }
    }

    private suspend fun save(link: String) {
        val writer = CacheWriter(writing.createDataSource(), DataSpec(Uri.parse(link)), null, null)
        runInterruptible { writer.cache() }
    }

    private fun Uri.resolve(link: String) = java.net.URI(toString()).resolve(link).toString()

    companion object {
        const val AUTO = "Авто"

        /** The piece of an HLS playlist that contains the given second. */
        fun segmentAt(playlist: String, second: Double): String? {
            var left = second
            var inside = false
            for (line in playlist.lineSequence().map { it.trim() }) {
                if (line.startsWith("#EXTINF:")) {
                    left -= line.drop(8).substringBefore(',').toDoubleOrNull() ?: 0.0
                    inside = left < 0
                } else if (inside && line.isNotEmpty() && !line.startsWith("#")) return line
            }
            return null
        }
    }
}
