package io.github.astralefae.rezka.player

import android.content.Context
import android.opengl.GLES30
import android.util.Size
import kotlin.math.roundToInt

/** Picture improvements that run on the phone's graphics chip. */
enum class Enhance(val id: String, val title: String, val about: String) {
    Off("", "Выключено", "Картинка как есть, батарея расходуется меньше"),
    Sharp("sharp", "Чётче", "Для всего, почти не нагружает телефон"),
    Anime("anime", "Аниме", "Нейросеть, чёткие линии. Нагружает сильнее");

    companion object {
        fun of(id: String) = entries.find { it.id == id } ?: Off
    }
}

/** Pictures drawn between the real ones. */
enum class Smooth(val id: String, val title: String, val about: String) {
    Off("", "Выключена", "Столько кадров, сколько снято: обычно 24"),
    Sixty("60", "60 кадров", "Движение плавнее, батарея расходуется быстрее"),
    Max("max", "Как экран", "До 120 кадров, нагружает сильнее всего");

    companion object {
        fun of(id: String) = entries.find { it.id == id } ?: Off
    }
}

/** The biggest size with the shape of [from] that fits into [screen]. */
internal fun fit(from: Size, screen: Size): Size {
    val scale = minOf(screen.width / from.width.toFloat(), screen.height / from.height.toFloat())
    return Size((from.width * scale).roundToInt().coerceAtLeast(2), (from.height * scale).roundToInt().coerceAtLeast(2))
}

/** A texture that can be drawn to. */
internal class Tex(val id: Int, val buffer: Int, val size: Size)

/** Programs and textures that are made and thrown away together. Everything runs on the thread of the GL context. */
internal class Gl {
    private val programs = mutableListOf<Int>()
    private val textures = mutableListOf<Tex>()
    private val vertexArray = IntArray(1).also { GLES30.glGenVertexArrays(1, it, 0) }[0]

    fun texture(size: Size, half: Boolean = false): Tex {
        val id = IntArray(1).also { GLES30.glGenTextures(1, it, 0) }[0]
        val buffer = IntArray(1).also { GLES30.glGenFramebuffers(1, it, 0) }[0]
        return Tex(id, buffer, size).also {
            textures += it
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)
            GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, if (half) GLES30.GL_RGBA16F else GLES30.GL_RGBA8, size.width, size.height)
            for (name in listOf(GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_TEXTURE_MAG_FILTER)) GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, name, GLES30.GL_LINEAR)
            for (name in listOf(GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_TEXTURE_WRAP_T)) GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, name, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, buffer)
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, id, 0)
            check(GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE) { "can't draw to this kind of texture" }
        }
    }

    fun program(fragment: String): Int {
        val program = GLES30.glCreateProgram()
        programs += program
        for ((kind, source) in listOf(GLES30.GL_VERTEX_SHADER to Shaders.VERTEX, GLES30.GL_FRAGMENT_SHADER to fragment)) {
            val shader = GLES30.glCreateShader(kind)
            GLES30.glShaderSource(shader, source)
            GLES30.glCompileShader(shader)
            val ok = IntArray(1).also { GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, it, 0) }[0] != 0
            val log = if (ok) "" else GLES30.glGetShaderInfoLog(shader)
            GLES30.glAttachShader(program, shader)
            GLES30.glDeleteShader(shader)
            check(ok) { "shader: $log" }
        }
        GLES30.glLinkProgram(program)
        check(IntArray(1).also { GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, it, 0) }[0] != 0) { "program: ${GLES30.glGetProgramInfoLog(program)}" }
        GLES30.glUseProgram(program)
        repeat(8) { GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "t$it"), it) }
        return program
    }

    /** Fills [target], or the window of [window] size, with what [program] makes of [inputs]. */
    fun draw(program: Int, target: Tex?, window: Size, vararg inputs: Tex, set: (Int) -> Unit = {}) {
        val size = target?.size ?: window
        inputs.forEachIndexed { i, tex ->
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + i)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex.id)
        }
        GLES30.glBindVertexArray(vertexArray)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target?.buffer ?: 0)
        GLES30.glViewport(0, 0, size.width, size.height)
        GLES30.glUseProgram(program)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(program, "size"), size.width.toFloat(), size.height.toFloat())
        set(program)
        // The old contents are not needed; saying so spares the chip from loading them.
        val old = if (target == null) GLES30.GL_COLOR else GLES30.GL_COLOR_ATTACHMENT0
        GLES30.glInvalidateFramebuffer(GLES30.GL_FRAMEBUFFER, 1, intArrayOf(old), 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    fun close() {
        programs.forEach(GLES30::glDeleteProgram)
        GLES30.glDeleteTextures(textures.size, textures.map { it.id }.toIntArray(), 0)
        GLES30.glDeleteFramebuffers(textures.size, textures.map { it.buffer }.toIntArray(), 0)
        GLES30.glDeleteVertexArrays(1, intArrayOf(vertexArray), 0)
        programs.clear()
        textures.clear()
    }
}

/** Turns a frame of [from] size into a better one of [to] size. */
internal class Enhancer(context: Context, private val gl: Gl, mode: Enhance, from: Size, private val to: Size) {
    private val steps = mutableListOf<(Tex, Tex?) -> Unit>()

