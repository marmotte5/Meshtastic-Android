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
@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package org.meshtastic.feature.map.component

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import org.meshtastic.core.resources.Res
import org.meshtastic.core.resources.compass_find_favorite
import org.meshtastic.core.resources.compass_return_to_camp
import org.meshtastic.core.resources.map_daily_track
import org.meshtastic.core.resources.map_filter
import org.meshtastic.core.resources.map_label_camp
import org.meshtastic.core.resources.map_label_coverage
import org.meshtastic.core.resources.map_label_daily_track
import org.meshtastic.core.resources.map_label_filter
import org.meshtastic.core.resources.map_label_find
import org.meshtastic.core.resources.map_label_north
import org.meshtastic.core.resources.map_label_position
import org.meshtastic.core.resources.map_label_refresh
import org.meshtastic.core.resources.orient_north
import org.meshtastic.core.resources.refresh
import org.meshtastic.core.resources.site_planner
import org.meshtastic.core.resources.toggle_my_position
import org.meshtastic.core.ui.icon.CellTower
import org.meshtastic.core.ui.icon.History
import org.meshtastic.core.ui.icon.LocationDisabled
import org.meshtastic.core.ui.icon.MapCompass
import org.meshtastic.core.ui.icon.MeshtasticIcons
import org.meshtastic.core.ui.icon.MyLocation
import org.meshtastic.core.ui.icon.PinDrop
import org.meshtastic.core.ui.icon.Refresh
import org.meshtastic.core.ui.icon.Route
import org.meshtastic.core.ui.icon.Tune
import org.meshtastic.core.ui.theme.StatusColors.StatusBlue
import org.meshtastic.core.ui.theme.StatusColors.StatusRed

