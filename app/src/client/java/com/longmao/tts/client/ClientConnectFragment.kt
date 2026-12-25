package com.longmao.tts.client

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.longmao.tts.databinding.FragmentClientConnectBinding
import com.longmao.tts.share.ShareServer
import com.longmao.tts.tts.SystemTtsSetup
import com.longmao.tts.ui.AboutActivity
import com.longmao.tts.ui.Ui
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import org.json.JSONObject

/** 客户端连接页：服务端地址/配对码连接、局域网搜索、系统 TTS 引擎引导与自检。 */
class ClientConnectFragment : Fragment() {

    private var _binding: FragmentClientConnectBinding? = null
    private val binding get() = _binding!!

    private val main = Handler(Looper.getMainLooper())
    private var connecting = false
    private var searching = false
    private var systemTts: TextToSpeech? = null
    private var systemTtsTesting = false
    private var systemTestToken = 0
    private var testTts: TextToSpeech? = null

    private val sessionListener: () -> Unit = { main.post { refreshConnection() } }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentClientConnectBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val app = requireContext().applicationContext
        val prefs = ClientPrefs(app)
        binding.etConnHost.setText(prefs.host)
        binding.etConnPort.setText(prefs.port.toString())

        binding.btnConnConnect.setOnClickListener { doConnect() }
        binding.btnConnDisconnect.setOnClickListener {
            ClientSession.disconnect()
            refreshConnection()
            Ui.toast(app, "已断开连接")
        }
        binding.btnConnSearch.setOnClickListener { doSearch() }
        binding.btnClientTtsSettings.setOnClickListener {
            try {
                startActivity(SystemTtsSetup.settingsIntent())
            } catch (e: Exception) {
                Ui.toast(app, "无法打开系统 TTS 设置：${e.message ?: "未知错误"}")
            }
        }
        binding.btnClientTtsTest.setOnClickListener { testSystemTts() }
        binding.cardClientAbout.setOnClickListener {
            startActivity(Intent(requireContext(), AboutActivity::class.java))
        }
        refreshConnection()
        refreshTtsCard()
    }

    override fun onResume() {
        super.onResume()
        ClientSession.addListener(sessionListener)
        refreshConnection()
        refreshTtsCard()
    }

    override fun onPause() {
        super.onPause()
        ClientSession.removeListener(sessionListener)
    }

    override fun onDestroyView() {
        ClientSession.removeListener(sessionListener)
        releaseSystemTts()
        _binding = null
        super.onDestroyView()
    }

    private fun refreshConnection() {
        val b = _binding ?: return
        val info = ClientSession.info
        val connected = ClientSession.isConnected && info != null
        Ui.bindBadge(b.tvConnBadge, if (connected) "已连接" else "未连接", connected)
        b.btnConnDisconnect.isEnabled = connected
        if (connected && info != null) {
            val prefs = ClientPrefs(requireContext().applicationContext)
            b.tvConnStatus.text = buildString {
                append("✓ 已连接 ${prefs.host}:${prefs.port}\n")
                append("服务端：${info.name}${if (info.version.isNotBlank()) " v${info.version}" else ""}\n")
                append("当前音色：${info.voice.ifBlank { "未知" }} · 引擎：${info.engineLabel}\n")
                if (info.languages.isNotEmpty()) {
                    append("支持语种：${info.languages.joinToString(" / ") { langLabel(it) }}")
                }
            }
        } else {
            b.tvConnStatus.text = buildString {
                append("尚未连接。\n")
                append("1. 在服务端「离线包」页底部打开「局域网 TTS 共享」，查看地址与 6 位配对码；\n")
                append("2. 两台设备连接同一 Wi-Fi，或由服务端开启热点后本机加入；\n")
                append("3. 填写服务端地址与配对码，点「连接」；也可先点「搜索局域网」自动填入地址。")
                val err = ClientSession.lastError
                if (!err.isNullOrBlank()) append("\n上次失败：$err")
            }
        }
    }

    private fun doConnect() {
        if (connecting) return
        val app = requireContext().applicationContext
        val host = binding.etConnHost.text.toString().trim()
        val port = binding.etConnPort.text.toString().trim().toIntOrNull()?.coerceIn(1024, 65535) ?: 18765
        val code = binding.etConnCode.text.toString().trim()
        if (host.isEmpty()) {
            Ui.toast(app, "请填写服务端地址")
            return
        }
        val prefs = ClientPrefs(app)
        if (code.isEmpty() && prefs.token.isNullOrBlank()) {
            Ui.toast(app, "首次连接请填写服务端显示的 6 位配对码")
            return
        }
        Ui.hideKeyboard(binding.etConnCode)
        connecting = true
        binding.btnConnConnect.isEnabled = false
        binding.btnConnConnect.text = "连接中…"
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                ClientSession.connect(app, host, port, code.ifBlank { null })
            }
            connecting = false
            if (_binding == null) return@launch
            binding.btnConnConnect.isEnabled = true
            binding.btnConnConnect.text = "连接"
            if (res.ok && res.info != null) {
                binding.etConnCode.setText("")
                Ui.toast(app, "已连接：音色「${res.info.voice.ifBlank { "未知" }}」· ${res.info.engineLabel}")
            } else {
                if (res.code == "BAD_AUTH") ClientPrefs(app).clearSessionToken()
                Ui.toast(app, "连接失败：${res.message ?: res.code ?: "未知错误"}")
            }
            refreshConnection()
            refreshTtsCard()
        }
    }

    private fun doSearch() {
        if (searching) return
        val app = requireContext().applicationContext
        searching = true
        binding.btnConnSearch.isEnabled = false
        binding.btnConnSearch.text = "搜索中…"
        lifecycleScope.launch {
            val found = withContext(Dispatchers.IO) { ShareServer.discover(1600) }
            searching = false
            if (_binding == null) return@launch
            binding.btnConnSearch.isEnabled = true
            binding.btnConnSearch.text = "搜索局域网"
            if (found.isEmpty()) {
                Ui.toast(app, "未搜索到服务端。请确认服务端已开启共享、两台设备在同一 Wi-Fi/热点，或手动填写地址。")
                return@launch
            }
            val labels = found.map { f ->
                val host = f.optString("host")
                val port = f.optInt("port", 18765)
                val voice = f.optString("voice").ifBlank { "未知音色" }
                val engine = f.optString("engine").ifBlank { "" }
                "$host:$port · $voice${if (engine.isNotBlank()) " · $engine" else ""}"
            }.toTypedArray()
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("发现 ${found.size} 个服务端")
                .setItems(labels) { _, which ->
                    val f: JSONObject = found[which]
                    binding.etConnHost.setText(f.optString("host"))
                    binding.etConnPort.setText(f.optInt("port", 18765).toString())
                    Ui.toast(app, "已填入地址，请填写配对码后点「连接」")
                }
                .setNegativeButton("取消", null)
                .show()
        }
    }

    private fun refreshTtsCard() {
        val b = _binding ?: return
        val ctx = context?.applicationContext ?: return
        val registered = SystemTtsSetup.isServiceRegistered(ctx)
        val defaultEngine = SystemTtsSetup.defaultEngine(ctx)
        val isDefault = defaultEngine == ctx.packageName
        val info = ClientPrefs(ctx).loadServerInfo()
        val badge = when {
            !registered -> "未识别"
            isDefault -> "系统默认"
            else -> "已注册"
        }
        Ui.bindBadge(b.tvClientTtsBadge, badge, registered && isDefault)
        val ownName = getString(com.longmao.tts.R.string.app_name)
        b.tvClientTtsStatus.text = buildString {
            if (registered) append("✓ 系统已识别「$ownName」为 TTS 引擎。\n")
            else append("✗ 系统未识别到本应用的 TTS 引擎，请重新安装完整 APK。\n")
            if (isDefault) append("✓ 当前是系统默认 TTS 引擎，其它应用可直接调用。\n")
            else append("当前系统默认引擎：${SystemTtsSetup.engineDisplayName(ctx, defaultEngine)}；点「系统 TTS 设置」把首选引擎改为「$ownName」。\n")
            if (info != null && info.voice.isNotBlank() && info.languages.isNotEmpty()) {
                val prefix = if (ClientSession.isConnected) "当前服务端音色" else "上次连接音色"
                append("$prefix：${info.voice} · ${info.engineLabel}，支持 ${info.languages.size} 种语种；系统调用时需服务端在线且空闲。")
            } else {
                append("尚未从服务端获取音色信息：请先成功连接一次服务端，系统 TTS 才可被其它应用调用。")
            }
        }
    }

    private fun testSystemTts() {
        val appCtx = context?.applicationContext ?: return
        if (systemTtsTesting) {
            Ui.toast(appCtx, "正在测试系统朗读，请稍候")
            return
        }
        val info = ClientPrefs(appCtx).loadServerInfo()
        if (info == null || info.voice.isBlank()) {
            Ui.toast(appCtx, "请先成功连接一次服务端，再测试系统朗读")
            return
        }
        releaseSystemTts()
        val token = ++systemTestToken
        systemTtsTesting = true
        _binding?.btnClientTtsTest?.isEnabled = false
        _binding?.btnClientTtsTest?.text = "正在准备…"
        val tts = try {
            TextToSpeech(appCtx, { status ->
                main.post {
                    if (token != systemTestToken) return@post
                    if (status != TextToSpeech.SUCCESS) {
                        Log.w(TAG, "bind system TTS failed: $status")
                        finishSystemTtsTest("无法启动系统朗读，请确认系统 TTS 服务可用", true)
                        return@post
                    }
                    val ready = systemTts ?: return@post
                    ready.language = Locale.SIMPLIFIED_CHINESE
                    ready.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            main.post {
                                if (token == systemTestToken && _binding != null) {
                                    _binding!!.btnClientTtsTest.text = "正在朗读…"
                                }
                            }
                        }

                        override fun onDone(utteranceId: String?) {
                            main.post {
                                if (token == systemTestToken) finishSystemTtsTest("系统朗读完成，其它应用可通过系统 TTS 调用")
                            }
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            main.post {
                                if (token == systemTestToken) finishSystemTtsTest("系统朗读失败（服务端未连接或正忙）", true)
                            }
                        }

                        override fun onError(utteranceId: String?, errorCode: Int) {
                            main.post {
                                if (token == systemTestToken) {
                                    Log.w(TAG, "system TTS test failed: $errorCode")
                                    finishSystemTtsTest("系统朗读失败（服务端未连接或正忙）", true)
                                }
                            }
                        }
                    })
                    val result = ready.speak(SYSTEM_TTS_TEST_TEXT, TextToSpeech.QUEUE_FLUSH, null, "longmao-client-test")
                    if (result != TextToSpeech.SUCCESS) {
                        finishSystemTtsTest("系统拒绝了朗读请求（$result）", true)
                    } else {
                        _binding?.btnClientTtsTest?.text = "正在朗读…"
                    }
                }
            }, appCtx.packageName)
        } catch (e: Throwable) {
            null
        }
        if (tts == null) {
            finishSystemTtsTest("无法创建系统 TTS 客户端", true)
            return
        }
        systemTts = tts
        main.postDelayed({
            if (token == systemTestToken && systemTtsTesting) {
                finishSystemTtsTest("系统朗读超时（25 秒内没有完成，请检查服务端连接与忙碌状态）", true)
            }
        }, 25_000L)
    }

    private fun finishSystemTtsTest(message: String, error: Boolean = false) {
        releaseSystemTts()
        val b = _binding ?: return
        b.btnClientTtsTest.isEnabled = true
        b.btnClientTtsTest.text = "测试系统朗读"
        Ui.toast(context?.applicationContext, message)
        Log.i(TAG, "client system TTS self-test: $message${if (error) " (error)" else ""}")
    }

    private fun releaseSystemTts() {
        systemTestToken++
        systemTtsTesting = false
        val tts = systemTts
        systemTts = null
        if (tts != null) {
            runCatching {
                tts.stop()
                tts.shutdown()
            }
        }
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

    companion object {
        private const val TAG = "LongmaoClientConnect"
        private const val SYSTEM_TTS_TEST_TEXT = "你好，我是龙猫共享语音，正在通过局域网为你朗读。"
    }
}