    init {
        when (mode) {
            Enhance.Off -> {
                val copy = gl.program(Shaders.COPY)
                steps += { input, target -> gl.draw(copy, target, to, input) }
            }
            Enhance.Sharp -> {
                val scale = gl.program(Shaders.SCALE)
                val sharpen = gl.program(Shaders.SHARPEN)
                val scaled = gl.texture(to)
                steps += { input, target ->
                    gl.draw(scale, scaled, to, input)
                    gl.draw(sharpen, target, to, scaled)
                }
            }
            Enhance.Anime -> {
                val nets = Shaders.nets(context)
                val restore = net(nets.getValue("restore"), from)
                val add = gl.program(Shaders.ADD)
                val scale = gl.program(Shaders.SCALE)
                val restored = gl.texture(from)
                var best = restored
                steps += { input, _ -> gl.draw(add, restored, to, input, restore(input)) }
                if (from.width * from.height <= PIXELS_TO_DOUBLE && to.width > from.width) {
                    val upscale = net(nets.getValue("upscale"), from)
                    val addDouble = gl.program(Shaders.ADD_DOUBLE)
                    val double = gl.texture(Size(from.width * 2, from.height * 2))
                    steps += { _, _ -> gl.draw(addDouble, double, to, restored, upscale(restored)) }
                    best = double
                }
                steps += { _, target -> gl.draw(scale, target, to, best) }
            }
        }
    }

    fun draw(input: Tex, target: Tex?) = steps.forEach { it(input, target) }

    /** Seven 3x3 layers, then one that looks at all of them. */
    private fun net(layers: List<FloatArray>, size: Size): (Tex) -> Tex {
        val outputs = layers.map { gl.texture(size, half = true) }
        val programs = layers.mapIndexed { i, weights ->
            gl.program(if (i == layers.lastIndex) Shaders.gather(weights, i) else Shaders.layer(weights, signed = i > 0))
        }
        val earlier = outputs.dropLast(1).toTypedArray()
        return { input ->
            for (i in earlier.indices) gl.draw(programs[i], outputs[i], to, if (i == 0) input else outputs[i - 1])
            gl.draw(programs.last(), outputs.last(), to, *earlier)
            outputs.last()
        }
    }

    private companion object {
        const val PIXELS_TO_DOUBLE = 1280 * 736 // a bigger picture already fills the screen
    }
}

/** Finds the movement between neighbouring frames and draws moments between them. */
internal class Motion(private val gl: Gl, private val from: Size) {
    private val halve = gl.program(Shaders.HALVE)
    private val search = gl.program(Shaders.SEARCH)
    private val median = gl.program(Shaders.MEDIAN)
    private val cutter = gl.program(Shaders.CUT)
    private val between = gl.program(Shaders.BETWEEN)
    // Copies of the picture: 1/2, 1/4 ... 1/32. Movement is searched from the smallest up to [finest].
    private val levels = List(5) { half(from, 2 shl it) }
    private val finest = if (from.width > 1000) 1 else 0

    /** The small copies of one frame, and how the frame before it moved into it. */
    inner class Track {
        val small = levels.map { gl.texture(it, half = true) }
        val there = levels.map { gl.texture(half(it, 2), half = true) }
        val back = levels.map { gl.texture(half(it, 2), half = true) }
        val cut = gl.texture(Size(1, 1), half = true)

        fun shrink(source: Tex) = small.forEachIndexed { i, tex -> gl.draw(halve, tex, from, if (i == 0) source else small[i - 1]) }

        fun follow(before: Track) {
            way(before, this, there)
            way(this, before, back)
            gl.draw(cutter, cut, from, before.small[1], small[1], there[finest])
        }
    }

    private val raw = levels.map { gl.texture(half(it, 2), half = true) }

    private fun way(here: Track, target: Track, out: List<Tex>) {
        for (i in levels.lastIndex downTo finest) {
            val first = i == levels.lastIndex
            gl.draw(search, raw[i], from, here.small[i], target.small[i], if (first) here.small[i] else out[i + 1]) {
                GLES30.glUniform1f(GLES30.glGetUniformLocation(it, "scale"), (2 shl i).toFloat())
                GLES30.glUniform1f(GLES30.glGetUniformLocation(it, "first"), if (first) 1f else 0f)
            }
            gl.draw(median, out[i], from, raw[i])
        }
    }

    /** Draws the moment [t] (0..1) between frames [a] and [b] to the window. */
    fun draw(a: Tex, before: Track, b: Tex, track: Track, t: Float, window: Size) =
        gl.draw(between, null, window, a, b, before.small[0], track.small[0], track.there[finest], track.back[finest], track.cut) {
            GLES30.glUniform1f(GLES30.glGetUniformLocation(it, "moment"), t)
            GLES30.glUniform2f(GLES30.glGetUniformLocation(it, "full"), from.width.toFloat(), from.height.toFloat())
        }

    private fun half(size: Size, by: Int) = Size((size.width + by - 1) / by, (size.height + by - 1) / by)
}
