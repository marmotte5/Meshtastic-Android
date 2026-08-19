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
package org.meshtastic.app.map

import org.meshtastic.core.model.Node
import org.meshtastic.core.model.Position
import org.meshtastic.feature.node.compass.PhoneLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.meshtastic.proto.Position as ProtoPosition

/**
 * How the two receivers the user is carrying are turned into one position.
 *
 * The arithmetic lives in `fusePositions` and is tested there. What is pinned here is the conversion — which is where
 * the mistakes that matter are: a timestamp read in the wrong unit, or a node position that should never have been
 * offered to the combiner in the first place.
 */
class OwnPositionFusionTest {

    private val nowSeconds = 1_755_598_400L
    private val nowMillis = nowSeconds * 1000L

    @Test
    fun `neither receiver having a fix produces nothing`() {
        assertNull(fuseOwnPosition(phone = null, node = null, nowMillis = nowMillis))
    }

    @Test
    fun `the phone alone is enough`() {
        val fused = assertNotNull(fuseOwnPosition(phone = phone(accuracy = 8f), node = null, nowMillis = nowMillis))

        assertEquals(1, fused.sourceCount)
        assertEquals(PHONE_LATITUDE, fused.latitude, 1e-9)
    }

    @Test
    fun `the node alone is enough, which is the fallback the trip asked for`() {
        val fused = assertNotNull(fuseOwnPosition(phone = null, node = node(), nowMillis = nowMillis))

        assertEquals(1, fused.sourceCount)
        assertEquals(NODE_LATITUDE, fused.latitude, 1e-9)
    }

    @Test
    fun `both fresh fixes contribute`() {
        val fused = assertNotNull(fuseOwnPosition(phone(accuracy = 25f), node(), nowMillis))

        assertEquals(2, fused.sourceCount)
        assertTrue(fused.latitude > PHONE_LATITUDE, "the node should have pulled the answer north")
        assertTrue(fused.latitude < NODE_LATITUDE, "the phone should still be holding it back")
    }

    @Test
    fun `a good phone fix is barely moved by the node`() {
        // The reassurance that this cannot make things worse in the ordinary case: an 8 m phone fix against a node
        // with no reported DOP, which is assumed to be 30 m, is weighted about fourteen to one.
        val fused = assertNotNull(fuseOwnPosition(phone(accuracy = 8f), node(), nowMillis))

        assertTrue(
            fused.latitude - PHONE_LATITUDE < (NODE_LATITUDE - PHONE_LATITUDE) / 10.0,
            "the node moved a far better phone fix too far, to ${fused.latitude}",
        )
        assertTrue(fused.accuracyMeters < 8.0, "combining should still have tightened the estimate")
    }

    @Test
    fun `a node position the phone supplied is not fused back in`() {
        // "Provide phone location to the mesh" makes the node echo the phone. Combining the two would average a
        // measurement with a lagging copy of itself and look like smoothing.
        val echoed = node(locationSource = ProtoPosition.LocSource.LOC_EXTERNAL)

        val fused = assertNotNull(fuseOwnPosition(phone(accuracy = 8f), echoed, nowMillis))

        assertEquals(1, fused.sourceCount)
        assertEquals(PHONE_LATITUDE, fused.latitude, 1e-9)
    }

    @Test
    fun `a node with no position at all is skipped`() {
        val fused = assertNotNull(fuseOwnPosition(phone(accuracy = 8f), Node(num = 7), nowMillis))

        assertEquals(1, fused.sourceCount)
    }

    @Test
    fun `a node position minutes old is discounted rather than trusted`() {
        // The node's timestamp is in seconds and the combiner ages in milliseconds. Getting that conversion wrong by a
        // factor of a thousand would make a five-minute-old fix look 0.3 s old and hand it full weight.
        val stale = node(fixTimeSeconds = nowSeconds - 300)

        val fused = assertNotNull(fuseOwnPosition(phone(accuracy = 25f), stale, nowMillis))

        assertTrue(
            fused.latitude - PHONE_LATITUDE < (NODE_LATITUDE - PHONE_LATITUDE) / 20.0,
            "a five-minute-old node fix should barely register, landed at ${fused.latitude}",
        )
    }

    @Test
    fun `a node position with no usable timestamp is refused outright`() {
        // Ageing is the only defence against a stale broadcast being averaged in as current, so a fix that cannot be
        // dated is not a conservative input — it is an unbounded one.
        val undatable = node(fixTimeSeconds = 0, lastHeardSeconds = 0)

        val fused = assertNotNull(fuseOwnPosition(phone(accuracy = 8f), undatable, nowMillis))

        assertEquals(1, fused.sourceCount)
    }

    @Test
    fun `lastHeard dates a fix whose own clock is unset`() {
        val noClock = node(fixTimeSeconds = 0, lastHeardSeconds = nowSeconds)

        val fused = assertNotNull(fuseOwnPosition(phone = null, node = noClock, nowMillis = nowMillis))

        assertEquals(1, fused.sourceCount)
        assertEquals(NODE_LATITUDE, fused.latitude, 1e-9)
    }

    @Test
    fun `a phone fix with no reported accuracy still counts`() {
        val fused = assertNotNull(fuseOwnPosition(phone(accuracy = null), node = null, nowMillis = nowMillis))

        assertEquals(1, fused.sourceCount)
        assertEquals(PHONE_LATITUDE, fused.latitude, 1e-9)
    }

    private fun phone(accuracy: Float?) = PhoneLocation(
        latitude = PHONE_LATITUDE,
        longitude = LONGITUDE,
        altitude = 0.0,
        timeMillis = nowMillis,
        accuracyMeters = accuracy,
    )

    private fun node(
        fixTimeSeconds: Long = nowSeconds,
        lastHeardSeconds: Long = nowSeconds,
        locationSource: ProtoPosition.LocSource = ProtoPosition.LocSource.LOC_INTERNAL,
    ) = Node(
        num = 7,
        lastHeard = lastHeardSeconds.toInt(),
        position =
        ProtoPosition(
            latitude_i = Position.degI(NODE_LATITUDE),
            longitude_i = Position.degI(LONGITUDE),
            time = fixTimeSeconds.toInt(),
            location_source = locationSource,
        ),
    )

    private companion object {
        /** Camp Patawa, and a point a few hundred metres north of it — far enough apart to see which side wins. */
        const val PHONE_LATITUDE = 4.5442561
        const val NODE_LATITUDE = 4.5482561
        const val LONGITUDE = -52.1527539
    }
}
