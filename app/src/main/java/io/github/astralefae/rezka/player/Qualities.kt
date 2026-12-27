package io.github.astralefae.rezka.player

import android.net.Uri
import android.util.Base64
import androidx.annotation.OptIn
import androidx.media3.common.TrackGroup
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.chunk.MediaChunk
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.upstream.BandwidthMeter
import com.google.common.collect.ImmutableList
import io.github.astralefae.rezka.data.Quality
import io.github.astralefae.rezka.data.resolution

/**
 * All qualities of an episode as one HLS playlist, so they change without a restart. The site does
 * not tell bitrates: these are rough, and each is unique because it also identifies the quality.
 */
class Ladder(all: List<Quality>) {
    private val steps: Map<Int, Quality> = all.filter { it.hls.isNotEmpty() }.reversed()
        .mapIndexed { i, q -> roughBitrate(q.name.resolution()) + i to q }.toMap()

    val isEmpty get() = steps.isEmpty()
    fun bitrate(name: String): Int? = steps.entries.find { it.value.name == name }?.key
    fun name(bitrate: Int): String? = steps[bitrate]?.name

    /** The player asks for the first one before anything else, so it is the one to begin with. */
    fun text(first: String): String = steps.entries.sortedBy { it.value.name != first }.joinToString("\n", "#EXTM3U\n", "\n") { (bitrate, q) -> "#EXT-X-STREAM-INF:BANDWIDTH=$bitrate\n${q.hls}" }

    fun uri(first: String): Uri = Uri.parse("data:application/x-mpegURL;base64," + Base64.encodeToString(text(first).toByteArray(), Base64.NO_WRAP))

    private fun roughBitrate(lines: Int) = when {
        lines >= 2160 -> 20_000_000
        lines >= 1440 -> 11_000_000
        lines >= 1080 -> 5_000_000
        lines >= 720 -> 2_800_000
        lines >= 480 -> 1_400_000
        else -> 800_000
    }
}

/** Follows the connection until a quality is chosen, and then never leaves the chosen one. */
@OptIn(UnstableApi::class)
class QualitySelection(
    group: TrackGroup, tracks: IntArray, type: Int, meter: BandwidthMeter,
    checkpoints: List<AdaptationCheckpoint>, private val wanted: () -> Int?,
) : AdaptiveTrackSelection(
    group, tracks, type, meter,
    DEFAULT_MIN_DURATION_FOR_QUALITY_INCREASE_MS.toLong(), DEFAULT_MAX_DURATION_FOR_QUALITY_DECREASE_MS.toLong(),
    DEFAULT_MIN_DURATION_TO_RETAIN_AFTER_DISCARD_MS.toLong(), DEFAULT_MAX_WIDTH_TO_DISCARD, DEFAULT_MAX_HEIGHT_TO_DISCARD,
    DEFAULT_BANDWIDTH_FRACTION, DEFAULT_BUFFERED_FRACTION_TO_LIVE_EDGE_FOR_QUALITY_INCREASE, checkpoints, Clock.DEFAULT,
) {
    private fun fixed(): Int? = wanted()?.let { bitrate -> (0 until length()).find { getFormat(it).peakBitrate == bitrate } }

    override fun getSelectedIndex(): Int = fixed() ?: super.getSelectedIndex()

    /** After a new choice the pieces loaded in another quality go, except the next few seconds. */
    override fun evaluateQueueSize(playbackPositionUs: Long, queue: List<MediaChunk>): Int {
        val index = fixed() ?: return super.evaluateQueueSize(playbackPositionUs, queue)
        val bitrate = getFormat(index).peakBitrate
        val first = queue.indexOfFirst { it.trackFormat.peakBitrate != bitrate && it.startTimeUs > playbackPositionUs + KEEP_US }
        return if (first < 0) queue.size else first
    }

    class Factory(private val wanted: () -> Int?) : AdaptiveTrackSelection.Factory() {
        override fun createAdaptiveTrackSelection(
            group: TrackGroup, tracks: IntArray, type: Int, bandwidthMeter: BandwidthMeter,
            adaptationCheckpoints: ImmutableList<AdaptationCheckpoint>,
        ) = QualitySelection(group, tracks, type, bandwidthMeter, adaptationCheckpoints, wanted)
    }

    private companion object {
        const val KEEP_US = 4_000_000L
    }
}
