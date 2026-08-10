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

import android.database.sqlite.SQLiteDatabase
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Covers reading what an imported archive actually holds.
 *
 * The whole point of the feature is that it answers a question with a fact instead of a hope, so a wrong answer here is
 * worse than no answer at all: it would say the camps are covered when they are not, and the mistake would only surface
 * where nothing can be done about it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OfflineMapCoverageTest {

    private val temporaryFiles = mutableListOf<File>()

    @AfterTest
    fun cleanUp() {
        temporaryFiles.forEach { it.delete() }
    }

    /** An MBTiles archive holding a tile at [zoom] for each of [places], and nothing else. */
    private fun archiveCovering(zoom: Int, vararg places: Landmark): File {
        val file = File.createTempFile("coverage", ".mbtiles").also { temporaryFiles.add(it) }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { database ->
            database.execSQL(
                "CREATE TABLE tiles (zoom_level INTEGER, tile_column INTEGER, tile_row INTEGER, tile_data BLOB)",
            )
            places.forEach { place ->
                database.execSQL(
                    "INSERT INTO tiles VALUES (?, ?, ?, ?)",
                    arrayOf(
                        zoom,
                        tileColumn(place.longitude, zoom),
                        tmsRow(tileRow(place.latitude, zoom), zoom),
                        ByteArray(1),
                    ),
                )
            }
        }
        return file
    }

    private val patawa = LANDMARKS.first { it.name == "Camp Patawa" }
    private val bonaventure = LANDMARKS.first { it.name == "Camp Bonaventure" }

    @Test
    fun `a landmark with a tile is reported as covered`() {
        val coverage = assertNotNull(readOfflineMapCoverage(archiveCovering(zoom = 14, patawa)))

        assertTrue(patawa in coverage.covered, "Camp Patawa should be covered")
        assertTrue(bonaventure in coverage.missing, "Camp Bonaventure has no tile and should be reported missing")
    }

    @Test
    fun `every landmark is accounted for exactly once`() {
        val coverage = assertNotNull(readOfflineMapCoverage(archiveCovering(zoom = 14, patawa, bonaventure)))

        assertEquals(LANDMARKS.size, coverage.covered.size + coverage.missing.size)
        assertEquals(LANDMARKS.toSet(), (coverage.covered + coverage.missing).toSet())
    }

    @Test
    fun `the zoom range comes from the tiles actually present`() {
        val file = File.createTempFile("zooms", ".mbtiles").also { temporaryFiles.add(it) }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { database ->
            database.execSQL(
                "CREATE TABLE tiles (zoom_level INTEGER, tile_column INTEGER, tile_row INTEGER, tile_data BLOB)",
            )
            listOf(9, 12, 16).forEach { database.execSQL("INSERT INTO tiles VALUES ($it, 0, 0, x'00')") }
        }

        val coverage = assertNotNull(readOfflineMapCoverage(file))

        assertEquals(9, coverage.minZoom)
        assertEquals(16, coverage.maxZoom)
    }

    @Test
    fun `an archive with no tiles at all reports nothing rather than a false zoom range`() {
        val empty = File.createTempFile("empty-tiles", ".mbtiles").also { temporaryFiles.add(it) }
        SQLiteDatabase.openOrCreateDatabase(empty, null).use { database ->
            database.execSQL(
                "CREATE TABLE tiles (zoom_level INTEGER, tile_column INTEGER, tile_row INTEGER, tile_data BLOB)",
            )
        }

        assertNull(readOfflineMapCoverage(empty))
    }

    @Test
    fun `a missing or unreadable archive reports nothing`() {
        assertNull(readOfflineMapCoverage(File("/does/not/exist.mbtiles")))

        val garbage =
            File.createTempFile("garbage", ".mbtiles").also {
                temporaryFiles.add(it)
                it.writeText("not a database")
            }
        assertNull(readOfflineMapCoverage(garbage))
    }

    @Test
    fun `tile rows are stored counted from the south, not the north`() {
        // The trap this guards. MBTiles is TMS; everything else in the app is XYZ. Reading a tile at the un-flipped row
        // finds nothing, or worse finds the tile mirrored across the equator — at 4°N that is a nearby, plausible row.
        val zoom = 14
        val scale = 1 shl zoom

        val fromNorth = tileRow(patawa.latitude, zoom)
        assertEquals(scale - 1 - fromNorth, tmsRow(fromNorth, zoom))
        // Camp Patawa is just north of the equator, so it sits in the upper half counted from the north and the lower
        // half counted from the south. A conversion that was a no-op would put both on the same side.
        assertTrue(fromNorth < scale / 2, "expected a northern-hemisphere row, got $fromNorth")
        assertTrue(tmsRow(fromNorth, zoom) >= scale / 2, "TMS row should be past the midpoint")
    }

    @Test
    fun `the tile a camp resolves to matches an independent calculation`() {
        // Every other test here builds its fixture with the same functions the reader uses, so a symmetric mistake —
        // a TMS flip applied on both sides, say — would agree with itself and pass. These numbers were computed
        // outside the app from the Web Mercator formulas, so they do not share that fate.
        val zoom = 14

        assertEquals(5818, tileColumn(patawa.longitude, zoom))
        assertEquals(7984, tileRow(patawa.latitude, zoom))
        assertEquals(8399, tmsRow(tileRow(patawa.latitude, zoom), zoom))

        assertEquals(5809, tileColumn(bonaventure.longitude, zoom))
        assertEquals(7995, tileRow(bonaventure.latitude, zoom))
        assertEquals(8388, tmsRow(tileRow(bonaventure.latitude, zoom), zoom))
    }

    @Test
    fun `tile columns place French Guiana west of Greenwich`() {
        val zoom = 14
        val scale = 1 shl zoom

        // Every longitude on this trip is negative; a dropped sign would land the column in the eastern half.
        assertTrue(tileColumn(patawa.longitude, zoom) < scale / 2)
        assertTrue(tileColumn(bonaventure.longitude, zoom) < scale / 2)
    }
}
