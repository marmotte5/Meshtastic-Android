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

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CoroutineScope
import org.koin.core.annotation.Single
import org.meshtastic.core.common.util.handledLaunch
import org.meshtastic.core.common.util.safeCatching
import org.meshtastic.core.model.DataPacket
import org.meshtastic.core.model.MessageStatus
import org.meshtastic.core.model.Node
import org.meshtastic.core.repository.MeshWorkerManager
import org.meshtastic.core.repository.NodeRepository
import org.meshtastic.core.repository.PacketRepository
import kotlin.time.Clock

/**
 * Resends direct messages a favourite never received, once that favourite is back within reach.
 *
 * The existing send path already survives the phone losing its own radio: `SendMessageWorker` retries until the packet
 * is handed over. What nothing retried before is the leg after that — the packet leaves your radio, the recipient is
 * over a ridge, and the message simply fails. On a walk where two people separate for hours that is the common case,
 * not the rare one, and the only recovery was noticing the red icon and pressing resend by hand.
 *
 * Rather than poll, this watches for the recipient becoming audible again. A node's `lastHeard` advances whenever
 * anything at all arrives from it, so an advance is the mesh confirming a path exists right now — the one moment a
 * resend is actually likely to land.
 *
 * Retries are unbounded by design. A message that matters does not stop mattering because it failed five times, and the
 * [RETRY_INTERVAL_MILLIS] floor keeps the cost to a couple of packets an hour even in the worst case.
 *
 * Scoped to favourites so the mesh at large cannot enlist this into replaying traffic at every node it hears.
 */
@Single
class UndeliveredMessageRetry(
    private val nodeRepository: NodeRepository,
    private val packetRepository: PacketRepository,
    private val workerManager: MeshWorkerManager,
    private val clock: Clock,
) {

    /**
     * When each packet was last pushed back onto the send queue, keyed by packet id.
     *
     * Deliberately in memory rather than in the database: persisting it would buy only the suppression of one early
     * attempt after a restart, and would cost a schema migration on a table that already carries the message history
     * this fork's users cannot afford to lose.
     */
    private val lastAttemptMillis = mutableMapOf<Int, Long>()

    /** Last `lastHeard` observed per favourite, so an advance can be told from a mere re-emission of the node map. */
    private var lastHeardByNode = emptyMap<Int, Int>()

    /**
     * Starts watching for favourites coming back into range. Cancelled with [scope], so it lives exactly as long as the
     * mesh service does.
     */
    fun start(scope: CoroutineScope) {
        scope.handledLaunch {
            nodeRepository.nodeDBbyNum.collect { nodeDb ->
                val heardNow = nodeDb.values.filter(Node::isFavorite).associate { it.num to it.lastHeard }
                // First emission has no baseline, so every favourite already audible counts as having just arrived.
                // That is the intent: opening the app next to someone should flush anything still owed to them.
                val reappeared = heardNow.filter { (num, lastHeard) -> lastHeard > (lastHeardByNode[num] ?: 0) }
                lastHeardByNode = heardNow
                if (reappeared.isNotEmpty()) {
                    val recipients = reappeared.keys.mapNotNull { nodeDb[it]?.user?.id }.toSet()
                    safeCatching { resendTo(recipients) }
                        .onFailure { Logger.e(it) { "Undelivered-message sweep failed" } }
                }
            }
        }
    }

    private suspend fun resendTo(recipientIds: Set<String>) {
        if (recipientIds.isEmpty()) return

        val timestamp = clock.now().toEpochMilliseconds()
        val pending = packetRepository.getUndeliveredPackets(sentSince = timestamp - GIVE_UP_AFTER_MILLIS)
        // Drop bookkeeping for anything since delivered or deleted, so a long walk cannot grow this map without
        // bound. Deliberately scoped to every pending message rather than this recipient's: narrowing it would let a
        // sweep for one favourite wipe the retry clock on messages still owed to the other, and resend them early.
        lastAttemptMillis.keys.retainAll(pending.mapTo(mutableSetOf()) { it.id })

        pending.filter { it.to in recipientIds && it.isDueForRetry(timestamp) }.forEach { resend(it, timestamp) }
    }

    private fun DataPacket.isDueForRetry(timestamp: Long): Boolean = when {
        // Never assigned an id, so it never reached the radio; the send path still owns it.
        id == 0 -> false

        // Still marked in flight: give the mesh its own retransmits a chance before piling on.
        status == MessageStatus.ENROUTE && timestamp - time < STALE_ENROUTE_MILLIS -> false

        // Recently queued: the send worker is presumably still on it, and stepping in now would replace its work
        // for no reason. Older than that, the worker has either failed and backed off — its backoff reaches hours —
        // or lost the message entirely, and re-enqueuing is the only thing that moves it.
        status == MessageStatus.QUEUED && timestamp - time < STALE_QUEUED_MILLIS -> false

        else -> timestamp - (lastAttemptMillis[id] ?: 0L) >= RETRY_INTERVAL_MILLIS
    }

    private suspend fun resend(packet: DataPacket, timestamp: Long) {
        lastAttemptMillis[packet.id] = timestamp
        // Reuses the original packet id rather than minting a new one. Mesh nodes discard ids they have already seen,
        // so if the message did arrive and only its acknowledgement was lost, the recipient silently ignores this copy
        // instead of showing the message twice.
        packetRepository.updateMessageStatus(packet, MessageStatus.QUEUED)
        workerManager.enqueueSendMessage(packet.id)
        Logger.i { "Requeued undelivered message ${packet.id} after recipient reappeared" }
    }

    private companion object {
        /**
         * Shortest gap between two attempts at the same message.
         *
         * Long enough that a node flickering in and out of range cannot turn into a burst of transmissions, which on a
         * slow LoRa preset would eat airtime both radios need for everything else.
         */
        const val RETRY_INTERVAL_MILLIS = 30L * 60 * 1000

        /**
         * How old a message may get before it stops being retried.
         *
         * The retry count is unbounded, but the calendar is not: a week in, a message has been overtaken by whatever
         * was said face to face since, and delivering it would confuse more than it helps. Keeping a bound also stops
         * this sweep — which runs every time a favourite is heard from — from walking the whole message history.
         */
        const val GIVE_UP_AFTER_MILLIS = 7L * 24 * 60 * 60 * 1000

        /** How long a message may sit in flight before it is treated as lost rather than merely slow. */
        const val STALE_ENROUTE_MILLIS = 30L * 60 * 1000

        /**
         * How long a message may sit queued for the radio before this steps in.
         *
         * Re-enqueuing is cheap and safe — the work is unique per packet id and replaces itself — but doing it while
         * the send worker is legitimately mid-attempt would only reset its progress, so freshly queued messages are
         * left alone.
         */
        const val STALE_QUEUED_MILLIS = 30L * 60 * 1000
    }
}
