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
@file:Suppress("TooGenericExceptionCaught")

package org.meshtastic.core.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import co.touchlab.kermit.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.android.ext.android.inject
import org.meshtastic.core.common.hasLocationPermission
import org.meshtastic.core.common.util.isValidDeviceAddress
import org.meshtastic.core.model.DeviceVersion
import org.meshtastic.core.model.util.anonymize
import org.meshtastic.core.repository.ConnectionStateProvider
import org.meshtastic.core.repository.DiagnosticJournal
import org.meshtastic.core.repository.MeshConnectionManager
import org.meshtastic.core.repository.MeshNotificationManager
import org.meshtastic.core.repository.RadioInterfaceService

/**
 * Android foreground service that hosts the Meshtastic mesh radio connection.
 *
 * Acts as the lifecycle anchor for the [MeshServiceOrchestrator], which manages all manager initialization and
 * connection state.
 */
@Suppress("LargeClass")
class MeshService : Service() {

    private val radioInterfaceService: RadioInterfaceService by inject()

    private val connectionManager: MeshConnectionManager by inject()

    private val notifications: MeshNotificationManager by inject()

    /** Android-typed accessor for the foreground service notification. */
    private val androidNotifications: MeshNotificationManagerImpl
        get() = notifications as MeshNotificationManagerImpl

    private val orchestrator: MeshServiceOrchestrator by inject()

    private val conversationShortcutPublisher: ConversationShortcutPublisher by inject()

    private val dailyTrackRecorder: DailyTrackRecorder by inject()

    private val diagnosticJournal: DiagnosticJournal by inject()

    private val connectionStateProvider: ConnectionStateProvider by inject()

    private var isServiceInitialized = false

    /**
     * The foreground service type this service was last granted, or null before it has reached the foreground.
     *
     * Kept so a start command arriving while the app is backgrounded cannot narrow it — see
     * [ForegroundStartPolicy.retainedForegroundServiceType].
     */
    private var heldServiceType: Int? = null

    /**
     * Scope for short-lived coroutines owned by this service (e.g. waiting for the selected-device address to load).
     * Canceled in [onDestroy].
     */
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /**
     * Active job waiting for the selected-device address to be loaded from DataStore. Null when no wait is pending
     * (either the address was already valid at [onStartCommand] time, or the wait already resolved).
     */
    private var addressWaitJob: Job? = null

    /**
     * Partial wake lock held while the foreground service is running. Prevents the CPU from being throttled while the
     * TAK server's keepalive coroutines, socket writes, and mesh packet handlers need to run on a regular cadence.
     * Without this, OEM battery optimizations can pause coroutines for long enough that connected TAK clients
     * (ATAK/iTAK) time out waiting for data, even though the foreground service itself keeps the process alive.
     */
    private var wakeLock: PowerManager.WakeLock? = null

    /** Re-arms [wakeLock] before its timeout can expire. See [startWakeLockRenewal]. */
    private var wakeLockRenewalJob: Job? = null

    companion object {
        fun createIntent(context: Context) = Intent(context, MeshService::class.java)

        val minDeviceVersion = DeviceVersion(DeviceVersion.MIN_FW_VERSION)
        val absoluteMinDeviceVersion = DeviceVersion(DeviceVersion.ABS_MIN_FW_VERSION)

        private const val WAKE_LOCK_TIMEOUT_MS = 30L * 60L * 1_000L // 30 minutes

        /**
         * How often [wakeLock]'s timeout is re-armed. Comfortably inside [WAKE_LOCK_TIMEOUT_MS] so the lock survives a
         * renewal that runs late, which on a loaded main thread it will.
         */
        private const val WAKE_LOCK_RENEW_INTERVAL_MS = 10L * 60L * 1_000L // 10 minutes

        /** Tag for the entries this service writes to the [DiagnosticJournal]. */
        private const val JOURNAL_TAG = "MeshService"

        /**
         * How long [onStartCommand] will keep the service alive waiting for the selected-device address flow to emit a
         * valid value before concluding that no device is genuinely selected. Covers cold-start DataStore load time;
         * only the initial null/blank value is treated as transient.
         */
        private const val DEVICE_ADDRESS_SETTLE_MS = 5_000L
    }

