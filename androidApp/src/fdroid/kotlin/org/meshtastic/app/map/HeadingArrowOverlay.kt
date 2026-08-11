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

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Point
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.Projection
import org.osmdroid.views.overlay.Overlay

/**
 * Canvas rotation for a compass heading, in degrees.
 *
 * Deliberately the same convention osmdroid uses for its own direction arrow, which rotates the canvas by the bearing
 * *positively* and draws a bitmap that points north at rest. Copied rather than derived because `Marker` takes the
 * opposite sign internally — it rotates by `-bearing` — so an arrow built on `Marker.setRotation` needs the heading
 * negated, and a wrong sign here does not look broken: it looks like a confident arrow pointing the wrong way.
 *
 * Normalised into 0..360 so a heading that has wrapped past a full turn does not accumulate.
 */
internal fun canvasRotationFor(headingDegrees: Float): Float = ((headingDegrees % FULL_TURN) + FULL_TURN) % FULL_TURN

private const val FULL_TURN = 360f

/**
 * Draws an arrow at the phone's position, pointing where the phone is pointing.
 *
 * Exists because osmdroid's own direction arrow is driven by `Location.getBearing()` — a course over ground that GNSS
 * derives from travel, so it is absent at a standstill and noise-driven at walking pace under canopy. This one is fed
 * from the magnetometer instead, through the same corrected heading the app's compasses already use, so it works while
 * standing still and reads true north rather than magnetic.
 *
 * Both [position] and [heading] must be set for anything to be drawn. Nothing is a better answer than an arrow pointing
 * at a guess.
 */
class HeadingArrowOverlay(private val arrow: Bitmap) : Overlay() {

    /** Where the arrow sits. Null until the phone has a fix. */
    var position: GeoPoint? = null

    /** True-north heading in degrees, clockwise. Null when there is no usable compass reading. */
    var heading: Float? = null

    private val pixel = Point()

    override fun draw(canvas: Canvas, projection: Projection) {
        val at = position ?: return
        val bearing = heading ?: return

        projection.toPixels(at, pixel)
        canvas.save()
        canvas.rotate(canvasRotationFor(bearing), pixel.x.toFloat(), pixel.y.toFloat())
        canvas.drawBitmap(arrow, pixel.x - arrow.width / 2f, pixel.y - arrow.height / 2f, null)
        canvas.restore()
    }
}
