package com.fishfy.wtmonitorterminal.data.maps

import kotlin.math.abs
import kotlin.math.sqrt

/** Structural comparison for a completed strict search with no hits. */
internal object MapVisualMatch {
    private const val SIDE = 128
    private const val PATCH = 16
    private const val COLOR_SIDE = 32
    private const val GAP = 0.03
    const val GRAY_BYTES = SIDE * SIDE

    data class Score(val edge: Double, val local: Double, val color: Double, val badBlocks: Int) {
        val similarity get() = 0.55 * edge + 0.45 * local
        val colorFits get() = color <= 10.0 && badBlocks <= 4
    }

    // Preserve the original winner. Only a failed margin test can exclude a runner-up,
    // and then every other color-compatible scene must still be far enough away.
    fun winner(scores: List<Score?>): Int? {
        var first = -1
        var highest = Double.NEGATIVE_INFINITY
        var runner = Double.NEGATIVE_INFINITY
        for ((index, score) in scores.withIndex()) {
            val value = score?.similarity ?: continue
            if (value > highest) {
                runner = highest
                highest = value
                first = index
            } else if (value > runner) runner = value
        }
        val best = scores.getOrNull(first) ?: return null
        if (best.edge < 0.86 || best.local < 0.85 || !best.colorFits) return null
        if (highest - runner >= GAP) return first
        for ((index, score) in scores.withIndex()) {
            if (index != first && score != null && score.colorFits && highest - score.similarity < GAP) return null
        }
        return first
    }

    /** Each output value averages all 12 unsigned channels of a 2 x 2 fine RGB region. */
    fun gray(fine: ByteArray, checkCancelled: () -> Unit): ByteArray {
        val output = ByteArray(GRAY_BYTES)
        val stride = SIDE * 2 * 3
        for (row in 0 until SIDE) {
            checkCancelled()
            for (col in 0 until SIDE) {
                val start = row * 2 * stride + col * 6
                var sum = 0
                for (i in start until start + 6) sum += fine.unsigned(i) + fine.unsigned(i + stride)
                output[row * SIDE + col] = ((sum + 6) / 12).toByte()
            }
        }
        return output
    }

    private fun ByteArray.unsigned(i: Int) = this[i].toInt() and 255

    private fun cosine(dot: Long, aa: Long, bb: Long) =
        if (aa > 0 && bb > 0) dot / sqrt(aa.toDouble() * bb) else 0.0

    fun compare(a: ByteArray, b: ByteArray, rgbA: ByteArray, rgbB: ByteArray,
                checkCancelled: () -> Unit): Score {
        var aa = 0L
        var bb = 0L
        var dot = 0L
        // Signed central differences, excluding the one-pixel border.
        for (row in 1 until SIDE - 1) {
            checkCancelled()
            for (i in row * SIDE + 1 until (row + 1) * SIDE - 1) {
                val ax = a.unsigned(i + 1) - a.unsigned(i - 1)
                val ay = a.unsigned(i + SIDE) - a.unsigned(i - SIDE)
                val bx = b.unsigned(i + 1) - b.unsigned(i - 1)
                val by = b.unsigned(i + SIDE) - b.unsigned(i - SIDE)
                aa += ax * ax + ay * ay
                bb += bx * bx + by * by
                dot += ax * bx + ay * by
            }
        }
        val edge = cosine(dot, aa, bb)
        aa = 0L
        bb = 0L
        dot = 0L
        var absolute = 0
        var bad = 0
        for (by in 0 until SIDE / PATCH) {
            checkCancelled()
            for (bx in 0 until SIDE / PATCH) {
                var sx = 0L
                var sy = 0L
                var xx = 0L
                var yy = 0L
                var xy = 0L
                for (row in by * PATCH until (by + 1) * PATCH) {
                    val start = row * SIDE + bx * PATCH
                    for (i in start until start + PATCH) {
                        val x = a.unsigned(i)
                        val y = b.unsigned(i)
                        sx += x
                        sy += y
                        xx += x * x
                        yy += y * y
                        xy += x * y
                    }
                }
                // Center each patch separately, then combine the energies before normalizing.
                aa += PATCH * PATCH * xx - sx * sx
                bb += PATCH * PATCH * yy - sy * sy
                dot += PATCH * PATCH * xy - sx * sy
                var block = 0
                for (row in by * 4 until (by + 1) * 4) {
                    val start = (row * COLOR_SIDE + bx * 4) * 3
                    for (i in start until start + 12) block += abs(rgbA.unsigned(i) - rgbB.unsigned(i))
                }
                absolute += block
                if (block > 4 * 4 * 3 * 20) bad++
            }
        }
        return Score(edge, cosine(dot, aa, bb), absolute.toDouble() / rgbA.size, bad)
    }
}
