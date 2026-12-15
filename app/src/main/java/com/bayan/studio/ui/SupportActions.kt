package com.bayan.studio.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri

internal object SupportActions {
    fun open(context: Context, url: String): Result<Unit> = runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
    }

    fun copyText(context: Context, label: String, value: String): Result<Unit> = runCatching {
        val clipboard = checkNotNull(context.getSystemService(ClipboardManager::class.java))
        clipboard.setPrimaryClip(ClipData.newPlainText(label, value))
    }
}
