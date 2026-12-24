package io.github.astralefae.rezka.player

import android.content.Intent
import android.net.Uri
import androidx.annotation.OptIn
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import io.github.astralefae.rezka.RezkaApp
import io.github.astralefae.rezka.data.EpisodeKey
import io.github.astralefae.rezka.data.Playback
import io.github.astralefae.rezka.data.Progress
import io.github.astralefae.rezka.data.Quality
import io.github.astralefae.rezka.data.USER_AGENT
import io.github.astralefae.rezka.data.order
import io.github.astralefae.rezka.data.pick
import io.github.astralefae.rezka.data.startPosition
import io.github.astralefae.rezka.data.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PlayRequest(
    val url: String, val title: String, val cover: String,
    val voiceIndex: Int, val voiceName: String, val key: EpisodeKey,
) {
    fun put(intent: Intent): Intent = intent
        .putExtra("url", url).putExtra("title", title).putExtra("cover", cover)
        .putExtra("voice", voiceIndex).putExtra("voice_name", voiceName)
        .putExtra("season", key.season).putExtra("episode", key.episode)

    companion object {
        fun from(intent: Intent) = PlayRequest(
            intent.getStringExtra("url").orEmpty(), intent.getStringExtra("title").orEmpty(),
            intent.getStringExtra("cover").orEmpty(), intent.getIntExtra("voice", 0),
            intent.getStringExtra("voice_name").orEmpty(),
            EpisodeKey(intent.getIntExtra("season", 0), intent.getIntExtra("episode", 0)),
        )
    }
}

data class PlayerState(
    val title: String = "",
    val key: EpisodeKey = EpisodeKey.Film,
    val loading: Boolean = true,
    val playing: Boolean = false,
    val error: String? = null,
    val qualities: List<String> = emptyList(),
    val quality: String = "",
    val subtitles: List<String> = emptyList(),
    val subtitle: String? = null,
    val speed: Float = 1f,
    val hasPrevious: Boolean = false,
    val hasNext: Boolean = false,
    val finished: Boolean = false,
)

@OptIn(UnstableApi::class)
class PlayerViewModel(private val app: RezkaApp, private val request: PlayRequest) : ViewModel(), Player.Listener {
    val state = MutableStateFlow(PlayerState(title = request.title, key = request.key))
    val player: ExoPlayer
    private val session: MediaSession

    private var order: List<EpisodeKey> = emptyList()
    private var playback: Playback? = null
    private var quality: Quality? = null
    private var useMp4 = false
    private var refreshed = false
    private var loadJob: Job? = null

