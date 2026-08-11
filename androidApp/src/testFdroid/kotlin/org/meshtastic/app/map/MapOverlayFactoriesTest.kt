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
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import org.junit.runner.RunWith
import org.meshtastic.core.model.Position
import org.meshtastic.core.service.TrackPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Polyline
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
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
    fun `marker titles are rewritten in place as we move`() = withMapView { map ->
        val markers = createLandmarkMarkers(map, fromLatitude = null, fromLongitude = null)
        // Without a position the titles are bare names — the state the markers are built in.
        assertEquals("Camp Patawa", markers.first().title)

        updateLandmarkMarkerTitles(markers, fromLatitude = 4.5, fromLongitude = -52.15)

        // Same marker objects, new text: rebuilding them instead would run about once a second off the phone's GPS.
        val patawa = markers.first()
        assertTrue(patawa.title.startsWith("Camp Patawa — "), patawa.title)
        assertTrue(patawa.title.contains("cap"), patawa.title)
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

    @Test
    fun `today's track draws as a single line through every recorded point`() {
        val points =
            listOf(
                TrackPoint(timeMillis = 1, latitude = 4.5442561, longitude = -52.1527539),
                TrackPoint(timeMillis = 2, latitude = 4.5450000, longitude = -52.1530000),
                TrackPoint(timeMillis = 3, latitude = 4.5460000, longitude = -52.1540000),
            )

        // No MapView passed, and none needed: a polyline takes no Context. Worth an assertion, given that the marker
        // in the node-track overlays is what once crashed the map when handed a null one.
        val overlay = assertNotNull(createDailyTrackOverlay(points)) as Polyline

        assertEquals(points.size, overlay.actualPoints.size)
        assertEquals(points.first().latitude, overlay.actualPoints.first().latitude, 1e-9)
        assertEquals(points.last().longitude, overlay.actualPoints.last().longitude, 1e-9)
    }

    @Test
    fun `today's track draws nothing before there are two points`() {
        assertNull(createDailyTrackOverlay(emptyList()))
        assertNull(createDailyTrackOverlay(listOf(TrackPoint(1, 4.54, -52.15))))
    }

    @Test
    fun `the heading arrow uses osmdroid's own rotation convention`() {
        // osmdroid's built-in direction arrow does `canvas.rotate(+bearing)` on a bitmap that points north at rest, so
        // a compass heading maps straight through. Marker takes the opposite sign internally, which is exactly the
        // trap this pins: a wrong sign here does not look broken, it looks like a confident arrow pointing the wrong
        // way — 90° out reads as perfectly plausible.
        assertEquals(0f, canvasRotationFor(0f))
        assertEquals(90f, canvasRotationFor(90f))
        assertEquals(270f, canvasRotationFor(270f))
    }

    @Test
    fun `a heading past a full turn wraps rather than accumulating`() {
        assertEquals(10f, canvasRotationFor(370f))
        assertEquals(0f, canvasRotationFor(360f))
        // Declination correction can push a heading negative before it is normalised.
        assertEquals(350f, canvasRotationFor(-10f))
    }

    @Test
    fun `the arrow draws nothing until it has both a position and a heading`() {
        val arrow = HeadingArrowOverlay(Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888))

        // Nothing is a better answer than an arrow pointing at a guess: a heading with no position has nowhere to sit,
        // and a position with no heading would have to pick a direction.
        assertNull(arrow.position)
        assertNull(arrow.heading)

        arrow.heading = 42f
        assertNull(arrow.position)
    }

    @Test
    fun `tracks go directly above the offline archive, never underneath it`() = withMapView { map ->
        val archive = Polyline() // Standing in for the archive overlay; only its position in the list matters here.
        val other = Polyline()
        val overlays = listOf(archive, other)

        // The bug this guards: both the archive and the tracks were inserted at index 0, and osmdroid draws index 0
        // first — at the bottom. The tracks are rebuilt on every position report, so they sank under the archive the
        // first time anyone moved, and an imported archive is opaque over exactly this trip's ground.
        assertEquals(1, trackOverlayIndex(overlays, archive))
    }

    @Test
    fun `tracks go to the bottom when there is no offline archive`() = withMapView { _ ->
        val overlays = listOf(Polyline(), Polyline())

        assertEquals(0, trackOverlayIndex(overlays, offlineArchive = null))
        // An archive that is not in the list yet — the state during the first composition — is the same answer.
        assertEquals(0, trackOverlayIndex(overlays, offlineArchive = Polyline()))
    }
}
