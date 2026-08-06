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

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.runner.RunWith
import org.meshtastic.core.model.Position
import org.osmdroid.views.MapView
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Builds the fork's osmdroid overlays for real, against a real [MapView].
 *
 * These factories had no coverage at all, and it cost a crash on every map open: `Marker(null)` compiles, because
 * osmdroid is Java and the parameter carries no nullability, but the constructor's first act is `mapView.getContext()`.
 * Nothing short of constructing a marker catches that — the surrounding ViewModel tests never touch osmdroid.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MapOverlayFactoriesTest {

    private fun mapView(): MapView = MapView(ApplicationProvider.getApplicationContext<Application>())

    private fun <T> withMapView(block: (MapView) -> T): T {
        val mapView = mapView()
        return try {
            block(mapView)
        } finally {
            mapView.onDetach()
        }
    }

    @Test
    fun `landmark markers are constructible against a real map view`() = withMapView { map ->
        val markers = createLandmarkMarkers(map, fromLatitude = null, fromLongitude = null)

        assertEquals(LANDMARKS.size, markers.size)
        markers.forEachIndexed { index, marker ->
            assertEquals(LANDMARKS[index].latitude, marker.position.latitude, 1e-9)
            assertEquals(LANDMARKS[index].longitude, marker.position.longitude, 1e-9)
        }
    }

    @Test
    fun `landmark markers carry distance and bearing once we have a position`() = withMapView { map ->
        val markers = createLandmarkMarkers(map, fromLatitude = 4.5, fromLongitude = -52.15)

        // Camp Patawa is a few km from that point, so its title must say so rather than being the bare name.
        val patawa = markers.first { it.title.startsWith("Camp Patawa") }
        assertTrue(patawa.title.contains("cap"), "expected a bearing in '${patawa.title}'")
        assertTrue(patawa.title.contains("km") || patawa.title.contains(" m"), "expected a distance")
    }

    @Test
    fun `node track overlays are constructible against a real map view`() = withMapView { map ->
        val track =
            MapViewModel.NodeTrack(
                nodeNum = 7,
                colorArgb = -0x10000,
                points =
                listOf(
                    Position(latitude = 4.54, longitude = -52.15, altitude = 0, time = 1),
                    Position(latitude = 4.55, longitude = -52.16, altitude = 0, time = 2),
                ),
            )

        // A line plus the latest-position marker — the marker being the part that used to throw.
        assertEquals(2, createNodeTrackOverlays(map, track).size)
    }

    @Test
    fun `a track with a single point draws nothing`() = withMapView { map ->
        val track =
            MapViewModel.NodeTrack(
                nodeNum = 7,
                colorArgb = -0x10000,
                points = listOf(Position(latitude = 4.54, longitude = -52.15, altitude = 0, time = 1)),
            )

        assertTrue(createNodeTrackOverlays(map, track).isEmpty())
    }
}
