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

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Guards the hard-coded trip coordinates and the bearing shown on tap.
 *
 * The distance and bearing helpers themselves are covered in `core:common`. What is untested without this is the part
 * that can actually strand someone: a typo or a dropped minus sign in the constants below. These are sexagesimal
 * conversions quoted as "52° O", and losing the sign moves a camp to the other side of the planet while still looking
 * like a plausible number in the source.
 */
class LandmarkGeographyTest {

    private fun landmark(name: String) = LANDMARKS.first { it.name == name }

    private val patawa = landmark("Camp Patawa")
    private val bonaventure = landmark("Camp Bonaventure")
    private val coqDeRoche = landmark("Sentier Coq-de-Roche")
    private val pk37 = landmark("PK37 route de Kaw")

    @Test
    fun `every landmark sits in French Guiana`() {
        LANDMARKS.forEach { landmark ->
            // Roughly the country's bounding box. Wide enough not to be brittle, tight enough that a lost minus sign
            // (which would put the point in the Indian Ocean) or a swapped lat/long fails here.
            assertTrue(landmark.latitude in 2.0..6.0, "${landmark.name} latitude ${landmark.latitude}")
            assertTrue(landmark.longitude in -55.0..-51.0, "${landmark.name} longitude ${landmark.longitude}")
        }
    }

    @Test
    fun `landmark names are unique`() {
        assertEquals(LANDMARKS.size, LANDMARKS.map { it.name }.distinct().size)
    }

    @Test
    fun `the Coq-de-Roche trail is walking distance from Camp Patawa`() {
        val metres = coqDeRoche.distanceMetersFrom(patawa.latitude, patawa.longitude)

        // ~1.7 km. This pair is the only one plausibly within LoRa range under canopy, so the figure matters.
        assertTrue(abs(metres - 1726) < 100, "expected about 1726 m, got $metres")
    }

    @Test
    fun `the two camps are far apart`() {
        val metres = bonaventure.distanceMetersFrom(patawa.latitude, patawa.longitude)

        // ~32 km — a week at each, not somewhere to walk between, and well beyond any radio link.
        assertTrue(abs(metres - 32_320) < 500, "expected about 32320 m, got $metres")
    }

    @Test
    fun `PK37 lies east of Camp Patawa`() {
        val bearing = pk37.bearingFrom(patawa.latitude, patawa.longitude)

        // ~117°, i.e. east-south-east. A sign error on either longitude flips this to the opposite side.
        assertTrue(bearing in 90..150, "expected an easterly bearing, got $bearing")
    }

    @Test
    fun `bearing is measured clockwise from north`() {
        // Due north of Camp Patawa: a point at the same longitude, higher latitude.
        assertEquals(0, patawa.bearingFrom(patawa.latitude - 0.1, patawa.longitude))
        // Due east of it: same latitude, greater longitude, so the bearing from there points back west.
        assertEquals(270, patawa.bearingFrom(patawa.latitude, patawa.longitude + 0.1))
    }

    @Test
    fun `a landmark reads as its bare name when we have no position`() {
        assertEquals("Camp Patawa", patawa.describeFrom(null, null))
        assertEquals("Camp Patawa", patawa.describeFrom(4.5, null))
        assertEquals("Camp Patawa", patawa.describeFrom(null, -52.1))
    }

    @Test
    fun `a nearby landmark is described in metres`() {
        // A few hundred metres away, so the description must not round to "0.3 km".
        val description = patawa.describeFrom(patawa.latitude + 0.003, patawa.longitude)

        assertTrue(description.startsWith("Camp Patawa — "), description)
        assertTrue(description.contains(" m ·"), "expected metres in '$description'")
        assertTrue(description.endsWith("°"), description)
    }

    @Test
    fun `a distant landmark is described in kilometres`() {
        val description = bonaventure.describeFrom(patawa.latitude, patawa.longitude)

        assertTrue(description.contains("32.3 km"), "expected 32.3 km in '$description'")
        assertTrue(description.contains("· cap "), description)
    }

    @Test
    fun `only the two camps we sleep at count as base camps`() {
        // The trail and the landing stage are worth having on the map, but "return to camp" must never send anyone to
        // a place with no shelter.
        assertEquals(listOf("Camp Patawa", "Camp Bonaventure"), BASE_CAMPS.map { it.name })
    }

    @Test
    fun `standing at a camp returns that camp`() {
        assertEquals(patawa, nearestBaseCamp(patawa.latitude, patawa.longitude))
        assertEquals(bonaventure, nearestBaseCamp(bonaventure.latitude, bonaventure.longitude))
    }

    @Test
    fun `the Coq-de-Roche trail sends you to Camp Patawa, not to the trail`() {
        // The whole reason base camps are a separate list. The trail is 1.7 km from Patawa, so it is the nearest
        // *landmark* by a wide margin — and pointing someone at the ground they are already standing on, at dusk, is
        // worse than giving them no arrow at all.
        assertEquals(patawa, nearestBaseCamp(coqDeRoche.latitude, coqDeRoche.longitude))
    }

    @Test
    fun `the road landmark sends you to the nearer camp`() {
        // PK37 is ~14 km from Patawa and ~38 km from Bonaventure.
        assertEquals(patawa, nearestBaseCamp(pk37.latitude, pk37.longitude))
    }

    @Test
    fun `a point between the camps picks the closer one`() {
        val towardsBonaventure = nearestBaseCamp(4.35, -52.32)
        val towardsPatawa = nearestBaseCamp(4.52, -52.17)

        assertEquals(bonaventure, towardsBonaventure)
        assertEquals(patawa, towardsPatawa)
    }

    @Test
    fun `without a fix there is no nearest camp`() {
        // Drives whether the button is offered at all: no position, no arrow, rather than an arrow pointing nowhere.
        assertNull(nearestBaseCamp(null, null))
        assertNull(nearestBaseCamp(4.5, null))
        assertNull(nearestBaseCamp(null, -52.1))
    }
}
