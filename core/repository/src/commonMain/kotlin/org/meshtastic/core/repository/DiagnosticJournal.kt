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
package org.meshtastic.core.repository

/**
 * A small, durable record of what the service did while nobody was watching.
 *
 * Exists because the app's own logcat cannot answer that question. The export runs `logcat -d --pid=<current process>`,
 * so everything written by a process the system has since killed and restarted is simply gone — and a field report of
 * "it stops working when I close the app" is exactly the case where the process did not survive. A capture that only
 * begins when the app is opened can never show why it was needed.
 *
 * Deliberately coarse: this is not a second log. It records state changes worth reconstructing hours later — connection
 * transitions, wake-lock lifetime, foreground-service types, GPS fixes taken and refused — and nothing that happens
 * more than a few times a minute. Entries are cheap to write and are dropped rather than retried on failure, because a
 * diagnostic that can stall the thing it is diagnosing is worse than no diagnostic.
 *
 * Never records coordinates or any other PII. The whole point is a file the user can hand to a stranger.
 */
interface DiagnosticJournal {

    /** Records one event. Returns immediately; the write happens off the caller's thread. */
    fun record(tag: String, message: String)

    /** The whole journal, oldest first, ready to append to a bug report. Empty when nothing has been recorded. */
    suspend fun read(): String
}

/** Used where journalling is not wired (desktop, tests) so call sites never need a null check. */
object NoopDiagnosticJournal : DiagnosticJournal {
    override fun record(tag: String, message: String) = Unit

    override suspend fun read(): String = ""
}
