package com.fishfy.wtmonitorterminal

import com.fishfy.wtmonitorterminal.data.maps.MapVisualMatch
import com.fishfy.wtmonitorterminal.data.maps.MapVisualMatch.Score
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class MapVisualMatchTest {
    private fun winner(vararg scores: Score) = MapVisualMatch.winner(scores.toList())

    @Test fun grayUsesAllTwelveUnsignedChannelsAndRoundsAtHalf() {
        val bytes = ByteArray(256 * 256 * 3)
        for (i in 0 until 6) {
            bytes[i] = 255.toByte()
            bytes[768 + i] = 128.toByte()
        }
        bytes[6] = 5
        bytes[12] = 6
        bytes[bytes.lastIndex] = 255.toByte()
        val gray = MapVisualMatch.gray(bytes) {}
        assertEquals(128 * 128, gray.size)
        assertEquals(192, gray[0].toInt() and 255)
        assertEquals(0, gray[1].toInt())
        assertEquals(1, gray[2].toInt())
        assertEquals(21, gray.last().toInt())
    }

    @Test fun edgesAndLocalStructureHandleZeroEnergyInversionAndLargeProducts() {
        val rgb = ByteArray(32 * 32 * 3)
        val flat = ByteArray(128 * 128)
        val pattern = ByteArray(flat.size) { if ((it / 2 + it / 256) % 2 == 0) 0 else -1 }
        val inverse = ByteArray(flat.size) { pattern[it].toInt().inv().toByte() }
        fun compare(a: ByteArray, b: ByteArray) = MapVisualMatch.compare(a, b, rgb, rgb) {}
        assertEquals(Score(0.0, 0.0, 0.0, 0), compare(pattern, flat))
        assertEquals(Score(1.0, 1.0, 0.0, 0), compare(pattern, pattern))
        assertEquals(Score(-1.0, -1.0, 0.0, 0), compare(pattern, inverse))
        val patches = ByteArray(flat.size) { if (it % 128 / 16 % 2 == 0) 20 else 120 }
        val s = compare(patches, patches)
        assertEquals(1.0, s.edge, 0.0)
        assertEquals(0.0, s.local, 0.0)
    }

    @Test fun colorBlocksCountOnlyDifferencesAboveTwenty() {
        val rgb = ByteArray(32 * 32 * 3)
        val color = ByteArray(rgb.size) { 20 }
        val gray = ByteArray(128 * 128)
        for (n in 0..5) {
            val s = MapVisualMatch.compare(gray, gray, rgb, color) {}
            assertEquals(n, s.badBlocks)
            assertEquals(20.0 + n.toDouble() / rgb.size, s.color, 1e-12)
            color[n * 12] = 21
        }
    }

    @Test fun gatesAreInclusiveAndARejectedWinnerCannotPromoteAnotherScene() {
        val boundary = Score(.86, .85, 10.0, 4)
        assertNull(winner())
        assertNull(MapVisualMatch.winner(listOf(null, null)))
        assertEquals(1, MapVisualMatch.winner(listOf(null, boundary, null)))
        assertEquals(0, winner(boundary))
        for (s in listOf(boundary.copy(edge = .859999), boundary.copy(local = .849999),
            boundary.copy(color = 10.000001), boundary.copy(badBlocks = 5))) assertNull(winner(s))
        assertNull(winner(Score(1.0, 1.0, 50.0, 64), boundary))
        assertNull(winner(Score(1.0, .849, 0.0, 0), boundary))
        assertNull(winner(Score(.859, 1.0, 0.0, 0), boundary))
    }

    @Test fun onlyMarginFailuresMayIgnoreBadColorsAndMustIncludeThirdPlace() {
        val first = Score(1.0, 1.0, 1.0, 0)
        val farColor = Score(.999, .999, 52.57, 64)
        val near = Score(.98, .98, 10.0, 4)
        assertNull(winner(first, first))
        assertEquals(0, winner(first, farColor))
        assertNull(winner(first, farColor, near))
        assertNull(winner(near, first, farColor))
        assertEquals(1, winner(farColor, first, near.copy(badBlocks = 5)))
        assertEquals(0, winner(first, farColor, Score(.97, .97, 0.0, 0)))
        assertNull(winner(first, Score(.970001, .970001, 0.0, 0)))
        // An alternative with weak edges can still defeat the margin if its color fits.
        assertNull(winner(Score(.9, .9, 0.0, 0), Score(.85, .94, 0.0, 0)))
    }

    @Test fun marginMatchesFullStableSortAcrossCandidateOrders() {
        val random = Random(831)
        repeat(500) {
            val all = List(random.nextInt(1, 48)) {
                Score(random.nextInt(80, 101) * .01, random.nextInt(80, 101) * .01,
                    random.nextInt(13).toDouble(), random.nextInt(7))
            }
            val sorted = all.indices.sortedByDescending { all[it].similarity }
            val top = all[sorted.first()]
            val next = sorted.drop(1).map { all[it] }.firstOrNull { it.color <= 10 && it.badBlocks <= 4 }
            val allowed = top.edge >= .86 && top.local >= .85 && top.color <= 10 && top.badBlocks <= 4 &&
                (next == null || top.similarity - next.similarity >= .03)
            assertEquals(sorted.first().takeIf { allowed }, MapVisualMatch.winner(all))
        }
    }
}
