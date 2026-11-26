package com.shilapi.xcertplay.transport

import com.shilapi.xcertplay.iap2.body.Iap2BodyReader
import com.shilapi.xcertplay.iap2.message.Iap2ControlMessages
import com.shilapi.xcertplay.iap2.session.Iap2Session
import com.shilapi.xcertplay.iap2.wire.Iap2CsmFramer
import com.shilapi.xcertplay.iap2.wire.Iap2Frame
import com.shilapi.xcertplay.iap2.wire.Iap2ParameterList
import com.shilapi.xcertplay.mfi.Iap2MfiAuthenticationClient
import com.shilapi.xcertplay.mfi.MfiAuthenticator
import com.shilapi.xcertplay.orchestration.CarPlayController
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Iap2BootstrapArtworkSubscriptionTest {
    @Test
    fun startNowPlayingUpdatesOmitsArtworkFieldOnlyWhenDisabledAndPreservesDefaultBytes() {
        val defaultFrame = Iap2ControlMessages.startNowPlayingUpdates()
        val withArtwork = Iap2ControlMessages.startNowPlayingUpdates(includeArtwork = true)
        val withoutArtwork = Iap2ControlMessages.startNowPlayingUpdates(includeArtwork = false)

        assertEquals(0x5000, defaultFrame.messageId)
        assertEquals(0x5000, withoutArtwork.messageId)
        assertArrayEquals(defaultFrame.payload, withArtwork.payload)

        val defaultGroups = Iap2BodyReader.of(defaultFrame).list()
        assertEquals(listOf(1, 4, 6, 12, 26), groupFieldIds(defaultGroups, 0))
        assertEquals(listOf(0, 1, 7), groupFieldIds(defaultGroups, 1))

        val withoutArtworkGroups = Iap2BodyReader.of(withoutArtwork).list()
        assertEquals(listOf(1, 4, 6, 12), groupFieldIds(withoutArtworkGroups, 0))
        assertEquals(listOf(0, 1, 7), groupFieldIds(withoutArtworkGroups, 1))
    }

    @Test
    fun subscriptionsKeepAllFiveFramesInOrderAndOnlyToggleNowPlayingArtwork() {
        val fullControl = Iap2ControlMessages.subscriptions()
        val bootstrapControl = Iap2ControlMessages.subscriptions(includeNowPlayingArtwork = false)
        val fullWired = Iap2WiredControlClient.subscriptions()
        val bootstrapWired = Iap2WiredControlClient.subscriptions(includeNowPlayingArtwork = false)

        val expectedIds = listOf(0x5000, 0x5200, 0xae00, 0x4157, 0x4154)
        assertEquals(expectedIds, fullControl.map(Iap2Frame::messageId))
        assertEquals(expectedIds, bootstrapControl.map(Iap2Frame::messageId))
        assertEquals(expectedIds, fullWired.map(Iap2Frame::messageId))
        assertEquals(expectedIds, bootstrapWired.map(Iap2Frame::messageId))

        assertArrayEquals(fullControl[0].payload, fullWired[0].payload)
        assertArrayEquals(bootstrapControl[0].payload, bootstrapWired[0].payload)
        assertFalse(26 in groupFieldIds(Iap2BodyReader.of(bootstrapWired[0]).list(), 0))
        assertTrue(26 in groupFieldIds(Iap2BodyReader.of(fullWired[0]).list(), 0))
        for (i in 1 until expectedIds.size) {
            assertArrayEquals(fullControl[i].payload, bootstrapControl[i].payload)
            assertArrayEquals(fullWired[i].payload, bootstrapWired[i].payload)
        }
    }

    @Test
    fun wirelessControlClientEmitsFiveSubscriptionsHonoringIncludeNowPlayingArtwork() {
        val withoutArtwork = runWirelessSubscriptions(includeNowPlayingArtwork = false)
        assertEquals(listOf(0x5000, 0x5200, 0xae00, 0x4157, 0x4154), withoutArtwork.map(Iap2Frame::messageId))
        assertEquals(listOf(1, 4, 6, 12), groupFieldIds(Iap2BodyReader.of(withoutArtwork[0]).list(), 0))
        assertEquals(listOf(0, 1, 7), groupFieldIds(Iap2BodyReader.of(withoutArtwork[0]).list(), 1))

        val withArtwork = runWirelessSubscriptions(includeNowPlayingArtwork = true)
        assertEquals(listOf(0x5000, 0x5200, 0xae00, 0x4157, 0x4154), withArtwork.map(Iap2Frame::messageId))
        assertEquals(listOf(1, 4, 6, 12, 26), groupFieldIds(Iap2BodyReader.of(withArtwork[0]).list(), 0))
        assertEquals(listOf(0, 1, 7), groupFieldIds(Iap2BodyReader.of(withArtwork[0]).list(), 1))
    }

    @Test
    fun carPlayControllerDisablesNowPlayingArtworkOnlyForBluetoothBootstrap() {
        assertFalse(CarPlayController.wirelessLinkIncludesNowPlayingArtwork(Iap2WirelessLinkRole.BLUETOOTH_BOOTSTRAP))
        assertTrue(CarPlayController.wirelessLinkIncludesNowPlayingArtwork(Iap2WirelessLinkRole.RUNTIME_TUNNEL))
    }

    private fun runWirelessSubscriptions(includeNowPlayingArtwork: Boolean): List<Iap2Frame> {
        val (clientStream, peerStream) = inMemoryDuplexPair()
        val clientSession = Iap2Session.openTunnel(clientStream, traceContext = "test-client")
        val receivedSubscriptions = mutableListOf<Iap2Frame>()
        val allFiveReceived = CountDownLatch(1)
        val clientDone = CountDownLatch(1)
        var peerError: Throwable? = null
        val peerThread = thread(name = "iap2-test-peer") {
            try {
                val framer = Iap2CsmFramer()
                var phoneSeq = 1
                var clientSynSeq: Int? = null
                var identified = false
                val buffer = mutableListOf<Byte>()

                fun readNextLinkPacket(): Pair<Int, ByteArray> {
                    while (true) {
                        while (buffer.size >= 2 && !(buffer[0] == 0xff.toByte() && buffer[1] == 0x5a.toByte())) {
                            buffer.removeAt(0)
                        }
                        if (buffer.size >= 9) {
                            val length = ((buffer[2].toInt() and 0xff) shl 8) or (buffer[3].toInt() and 0xff)
                            if (buffer.size >= length) {
                                val raw = ByteArray(length) { buffer.removeAt(0) }
                                val control = raw[4].toInt() and 0xff
                                return control to raw
                            }
                        }
                        val chunk = peerStream.recv(4096, 3_000) ?: error("Timed out waiting for iAP2 bytes")
                        if (chunk.isEmpty()) error("Unexpected EOF from client")
                        chunk.forEach(buffer::add)
                    }
                }

                // 1. Wait for accessory SYN packet and answer with zero-ACK SYN+ACK.
                while (clientSynSeq == null) {
                    val (control, raw) = readNextLinkPacket()
                    if (control == 0x80) clientSynSeq = raw[5].toInt() and 0xff
                }
                val sync = Iap2LinkEngine.SynchronizationPayload(
                    maxOutgoing = 8,
                    maxLength = 4096,
                    retransmissionTimeoutMillis = 0,
                    acknowledgementTimeoutMillis = 0,
                    maxRetransmissions = 0,
                    maxAcknowledgements = 0,
                    sessions = listOf(
                        Iap2LinkEngine.SessionDescriptor(Iap2LinkEngine.CONTROL_SESSION_ID, 0, 2),
                    ),
                )
                peerStream.send(linkPacket(0xc0, phoneSeq, clientSynSeq!!, 0, sync.encode()))

                fun sendCsm(messageId: Int) {
                    phoneSeq = (phoneSeq + 1) and 0xff
                    val csm = Iap2CsmFramer.encodeFrame(messageId, ByteArray(0))
                    peerStream.send(linkPacket(0x40, phoneSeq, clientSynSeq!!, Iap2LinkEngine.CONTROL_SESSION_ID, csm))
                }

                // 2. Drive identification -> MFi -> capture the 5 subscription frames.
                sendCsm(Iap2IdentificationClient.START_IDENTIFICATION)
                while (receivedSubscriptions.size < 5) {
                    val (control, raw) = readNextLinkPacket()
                    if (control != 0x40 || raw.size <= 10) continue
                    val sessionId = raw[7].toInt() and 0xff
                    if (sessionId != Iap2LinkEngine.CONTROL_SESSION_ID) continue
                    val csmBytes = raw.copyOfRange(9, raw.size - 1)
                    for (frame in framer.offer(csmBytes)) {
                        if (!identified) {
                            assertEquals(Iap2IdentificationClient.IDENTIFICATION_INFORMATION, frame.messageId)
                            identified = true
                            sendCsm(Iap2IdentificationClient.IDENTIFICATION_ACCEPTED)
                            sendCsm(0xaa05)
                        } else {
                            receivedSubscriptions += frame
                        }
                    }
                }
                allFiveReceived.countDown()
                assertTrue(clientDone.await(3_000, TimeUnit.MILLISECONDS))
            } catch (t: Throwable) {
                peerError = t
            } finally {
                allFiveReceived.countDown()
                peerStream.close()
            }
        }

        val mfi = Iap2MfiAuthenticationClient(object : MfiAuthenticator {
            override fun protocolMajor(): Int = 2
            override fun readCertificate(maximumOutputLength: Int): ByteArray = byteArrayOf(1, 2, 3, 4)
            override fun signChallenge(challenge: ByteArray): ByteArray = byteArrayOf(5, 6, 7, 8)
        })
        val identification = Iap2IdentificationConfig(
            name = "DiPlay",
            modelIdentifier = "DiPlay",
            manufacturer = "BYD",
            serialNumber = "test",
            firmwareVersion = "1",
            hardwareVersion = "1",
            carPlayUsbInterfaceNumber = 3,
            wireless = Iap2WirelessIdentification("AA:BB:CC:DD:EE:FF", "DiPlay"),
        )
        val endpoint = Iap2WirelessCarPlayEndpoint(
            ssid = "DiPlay",
            passphrase = "password123",
            channel = 36,
            security = Iap2WirelessSecurity.WPA_WPA2,
            ipAddresses = listOf("192.168.49.1"),
            airPlayPort = 7000,
            deviceIdentifier = "02:00:00:00:00:02",
            publicKey = "00".repeat(32),
            sourceVersion = "1.0",
        )
        try {
            val result = Iap2WirelessControlClient(clientSession, mfi).run(
                identification = identification,
                endpoint = endpoint,
                timeoutMillis = 500,
                onReady = {
                    assertTrue(allFiveReceived.await(3_000, TimeUnit.MILLISECONDS))
                },
                includeNowPlayingArtwork = includeNowPlayingArtwork,
            )
            assertEquals(Iap2WirelessControlStage.SUBSCRIBED, result.stage)
            assertEquals(Iap2WirelessControlTerminal.TIMED_OUT, result.terminal)
        } finally {
            clientDone.countDown()
            clientSession.close()
            peerThread.join(3_000)
        }
        peerError?.let { throw AssertionError("Peer thread failed", it) }
        return receivedSubscriptions
    }

    private fun linkPacket(
        control: Int,
        sequence: Int,
        acknowledgement: Int,
        sessionId: Int,
        payload: ByteArray,
    ): ByteArray {
        val length = 10 + payload.size
        val header = byteArrayOf(
            0xff.toByte(), 0x5a, (length ushr 8).toByte(), length.toByte(),
            control.toByte(), sequence.toByte(), acknowledgement.toByte(), sessionId.toByte(), 0,
        )
        header[8] = checksum(header.copyOf(8)).toByte()
        return header + payload + checksum(payload).toByte()
    }

    private fun checksum(bytes: ByteArray): Int = (0 - bytes.sumOf { it.toInt() and 0xff }) and 0xff

    private fun groupFieldIds(
        groups: List<com.shilapi.xcertplay.iap2.wire.Iap2Parameter>,
        groupId: Int,
    ): List<Int> = Iap2ParameterList.parse(groups.single { it.id == groupId }.payload).asList().map { it.id }

    private fun inMemoryDuplexPair(): Pair<BlockingDuplexByteStream, BlockingDuplexByteStream> {
        val aToB = LinkedBlockingQueue<ByteArray>()
        val bToA = LinkedBlockingQueue<ByteArray>()
        val closed = AtomicBoolean(false)
        fun endpoint(
            outbound: LinkedBlockingQueue<ByteArray>,
            inbound: LinkedBlockingQueue<ByteArray>,
        ) = object : BlockingDuplexByteStream {
            override fun send(data: ByteArray) {
                if (!closed.get() && data.isNotEmpty()) outbound.offer(data.copyOf())
            }

            override fun recv(maxBytes: Int, timeoutMillis: Long): ByteArray? {
                val chunk = inbound.poll(timeoutMillis.coerceAtLeast(1), TimeUnit.MILLISECONDS)
                if (chunk == null) return if (closed.get()) ByteArray(0) else null
                return chunk
            }

            override fun close() {
                if (closed.compareAndSet(false, true)) {
                    aToB.offer(ByteArray(0))
                    bToA.offer(ByteArray(0))
                }
            }
        }
        return endpoint(aToB, bToA) to endpoint(bToA, aToB)
    }
}
