/*
 * Copyright (c) 2026 Meshtastic LLC
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package org.meshtastic.core.model

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pins the arithmetic of combining two receivers' fixes.
 *
 * The tests worth having here are the ones where a plausible-looking implementation is wrong rather than broken: an
 * unweighted mean, or a stale fix taken at face value. Both produce a confident position that is worse than simply
 * believing the better source, which is the failure mode this whole function exists to avoid.
 */
class PositionFusionTest {

    private val now = 1_700_000_000_000L

    private fun fix(latitude: Double, longitude: Double, accuracy: Double, ageMillis: Long = 0L) =
        PositionFix(latitude, longitude, accuracy, now - ageMillis)

    @Test
    fun `no sources at all produce no position`() {
        assertNull(fusePositions(emptyList(), now))
    }

    @Test
    fun `a single source is handed back unchanged`() {
        // "If the other one is unavailable, use this one" is not a separate branch — it is what the weighted mean
        // already does with one term. Worth pinning, because a special case added later would be the thing that breaks.
        val only = fix(latitude = 4.5442561, longitude = -52.1527539, accuracy = 12.0)

        val fused = assertNotNull(fusePositions(listOf(only), now))

        assertEquals(only.latitude, fused.latitude, 1e-12)
        assertEquals(only.longitude, fused.longitude, 1e-12)
        assertEquals(12.0, fused.accuracyMeters, 1e-9)
        assertEquals(1, fused.sourceCount)
    }

    @Test
    fun `two equally good fixes land exactly halfway`() {
        val fused =
            assertNotNull(
                fusePositions(listOf(fix(4.0, -52.0, accuracy = 20.0), fix(6.0, -52.0, accuracy = 20.0)), now),
            )

        assertEquals(5.0, fused.latitude, 1e-9)
        assertEquals(2, fused.sourceCount)
    }

    @Test
    fun `the better fix dominates instead of being dragged halfway`() {
        // The bug this exists for: a plain mean of a 10 m fix and a 40 m fix sits at the midpoint and is worse than
        // the 10 m fix alone. Inverse-variance weighting puts it at 1/17 of the way instead — 16:1 in favour of the
        // better receiver, because weight goes as 1/sigma^2 and the accuracies differ by four.
        val fused =
            assertNotNull(fusePositions(listOf(fix(0.0, 0.0, accuracy = 10.0), fix(1.0, 0.0, accuracy = 40.0)), now))

        assertEquals(1.0 / 17.0, fused.latitude, 1e-9)
        assertTrue(fused.latitude < 0.5, "a plain mean would have put this at 0.5")
    }

    @Test
    fun `combining two fixes is more precise than either alone`() {
        val fused =
            assertNotNull(fusePositions(listOf(fix(0.0, 0.0, accuracy = 20.0), fix(0.0, 0.0, accuracy = 20.0)), now))

        // Two independent measurements of equal quality: sigma/sqrt(2).
        assertEquals(20.0 / 1.4142135623730951, fused.accuracyMeters, 1e-9)
        assertTrue(fused.accuracyMeters < 20.0)
    }

    @Test
    fun `a fix minutes old barely moves the answer`() {
        // The failure this prevents is the expensive one. A node broadcasts every few minutes; averaging a five-minute
        // -old position at face value would put the result hundreds of metres back down the path just walked.
        val fresh = fix(0.0, 0.0, accuracy = 20.0)
        val stale = fix(1.0, 0.0, accuracy = 20.0, ageMillis = 5 * 60 * 1000L)

        val fused = assertNotNull(fusePositions(listOf(fresh, stale), now))

        assertTrue(fused.latitude < 0.05, "a five-minute-old fix should barely register, was ${fused.latitude}")
    }

    @Test
    fun `age is what discounts a stale fix rather than its stated accuracy`() {
        val sameAccuracy = 20.0
        val fresh = agedAccuracyMeters(sameAccuracy, ageMillis = 0L)
        val old = agedAccuracyMeters(sameAccuracy, ageMillis = 5 * 60 * 1000L)

        assertEquals(sameAccuracy, fresh, 1e-9)
        // 300 s at 1.4 m/s is 420 m of possible travel, which swamps the 20 m the fix claims for itself.
        assertTrue(old > 400.0, "expected the walk to dominate, was $old")
    }

    @Test
    fun `a fix stamped in the future is treated as stale rather than as perfect`() {
        // Clocks on a mesh are not all correct, and a negative age must not shrink an uncertainty or flip its sign.
        val ahead = agedAccuracyMeters(20.0, ageMillis = -5 * 60 * 1000L)

        assertEquals(agedAccuracyMeters(20.0, ageMillis = 5 * 60 * 1000L), ahead, 1e-9)
    }

    @Test
    fun `a fix claiming perfect accuracy is refused rather than given infinite weight`() {
        val fused = fusePositions(listOf(fix(0.0, 0.0, accuracy = 0.0)), now)

        assertNull(fused)
    }

    @Test
    fun `a usable fix still counts when another is unusable`() {
        val fused =
            assertNotNull(fusePositions(listOf(fix(0.0, 0.0, accuracy = 0.0), fix(4.5, -52.1, accuracy = 15.0)), now))

        assertEquals(4.5, fused.latitude, 1e-9)
        assertEquals(1, fused.sourceCount)
    }

    @Test
    fun `fixes either side of the antimeridian average to the short way round`() {
        // Nowhere near this trip, and precisely why it would never be noticed: a naive mean of +179.9 and -179.9 is 0,
        // which is the far side of the planet.
        val fused =
            assertNotNull(
                fusePositions(listOf(fix(0.0, 179.9, accuracy = 20.0), fix(0.0, -179.9, accuracy = 20.0)), now),
            )

        assertTrue(abs(abs(fused.longitude) - 180.0) < 1e-6, "expected ±180, was ${fused.longitude}")
    }

    @Test
    fun `a negative longitude survives since every fix on this trip has one`() {
        val fused =
            assertNotNull(
                fusePositions(
                    listOf(fix(4.5442561, -52.1527539, accuracy = 10.0), fix(4.5442561, -52.1527539, accuracy = 10.0)),
                    now,
                ),
            )

        assertEquals(-52.1527539, fused.longitude, 1e-9)
    }
}
