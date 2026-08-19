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

import org.meshtastic.core.model.FusedFix
import org.meshtastic.core.model.Node
import org.meshtastic.core.model.PositionFix
import org.meshtastic.core.model.fusePositions
import org.meshtastic.core.model.nodePositionAccuracyMeters
import org.meshtastic.feature.node.compass.PhoneLocation

/**
 * Where the user is, from both receivers they are carrying.
 *
 * The phone and the node hold two independent GNSS receivers a metre apart, and until now the app picked one and
 * ignored the other — differently in different places, so "centre on me" and "distance to camp" could disagree. This is
 * the single answer both should use.
 *
 * All the judgement lives in [fusePositions] and [nodePositionAccuracyMeters]; this only converts. It is deliberately a
 * plain function rather than a method so it can be tested without a ViewModel, a Koin graph, or a clock.
 *
 * @param nowMillis the moment to age both fixes against.
 * @return null when neither source has a usable position.
 */
internal fun fuseOwnPosition(phone: PhoneLocation?, node: Node?, nowMillis: Long): FusedFix? {
    val fixes = listOfNotNull(phone?.asPositionFix(), node?.asPositionFix())
    return fusePositions(fixes, nowMillis)
}

private fun PhoneLocation.asPositionFix() = PositionFix(
    latitude = latitude,
    longitude = longitude,
    // A provider that reports no accuracy at all is rare, and dropping the phone over it would be a bad trade: the
    // stand-in below is close enough to the node's default that neither source dominates when nothing is known.
    accuracyMeters = accuracyMeters?.toDouble() ?: UNKNOWN_PHONE_ACCURACY_METERS,
    timeMillis = timeMillis,
)

/**
 * The node's own fix, or null when it has none, when it is one this app must not fuse, or when there is no way to tell
 * how old it is.
 *
 * The last of those matters more than it looks. Ageing is the whole defence against a position broadcast minutes ago
 * being averaged in as though it were current, so a fix that cannot be dated is not a conservative input — it is an
 * unbounded one, and it is refused.
 */
private fun Node.asPositionFix(): PositionFix? {
    val position = validPosition ?: return null
    val accuracy = nodePositionAccuracyMeters(position) ?: return null

    // The position's own timestamp comes from the node's clock and is the right answer when it has one. lastHeard is
    // stamped by this phone when the packet arrived, so it stands in when the node's clock is unset — later than the
    // truth by the airtime, which errs towards trusting the fix slightly too much, but bounded by seconds.
    val fixTimeSeconds = position.time.takeIf { it > 0 } ?: lastHeard.takeIf { it > 0 } ?: return null

    return PositionFix(
        latitude = latitude,
        longitude = longitude,
        accuracyMeters = accuracy,
        timeMillis = fixTimeSeconds.toLong() * MILLIS_PER_SECOND,
    )
}

/** Stand-in for a phone fix whose provider reports no accuracy. See [PhoneLocation.accuracyMeters]. */
private const val UNKNOWN_PHONE_ACCURACY_METERS = 25.0

private const val MILLIS_PER_SECOND = 1000L
