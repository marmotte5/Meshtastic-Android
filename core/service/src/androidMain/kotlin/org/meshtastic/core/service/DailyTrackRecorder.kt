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
package org.meshtastic.core.service

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationManager
import androidx.core.location.LocationManagerCompat
import androidx.core.os.CancellationSignal
import co.touchlab.kermit.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.annotation.Single
import org.meshtastic.core.common.hasLocationPermission
import org.meshtastic.core.di.CoroutineDispatchers
import org.meshtastic.core.repository.DiagnosticJournal
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.coroutines.resume

/** One recorded position. Deliberately not a mesh packet: this never leaves the phone and costs no airtime. */
data class TrackPoint(val timeMillis: Long, val latitude: Double, val longitude: Double)

/** The local day a point belongs to, which is what "today's track" is scoped by. */
internal fun TrackPoint.dayIn(zone: ZoneId): LocalDate = Instant.ofEpochMilli(timeMillis).atZone(zone).toLocalDate()

internal fun formatTrackLine(point: TrackPoint): String = "${point.timeMillis},${point.latitude},${point.longitude}"

/** Returns null for anything unparseable, so one corrupt line cannot cost the rest of the day's walk. */
internal fun parseTrackLine(line: String): TrackPoint? {
    val parts = line.split(',')
    if (parts.size != TRACK_LINE_FIELDS) return null

    val timeMillis = parts[0].trim().toLongOrNull()
    val latitude = parts[1].trim().toDoubleOrNull()
    val longitude = parts[2].trim().toDoubleOrNull()
    return if (timeMillis != null && latitude != null && longitude != null) {
        TrackPoint(timeMillis, latitude, longitude)
    } else {
        null
    }
}

private const val TRACK_LINE_FIELDS = 3

/**
 * Whether a fix is precise enough to draw a line through.
 *
 * A track is read as a record of where someone went, so a wrong point is worse than a missing one: a gap only makes the
 * line coarser, while a bad fix makes it claim a place they never were. Indoors and under canopy the receiver keeps
 * answering — the signal bounces and the fix lands a hundred metres away — and it reports that uncertainty honestly in
 * [android.location.Location.getAccuracy], so it can simply be believed.
 *
 * A fix with no accuracy estimate at all is kept: refusing it would throw away every fix from a provider that does not
 * supply one, and unknown is not the same as bad.
 */
internal fun isUsableFix(hasAccuracy: Boolean, accuracyMeters: Float): Boolean =
    !hasAccuracy || accuracyMeters <= MAX_FIX_ACCURACY_METERS

/**
 * Worst horizontal accuracy still worth recording, in metres.
 *
 * Chosen against the interval rather than in the abstract: at 2 min 30 apart, points are 100 to 200 m apart at walking
 * pace under canopy, so a fix uncertain by more than about a third of that stops describing a path and starts
 * describing a cloud.
 */
private const val MAX_FIX_ACCURACY_METERS = 50f

/**
 * Today's track on disk, one `epochMillis,latitude,longitude` line per fix.
 *
 * A plain file rather than a table: a day holds a few hundred points that are thrown away that evening, and a Room
 * entity would mean bumping a schema version shared with upstream for data with a lifetime of hours. The file exists
 * only so a day's walk survives Android killing and restarting the service, which it will.
 */
internal class DailyTrackStore(private val file: File) {

    /**
     * The points recorded on [day], having removed everything older from the file.
     *
     * The pruning *is* the daily wipe. Doing it on read, keyed on the day of the fix that triggered it, means there is
     * no alarm to schedule, no exact-alarm permission to request, and nothing to miss if the phone was off at midnight.
     */
    fun read(day: LocalDate, zone: ZoneId): List<TrackPoint> {
        val stored =
            runCatching { file.readLines() }
                .onFailure { if (file.exists()) Logger.withTag(TAG).e(it) { "Could not read today's track" } }
                .getOrDefault(emptyList())
                .mapNotNull(::parseTrackLine)

        val todays = stored.filter { it.dayIn(zone) == day }
        if (todays.size != stored.size) write(todays)
        return todays
    }

