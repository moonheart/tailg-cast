package com.tailg.probe

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.ArrayDeque
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * CarLife 2.0 Head-Unit (HU) TCP bridge (127.0.0.1:7240/8240/9240/9241/9242/9340/9440).
 * Implements full CarLife 2.0 handshake (version negotiation -> MD5 identity challenge ->
 * RSA-2048 / AES-ECB content encryption -> video init/start -> H.264 pass-through,
 * MEDIA/TTS audio decoding callbacks, encrypted touch with MOVE backpressure, and
 * keyframe re-request) while preserving automatic reconnect behavior.
 */
class CarlifeBridge internal constructor(
    private val reqWidth: Int,
    private val reqHeight: Int,
    private val reqFps: Int,
    private val callback: Callback,
    private val ensureServer: (() -> Unit)? = null,
    private val host: String = LOCALHOST,
    private val ports: Map<Channel, Int> = DEFAULT_PORTS,
) {
    @JvmOverloads
    constructor(
        reqWidth: Int,
        reqHeight: Int,
        reqFps: Int,
        callback: Callback,
        ensureServer: (() -> Unit)? = null,
    ) : this(reqWidth, reqHeight, reqFps, callback, ensureServer, LOCALHOST, DEFAULT_PORTS)

    interface Callback {
        fun onState(state: String)
        fun onH264Frame(nalu: ByteArray)
        fun onVideoInit(width: Int, height: Int, fps: Int) {}
        fun onAudioFormat(navigation: Boolean, rate: Int, channels: Int, format: Int) {}
        fun onAudioFrame(navigation: Boolean, data: ByteArray, aac: Boolean) {}
        fun onAudioStopped(navigation: Boolean, pause: Boolean) {}
    }

    enum class Channel(val defaultPort: Int, val headerSize: Int) {
        CMD(7240, 8),
        VIDEO(8240, 12),
        MEDIA(9240, 12),
        TTS(9241, 12),
        VR(9242, 12),
        TOUCH(9340, 8),
        DATA(9440, 8);

        fun shortHeader(): Boolean = headerSize == 8
    }

    private val sockets = ConcurrentHashMap<Channel, Socket>()
    private val writeLock = Any()
    private val touchQueue = ArrayDeque<IntArray>()
    private val touchLock = Object()

    @Volatile private var running = false
    @Volatile private var sessionGeneration = 0
    @Volatile private var touchThreadStarted = false

    @Volatile private var videoW = reqWidth
    @Volatile private var videoH = reqHeight
    @Volatile private var videoFps = reqFps

    // Per-connection CarLife 2.0 handshake & crypto state
    @Volatile private var versionMatched = false
    @Volatile private var mdInfoSeen = false
    @Volatile private var challengeIssued = false
    @Volatile private var phoneVerified = false
    @Volatile private var eligible = true
    @Volatile private var encryptionAsked = false
    @Volatile private var aesAckSent = false
    @Volatile private var mdEncryptReady = false
    @Volatile private var videoInitSent = false
    @Volatile private var videoStarted = false
    @Volatile private var encryptionOn = false

    private var mdBrand = ""
    private var mdModel = ""
    private var mdSdk = ""
    private var challengeHex = ""
    private var rsaKeyPair: KeyPair? = null
    private var aesKey: ByteArray? = null
    private var decryptFallbacks = 0
    private var cmdLogCount = 0

    fun videoWidth(): Int = videoW
    fun videoHeight(): Int = videoH
    fun videoFps(): Int = videoFps
    fun isVideoStarted(): Boolean = videoStarted
    fun isEncryptionOn(): Boolean = encryptionOn

    fun start() {
        if (running) return
        running = true
        Thread({ connectLoop() }, "CarLife-Bridge").start()
    }

    fun stop() {
        running = false
        sessionGeneration++
        resetSessionState()
        closeSockets()
        synchronized(touchLock) {
            touchQueue.clear()
            touchThreadStarted = false
            touchLock.notifyAll()
        }
    }

    /**
     * Request a fresh keyframe from the phone by re-sending HU_VIDEO_START (98313).
     * Must be called from a background thread (not Android main thread).
     */
    fun requestKeyframe(): Boolean {
        if (!running || !videoStarted || sockets[Channel.CMD] == null) {
            return false
        }
        return try {
            sendCmd(MSG_VIDEO_START, ByteArray(0))
            LogSink.line("CARLIFE", "已请求关键帧（重发 HU_VIDEO_START）")
            true
        } catch (e: Exception) {
            LogSink.line("CARLIFE", "请求关键帧失败: ${e.message}")
            false
        }
    }

    /**
     * Send touch event (action: 0=DOWN, 1=UP, 2=MOVE) in CarLife canvas pixel coordinates.
     * Safe to call from UI thread; actual encrypted socket write runs on CarLife-Touch thread.
     */
    fun sendTouch(action: Int, x: Int, y: Int) {
        if (!running || !videoStarted) return
        val messageId = when (action) {
            0 -> MSG_TOUCH_DOWN
            1 -> MSG_TOUCH_UP
            2 -> MSG_TOUCH_MOVE
            else -> return
        }
        val cw = maxOf(1, videoW)
        val ch = maxOf(1, videoH)
        val px = x.coerceIn(0, cw - 1)
        val py = y.coerceIn(0, ch - 1)
        synchronized(touchLock) {
            if (messageId == MSG_TOUCH_MOVE && touchQueue.size > 8) {
                return
            }
            touchQueue.addLast(intArrayOf(messageId, px, py))
            ensureTouchThread()
            touchLock.notifyAll()
        }
    }

    private fun ensureTouchThread() {
        if (touchThreadStarted) return
        touchThreadStarted = true
        val gen = sessionGeneration
        Thread({
            while (running && sessionGeneration == gen) {
                var cmd: IntArray?
                synchronized(touchLock) {
                    while (touchQueue.isEmpty() && running && sessionGeneration == gen) {
                        try {
                            touchLock.wait(200)
                        } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                            return@Thread
                        }
                    }
                    if (!running || sessionGeneration != gen) break
                    cmd = touchQueue.pollFirst()
                }
                val item = cmd ?: continue
                if (sockets[Channel.TOUCH] == null) continue
                try {
                    val body = ProtoWriter().int32(1, item[1]).int32(2, item[2]).toByteArray()
                    val wire = if (encryptionOn) aesOrThrow(Cipher.ENCRYPT_MODE, body) else body
                    writeFrame(Channel.TOUCH, item[0], wire)
                } catch (e: Exception) {
                    if (running) LogSink.line("CARLIFE", "触控发送失败: ${e.message}")
                }
            }
            synchronized(touchLock) {
                if (sessionGeneration == gen) touchThreadStarted = false
            }
        }, "CarLife-Touch").apply {
            isDaemon = true
            start()
        }
    }

    private fun connectLoop() {
        var lastLaunchAt = 0L
        while (running) {
            val gen = ++sessionGeneration
            resetSessionState()
            try {
                val cmdPort = portOf(Channel.CMD)
                callback.onState("CarLife 连接 $host:$cmdPort…")
                LogSink.line("CARLIFE", "尝试连接 CarLife 7 通道 ($host:$cmdPort)")

                val cmdSock = try {
                    openTcp(host, cmdPort, 500)
                } catch (e: Exception) {
                    val now = System.currentTimeMillis()
                    if (ensureServer != null && now - lastLaunchAt > 10_000L) {
                        lastLaunchAt = now
                        LogSink.line("CARLIFE", "$cmdPort 未监听，尝试拉起本机 CarLife 服务")
                        callback.onState("正在自动拉起 CarLife 服务…")
                        ensureServer.invoke()
                        Thread.sleep(1200)
                        openTcp(host, cmdPort, 1000)
                    } else {
                        throw e
                    }
                }
                sockets[Channel.CMD] = cmdSock
                for (ch in Channel.entries) {
                    if (ch == Channel.CMD) continue
                    sockets[ch] = openTcp(host, portOf(ch), 800)
                }

                LogSink.line("CARLIFE", "7 个 CarLife 通道全部连通")
                callback.onState("CarLife 7 通道已连通，正在握手…")

                startAuxiliaryReaders(gen)
                startHelloRetryLoop(gen)

                readLoop(Channel.CMD, gen)
            } catch (e: Exception) {
                if (running) {
                    LogSink.line("CARLIFE", "连接中断/等待重试: ${e.message}")
                    callback.onState("等待 CarLife 端口 ($host:${portOf(Channel.CMD)})…")
                }
            } finally {
                resetSessionState()
                closeSockets()
            }
            if (running) {
                try {
                    Thread.sleep(1500)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    private fun portOf(ch: Channel): Int = ports[ch] ?: ch.defaultPort

    private fun resetSessionState() {
        versionMatched = false
        mdInfoSeen = false
        challengeIssued = false
        phoneVerified = false
        eligible = true
        encryptionAsked = false
        aesAckSent = false
        mdEncryptReady = false
        videoInitSent = false
        videoStarted = false
        encryptionOn = false
        mdBrand = ""
        mdModel = ""
        mdSdk = ""
        challengeHex = ""
        rsaKeyPair = null
        aesKey = null
        decryptFallbacks = 0
        cmdLogCount = 0
        synchronized(touchLock) {
            touchQueue.clear()
        }
    }

    private fun openTcp(host: String, port: Int, timeoutMs: Int): Socket {
        val s = Socket()
        try {
            s.connect(InetSocketAddress(host, port), timeoutMs)
            s.tcpNoDelay = true
            return s
        } catch (e: IOException) {
            closeQuietly(s)
            throw e
        }
    }

    private fun closeSockets() {
        val list = ArrayList(sockets.values)
        sockets.clear()
        list.forEach(::closeQuietly)
    }

    private fun startAuxiliaryReaders(gen: Int) {
        val channels = listOf(Channel.VIDEO, Channel.MEDIA, Channel.TTS, Channel.VR, Channel.DATA)
        for (ch in channels) {
            Thread({
                try {
                    readLoop(ch, gen)
                } catch (e: Exception) {
                    if (running && sessionGeneration == gen) {
                        LogSink.line("CARLIFE", "${ch.name} 通道结束: ${e.message}")
                        if (ch == Channel.VIDEO) {
                            // Abort CMD loop so connectLoop can reset & reconnect cleanly
                            closeQuietly(sockets[Channel.CMD])
                        }
                    }
                }
            }, "CarLife-${ch.name}").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun startHelloRetryLoop(gen: Int) {
        Thread({
            try {
                Thread.sleep(120)
                while (running && sessionGeneration == gen && !versionMatched && sockets[Channel.CMD] != null) {
                    sendCmd(MSG_HU_PROTOCOL_VERSION, ProtoWriter().int32(1, 4).int32(2, 0).toByteArray())
                    Thread.sleep(1500)
                }
            } catch (_: Exception) {
            }
        }, "CarLife-Hello").apply {
            isDaemon = true
            start()
        }
    }

    @Throws(IOException::class)
    private fun readLoop(ch: Channel, gen: Int) {
        val sock = sockets[ch] ?: return
        val input = sock.getInputStream()
        while (running && sessionGeneration == gen) {
            val frame = readFrame(input, ch) ?: break
            dispatchFrame(frame)
        }
        if (running && sessionGeneration == gen && ch == Channel.VIDEO) {
            throw EOFException("视频通道断开")
        }
    }

    @Throws(IOException::class)
    private fun dispatchFrame(frame: Frame) {
        when (frame.channel) {
            Channel.CMD -> onCmd(frame.messageId, frame.body)
            Channel.VIDEO -> {
                if (!videoStarted || frame.messageId != MSG_VIDEO_FRAME) return
                var body = frame.body
                if (encryptionOn && body.isNotEmpty()) {
                    body = tryDecrypt(body, "VIDEO")
                }
                if (body.isNotEmpty()) {
                    callback.onH264Frame(body)
                }
            }
            Channel.MEDIA, Channel.TTS -> onAudio(frame)
            Channel.VR, Channel.DATA, Channel.TOUCH -> Unit
        }
    }

    private fun onAudio(frame: Frame) {
        val navigation = frame.channel == Channel.TTS
        val id = frame.messageId
        if (id == 0x00030002 || id == 0x00030003 || id == 0x00040002) {
            callback.onAudioStopped(navigation, id == 0x00030003)
            return
        }
        if (id != 0x00030001 && id != 0x00040001 && id != 0x00030006 &&
            id != 0x00030007 && id != 0x00040003 && id != 0x00040004
        ) {
            return
        }
        var body = frame.body
        if (body.isEmpty()) return
        if (encryptionOn && !navigation && body.size % 16 == 0) {
            body = tryDecrypt(body, "MEDIA")
        }
        try {
            if (id == 0x00030001 || id == 0x00040001) {
                callback.onAudioFormat(
                    navigation,
                    ProtoReader.intField(body, 1, 0),
                    ProtoReader.intField(body, 2, 0),
                    ProtoReader.intField(body, 3, 0),
                )
            } else {
                callback.onAudioFrame(navigation, body, id == 0x00030007 || id == 0x00040004)
            }
        } catch (e: RuntimeException) {
            LogSink.line("CARLIFE", "忽略无效音频数据: ${e.javaClass.simpleName}")
        }
    }

    @Throws(IOException::class)
    private fun onCmd(id: Int, rawBody: ByteArray) {
        if (cmdLogCount < 60) {
            cmdLogCount++
            LogSink.line("CARLIFE", "← CMD $id (${nameOf(id)}) len=${rawBody.size}${if (encryptionOn) " [ENC]" else ""}")
        }
        val body = if (encryptionOn && rawBody.isNotEmpty()) {
            tryDecrypt(rawBody, "CMD 0x${Integer.toHexString(id)}")
        } else {
            rawBody
        }
        when (id) {
            MSG_MD_PROTOCOL_VERSION_MATCH -> {
                val matched = ProtoReader.intField(body, 1, 0) == 1
                versionMatched = matched
                LogSink.line("CARLIFE", "版本协商: ${if (matched) "匹配" else "不匹配"}")
                if (matched) {
                    callback.onState("CarLife 版本匹配，等待手机信息…")
                    maybeChallenge()
                }
            }
            MSG_MD_INFO -> {
                if (mdInfoSeen) return
                mdInfoSeen = true
                mdBrand = ProtoReader.strField(body, 4).orEmpty()
                mdModel = ProtoReader.strField(body, 14).orEmpty()
                mdSdk = ProtoReader.strField(body, 20).orEmpty()
                LogSink.line("CARLIFE", "手机信息 brand=$mdBrand model=$mdModel sdk=$mdSdk")
                maybeChallenge()
            }
            MSG_MD_AUTHEN_RESPONSE -> {
                val proof = ProtoReader.strField(body, 1)
                if (proof.isNullOrEmpty()) throw IOException("手机端身份证明为空")
                if (!challengeIssued) throw IOException("未发送挑战就收到身份证明")
                val expected = expectedProof(mdBrand, mdModel, mdSdk, challengeHex)
                val ok = expected.equals(proof, ignoreCase = true)
                phoneVerified = ok
                LogSink.line("CARLIFE", "身份证明校验: ${if (ok) "通过" else "失败"}")
                sendCmd(MSG_VERIFIED_PHONE_RESULT, ProtoWriter().bool(1, ok).toByteArray())
                if (!ok) {
                    throw IOException("手机身份证明校验失败")
                }
                sendCmd(MSG_HU_INFO, receiverInfo())
                sendCmd(MSG_RECEIVER_ID, ProtoWriter().str(1, UUID.randomUUID().toString()).toByteArray())
                askContentEncryption()
            }
            MSG_MD_PHONE_ELIGIBLE -> {
                eligible = ProtoReader.boolField(body, 1)
                LogSink.line("CARLIFE", "手机资格校验: ${if (eligible) "通过" else "被拒绝"}")
                if (!eligible) {
                    throw IOException("手机端拒绝本次会话")
                }
            }
            MSG_MD_START_ENCRYPT -> {
                if (!phoneVerified || !eligible || encryptionAsked || rsaKeyPair != null || mdEncryptReady) {
                    return
                }
                encryptionAsked = true
                val kpg = KeyPairGenerator.getInstance("RSA")
                kpg.initialize(2048)
                val kp = kpg.generateKeyPair()
                rsaKeyPair = kp
                val pubBase64 = Base64.getEncoder().encodeToString(kp.public.encoded)
                sendCmd(MSG_RSA_PUBLIC_KEY, ProtoWriter().str(1, pubBase64).toByteArray())
                callback.onState("CarLife 已发送 RSA-2048 公钥…")
            }
            MSG_MD_AES_KEY -> {
                val wrapped = ProtoReader.strField(body, 1)
                val kp = rsaKeyPair ?: throw IOException("缺少 RSA 私钥")
                if (wrapped.isNullOrEmpty()) throw IOException("缺少协商后的 AES 密钥")
                val cipherText = Base64.getDecoder().decode(wrapped)
                if (cipherText.size != 256) {
                    throw IOException("RSA 密文长度异常: ${cipherText.size}")
                }
                val rsa = Cipher.getInstance("RSA/ECB/PKCS1Padding")
                rsa.init(Cipher.DECRYPT_MODE, kp.private)
                val key = rsa.doFinal(cipherText)
                if (key.size != 16 && key.size != 24 && key.size != 32) {
                    throw IOException("AES 密钥长度异常: ${key.size}")
                }
                aesKey = key
                encryptionOn = true
                rsaKeyPair = null
                sendCmd(MSG_AES_RECEIVED_ACK, ByteArray(0))
                aesAckSent = true
                LogSink.line("CARLIFE", "AES-${key.size * 8} 密钥已安装，控制与视频加密开启")
                callback.onState("CarLife AES-${key.size * 8} 加密通道已建立")
            }
            MSG_MD_ENCRYPT_READY -> {
                if (body.isNotEmpty() || !aesAckSent || mdEncryptReady) return
                mdEncryptReady = true
                videoInitSent = true
                sendCmd(
                    MSG_VIDEO_INIT,
                    ProtoWriter().int32(1, reqWidth).int32(2, reqHeight).int32(3, reqFps).toByteArray(),
                )
                callback.onState("CarLife 请求画布 ${reqWidth}x${reqHeight}@${reqFps}…")
            }
            MSG_VIDEO_INIT_DONE -> {
                val w = ProtoReader.intField(body, 1, 0)
                val h = ProtoReader.intField(body, 2, 0)
                val f = ProtoReader.intField(body, 3, 0)
                if (w !in 1..4096 || h !in 1..4096 || f !in 1..240) {
                    throw IOException("无效的视频参数 ${w}x${h}@${f}")
                }
                videoW = w
                videoH = h
                videoFps = f
                LogSink.line("CARLIFE", "视频就绪 ${w}x${h}@${f}，请求推流")
                callback.onVideoInit(w, h, f)
                callback.onState("CarLife 投屏中 (${w}x${h}@${f}fps)")
                if (!videoStarted && mdEncryptReady) {
                    videoStarted = true
                    sendCmd(MSG_VIDEO_START, ByteArray(0))
                }
            }
        }
    }

    private fun maybeChallenge() {
        if (challengeIssued || !versionMatched || !mdInfoSeen) return
        try {
            val rnd = ByteArray(16)
            SecureRandom().nextBytes(rnd)
            val sb = StringBuilder(32)
            for (b in rnd) sb.append(String.format("%02x", b.toInt() and 0xFF))
            challengeHex = sb.toString()
            challengeIssued = true
            sendCmd(MSG_PHONE_CHALLENGE, ProtoWriter().str(1, "2.0;$challengeHex").toByteArray())
            LogSink.line("CARLIFE", "已发送手机身份挑战")
        } catch (e: IOException) {
            LogSink.line("CARLIFE", "发送挑战失败: ${e.message}")
        }
    }

    private fun askContentEncryption() {
        try {
            val feature = ProtoWriter().str(1, "CONTENT_ENCRYPTION").int32(2, 1).toByteArray()
            val body = ProtoWriter().int32(1, 1).message(2, feature).toByteArray()
            sendCmd(MSG_FEATURES, body)
            LogSink.line("CARLIFE", "已声明 CONTENT_ENCRYPTION 能力")
        } catch (e: IOException) {
            LogSink.line("CARLIFE", "发送加密能力声明失败: ${e.message}")
        }
    }

    private fun receiverInfo(): ByteArray {
        val manufacturer = runCatching { android.os.Build.MANUFACTURER }.getOrNull().orEmpty().ifEmpty { "Tailg" }
        val model = runCatching { android.os.Build.MODEL }.getOrNull().orEmpty().ifEmpty { "Tailg_Dashboard" }
        val sdk = runCatching { android.os.Build.VERSION.SDK_INT.toString() }.getOrNull().orEmpty().ifEmpty { "34" }
        return ProtoWriter()
            .str(1, "Android")
            .str(2, manufacturer)
            .str(3, model)
            .str(4, sdk)
            .str(5, "TailgCast")
            .toByteArray()
    }

    @Throws(IOException::class)
    private fun sendCmd(messageId: Int, body: ByteArray) {
        val wire = if (encryptionOn) aesOrThrow(Cipher.ENCRYPT_MODE, body) else body
        writeFrame(Channel.CMD, messageId, wire)
    }

    private fun tryDecrypt(body: ByteArray, what: String): ByteArray {
        val key = aesKey ?: return body
        return try {
            aesTransform(key, Cipher.DECRYPT_MODE, body)
        } catch (e: Exception) {
            if (decryptFallbacks < 5) {
                decryptFallbacks++
                LogSink.line("CARLIFE", "解密失败，按明文回退 ($what len=${body.size}): ${e.message}")
            }
            body
        }
    }

    @Throws(IOException::class)
    private fun aesOrThrow(mode: Int, input: ByteArray): ByteArray {
        val key = aesKey ?: throw IOException("AES 密钥未初始化")
        return try {
            aesTransform(key, mode, input)
        } catch (e: Exception) {
            throw IOException("AES 加解密失败: ${e.message}", e)
        }
    }

    private class Frame(
        val channel: Channel,
        val messageId: Int,
        val body: ByteArray,
    )

    @Throws(IOException::class)
    private fun readFrame(input: InputStream, ch: Channel): Frame? {
        val head = ByteArray(ch.headerSize)
        val first = input.read()
        if (first < 0) return null
        head[0] = first.toByte()
        readFully(input, head, 1, ch.headerSize - 1)

        val bodyLen: Int
        val messageId: Int
        if (ch.shortHeader()) {
            bodyLen = ((head[0].toInt() and 0xFF) shl 8) or (head[1].toInt() and 0xFF)
            messageId = ((head[4].toInt() and 0xFF) shl 24) or
                ((head[5].toInt() and 0xFF) shl 16) or
                ((head[6].toInt() and 0xFF) shl 8) or
                (head[7].toInt() and 0xFF)
        } else {
            bodyLen = ((head[0].toInt() and 0xFF) shl 24) or
                ((head[1].toInt() and 0xFF) shl 16) or
                ((head[2].toInt() and 0xFF) shl 8) or
                (head[3].toInt() and 0xFF)
            messageId = ((head[8].toInt() and 0xFF) shl 24) or
                ((head[9].toInt() and 0xFF) shl 16) or
                ((head[10].toInt() and 0xFF) shl 8) or
                (head[11].toInt() and 0xFF)
        }

        val limit = if (ch.shortHeader()) 32767 else 8 * 1024 * 1024
        if (bodyLen < 0 || bodyLen > limit) {
            throw IOException("帧长度异常 $bodyLen (通道 $ch)")
        }
        val body = ByteArray(bodyLen)
        if (bodyLen > 0) readFully(input, body, 0, bodyLen)
        return Frame(ch, messageId, body)
    }

    @Throws(IOException::class)
    private fun writeFrame(ch: Channel, messageId: Int, body: ByteArray) {
        val sock = sockets[ch]
        if (sock == null || !sock.isConnected || sock.isClosed) {
            throw IOException("通道未连接 $ch")
        }
        val limit = if (ch.shortHeader()) 32767 else 2 * 1024 * 1024
        if (body.size > limit) throw IOException("帧超长 ${body.size}")

        val head = ByteArray(ch.headerSize)
        if (ch.shortHeader()) {
            head[0] = ((body.size ushr 8) and 0xFF).toByte()
            head[1] = (body.size and 0xFF).toByte()
            head[2] = 0
            head[3] = 0
            writeIntBE(head, 4, messageId)
        } else {
            writeIntBE(head, 0, body.size)
            writeIntBE(head, 4, (System.currentTimeMillis() / 1000L).toInt())
            writeIntBE(head, 8, messageId)
        }
        synchronized(writeLock) {
            val out = sock.getOutputStream()
            out.write(head)
            if (body.isNotEmpty()) out.write(body)
            out.flush()
        }
    }

    companion object {
        private const val LOCALHOST = "127.0.0.1"
        private val DEFAULT_PORTS: Map<Channel, Int> = Channel.entries.associateWith { it.defaultPort }

        // HU -> MD
        internal const val MSG_HU_PROTOCOL_VERSION = 98305
        internal const val MSG_HU_INFO = 98307
        internal const val MSG_VIDEO_INIT = 98311
        internal const val MSG_VIDEO_START = 98313
        internal const val MSG_RECEIVER_ID = 98343
        internal const val MSG_PHONE_CHALLENGE = 98376
        internal const val MSG_VERIFIED_PHONE_RESULT = 98378
        internal const val MSG_FEATURES = 98386
        internal const val MSG_RSA_PUBLIC_KEY = 98411
        internal const val MSG_AES_RECEIVED_ACK = 98413

        // MD -> HU
        internal const val MSG_MD_PROTOCOL_VERSION_MATCH = 65538
        internal const val MSG_MD_INFO = 65540
        internal const val MSG_VIDEO_INIT_DONE = 65544
        internal const val MSG_MD_AUTHEN_RESPONSE = 65609
        internal const val MSG_MD_PHONE_ELIGIBLE = 65611
        internal const val MSG_MD_START_ENCRYPT = 65642
        internal const val MSG_MD_AES_KEY = 65644
        internal const val MSG_MD_ENCRYPT_READY = 65646

        // Data plane
        internal const val MSG_VIDEO_FRAME = 131073
        internal const val MSG_TOUCH_DOWN = 425986
        internal const val MSG_TOUCH_UP = 425987
        internal const val MSG_TOUCH_MOVE = 425988

        internal fun nameOf(id: Int): String = when (id) {
            MSG_MD_PROTOCOL_VERSION_MATCH -> "MD_VERSION"
            MSG_MD_INFO -> "MD_INFO"
            MSG_MD_PHONE_ELIGIBLE -> "MD_PHONE_ELIGIBLE"
            MSG_MD_AUTHEN_RESPONSE -> "MD_AUTHEN_RESPONSE"
            MSG_MD_START_ENCRYPT -> "MD_START_ENCRYPT"
            MSG_MD_AES_KEY -> "MD_AES_KEY"
            MSG_MD_ENCRYPT_READY -> "MD_ENCRYPT_READY"
            MSG_VIDEO_INIT_DONE -> "MD_VIDEO_INIT_DONE"
            MSG_VIDEO_FRAME -> "VIDEO_FRAME"
            MSG_HU_PROTOCOL_VERSION -> "HU_VERSION"
            MSG_HU_INFO -> "HU_INFO"
            MSG_VIDEO_INIT -> "HU_VIDEO_INIT"
            MSG_VIDEO_START -> "HU_VIDEO_START"
            MSG_RECEIVER_ID -> "HU_RECEIVER_ID"
            MSG_PHONE_CHALLENGE -> "HU_PHONE_CHALLENGE"
            MSG_VERIFIED_PHONE_RESULT -> "HU_VERIFIED_PHONE_RESULT"
            MSG_FEATURES -> "HU_FEATURES"
            MSG_RSA_PUBLIC_KEY -> "HU_RSA_PUBLIC_KEY"
            MSG_AES_RECEIVED_ACK -> "HU_AES_RECEIVED_ACK"
            else -> "0x${Integer.toHexString(id)}"
        }

        internal fun expectedProof(brand: String, model: String, sdk: String, challengeHex: String): String {
            val md = MessageDigest.getInstance("MD5")
            md.update("CARLIFE".toByteArray(StandardCharsets.US_ASCII))
            md.update(brand.toByteArray(StandardCharsets.UTF_8))
            md.update(model.toByteArray(StandardCharsets.UTF_8))
            md.update(sdk.toByteArray(StandardCharsets.UTF_8))
            md.update(challengeHex.toByteArray(StandardCharsets.UTF_8))
            val digest = md.digest()
            val sb = StringBuilder(32)
            for (b in digest) sb.append(String.format("%02x", b.toInt() and 0xFF))
            return sb.toString()
        }

        internal fun aesTransform(key: ByteArray, mode: Int, input: ByteArray): ByteArray {
            val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
            cipher.init(mode, SecretKeySpec(key, "AES"))
            return cipher.doFinal(input)
        }

        private fun readFully(input: InputStream, buf: ByteArray, off: Int, len: Int) {
            var read = 0
            while (read < len) {
                val r = input.read(buf, off + read, len - read)
                if (r < 0) throw EOFException("帧被截断")
                read += r
            }
        }

        private fun writeIntBE(buf: ByteArray, off: Int, v: Int) {
            buf[off] = ((v ushr 24) and 0xFF).toByte()
            buf[off + 1] = ((v ushr 16) and 0xFF).toByte()
            buf[off + 2] = ((v ushr 8) and 0xFF).toByte()
            buf[off + 3] = (v and 0xFF).toByte()
        }

        private fun closeQuietly(s: Socket?) {
            try {
                s?.close()
            } catch (_: Exception) {
            }
        }
    }

    internal class ProtoWriter {
        private val out = ByteArrayOutputStream()

        private fun varint(value: Long) {
            var v = value
            while ((v and 0x7FL.inv()) != 0L) {
                out.write(((v and 0x7FL) or 0x80L).toInt())
                v = v ushr 7
            }
            out.write((v and 0x7FL).toInt())
        }

        private fun tag(field: Int, wire: Int) {
            varint((field.toLong() shl 3) or wire.toLong())
        }

        fun int32(field: Int, value: Int): ProtoWriter {
            tag(field, 0)
            varint(value.toLong() and 0xFFFFFFFFL)
            return this
        }

        fun bool(field: Int, value: Boolean): ProtoWriter {
            tag(field, 0)
            varint(if (value) 1L else 0L)
            return this
        }

        fun str(field: Int, value: String): ProtoWriter {
            return message(field, value.toByteArray(StandardCharsets.UTF_8))
        }

        fun message(field: Int, bytes: ByteArray): ProtoWriter {
            tag(field, 2)
            varint(bytes.size.toLong())
            out.write(bytes, 0, bytes.size)
            return this
        }

        fun toByteArray(): ByteArray = out.toByteArray()
    }

    internal object ProtoReader {
        fun all(data: ByteArray): Map<Int, List<Any>> {
            val map = LinkedHashMap<Int, MutableList<Any>>()
            var p = 0
            while (p < data.size) {
                var tag = 0L
                var shift = 0
                while (p < data.size) {
                    val x = data[p++].toInt() and 0xFF
                    tag = tag or ((x and 0x7F).toLong() shl shift)
                    if ((x and 0x80) == 0) break
                    shift += 7
                }
                val field = (tag ushr 3).toInt()
                val wire = (tag and 7L).toInt()
                val value: Any = when (wire) {
                    0 -> {
                        var v = 0L
                        var sh = 0
                        while (p < data.size) {
                            val x = data[p++].toInt() and 0xFF
                            v = v or ((x and 0x7F).toLong() shl sh)
                            if ((x and 0x80) == 0) break
                            sh += 7
                        }
                        v
                    }
                    2 -> {
                        var len = 0L
                        var sh = 0
                        while (p < data.size) {
                            val x = data[p++].toInt() and 0xFF
                            len = len or ((x and 0x7F).toLong() shl sh)
                            if ((x and 0x80) == 0) break
                            sh += 7
                        }
                        val n = minOf(len, (data.size - p).toLong()).toInt().coerceAtLeast(0)
                        val r = data.copyOfRange(p, p + n)
                        p += n
                        r
                    }
                    1 -> {
                        if (p + 8 > data.size) break
                        p += 8
                        0L
                    }
                    5 -> {
                        if (p + 4 > data.size) break
                        p += 4
                        0L
                    }
                    else -> break
                }
                map.getOrPut(field) { ArrayList() }.add(value)
            }
            return map
        }

        fun intField(data: ByteArray, field: Int, defaultValue: Int): Int {
            val v = all(data)[field]?.firstOrNull() ?: return defaultValue
            return if (v is Long) v.toInt() else defaultValue
        }

        fun boolField(data: ByteArray, field: Int): Boolean = intField(data, field, 0) != 0

        fun strField(data: ByteArray, field: Int): String? {
            val v = all(data)[field]?.firstOrNull() ?: return null
            return if (v is ByteArray) String(v, StandardCharsets.UTF_8) else null
        }
    }
}
