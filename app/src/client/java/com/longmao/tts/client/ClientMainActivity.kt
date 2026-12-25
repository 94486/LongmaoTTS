package com.longmao.tts.client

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
import com.longmao.tts.databinding.ActivityClientBinding
import com.longmao.tts.ui.Ui

/** 客户端主界面（B 设备）：朗读 / 阅读 / 连接 三个页签。 */
class ClientMainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityClientBinding
    private var currentTag: String? = null
    private var syncingNav = false
    private var wideLayout = false
    private var openReaderToShelf = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityClientBinding.inflate(layoutInflater)
        setContentView(binding.root)

        wideLayout = resources.configuration.screenWidthDp >= WIDE_RAIL_MIN_DP
        Ui.visible(binding.navRail, wideLayout)
        Ui.visible(binding.bottomNav, !wideLayout)

        val onNavSelected = { id: Int ->
            if (syncingNav) true
            else {
                when (id) {
                    R.id.nav_client_studio -> showTab(TAG_STUDIO)
                    R.id.nav_client_reader -> showTab(TAG_READER)
                    R.id.nav_client_connect -> showTab(TAG_CONNECT)
                }
                true
            }
        }
        binding.bottomNav.setOnItemSelectedListener { onNavSelected(it.itemId) }
        binding.navRail.setOnItemSelectedListener { onNavSelected(it.itemId) }

        ViewCompat.setOnApplyWindowInsetsListener(binding.clientRoot) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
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
            binding.bottomNav.visibility = if (wideLayout || imeVisible) View.GONE else View.VISIBLE
            insets
        }
        ViewCompat.requestApplyInsets(binding.clientRoot)

        if (intent?.getBooleanExtra(EXTRA_OPEN_READER, false) == true) {
            intent.removeExtra(EXTRA_OPEN_READER)
            openReaderToShelf = true
        }
        currentTag = savedInstanceState?.getString(KEY_TAB) ?: TAG_STUDIO
        showTab(currentTag!!)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent?.getBooleanExtra(EXTRA_OPEN_READER, false) == true) {
            intent.removeExtra(EXTRA_OPEN_READER)
            showTab(TAG_READER)
        }
    }

    fun consumeOpenReaderToShelf(): Boolean {
        val v = openReaderToShelf
        openReaderToShelf = false
        return v
    }

    private fun navIdOf(tag: String): Int = when (tag) {
        TAG_READER -> R.id.nav_client_reader
        TAG_CONNECT -> R.id.nav_client_connect
        else -> R.id.nav_client_studio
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
            TAG_READER -> ClientReaderFragment()
            TAG_CONNECT -> ClientConnectFragment()
            else -> ClientStudioFragment()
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
        syncingNav = true
        try {
            if (binding.bottomNav.selectedItemId != id) binding.bottomNav.selectedItemId = id
            if (binding.navRail.selectedItemId != id) binding.navRail.selectedItemId = id
        } finally {
            syncingNav = false
        }
    }

    fun openConnectTab() {
        showTab(TAG_CONNECT)
    }

    fun openReaderTab() {
        showTab(TAG_READER)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_TAB, currentTag)
    }

    companion object {
        const val TAG_STUDIO = "client_studio"
        const val TAG_READER = "client_reader"
        const val TAG_CONNECT = "client_connect"
        const val EXTRA_OPEN_READER = "open_reader"
        private const val KEY_TAB = "tab"
        private const val WIDE_RAIL_MIN_DP = 840
    }
}