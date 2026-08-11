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

import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Covers the day's track on disk: what survives a restart, and what gets thrown away when the day turns over.
 *
 * The wipe is the part worth pinning. It happens on read, keyed on the day of the fix that triggered it, precisely so
 * there is no alarm to schedule and nothing to miss if the phone was off at midnight — which means the only thing
 * standing between the walker and yesterday's line drawn over today's is this filter.
 */
class DailyTrackStoreTest {

    private val directory: File = Files.createTempDirectory("daily-track").toFile()
    private val file = File(directory, "today.csv")
    private val store = DailyTrackStore(file)

    /** Fixed rather than the system default, so the test says the same thing in Cayenne and in Paris. */
    private val zone: ZoneId = ZoneId.of("America/Cayenne")

    private val today = LocalDate.of(2026, 8, 13)
    private val yesterday = today.minusDays(1)

    @AfterTest
    fun cleanUp() {
        directory.deleteRecursively()
    }

    private fun at(day: LocalDate, hour: Int, minute: Int = 0): Long =
        LocalDateTime.of(day, java.time.LocalTime.of(hour, minute)).atZone(zone).toInstant().toEpochMilli()

    private fun point(day: LocalDate, hour: Int, latitude: Double = 4.54, longitude: Double = -52.15) =
        TrackPoint(at(day, hour), latitude, longitude)

    @Test
    fun `a point survives being written and read back`() {
        val recorded = point(today, hour = 9)
        store.append(recorded)

        assertEquals(listOf(recorded), store.read(today, zone))
    }

    @Test
    fun `points come back in the order they were walked`() {
        val morning = point(today, hour = 7)
        val midday = point(today, hour = 12)
        val evening = point(today, hour = 18)
        listOf(morning, midday, evening).forEach(store::append)

        assertEquals(listOf(morning, midday, evening), store.read(today, zone))
    }

    @Test
    fun `yesterday's walk is dropped on the first read of a new day`() {
        listOf(point(yesterday, hour = 8), point(yesterday, hour = 17)).forEach(store::append)
        val thisMorning = point(today, hour = 8)
        store.append(thisMorning)

        assertEquals(listOf(thisMorning), store.read(today, zone))
    }

    @Test
    fun `dropping yesterday rewrites the file rather than only filtering the result`() {
        store.append(point(yesterday, hour = 8))
        store.read(today, zone)

        // Otherwise the file grows for the whole trip and every read pays for every previous day.
        assertEquals("", file.readText())
    }

    @Test
    fun `a day with nothing recorded reads as empty, not as an error`() {
        assertEquals(emptyList(), store.read(today, zone))
        assertTrue(store.read(today, zone).isEmpty())
    }

    @Test
    fun `one corrupt line does not cost the rest of the day`() {
        val before = point(today, hour = 9)
        val after = point(today, hour = 11)
        store.append(before)
        file.appendText("this is not a fix\n")
        store.append(after)

        // A half-written line is what a process killed mid-append leaves behind; losing the walk either side of it
        // would be a far worse outcome than losing the one point.
        assertEquals(listOf(before, after), store.read(today, zone))
    }

    @Test
    fun `a point just before local midnight still belongs to that day`() {
        // The zone matters: 23:30 in Cayenne is already the next day in UTC, and filtering on the wrong one would
        // silently discard the last half-hour of every evening's walk.
        val lateEvening = point(today, hour = 23)
        store.append(lateEvening)

        assertEquals(listOf(lateEvening), store.read(today, zone))
        assertEquals(today, lateEvening.dayIn(zone))
    }

    @Test
    fun `coordinates survive the round trip precisely enough to draw`() {
        val precise = TrackPoint(at(today, hour = 10), latitude = 4.5442561, longitude = -52.1527539)
        store.append(precise)

        val readBack = store.read(today, zone).single()
        assertEquals(precise.latitude, readBack.latitude, 1e-9)
        assertEquals(precise.longitude, readBack.longitude, 1e-9)
    }

    @Test
    fun `a negative longitude survives, since every point on this trip has one`() {
        assertEquals(TrackPoint(1L, 4.5, -52.1), parseTrackLine(formatTrackLine(TrackPoint(1L, 4.5, -52.1))))
    }

    @Test
    fun `a fix too vague to place someone is not recorded`() {
        // What a phone indoors, or under closed canopy, keeps answering: a confident-looking position that the receiver
        // itself admits could be a hundred metres out. Drawn as a track it does not read as uncertainty, it reads as
        // someone having been somewhere they never went.
        assertFalse(isUsableFix(hasAccuracy = true, accuracyMeters = 120f))
        assertFalse(isUsableFix(hasAccuracy = true, accuracyMeters = 51f))
    }

    @Test
    fun `an ordinary fix under canopy is kept`() {
        assertTrue(isUsableFix(hasAccuracy = true, accuracyMeters = 8f))
        assertTrue(isUsableFix(hasAccuracy = true, accuracyMeters = 50f))
    }

    @Test
    fun `a fix that reports no accuracy at all is kept`() {
        // Unknown is not the same as bad: refusing these would silently discard every fix from a provider that does
        // not supply an estimate, which is worse than accepting the occasional poor one.
        assertTrue(isUsableFix(hasAccuracy = false, accuracyMeters = 0f))
    }

    @Test
    fun `re-reading the same day is stable and keeps the file intact`() {
        // The recorder re-reads on every service start, and the app re-issues one on every open. A read that quietly
        // consumed or reordered the day's points would show a different line each time the map was opened.
        val walked = listOf(point(today, hour = 7), point(today, hour = 9), point(today, hour = 15))
        walked.forEach(store::append)

        assertEquals(walked, store.read(today, zone))
        assertEquals(walked, store.read(today, zone))
        assertEquals(walked, store.read(today, zone))
    }
}
