package io.github.astralefae.rezka.player

/** Decides that the phone can't keep up with a picture improvement. */
internal class Slowness {
    private val loads = ArrayDeque<Double>()

    fun reset() = loads.clear()

    /** [load] is what [Picture] reports: above 1 when pictures come late. */
    fun add(load: Double): Boolean {
        loads += load
        if (loads.size > SAMPLES) loads.removeFirst()
        // One slow moment, such as a seek, means nothing.
        return loads.size == SAMPLES && loads.sorted()[SAMPLES / 2] > 1
    }

    private companion object {
        const val SAMPLES = 7
    }
}
