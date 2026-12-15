package com.tailg.probe

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher

class CarlifeBridgeTest {

    @Test
    fun avcFramingPassThroughAnnexB() {
        val annex3 = byteArrayOf(0, 0, 1, 0x65, 0x11, 0x22)
        assertTrue(AvcFraming.toAnnexB(annex3) === annex3)

        val annex4 = byteArrayOf(0, 0, 0, 1, 0x67, 0x42, 0x00, 0x1F)
        assertTrue(AvcFraming.toAnnexB(annex4) === annex4)
    }

    @Test
    fun avcFramingConvertsMultiNalAvccToAnnexB() {
        val avcc = byteArrayOf(
            0, 0, 0, 3, 0x67, 0x42, 0x10,
            0, 0, 0, 2, 0x68, 0x50,
            0, 0, 0, 2, 0x65, 0x88.toByte(),
        )
        val expected = byteArrayOf(
            0, 0, 0, 1, 0x67, 0x42, 0x10,
            0, 0, 0, 1, 0x68, 0x50,
            0, 0, 0, 1, 0x65, 0x88.toByte(),
        )
        assertArrayEquals(expected, AvcFraming.toAnnexB(avcc))

        val converted = AvcFraming.toAnnexB(avcc)
        assertTrue(AvcFraming.hasNal(converted, 7))
        assertTrue(AvcFraming.hasNal(converted, 8))
        assertTrue(AvcFraming.hasNal(converted, 5))
        assertEquals(false, AvcFraming.hasNal(converted, 1))
        assertArrayEquals(byteArrayOf(0, 0, 0, 1, 0x67, 0x42, 0x10), AvcFraming.parameterSet(converted, 7))
        assertArrayEquals(byteArrayOf(0, 0, 0, 1, 0x68, 0x50), AvcFraming.parameterSet(converted, 8))
        assertNull(AvcFraming.parameterSet(converted, 6))
    }

    @Test
    fun avcFramingExtractsParameterSetsWith3ByteStartCodes() {
        val annex3 = byteArrayOf(
            0, 0, 1, 0x67, 0x4D, 0x40,
            0, 0, 1, 0x68, 0xEE.toByte(),
            0, 0, 1, 0x65, 0x01, 0x02,
        )
        assertTrue(AvcFraming.hasNal(annex3, 7))
        assertTrue(AvcFraming.hasNal(annex3, 8))
        assertTrue(AvcFraming.hasNal(annex3, 5))
        assertArrayEquals(byteArrayOf(0, 0, 1, 0x67, 0x4D, 0x40), AvcFraming.parameterSet(annex3, 7))
        assertArrayEquals(byteArrayOf(0, 0, 1, 0x68, 0xEE.toByte()), AvcFraming.parameterSet(annex3, 8))
    }

