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

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Covers importing the offline archive, whose one hard requirement is that a failure costs nothing.
 *
 * The archive is several hundred megabytes and the phone may be short of space, so a copy that dies halfway is a
 * realistic outcome rather than a theoretical one — and it happens at home, days before there is any way to fix it.
 */
class OfflineMapImportTest {

    private val directory: File = Files.createTempDirectory("offline-map").toFile()
    private val destination = File(directory, "offline.mbtiles")
    private val staging = File(directory, "offline.mbtiles.part")

    @AfterTest
    fun cleanUp() {
        directory.deleteRecursively()
    }

    /** A stream that yields [breakAfter] bytes and then fails, standing in for a disk filling up mid-copy. */
    private fun failingStream(breakAfter: Int): InputStream = object : InputStream() {
        private var served = 0

        override fun read(): Int {
            if (served++ >= breakAfter) throw IOException("No space left on device")
            return 'x'.code
        }
    }

    @Test
    fun `a successful import lands the whole archive`() {
        val result = copyThroughStaging(destination, staging) { ByteArrayInputStream("tiles".toByteArray()) }

        assertEquals(destination, assertNotNull(result))
        assertEquals("tiles", destination.readText())
    }

    @Test
    fun `a failed import leaves the previous archive intact`() {
        destination.writeText("the map we already had")

        val result = copyThroughStaging(destination, staging) { failingStream(breakAfter = 8) }

        // The point of the whole exercise. Writing straight to the destination truncates it before the first byte
        // arrives, so this assertion fails without the staging step.
        assertNull(result)
        assertEquals("the map we already had", destination.readText())
    }

    @Test
    fun `a failed import leaves no half-written file behind`() {
        assertNull(copyThroughStaging(destination, staging) { failingStream(breakAfter = 8) })

        assertFalse(staging.exists(), "the partial copy was left on disk")
        assertFalse(destination.exists(), "a partial copy was passed off as the archive")
    }

    @Test
    fun `an unreadable source is a failure, not an empty archive`() {
        // What a revoked or bad content:// URI looks like: openInputStream returns null rather than throwing.
        assertNull(copyThroughStaging(destination, staging) { null })
        assertFalse(destination.exists())
    }

    @Test
    fun `importing again replaces the archive in place`() {
        destination.writeText("old")

        assertNotNull(copyThroughStaging(destination, staging) { ByteArrayInputStream("new".toByteArray()) })

        assertEquals("new", destination.readText())
        assertTrue(destination.exists())
        assertFalse(staging.exists())
    }
}
