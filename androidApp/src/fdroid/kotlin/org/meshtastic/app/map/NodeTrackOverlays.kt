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

import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.OvalShape
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polyline

/** Track line thickness, in pixels. Thick enough to stay followable over a busy base map. */
private const val TRACK_STROKE_WIDTH = 8f

/** Diameter of the "latest position" dot, in pixels. */
private const val LATEST_DOT_SIZE = 28

/** Opaque red for the latest-position dot — one fixed colour, so it reads as "here, now" on any track. */
private const val LATEST_DOT_COLOR = 0xFFD32F2FL

/**
 * Builds the overlays that draw one node's recent movement: a line joining its positions, and a red dot on the most
 * recent one.
 *
 * The line takes the node's own colour, the same one the app already derives from the node number for its chips, so two
 * people's tracks are told apart without any per-person configuration.
 *
 * Returns an empty list for a track with fewer than two points — a single position is already shown by the node marker,
 * and a one-point "line" would draw nothing while still costing an overlay.
 */
fun createNodeTrackOverlays(mapView: MapView, track: MapViewModel.NodeTrack): List<Overlay> {
    if (track.points.size < 2) return emptyList()

    val geoPoints = track.points.map { GeoPoint(it.latitude, it.longitude) }

    val line =
        Polyline().apply {
            setPoints(geoPoints)
            outlinePaint.color = track.colorArgb
            outlinePaint.strokeWidth = TRACK_STROKE_WIDTH
            outlinePaint.strokeCap = Paint.Cap.ROUND
            outlinePaint.strokeJoin = Paint.Join.ROUND
            // The node's own marker already carries its name and age; a second info window here would just stack.
            setOnClickListener { _, _, _ -> false }
        }

    val latestDot =
        // Not Marker(null): osmdroid dereferences the MapView for its Context before anything else in the constructor.
        Marker(mapView).apply {
            position = geoPoints.last()
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            icon =
                ShapeDrawable(OvalShape()).apply {
                    intrinsicWidth = LATEST_DOT_SIZE
                    intrinsicHeight = LATEST_DOT_SIZE
                    paint.color = LATEST_DOT_COLOR.toInt()
                }
            setInfoWindow(null)
        }

    return listOf(line, latestDot)
}

/** Convenience for the whole set of tracks currently on display. */
fun createNodeTrackOverlays(mapView: MapView, tracks: List<MapViewModel.NodeTrack>): List<Overlay> =
    tracks.flatMap { createNodeTrackOverlays(mapView, it) }

/**
 * Where the track overlays belong in [overlays]: directly above [offlineArchive] when one is present, at the bottom
 * otherwise.
 *
 * osmdroid draws its overlay list front to back, so index 0 is the *bottom*. The archive and the tracks were both being
 * inserted at 0, which is only correct for whichever is added first. The archive is added once and the tracks are
 * rebuilt on every position update, so from the first moment anyone moved, the tracks sank underneath — and an imported
 * archive is opaque over exactly the ground this trip covers, so the lines simply disappeared.
 *
 * Returns 0 when the archive is absent or not in the list, which is the same "bottom of the stack" answer.
 */
fun trackOverlayIndex(overlays: List<Overlay>, offlineArchive: Overlay?): Int {
    val archiveIndex = offlineArchive?.let(overlays::indexOf) ?: -1
    return archiveIndex + 1
}

/** Fixed red used for the latest-position dot, exposed so a legend can match it. */
val latestPositionColor: Int
    get() = Color.rgb(0xD3, 0x2F, 0x2F)