    init {
        val http = DefaultHttpDataSource.Factory().setUserAgent(USER_AGENT).setAllowCrossProtocolRedirects(true)
        player = ExoPlayer.Builder(app)
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(app, http)))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        player.addListener(this)
        session = MediaSession.Builder(app, player).build()
        open(request.key)
        viewModelScope.launch {
            while (true) {
                delay(5_000)
                if (player.isPlaying) saveProgress()
            }
        }
    }

    fun next() = neighbour(1)?.let(::open)

    fun previous() = neighbour(-1)?.let(::open)

    private fun neighbour(step: Int): EpisodeKey? {
        val index = order.indexOf(state.value.key)
        return if (index < 0) null else order.getOrNull(index + step)
    }

    private fun open(key: EpisodeKey) {
        saveProgress()
        refreshed = false
        load(key, app.history.find(request.url).startPosition(key))
    }

    fun retry() {
        refreshed = false
        load(state.value.key, player.currentPosition.takeIf { it > 0 } ?: app.history.find(request.url).startPosition(state.value.key))
    }

    private fun load(key: EpisodeKey, startMs: Long) {
        loadJob?.cancel()
        playback = null
        player.stop()
        player.clearMediaItems()
        state.update { it.copy(key = key, loading = true, error = null, finished = false) }
        updateNeighbours()
        loadJob = viewModelScope.launch {
            try {
                val loaded = app.site.playback(request.url, request.voiceIndex, key)
                playback = loaded
                state.update { s ->
                    val names = loaded.subtitles.map { it.name }
                    s.copy(qualities = loaded.qualities.map { it.name }, subtitles = names, subtitle = s.subtitle?.takeIf { it in names })
                }
                start(loaded.qualities.pick(app.settings.quality), startMs)
                if (order.isEmpty() && !key.isFilm) {
                    order = app.site.seasons(request.url, request.voiceIndex).order()
                    updateNeighbours()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Without the episode list playback still works, only prev/next stay hidden.
                if (playback == null) state.update { it.copy(loading = false, error = e.userMessage()) }
            }
        }
    }

    private fun updateNeighbours() =
        state.update { it.copy(hasPrevious = neighbour(-1) != null, hasNext = neighbour(1) != null) }

    private fun start(selected: Quality, startMs: Long, mp4: Boolean = selected.hls.isEmpty()) {
        quality = selected
        useMp4 = mp4
        state.update { it.copy(quality = selected.name, loading = true, error = null) }
        val key = state.value.key
        val item = MediaItem.Builder()
            .setUri(if (mp4) selected.mp4 else selected.hls)
            .setMimeType(if (mp4) MimeTypes.VIDEO_MP4 else MimeTypes.APPLICATION_M3U8)
            .setMediaMetadata(
                MediaMetadata.Builder().setTitle(request.title).setArtist(key.label.ifEmpty { request.voiceName })
                    .setArtworkUri(request.cover.takeIf { it.isNotEmpty() }?.let(Uri::parse)).build(),
            )
            .setSubtitleConfigurations(playback?.subtitles.orEmpty().map {
                MediaItem.SubtitleConfiguration.Builder(Uri.parse(it.url))
                    .setMimeType(if (it.url.endsWith(".srt")) MimeTypes.APPLICATION_SUBRIP else MimeTypes.TEXT_VTT)
                    .setLanguage(it.lang.ifEmpty { null }).setLabel(it.name).build()
            })
            .build()
        player.setMediaItem(item, startMs)
        applySubtitle()
        player.prepare()
        player.play()
    }

    fun setQuality(name: String) {
        val selected = playback?.qualities?.find { it.name == name } ?: return
        app.settings.quality = name
        start(selected, player.currentPosition)
    }

    fun setSubtitle(name: String?) {
        state.update { it.copy(subtitle = name) }
        applySubtitle()
    }

    private fun applySubtitle(tracks: Tracks = player.currentTracks) {
        val wanted = state.value.subtitle
        val params = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, wanted == null)
        if (wanted != null) {
            tracks.groups.find { it.type == C.TRACK_TYPE_TEXT && it.getTrackFormat(0).label == wanted }
                ?.let { params.setOverrideForType(TrackSelectionOverride(it.mediaTrackGroup, 0)) }
        }
        val built = params.build()
        if (built != player.trackSelectionParameters) player.trackSelectionParameters = built
    }

    fun setSpeed(speed: Float) {
        player.setPlaybackSpeed(speed)
        state.update { it.copy(speed = speed) }
    }

    fun saveProgress() {
        val duration = player.duration
        if (playback == null || duration == C.TIME_UNSET || duration <= 0) return
        app.history.save(
            request.url, request.title, request.cover, request.voiceName, state.value.key,
            Progress(player.currentPosition.coerceIn(0, duration), duration),
        )
    }

    override fun onTracksChanged(tracks: Tracks) = applySubtitle(tracks)

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        state.update { it.copy(playing = isPlaying) }
        if (!isPlaying && player.playbackState != Player.STATE_IDLE) saveProgress()
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        when (playbackState) {
            Player.STATE_BUFFERING -> state.update { it.copy(loading = true) }
            Player.STATE_READY -> state.update { it.copy(loading = false, error = null) }
            Player.STATE_ENDED -> {
                saveProgress()
                if (neighbour(1) != null) next() else state.update { it.copy(loading = false, finished = true) }
            }
        }
    }

    /** HLS failed: try MP4. That failed too: the link may have expired, so ask the site once more. */
    override fun onPlayerError(error: PlaybackException) {
        val current = quality ?: return
        val position = player.currentPosition
        when {
            !useMp4 && current.mp4.isNotEmpty() && current.mp4 != current.hls -> start(current, position, mp4 = true)
            !refreshed -> {
                refreshed = true
                load(state.value.key, position)
            }
            else -> state.update { it.copy(loading = false, error = "Видео не воспроизводится (${error.errorCodeName}). Попробуйте другое качество или озвучку.") }
        }
    }

    override fun onCleared() {
        saveProgress()
        session.release()
        player.release()
    }
}
