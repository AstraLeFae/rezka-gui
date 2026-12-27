package io.github.astralefae.rezka.player

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaFormat
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import android.util.Size
import android.view.Choreographer
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import java.util.concurrent.ConcurrentSkipListMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Stands between the decoder and the screen: takes frames from [input], makes them better and draws
 * them, together with new ones between them if asked. Has a thread of its own; [onLoad] and [onFail] are called there.
 * Load is the share of the available time the graphics chip needs, measured now and then. It is above 1
 * only when pictures really come late: a chip with little to do slows down, and then its times say nothing.
 */
@OptIn(UnstableApi::class)
internal class Picture(
    private val context: Context,
    private val onLoad: (Double) -> Unit,
    private val onFail: (Exception) -> Unit,
) : VideoFrameMetadataListener, Choreographer.FrameCallback {
    private class Meta(val timeUs: Long, val size: Size)
    private class Slot(val source: Tex, val shown: Tex, val track: Motion.Track?) { var timeNs = NONE }

    private val thread = HandlerThread("picture", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)
    private val metas = ConcurrentSkipListMap<Long, Meta>() // by the moment the frame is due

    private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private var eglContext = EGL14.EGL_NO_CONTEXT
    private var config: EGLConfig? = null
    private var nowhere: EGLSurface = EGL14.EGL_NO_SURFACE
    private var window: EGLSurface = EGL14.EGL_NO_SURFACE
    private var windowSize = Size(0, 0)
    private var decoded: SurfaceTexture? = null
    private var decodedId = 0
    private var decodedProgram = 0
    private var base: Gl? = null
    private var failed = false

    private var mode = Enhance.Off
    private var smooth = Smooth.Off
    @Volatile var speed = 1f

    /** Frames that came and pictures that were shown, for debug builds. */
    @Volatile var came = 0
        private set
    @Volatile var shown = 0
        private set
    @Volatile var timing = ""
        private set

    // Made for one size of the film and of the window.
    private var gl: Gl? = null
    private var enhancer: Enhancer? = null
    private var motion: Motion? = null
    private var from = Size(0, 0)
    private var slots = emptyList<Slot>()
    private var last = 0 // slot with the newest frame

    private var hold = 0.0 // how much later than planned pictures appear, ns
    private var offset = Double.NaN // clock minus film time, ns
    private var offsetSpeed = 1f
    private var length = 0.0 // of one frame by the clock, ns
    private var filmBefore = NONE
    private var ticking = false
    private var due = 0L
    private var vsync = 1e9 / 60
    private var before = 0L
    private var workMs = 0.0
    private var drawMs = 0.0
    private var reported = 0L
    private var shownBefore = 0

    /** Where the player should send its frames. */
    val input: Surface

    init {
        var made: Surface? = null
        sync { made = run { open(); Surface(decoded) } }
        input = made ?: Surface(SurfaceTexture(false))
    }

    // For the player's thread: tells what the frame that is about to arrive is.
    override fun onVideoFrameAboutToBeRendered(presentationTimeUs: Long, releaseTimeNs: Long, format: Format, mediaFormat: MediaFormat?) {
        metas[releaseTimeNs] = Meta(presentationTimeUs, Size(format.width, format.height))
        while (metas.size > 64) metas.pollFirstEntry()
    }

    fun set(mode: Enhance, smooth: Smooth) = post {
        if (this.mode == mode && this.smooth == smooth) return@post
        this.mode = mode
        this.smooth = smooth
        rebuild()
    }

    /** The surface to draw to, or null when it goes away; returns when it is no longer used. */
    fun output(surface: Surface?, width: Int = 0, height: Int = 0) = sync {
        if (surface != null && window != EGL14.EGL_NO_SURFACE && windowSize == Size(width, height)) return@sync
        EGL14.eglMakeCurrent(display, nowhere, nowhere, eglContext)
        if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, window)
        window = EGL14.EGL_NO_SURFACE
        if (surface == null || !surface.isValid) return@sync
        window = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
        check(window != EGL14.EGL_NO_SURFACE) { "no window: ${EGL14.eglGetError()}" }
        EGL14.eglMakeCurrent(display, window, window, eglContext)
        windowSize = Size(width, height)
        rebuild()
    }

    fun close() {
        input.release()
        sync {
            free()
            base?.close()
            decoded?.release()
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            for (surface in listOf(window, nowhere)) if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
            EGL14.eglDestroyContext(display, eglContext)
            EGL14.eglReleaseThread()
        }
        thread.quitSafely()
    }

    private fun post(action: () -> Unit) = handler.post { guard(action) }

    private fun sync(action: () -> Unit) {
        val done = CountDownLatch(1)
        handler.post { guard(action); done.countDown() }
        done.await(3, TimeUnit.SECONDS)
    }

    private fun guard(action: () -> Unit) {
        try {
            action()
        } catch (e: Exception) {
            Log.w("Picture", "failed", e)
            if (!failed) onFail(e)
            failed = true
        }
    }

    private fun open() {
        EGL14.eglInitialize(display, IntArray(2), 0, IntArray(2), 1)
        val configs = arrayOfNulls<EGLConfig>(1)
        val wanted = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE,
        )
        EGL14.eglChooseConfig(display, wanted, 0, configs, 0, 1, IntArray(1), 0)
        config = checkNotNull(configs[0]) { "OpenGL ES 3 is needed" }
        eglContext = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        nowhere = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, nowhere, nowhere, eglContext)) { "no context: ${EGL14.eglGetError()}" }
        val made = Gl()
        base = made
        decodedProgram = made.program(Shaders.DECODED)
        decodedId = IntArray(1).also { GLES30.glGenTextures(1, it, 0) }[0]
        decoded = SurfaceTexture(decodedId).apply { setOnFrameAvailableListener({ guard(::frame) }, handler) }
    }

    /** Makes everything anew for the present sizes and shows the newest frame that way. */
    private fun rebuild() {
        val old = slots.getOrNull(last)?.takeIf { it.timeNs != NONE }
        val oldGl = gl
        gl = null
        slots = emptyList()
        offset = Double.NaN
        if (from.width > 0 && window != EGL14.EGL_NO_SURFACE) make()
        if (old != null && slots.isNotEmpty() && old.source.size == from) {
            val slot = slots[last]
            base!!.let { it.draw(copyProgram(it), slot.source, from, old.source) }
            slot.timeNs = old.timeNs
            prepare(slot, null)
            show(slot, null, 1f, 0)
        }
        oldGl?.close()
    }

    private var copy = 0
    private fun copyProgram(gl: Gl): Int {
        if (copy == 0) copy = gl.program(Shaders.COPY)
        return copy
    }

    private fun make() {
        val made = Gl()
        gl = made
        val to = fit(from, windowSize)
        enhancer = Enhancer(context, made, mode, from, windowSize)
        motion = if (smooth == Smooth.Off) null else Motion(made, from)
        // While the newest frame is being prepared, the two before it may still be on the screen.
        slots = List(if (motion == null) 1 else 3) {
            val source = made.texture(from)
            Slot(source, if (motion == null || mode == Enhance.Off) source else made.texture(windowSize), motion?.Track())
        }
        last = 0
        Log.i("Picture", "$mode $smooth ${from.width}x${from.height} to ${windowSize.width}x${windowSize.height} (fits $to)")
    }

    private fun free() {
        gl?.close()
        gl = null
        slots = emptyList()
    }

    /** The decoder has a new frame. */
    private fun frame() {
        val texture = decoded ?: return
        texture.updateTexImage()
        if (failed) return
        val planned = texture.timestamp
        val meta = metas.remove(planned)
        metas.headMap(planned).clear()
        val size = meta?.size ?: from
        if (size.width <= 0) return
        came++
        if (size != from) {
            from = size
            free()
            offset = Double.NaN
        }
        if (window == EGL14.EGL_NO_SURFACE) return
        if (slots.isEmpty()) make()
        val timed = came % TIME_EVERY == 0
        if (timed) GLES30.glFinish()
        val start = System.nanoTime()

        val previous = slots[last]
        last = (last + 1) % slots.size
        val slot = slots[last]
        val turn = FloatArray(16).also(texture::getTransformMatrix)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, decodedId)
        base!!.draw(decodedProgram, slot.source, size) { GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(it, "turn"), 1, false, turn, 0) }
        slot.timeNs = (meta?.timeUs ?: 0) * 1000

        if (motion == null) {
            val step = slot.timeNs - filmBefore
            if (step in 1..90_000_000) length = step / speed.toDouble()
            filmBefore = slot.timeNs
            // Pictures appear when the player planned, plus the time this takes if frames don't come early enough.
            show(slot, null, 1f, planned + hold.toLong())
            val late = start - planned + workMs * 1e6 + 4e6
            hold = if (late > hold) late.coerceAtMost(60e6) else hold + (late.coerceAtLeast(0.0) - hold) * 0.01
        } else {
            val step = slot.timeNs - previous.timeNs
            val neighbours = previous.timeNs != NONE && step in 1..90_000_000
            prepare(slot, if (neighbours) previous else null)
            tie(planned, slot.timeNs, if (neighbours) step / speed.toDouble() else 0.0)
            tick()
        }
        if (timed) {
            GLES30.glFinish()
            workMs = (System.nanoTime() - start) / 1e6
            report()
        }
    }

    /** Everything that is done once for a frame when there will be new ones between. */
    private fun prepare(slot: Slot, previous: Slot?) {
        val track = slot.track ?: return
        if (slot.shown !== slot.source) enhancer!!.draw(slot.source, slot.shown)
        track.shrink(slot.source)
        if (previous?.track != null) track.follow(previous.track)
    }

    /** Ties the time of the film to the clock. */
    private fun tie(planned: Long, filmNs: Long, step: Double) {
        val now = planned - filmNs / speed.toDouble()
        if (offset.isNaN() || offsetSpeed != speed || abs(now - offset) > 60e6) {
            offset = now
            offsetSpeed = speed
        } else offset += (now - offset) * 0.08
        if (step <= 0) return
        length = step
        // A moment can be drawn only after the frame that follows it has come.
        val need = System.nanoTime() + workMs * 1e6 + 3e6 - (planned - step)
        hold = if (need > hold) hold + (need.coerceAtMost(90e6) - hold) * 0.3 else hold + (need.coerceAtLeast(0.0) - hold) * 0.01
    }

    private fun tick() {
        if (ticking) return
        ticking = true
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) = guard {
        ticking = false
        if (motion == null || slots.isEmpty() || window == EGL14.EGL_NO_SURFACE || failed) return@guard
        val gap = frameTimeNanos - before
        before = frameTimeNanos
        if (gap in 3_000_000..25_000_000) vsync += (gap - vsync) * 0.05
        val newest = slots[last]
        if (offset.isNaN() || newest.timeNs == NONE) return@guard
        val film = (frameTimeNanos - offset - hold) * speed
        val left = newest.timeNs - film
        // After the newest frame there is nothing to draw until the next one comes.
        if (left > -length * speed) tick()
        if (smooth == Smooth.Sixty) {
            if (frameTimeNanos < due - vsync / 2) return@guard
            due = if (frameTimeNanos - due > 50_000_000) frameTimeNanos + SIXTIETH else due + SIXTIETH
        }
        val timed = shown % (TIME_EVERY * 3) == 0
        if (timed) GLES30.glFinish()
        val start = System.nanoTime()
        var after = newest
        var earlier = slots[(last + 2) % 3]
        if (film < earlier.timeNs && earlier.timeNs < newest.timeNs) {
            after = earlier
            earlier = slots[(last + 1) % 3]
        }
        val step = after.timeNs - earlier.timeNs
        if (earlier.timeNs == NONE || step !in 1..90_000_000) show(after, null, 1f, 0)
        else show(after, earlier, ((film - earlier.timeNs) / step).toFloat().coerceIn(0f, 1f), 0)
        if (timed) {
            GLES30.glFinish()
            drawMs = (System.nanoTime() - start) / 1e6
        }
    }

    /** Draws the moment [t] between [earlier] and [slot], or just [slot]. */
    private fun show(slot: Slot, earlier: Slot?, t: Float, whenNs: Long) {
        if (window == EGL14.EGL_NO_SURFACE) return
        if (motion == null) enhancer!!.draw(slot.source, null)
        else motion!!.draw((earlier ?: slot).shown, (earlier ?: slot).track!!, slot.shown, slot.track!!, if (earlier == null) 1f else t, windowSize)
        if (whenNs > 0) EGLExt.eglPresentationTimeANDROID(display, window, whenNs)
        check(EGL14.eglSwapBuffers(display, window) || EGL14.eglGetError() == EGL14.EGL_BAD_SURFACE) { "can't show the picture" }
        shown++
    }

    private fun report() {
        val interval = if (motion == null) 0.0 else if (smooth == Smooth.Sixty) SIXTIETH / 1e6 else vsync / 1e6
        val frameMs = if (length > 0) length / 1e6 else 41.7 / speed
        val load = workMs / frameMs + if (interval > 0) drawMs / interval else 0.0
        val now = System.nanoTime()
        val rate = (shown - shownBefore) * 1e9 / (now - reported)
        val goal = if (motion == null) 1000 / frameMs else 1000 / interval
        val late = if (motion == null) hold > 50e6 else rate < goal * 0.85
        reported = now
        shownBefore = shown
        timing = "%.1f+%.1fms load=%.2f hold=%.0fms vsync=%.1fms rate=%.0f/%.0f".format(workMs, drawMs, load, hold / 1e6, vsync / 1e6, rate, goal)
        onLoad(if (late) maxOf(load, 1.01) else minOf(load, 1.0))
    }

    private companion object {
        const val NONE = Long.MIN_VALUE
        const val TIME_EVERY = 24
        const val SIXTIETH = 1_000_000_000L / 60
    }
}
