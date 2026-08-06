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
import android.database.sqlite.SQLiteDatabase
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Covers the offline archive overlay, whose failure modes all have the same requirement: the map still opens.
 *
 * A corrupt or missing `.mbtiles` is the likeliest thing to go wrong in the field — a half-finished copy over USB, a
 * card pulled mid-write. None of that may take the map down with it, because the base map is the fallback.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OfflineMapOverlayTest {

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val temporaryFiles = mutableListOf<File>()

    @AfterTest
    fun cleanUp() {
        temporaryFiles.forEach { it.delete() }
    }

    private fun temporaryFile(name: String): File =
        File.createTempFile(name, ".mbtiles").also { temporaryFiles.add(it) }

    /** The smallest thing osmdroid will accept as an MBTiles archive: the two tables it reads. */
    private fun validArchive(): File {
        val file = temporaryFile("valid")
        SQLiteDatabase.openOrCreateDatabase(file, null).use { database ->
            database.execSQL("CREATE TABLE metadata (name TEXT, value TEXT)")
            database.execSQL(
                "CREATE TABLE tiles (zoom_level INTEGER, tile_column INTEGER, tile_row INTEGER, tile_data BLOB)",
            )
        }
        return file
    }

    @Test
    fun `a missing archive yields no overlay rather than an exception`() {
        val absent = File(context.filesDir, "not_imported_yet.mbtiles")
        assertNull(createOfflineMapOverlay(context, absent))
    }

    @Test
    fun `a corrupt archive still leaves the map usable`() {
        val garbage = temporaryFile("garbage").apply { writeText("this is not an sqlite database") }

        // Not null: SQLite defers validating the header until a read, so the damage only surfaces when tiles are
        // requested — and then it is indistinguishable from having no coverage here. What matters is that building the
        // overlay does not throw, because that runs while the map screen is being composed.
        val overlay = assertNotNull(createOfflineMapOverlay(context, garbage))
        assertEquals(Color.TRANSPARENT, overlay.loadingBackgroundColor)
    }

    @Test
    fun `an empty file does not bring the map down either`() {
        assertNotNull(createOfflineMapOverlay(context, temporaryFile("empty")))
    }

    @Test
    fun `a readable archive yields an overlay`() {
        assertNotNull(createOfflineMapOverlay(context, validArchive()))
    }

    @Test
    fun `the overlay is transparent where the archive has no tile`() {
        val overlay = assertNotNull(createOfflineMapOverlay(context, validArchive()))

        // The whole reason this is an overlay and not the map's tile source: osmdroid's default grey placeholder would
        // cover the base map outside the archive's region, leaving nothing to navigate back from.
        assertEquals(Color.TRANSPARENT, overlay.loadingBackgroundColor)
        assertEquals(Color.TRANSPARENT, overlay.loadingLineColor)
    }
}
