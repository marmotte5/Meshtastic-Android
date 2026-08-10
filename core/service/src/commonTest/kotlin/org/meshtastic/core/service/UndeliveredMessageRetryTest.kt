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

import dev.mokkery.MockMode
import dev.mokkery.answering.returns
import dev.mokkery.every
import dev.mokkery.everySuspend
import dev.mokkery.matcher.any
import dev.mokkery.mock
import dev.mokkery.resetCalls
import dev.mokkery.verify
import dev.mokkery.verify.VerifyMode.Companion.exactly
import dev.mokkery.verifySuspend
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.ByteString.Companion.encodeUtf8
import org.meshtastic.core.model.DataPacket
import org.meshtastic.core.model.MessageStatus
import org.meshtastic.core.model.Node
import org.meshtastic.core.repository.MeshWorkerManager
import org.meshtastic.core.repository.NodeRepository
import org.meshtastic.core.repository.PacketRepository
import org.meshtastic.proto.PortNum
import org.meshtastic.proto.User
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class UndeliveredMessageRetryTest {

    private val nodeRepository: NodeRepository = mock(MockMode.autofill)
    private val packetRepository: PacketRepository = mock(MockMode.autofill)
    private val workerManager: MeshWorkerManager = mock(MockMode.autofill)

    private val nodeDb = MutableStateFlow<Map<Int, Node>>(emptyMap())

    /** Test clock the tests advance by hand, so retry spacing is asserted rather than waited out. */
    private var currentMillis = START_MILLIS
    private val clock =
        object : Clock {
            override fun now(): Instant = Instant.fromEpochMilliseconds(currentMillis)
        }

    private fun retry() = UndeliveredMessageRetry(nodeRepository, packetRepository, workerManager, clock)

    private fun favourite(num: Int, lastHeard: Int, id: String = "!node$num") =
        Node(num = num, user = User(id = id), lastHeard = lastHeard, isFavorite = true)

    private fun failedMessage(id: Int, to: String, sentMillis: Long = START_MILLIS) = DataPacket(
        to = to,
        bytes = "coucou".encodeUtf8(),
        dataType = PortNum.TEXT_MESSAGE_APP.value,
        time = sentMillis,
        id = id,
        status = MessageStatus.ERROR,
    )

    /**
     * Starts a watcher on [backgroundScope] — the watcher collects for as long as its scope lives, so launching it on
     * the test scope itself would leave `runTest` waiting forever for a coroutine that is designed never to finish.
     */
    private fun TestScope.startWatching(): UndeliveredMessageRetry {
        every { nodeRepository.nodeDBbyNum } returns nodeDb
        return retry().also {
            it.start(backgroundScope)
            runCurrent()
        }
    }

    @Test
    fun `resends a failed message once the recipient is heard again`() = runTest(UnconfinedTestDispatcher()) {
        val message = failedMessage(id = 42, to = "!node7")
        everySuspend { packetRepository.getUndeliveredPackets(any()) } returns listOf(message)

        startWatching()
        nodeDb.value = mapOf(7 to favourite(num = 7, lastHeard = 1_000))
        runCurrent()

        verifySuspend(exactly(1)) { packetRepository.updateMessageStatus(message, MessageStatus.QUEUED) }
        verify(exactly(1)) { workerManager.enqueueSendMessage(42) }
    }

    @Test
    fun `leaves messages for other recipients alone`() = runTest(UnconfinedTestDispatcher()) {
        everySuspend { packetRepository.getUndeliveredPackets(any()) } returns
            listOf(failedMessage(id = 42, to = "!somebodyelse"))

        startWatching()
        nodeDb.value = mapOf(7 to favourite(num = 7, lastHeard = 1_000))
        runCurrent()

        verify(exactly(0)) { workerManager.enqueueSendMessage(any()) }
    }

    @Test
    fun `does not resend again while the retry interval has not elapsed`() = runTest(UnconfinedTestDispatcher()) {
        everySuspend { packetRepository.getUndeliveredPackets(any()) } returns
            listOf(failedMessage(id = 42, to = "!node7"))

        startWatching()
        nodeDb.value = mapOf(7 to favourite(num = 7, lastHeard = 1_000))
        runCurrent()
        resetCalls(workerManager)

        // The node keeps being heard, which is exactly the flapping case the interval floor exists to absorb.
        currentMillis += RETRY_INTERVAL_MILLIS - 1
        nodeDb.value = mapOf(7 to favourite(num = 7, lastHeard = 2_000))
        runCurrent()

        verify(exactly(0)) { workerManager.enqueueSendMessage(any()) }
    }

    @Test
    fun `resends again once the retry interval has elapsed`() = runTest(UnconfinedTestDispatcher()) {
        everySuspend { packetRepository.getUndeliveredPackets(any()) } returns
            listOf(failedMessage(id = 42, to = "!node7"))

        startWatching()
        nodeDb.value = mapOf(7 to favourite(num = 7, lastHeard = 1_000))
        runCurrent()
        resetCalls(workerManager)

        currentMillis += RETRY_INTERVAL_MILLIS
        nodeDb.value = mapOf(7 to favourite(num = 7, lastHeard = 2_000))
        runCurrent()

        verify(exactly(1)) { workerManager.enqueueSendMessage(42) }
    }

    @Test
    fun `retries indefinitely rather than giving up after a fixed number of attempts`() =
        runTest(UnconfinedTestDispatcher()) {
            everySuspend { packetRepository.getUndeliveredPackets(any()) } returns
                listOf(failedMessage(id = 42, to = "!node7"))

            startWatching()
            var lastHeard = 1_000
            repeat(TOTAL_ATTEMPTS) {
                nodeDb.value = mapOf(7 to favourite(num = 7, lastHeard = lastHeard))
                runCurrent()
                currentMillis += RETRY_INTERVAL_MILLIS
                lastHeard += 1_000
            }

            verify(exactly(TOTAL_ATTEMPTS)) { workerManager.enqueueSendMessage(42) }
        }

    @Test
    fun `ignores a node map that re-emits without the node actually being heard again`() =
        runTest(UnconfinedTestDispatcher()) {
            everySuspend { packetRepository.getUndeliveredPackets(any()) } returns
                listOf(failedMessage(id = 42, to = "!node7"))

            startWatching()
            nodeDb.value = mapOf(7 to favourite(num = 7, lastHeard = 1_000))
            runCurrent()
            resetCalls(packetRepository)

            // Same lastHeard, so nothing new arrived from the node — an unrelated field changed elsewhere.
            currentMillis += RETRY_INTERVAL_MILLIS
            nodeDb.value = mapOf(7 to favourite(num = 7, lastHeard = 1_000, id = "!node7"))
            runCurrent()

            verifySuspend(exactly(0)) { packetRepository.getUndeliveredPackets(any()) }
        }

    @Test
    fun `ignores nodes that are not favourites`() = runTest(UnconfinedTestDispatcher()) {
        everySuspend { packetRepository.getUndeliveredPackets(any()) } returns
            listOf(failedMessage(id = 42, to = "!node7"))

        startWatching()
        nodeDb.value = mapOf(7 to favourite(num = 7, lastHeard = 1_000).copy(isFavorite = false))
        runCurrent()

        verify(exactly(0)) { workerManager.enqueueSendMessage(any()) }
    }

    @Test
    fun `waits before disturbing a message the mesh may still be delivering`() = runTest(UnconfinedTestDispatcher()) {
        // In flight, sent moments ago: the firmware's own retransmits deserve a chance first.
        val inFlight =
            failedMessage(id = 42, to = "!node7").apply {
                status = MessageStatus.ENROUTE
                time = currentMillis
            }
        everySuspend { packetRepository.getUndeliveredPackets(any()) } returns listOf(inFlight)

        startWatching()
        nodeDb.value = mapOf(7 to favourite(num = 7, lastHeard = 1_000))
        runCurrent()

        verify(exactly(0)) { workerManager.enqueueSendMessage(any()) }
    }

    @Test
    fun `resends a message left in flight long enough to count as lost`() = runTest(UnconfinedTestDispatcher()) {
        val stranded =
            failedMessage(id = 42, to = "!node7").apply {
                status = MessageStatus.ENROUTE
                time = currentMillis - STALE_ENROUTE_MILLIS
            }
        everySuspend { packetRepository.getUndeliveredPackets(any()) } returns listOf(stranded)

        startWatching()
        nodeDb.value = mapOf(7 to favourite(num = 7, lastHeard = 1_000))
        runCurrent()

        verify(exactly(1)) { workerManager.enqueueSendMessage(42) }
    }

    @Test
    fun `leaves a freshly queued message to the send worker`() = runTest(UnconfinedTestDispatcher()) {
        // Just handed to the worker: stepping in now would only replace the work it is already doing.
        val justQueued =
            failedMessage(id = 42, to = "!node7").apply {
                status = MessageStatus.QUEUED
                time = currentMillis
            }
        everySuspend { packetRepository.getUndeliveredPackets(any()) } returns listOf(justQueued)

        startWatching()
        nodeDb.value = mapOf(7 to favourite(num = 7, lastHeard = 1_000))
        runCurrent()

        verify(exactly(0)) { workerManager.enqueueSendMessage(any()) }
    }

    @Test
    fun `resends a message still queued long after the worker should have sent it`() =
        runTest(UnconfinedTestDispatcher()) {
            // The state SendMessageWorker leaves behind on every failure, including the ordinary one of the radio
            // being disconnected. Its own retry backs off to hours, so without this the message can outlast the
            // recipient coming back into range — the exact moment this whole class exists to act on.
            val stuck =
                failedMessage(id = 42, to = "!node7").apply {
                    status = MessageStatus.QUEUED
                    time = currentMillis - STALE_QUEUED_MILLIS
                }
            everySuspend { packetRepository.getUndeliveredPackets(any()) } returns listOf(stuck)

            startWatching()
            nodeDb.value = mapOf(7 to favourite(num = 7, lastHeard = 1_000))
            runCurrent()

            verify(exactly(1)) { workerManager.enqueueSendMessage(42) }
        }

    @Test
    fun `sweeps on the first node map so opening the app next to someone flushes what is owed`() =
        runTest(UnconfinedTestDispatcher()) {
            val message = failedMessage(id = 42, to = "!node7")
            everySuspend { packetRepository.getUndeliveredPackets(any()) } returns listOf(message)
            // The favourite is already audible before the watcher ever starts, so no advance will follow.
            nodeDb.value = mapOf(7 to favourite(num = 7, lastHeard = 1_000))

            startWatching()

            verify(exactly(1)) { workerManager.enqueueSendMessage(42) }
        }

    @Test
    fun `keeps the original packet id so a duplicate can be recognised by the recipient`() =
        runTest(UnconfinedTestDispatcher()) {
            val message = failedMessage(id = 42, to = "!node7")
            everySuspend { packetRepository.getUndeliveredPackets(any()) } returns listOf(message)

            startWatching()
            nodeDb.value = mapOf(7 to favourite(num = 7, lastHeard = 1_000))
            runCurrent()

            assertEquals(42, message.id)
            verify(exactly(1)) { workerManager.enqueueSendMessage(42) }
        }

    @Test
    fun `sweeping for one favourite does not reset the retry clock of another`() = runTest(UnconfinedTestDispatcher()) {
        val toAlice = failedMessage(id = 42, to = "!node7")
        val toBob = failedMessage(id = 43, to = "!node8")
        everySuspend { packetRepository.getUndeliveredPackets(any()) } returns listOf(toAlice, toBob)

        startWatching()
        nodeDb.value = mapOf(7 to favourite(num = 7, lastHeard = 1_000), 8 to favourite(num = 8, lastHeard = 1_000))
        runCurrent()
        resetCalls(workerManager)

        // Alice is heard again shortly after. Bob's message must keep the attempt time it already had, rather
        // than be forgotten and become due again the moment Bob resurfaces.
        currentMillis += 60_000
        nodeDb.value = mapOf(7 to favourite(num = 7, lastHeard = 2_000), 8 to favourite(num = 8, lastHeard = 1_000))
        runCurrent()

        currentMillis += 60_000
        nodeDb.value = mapOf(7 to favourite(num = 7, lastHeard = 2_000), 8 to favourite(num = 8, lastHeard = 2_000))
        runCurrent()

        verify(exactly(0)) { workerManager.enqueueSendMessage(43) }
    }

    @Test
    fun `stops asking about messages too old to still be worth delivering`() = runTest(UnconfinedTestDispatcher()) {
        everySuspend { packetRepository.getUndeliveredPackets(any()) } returns emptyList()

        startWatching()
        nodeDb.value = mapOf(7 to favourite(num = 7, lastHeard = 1_000))
        runCurrent()

        verifySuspend(exactly(1)) { packetRepository.getUndeliveredPackets(currentMillis - GIVE_UP_AFTER_MILLIS) }
    }

    private companion object {
        const val START_MILLIS = 1_700_000_000_000L
        const val GIVE_UP_AFTER_MILLIS = 7L * 24 * 60 * 60 * 1000
        const val RETRY_INTERVAL_MILLIS = 30L * 60 * 1000
        const val STALE_ENROUTE_MILLIS = 30L * 60 * 1000
        const val STALE_QUEUED_MILLIS = 30L * 60 * 1000

        /** Comfortably past any plausible fixed retry cap, which is the point of the test. */
        const val TOTAL_ATTEMPTS = 12
    }
}
