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

import android.graphics.Paint
import org.meshtastic.core.service.TrackPoint
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polyline

/** Thinner than a node track: this line is usually the longest on screen and should not swamp the map. */
private const val DAILY_TRACK_STROKE_WIDTH = 6f

/**
 * Blue, distinct from the node colours (per-node hues), the amber landmarks and the red latest-position dot. Reads as
 * "you", matching the blue of the my-location marker.
 */
private const val DAILY_TRACK_COLOR = 0xFF1E88E5L

/**
 * The line joining today's recorded positions, or null when there is not yet enough to draw.
 *
 * Takes no `MapView`, unlike the node track overlays, because a polyline needs no `Context` — and that is worth
 * stating, since the marker in those overlays is exactly what once crashed the map when handed a null one.
 *
 * Returns null below two points: a single fix would draw nothing while still costing an overlay, and the my-location
 * marker already shows where that one point is.
 */
fun createDailyTrackOverlay(points: List<TrackPoint>): Overlay? {
    if (points.size < 2) return null

    return Polyline().apply {
        setPoints(points.map { GeoPoint(it.latitude, it.longitude) })
        outlinePaint.color = DAILY_TRACK_COLOR.toInt()
        outlinePaint.strokeWidth = DAILY_TRACK_STROKE_WIDTH
        outlinePaint.strokeCap = Paint.Cap.ROUND
        outlinePaint.strokeJoin = Paint.Join.ROUND
        // No info window: the line is the answer, and a popup over it would only hide the ground it crosses.
        setOnClickListener { _, _, _ -> false }
    }
}
