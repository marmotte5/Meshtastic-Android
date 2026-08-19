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
package org.meshtastic.feature.node.compass

import kotlinx.coroutines.flow.Flow

/**
 * A fix from the phone's own receiver.
 *
 * [accuracyMeters] is the 68% horizontal radius the platform reports, or null on the rare provider that supplies none.
 * Carried rather than dropped because it is what lets this fix be weighed against the node's — see
 * [org.meshtastic.core.model.fusePositions] — and because "unknown" and "poor" have to stay distinguishable to do that.
 */
data class PhoneLocation(
    val latitude: Double,
    val longitude: Double,
    val altitude: Double,
    val timeMillis: Long,
    val accuracyMeters: Float? = null,
)

data class PhoneLocationState(
    val permissionGranted: Boolean,
    val providerEnabled: Boolean,
    val location: PhoneLocation? = null,
) {
    val hasFix: Boolean
        get() = location != null
}

interface PhoneLocationProvider {
    fun locationUpdates(): Flow<PhoneLocationState>
}
