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
package org.meshtastic.feature.map.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Minimum touch target from the Meshtastic design standards (`.skills/design-standards`).
 *
 * Set explicitly rather than inherited: Material's [FilledIconButton] container default is smaller, which left the map
 * controls under the standard. Sized to the 44dp minimum rather than the roomier 48dp because the map toolbar does not
 * scroll — at 48dp a fully-populated toolbar overflows a 360dp-wide screen and buttons get clipped.
 */
private val MapButtonTouchTarget = 44.dp

/** Icon glyph size. Larger than Material's 24dp default so the symbol stays readable at arm's length outdoors. */
private val MapButtonIconSize = 26.dp

/** Caps a caption so one long word cannot stretch the toolbar and push the other controls off screen. */
private val MapButtonLabelMaxWidth = 64.dp

/**
 * A compact icon button used in map control overlays. Uses [FilledIconButton] for a consistent, compact appearance
 * across both Google and F-Droid flavors.
 */
@Composable
fun MapButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    iconTint: Color? = null,
    label: String? = null,
) {
    val button =
        @Composable {
            FilledIconButton(onClick = onClick, modifier = modifier.size(MapButtonTouchTarget)) {
                Icon(
                    imageVector = icon,
                    contentDescription = contentDescription,
                    tint = iconTint ?: IconButtonDefaults.filledIconButtonColors().contentColor,
                    modifier = Modifier.size(MapButtonIconSize),
                )
            }
        }

    if (label == null) {
        button()
        return
    }

    // A visible caption, not just a content description: an icon-only toolbar is unreadable to someone who does not
    // already know the app, which is the case this fork is built for.
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        button()
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = MapButtonLabelMaxWidth),
        )
    }
}
