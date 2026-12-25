package com.longmao.tts

import android.app.Application
import android.content.ComponentCallbacks2
import com.longmao.tts.core.Prefs
import com.longmao.tts.pack.PackManager
import com.longmao.tts.share.SharePrefs
import com.longmao.tts.share.ShareService
import com.longmao.tts.share.ShareServer
import com.longmao.tts.tts.QwenEngine
import com.longmao.tts.tts.QwenLanguageDetector
import com.longmao.tts.tts.SynthService
import com.longmao.tts.tts.VoxEngine
import com.longmao.tts.voice.VoiceCompat
import com.longmao.tts.voice.VoiceStore

class App : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // 只在系统报告运行内存偏低时释放（不响应 TRIM_MEMORY_UI_HIDDEN，避免切出去复制一段文字回来就重新加载）
        val lowMemory = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        if (lowMemory && ::graph.isInitialized) {
            // 系统内存吃紧时在后台线程释放两套引擎的大块权重（synthesize/release 都有锁，release 会等当前合成结束）；
            // 下次合成会自动重新加载。
            Thread({
                try {
                    graph.voxEngine.release()
                } catch (_: Throwable) {
                }
                try {
                    graph.qwenEngine.release()
                } catch (_: Throwable) {
                }
            }, "LongmaoTrimMemory").start()
        }
    }

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        // 先同步恢复被中断的模型目录切换（重命名，极快），再把可能很慢的旧目录清理放到后台线程
        graph.packManager.recoverInterruptedSwap()
        Thread({
            try {
                graph.packManager.discardIfPlanChanged()
            } catch (_: Throwable) {
            }
        }, "LongmaoPackCleanup").start()
        val pack = graph.packManager.installed()
        if (pack != null && pack.hasVox) {
            graph.voiceStore.provisionDemoIfNeeded(
                pack.rootDir,
                pack.manifest.version,
                graph.prefs.demoSeededPackVersion
            ) {
                graph.prefs.demoSeededPackVersion = pack.manifest.version
            }
        }
        // 当前音色在已安装引擎下可用就保留；都不可用则挑第一个可用的音色
        val active = graph.prefs.activeVoiceId?.let { graph.voiceStore.get(it) }
        val voxInstalled = graph.packManager.hasVox()
        val qwenInstalled = graph.packManager.hasQwen()
        val activeUsable = active != null && graph.voiceStore.hasAudio(active) &&
            VoiceCompat.isUsableForInstalled(voxInstalled, qwenInstalled, true, active.durationMs, active.promptText)
        if (!activeUsable) {
            val usable = graph.voiceStore.list().firstOrNull {
                graph.voiceStore.hasAudio(it) &&
                    VoiceCompat.isUsableForInstalled(voxInstalled, qwenInstalled, true, it.durationMs, it.promptText)
            }
            graph.prefs.activeVoiceId = usable?.id
        }
    }
}

class AppGraph(app: Application) {
    val prefs = Prefs(app)
    val packManager = PackManager(app)
    val voiceStore = VoiceStore(app)
    val voxEngine = VoxEngine(app)
    val qwenEngine = QwenEngine(app)
    val languageDetector = QwenLanguageDetector(app)
    val synth = SynthService(voxEngine, qwenEngine, packManager, voiceStore, prefs, languageDetector)

    /** 局域网 TTS 共享服务（仅服务端 flavor 使用；客户端包不启动）。 */
    val shareServer: ShareServer by lazy { ShareServer(app, this) }
}