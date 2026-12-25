package com.longmao.tts

import com.longmao.tts.share.ShareAuth
import com.longmao.tts.share.ShareClient
import com.longmao.tts.share.ShareProtocol
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.concurrent.thread

class ShareProtocolTest {

    @Test
    fun jsonFrameRoundTrip() {
        val out = ByteArrayOutputStream()
        ShareProtocol.writeJson(out, JSONObject().put("type", "hello").put("proto", 1).put("name", "小屏手机"))
        val frame = ShareProtocol.readFrame(ByteArrayInputStream(out.toByteArray()))
        assertNotNull(frame)
        assertEquals(ShareProtocol.KIND_JSON, frame!!.kind)
        val json = ShareProtocol.parseJson(frame)
        assertEquals("hello", json.getString("type"))
        assertEquals(1, json.getInt("proto"))
        assertEquals("小屏手机", json.getString("name"))
    }

    @Test
    fun eofAtBoundaryReturnsNullAndMidFrameThrows() {
        assertNull(ShareProtocol.readFrame(ByteArrayInputStream(ByteArray(0))))

        val out = ByteArrayOutputStream()
        ShareProtocol.writeJson(out, JSONObject().put("a", "b"))
        val bytes = out.toByteArray()
        try {
            ShareProtocol.readFrame(ByteArrayInputStream(bytes.copyOf(bytes.size - 1)))
            throw AssertionError("expected EOFException")
        } catch (_: EOFException) {
        }
    }

    @Test
    fun audioFrameRoundTripPreservesSeqGapAndSamples() {
        val samples = floatArrayOf(-1f, -0.5f, 0f, 0.25f, 1f)
        val pcm = ShareProtocol.encodePcm16(samples, 0, samples.size)
        val out = ByteArrayOutputStream()
        ShareProtocol.writeAudioFrame(out, seq = 7, gapBeforeMs = 180, pcm16le = pcm)
        val frame = ShareProtocol.readFrame(ByteArrayInputStream(out.toByteArray()))!!
        assertEquals(ShareProtocol.KIND_AUDIO, frame.kind)
        assertEquals(7, ShareProtocol.audioSeq(frame.payload))
        assertEquals(180, ShareProtocol.audioGapMs(frame.payload))
        val decoded = ShareProtocol.decodePcm16(frame.payload, ShareProtocol.AUDIO_HEADER_BYTES, frame.payload.size - ShareProtocol.AUDIO_HEADER_BYTES)
        assertEquals(samples.size, decoded.size)
        for (i in samples.indices) {
            assertTrue("sample $i", abs(decoded[i] - samples[i]) < 0.001f)
        }
    }

    @Test
    fun emptyAudioFrameStoresOnlyHeader() {
        val out = ByteArrayOutputStream()
        ShareProtocol.writeAudioFrame(out, 0, 0, ByteArray(0))
        val frame = ShareProtocol.readFrame(ByteArrayInputStream(out.toByteArray()))!!
        assertEquals(ShareProtocol.AUDIO_HEADER_BYTES, frame.payload.size)
        assertEquals(0, ShareProtocol.audioSeq(frame.payload))
    }

    @Test
    fun languagesForMatchesEngineAvailability() {
        assertEquals(listOf("zh", "en"), ShareProtocol.languagesFor(voxUsable = true, qwenUsable = false))
        assertEquals(10, ShareProtocol.languagesFor(voxUsable = true, qwenUsable = true).size)
        assertEquals(10, ShareProtocol.languagesFor(voxUsable = false, qwenUsable = true).size)
        assertTrue(ShareProtocol.languagesFor(voxUsable = false, qwenUsable = false).isEmpty())
    }

    @Test
    fun engineLabelsMapBothWays() {
        assertEquals("VoxCPM 1.5", ShareProtocol.engineLabel("voxcpm"))
        assertEquals("Qwen3-TTS 0.6B", ShareProtocol.engineLabel("qwen3"))
        assertEquals("voxcpm", ShareProtocol.engineIdFromLabel("VoxCPM 1.5"))
        assertEquals("qwen3", ShareProtocol.engineIdFromLabel("Qwen3-TTS 0.6B"))
    }

    @Test
    fun authPrefersTokenThenCodeThenRejects() {
        assertEquals(
            ShareAuth.Result.OK_TOKEN,
            ShareAuth.authenticate(code = null, token = "tok", pairCode = "123456", storedToken = "tok")
        )
        assertEquals(
            ShareAuth.Result.OK_CODE,
            ShareAuth.authenticate(code = " 123456 ", token = "old", pairCode = "123456", storedToken = "new-token")
        )
        assertEquals(
            ShareAuth.Result.OK_CODE,
            ShareAuth.authenticate(code = "123456", token = null, pairCode = "123456", storedToken = null)
        )
        assertEquals(
            ShareAuth.Result.BAD,
            ShareAuth.authenticate(code = "000000", token = "bad", pairCode = "123456", storedToken = "tok")
        )
        assertEquals(
            ShareAuth.Result.BAD,
            ShareAuth.authenticate(code = null, token = null, pairCode = "123456", storedToken = "tok")
        )
        // token 失效但配对码正确：允许用配对码重新配对换新 token
        assertEquals(
            ShareAuth.Result.OK_CODE,
            ShareAuth.authenticate(code = "123456", token = "tok", pairCode = "123456", storedToken = null)
        )
        // pair code 6 digits
        val code = ShareAuth.newPairCode()
        assertEquals(6, code.length)
        assertTrue(code.all { it.isDigit() })
    }

