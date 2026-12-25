package com.longmao.tts.tts

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings

/** 系统 TTS 引擎的注册/默认引擎查询与设置入口（供应用内状态卡片与自检使用）。 */
object SystemTtsSetup {
    const val ACTION_TTS_SERVICE = "android.intent.action.TTS_SERVICE"
    const val SECURE_TTS_DEFAULT_SYNTH = "tts_default_synth"

    /** 系统是否能解析到本应用的 TTS 服务（即 AndroidManifest 中的 TTS_SERVICE 声明是否生效）。 */
    fun isServiceRegistered(context: Context): Boolean = runCatching {
        val intent = Intent(ACTION_TTS_SERVICE).setPackage(context.packageName)
        context.packageManager.queryIntentServices(intent, PackageManager.MATCH_ALL).any {
            it.serviceInfo?.packageName == context.packageName && it.serviceInfo.enabled
        }
    }.getOrDefault(false)

    /** 当前系统默认 TTS 引擎的包名；未设置或读取失败时返回 null。 */
    fun defaultEngine(context: Context): String? = runCatching {
        Settings.Secure.getString(context.contentResolver, SECURE_TTS_DEFAULT_SYNTH)
    }.getOrNull()?.takeIf { it.isNotBlank() }

    fun isDefaultEngine(context: Context): Boolean = defaultEngine(context) == context.packageName

    /** 系统默认引擎的可读名称（应用名）；解析失败时才回退为包名。 */
    fun engineDisplayName(context: Context, packageName: String?): String {
        val pkg = packageName?.takeIf { it.isNotBlank() } ?: return "未设置"
        return runCatching {
            val pm = context.packageManager
            val info = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(info).toString().takeIf { it.isNotBlank() }
        }.getOrNull() ?: pkg
    }

    /** 打开系统「文字转语音输出」设置页，由用户把首选引擎切换为龙猫TTS。 */
    const val ACTION_TTS_SETTINGS = "com.android.settings.TTS_SETTINGS"

    fun settingsIntent(): Intent = Intent(ACTION_TTS_SETTINGS)
}