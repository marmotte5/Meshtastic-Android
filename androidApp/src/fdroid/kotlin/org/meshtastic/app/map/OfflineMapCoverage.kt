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
import co.touchlab.kermit.Logger
import java.io.File
import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.floor
import kotlin.math.tan

/**
 * What an imported archive actually holds, as opposed to what one hopes it holds.
 *
 * @param minZoom Lowest zoom level with tiles in the archive.
 * @param maxZoom Highest, which is the one that decides whether the map is usable for walking.
 * @param covered Landmarks with a tile at [maxZoom].
 * @param missing Landmarks without one.
 */
data class OfflineMapCoverage(
    val minZoom: Int,
    val maxZoom: Int,
    val covered: List<Landmark>,
    val missing: List<Landmark>,
)

/** Web Mercator tile column for [longitude] at [zoom]. */
internal fun tileColumn(longitude: Double, zoom: Int): Int {
    val scale = 1 shl zoom
    return floor((longitude + DEGREES_HALF_TURN) / DEGREES_FULL_TURN * scale).toInt().coerceIn(0, scale - 1)
}

/** Web Mercator tile row for [latitude] at [zoom], counted from the north as XYZ schemes do. */
internal fun tileRow(latitude: Double, zoom: Int): Int {
    val scale = 1 shl zoom
    val radians = latitude * PI / DEGREES_HALF_TURN
    val mercator = asinh(tan(radians))
    return floor((1.0 - mercator / PI) / 2.0 * scale).toInt().coerceIn(0, scale - 1)
}

/**
 * The row as MBTiles stores it.
 *
 * The format counts rows from the south (TMS), while every tile-serving scheme in the app counts from the north.
 * Getting this backwards does not fail loudly — it silently looks up a tile mirrored across the equator, which for a
 * trip at 4°N is a plausible-looking row that simply is not there.
 */
internal fun tmsRow(rowFromNorth: Int, zoom: Int): Int = (1 shl zoom) - 1 - rowFromNorth

/**
 * Reads what [archive] covers, or null when it cannot be read at all.
 *
 * Answers the one question that cannot be answered in the forest: does this file actually have tiles where we are
 * going, at a zoom worth walking on? Checked by looking each landmark's tile up directly rather than trusting the
 * archive's declared `bounds` metadata, which is optional in the format, frequently absent, and describes what the
 * producer meant to export rather than what it managed to.
 */
fun readOfflineMapCoverage(archive: File): OfflineMapCoverage? {
    if (!archive.exists()) return null

    return runCatching {
        SQLiteDatabase.openDatabase(archive.path, null, SQLiteDatabase.OPEN_READONLY).use { database ->
            val zooms =
                database.rawQuery("SELECT MIN(zoom_level), MAX(zoom_level) FROM tiles", null).use { cursor ->
                    if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getInt(0) to cursor.getInt(1) else null
                }
            val (minZoom, maxZoom) = zooms ?: return@use null

            val (covered, missing) = LANDMARKS.partition { database.hasTileFor(it, maxZoom) }
            OfflineMapCoverage(minZoom = minZoom, maxZoom = maxZoom, covered = covered, missing = missing)
        }
    }
        .onFailure { Logger.withTag("OfflineMapCoverage").e(it) { "Could not read the offline archive's coverage" } }
        .getOrNull()
}

/** Hits the tiles table's primary key, so this stays cheap even on a several-hundred-megabyte archive. */
private fun SQLiteDatabase.hasTileFor(landmark: Landmark, zoom: Int): Boolean {
    val column = tileColumn(landmark.longitude, zoom)
    val row = tmsRow(tileRow(landmark.latitude, zoom), zoom)
    return rawQuery(
        "SELECT 1 FROM tiles WHERE zoom_level = ? AND tile_column = ? AND tile_row = ? LIMIT 1",
        arrayOf(zoom.toString(), column.toString(), row.toString()),
    )
        .use { it.moveToFirst() }
}

private const val DEGREES_HALF_TURN = 180.0
private const val DEGREES_FULL_TURN = 360.0