    fun append(point: TrackPoint) {
        runCatching {
            file.parentFile?.mkdirs()
            file.appendText(formatTrackLine(point) + "\n")
        }
            .onFailure { Logger.withTag(TAG).e(it) { "Could not append to today's track" } }
    }

    private fun write(points: List<TrackPoint>) {
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(points.joinToString(separator = "") { formatTrackLine(it) + "\n" })
        }
            .onFailure { Logger.withTag(TAG).e(it) { "Could not rewrite today's track" } }
    }

    private companion object {
        const val TAG = "DailyTrackStore"
    }
}

/**
 * Records where the phone has been today, from the phone's own GPS, and forgets it when the day turns over.
 *
 * Runs inside [MeshService] rather than the map screen, because the point is to have the day's walk whether or not
 * anyone was looking at a screen. That placement is also what makes it legal without `ACCESS_BACKGROUND_LOCATION`: a
 * foreground service holding `FOREGROUND_SERVICE_TYPE_LOCATION` counts as in-use, so [start] must only be called once
 * the service actually holds that type — see [ForegroundStartPolicy.holdsLocationAccess].
 *
 * Each cycle asks for a *single* fix and then lets the receiver go, rather than registering for updates at an interval.
 * Under canopy a fix can take the best part of a minute to acquire, and the difference between the two approaches is a
 * GPS that is on roughly a fifth of the time and one that is effectively never off.
 */
