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

import android.content.Context
import android.graphics.Color
import co.touchlab.kermit.Logger
import org.osmdroid.tileprovider.MapTileProviderArray
import org.osmdroid.tileprovider.modules.IArchiveFile
import org.osmdroid.tileprovider.modules.MBTilesFileArchive
import org.osmdroid.tileprovider.modules.MapTileFileArchiveProvider
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.osmdroid.tileprovider.util.SimpleRegisterReceiver
import org.osmdroid.views.overlay.TilesOverlay
import java.io.File

/** Zoom range offered to osmdroid. The archive itself decides what actually exists; missing tiles simply don't draw. */
private const val MIN_ZOOM = 0
private const val MAX_ZOOM = 20
private const val TILE_SIZE = 256

/**
 * Builds the overlay that draws an imported `.mbtiles` archive on top of the active base map.
 *
 * Drawn as an overlay rather than swapped in as the map's tile source, because a regional archive only covers a small
 * part of the world. As a tile source it would leave everything outside its bounds blank, with no landmarks to navigate
 * back from — as an overlay, the online base map keeps showing through wherever the archive has nothing.
 *
 * That "shows through" behaviour is what the transparent loading colours below buy: by default osmdroid paints a grey
 * placeholder over tiles it has no data for, which would hide the base map behind opaque blocks.
 *
 * Returns null when the file is missing, or when opening it throws outright.
 *
 * A corrupt or truncated archive is not detected here and does not need to be: SQLite defers validating a file's header
 * until something reads from it, so a damaged archive yields an overlay that simply produces no tiles. Because the
 * loading colours below are transparent, that is indistinguishable from an archive with no coverage at this location —
 * the base map shows through, and the map stays usable. Validating eagerly would mean reading the file on the way to
 * drawing it, for no change in what the user sees.
 */
fun createOfflineMapOverlay(context: Context, archive: File): TilesOverlay? {
    if (!archive.exists()) {
        Logger.withTag("OfflineMapOverlay").e("Offline map archive is missing: ${archive.absolutePath}")
        return null
    }

    val fileArchive =
        try {
            MBTilesFileArchive.getDatabaseFileArchive(archive)
        } catch (e: Exception) {
            Logger.withTag("OfflineMapOverlay").e(e) { "Could not open offline map archive" }
            return null
        }

    // The descriptor only tells osmdroid the tile geometry to expect; no network URL is involved.
    val tileSource = XYTileSource("offline-map", MIN_ZOOM, MAX_ZOOM, TILE_SIZE, ".png", emptyArray())
    val provider =
        MapTileFileArchiveProvider(SimpleRegisterReceiver(context), tileSource, arrayOf<IArchiveFile>(fileArchive))
    val tileProvider = MapTileProviderArray(tileSource, SimpleRegisterReceiver(context), arrayOf(provider))

    return TilesOverlay(tileProvider, context).apply {
        // Both transparent: anywhere the archive has no tile, the base map underneath stays visible instead of being
        // covered by osmdroid's default grey "loading" block.
        loadingBackgroundColor = Color.TRANSPARENT
        loadingLineColor = Color.TRANSPARENT
    }
}
