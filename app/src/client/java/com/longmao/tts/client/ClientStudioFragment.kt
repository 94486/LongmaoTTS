package com.longmao.tts.client

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.longmao.tts.audio.StreamingPlayer
import com.longmao.tts.audio.TempAudio
import com.longmao.tts.core.AudioMath
import com.longmao.tts.databinding.FragmentClientStudioBinding
import com.longmao.tts.share.ShareClient
import com.longmao.tts.ui.Ui
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 客户端朗读页：输入文本 → 服务端流式合成 → 本机边下边播，可保存 WAV。 */
class ClientStudioFragment : Fragment() {

    private var _binding: FragmentClientStudioBinding? = null
    private val binding get() = _binding!!

    private val main = Handler(Looper.getMainLooper())
    private lateinit var player: StreamingPlayer
    private var job: Job? = null
    private var playToken = 0
    private var lastTotalMs = 0

    @Volatile
    private var sessionRate = 0
    private var sessionEngine = ""

    private val samples = FloatList()
    private val sessionListener: () -> Unit = { main.post { refreshConnection() } }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentClientStudioBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val app = requireContext().applicationContext
        player = StreamingPlayer(app)
        player.listener = object : StreamingPlayer.Listener {
            override fun onStreamProgress(positionMs: Int, totalMs: Int) {
                // 合成结束 ≠ 播放结束：这里只记总时长，等 onStreamCompleted（队列真正播空）再显示“播放完毕”
                lastTotalMs = maxOf(lastTotalMs, totalMs)
            }

            override fun onStreamCompleted() {
                val b = _binding ?: return
                b.btnStudioStop.isEnabled = false
                b.btnStudioPlay.isEnabled = true
                val ms = if (lastTotalMs > 0) lastTotalMs else if (sessionRate > 0) (samples.size * 1000L / sessionRate).toInt() else 0
                if (ms > 0) b.tvStudioStatus.text = "播放完毕（${msText(ms)}）"
            }
        }
        binding.etStudioText.setText(ClientPrefs(app).lastText)
        binding.btnStudioGoConnect.setOnClickListener { (activity as? ClientMainActivity)?.openConnectTab() }
        binding.btnStudioPlay.setOnClickListener { startPlayback() }
        binding.btnStudioStop.setOnClickListener { stopPlayback() }
        binding.btnStudioSave.setOnClickListener { saveWav() }
        refreshConnection()
    }

    override fun onResume() {
        super.onResume()
        ClientSession.addListener(sessionListener)
        refreshConnection()
    }

    override fun onPause() {
        super.onPause()
        ClientSession.removeListener(sessionListener)
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (hidden) stopPlayback()
    }

    override fun onDestroyView() {
        ClientSession.removeListener(sessionListener)
        stopPlayback()
        runCatching { player.close() }
        _binding = null
        super.onDestroyView()
    }

    private fun refreshConnection() {
        val b = _binding ?: return
        val info = ClientSession.info
        val connected = ClientSession.isConnected && info != null
        Ui.bindBadge(
            b.tvStudioConnBadge,
            if (connected) "已连接" else "未连接",
            connected
        )
        if (connected && info != null) {
            val langs = info.languages.joinToString("/") { langLabel(it) }
            b.tvStudioConnStatus.text = "音色「${info.voice.ifBlank { "未知" }}」 · ${info.engineLabel}" +
                if (langs.isNotBlank()) " · $langs" else ""
        } else {
            b.tvStudioConnStatus.text = ClientSession.lastError?.takeIf { it.isNotBlank() } ?: "尚未连接服务端"
        }
    }

    private fun startPlayback() {
        val ctx = context?.applicationContext ?: return
        val b = _binding ?: return
        val text = b.etStudioText.text.toString().trim()
        if (text.isEmpty()) {
            Ui.toast(ctx, "请输入要朗读的文字")
            return
        }
        if (text.length > 2000) {
            Ui.toast(ctx, "单次最多 2000 字，请分段朗读")
            return
        }
        if (job?.isActive == true) return
        ClientPrefs(ctx).lastText = text
        Ui.hideKeyboard(b.etStudioText)
        val token = ++playToken
        lastTotalMs = 0
        // 上一次会话的音频可能还在 AudioTrack 缓冲里播放，先停掉避免新旧两段拼进同一个播放器
        if (::player.isInitialized) runCatching { player.stop() }
        samples.clear()
        sessionRate = 0
        sessionEngine = ""
        b.btnStudioPlay.isEnabled = false
        b.btnStudioStop.isEnabled = true
        b.btnStudioSave.visibility = View.GONE
        b.tvStudioStatus.text = "正在连接服务端…"
        job = lifecycleScope.launch {
            try {
                val ok = withContext(Dispatchers.IO) { ClientSession.ensureConnected(ctx) }
                if (token != playToken) return@launch
                if (!ok) {
                    finishWith("连接失败：${ClientSession.lastError ?: "未知错误"}", true)
                    return@launch
                }
                b.tvStudioStatus.text = "正在等待服务端合成…"
                withContext(Dispatchers.IO) {
                    ClientSession.synth(ctx, text, object : ShareClient.Listener {
                        override fun onBegin(sampleRate: Int, engineId: String, engineLabel: String) {
                            sessionEngine = engineLabel
                            main.post {
                                if (token == playToken && _binding != null) {
                                    _binding!!.tvStudioStatus.text = "正在朗读（$engineLabel）…"
                                }
                            }
                        }

                        override fun onAudio(samplesIn: FloatArray, sampleRate: Int, gapMs: Int) {
                            // 停止后不再播放，但继续把本次响应读完（服务端会收到 cancel 并发 cancelled），避免打乱连接帧序
                            if (token != playToken) return
                            if (samplesIn.isEmpty()) return
                            if (sessionRate <= 0) {
                                sessionRate = if (sampleRate > 0) sampleRate else 44100
                            }
                            val pcm = if (sampleRate > 0 && sampleRate != sessionRate) {
                                AudioMath.resample(samplesIn, sampleRate, sessionRate)
                            } else samplesIn
                            samples.add(pcm)
                            main.post {
                                if (token != playToken) return@post
                                if (!player.isActive) player.start(sessionRate, prebufferMs = 800, bufferMs = 1000)
                                player.append(pcm, gapBeforeMs = gapMs)
                            }
                        }
                    })
                }
                if (token != playToken) return@launch
                withContext(Dispatchers.Main) {
                    if (token != playToken || _binding == null) return@withContext
                    player.markFinished()
                    job = null
                    b.btnStudioPlay.isEnabled = true
                    b.btnStudioStop.isEnabled = false
                    b.btnStudioSave.visibility = if (samples.size > 0) View.VISIBLE else View.GONE
                    b.tvStudioStatus.text = "朗读完成（${sessionEngine.ifBlank { "服务端" }}），可保存 WAV 或再次朗读。"
                }
            } catch (_: CancellationException) {
                // 用户停止
            } catch (e: Throwable) {
                if (token == playToken) finishWith("合成失败：${e.message ?: "未知错误"}", true)
            }
        }
    }

    private fun stopPlayback() {
        val active = job?.isActive == true
        playToken++
        job?.cancel()
        job = null
        if (active) ClientSession.cancel()
        if (::player.isInitialized) runCatching { player.stop() }
        val b = _binding ?: return
        b.btnStudioPlay.isEnabled = true
        b.btnStudioStop.isEnabled = false
        if (active) b.tvStudioStatus.text = "已停止"
    }

    private fun finishWith(message: String, error: Boolean) {
        job = null
        playToken++
        if (error && ::player.isInitialized) runCatching { player.stop() }
        val b = _binding ?: return
        b.btnStudioPlay.isEnabled = true
        b.btnStudioStop.isEnabled = false
        b.tvStudioStatus.text = message
        if (error) Ui.toast(context?.applicationContext, message)
    }

    private fun saveWav() {
        val ctx = context?.applicationContext ?: return
        val rate = sessionRate
        if (samples.size == 0 || rate <= 0) {
            Ui.toast(ctx, "还没有可保存的音频")
            return
        }
        val arr = samples.toArray()
        val dir = ctx.getExternalFilesDir(android.os.Environment.DIRECTORY_MUSIC) ?: ctx.filesDir
        dir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val target = File(dir, "龙猫共享朗读_$stamp.wav")
        try {
            val tmp = TempAudio.write(ctx, arr, rate)
            tmp.copyTo(target, overwrite = true)
            runCatching { tmp.delete() }
            Ui.toast(ctx, "已保存：${target.absolutePath}")
        } catch (e: Throwable) {
            Ui.toast(ctx, "保存失败：${e.message ?: "未知错误"}")
        }
    }

    private fun msText(ms: Int): String {
        val sec = ms / 1000
        return "%d:%02d".format(Locale.US, sec / 60, sec % 60)
    }

    private fun langLabel(code: String): String = when (code) {
        "zh" -> "中文"
        "en" -> "英语"
        "ja" -> "日语"
        "ko" -> "韩语"
        "de" -> "德语"
        "fr" -> "法语"
        "it" -> "意大利语"
        "pt" -> "葡萄牙语"
        "es" -> "西班牙语"
        "ru" -> "俄语"
        else -> code
    }

    private class FloatList {
        private var data = FloatArray(4096)
        var size = 0
            private set

        fun clear() {
            size = 0
        }

        fun add(src: FloatArray) {
            if (size + src.size > data.size) {
                var cap = data.size * 2
                while (cap < size + src.size) cap *= 2
                data = data.copyOf(cap)
            }
            System.arraycopy(src, 0, data, size, src.size)
            size += src.size
        }

        fun toArray(): FloatArray = data.copyOf(size)
    }
}