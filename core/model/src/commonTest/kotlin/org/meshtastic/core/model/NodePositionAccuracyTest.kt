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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.meshtastic.proto.Position as ProtoPosition

/**
 * Pins which node positions may be combined with the phone's, and how much they are believed.
 *
 * The refusals are the important half. Both of them describe a position that is perfectly good to draw on a map and
 * meaningless to average with a fresh measurement, and neither looks wrong at the call site.
 */
class NodePositionAccuracyTest {

    @Test
    fun `a position the phone itself supplied is refused`() {
        // With "provide phone location to the mesh" switched on, the node reports back exactly what the phone told it.
        // Averaging that with the phone's current fix is averaging a measurement with a stale copy of itself: it does
        // not reduce error, it just lags. LOC_EXTERNAL is the only thing that distinguishes the two cases.
        val echoed = position(hdop = 150, locationSource = ProtoPosition.LocSource.LOC_EXTERNAL)

        assertNull(nodePositionAccuracyMeters(echoed))
    }

    @Test
    fun `a position from the node's own receiver is accepted`() {
        val own = position(hdop = 150, locationSource = ProtoPosition.LocSource.LOC_INTERNAL)

        assertNotNull(nodePositionAccuracyMeters(own))
    }

    @Test
    fun `a deliberately imprecise position is refused`() {
        // Reduced position precision truncates the coordinate to a privacy grid before broadcast. What comes back is a
        // cell, not a measurement, and its error is a quantisation artefact rather than anything a variance describes.
        val degraded = position(hdop = 150, precisionBits = 15)

        assertNull(nodePositionAccuracyMeters(degraded))
    }

    @Test
    fun `an un-degraded precision setting is not mistaken for a degraded one`() {
        // 32 bits is what the firmware writes for a full coordinate — a value in the field, not an absent one.
        assertNotNull(nodePositionAccuracyMeters(position(hdop = 150, precisionBits = 32)))
        assertNotNull(nodePositionAccuracyMeters(position(hdop = 150, precisionBits = 0)))
    }

    @Test
    fun `accuracy follows the compass screen's convention of millimetres times DOP`() {
        // gps_accuracy is millimetres, the DOP fields are scaled by 100. 2500 mm at HDOP 1.5 is 3.75 m.
        val fix = position(hdop = 150, gpsAccuracyMillimetres = 2500)

        assertEquals(3.75, assertNotNull(nodePositionAccuracyMeters(fix)), 1e-9)
    }

    @Test
    fun `PDOP is preferred over HDOP when the module reports it`() {
        val fix = position(hdop = 150, pdop = 300, gpsAccuracyMillimetres = 1000)

        assertEquals(3.0, assertNotNull(nodePositionAccuracyMeters(fix)), 1e-9)
    }

    @Test
    fun `HDOP and VDOP combine in quadrature when there is no PDOP`() {
        val fix = position(hdop = 300, vdop = 400, gpsAccuracyMillimetres = 1000)

        // 3 and 4 in quadrature is 5.
        assertEquals(5.0, assertNotNull(nodePositionAccuracyMeters(fix)), 1e-9)
    }

    @Test
    fun `a module reporting no dilution of precision still gets an estimate`() {
        // Small modules routinely populate none of these. Refusing the node outright would mean the fusion never runs
        // on exactly the hardware this trip carries, so a stated assumption stands in instead.
        assertEquals(DEFAULT_NODE_ACCURACY_METERS, assertNotNull(nodePositionAccuracyMeters(position())), 1e-9)
    }

    @Test
    fun `a DOP with no base accuracy falls back rather than collapsing to zero`() {
        // gps_accuracy unset is 0, and multiplying it by the DOP would claim a perfect fix — which the combiner would
        // then weight infinitely.
        val fix = position(hdop = 150, gpsAccuracyMillimetres = 0)

        assertEquals(DEFAULT_NODE_ACCURACY_METERS, assertNotNull(nodePositionAccuracyMeters(fix)), 1e-9)
    }

    private fun position(
        hdop: Int = 0,
        vdop: Int = 0,
        pdop: Int = 0,
        gpsAccuracyMillimetres: Int = 0,
        precisionBits: Int = 0,
        locationSource: ProtoPosition.LocSource = ProtoPosition.LocSource.LOC_INTERNAL,
    ) = ProtoPosition(
        latitude_i = Position.degI(4.5442561),
        longitude_i = Position.degI(-52.1527539),
        HDOP = hdop,
        VDOP = vdop,
        PDOP = pdop,
        gps_accuracy = gpsAccuracyMillimetres,
        precision_bits = precisionBits,
        location_source = locationSource,
    )
}