/**
 * Shared map controls overlay using [HorizontalFloatingToolbar] for Material 3 Expressive styling. Provides compass,
 * filter button, location tracking button, and optional slots for flavor-specific content (map type selector, layers,
 * refresh).
 *
 * @param onToggleFilterMenu Callback to open/close the filter dropdown.
 * @param filterDropdownContent Composable rendered inside a [Box] alongside the filter button — typically a
 *   `DropdownMenu` with filter options.
 * @param mapTypeContent Optional composable for a map type selector button + dropdown. Google flavor provides map type
 *   and custom tile options; F-Droid provides a tile source selector.
 * @param layersContent Optional composable for a layers management button.
 * @param showRefresh Whether to show a refresh button (e.g., for network map layers).
 * @param isRefreshing Whether a refresh is currently in progress.
 * @param onRefresh Callback when the refresh button is clicked.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Suppress("LongParameterList")
@Composable
fun MapControlsOverlay(
    onToggleFilterMenu: () -> Unit,
    modifier: Modifier = Modifier,
    bearing: Float = 0f,
    onCompassClick: () -> Unit = {},
    followPhoneBearing: Boolean = false,
    filterDropdownContent: @Composable () -> Unit = {},
    mapTypeContent: @Composable () -> Unit = {},
    layersContent: @Composable () -> Unit = {},
    onSitePlannerClick: (() -> Unit)? = null,
    isLocationTrackingEnabled: Boolean = false,
    onToggleLocationTracking: () -> Unit = {},
    showRefresh: Boolean = false,
    isRefreshing: Boolean = false,
    onRefresh: () -> Unit = {},
    onFindFavoriteClick: (() -> Unit)? = null,
    onReturnToCampClick: (() -> Unit)? = null,
    onToggleDailyTrackClick: (() -> Unit)? = null,
    isDailyTrackVisible: Boolean = false,
    showFilter: Boolean = true,
) {
    HorizontalFloatingToolbar(
        expanded = true,
        // Scrollable because the captions widen every control: a fully-populated toolbar no longer fits a narrow
        // screen, and silently clipping the last buttons would hide the ones that matter most.
        modifier = modifier.horizontalScroll(rememberScrollState()),
        colors = FloatingToolbarDefaults.standardFloatingToolbarColors(),
    ) {
        // Compass
        CompassButton(onClick = onCompassClick, bearing = bearing, isFollowing = followPhoneBearing)

        CompassShortcuts(onFindFavoriteClick, onReturnToCampClick)

        // Today's own walk, drawn on demand. Tinted while showing, because a line that is simply absent looks the same
        // as one that has not been switched on.
        onToggleDailyTrackClick?.let { onClick ->
            MapButton(
                icon = MeshtasticIcons.History,
                contentDescription = stringResource(Res.string.map_daily_track),
                label = stringResource(Res.string.map_label_daily_track),
                iconTint = if (isDailyTrackVisible) MaterialTheme.colorScheme.primary else null,
                onClick = onClick,
            )
        }

        // Filter button + dropdown
        if (showFilter) {
            Box {
                MapButton(
                    icon = MeshtasticIcons.Tune,
                    contentDescription = stringResource(Res.string.map_filter),
                    label = stringResource(Res.string.map_label_filter),
                    onClick = onToggleFilterMenu,
                )
                filterDropdownContent()
            }
        }

        // Map type selector (flavor-specific)
        mapTypeContent()

        // Layers button (flavor-specific)
        layersContent()

        // Site Planner coverage estimate (optional; provided by the Google flavor)
        onSitePlannerClick?.let { onClick ->
            MapButton(
                icon = MeshtasticIcons.CellTower,
                contentDescription = stringResource(Res.string.site_planner),
                label = stringResource(Res.string.map_label_coverage),
                onClick = onClick,
            )
        }

        // Refresh button (optional)
        if (showRefresh) {
            if (isRefreshing) {
                Box(modifier = Modifier.padding(8.dp)) {
                    CircularWavyProgressIndicator(modifier = Modifier.size(24.dp))
                }
            } else {
                MapButton(
                    icon = MeshtasticIcons.Refresh,
                    contentDescription = stringResource(Res.string.refresh),
                    label = stringResource(Res.string.map_label_refresh),
                    onClick = onRefresh,
                )
            }
        }

        // Location tracking button
        MapButton(
            icon = if (isLocationTrackingEnabled) MeshtasticIcons.LocationDisabled else MeshtasticIcons.MyLocation,
            contentDescription = stringResource(Res.string.toggle_my_position),
            label = stringResource(Res.string.map_label_position),
            onClick = onToggleLocationTracking,
        )
    }
}

/**
 * The two "point me at something" shortcuts: the favourite node, which moves, and the nearest base camp, which does
 * not.
 *
 * Each appears only when the caller has something to point at — a favourite with a known position, a fix good enough to
 * tell which camp is nearest — so neither is ever a button that does nothing when pressed.
 */
@Composable
private fun CompassShortcuts(onFindFavoriteClick: (() -> Unit)?, onReturnToCampClick: (() -> Unit)?) {
    onFindFavoriteClick?.let { onClick ->
        MapButton(
            icon = MeshtasticIcons.Route,
            contentDescription = stringResource(Res.string.compass_find_favorite),
            label = stringResource(Res.string.map_label_find),
            onClick = onClick,
        )
    }

    // A different icon from the one above on purpose: that shortcut chases someone who moves, this one is a fixed
    // place that is always exactly where it was.
    onReturnToCampClick?.let { onClick ->
        MapButton(
            icon = MeshtasticIcons.PinDrop,
            contentDescription = stringResource(Res.string.compass_return_to_camp),
            label = stringResource(Res.string.map_label_camp),
            onClick = onClick,
        )
    }
}

@Composable
private fun CompassButton(onClick: () -> Unit, bearing: Float, isFollowing: Boolean) {
    // Tint, not `primary` — tinting the icon `primary` painted it the same color as its own primary-colored
    // button background, making the compass disappear while following.
    val iconTint =
        when {
            isFollowing -> MaterialTheme.colorScheme.StatusBlue
            bearing == 0f -> MaterialTheme.colorScheme.StatusRed
            else -> null
        }
    MapButton(
        modifier = Modifier.rotate(-bearing),
        icon = MeshtasticIcons.MapCompass,
        iconTint = iconTint,
        contentDescription = stringResource(Res.string.orient_north),
        label = stringResource(Res.string.map_label_north),
        onClick = onClick,
    )
}
