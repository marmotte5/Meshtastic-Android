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
package org.meshtastic.feature.node.compass

import androidx.compose.ui.graphics.Color
import org.meshtastic.core.model.Node
import org.meshtastic.proto.Position

/**
 * Whatever the compass is currently pointing at.
 *
 * A node is not the only thing worth walking towards. A fixed point — a camp, a waypoint — has no node number, never
 * moves and never goes stale, but wants exactly the same dial. Naming the target separately from [Node] is what lets
 * both share one.
 *
 * @param latitude Null when the target's position is unknown, which is the normal state for a node that has not
 *   reported one yet. A fixed point always has one.
 * @param position The position report this target came from, when it came from one at all. Null for a fixed point, and
 *   deliberately so: the uncertainty and "last heard" lines are derived from it, and neither means anything for a camp
 *   whose coordinates were typed in from a map and cannot drift.
 */
data class CompassTarget(
    val name: String,
    val latitude: Double?,
    val longitude: Double?,
    val color: Color,
    val position: Position? = null,
    val altitude: Int? = null,
    val positionTimeSec: Long? = null,
)

/** The node as a compass target, keeping its own colour so the dial matches the chip the user tapped. */
fun Node.toCompassTarget(): CompassTarget {
    val known = validPosition
    return CompassTarget(
        name = user.long_name.ifBlank { user.short_name.ifBlank { num.toString() } },
        latitude = known?.let { latitude },
        longitude = known?.let { longitude },
        color = Color(colors.second),
        position = position,
        altitude = known?.altitude,
        positionTimeSec = position.timestamp.takeIf { it > 0 }?.toLong() ?: position.time.takeIf { it > 0 }?.toLong(),
    )
}