@Single
class DailyTrackRecorder(
    private val context: Context,
    private val dispatchers: CoroutineDispatchers,
    private val journal: DiagnosticJournal,
) {

    private val store = DailyTrackStore(File(File(context.filesDir, TRACK_DIRECTORY), TRACK_FILE))
    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)

    /** Serialises the recording loop against the reload [start] fires, which run on separate coroutines. */
    private val mutex = Mutex()

    private var job: Job? = null
    private var currentDay: LocalDate? = null

    private val mutableTrack = MutableStateFlow<List<TrackPoint>>(emptyList())

    /** Today's points, oldest first. Updated as each fix lands, so a screen watching this redraws on its own. */
    val todaysTrack: StateFlow<List<TrackPoint>> = mutableTrack.asStateFlow()

    init {
        // The map can be opened before the service ever starts recording; without this it would show an empty track
        // while a perfectly good one sits on disk.
        scope.launch { mutex.withLock { loadToday() } }
    }

    /** Idempotent: repeated calls (one per `onStartCommand`) leave a single recording loop running. */
    fun start() {
        // Reloaded even when the loop is already running, which is the point. `start()` arrives on every
        // `onStartCommand`, and `MainActivity.onStart()` re-issues one on every app open — the exact moment yesterday's
        // line would otherwise still be on screen, because the wipe is triggered by a fix landing on the new day and
        // the first of those is minutes away.
        scope.launch { mutex.withLock { loadToday() } }

        if (job?.isActive == true) return
        journal.record(TAG, "recording started")
        job =
            scope.launch {
                while (isActive) {
                    recordOne()
                    delay(INTERVAL_MILLIS)
                }
            }
    }

    fun stop() {
        if (job?.isActive == true) journal.record(TAG, "recording stopped")
        job?.cancel()
        job = null
    }

    private fun loadToday() {
        val zone = ZoneId.systemDefault()
        val day = LocalDate.now(zone)
        val hadPoints = mutableTrack.value.size
        currentDay = day
        mutableTrack.value = store.read(day, zone)
        // The daily wipe is not a scheduled event, it is this prune. Recording what it kept is the only way to tell a
        // wipe that ran and found nothing from one that never ran at all — the difference the field report turned on.
        journal.record(TAG, "loaded today's track: ${mutableTrack.value.size} points (was $hadPoints in memory)")
    }

    private suspend fun recordOne() {
        val location = withTimeoutOrNull(FIX_TIMEOUT_MILLIS) { awaitSingleFix() }
        if (location == null) {
            // Silence in the track has two very different causes — no fix, or a fix refused as too vague — and from
            // the drawn line they look identical. Under canopy this one is expected; a run of them is not.
            journal.record(TAG, "no fix within ${FIX_TIMEOUT_MILLIS / MILLIS_PER_SECOND} s")
            return
        }
        if (!isUsableFix(location.hasAccuracy(), location.accuracy)) {
            Logger.withTag(TAG).d { "Skipped a fix accurate to only ${location.accuracy} m" }
            journal.record(TAG, "fix refused: accurate to only ${location.accuracy.toInt()} m")
            return
        }
        val point = TrackPoint(location.time, location.latitude, location.longitude)

        // Held against the reload above, which runs on its own coroutine: without it, a reload landing between the
        // append and the state update would drop the point just recorded.
        mutex.withLock {
            val zone = ZoneId.systemDefault()
            val day = point.dayIn(zone)

            // A fix landing on a new day is the other trigger for the wipe, for a phone left running past midnight:
            // re-reading prunes the file, and what comes back is an empty list to start the new day's line from.
            val existing =
                if (day != currentDay) {
                    journal.record(TAG, "day rolled over from $currentDay to $day; wiping")
                    currentDay = day
                    store.read(day, zone)
                } else {
                    mutableTrack.value
                }

            // `getCurrentLocation` is allowed to hand back a cached fix when it cannot get a fresh one, which under
            // canopy or inside a tent is the normal outcome rather than the exceptional one. Appending it anyway would
            // write the same fix every cycle: hundreds of identical points stacked on one spot, a file growing for no
            // information, and a line that says someone stood still in a place they had already left.
            if (existing.lastOrNull()?.timeMillis == point.timeMillis) {
                journal.record(TAG, "same fix returned again; not recorded twice")
                return@withLock
            }

            store.append(point)
            mutableTrack.value = existing + point
            // The entry that answers "is the track recording at all" without anyone having to open the map. Accuracy
            // and count only — never the coordinates, which is the whole reason this file can be shared.
            journal.record(TAG, "point recorded to ${location.accuracy.toInt()} m; ${mutableTrack.value.size} today")
        }
    }

    @SuppressLint("MissingPermission") // Guarded by hasLocationPermission, and SecurityException is caught below.
    private suspend fun awaitSingleFix(): Location? {
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val provider = manager?.let { LocationManager.GPS_PROVIDER.takeIf { name -> name in it.allProviders } }
        if (manager == null || provider == null || !context.hasLocationPermission()) return null

        return suspendCancellableCoroutine { continuation ->
            val signal = CancellationSignal()
            continuation.invokeOnCancellation { signal.cancel() }
            try {
                LocationManagerCompat.getCurrentLocation(manager, provider, signal, Runnable::run) { location ->
                    if (continuation.isActive) continuation.resume(location)
                }
            } catch (e: SecurityException) {
                Logger.withTag(TAG).e(e) { "Location permission withdrawn while recording" }
                if (continuation.isActive) continuation.resume(null)
            }
        }
    }

    private companion object {
        const val TAG = "DailyTrackRecorder"
        const val TRACK_DIRECTORY = "daily_track"
        const val TRACK_FILE = "today.csv"

        /** 2 min 30 between fixes: about 100 m apart at walking pace under canopy, close enough to retrace. */
        const val INTERVAL_MILLIS = 150_000L

        /** Give up on a fix rather than stall the loop; under heavy canopy there may simply not be one. */
        const val FIX_TIMEOUT_MILLIS = 90_000L

        const val MILLIS_PER_SECOND = 1_000L
    }
}
