package com.longmao.tts.ui

import android.os.Bundle
import android.text.method.LinkMovementMethod
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.text.HtmlCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.longmao.tts.BuildConfig
import com.longmao.tts.R
import com.longmao.tts.databinding.ActivityAboutBinding

/**
 * 关于与鸣谢页：服务端与客户端共用。
 * 顶部展示软件名称、版本、作者、开源地址与项目协议（MITNC-1.0）；
 * 下方统一列出本项目使用的第三方开源模块名称与许可协议。
 */
class AboutActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAboutBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityAboutBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val density = resources.displayMetrics.density
        val baseHeaderLeft = (8 * density).toInt()
        val baseHeaderTop = (18 * density).toInt()
        val baseHeaderRight = (20 * density).toInt()
        val baseHeaderBottom = (10 * density).toInt()
        val baseContentLeft = (16 * density).toInt()
        val baseContentRight = (16 * density).toInt()
        val baseContentBottom = (24 * density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(binding.aboutRoot) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            binding.aboutHeader.updatePadding(
                left = baseHeaderLeft + bars.left,
                top = baseHeaderTop + bars.top,
                right = baseHeaderRight + bars.right,
                bottom = baseHeaderBottom
            )
            binding.aboutContent.updatePadding(
                left = baseContentLeft + bars.left,
                right = baseContentRight + bars.right,
                bottom = baseContentBottom + bars.bottom
            )
            insets
        }
        ViewCompat.requestApplyInsets(binding.aboutRoot)

        binding.btnAboutBack.setOnClickListener { finish() }
        binding.tvAboutVersion.text = buildString {
            append("版本 ${BuildConfig.VERSION_NAME} · ")
            append(if (BuildConfig.IS_CLIENT) "客户端" else "骁龙版")
        }
        bindHtml(binding.tvAboutInfo, R.string.about_info)
        bindHtml(binding.tvAboutModels, R.string.about_attr_models)
        bindHtml(binding.tvAboutEngines, R.string.about_attr_engines)
        bindHtml(binding.tvAboutComponents, R.string.about_attr_components)
        bindHtml(binding.tvAboutBuild, R.string.about_attr_build)
    }

    /** 渲染带加粗名称与许可链接的鸣谢文本，并让链接可直接点击。 */
    private fun bindHtml(view: TextView, stringRes: Int) {
        view.text = HtmlCompat.fromHtml(getString(stringRes), HtmlCompat.FROM_HTML_MODE_LEGACY)
        view.movementMethod = LinkMovementMethod.getInstance()
        view.setLinkTextColor(ContextCompat.getColor(this, R.color.brand_primary))
    }
}