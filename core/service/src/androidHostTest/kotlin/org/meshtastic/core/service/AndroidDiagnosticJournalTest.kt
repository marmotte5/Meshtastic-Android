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

import org.junit.Test
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Formatting and rotation rules for the durable journal that survives the process the logcat is scoped to. */
class AndroidDiagnosticJournalTest {

    private val utc = ZoneId.of("UTC")

    @Test
    fun `a line reads like the logcat it will be pasted next to`() {
        // Matching `logcat -v time` is not cosmetic: the export carries both, and a reader correlating a dropped
        // connection against a wake-lock lapse should not have to reconcile two timestamp formats to do it.
        val line =
            formatJournalLine(timeMillis = 1_755_598_399_683L, tag = "MeshService", message = "hello", zone = utc)

        assertEquals("08-19 10:13:19.683 MeshService: hello", line)
    }

    @Test
    fun `a multi-line message stays on one line`() {
        // One event per line is what makes the file greppable and the rotation arithmetic honest; an exception message
        // with embedded newlines would otherwise silently become several events.
        val line = formatJournalLine(0L, "T", "first\nsecond\r\nthird", utc)

        assertFalse(line.drop(1).contains('\n'), line)
        assertTrue(line.endsWith("first second  third"), line)
    }

    @Test
    fun `an empty file is never rotated`() {
        // Rotating before the first write would leave both files empty and throw away nothing useful, but it would
        // also make the very first entry of a session land in the "previous" file.
        assertFalse(shouldRotate(currentBytes = 0, incomingBytes = 100, maxBytes = 50))
    }

    @Test
    fun `a file rotates only once the incoming line would take it past the cap`() {
        assertFalse(shouldRotate(currentBytes = 40, incomingBytes = 10, maxBytes = 50))
        assertTrue(shouldRotate(currentBytes = 41, incomingBytes = 10, maxBytes = 50))
    }

    @Test
    fun `a single line larger than the whole cap still rotates rather than looping`() {
        assertTrue(shouldRotate(currentBytes = 1, incomingBytes = 5_000, maxBytes = 50))
    }
}
