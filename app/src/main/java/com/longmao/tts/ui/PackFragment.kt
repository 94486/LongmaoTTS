package com.longmao.tts.ui

import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.longmao.tts.App
import com.longmao.tts.BuildConfig
import com.longmao.tts.R
import com.longmao.tts.core.Fmt
import com.longmao.tts.core.Plan
import com.longmao.tts.databinding.FragmentPackBinding
import com.longmao.tts.pack.PackManager
import com.longmao.tts.share.ShareBus
import com.longmao.tts.share.SharePrefs
import com.longmao.tts.share.ShareService
import com.longmao.tts.tts.QwenEngine
import com.longmao.tts.tts.SystemTtsSetup
import com.longmao.tts.tts.VoxEngine
import com.longmao.tts.voice.VoiceCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/** 离线包页：统一包（VoxCPM 1.5 + Qwen3）；一次导入、校验、移除与运行说明。 */
class PackFragment : Fragment() {

    private var _binding: FragmentPackBinding? = null
    private val binding get() = _binding!!

    private val graph get() = (requireActivity().application as App).graph
    private val main = Handler(Looper.getMainLooper())

    private var importing = false
    private var verifying = false
    private var importJob: Job? = null
    private var verifyJob: Job? = null
    private var systemTts: TextToSpeech? = null
    private var systemTtsTesting = false
    private var systemTestToken = 0
    private var updatingShareSwitch = false
    private var shareAutoStarting = false
    private var shareListenerAttached = false
    private val shareListener: () -> Unit = { main.post { refreshShareCard() } }

