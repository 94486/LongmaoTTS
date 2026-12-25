package com.longmao.tts.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import com.longmao.tts.R
import com.longmao.tts.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var currentTag: String? = null
    private var syncingNav = false
    private var returnToStudio = false
    private var openReaderToPlayer = false
    private var wideLayout = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        wideLayout = resources.configuration.screenWidthDp >= WIDE_RAIL_MIN_DP
        Ui.visible(binding.navRail, wideLayout)
        Ui.visible(binding.bottomNav, !wideLayout)

        val onNavSelected = { id: Int ->
            if (syncingNav) true
            else {
                when (id) {
                    R.id.nav_studio -> showTab(TAG_STUDIO)
                    R.id.nav_reader -> showTab(TAG_READER)
                    R.id.nav_voices -> showTab(TAG_VOICES)
                    R.id.nav_pack -> showTab(TAG_PACK)
                }
                true
            }
        }
        binding.bottomNav.setOnItemSelectedListener { onNavSelected(it.itemId) }
        binding.navRail.setOnItemSelectedListener { onNavSelected(it.itemId) }

        ViewCompat.setOnApplyWindowInsetsListener(binding.mainRoot) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val imeVisible = ime.bottom > 0
            binding.screenContainer.updatePadding(
                left = bars.left,
                top = bars.top,
                right = bars.right,
                bottom = when {
                    imeVisible -> ime.bottom
                    wideLayout -> bars.bottom
                    else -> 0
                }
            )
            binding.bottomNav.updatePadding(left = bars.left, right = bars.right, bottom = bars.bottom)
            binding.navRail.updatePadding(left = bars.left, top = bars.top, bottom = bars.bottom)
            // 窄屏弹出输入法时隐藏底部导航，把高度让给输入区，由 insets 监听自动恢复
            binding.bottomNav.visibility = if (wideLayout || imeVisible) View.GONE else View.VISIBLE
            insets
        }
        ViewCompat.requestApplyInsets(binding.mainRoot)

        currentTag = savedInstanceState?.getString(KEY_TAB) ?: TAG_READER
        returnToStudio = savedInstanceState?.getBoolean(KEY_RETURN_STUDIO) ?: false
        handleOpenReaderIntent(intent)
        showTab(currentTag!!)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (handleOpenReaderIntent(intent)) {
            showTab(TAG_READER)
            dispatchOpenReader()
        }
    }

    private fun handleOpenReaderIntent(intent: Intent?): Boolean {
        if (intent?.getBooleanExtra(EXTRA_OPEN_READER, false) != true) return false
        intent.removeExtra(EXTRA_OPEN_READER)
        currentTag = TAG_READER
        openReaderToPlayer = true
        return true
    }

    /** 通知栏点击回到阅读页时，由 ReaderFragment 消费并进入当前书的文章页。 */
    fun consumeOpenReaderToPlayer(): Boolean {
        val v = openReaderToPlayer
        openReaderToPlayer = false
        return v
    }

    private fun dispatchOpenReader() {
        val f = supportFragmentManager.findFragmentByTag(TAG_READER) as? ReaderFragment
        f?.openCurrentFromIntent()
    }

    private fun navIdOf(tag: String): Int = when (tag) {
        TAG_STUDIO -> R.id.nav_studio
        TAG_VOICES -> R.id.nav_voices
        TAG_PACK -> R.id.nav_pack
        else -> R.id.nav_reader
    }

    fun showTab(tag: String) {
        val fm = supportFragmentManager
        val existing = fm.findFragmentByTag(tag)
        if (currentTag == tag && existing != null && existing.isVisible) {
            syncNav(tag)
            return
        }
        val tx = fm.beginTransaction().setReorderingAllowed(true)
        val target = existing ?: when (tag) {
            TAG_READER -> ReaderFragment()
            TAG_VOICES -> VoicesFragment()
            TAG_PACK -> PackFragment()
            else -> StudioFragment()
        }.also { tx.add(R.id.screen_container, it, tag) }
        for (f in fm.fragments) {
            if (f !== target && f.isAdded && !f.isHidden) tx.hide(f)
        }
        if (target.isAdded && target.isHidden) tx.show(target)
        tx.commitNowAllowingStateLoss()
        currentTag = tag
        syncNav(tag)
    }

    private fun syncNav(tag: String) {
        val id = navIdOf(tag)
        if (binding.bottomNav.selectedItemId == id && binding.navRail.selectedItemId == id) return
        // 程序化切换会回调 OnItemSelectedListener，加锁避免 showTab → syncNav 无限递归
        syncingNav = true
        try {
            if (binding.bottomNav.selectedItemId != id) binding.bottomNav.selectedItemId = id
            if (binding.navRail.selectedItemId != id) binding.navRail.selectedItemId = id
        } finally {
            syncingNav = false
        }
    }

    fun openVoicesTab() {
        showTab(TAG_VOICES)
    }

    fun openPackTab() {
        showTab(TAG_PACK)
    }

    fun openPackTabFromStudio() {
        returnToStudio = true
        showTab(TAG_PACK)
    }

    fun openPackPicker() {
        showTab(TAG_PACK)
        (supportFragmentManager.findFragmentByTag(TAG_PACK) as? PackFragment)?.launchPicker()
    }

    /** 打开某个音色的编辑面板：先切到音色页再弹面板。 */
    fun openVoiceEditor(voiceId: String) {
        showTab(TAG_VOICES)
        (supportFragmentManager.findFragmentByTag(TAG_VOICES) as? VoicesFragment)?.editVoice(voiceId)
    }

    fun openVoiceEditorFromStudio(voiceId: String) {
        returnToStudio = true
        openVoiceEditor(voiceId)
    }

    /** 从合成页跳去补充原文/导入离线包后，保存成功或导入成功时回到合成页。 */
    fun consumeReturnToStudio(): Boolean {
        val r = returnToStudio
        returnToStudio = false
        return r
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_TAB, currentTag)
        outState.putBoolean(KEY_RETURN_STUDIO, returnToStudio)
    }

    companion object {
        const val TAG_STUDIO = "tab_studio"
        const val TAG_READER = "tab_reader"
        const val TAG_VOICES = "tab_voices"
        const val TAG_PACK = "tab_pack"
        const val EXTRA_OPEN_READER = "open_reader"
        private const val KEY_TAB = "tab"
        private const val KEY_RETURN_STUDIO = "return_studio"
        private const val WIDE_RAIL_MIN_DP = 840

        fun tagOf(fragment: Fragment?): String? = fragment?.tag
    }
}