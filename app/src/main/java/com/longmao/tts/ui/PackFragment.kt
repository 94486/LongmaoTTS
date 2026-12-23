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
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.longmao.tts.App
import com.longmao.tts.BuildConfig
import com.longmao.tts.R
import com.longmao.tts.core.Fmt
import com.longmao.tts.core.Plan
import com.longmao.tts.databinding.FragmentPackBinding
import com.longmao.tts.pack.PackManager
import com.longmao.tts.tts.QwenEngine
import com.longmao.tts.tts.SystemTtsSetup
import com.longmao.tts.voice.VoiceCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/** 离线包页：统一包（ZipVoice + Qwen3）；一次导入、校验、移除与运行设置。 */
class PackFragment : Fragment() {

    private var _binding: FragmentPackBinding? = null
    private val binding get() = _binding!!

    private val graph get() = (requireActivity().application as App).graph
    private val main = Handler(Looper.getMainLooper())

    private var importing = false
    private var verifying = false
    private var updatingChips = false
    private var importJob: Job? = null
    private var verifyJob: Job? = null
    private var systemTts: TextToSpeech? = null
    private var systemTtsTesting = false
    private var systemTestToken = 0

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
        binding.tvAboutPack.text = aboutPackText()
        binding.tvAbout.text = buildString {
            append("龙猫TTS ${BuildConfig.VERSION_NAME} · ${Plan.displayName}\n")
            append("引擎：ZipVoice-Distill（ONNX Runtime CPU）+ Qwen3-TTS-0.6B（ggml 运行时）\n")
            append("Qwen3 模型来源：Qwen3-TTS-0.6B Base Q4_K_M · 运行时组件：qwentts / ggml（MIT）、Qwen3-TTS（Apache-2.0）\n")
            append("系统朗读：可在系统「文字转语音输出」中首选本应用，其它应用通过系统 TTS 调用（需先导入离线包并准备可用音色）。\n")
            append("作者：略懂的大龙猫")
        }

        binding.btnPackImport.setOnClickListener { launchPicker() }
        binding.btnPackVerify.setOnClickListener { verifyPack() }
        binding.btnPackRemove.setOnClickListener { confirmRemove() }
        binding.btnSystemTtsSettings.setOnClickListener { openSystemTtsSettings() }
        binding.btnSystemTtsTest.setOnClickListener { testSystemTts() }
        refreshSystemTtsCard()

        binding.chipThreads.setOnCheckedStateChangeListener { _, ids ->
            if (updatingChips) return@setOnCheckedStateChangeListener
            val id = ids.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val n = binding.chipThreads.findViewById<View>(id)?.tag as? Int ?: return@setOnCheckedStateChangeListener
            if (n > 0) {
                graph.prefs.setThreadCount(n)
                updateRuntimeNote(n)
                Ui.toast(view, "已切换为 $n 线程，下次极速档合成自动生效")
            }
        }

