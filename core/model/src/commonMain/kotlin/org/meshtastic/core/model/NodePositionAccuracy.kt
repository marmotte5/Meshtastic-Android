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

import kotlin.math.pow
import kotlin.math.sqrt
import org.meshtastic.proto.Position as ProtoPosition

/**
 * A 1-sigma horizontal uncertainty for a node-reported position, or null when the position must not be fused at all.
 *
 * Null is a refusal, not a missing number, and it is returned for two positions that are perfectly valid to *draw* but
 * meaningless to *combine*:
 * - **[ProtoPosition.LocSource.LOC_EXTERNAL]** — the node is reporting a position the phone gave it. Combining that
 *   with the phone's own current fix averages a measurement with a stale copy of itself, which does not reduce error;
 *   it just drags the answer backwards along the path while looking like smoothing. This is the state the app is in
 *   whenever "provide phone location to the mesh" is switched on.
 * - **A degraded `precision_bits`** — the coordinate has been deliberately truncated to a privacy grid before
 *   broadcast. What comes back is a cell, not a measurement, and its error is a quantisation artefact rather than
 *   anything a variance can describe.
 *
 * The estimate itself follows the convention already used by the compass screen's accuracy readout: `gps_accuracy` is
 * in millimetres and the dilution-of-precision fields are scaled by 100, so metres are `(gps_accuracy / 1000) * DOP`.
 * PDOP is preferred where present, then HDOP and VDOP combined, then HDOP alone — the same order, for the same reason,
 * that a 3-D figure beats a horizontal one when the receiver bothered to report it.
 *
 * When the firmware populates neither field — common enough on small modules — [DEFAULT_NODE_ACCURACY_METERS] stands in
 * rather than the node being dropped. Inverse-variance weighting cannot run without a variance, and an openly stated
 * assumption is more useful here than silently never fusing.
 */
fun nodePositionAccuracyMeters(position: ProtoPosition): Double? {
    if (!position.isWorthCombining()) return null

    return dilutionOfPrecision(position)?.let { dop ->
        val baseMeters = position.gps_accuracy / MILLIMETERS_PER_METER
        if (baseMeters > 0.0) baseMeters * dop else DEFAULT_NODE_ACCURACY_METERS
    } ?: DEFAULT_NODE_ACCURACY_METERS
}

/**
 * Whether this position is a measurement of where the node is, rather than something that merely looks like one.
 *
 * The two exclusions are unrelated to each other and both invisible at the call site, which is why they are named here
 * rather than left as inline conditions — see the refusals described on [nodePositionAccuracyMeters].
 */
private fun ProtoPosition.isWorthCombining(): Boolean =
    location_source != ProtoPosition.LocSource.LOC_EXTERNAL && precision_bits !in 1 until FULL_POSITION_PRECISION_BITS

/** PDOP if reported, else HDOP and VDOP in quadrature, else HDOP alone. Null when the module reports none of them. */
private fun dilutionOfPrecision(position: ProtoPosition): Double? {
    val pdop = position.PDOP / DOP_SCALE
    val hdop = position.HDOP / DOP_SCALE
    val vdop = position.VDOP / DOP_SCALE
    return when {
        pdop > 0.0 -> pdop
        hdop > 0.0 && vdop > 0.0 -> sqrt(hdop.pow(2.0) + vdop.pow(2.0))
        hdop > 0.0 -> hdop
        else -> null
    }
}

/**
 * Stand-in uncertainty for a node fix whose module reports no dilution of precision, in metres.
 *
 * Chosen to be pessimistic about a small L1-only receiver under canopy, and deliberately worse than a phone's typical
 * open-sky figure: the consequence of overstating it is that the node contributes little except when the phone is
 * struggling too, which is precisely the situation where a second receiver is worth having.
 */
const val DEFAULT_NODE_ACCURACY_METERS = 30.0

/** `precision_bits` value the firmware uses for an un-degraded coordinate. */
private const val FULL_POSITION_PRECISION_BITS = 32

private const val MILLIMETERS_PER_METER = 1000.0
private const val DOP_SCALE = 100.0
