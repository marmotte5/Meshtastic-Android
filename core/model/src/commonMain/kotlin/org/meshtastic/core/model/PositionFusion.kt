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
import kotlin.math.sqrt

/**
 * One fix from one receiver, with what that receiver says about its own uncertainty.
 *
 * [accuracyMeters] is a 1-sigma horizontal radius. Android's `Location.getAccuracy()` is documented as 68%, which is
 * the same thing, so it can be passed straight through; a node's estimate has to be derived — see
 * [nodePositionAccuracyMeters].
 */
data class PositionFix(val latitude: Double, val longitude: Double, val accuracyMeters: Double, val timeMillis: Long)

/**
 * A position combined from one or more [PositionFix]es, carrying the uncertainty of the combination.
 *
 * [sourceCount] is how many fixes actually contributed. One is not a failure — it is the ordinary answer when only the
 * phone has a fix, or when the node's is too old to be worth anything.
 */
data class FusedFix(val latitude: Double, val longitude: Double, val accuracyMeters: Double, val sourceCount: Int)

/**
 * Combines independent fixes of the same point by inverse-variance weighting.
 *
 * Two receivers a metre apart do not have independent errors in full: ionospheric delay, ephemeris and satellite clock
 * error are common to both, and averaging removes none of them. What averaging does remove is the independent part —
 * receiver noise and multipath — which under canopy is the larger share, since multipath depends on which surfaces each
 * antenna happens to be looking at. So the gain is real but partial, and it is largest when the two receivers are
 * comparably good.
 *
 * Weighting matters more than the averaging does. A phone is a multi-band, multi-constellation receiver with assisted
 * ephemeris; a node's module is typically L1-only behind a chip antenna, in a pocket. A plain mean of a 10 m fix and a
 * 40 m fix lands at 20 m — worse than simply believing the better of the two. Weighting each fix by `1/sigma^2` is the
 * minimum-variance combination, and it degrades gracefully in both directions: a source far worse than the other barely
 * moves the answer, and a single source is returned unchanged rather than needing a branch of its own.
 *
 * Staleness is handled by inflating each fix's uncertainty for its age rather than by a cutoff — see
 * [agedAccuracyMeters]. That is what stops the naive version of this from being actively harmful: a node position
 * broadcast five minutes ago, on a mesh where minutes between broadcasts is normal, describes somewhere the walker has
 * long since left, and averaging it in at face value would drag the result hundreds of metres backwards along the path.
 *
 * @param nowMillis the moment to age the fixes against.
 * @param speedMetersPerSecond how fast the holder may have moved since a fix was taken.
 * @return null when [fixes] contains nothing usable.
 */
fun fusePositions(
    fixes: List<PositionFix>,
    nowMillis: Long,
    speedMetersPerSecond: Double = WALKING_SPEED_METERS_PER_SECOND,
): FusedFix? {
    val weighted =
        fixes.mapNotNull { fix ->
            val sigma = agedAccuracyMeters(fix.accuracyMeters, nowMillis - fix.timeMillis, speedMetersPerSecond)
            // A non-positive or non-finite sigma carries no information about how much to believe the fix, and would
            // divide by zero on the way to finding out.
            if (sigma.isFinite() && sigma > 0.0) fix to 1.0 / (sigma * sigma) else null
        }
    // Also covers an empty list, whose weights sum to zero — so "no fixes at all" and "no fix worth believing" leave
    // by the same door.
    val totalWeight = weighted.sumOf { it.second }
    if (!totalWeight.isFinite() || totalWeight <= 0.0) return null

    // Longitudes are unwrapped around the first fix before averaging. On this side of the world it changes nothing, but
    // a mean of +179.9 and -179.9 is otherwise 0 — the far side of the planet — and a position combiner that is wrong
    // in one place on Earth is a trap left for someone else.
    val reference = weighted.first().first.longitude
    val latitude = weighted.sumOf { (fix, weight) -> fix.latitude * weight } / totalWeight
    val longitude = weighted.sumOf { (fix, weight) -> unwrapLongitude(fix.longitude, reference) * weight } / totalWeight

    return FusedFix(
        latitude = latitude,
        longitude = wrapLongitude(longitude),
        accuracyMeters = sqrt(1.0 / totalWeight),
        sourceCount = weighted.size,
    )
}

/**
 * Grows a fix's uncertainty by how far its holder could have walked since it was taken.
 *
 * `sqrt(sigma^2 + (v*t)^2)`: the fix's own error and the distance travelled since are independent, so they add in
 * quadrature. This is what makes an age cutoff unnecessary. A fix a few seconds old is barely touched; one five minutes
 * old acquires hundreds of metres of uncertainty and is weighted down to almost nothing by [fusePositions] without any
 * threshold having to be picked.
 *
 * A fix stamped in the future — clocks on a mesh are not all correct — is treated as being as stale as its offset.
 */
fun agedAccuracyMeters(
    accuracyMeters: Double,
    ageMillis: Long,
    speedMetersPerSecond: Double = WALKING_SPEED_METERS_PER_SECOND,
): Double {
    val ageSeconds = abs(ageMillis) / MILLIS_PER_SECOND
    val travelled = speedMetersPerSecond * ageSeconds
    return sqrt(accuracyMeters * accuracyMeters + travelled * travelled)
}

/**
 * Walking pace used to age a fix, in metres per second.
 *
 * A brisk 5 km/h rather than a realistic forest pace: the number only ever inflates an uncertainty, so overstating it
 * errs towards trusting a stale fix less, which is the side to be wrong on.
 */
const val WALKING_SPEED_METERS_PER_SECOND = 1.4

private const val MILLIS_PER_SECOND = 1000.0
private const val HALF_TURN_DEGREES = 180.0
private const val FULL_TURN_DEGREES = 360.0

/** Shifts [longitude] by whole turns until it is within half a turn of [reference], so the two can be averaged. */
private fun unwrapLongitude(longitude: Double, reference: Double): Double = when {
    longitude - reference > HALF_TURN_DEGREES -> longitude - FULL_TURN_DEGREES
    reference - longitude > HALF_TURN_DEGREES -> longitude + FULL_TURN_DEGREES
    else -> longitude
}

/** Brings an unwrapped longitude back into the conventional -180..180 range. */
private fun wrapLongitude(longitude: Double): Double = when {
    longitude > HALF_TURN_DEGREES -> longitude - FULL_TURN_DEGREES
    longitude <= -HALF_TURN_DEGREES -> longitude + FULL_TURN_DEGREES
    else -> longitude
}
