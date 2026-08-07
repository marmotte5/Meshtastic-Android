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

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.koin.compose.viewmodel.koinViewModel
import org.meshtastic.core.ui.util.PermissionStatus
import org.meshtastic.core.ui.util.rememberLocationPermissionState
import org.meshtastic.core.ui.util.rememberOpenLocationSettings
import org.meshtastic.feature.node.compass.CompassTarget
import org.meshtastic.feature.node.compass.CompassViewModel
import org.meshtastic.feature.node.component.CompassSheetContent
import org.meshtastic.proto.Config

/** The red already used for the latest-position dot, so one colour means "the point you are heading for". */
private val CampTargetColor = Color(0xFFD32F2F)

/** The camp as a compass target. No position report behind it, which is the point — a camp cannot go stale. */
fun Landmark.toCompassTarget(): CompassTarget =
    CompassTarget(name = name, latitude = latitude, longitude = longitude, color = CampTargetColor)

/**
 * Bearing and distance back to [camp], on the same dial the node compass uses.
 *
 * The whole measurement runs off the phone's GPS: the phone supplies where we are, and the camp is a fixed coordinate.
 * Nothing here waits on the mesh, so it works with the radio off, out of range, or flat — which is precisely the
 * situation in which someone needs to be told which way the camp is.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReturnToCampSheet(
    camp: Landmark,
    displayUnits: Config.DisplayConfig.DisplayUnits,
    onDismiss: () -> Unit,
    viewModel: CompassViewModel = koinViewModel(),
) {
    // Keyed on the camp, so if a fix arrives that makes the other camp nearer, the dial re-aims instead of quietly
    // pointing at the one chosen a minute ago.
    LaunchedEffect(camp, displayUnits) { viewModel.start(camp.toCompassTarget(), displayUnits) }
    DisposableEffect(Unit) { onDispose { viewModel.stop() } }

    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val locationPermission = rememberLocationPermissionState()
    val openLocationSettings = rememberOpenLocationSettings()

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState()) {
        CompassSheetContent(
            uiState = uiState,
            onRequestLocationPermission = {
                if (locationPermission.status == PermissionStatus.PERMANENTLY_DENIED) {
                    locationPermission.openAppSettings()
                } else {
                    locationPermission.request()
                }
            },
            onOpenLocationSettings = { openLocationSettings() },
            // Nothing to request: the camp is a typed-in coordinate, so there is no fresher copy of it to go and fetch.
            onRequestPosition = {},
            modifier = Modifier.padding(bottom = 24.dp),
        )
    }
}
