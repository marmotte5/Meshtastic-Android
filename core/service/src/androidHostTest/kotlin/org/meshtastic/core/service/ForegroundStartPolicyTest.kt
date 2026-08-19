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

import android.content.pm.ServiceInfo
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Rules for [ForegroundStartPolicy].
 *
 * These cases encode the two platform gates that produced the 2.8.0 foreground-service failures: the Android 12+
 * background-start restriction, and the Android 14+ while-in-use restriction on the `location` service type.
 */
class ForegroundStartPolicyTest {

    private companion object {
        const val ANDROID_10 = 29
        const val ANDROID_11 = 30
        const val ANDROID_12 = 31
        const val ANDROID_13 = 33
        const val ANDROID_14 = 34
        const val ANDROID_17 = 37

        const val CONNECTED_DEVICE = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        const val LOCATION = ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION

        /** Platform levels that enforce the background foreground-service-start restriction. */
        val RESTRICTED_LEVELS = listOf(ANDROID_12, ANDROID_13, ANDROID_14, ANDROID_17)
    }

    // region background-start restriction

    @Test
    fun `before Android 12 every trigger may start in the background`() {
        ServiceStartTrigger.entries.forEach { trigger ->
            assertTrue(
                ForegroundStartPolicy.isForegroundStartAllowed(trigger, appInForeground = false, sdkInt = ANDROID_11),
                "$trigger should be allowed pre-Android-12",
            )
        }
    }

    @Test
    fun `a user-visible start is allowed on every platform`() {
        RESTRICTED_LEVELS.forEach { sdk ->
            assertTrue(
                ForegroundStartPolicy.isForegroundStartAllowed(
                    ServiceStartTrigger.UserInterface,
                    appInForeground = true,
                    sdkInt = sdk,
                ),
                "UserInterface should be allowed on API $sdk",
            )
        }
    }

    @Test
    fun `boot completed keeps its exemption even though the process is not yet visible`() {
        RESTRICTED_LEVELS.forEach { sdk ->
            assertTrue(
                ForegroundStartPolicy.isForegroundStartAllowed(
                    ServiceStartTrigger.BootCompleted,
                    appInForeground = false,
                    sdkInt = sdk,
                ),
                "BootCompleted should be allowed on API $sdk",
            )
        }
    }

    @Test
    fun `a backgrounded device-address change is refused`() {
        RESTRICTED_LEVELS.forEach { sdk ->
            assertFalse(
                ForegroundStartPolicy.isForegroundStartAllowed(
                    ServiceStartTrigger.DeviceAddressChanged,
                    appInForeground = false,
                    sdkInt = sdk,
                ),
                "DeviceAddressChanged should be refused while backgrounded on API $sdk",
            )
        }
    }

    @Test
    fun `a device-address change while the app is visible is allowed`() {
        RESTRICTED_LEVELS.forEach { sdk ->
            assertTrue(
                ForegroundStartPolicy.isForegroundStartAllowed(
                    ServiceStartTrigger.DeviceAddressChanged,
                    appInForeground = true,
                    sdkInt = sdk,
                ),
                "DeviceAddressChanged should be allowed while visible on API $sdk",
            )
        }
    }

    // endregion

    // region service type selection

    @Test
    fun `no service type is claimed before Android 10`() {
        assertEquals(
            0,
            ForegroundStartPolicy.foregroundServiceType(
                hasLocationPermission = true,
                appInForeground = true,
                sdkInt = 28,
            ),
        )
    }

    @Test
    fun `connectedDevice alone is claimed without location permission`() {
        assertEquals(
            CONNECTED_DEVICE,
            ForegroundStartPolicy.foregroundServiceType(
                hasLocationPermission = false,
                appInForeground = true,
                sdkInt = ANDROID_17,
            ),
        )
    }

    @Test
    fun `location is claimed in the background before Android 14`() {
        listOf(ANDROID_10, ANDROID_12, ANDROID_13).forEach { sdk ->
            assertEquals(
                CONNECTED_DEVICE or LOCATION,
                ForegroundStartPolicy.foregroundServiceType(
                    hasLocationPermission = true,
                    appInForeground = false,
                    sdkInt = sdk,
                ),
                "location should still be claimable in the background on API $sdk",
            )
        }
    }