    override fun onCreate() {
        super.onCreate()
        Logger.i { "Creating mesh service" }

        try {
            orchestrator.start()
            isServiceInitialized = true
        } catch (e: IllegalStateException) {
            Logger.e(e) { "MeshService: DI not ready, stopping service" }
            stopSelf()
            return
        }

        // Keep conversation shortcuts published for the whole service lifetime (not only during an Android Auto
        // session) so message notifications can link to them and get Conversations-section treatment on phones.
        conversationShortcutPublisher.startObserving(serviceScope)

        // A journal entry per service creation is what makes a restart visible after the fact: the exported logcat is
        // scoped to the live process, so a service the system killed and recreated overnight leaves no other trace.
        diagnosticJournal.record(JOURNAL_TAG, "service created")
        startJournallingConnectionState()
    }

    /**
     * Records every connection transition to the [DiagnosticJournal].
     *
     * The single most useful thing to know about a night nobody watched: whether the link stayed up, dropped once, or
     * spent the night cycling. Observed here rather than instrumented inside the transport so this stays one Android
     * call site rather than a change threaded through shared code.
     */
    private fun startJournallingConnectionState() {
        serviceScope.launch {
            connectionStateProvider.connectionState.collect { state ->
                diagnosticJournal.record(JOURNAL_TAG, "connection ${state::class.simpleName}")
            }
        }
    }