    private val packPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) startImport(uri)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentPackBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.planChipPack.text = Plan.displayName
        binding.tvPackRecommend.text = "对应离线包：${Plan.packFileName}"
        binding.tvAbout.text = buildString {
            append("龙猫TTS ${BuildConfig.VERSION_NAME} · ${Plan.displayName} · 作者：略懂的大龙猫\n")
            append("离线包只存放模型与运行时，APK 只包含界面和调用层。\n")
            append("模型：VoxCPM 1.5（默认）· Qwen3-TTS-0.6B，均为 Apache-2.0。\n")
            append("开源许可：AGPL-3.0-only · 源码与第三方声明：https://github.com/94486/LongmaoTTS")
        }

        binding.btnPackImport.setOnClickListener { launchPicker() }
        binding.btnPackVerify.setOnClickListener { verifyPack() }
        binding.btnPackRemove.setOnClickListener { confirmRemove() }
        binding.btnSystemTtsSettings.setOnClickListener { openSystemTtsSettings() }
        binding.btnSystemTtsTest.setOnClickListener { testSystemTts() }
        binding.switchShareService.setOnCheckedChangeListener { _, checked ->
            if (updatingShareSwitch) return@setOnCheckedChangeListener
            val ctx = context?.applicationContext ?: return@setOnCheckedChangeListener
            if (checked) {
                SharePrefs(ctx).enabled = true
                ShareService.start(ctx)
                main.postDelayed({ refreshShareCard() }, 350)
            } else {
                ShareService.stop(ctx)
                main.postDelayed({ refreshShareCard() }, 250)
            }
        }
        binding.btnShareResetCode.setOnClickListener { confirmResetShareCode() }
        binding.btnShareDisconnect.setOnClickListener {
            graph.shareServer.disconnectClient()
            Ui.toast(context?.applicationContext, "已断开当前连接的设备")
            refreshShareCard()
        }
        refreshSystemTtsCard()
        refreshShareCard()
        refresh()
    }

    override fun onResume() {
        super.onResume()
        if (_binding != null) {
            refreshSystemTtsCard()
            refreshShareCard()
            if (!shareListenerAttached) {
                ShareBus.addListener(shareListener)
                shareListenerAttached = true
            }
        }
    }

    override fun onPause() {
        super.onPause()
        if (shareListenerAttached) {
            ShareBus.removeListener(shareListener)
            shareListenerAttached = false
        }
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden && !importing && !verifying) {
            refresh()
            refreshSystemTtsCard()
            refreshShareCard()
        }
        if (hidden && shareListenerAttached) {
            ShareBus.removeListener(shareListener)
            shareListenerAttached = false
        } else if (!hidden && isResumed && !shareListenerAttached) {
            ShareBus.addListener(shareListener)
            shareListenerAttached = true
        }
    }

    private fun confirmResetShareCode() {
        val ctx = context?.applicationContext ?: return
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("重置配对码？")
            .setMessage("重置后会生成新的 6 位配对码，并断开已配对设备；对方需要重新输入新配对码。")
            .setNegativeButton("取消", null)
            .setPositiveButton("重置") { _, _ ->
                val code = SharePrefs(ctx).rotatePairCode()
                graph.shareServer.disconnectClient()
                Ui.toast(ctx, "新配对码：$code")
                refreshShareCard()
            }
            .show()
    }

    private fun refreshShareCard() {
        val b = _binding ?: return
        val ctx = context?.applicationContext ?: return
        val status = graph.shareServer.status()
        val sPrefs = SharePrefs(ctx)
        val running = status.running
        if (!running && sPrefs.enabled && !shareAutoStarting) {
            // 进程被杀后服务未在跑但用户之前开着共享：自动拉起一次前台服务
            shareAutoStarting = true
            ShareService.start(ctx)
            main.postDelayed({
                shareAutoStarting = false
                refreshShareCard()
            }, 600)
        }
        updatingShareSwitch = true
        b.switchShareService.isChecked = running
        updatingShareSwitch = false
        val badge = when {
            !running -> "未开启"
            status.serving -> "服务中"
            status.clientConnected -> "已连接"
            else -> "运行中"
        }
        Ui.bindBadge(b.tvShareBadge, badge, running)
        b.btnShareDisconnect.isEnabled = status.clientConnected
        b.tvShareAddress.text = if (status.addresses.isEmpty()) {
            "地址：尚未连接局域网（请先连接 Wi-Fi 或开启热点）"
        } else {
            "地址：" + status.addresses.joinToString(" / ") { "$it:${status.port}" } +
                if (status.addresses.size > 1) "（客户端任选其一）" else ""
        }
        b.tvShareCode.text = buildString {
            append("配对码：${status.pairCode}")
            if (status.clientConnected) {
                append("  · 已连接设备：${status.clientName ?: "客户端"}")
            } else if (status.clientPaired) {
                append("  · 已配对：${status.clientName ?: "客户端"}（可直接自动重连）")
            }
        }
        b.tvShareStatus.text = buildString {
            if (!running) {
                append("共享服务未开启。开启后，另一台安装「龙猫TTS 客户端」的设备可通过局域网使用本机朗读。")
                if (!status.lastError.isNullOrBlank()) append("\n上次启动失败：${status.lastError}")
            } else {
                if (status.clientConnected) {
                    append("已连接：${status.clientName ?: "客户端"} · ")
                    append(if (status.serving) "正在朗读。" else "空闲。")
                } else {
                    append("共享服务已开启，等待客户端连接。")
                }
                val voice = status.activeVoiceName ?: graph.prefs.activeVoiceId?.let { graph.voiceStore.get(it)?.name }
                if (voice.isNullOrBlank()) {
                    append("\n当前没有可用音色，请先在「音色」页选择。")
                } else {
                    append("\n当前服务音色：$voice")
                    status.activeEngineLabel?.let { append("（$it）") }
                    append("。")
                }
            }
        }
    }

    private fun usableSystemVoiceCount(): Int {
        val pack = graph.packManager.installed() ?: return 0
        val voxOk = pack.hasVox && VoxEngine.isRuntimeSupported()
        val qwenOk = pack.hasQwen
        if (!voxOk && !qwenOk) return 0
        val store = graph.voiceStore
        return store.list().count { p ->
            store.hasAudio(p) && (
                (voxOk && VoiceCompat.isUsableFor(VoiceCompat.ENGINE_VOXCPM, true, p.durationMs, p.promptText)) ||
                    (qwenOk && VoiceCompat.isUsableFor(VoiceCompat.ENGINE_QWEN3, true, p.durationMs, p.promptText))
                )
        }
    }

    private fun refreshSystemTtsCard() {
        val b = _binding ?: return
        val ctx = context ?: return
        val registered = SystemTtsSetup.isServiceRegistered(ctx)
        val defaultEngine = SystemTtsSetup.defaultEngine(ctx)
        val isDefault = defaultEngine == ctx.packageName
        val pack = graph.packManager.installed()
        val voices = usableSystemVoiceCount()
        val badge = when {
            !registered -> "未识别"
            isDefault -> "系统默认"
            else -> "已注册"
        }
        Ui.bindBadge(b.tvSystemTtsBadge, badge, registered && isDefault)
        val ownName = getString(R.string.app_name)
        b.tvSystemTtsStatus.text = buildString {
            if (registered) {
                append("✓ 系统已识别「$ownName」为 TTS 引擎。\n")
            } else {
                append("✗ 系统未识别到本应用的 TTS 引擎，请重新安装完整 APK。\n")
            }
            if (isDefault) {
                append("✓ 当前是系统默认 TTS 引擎，其它应用可直接调用。\n")
            } else {
                append("当前系统默认：${SystemTtsSetup.engineDisplayName(ctx, defaultEngine)}\n")
                append("点「系统 TTS 设置」可把首选引擎改为「$ownName」。\n")
            }
            when {
                pack == null -> append("尚未导入离线包，系统 TTS 暂无可用音色。")
                voices == 0 -> append("已导入离线包，但没有可用音色；请在「音色」页准备至少一个可用音色。")
                else -> append("离线包已就绪，可用音色 $voices 个；其它应用调用时按语种与引擎自动匹配。")
            }
        }
    }

    private fun openSystemTtsSettings() {
        try {
            startActivity(SystemTtsSetup.settingsIntent())
        } catch (e: Exception) {
            Ui.toast(context?.applicationContext, "无法打开系统 TTS 设置：${e.message ?: "未知错误"}")
        }
    }

    private fun testSystemTts() {
        val appCtx = context?.applicationContext ?: return
        if (systemTtsTesting) {
            Ui.toast(appCtx, "正在测试系统朗读，请稍候")
            return
        }
        if (usableSystemVoiceCount() == 0) {
            Ui.toast(appCtx, "请先导入离线包并在「音色」页准备可用音色")
            return
        }
        releaseSystemTts()
        val token = ++systemTestToken
        systemTtsTesting = true
        _binding?.btnSystemTtsTest?.isEnabled = false
        _binding?.btnSystemTtsTest?.text = "正在准备…"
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
                                    _binding!!.btnSystemTtsTest.text = "正在朗读…"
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
                                if (token == systemTestToken) finishSystemTtsTest("系统朗读失败", true)
                            }
                        }

                        override fun onError(utteranceId: String?, errorCode: Int) {
                            main.post {
                                if (token == systemTestToken) {
                                    Log.w(TAG, "system TTS test failed: $errorCode")
                                    finishSystemTtsTest("系统朗读失败（音频服务异常，请稍后重试）", true)
                                }
                            }
                        }
                    })
                    val result = ready.speak(SYSTEM_TTS_TEST_TEXT, TextToSpeech.QUEUE_FLUSH, null, "longmao-system-test")
                    if (result != TextToSpeech.SUCCESS) {
                        finishSystemTtsTest("系统拒绝了朗读请求（$result）", true)
                    } else {
                        _binding?.btnSystemTtsTest?.text = "正在朗读…"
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
                finishSystemTtsTest("系统朗读超时（20 秒内没有完成）", true)
            }
        }, 20_000L)
    }

    private fun finishSystemTtsTest(message: String, error: Boolean = false) {
        releaseSystemTts()
        val b = _binding ?: return
        b.btnSystemTtsTest.isEnabled = true
        b.btnSystemTtsTest.text = "测试系统朗读"
        Ui.toast(context?.applicationContext, message)
        Log.i(TAG, "system TTS self-test: $message${if (error) " (error)" else ""}")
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

    private fun engineLabel(id: String): String = when (id) {
        "voxcpm" -> "VoxCPM 1.5"
        "qwen3" -> "Qwen3-TTS-0.6B"
        else -> id
    }

    fun launchPicker() {
        if (importing) {
            Ui.toast(view, "正在导入，请稍候")
            return
        }
        try {
            packPicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
        } catch (e: Exception) {
            Ui.toast(view, "没有可用的文件选择器")
        }
    }

    private fun startImport(uri: Uri) {
        if (importing) return
        if (graph.packManager.isBusy) {
            Ui.toast(view, "正在处理离线包，请稍候再试")
            refresh()
            return
        }
        importing = true
        verifying = false
        verifyJob?.cancel()
        renderProgress(PackManager.ImportProgress(0f, "读取离线包", "准备中…"))
        refresh()
        importJob = lifecycleScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                graph.packManager.importFromUri(uri) { p ->
                    main.post {
                        if (importing && _binding != null) renderProgress(p)
                    }
                }
            }
            importing = false
            if (!isAdded) return@launch
            when (outcome) {
                is PackManager.ImportOutcome.Success -> {
                    val pack = outcome.pack
                    val runtimeRestartNeeded = withContext(Dispatchers.IO) {
                        val qwenLoadedBefore = graph.qwenEngine.loadedRuntimeSignature
                        val voxLoadedBefore = graph.voxEngine.loadedRuntimeSignature
                        // 模型目录已替换，释放两个引擎的旧句柄，下次合成用新文件重新加载
                        graph.voxEngine.release()
                        graph.qwenEngine.release()
                        if (pack.hasVox) {
                            graph.voiceStore.provisionDemoIfNeeded(
                                pack.rootDir,
                                pack.manifest.version,
                                graph.prefs.demoSeededPackVersion
                            ) {
                                graph.prefs.demoSeededPackVersion = pack.manifest.version
                            }
                        }
                        // 进程内已加载的 .so 无法卸载；任一运行时内容变化时新包要重启 App 才真正生效
                        val qwenChanged = qwenLoadedBefore != null &&
                            qwenLoadedBefore != QwenEngine.runtimeSignature(File(pack.rootDir, "runtime"))
                        val voxChanged = voxLoadedBefore != null &&
                            voxLoadedBefore != QwenEngine.runtimeSignature(File(pack.rootDir, "runtime/voxcpm"))
                        qwenChanged || voxChanged
                    }
                    val store = graph.voiceStore
                    val active = graph.prefs.activeVoiceId?.let { store.get(it) }
                    val voxSupported = pack.hasVox && VoxEngine.isRuntimeSupported()
                    val qwenSupported = pack.hasQwen
                    if (active == null || !store.hasAudio(active) ||
                        !VoiceCompat.isUsableForInstalled(voxSupported, qwenSupported, true, active.durationMs, active.promptText)
                    ) {
                        val usable = store.list().firstOrNull {
                            store.hasAudio(it) &&
                                VoiceCompat.isUsableForInstalled(voxSupported, qwenSupported, true, it.durationMs, it.promptText)
                        }
                        if (usable != null) graph.prefs.activeVoiceId = usable.id
                    }
                    // 新包总是双引擎；设备跑不了 VoxCPM 时切到 Qwen3，其余保留用户已选引擎（首次导入默认 VoxCPM）
                    if (!voxSupported && qwenSupported) {
                        graph.prefs.synthEngine = VoiceCompat.ENGINE_QWEN3
                    }
                    val main2 = activity as? MainActivity
                    val backToStudio = main2?.consumeReturnToStudio() == true
                    if (_binding != null) refresh()
                    val msg = if (graph.prefs.synthEngine == VoiceCompat.ENGINE_VOXCPM) {
                        "离线包已导入：当前默认使用 VoxCPM 1.5，可在合成页切换 Qwen3"
                    } else {
                        "离线包已导入：当前默认使用 Qwen3，可在合成页切换 VoxCPM"
                    }
                    val ctx = context
                    if (ctx != null) Ui.toast(ctx, msg)
                    if (backToStudio) main2?.showTab(MainActivity.TAG_STUDIO)
                    if (runtimeRestartNeeded && isAdded) {
                        MaterialAlertDialogBuilder(requireContext())
                            .setTitle("建议重启 App")
                            .setMessage("离线包已导入，但新包的原生运行时组件与当前进程已加载版本不同。\n请完全退出并重新打开 App，新运行时才会生效。")
                            .setPositiveButton("知道了", null)
                            .show()
                    }
                }
                is PackManager.ImportOutcome.Failure -> {
                    if (_binding == null || !isAdded) return@launch
                    refresh()
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle("导入失败")
                        .setMessage(outcome.message + "\n\n原有模型没有被改动。")
                        .setPositiveButton("知道了", null)
                        .show()
                }
            }
        }
    }

    private fun renderProgress(p: PackManager.ImportProgress) {
        val b = _binding ?: return
        b.tvImportTitle.text = p.title
        b.tvImportDetail.text = p.detail
        val pct = (p.fraction * 100f).toInt().coerceIn(0, 100)
        b.progressImport.progress = pct
        b.tvImportPercent.text = "$pct%"
    }

    private fun verifyPack() {
        if (verifying || importing) return
        if (graph.packManager.isBusy) {
            Ui.toast(view, "正在处理离线包，请稍候")
            return
        }
        verifying = true
        refresh()
        verifyJob = lifecycleScope.launch {
            val err = withContext(Dispatchers.IO) {
                graph.packManager.verifyInstalled { fraction, msg ->
                    main.post {
                        if (verifying && _binding != null) {
                            setDetailStatus("$msg（${(fraction * 100).toInt()}%）")
                        }
                    }
                }
            }
            verifying = false
            if (!isAdded || _binding == null) return@launch
            refresh()
            if (err == null) {
                setDetailStatus("最近校验：通过 · ${Fmt.dateTime(System.currentTimeMillis())}")
                Ui.toast(context?.applicationContext, "校验通过，离线包完整")
            } else {
                setDetailStatus("校验失败：$err")
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle("离线包校验失败")
                    .setMessage("$err\n\n建议点「重新导入」用完整的离线包覆盖修复。")
                    .setPositiveButton("知道了", null)
                    .show()
            }
        }
    }

    private fun setDetailStatus(text: String) {
        val b = _binding ?: return
        b.tvPackDetail.text = text
        Ui.visible(b.tvPackDetail, true)
    }

    private fun confirmRemove() {
        if (importing) return
        if (graph.packManager.isBusy) {
            Ui.toast(view, "正在处理离线包，请稍候")
            return
        }
        val sizeText = graph.packManager.installed()?.let { "（约 ${Fmt.mb(it.manifest.totalBytes)}）" }.orEmpty()
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("移除离线包？")
            .setMessage("将删除已安装的全部模型与运行时$sizeText，你的音色库会保留。之后需要重新导入离线包才能合成。")
            .setNegativeButton("取消", null)
            .setPositiveButton("移除") { _, _ ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        graph.voxEngine.release()
                        graph.qwenEngine.release()
                        graph.packManager.uninstall()
                    }
                    if (isAdded && _binding != null) {
                        refresh()
                        Ui.toast(context?.applicationContext, "已移除离线包")
                    }
                }
            }
            .show()
    }

    private fun refreshRuntimeSection() {
        val b = _binding ?: return
        val hasVox = graph.packManager.installed()?.hasVox == true && VoxEngine.isRuntimeSupported()
        Ui.visible(b.cardRuntime, !importing && hasVox)
        if (!hasVox) return
        val qwenState = if (graph.qwenEngine.isLoaded) graph.qwenEngine.accelerationSummary() else "尚未加载"
        val voxState = if (graph.voxEngine.isLoaded) graph.voxEngine.backend else "尚未加载（首次合成时探测 HTP / OpenCL）"
        b.tvRuntimeNote.text = buildString {
            append("Qwen3：$qwenState\n")
            append("VoxCPM：$voxState\n")
            append("切换引擎时会先释放另一引擎占用的内存；VoxCPM 首次启用 HTP 需编译一次计算图，缓存保存在应用私有目录。")
        }
    }

    private fun refresh() {
        val b = _binding ?: return
        val pack = graph.packManager.installed()
        Ui.visible(b.cardPackImporting, importing)
        Ui.visible(b.cardPack, !importing)

        if (pack != null) {
            Ui.bindBadge(b.tvPackBadge, "已就绪", true)
            b.tvPackTitle.text = "完整离线包 · VoxCPM 1.5 + Qwen3"
            b.tvPackDesc.text = if (graph.prefs.synthEngine == VoiceCompat.ENGINE_VOXCPM) {
                "已校验并启用 · 当前主引擎为 VoxCPM 1.5，可在「合成」页切换到 Qwen3-TTS-0.6B。"
            } else {
                "已校验并启用 · 当前主引擎为 Qwen3-TTS-0.6B，可在「合成」页切换到 VoxCPM 1.5。"
            }
            b.tvPackDetail.text = buildString {
                val engines = pack.manifest.engines.joinToString(" + ") { engineLabel(it) }
                append("方案：${Plan.displayName}\n")
                append("版本：${pack.manifest.versionName}（v${pack.manifest.version}）· ${pack.manifest.files.size} 个文件\n")
                append("引擎：$engines\n")
                append("大小：解压 ${Fmt.mb(pack.manifest.totalBytes)} · 压缩包 ${Fmt.mb(pack.zipSize)}\n")
                append("导入：${Fmt.dateTime(pack.installedAt)}" + if (pack.zipName.isNotBlank()) " · ${pack.zipName}" else "")
            }
            Ui.visible(b.tvPackDetail, true)
            b.btnPackImport.text = "重新导入离线包"
            Ui.visible(b.btnPackVerify, true)
            b.btnPackVerify.isEnabled = !verifying
            b.btnPackVerify.text = if (verifying) "校验中…" else "校验"
            Ui.visible(b.btnPackRemove, true)
        } else {
            Ui.bindBadge(b.tvPackBadge, "未安装", false)
            b.tvPackTitle.text = "完整离线包 · VoxCPM 1.5 + Qwen3"
            b.tvPackDesc.text = "约 2.2 GB（解压约 2.6 GB），包含 VoxCPM 1.5（默认）与 Qwen3-TTS-0.6B。\n导入时逐个校验文件，失败不会改动现有模型；建议预留约 10 GB 空间。"
            Ui.visible(b.tvPackDetail, false)
            b.btnPackImport.text = "导入离线包 (.zip)"
            Ui.visible(b.btnPackVerify, false)
            Ui.visible(b.btnPackRemove, false)
        }
        b.btnPackImport.isEnabled = !importing && !verifying

        refreshRuntimeSection()

        val warn = Plan.socMismatchWarning()
        Ui.visible(b.cardSocWarn, warn != null)
        if (warn != null) b.tvSocWarn.text = warn
        refreshSystemTtsCard()
    }

    override fun onDestroyView() {
        // 导入/校验任务挂在 Fragment lifecycleScope，旋转重建视图时不中断
        releaseSystemTts()
        _binding = null
        super.onDestroyView()
    }

    companion object {
        private const val TAG = "LongmaoSystemTts"
        private const val SYSTEM_TTS_TEST_TEXT = "你好，我是龙猫TTS，现在可以被系统和其它应用调用。"
    }
}