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

import android.content.Context
import co.touchlab.kermit.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.koin.core.annotation.Single
import org.meshtastic.core.di.CoroutineDispatchers
import org.meshtastic.core.repository.DiagnosticJournal
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * One journal line, in the same shape as an `adb logcat -v time` line so the two halves of an exported report read as
 * one timeline rather than two clocks the reader has to reconcile.
 *
 * Newlines in [message] are collapsed: a line-per-event file stops being one when an event spans several, and the
 * rotation arithmetic below counts lines it can find the end of.
 */
internal fun formatJournalLine(timeMillis: Long, tag: String, message: String, zone: ZoneId): String {
    val stamp = LINE_TIMESTAMP.withZone(zone).format(Instant.ofEpochMilli(timeMillis))
    return "$stamp $tag: ${message.replace('\n', ' ').replace('\r', ' ')}"
}

private val LINE_TIMESTAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS")

/**
 * Whether appending [incomingBytes] should first roll the current file aside.
 *
 * Rolling rather than truncating keeps roughly one full file of history available at all times: truncation at the cap
 * would routinely throw away the hours immediately before whatever the user is reporting.
 */
internal fun shouldRotate(currentBytes: Long, incomingBytes: Int, maxBytes: Long): Boolean =
    currentBytes > 0 && currentBytes + incomingBytes > maxBytes

@Single
class AndroidDiagnosticJournal(context: Context, private val dispatchers: CoroutineDispatchers) : DiagnosticJournal {

    private val directory = File(context.filesDir, DIRECTORY)
    private val current = File(directory, CURRENT_FILE)
    private val previous = File(directory, PREVIOUS_FILE)

    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)

    /** Serialises appends against each other and against the rotation and the read. */
    private val mutex = Mutex()

    override fun record(tag: String, message: String) {
        // The timestamp is taken here rather than in the coroutine: the write is queued behind a mutex and an IO
        // dispatcher, and an event stamped when it was finally written rather than when it happened would misreport
        // exactly the stalls this file exists to expose.
        val line = formatJournalLine(System.currentTimeMillis(), tag, message, ZoneId.systemDefault())
        Logger.withTag(tag).i { message }
        scope.launch { mutex.withLock { append(line) } }
    }

    override suspend fun read(): String = withContext(dispatchers.io) {
        mutex.withLock {
            val older = previous.readTextOrEmpty()
            val newer = current.readTextOrEmpty()
            (older + newer).ifBlank { "" }
        }
    }

    private fun append(line: String) {
        runCatching {
            directory.mkdirs()
            if (shouldRotate(current.length(), line.length + 1, MAX_BYTES)) {
                previous.delete()
                current.renameTo(previous)
            }
            current.appendText(line + "\n")
        }
            .onFailure {
                // Deliberately not journalled: a failing journal that tries to record its own failure is a loop.
                Logger.withTag(TAG).e(it) { "Could not append to the diagnostic journal" }
            }
    }

    private fun File.readTextOrEmpty(): String = runCatching { readText() }.getOrDefault("")

    private companion object {
        const val TAG = "DiagnosticJournal"
        const val DIRECTORY = "diagnostics"
        const val CURRENT_FILE = "journal.log"
        const val PREVIOUS_FILE = "journal.previous.log"

        /**
         * 256 KB per file, so two files hold roughly a week of the cadence this journal is written at while staying
         * small enough to paste into a bug report.
         */
        const val MAX_BYTES = 256L * 1024L
    }
}