    @Test
    fun `location is dropped for a background start from Android 14`() {
        // The app does not declare ACCESS_BACKGROUND_LOCATION, so claiming the location type here would throw
        // SecurityException and take the whole foreground start with it.
        listOf(ANDROID_14, ANDROID_17).forEach { sdk ->
            assertEquals(
                CONNECTED_DEVICE,
                ForegroundStartPolicy.foregroundServiceType(
                    hasLocationPermission = true,
                    appInForeground = false,
                    sdkInt = sdk,
                ),
                "location must be dropped for a background start on API $sdk",
            )
        }
    }

    @Test
    fun `location is claimed for a foreground start on Android 14 and later`() {
        listOf(ANDROID_14, ANDROID_17).forEach { sdk ->
            assertEquals(
                CONNECTED_DEVICE or LOCATION,
                ForegroundStartPolicy.foregroundServiceType(
                    hasLocationPermission = true,
                    appInForeground = true,
                    sdkInt = sdk,
                ),
                "location should be claimable while visible on API $sdk",
            )
        }
    }

    @Test
    fun `connectedDevice is always claimed when types are supported`() {
        listOf(ANDROID_10, ANDROID_12, ANDROID_13, ANDROID_14, ANDROID_17).forEach { sdk ->
            listOf(true, false).forEach { hasLocation ->
                listOf(true, false).forEach { visible ->
                    val types =
                        ForegroundStartPolicy.foregroundServiceType(
                            hasLocationPermission = hasLocation,
                            appInForeground = visible,
                            sdkInt = sdk,
                        )
                    assertEquals(
                        CONNECTED_DEVICE,
                        types and CONNECTED_DEVICE,
                        "connectedDevice missing on API $sdk (location=$hasLocation, visible=$visible)",
                    )
                }
            }
        }
    }

    // endregion

    // region fallback type

    @Test
    fun `the fallback type is connectedDevice only`() {
        assertEquals(CONNECTED_DEVICE, ForegroundStartPolicy.fallbackForegroundServiceType(sdkInt = ANDROID_17))
        assertEquals(0, ForegroundStartPolicy.fallbackForegroundServiceType(sdkInt = 28))
    }

    @Test
    fun `the fallback never claims a while-in-use restricted type`() {
        listOf(ANDROID_10, ANDROID_12, ANDROID_14, ANDROID_17).forEach { sdk ->
            val fallback = ForegroundStartPolicy.fallbackForegroundServiceType(sdkInt = sdk)
            assertEquals(0, fallback and LOCATION, "fallback must not include location on API $sdk")
        }
    }

    // endregion

    /**
     * The invariant behind the crash: any start the policy permits must also be startable with the types the policy
     * hands out. A permitted background start that still asks for `location` on Android 14+ would throw
     * `SecurityException` inside the service, which is exactly the failure this policy exists to prevent.
     */
    @Test
    fun `a permitted background start never asks for a while-in-use restricted type`() {
        RESTRICTED_LEVELS.forEach { sdk ->
            ServiceStartTrigger.entries
                .filter { ForegroundStartPolicy.isForegroundStartAllowed(it, appInForeground = false, sdkInt = sdk) }
                .forEach { trigger ->
                    val types =
                        ForegroundStartPolicy.foregroundServiceType(
                            hasLocationPermission = true,
                            appInForeground = false,
                            sdkInt = sdk,
                        )
                    if (sdk >= ANDROID_14) {
                        assertEquals(
                            0,
                            types and LOCATION,
                            "$trigger on API $sdk is permitted in the background but claims location",
                        )
                    }
                }
        }
    }

    @Test
    fun `background location work is gated on actually holding the type`() {
        // The gate that decides whether the daily track records at all. A service that fell back to connectedDevice —
        // which is what every background start does from Android 14 — would otherwise run the recorder against a
        // location API that returns nothing, and leave an empty track with no sign of why.
        assertTrue(ForegroundStartPolicy.holdsLocationAccess(CONNECTED_DEVICE or LOCATION, sdkInt = ANDROID_14))
        assertFalse(ForegroundStartPolicy.holdsLocationAccess(CONNECTED_DEVICE, sdkInt = ANDROID_14))
    }

