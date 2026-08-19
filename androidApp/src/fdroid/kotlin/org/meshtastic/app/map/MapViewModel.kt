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
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.annotation.KoinViewModel
import org.meshtastic.core.common.util.nowMillis
import org.meshtastic.core.common.util.nowSeconds
import org.meshtastic.core.di.CoroutineDispatchers
import org.meshtastic.core.model.FusedFix
import org.meshtastic.core.model.Node
import org.meshtastic.core.model.Position
import org.meshtastic.core.repository.MapCameraPosition
import org.meshtastic.core.repository.MapPrefs
import org.meshtastic.core.repository.MapTileProviderPrefs
import org.meshtastic.core.repository.MeshLogRepository
import org.meshtastic.core.repository.NodeRepository
import org.meshtastic.core.repository.NotificationPrefs
import org.meshtastic.core.repository.PacketRepository
import org.meshtastic.core.repository.RadioConfigRepository
import org.meshtastic.core.repository.RadioController
import org.meshtastic.core.service.DailyTrackRecorder
import org.meshtastic.core.service.TrackPoint
import org.meshtastic.core.ui.util.toPosition
import org.meshtastic.core.ui.viewmodel.stateInWhileSubscribed
import org.meshtastic.feature.map.BaseMapViewModel
import org.meshtastic.feature.node.compass.CompassHeadingProvider
import org.meshtastic.feature.node.compass.MagneticFieldProvider
import org.meshtastic.feature.node.compass.PhoneLocation
import org.meshtastic.feature.node.compass.PhoneLocationProvider
import org.meshtastic.proto.PortNum
import java.io.File
import java.io.InputStream
import kotlin.math.roundToInt

