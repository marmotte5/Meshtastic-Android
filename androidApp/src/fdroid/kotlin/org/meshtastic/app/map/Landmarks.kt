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
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.OvalShape
import org.meshtastic.core.common.util.bearing
import org.meshtastic.core.common.util.latLongToMeter
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import kotlin.math.roundToInt

/** Diameter of a landmark marker, in pixels. Larger than a node marker: these are the fixed points to head for. */
private const val LANDMARK_MARKER_SIZE = 36

/** Amber — deliberately unlike the node colours and unlike the red "latest position" dot. */
private const val LANDMARK_MARKER_COLOR = 0xFFFFB300L

private const val METRES_PER_KM = 1000.0

/**
 * A fixed destination for the trip — a camp, a trailhead, a marked trail.
 *
 * Hard-coded on purpose. A landmark is not a waypoint: waypoints are shared over the mesh, cost airtime, and can be
 * deleted by either person by accident. These points have to be on both phones, unchanged, for the whole trip — baking
 * them in means they are present before the radios ever talk to each other, and nothing can remove them.
 *
 * Longitudes are negative: these are all west of Greenwich, and a positive value here would put the point in the Indian
 * Ocean. Worth stating because the sources quote them as "52° O".
 *
 * @param isBaseCamp True only for a camp we sleep at, which is what "take me back" has to mean. The trail and the
 *   landing stage are landmarks worth having on the map, but sending someone to one of them at dusk would be sending
 *   them to a place with no shelter — see [nearestBaseCamp].
 */
data class Landmark(val name: String, val latitude: Double, val longitude: Double, val isBaseCamp: Boolean = false) {

    /** Straight-line distance in metres from [fromLatitude]/[fromLongitude]. */
    fun distanceMetersFrom(fromLatitude: Double, fromLongitude: Double): Int =
        latLongToMeter(fromLatitude, fromLongitude, latitude, longitude).roundToInt()

    /** Compass bearing in degrees from [fromLatitude]/[fromLongitude], 0 = north. */
    fun bearingFrom(fromLatitude: Double, fromLongitude: Double): Int =
        ((bearing(fromLatitude, fromLongitude, latitude, longitude) + 360) % 360).roundToInt()

    /** "Camp Patawa — 2,3 km · cap 145°", or just the name when there is no position to measure from. */
    fun describeFrom(fromLatitude: Double?, fromLongitude: Double?): String {
        if (fromLatitude == null || fromLongitude == null) return name
        val meters = distanceMetersFrom(fromLatitude, fromLongitude)
        val distance =
            if (meters >= METRES_PER_KM) {
                "${(meters / METRES_PER_KM * 10).roundToInt() / 10.0} km"
            } else {
                "$meters m"
            }
        return "$name — $distance · cap ${bearingFrom(fromLatitude, fromLongitude)}°"
    }
}

/** The trip's fixed landmarks. */
val LANDMARKS =
    listOf(
        Landmark("Camp Patawa", 4.5442561, -52.1527539, isBaseCamp = true),
        Landmark("Camp Bonaventure", 4.3225771, -52.3413174, isBaseCamp = true),
        // End of the paved RD6 and the landing stage for the Kaw marshes.
        Landmark("PK37 route de Kaw", 4.4850, -52.0367),
        // Orange cock-of-the-rock trail, 1.7 km from Camp Patawa.
        Landmark("Sentier Coq-de-Roche", 4.52889, -52.15056),
    )

/** The two camps we sleep at, in the order they are declared above. */
val BASE_CAMPS = LANDMARKS.filter(Landmark::isBaseCamp)

/**
 * The base camp nearest to [latitude]/[longitude], or null when there is no position to measure from.
 *
 * "Nearest" is safe to decide automatically here only because the two camps are 32 km apart: you are staying at one or
 * the other, never between them, so the answer cannot flicker as the fix wanders. It would not be safe over a set of
 * points a few hundred metres apart, which is the other reason the trail and the landing stage are excluded rather than
 * simply ranked lower — standing on the Coq-de-Roche trail, the nearest *landmark* is the trail itself, and pointing
 * someone at the ground they are already on is worse than useless.
 */
fun nearestBaseCamp(latitude: Double?, longitude: Double?): Landmark? {
    if (latitude == null || longitude == null) return null
    return BASE_CAMPS.minByOrNull { it.distanceMetersFrom(latitude, longitude) }
}

/**
 * Markers for the camps, with the distance and bearing back to each one in the title.
 *
 * [fromLatitude]/[fromLongitude] is where you are: tapping a camp then answers "how far, and which way", which is the
 * whole point of having them on the map. Passing null still shows the camps, just without the measurement.
 *
 * [mapView] is required, not optional: osmdroid's `Marker(MapView)` calls `mapView.getContext()` as its first act, so a
 * null there throws before the marker exists at all.
 */
fun createLandmarkMarkers(mapView: MapView, fromLatitude: Double?, fromLongitude: Double?): List<Marker> =
    LANDMARKS.map { landmark ->
        Marker(mapView).apply {
            position = GeoPoint(landmark.latitude, landmark.longitude)
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            title = landmark.describeFrom(fromLatitude, fromLongitude)
            icon =
                ShapeDrawable(OvalShape()).apply {
                    intrinsicWidth = LANDMARK_MARKER_SIZE
                    intrinsicHeight = LANDMARK_MARKER_SIZE
                    paint.color = LANDMARK_MARKER_COLOR.toInt()
                }
        }
    }

/**
 * Rewrites each marker's title for a new position, in place.
 *
 * Separate from [createLandmarkMarkers] because the two happen at wildly different rates. The markers themselves depend
 * only on the landmark list, which never changes; the titles depend on where we are, and the phone's GPS reports that
 * about once a second. Rebuilding four markers and their drawables at that rate — and invalidating the map twice for
 * each — is pure waste, since a title is only ever read when someone taps a marker.
 *
 * [markers] must be the list [createLandmarkMarkers] returned, in its original order.
 */
fun updateLandmarkMarkerTitles(markers: List<Marker>, fromLatitude: Double?, fromLongitude: Double?) {
    markers.forEachIndexed { index, marker ->
        LANDMARKS.getOrNull(index)?.let { marker.title = it.describeFrom(fromLatitude, fromLongitude) }
    }
}

/** Fixed amber used for landmark markers, exposed so a legend can match it. */
val landmarkMarkerColor: Int
    get() = Color.rgb(0xFF, 0xB3, 0x00)
