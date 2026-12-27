package io.github.astralefae.rezka.player

import android.content.Intent
import android.net.Uri
import android.view.SurfaceHolder
import android.view.SurfaceView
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
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.session.MediaSession
import androidx.media3.ui.PlayerView
import io.github.astralefae.rezka.RezkaApp
import io.github.astralefae.rezka.data.EpisodeKey
import io.github.astralefae.rezka.data.Playback
import io.github.astralefae.rezka.data.Progress
import io.github.astralefae.rezka.data.Quality
import io.github.astralefae.rezka.data.light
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
    /** Chosen by the user; may be [Warm.AUTO]. */
    val quality: String = "",
    /** The one on the screen now. */
    val playingQuality: String = "",
    val subtitles: List<String> = emptyList(),
    val subtitle: String? = null,
    val speed: Float = 1f,
    val enhance: Enhance = Enhance.Off,
    val smooth: Smooth = Smooth.Off,
    /** A short message to show once. */
    val notice: String? = null,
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
    private var ladder = Ladder(emptyList())
    @Volatile private var fixedBitrate: Int? = null // read by the player's thread
    private var refreshed = false
    private var loadJob: Job? = null
    private var view: PlayerView? = null
    private var picture: Picture? = null
    private var improving = false // frames go through [picture]
    private val slowness = Slowness()

    init {
        player = ExoPlayer.Builder(app)
            .setMediaSourceFactory(DefaultMediaSourceFactory(app.warm.source))
            .setTrackSelector(DefaultTrackSelector(app, QualitySelection.Factory { fixedBitrate }))
            // "Auto" begins with a light quality and grows once the speed is known.
            .setBandwidthMeter(DefaultBandwidthMeter.Builder(app).setInitialBitrateEstimate(2_200_000).build())
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        state.update { it.copy(enhance = Enhance.of(app.settings.enhance), smooth = Smooth.of(app.settings.smooth)) }
        player.addListener(this)
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onDownstreamFormatChanged(eventTime: AnalyticsListener.EventTime, mediaLoadData: MediaLoadData) {
                val name = mediaLoadData.trackFormat?.let { ladder.name(it.peakBitrate) } ?: return
                state.update { it.copy(playingQuality = name) }
            }
        })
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
                val loaded = app.warm.playback(request.url, request.voiceIndex, key, fresh = refreshed)
                playback = loaded
                state.update { s ->
                    val names = loaded.subtitles.map { it.name }
                    s.copy(qualities = listOf(Warm.AUTO) + loaded.qualities.map { it.name }, subtitles = names, subtitle = s.subtitle?.takeIf { it in names })
                }
                start(startMs)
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

    private fun start(startMs: Long, wantMp4: Boolean = false) {
        val all = playback?.qualities ?: return
        val auto = app.settings.quality == Warm.AUTO
        val selected = if (auto) all.first() else all.pick(app.settings.quality)
        ladder = Ladder(all)
        val mp4 = wantMp4 || ladder.isEmpty || (!auto && selected.hls.isEmpty())
        quality = selected
        useMp4 = mp4
        fixedBitrate = if (auto) null else ladder.bitrate(selected.name)
        state.update {
            it.copy(quality = if (auto) Warm.AUTO else selected.name, playingQuality = if (mp4) selected.name else "", loading = true, error = null)
        }
        val key = state.value.key
        val item = MediaItem.Builder()
            .setUri(if (mp4) Uri.parse(selected.mp4) else ladder.uri(first = if (auto) all.filter { it.hls.isNotEmpty() }.light().name else selected.name))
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
        val selected = playback?.qualities?.find { it.name == name }
        if (selected == null && name != Warm.AUTO) return
        app.settings.quality = name
        if (useMp4 || selected?.hls?.isEmpty() == true) return start(player.currentPosition)
        // The same stream goes on: only the pieces that follow come in the new quality.
        quality = selected ?: playback?.qualities?.first()
        fixedBitrate = selected?.let { ladder.bitrate(it.name) }
        state.update { it.copy(quality = name) }
    }

    fun setEnhance(mode: Enhance) {
        app.settings.enhance = mode.id
        state.update { it.copy(enhance = mode) }
        showPicture()
    }

    fun setSmooth(mode: Smooth) {
        app.settings.smooth = mode.id
        state.update { it.copy(smooth = mode) }
        showPicture()
    }

    /** Connects the player to the view on the screen; [detach] must follow. */
    fun attach(view: PlayerView) {
        this.view = view
        view.player = player
        (view.videoSurfaceView as SurfaceView).holder.addCallback(surfaceWatch)
        showPicture()
    }

    fun detach(view: PlayerView) {
        (view.videoSurfaceView as SurfaceView).holder.removeCallback(surfaceWatch)
        picture?.output(null)
        view.player = null
        this.view = null
    }

    private val surfaceWatch = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) = Unit
        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            if (improving) picture?.output(holder.surface, width, height)
        }
        override fun surfaceDestroyed(holder: SurfaceHolder) {
            picture?.output(null)
        }
    }

    /** Sends frames straight to the screen, or through [Picture] when there is something to do with them. */
    private fun showPicture() {
        val surface = view?.videoSurfaceView as? SurfaceView ?: return
        val now = state.value
        val wanted = now.enhance != Enhance.Off || now.smooth != Smooth.Off
        slowness.reset()
        if (wanted) {
            val picture = picture ?: Picture(app, ::onLoad, ::onPictureFailed).also { picture = it }
            picture.speed = now.speed
            picture.set(now.enhance, now.smooth)
        }
        if (wanted == improving) return
        improving = wanted
        val picture = picture ?: return
        if (wanted) {
            player.setVideoFrameMetadataListener(picture)
            player.setVideoSurface(picture.input)
            val frame = surface.holder.surfaceFrame
            if (surface.holder.surface.isValid) picture.output(surface.holder.surface, frame.width(), frame.height())
        } else {
            picture.output(null)
            player.clearVideoFrameMetadataListener(picture)
            player.setVideoSurfaceView(surface)
        }
        // The frame on the screen would stay as it was until the film goes on.
        if (!player.playWhenReady && player.playbackState == Player.STATE_READY) player.seekTo(player.currentPosition)
    }

    /** Called on the thread of [Picture]. */
    private fun onLoad(load: Double) {
        viewModelScope.launch {
            if (!improving || !slowness.add(load)) return@launch
            // The most expensive goes first.
            val smooth = state.value.smooth
            when {
                smooth == Smooth.Max -> setSmooth(Smooth.Sixty)
                smooth != Smooth.Off -> setSmooth(Smooth.Off)
                else -> setEnhance(Enhance.Off)
            }
            state.update {
                it.copy(notice = when (smooth) {
                    Smooth.Max -> "Телефон не успевает, оставлено 60 кадров"
                    Smooth.Sixty -> "Телефон не успевает, плавность выключена"
                    Smooth.Off -> "Телефон не успевает, улучшение выключено"
                })
            }
        }
    }

    private fun onPictureFailed(error: Exception) {
        viewModelScope.launch {
            setSmooth(Smooth.Off)
            setEnhance(Enhance.Off)
            picture?.close()
            picture = null
            state.update { it.copy(notice = "Этот телефон не умеет улучшать картинку") }
        }
    }

    /** What the picture improvement is busy with, for debug builds. */
    val pictureReport get() = picture?.let { "came=${it.came} drawn=${it.shown} ${it.timing}" }.orEmpty()

    fun noticeShown() = state.update { it.copy(notice = null) }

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
        picture?.speed = speed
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
            !useMp4 && current.mp4.isNotEmpty() && current.mp4 != current.hls -> start(position, wantMp4 = true)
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
        picture?.close()
    }
}