@Suppress("LongParameterList")
@KoinViewModel
class MapViewModel(
    mapPrefs: MapPrefs,
    packetRepository: PacketRepository,
    nodeRepository: NodeRepository,
    radioController: RadioController,
    radioConfigRepository: RadioConfigRepository,
    notificationPrefs: NotificationPrefs,
    private val mapLayersManager: MapLayersManager,
    private val application: Application,
    private val dispatchers: CoroutineDispatchers,
    private val mapTileProviderPrefs: MapTileProviderPrefs,
    private val meshLogRepository: MeshLogRepository,
    phoneLocationProvider: PhoneLocationProvider,
    compassHeadingProvider: CompassHeadingProvider,
    private val magneticFieldProvider: MagneticFieldProvider,
    dailyTrackRecorder: DailyTrackRecorder,
    savedStateHandle: SavedStateHandle,
) : BaseMapViewModel(
    mapPrefs,
    nodeRepository,
    packetRepository,
    radioController,
    radioConfigRepository,
    notificationPrefs,
) {

    private val mutableInitialCameraState = MutableStateFlow<InitialCameraState>(InitialCameraState.Loading)
    internal val initialCameraState: StateFlow<InitialCameraState> = mutableInitialCameraState.asStateFlow()

    init {
        viewModelScope.launch {
            mutableInitialCameraState.value = InitialCameraState.Ready(mapPrefs.awaitCameraPosition())
        }
    }

    internal fun saveCameraPosition(latitude: Double, longitude: Double, zoom: Double) {
        mapPrefs.setCameraPosition(MapCameraPosition(latitude, longitude, zoom))
    }

    private val _selectedWaypointId = MutableStateFlow(savedStateHandle.get<Int>("waypointId"))
    val selectedWaypointId: StateFlow<Int?> = _selectedWaypointId.asStateFlow()

    fun setWaypointId(id: Int?) {
        if (_selectedWaypointId.value != id) {
            _selectedWaypointId.value = id
        }
    }

    var mapStyleId: Int
        get() = mapPrefs.mapStyle.value
        set(value) {
            mapPrefs.setMapStyle(value)
        }

    // ── Phone position ───────────────────────────────────────────────────────────────────────

    /**
     * Where the phone itself is, from its own GPS.
     *
     * Deliberately not our node's reported position, which is what everything else on this screen uses. The node
     * broadcasts a position every few minutes at best, travels in a pocket or strapped to a pack, and reports a fix
     * taken under whatever sky it had at the time. The phone is in your hand when you are asking "which way back", and
     * its fix is both fresher and better. For a measurement you are about to walk on, that difference matters.
     *
     * Cold until collected, so the GPS listener runs only while the map is on screen.
     */
    val phonePosition: StateFlow<PhoneLocation?> =
        phoneLocationProvider.locationUpdates().map { it.location }.stateInWhileSubscribed(initialValue = null)

    /**
     * Where you are, from the phone's receiver and your node's combined.
     *
     * Two independent GNSS receivers a metre apart. Combining them buys real precision, though less than the arithmetic
     * suggests: both see the same ionospheric and ephemeris error, so averaging only attacks the independent part —
     * receiver noise and multipath. Under canopy that part dominates, which is the one place this trip needs it.
     * [fusePositions] carries the reasoning, including why a stale node fix is inflated into irrelevance rather than
     * averaged in, and [nodePositionAccuracyMeters] why some node positions are refused outright.
     *
     * Used for the questions this fork added — how far to camp, which way am I facing. Deliberately not used for two
     * other things:
     * - [dailyTrack], because a track is a claim about where someone physically walked, and its points are already
     *   filtered to fixes good enough to draw a line through. A position part-derived from a node fix taken minutes ago
     *   somewhere else would put that claim back in doubt.
     * - The distances shown on other nodes' markers, which compare two node positions and are at least consistent with
     *   each other as they stand.
     */
    val fusedPosition: StateFlow<FusedFix?> =
        combine(phonePosition, ourNodeInfo) { phone, node -> fuseOwnPosition(phone, node, nowMillis) }
            .stateInWhileSubscribed(initialValue = null)

    /**
     * Which way the phone is pointing, in degrees clockwise from **true** north, or null when there is no usable
     * reading.
     *
     * From the magnetometer rather than the GNSS course over ground, which is what osmdroid's own direction arrow uses
     * and which does not exist at a standstill. Corrected for magnetic declination through the same provider the app's
     * compasses use: in French Guiana that correction is around 16° west, so skipping it would leave an arrow that
     * looks entirely convincing and is a quarter of a kilometre out over a kilometre walked.
     *
     * Quantised to whole degrees before deduplication. The sensor reports at roughly 16 Hz, and every distinct value
     * redraws the map; a heading is not worth more precision than a degree and certainly not worth sixteen redraws a
     * second.
     */
    val heading: StateFlow<Float?> =
        combine(compassHeadingProvider.headingUpdates(), phonePosition) { headingState, position ->
            val magnetic = headingState.heading?.takeIf { headingState.hasSensor } ?: return@combine null
            val declination =
                position?.let {
                    magneticFieldProvider.getDeclination(it.latitude, it.longitude, it.altitude, it.timeMillis)
                } ?: 0f
            ((magnetic + declination) % FULL_TURN_DEGREES + FULL_TURN_DEGREES) % FULL_TURN_DEGREES
        }
            .map { it?.roundToInt()?.toFloat() }
            .distinctUntilChanged()
            .stateInWhileSubscribed(initialValue = null)

    /**
     * Today's own track, recorded by the service from the phone's GPS and wiped when the day turns over.
     *
     * Handed straight through from the recorder rather than re-derived: it already updates as each fix lands, so a
     * screen collecting this redraws the line on its own without polling anything.
     */
    val dailyTrack: StateFlow<List<TrackPoint>> = dailyTrackRecorder.todaysTrack

    // ── Position tracks ──────────────────────────────────────────────────────────────────────

    /** One node's recent movement: the points to join up, and the colour to draw them in. */
    data class NodeTrack(val nodeNum: Int, val colorArgb: Int, val points: List<Position>)

    /**
     * Recent tracks for your favourite nodes, most recent point last.
     *
     * Limited to favourites rather than every node in range: on a busy mesh a track per node is unreadable, and the
     * point here is finding the one person you are walking with. Marking their node as a favourite is the same setup
     * the compass shortcut already needs.
     *
     * **Your own node is deliberately absent.** It used to be included, and drawing it alongside [dailyTrack] put two
     * lines for the same walk on the map — the second one a rolling 24-hour window rather than a day, so every morning
     * it still showed yesterday and looked exactly like a daily wipe that had failed. The daily track is the better
     * record of the two anyway: the phone's receiver rather than the node's, every 2 min 30 rather than whenever a
     * position happened to be broadcast, and filtered for accuracy before it is drawn.
     *
     * The 24-hour cut stays a rolling window for *other* people, and that is on purpose: someone looking for a walking
     * companion at half past midnight needs the evening that just ended, not the thirty minutes since the date changed.
     * It is a display filter, not a deletion — log retention is a separate, global setting covering telemetry and
     * traceroutes too, and shortening it to trim the map would throw those away as well.
     */
    val nodeTracks: StateFlow<List<NodeTrack>> =
        nodes
            .map { all -> all.filter { it.isFavorite && it.num != ourNodeInfo.value?.num } }
            .distinctUntilChanged { old, new -> old.map(Node::num) == new.map(Node::num) }
            .flatMapLatest { tracked ->
                if (tracked.isEmpty()) {
                    flowOf(emptyList())
                } else {
                    combine(tracked.map { node -> node.trackFlow() }) { tracks -> tracks.filter { it.points.size > 1 } }
                }
            }
            .stateInWhileSubscribed(initialValue = emptyList())

    /**
     * Re-evaluates the tracks' cutoff on a slow tick, so the window actually rolls.
     *
     * Without it the cutoff is only recomputed when the packet flow emits — that is, when a *new* position arrives. A
     * node that goes quiet overnight, which is what a radio out of range or switched off looks like, would leave its
     * last window frozen in place and keep drawing points long past the twenty-four hours it claims to show. Five
     * minutes is far finer than a day-long window needs, and coarse enough that remapping the packets costs nothing
     * noticeable.
     */
    private val trackWindowTicks: Flow<Unit> = flow {
        while (true) {
            emit(Unit)
            delay(TRACK_WINDOW_TICK_MILLIS)
        }
    }

    private fun Node.trackFlow(): Flow<NodeTrack> =
        combine(meshLogRepository.getMeshPacketsFrom(num, PortNum.POSITION_APP.value), trackWindowTicks) { packets, _ ->
            val cutoffSeconds = nowSeconds - TRACK_WINDOW_SECONDS
            val points =
                packets
                    .mapNotNull { packet -> packet.toPosition()?.let(::Position) }
                    .filter { it.time > cutoffSeconds && it.latitude != 0.0 && it.longitude != 0.0 }
                    .sortedBy { it.time }
            NodeTrack(nodeNum = num, colorArgb = colors.second, points = points)
        }
            // The tick fires whether or not anything aged out; without this every node's overlay would be torn down and
            // rebuilt every five minutes for an identical list of points.
            .distinctUntilChanged()

    // ── Offline map archive ──────────────────────────────────────────────────────────────────

    /**
     * The imported `.mbtiles` archive, or null while none is stored.
     *
     * `null` also covers "not read back yet", which is why the flow is not seeded with a value: acting on a placeholder
     * would drop the offline map on every cold start, the exact failure this fork already fixed once on the Google map.
     */
    val offlineMapFile: StateFlow<File?> =
        mapTileProviderPrefs.offlineMapUri
            .map { uri -> uri?.let(::offlineFileFor)?.takeIf { it.exists() } }
            .stateInWhileSubscribed(initialValue = null)

    /**
     * Copies [uri] into app storage and records it as the offline map, replacing any previous one.
     *
     * Copied rather than referenced: a content:// URI from the file picker is a temporary grant that will not survive a
     * restart, and the whole point is that the map is still there after one.
     */

    /**
     * What the imported archive actually holds: its zoom range, and which of the trip's landmarks have a tile.
     *
     * The one question that cannot be answered once you are in the forest. Read from the archive rather than trusted
     * from its declared `bounds`, which the format makes optional and which describes what the export was meant to
     * contain rather than what it does.
     */
    val offlineMapCoverage: StateFlow<OfflineMapCoverage?> =
        offlineMapFile
            .map { file -> file?.let { withContext(dispatchers.io) { readOfflineMapCoverage(it) } } }
            .stateInWhileSubscribed(initialValue = null)

    /**
     * Whether the last [importOfflineMap] worked, for the screen to report.
     *
     * Reported rather than only logged: the copy is several hundred megabytes and can genuinely fail — a phone short on
     * space is the obvious way — and a silent failure means finding out there is no map in the forest rather than at
     * home, where it can still be fixed.
     */
    private val mutableOfflineMapImported = MutableSharedFlow<Boolean>(extraBufferCapacity = 1)
    val offlineMapImported: SharedFlow<Boolean> = mutableOfflineMapImported.asSharedFlow()

    fun importOfflineMap(uri: Uri) {
        viewModelScope.launch {
            val imported =
                withContext(dispatchers.io) {
                    val directory = File(application.filesDir, OFFLINE_MAP_DIR).apply { mkdirs() }
                    val destination = File(directory, OFFLINE_MAP_FILE)
                    // Staged and renamed into place rather than written straight to the destination, because opening
                    // the destination for writing truncates it before a single byte arrives. A copy that then runs out
                    // of space would leave a file that still exists, still passes the existence check below, and draws
                    // nothing — an offline map that is silently empty is worse than one that is obviously absent.
                    val staging = File(directory, OFFLINE_MAP_STAGING_FILE)
                    copyThroughStaging(destination, staging) { application.contentResolver.openInputStream(uri) }
                }
            if (imported != null) {
                mapTileProviderPrefs.setOfflineMapUri(imported.absolutePath)
            }
            mutableOfflineMapImported.emit(imported != null)
        }
    }

    /** Forgets the offline map and deletes the copy taken at import time. */
    fun removeOfflineMap() {
        viewModelScope.launch {
            val current = offlineMapFile.value
            mapTileProviderPrefs.setOfflineMapUri(null)
            withContext(dispatchers.io) { current?.delete() }
        }
    }

    private fun offlineFileFor(storedPath: String): File = File(storedPath)

    private companion object {
        /** One full turn in degrees, for wrapping the corrected heading back into 0..360. */
        const val FULL_TURN_DEGREES = 360f

        const val OFFLINE_MAP_DIR = "offline_map"
        const val OFFLINE_MAP_FILE = "offline.mbtiles"

        /** Where an import is written before being renamed over [OFFLINE_MAP_FILE]. Never read as a map. */
        const val OFFLINE_MAP_STAGING_FILE = "offline.mbtiles.part"

        /** Display window for tracks. Deliberately not tied to log retention — see [nodeTracks]. */
        const val TRACK_WINDOW_SECONDS = 24L * 60 * 60

        /** How often [TRACK_WINDOW_SECONDS] is re-applied so the window rolls on its own — see [trackWindowTicks]. */
        const val TRACK_WINDOW_TICK_MILLIS = 5L * 60 * 1000
    }

    /** Imported overlay layers; owned by the flavor-neutral [MapLayersManager] and drawn on the OSMdroid map. */
    val mapLayers: StateFlow<List<MapLayerItem>> = mapLayersManager.mapLayers

    fun addMapLayer(uri: Uri, fileName: String?) = mapLayersManager.addMapLayer(uri, fileName)

    fun addGeoJsonLayer(name: String, geoJson: String) = mapLayersManager.addGeoJsonLayer(name, geoJson)

    fun addNetworkMapLayer(name: String, url: String) {
        mapLayersManager.addNetworkMapLayer(name, url)
    }

    fun toggleLayerVisibility(layerId: String) = mapLayersManager.toggleLayerVisibility(layerId)

    fun removeMapLayer(layerId: String) = mapLayersManager.removeMapLayer(layerId)

    fun refreshMapLayer(layerId: String) = mapLayersManager.refreshMapLayer(layerId)

    fun refreshAllVisibleNetworkLayers() = mapLayersManager.refreshAllVisibleNetworkLayers()

    suspend fun getInputStreamFromUri(layerItem: MapLayerItem): InputStream? =
        mapLayersManager.getInputStreamFromUri(layerItem)

    // Site Planner deep link from node detail: MapRoute.Map(sitePlannerNodeNum) → resolve to the node so the map can
    // open the estimate dialog pre-filled with its position. Cleared once consumed so it doesn't re-open.
    private val pendingSitePlannerNodeNum = MutableStateFlow(savedStateHandle.get<Int>("sitePlannerNodeNum"))
    val sitePlannerRequest: StateFlow<Node?> =
        combine(pendingSitePlannerNodeNum, nodeRepository.nodeDBbyNum) { num, db -> num?.let { db[it] } }
            .stateInWhileSubscribed(initialValue = null)

    fun consumeSitePlannerRequest() {
        pendingSitePlannerNodeNum.value = null
    }
}

internal sealed interface InitialCameraState {
    data object Loading : InitialCameraState

    data class Ready(val position: MapCameraPosition?) : InitialCameraState
}

/**
 * Copies whatever [openSource] yields into [destination], writing through [staging] first. Returns the destination on
 * success, or null on any failure — having left [destination] exactly as it was.
 *
 * The staging step is the whole point. Opening a file for writing truncates it immediately, so copying straight into
 * the destination destroys the previous archive before the first byte of the new one arrives. For a several-hundred-
 * megabyte file on a phone that may be short of space, "the copy failed halfway" is a realistic outcome, and the result
 * would be a file that still exists, still passes an existence check, and draws no tiles at all.
 */
internal fun copyThroughStaging(destination: File, staging: File, openSource: () -> InputStream?): File? = runCatching {
    openSource()?.use { input -> staging.outputStream().use { output -> input.copyTo(output) } }
        ?: error("Could not read the archive to import")
    check(staging.renameTo(destination)) { "Could not move the imported archive into place" }
    destination
}
    .onFailure {
        Logger.withTag("MapViewModel").e(it) { "Could not import offline map" }
        staging.delete()
    }
    .getOrNull()
