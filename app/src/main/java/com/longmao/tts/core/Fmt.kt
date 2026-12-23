package com.longmao.tts.core

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Fmt {
    fun mb(bytes: Long): String =
        if (bytes >= (1L shl 30)) "%.2f GB".format(Locale.US, bytes / 1073741824.0)
        else "%.1f MB".format(Locale.US, bytes / 1048576.0)

    fun clock(ms: Int): String {
        val s = (ms.coerceAtLeast(0)) / 1000
        return "%d:%02d".format(Locale.US, s / 60, s % 60)
    }

    fun duration(ms: Int): String = "%.1f 秒".format(Locale.US, ms.coerceAtLeast(0) / 1000f)

    fun dateTime(ms: Long): String =
        if (ms <= 0) "—" else SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ms))
}