    @Test
    fun avcFramingRejectsInvalidPrefix() {
        try {
            AvcFraming.toAnnexB(byteArrayOf(0, 0, 0, 10, 0x65, 0x01))
            fail("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun carlifeHostDiscoveryRequiresVivoCompanionPackage() {
        val onlyLauncher = setOf("com.vivo.carlauncher")
        assertEquals(emptyList<CarlifeHost>(), CarlifeHost.installed { it in onlyLauncher })

        val fullVivoAndXiaomi = setOf("com.vivo.carlauncher", "com.baidu.carlife.vivo", "com.miui.carlink")
        val installed = CarlifeHost.installed { it in fullVivoAndXiaomi }
        assertEquals(listOf(CarlifeHost.XIAOMI, CarlifeHost.VIVO_JOVI), installed)
        assertEquals(CarlifeHost.VIVO_JOVI, CarlifeHost.resolve(CarlifeHost.VIVO_JOVI, installed))
        assertEquals(CarlifeHost.XIAOMI, CarlifeHost.resolve(CarlifeHost.OPPO, installed))
        assertNull(CarlifeHost.resolve(CarlifeHost.OPPO, emptyList()))
    }

    @Test
    fun protoRoundTripAndProofGeneration() {
        val encoded = CarlifeBridge.ProtoWriter()
            .int32(1, 1024)
            .int32(2, 600)
            .bool(3, true)
            .str(4, "2.0;deadbeef")
            .toByteArray()
        assertEquals(1024, CarlifeBridge.ProtoReader.intField(encoded, 1, 0))
        assertEquals(600, CarlifeBridge.ProtoReader.intField(encoded, 2, 0))
        assertTrue(CarlifeBridge.ProtoReader.boolField(encoded, 3))
        assertEquals("2.0;deadbeef", CarlifeBridge.ProtoReader.strField(encoded, 4))

        val proof = CarlifeBridge.expectedProof("OPPO", "FindX8", "35", "0123456789abcdef0123456789abcdef")
        assertEquals(32, proof.length)
        assertEquals(proof, proof.lowercase())
    }

    @Test
    fun fullCarlife20EncryptedHandshakeVideoTouchAndKeyframe() {
        val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        val servers = CarlifeBridge.Channel.entries.associateWith { ServerSocket(0, 1, loopback) }
        val portMap = servers.mapValues { it.value.localPort }

        val videoLatch = CountDownLatch(1)
        val touchLatch = CountDownLatch(3)
        val keyframeLatch = CountDownLatch(1)
        val initLatch = CountDownLatch(1)
        val receivedFrames = mutableListOf<ByteArray>()
        val receivedTouches = mutableListOf<Pair<Int, Pair<Int, Int>>>()
        val serverErrors = mutableListOf<Throwable>()

        val aesKey = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16)
        val expectedVideo = byteArrayOf(0, 0, 0, 1, 0x67, 0x42, 0x00, 0x1E, 0, 0, 0, 1, 0x65, 0x88.toByte())

        val serverThread = Thread {
            val accepted = mutableMapOf<CarlifeBridge.Channel, Socket>()
            try {
                for ((ch, srv) in servers) {
                    srv.soTimeout = 5000
                    accepted[ch] = srv.accept().apply { tcpNoDelay = true }
                }
                val cmdSock = accepted.getValue(CarlifeBridge.Channel.CMD)
                val videoSock = accepted.getValue(CarlifeBridge.Channel.VIDEO)
                val touchSock = accepted.getValue(CarlifeBridge.Channel.TOUCH)
                val cmdIn = cmdSock.getInputStream()
                val cmdOut = cmdSock.getOutputStream()

                // 1. Version negotiation
                val verMsg = readFrame8(cmdIn)
                assertEquals(CarlifeBridge.MSG_HU_PROTOCOL_VERSION, verMsg.first)
                writeFrame8(cmdOut, CarlifeBridge.MSG_MD_PROTOCOL_VERSION_MATCH, CarlifeBridge.ProtoWriter().int32(1, 1).toByteArray())
                writeFrame8(
                    cmdOut,
                    CarlifeBridge.MSG_MD_INFO,
                    CarlifeBridge.ProtoWriter().str(4, "OPPO").str(14, "CPH").str(20, "35").toByteArray(),
                )

                // 2. Identity challenge & MD5 proof
                val challengeMsg = readFrame8(cmdIn)
                assertEquals(CarlifeBridge.MSG_PHONE_CHALLENGE, challengeMsg.first)
                val challengeStr = CarlifeBridge.ProtoReader.strField(challengeMsg.second, 1)!!
                val challengeHex = challengeStr.removePrefix("2.0;")
                val proof = CarlifeBridge.expectedProof("OPPO", "CPH", "35", challengeHex)
                writeFrame8(cmdOut, CarlifeBridge.MSG_MD_AUTHEN_RESPONSE, CarlifeBridge.ProtoWriter().str(1, proof).toByteArray())

                // Verify phone result, receiver info, receiver id, features
                val verifiedMsg = readFrame8(cmdIn)
                assertEquals(CarlifeBridge.MSG_VERIFIED_PHONE_RESULT, verifiedMsg.first)
                assertTrue(CarlifeBridge.ProtoReader.boolField(verifiedMsg.second, 1))
                assertEquals(CarlifeBridge.MSG_HU_INFO, readFrame8(cmdIn).first)
                assertEquals(CarlifeBridge.MSG_RECEIVER_ID, readFrame8(cmdIn).first)
                val featMsg = readFrame8(cmdIn)
                assertEquals(CarlifeBridge.MSG_FEATURES, featMsg.first)

                // 3. RSA-2048 + AES key exchange
                writeFrame8(cmdOut, CarlifeBridge.MSG_MD_PHONE_ELIGIBLE, CarlifeBridge.ProtoWriter().bool(1, true).toByteArray())
                writeFrame8(cmdOut, CarlifeBridge.MSG_MD_START_ENCRYPT, ByteArray(0))

                val rsaMsg = readFrame8(cmdIn)
                assertEquals(CarlifeBridge.MSG_RSA_PUBLIC_KEY, rsaMsg.first)
                val pubBytes = Base64.getDecoder().decode(CarlifeBridge.ProtoReader.strField(rsaMsg.second, 1)!!)
                val pubKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(pubBytes))
                val rsa = Cipher.getInstance("RSA/ECB/PKCS1Padding")
                rsa.init(Cipher.ENCRYPT_MODE, pubKey)
                val wrappedAes = Base64.getEncoder().encodeToString(rsa.doFinal(aesKey))
                writeFrame8(cmdOut, CarlifeBridge.MSG_MD_AES_KEY, CarlifeBridge.ProtoWriter().str(1, wrappedAes).toByteArray())

                // 4. Encrypted ACK + Encrypt Ready + Video Init/Start
                val ackMsg = readFrame8(cmdIn)
                assertEquals(CarlifeBridge.MSG_AES_RECEIVED_ACK, ackMsg.first)
                val ackPlain = CarlifeBridge.aesTransform(aesKey, Cipher.DECRYPT_MODE, ackMsg.second)
                assertEquals(0, ackPlain.size)
                writeFrame8(cmdOut, CarlifeBridge.MSG_MD_ENCRYPT_READY, ByteArray(0))

                val vInitMsg = readFrame8(cmdIn)
                assertEquals(CarlifeBridge.MSG_VIDEO_INIT, vInitMsg.first)
                val vInitPlain = CarlifeBridge.aesTransform(aesKey, Cipher.DECRYPT_MODE, vInitMsg.second)
                assertEquals(1024, CarlifeBridge.ProtoReader.intField(vInitPlain, 1, 0))
                assertEquals(600, CarlifeBridge.ProtoReader.intField(vInitPlain, 2, 0))
                assertEquals(30, CarlifeBridge.ProtoReader.intField(vInitPlain, 3, 0))

                val donePayload = CarlifeBridge.aesTransform(
                    aesKey,
                    Cipher.ENCRYPT_MODE,
                    CarlifeBridge.ProtoWriter().int32(1, 1024).int32(2, 600).int32(3, 30).toByteArray(),
                )
                writeFrame8(cmdOut, CarlifeBridge.MSG_VIDEO_INIT_DONE, donePayload)

                val vStartMsg = readFrame8(cmdIn)
                assertEquals(CarlifeBridge.MSG_VIDEO_START, vStartMsg.first)

                // 5. Touch reader thread on server
                val touchThread = Thread {
                    try {
                        val tIn = touchSock.getInputStream()
                        repeat(3) {
                            val (id, enc) = readFrame8(tIn)
                            val plain = CarlifeBridge.aesTransform(aesKey, Cipher.DECRYPT_MODE, enc)
                            val x = CarlifeBridge.ProtoReader.intField(plain, 1, -1)
                            val y = CarlifeBridge.ProtoReader.intField(plain, 2, -1)
                            receivedTouches.add(id to (x to y))
                            touchLatch.countDown()
                        }
                    } catch (t: Throwable) {
                        serverErrors.add(t)
                    }
                }.apply { start() }

                // 6. Send encrypted video frame
                val encVideo = CarlifeBridge.aesTransform(aesKey, Cipher.ENCRYPT_MODE, expectedVideo)
                writeFrame12(videoSock.getOutputStream(), CarlifeBridge.MSG_VIDEO_FRAME, encVideo)

                // 7. Wait for keyframe request (re-sent encrypted MSG_VIDEO_START)
                val kfMsg = readFrame8(cmdIn)
                if (kfMsg.first == CarlifeBridge.MSG_VIDEO_START) {
                    val kfPlain = CarlifeBridge.aesTransform(aesKey, Cipher.DECRYPT_MODE, kfMsg.second)
                    if (kfPlain.isEmpty()) keyframeLatch.countDown()
                }

                touchThread.join(2000)
            } catch (t: Throwable) {
                serverErrors.add(t)
            } finally {
                accepted.values.forEach { runCatching { it.close() } }
            }
        }
        serverThread.start()

        val bridge = CarlifeBridge(
            reqWidth = 1024,
            reqHeight = 600,
            reqFps = 30,
            callback = object : CarlifeBridge.Callback {
                override fun onState(state: String) {}
                override fun onVideoInit(width: Int, height: Int, fps: Int) {
                    if (width == 1024 && height == 600 && fps == 30) initLatch.countDown()
                }
                override fun onH264Frame(nalu: ByteArray) {
                    receivedFrames.add(nalu)
                    videoLatch.countDown()
                }
            },
            ensureServer = null,
            host = "127.0.0.1",
            ports = portMap,
        )

        try {
            bridge.start()
            assertTrue("Video init timed out", initLatch.await(5, TimeUnit.SECONDS))
            assertTrue("Video frame timed out", videoLatch.await(5, TimeUnit.SECONDS))
            assertTrue(bridge.isEncryptionOn())
            assertTrue(bridge.isVideoStarted())
            assertEquals(1, receivedFrames.size)
            assertArrayEquals(expectedVideo, receivedFrames[0])

            bridge.sendTouch(0, 100, 200)
            bridge.sendTouch(2, 150, 250)
            bridge.sendTouch(1, 2000, 900) // clamped to 1023, 599
            assertTrue("Touch frames timed out", touchLatch.await(5, TimeUnit.SECONDS))
            assertEquals(
                listOf(
                    CarlifeBridge.MSG_TOUCH_DOWN to (100 to 200),
                    CarlifeBridge.MSG_TOUCH_MOVE to (150 to 250),
                    CarlifeBridge.MSG_TOUCH_UP to (1023 to 599),
                ),
                receivedTouches,
            )

            assertTrue(bridge.requestKeyframe())
            assertTrue("Keyframe request timed out", keyframeLatch.await(5, TimeUnit.SECONDS))
            assertTrue("Server errors: $serverErrors", serverErrors.isEmpty())
        } finally {
            bridge.stop()
            servers.values.forEach { runCatching { it.close() } }
            serverThread.join(2000)
        }
    }