    @Suppress("ReturnCount")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!isServiceInitialized) {
            // Also a never-reached-foreground path: stop promptly so the pending-start watchdog cannot fire.
            Logger.w { "onStartCommand called but service is not initialized (likely DI failure). Stopping." }
            stopServiceCleanly()
            return START_NOT_STICKY
        }

        // Queue the localized status render asynchronously. startForeground uses the last cached notification, or an
        // immediate application-label fallback, and the renderer updates the same notification ID when it completes.
        connectionManager.updateStatusNotification()
        val notification = androidNotifications.getServiceNotification()

        // Recomputed on every start command, which is load-bearing: MainActivity.onStart() re-issues startService()
        // on each app open, so a service that began in the background with connectedDevice only (location is
        // while-in-use restricted there) upgrades to connectedDevice|location the next time the user opens the app.
        val locationPermitted = hasLocationPermission()
        val requestedServiceType =
            ForegroundStartPolicy.foregroundServiceType(
                hasLocationPermission = locationPermitted,
                appInForeground = isAppInForeground(),
            )

        // The upgrade above only ever runs one way. Left alone, the same recomputation *downgrades* a service that
        // already holds `location` whenever a start command arrives from the background — a boot, a device-address
        // change — silently ending the daily track until the app is next opened.
        val effectiveServiceType =
            ForegroundStartPolicy.retainedForegroundServiceType(
                requestedType = requestedServiceType,
                heldType = heldServiceType,
                hasLocationPermission = locationPermitted,
            )

        // Start foreground FIRST. Android requires startForeground() within ~5s of onStartCommand and before any
        // potentially-blocking work. We never defer this — even when the selected-device address is not yet loaded.
        val grantedServiceType = startForegroundSafely(notification, effectiveServiceType)
        if (grantedServiceType == null) {
            // We were reached via startForegroundService(), so ActivityManager has armed a ~5s watchdog that kills
            // the process with ForegroundServiceDidNotStartInTimeException unless this service either enters the
            // foreground or goes away. We could not enter the foreground, so we must go away — immediately, and
            // without START_STICKY, which would only have the system restart us into the same restricted state.
            Logger.w { "MeshService: could not enter foreground; stopping to release the pending-start watchdog" }
            diagnosticJournal.record(JOURNAL_TAG, "foreground start refused, stopping")
            stopServiceCleanly()
            return START_NOT_STICKY
        }
        heldServiceType = grantedServiceType

        // Conditioned on the type actually granted, not the one requested: a refused `location` is retried as
        // connectedDevice alone, and recording against that would get nothing back and leave an empty track with
        // nothing to show why. Recomputed on every start command, so a service that came up without the type picks
        // recording up on the next app open, on the same path that upgrades the type itself.
        val holdsLocation = ForegroundStartPolicy.holdsLocationAccess(grantedServiceType)
        if (holdsLocation) {
            dailyTrackRecorder.start()
        } else {
            dailyTrackRecorder.stop()
        }

        diagnosticJournal.record(
            JOURNAL_TAG,
            "start command: grantedType=$grantedServiceType requestedType=$requestedServiceType " +
                "locationPermission=$locationPermitted trackRecording=$holdsLocation",
        )

        val address = radioInterfaceService.getDeviceAddress()
        if (isValidDeviceAddress(address)) {
            // Address is already loaded and valid — proceed normally.
            addressWaitJob?.cancel()
            addressWaitJob = null
            acquireWakeLock()
            Logger.i { "MeshService: selected device ready (${address.anonymize}), staying foreground" }
            return START_STICKY
        }

        // Address is currently null/blank/sentinel. This may be a transient state while DataStore emits the persisted
        // value (cold-start race: RadioPrefsImpl.devAddr starts as null until the first DataStore emission). Make no
        // irreversible stopSelf() decision here; wait briefly for the address flow to settle.
        Logger.i { "MeshService: selected address not yet loaded (${address.anonymize}); waiting for address flow" }
        scheduleDeviceAddressResolution()
        return START_STICKY
    }

    /**
     * Waits for [RadioInterfaceService.currentDeviceAddressFlow] to emit a valid device address. Resolves the transient
     * null/blank window at cold start without busy-polling [RadioInterfaceService.getDeviceAddress].
     * - On a valid emission: acquires the wake lock and the service continues as a normal foreground service.
     * - On timeout (no valid address observed): concludes no device is genuinely selected and stops cleanly.
     *
     * Uses [first] with a predicate rather than `drop(1)` so we never skip an already-current valid StateFlow value: if
     * the address arrived between the synchronous [onStartCommand] read and this subscription, [first] returns it
     * immediately instead of waiting the full timeout and spuriously stopping a service that has a valid device.
     */
    private fun scheduleDeviceAddressResolution() {
        addressWaitJob?.cancel()
        addressWaitJob =
            serviceScope.launch {
                val resolved =
                    withTimeoutOrNull(DEVICE_ADDRESS_SETTLE_MS) {
                        radioInterfaceService.currentDeviceAddressFlow.first(::isValidDeviceAddress)
                    }
                if (isValidDeviceAddress(resolved)) {
                    Logger.i { "MeshService: selected device resolved (${resolved.anonymize}) after address-flow wait" }
                    acquireWakeLock()
                } else {
                    Logger.i { "MeshService: no device selected after address flow settled; stopping" }
                    stopServiceCleanly()
                }
            }
    }

    /** Releases everything this service holds and stops it. Safe to call before it ever reached the foreground. */
    private fun stopServiceCleanly() {
        releaseWakeLock()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        try {
            val powerManager = getSystemService(POWER_SERVICE) as PowerManager
            val lock =
                powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Meshtastic::MeshServiceWakeLock").apply {
                    setReferenceCounted(false)
                }
            lock.acquire(WAKE_LOCK_TIMEOUT_MS)
            wakeLock = lock
            Logger.i { "Acquired partial wake lock for mesh service" }
            diagnosticJournal.record(JOURNAL_TAG, "wake lock acquired")
            startWakeLockRenewal()
        } catch (e: SecurityException) {
            Logger.w(e) { "Failed to acquire wake lock — WAKE_LOCK permission missing?" }
            diagnosticJournal.record(JOURNAL_TAG, "wake lock refused: WAKE_LOCK permission missing")
        } catch (e: Exception) {
            Logger.w(e) { "Failed to acquire wake lock" }
            diagnosticJournal.record(JOURNAL_TAG, "wake lock failed: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Keeps [wakeLock] alive for as long as the service is.
     *
     * [acquireWakeLock] takes the lock with a [WAKE_LOCK_TIMEOUT_MS] safety timeout, and nothing used to renew it: the
     * only calls sit on the start-command path, which in practice means "the user opened the app". Half an hour later
     * the platform quietly took the lock back and the CPU was free to sleep — while the radio link depends on a plain
     * `delay(30 s)` heartbeat loop and a 60 s liveness check, neither of which fires on a sleeping CPU. The firmware's
     * idle timer then drops BLE, and the code that would notice and reconnect is asleep as well. That is the shape of
     * "it only works while the app is open", and it is why this loop exists.
     *
     * The timeout is renewed rather than removed. An untimed lock would be simpler, but a leaked one then drains a
     * battery for days, and in the field that is the worse of the two failures. Renewing well inside the timeout keeps
     * the backstop and the link both.
     *
     * The renewal itself is safe from the problem it solves: the loop only has to run while the lock is held, and while
     * it is held the CPU stays awake to run it.
     */
    private fun startWakeLockRenewal() {
        if (wakeLockRenewalJob?.isActive == true) return
        wakeLockRenewalJob =
            serviceScope.launch {
                while (isActive) {
                    delay(WAKE_LOCK_RENEW_INTERVAL_MS)
                    val lock = wakeLock ?: continue
                    try {
                        // Re-acquiring a lock built with setReferenceCounted(false) re-arms its timeout instead of
                        // nesting, so this both extends a held lock and recovers one that already expired.
                        val wasHeld = lock.isHeld
                        lock.acquire(WAKE_LOCK_TIMEOUT_MS)
                        if (!wasHeld) {
                            // Worth its own entry: it means a renewal ran late enough for the lock to lapse, which is
                            // the window where the heartbeat can miss and the link can drop.
                            diagnosticJournal.record(JOURNAL_TAG, "wake lock had lapsed before renewal")
                        }
                    } catch (e: Exception) {
                        Logger.w(e) { "Failed to renew wake lock" }
                        diagnosticJournal.record(JOURNAL_TAG, "wake lock renewal failed: ${e.javaClass.simpleName}")
                    }
                }
            }
    }

    private fun releaseWakeLock() {
        wakeLockRenewalJob?.cancel()
        wakeLockRenewalJob = null
        val lock = wakeLock ?: return
        try {
            if (lock.isHeld) {
                lock.release()
                Logger.i { "Released partial wake lock for mesh service" }
                diagnosticJournal.record(JOURNAL_TAG, "wake lock released")
            }
        } catch (e: Exception) {
            Logger.w(e) { "Failed to release wake lock" }
        } finally {
            wakeLock = null
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        Logger.i { "Mesh service: onTaskRemoved" }
        // Swiping the app away does not stop this service, but it is the moment a user would describe as "I closed the
        // app" — so it is the marker that makes the rest of the journal readable against what they remember doing.
        diagnosticJournal.record(JOURNAL_TAG, "app swiped from recents; service continues")
    }

    // Required by Service — this is a started service (not bound), so always returns null.
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        Logger.i { "Destroying mesh service" }
        // The entry that tells a morning-after reader whether the service was torn down deliberately or simply
        // vanished: a killed process leaves no line here at all, and that absence is itself the finding.
        diagnosticJournal.record(JOURNAL_TAG, "service destroyed")
        heldServiceType = null
        dailyTrackRecorder.stop()
        conversationShortcutPublisher.stopObserving()
        addressWaitJob?.cancel()
        addressWaitJob = null
        serviceScope.cancel()
        releaseWakeLock()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        if (isServiceInitialized) {
            orchestrator.stop()
        }
        super.onDestroy()
    }
}
