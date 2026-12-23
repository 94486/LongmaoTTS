package com.longmao.tts.ui

import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
import com.longmao.tts.voice.VoiceCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 离线包页：骁龙为统一包（ZipVoice + Qwen3），天玑为 ZipVoice 专用包；一次导入、校验、移除与运行设置。 */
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
            if (Plan.supportsQwen) {
                append("引擎：ZipVoice-Distill（ONNX Runtime CPU）+ Qwen3-TTS-0.6B（ggml 运行时）\n")
                append("Qwen3 模型来源：Qwen3-TTS-0.6B Base Q4_K_M · 运行时组件：qwentts / ggml（MIT）、Qwen3-TTS（Apache-2.0）\n")
            } else {
                append("引擎：ZipVoice-Distill（ONNX Runtime CPU，含 Vocos 声码器）\n")
                append("天玑版只使用 ZipVoice 极速档，不包含 Qwen3 模型与运行时。\n")
            }
            append("系统朗读：可在系统「文字转语音输出」中首选本应用，其它应用通过系统 TTS 调用（需先导入离线包并准备可用音色）。\n")
            append("作者：略懂的大龙猫")
        }

        binding.btnPackImport.setOnClickListener { launchPicker() }
        binding.btnPackVerify.setOnClickListener { verifyPack() }
        binding.btnPackRemove.setOnClickListener { confirmRemove() }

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

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden && !importing && !verifying) refresh()
    }

    private fun aboutPackText(): String = if (Plan.supportsQwen) {
        "· APK 只带合成引擎，模型全部放在离线包里，安装包约 20 MB。\n" +
            "· 骁龙统一包同时包含极速档（ZipVoice-Distill）与高质量档（Qwen3-TTS-0.6B），导入一次即可在合成页切换两个引擎。\n" +
            "· 骁龙版与天玑版各有对应的离线包，导入时会校验方案是否匹配。导入需预留约 3 GB 可用空间（含临时 zip 与解压）。\n" +
            "· 校验规则：清单格式 → 文件数量与路径 → 大小 → 逐文件 SHA-256 → 原子替换；任一步失败都不会改动现有模型。"
    } else {
        "· APK 只带合成引擎，模型全部放在离线包里，安装包约 20 MB。\n" +
            "· 天玑专用包只包含极速档 ZipVoice-Distill（含 Vocos 声码器），不含 Qwen3；导入一次即可在合成页使用。\n" +
            "· 导入时会校验方案与文件内容，需预留约 1 GB 可用空间（含临时 zip 与解压）。\n" +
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
                    withContext(Dispatchers.IO) {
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
                    }
                    val store = graph.voiceStore
                    val active = graph.prefs.activeVoiceId?.let { store.get(it) }
                    val qwenSupported = Plan.supportsQwen && pack.hasQwen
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
                        !Plan.supportsQwen -> "离线包已导入：ZipVoice 极速档可以用了"
                        pack.manifest.isFull -> "离线包已导入：极速档与高质量档都可以用了"
                        else -> "旧版单档离线包已导入（仅${if (pack.hasQwen) "高质量档" else "极速档"}）"
                    }
                    val ctx = context
                    if (ctx != null) Ui.toast(ctx, msg)
                    if (backToStudio) main2?.showTab(MainActivity.TAG_STUDIO)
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
            if (Plan.supportsQwen) {
                append("\nQwen3 高质量档的线程与加速方式由运行时自动决定；切换引擎时自动释放另一方内存。\n")
            } else {
                append("\n天玑专用包只使用 ZipVoice 引擎，不包含 Qwen3。\n")
            }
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
            val expectedSingle = !Plan.supportsQwen
            b.tvPackTitle.text = when {
                expectedSingle -> "离线包 · ZipVoice 极速档"
                pack.manifest.isFull -> "完整离线包 · 极速档 + 高质量档"
                else -> "离线包 · 仅${if (pack.hasQwen) "高质量档" else "极速档"}（旧版单档）"
            }
            b.tvPackDesc.text = when {
                expectedSingle -> "已校验并启用 · 天玑专用 ZipVoice 离线包。"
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
            if (Plan.supportsQwen) {
                b.tvPackTitle.text = "完整离线包 · 极速档 + 高质量档"
                b.tvPackDesc.text = "约 1.28 GB 压缩包 · 解压约 1.4 GB · 同时含极速档 ZipVoice-Distill 与高质量档 Qwen3-TTS-0.6B，导入后可在合成页自由切换。"
            } else {
                b.tvPackTitle.text = "离线包 · ZipVoice 极速档"
                b.tvPackDesc.text = "天玑专用 ZipVoice-Distill 离线包（含 Vocos 声码器），只包含极速档，不含 Qwen3；导入一次即可离线合成。"
            }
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
    }

    override fun onDestroyView() {
        // 导入/校验任务挂在 Fragment lifecycleScope，旋转重建视图时不中断
        _binding = null
        super.onDestroyView()
    }
}