        refresh()
    }

    override fun onResume() {
        super.onResume()
        if (_binding != null) refreshSystemTtsCard()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden && !importing && !verifying) {
            refresh()
            refreshSystemTtsCard()
        }
    }

    private fun usableSystemVoiceCount(): Int {
        val pack = graph.packManager.installed() ?: return 0
        val zipOk = pack.hasZipVoice
        val qwenOk = pack.hasQwen
        if (!zipOk && !qwenOk) return 0
        val store = graph.voiceStore
        return store.list().count { p ->
            store.hasAudio(p) && (
                (zipOk && VoiceCompat.isUsableFor(VoiceCompat.ENGINE_ZIPVOICE, true, p.durationMs, p.promptText)) ||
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
                append("当前系统默认引擎：${defaultEngine ?: "未设置"}；点「系统 TTS 设置」把首选引擎改为「$ownName」。\n")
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
                        finishSystemTtsTest("无法绑定龙猫TTS 系统引擎（错误码 $status）", true)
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
                                if (token == systemTestToken) finishSystemTtsTest("系统朗读失败（错误码 $errorCode）", true)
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

    private fun aboutPackText(): String {
        return "· APK 只带合成引擎，模型全部放在离线包里，安装包约 20 MB。\n" +
            "· 骁龙统一包同时包含极速档（ZipVoice-Distill）与高质量档（Qwen3-TTS-0.6B），导入一次即可在合成页切换两个引擎。\n" +
            "· 离线包只支持骁龙方案，导入时会校验方案与文件内容。导入需预留约 3 GB 可用空间（含临时 zip 与解压）。\n" +
            "· 校验规则：清单格式 → 文件数量与路径 → 大小 → 逐文件 SHA-256 → 原子替换；任一步失败都不会改动现有模型。"
    }

    private fun engineLabel(id: String): String = when (id) {
        "zipvoice" -> "ZipVoice 极速档"
        "qwen3" -> "Qwen3 高质量档"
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
                        val loadedBefore = graph.qwenEngine.loadedRuntimeSignature
                        // 模型目录已替换，释放两个引擎的旧句柄，下次合成用新文件重新加载
                        graph.engine.release()
                        graph.qwenEngine.release()
                        if (pack.hasZipVoice) {
                            graph.voiceStore.provisionDemoIfNeeded(
                                pack.rootDir,
                                pack.manifest.version,
                                graph.prefs.demoSeededPackVersion
                            ) {
                                graph.prefs.demoSeededPackVersion = pack.manifest.version
                            }
                        }
                        // 进程内已加载的 .so 无法卸载；运行时内容变化时新包要重启 App 才真正生效
                        val loadedAfter = if (pack.hasQwen) {
                            QwenEngine.runtimeSignature(File(pack.rootDir, "runtime"))
                        } else {
                            ""
                        }
                        loadedBefore != null && loadedAfter.isNotEmpty() && loadedBefore != loadedAfter
                    }
                    val store = graph.voiceStore
                    val active = graph.prefs.activeVoiceId?.let { store.get(it) }
                    val qwenSupported = pack.hasQwen
                    if (active == null || !store.hasAudio(active) ||
                        !VoiceCompat.isUsableForInstalled(pack.hasZipVoice, qwenSupported, true, active.durationMs, active.promptText)
                    ) {
                        val usable = store.list().firstOrNull {
                            store.hasAudio(it) &&
                                VoiceCompat.isUsableForInstalled(pack.hasZipVoice, qwenSupported, true, it.durationMs, it.promptText)
                        }
                        if (usable != null) graph.prefs.activeVoiceId = usable.id
                    }
                    // 缺少某个引擎时修正当前选择的引擎
                    if (!qwenSupported) {
                        graph.prefs.synthEngine = VoiceCompat.ENGINE_ZIPVOICE
                    } else if (!pack.hasZipVoice) {
                        graph.prefs.synthEngine = VoiceCompat.ENGINE_QWEN3
                    }
                    val main2 = activity as? MainActivity
                    val backToStudio = main2?.consumeReturnToStudio() == true
                    if (_binding != null) refresh()
                    val msg = when {
                        pack.manifest.isFull -> "离线包已导入：极速档与高质量档都可以用了"
                        else -> "旧版单档离线包已导入（仅${if (pack.hasQwen) "高质量档" else "极速档"}）"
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
                        graph.engine.release()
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

    private fun updateRuntimeNote(threads: Int) {
        val b = _binding ?: return
        b.tvRuntimeNote.text = buildString {
            append("极速档 $threads 线程（${Plan.displayName}默认 ${Plan.defaultThreads} 线程）。\n")
            append(Plan.backendSummary)
            append("\nQwen3 高质量档的线程与加速方式由运行时自动决定；切换引擎时自动释放另一方内存。\n")
            append(Plan.threadHint)
        }
    }

    private fun bindThreadChips(current: Int) {
        val b = _binding ?: return
        val chips = listOf(b.chipT2, b.chipT4, b.chipT6, b.chipT8)
        val options = Plan.threadOptions
        updatingChips = true
        chips.forEachIndexed { index, chip ->
            val n = options.getOrNull(index)
            if (n == null) {
                chip.visibility = View.GONE
            } else {
                chip.visibility = View.VISIBLE
                chip.tag = n
                chip.text = "$n 线程"
                chip.isChecked = current == n
            }
        }
        updatingChips = false
    }

    private fun refresh() {
        val b = _binding ?: return
        val pack = graph.packManager.installed()
        Ui.visible(b.cardPackImporting, importing)
        Ui.visible(b.cardPack, !importing)

        if (pack != null) {
            Ui.bindBadge(b.tvPackBadge, "已就绪", true)
            b.tvPackTitle.text = when {
                pack.manifest.isFull -> "完整离线包 · 极速档 + 高质量档"
                else -> "离线包 · 仅${if (pack.hasQwen) "高质量档" else "极速档"}（旧版单档）"
            }
            b.tvPackDesc.text = when {
                pack.manifest.isFull -> "已校验并启用 · 合成页可在「极速 · ZipVoice」与「高质量 · Qwen3」之间切换。"
                else -> "这是旧版单档离线包，只含${if (pack.hasQwen) "高质量档" else "极速档"}；导入新版完整包 ${Plan.packFileName} 后两个引擎都可使用。"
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
            b.tvPackTitle.text = "完整离线包 · 极速档 + 高质量档"
            b.tvPackDesc.text = "约 1.28 GB 压缩包 · 解压约 1.4 GB · 同时含极速档 ZipVoice-Distill 与高质量档 Qwen3-TTS-0.6B，导入后可在合成页自由切换。"
            Ui.visible(b.tvPackDetail, false)
            b.btnPackImport.text = "导入离线包 (.zip)"
            Ui.visible(b.btnPackVerify, false)
            Ui.visible(b.btnPackRemove, false)
        }
        b.btnPackImport.isEnabled = !importing && !verifying

        val hasZip = pack?.hasZipVoice == true
        Ui.visible(b.cardRuntime, !importing && hasZip)
        if (hasZip) {
            val saved = graph.prefs.threadCount(Plan.defaultThreads)
            val current = Plan.normalizeThreads(saved)
            if (current != saved) graph.prefs.setThreadCount(current)
            bindThreadChips(current)
            updateRuntimeNote(current)
        }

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