    @Test
    fun clientConnectsSynthesizesAndHandlesBusy() {
        val server = ServerSocket(0)
        val port = server.localPort
        val rejected = CountDownLatch(1)
        val srv = thread(name = "fake-share-server") {
            try {
                // 1) 正常会话
                server.accept().use { sock ->
                    val inp = sock.getInputStream()
                    val out = sock.getOutputStream()
                    val hello = ShareProtocol.parseJson(ShareProtocol.readFrame(inp)!!)
                    assertEquals("hello", hello.getString("type"))
                    assertEquals("小屏手机", hello.getString("name"))
                    assertEquals("123456", hello.getString("code"))
                    val welcome = JSONObject()
                        .put("type", "welcome")
                        .put("proto", 1)
                        .put("token", "tok-1")
                        .put(
                            "server", JSONObject()
                                .put("name", "龙猫TTS").put("version", "1.2.0")
                                .put("voice", "关").put("voiceId", "v1")
                                .put("engineId", "voxcpm").put("engine", "VoxCPM 1.5")
                                .put("languages", JSONArray(listOf("zh", "en")))
                        )
                    ShareProtocol.writeJson(out, welcome)
                    val req = ShareProtocol.parseJson(ShareProtocol.readFrame(inp)!!)
                    assertEquals("synth", req.getString("type"))
                    assertEquals("你好", req.getString("text"))
                    val id = req.getString("id")
                    ShareProtocol.writeJson(
                        out, JSONObject().put("type", "begin").put("id", id)
                            .put("sampleRate", 24000).put("engine", "voxcpm").put("engineLabel", "VoxCPM 1.5").put("voice", "关")
                    )
                    val pcm = ShareProtocol.encodePcm16(floatArrayOf(0.5f, -0.5f), 0, 2)
                    ShareProtocol.writeAudioFrame(out, 0, 120, pcm)
                    ShareProtocol.writeJson(
                        out, JSONObject().put("type", "end").put("id", id)
                            .put("audioMs", 1000).put("rtf", 0.5).put("firstPcmMs", 300)
                            .put("engine", "voxcpm").put("engineLabel", "VoxCPM 1.5").put("voice", "关")
                    )
                }
                // 2) 第二个连接：服务端立即回 BUSY 并关闭
                server.accept().use { sock ->
                    ShareProtocol.writeJson(
                        sock.getOutputStream(),
                        JSONObject().put("type", "error").put("code", "BUSY").put("message", "服务端已有设备在使用，请稍后再试")
                    )
                }
                rejected.countDown()
            } catch (_: Throwable) {
                rejected.countDown()
            }
        }

        val client = ShareClient()
        try {
            val res = client.connect("127.0.0.1", port, "小屏手机", code = "123456", token = null)
            assertTrue(res.ok)
            assertEquals("tok-1", res.token)
            val info = res.info!!
            assertEquals("关", info.voice)
            assertEquals("VoxCPM 1.5", info.engineLabel)
            assertEquals(listOf("zh", "en"), info.languages)
            assertTrue(client.isConnected)

            var beginRate = 0
            val received = ArrayList<Float>()
            var gaps = ArrayList<Int>()
            val end = client.synth("你好", object : ShareClient.Listener {
                override fun onBegin(sampleRate: Int, engineId: String, engineLabel: String) {
                    beginRate = sampleRate
                }

                override fun onAudio(samples: FloatArray, sampleRate: Int, gapMs: Int) {
                    received.addAll(samples.toList())
                    gaps.add(gapMs)
                }
            })
            assertEquals(24000, beginRate)
            assertArrayEquals(floatArrayOf(0.5f, -0.5f), received.toFloatArray(), 0.001f)
            assertEquals(120, gaps.first())
            assertEquals(1000, end.audioMs)
            assertEquals(0.5, end.rtf, 0.0001)
            assertEquals("voxcpm", end.engineId)
            assertEquals("关", end.voice)

            // 模拟另一个设备占用：新客户端握手直接收到 BUSY
            val second = ShareClient()
            val r2 = second.connect("127.0.0.1", port, "另一台设备", code = "123456", timeoutMs = 2000)
            assertFalse(r2.ok)
            assertEquals("BUSY", r2.code)
            assertTrue(r2.message!!.contains("已有设备"))
            assertEquals(0L, rejected.count)
            second.close()
        } finally {
            client.close()
            runCatching { server.close() }
            srv.join(2000)
        }
    }
}