    @Test
    fun `before service types existed there was nothing to hold`() {
        // Pre-Android 10 there is no type and no background-location restriction either, so refusing here would turn
        // the feature off on the oldest phones for a rule that does not apply to them.
        assertTrue(ForegroundStartPolicy.holdsLocationAccess(foregroundServiceType = 0, sdkInt = ANDROID_10 - 1))
    }

    @Test
    fun `the fallback type never grants location access`() {
        // The hole this closes: a refused `location` is retried as connectedDevice alone, so a caller that went on to
        // check the type it *asked* for would start background location work it was just denied. Whatever the fallback
        // is, the gate must refuse it.
        RESTRICTED_LEVELS.forEach { sdk ->
            assertFalse(
                ForegroundStartPolicy.holdsLocationAccess(
                    ForegroundStartPolicy.fallbackForegroundServiceType(sdk),
                    sdkInt = sdk,
                ),
                "the fallback on API $sdk is treated as holding location",
            )
        }
    }

    @Test
    fun `a background start command cannot take location away from a service already holding it`() {
        // The field failure this closes: the phone is rebooted mid-trip, BootCompleteReceiver starts the service while
        // nothing is on screen, and the recomputed type is connectedDevice alone. Passing that to startForeground()
        // does not merely decline to add `location` — it strips it from a service that legally held it, and the day's
        // track silently stops until someone opens the app.
        val held =
            ForegroundStartPolicy.foregroundServiceType(
                hasLocationPermission = true,
                appInForeground = true,
                sdkInt = ANDROID_14,
            )
        val requestedFromBackground =
            ForegroundStartPolicy.foregroundServiceType(
                hasLocationPermission = true,
                appInForeground = false,
                sdkInt = ANDROID_14,
            )
        assertFalse(ForegroundStartPolicy.holdsLocationAccess(requestedFromBackground, sdkInt = ANDROID_14))

        val retained =
            ForegroundStartPolicy.retainedForegroundServiceType(
                requestedType = requestedFromBackground,
                heldType = held,
                hasLocationPermission = true,
            )

        assertTrue(ForegroundStartPolicy.holdsLocationAccess(retained, sdkInt = ANDROID_14))
    }

    @Test
    fun `a revoked location permission is not retained`() {
        // Holding a type is not a licence to go on claiming it after the user takes the permission away.
        val held = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION

        val retained =
            ForegroundStartPolicy.retainedForegroundServiceType(
                requestedType = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
                heldType = held,
                hasLocationPermission = false,
            )

        assertFalse(ForegroundStartPolicy.holdsLocationAccess(retained, sdkInt = ANDROID_14))
    }

    @Test
    fun `a service that has never reached the foreground asks for exactly what the policy allows`() {
        val requested = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE

        assertEquals(
            requested,
            ForegroundStartPolicy.retainedForegroundServiceType(
                requestedType = requested,
                heldType = null,
                hasLocationPermission = true,
            ),
        )
    }

    @Test
    fun `retention never invents a type that was not already held`() {
        // connectedDevice is additive-safe, but `location` must only ever come from a start that was granted it.
        val retained =
            ForegroundStartPolicy.retainedForegroundServiceType(
                requestedType = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
                heldType = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
                hasLocationPermission = true,
            )

        assertFalse(ForegroundStartPolicy.holdsLocationAccess(retained, sdkInt = ANDROID_14))
    }

    @Test
    fun `what the policy claims is what the gate accepts`() {
        // The two functions must agree, or the recorder runs exactly when it cannot work.
        listOf(ANDROID_10, ANDROID_12, ANDROID_13, ANDROID_14, ANDROID_17).forEach { sdk ->
            listOf(true, false).forEach { inForeground ->
                val claimed =
                    ForegroundStartPolicy.foregroundServiceType(
                        hasLocationPermission = true,
                        appInForeground = inForeground,
                        sdkInt = sdk,
                    )
                assertEquals(
                    sdk < ANDROID_14 || inForeground,
                    ForegroundStartPolicy.holdsLocationAccess(claimed, sdkInt = sdk),
                    "API $sdk, foreground=$inForeground",
                )
            }
        }
    }
}