    private fun readFrame8(input: InputStream): Pair<Int, ByteArray> {
        val head = ByteArray(8)
        readFully(input, head, 8)
        val len = ((head[0].toInt() and 0xFF) shl 8) or (head[1].toInt() and 0xFF)
        val id = ((head[4].toInt() and 0xFF) shl 24) or
            ((head[5].toInt() and 0xFF) shl 16) or
            ((head[6].toInt() and 0xFF) shl 8) or
            (head[7].toInt() and 0xFF)
        val body = ByteArray(len)
        if (len > 0) readFully(input, body, len)
        return id to body
    }

    private fun writeFrame8(out: OutputStream, id: Int, body: ByteArray) {
        val pkt = ByteArray(8 + body.size)
        pkt[0] = ((body.size ushr 8) and 0xFF).toByte()
        pkt[1] = (body.size and 0xFF).toByte()
        pkt[4] = ((id ushr 24) and 0xFF).toByte()
        pkt[5] = ((id ushr 16) and 0xFF).toByte()
        pkt[6] = ((id ushr 8) and 0xFF).toByte()
        pkt[7] = (id and 0xFF).toByte()
        System.arraycopy(body, 0, pkt, 8, body.size)
        out.write(pkt)
        out.flush()
    }

    private fun writeFrame12(out: OutputStream, id: Int, body: ByteArray) {
        val pkt = ByteArray(12 + body.size)
        pkt[0] = ((body.size ushr 24) and 0xFF).toByte()
        pkt[1] = ((body.size ushr 16) and 0xFF).toByte()
        pkt[2] = ((body.size ushr 8) and 0xFF).toByte()
        pkt[3] = (body.size and 0xFF).toByte()
        pkt[8] = ((id ushr 24) and 0xFF).toByte()
        pkt[9] = ((id ushr 16) and 0xFF).toByte()
        pkt[10] = ((id ushr 8) and 0xFF).toByte()
        pkt[11] = (id and 0xFF).toByte()
        System.arraycopy(body, 0, pkt, 12, body.size)
        out.write(pkt)
        out.flush()
    }

    private fun readFully(input: InputStream, buf: ByteArray, len: Int) {
        var off = 0
        while (off < len) {
            val r = input.read(buf, off, len - off)
            if (r < 0) throw EOFException("Truncated")
            off += r
        }
    }
}
