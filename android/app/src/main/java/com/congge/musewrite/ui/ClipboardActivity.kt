package com.congge.musewrite.ui

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.congge.musewrite.service.FloatBallService

/**
 * 透明中转 Activity：Android 10+ 只允许前台应用读剪贴板，后台悬浮服务 primaryClip 永远为空。
 * 悬浮服务在无障碍取材失败时短暂拉起本 Activity（无标题、透明、排除最近任务），成为前台后读一次剪贴板，
 * 把文字经 Intent 交还 FloatBallService 继续生成，然后立刻 finish，回到微信。
 */
class ClipboardActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0x00000000))
    }

    override fun onResume() {
        super.onResume()
        Handler(Looper.getMainLooper()).postDelayed({
            var clip = ""
            runCatching {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clip = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
            }
            val prompt = intent.getStringExtra("prompt") ?: ""
            val i = Intent(this, FloatBallService::class.java)
                .setAction(FloatBallService.ACTION_CLIPBOARD_RESULT)
                .putExtra("clip", clip)
                .putExtra("prompt", prompt)
            runCatching { startService(i) }
            finish()
            overridePendingTransition(0, 0)
        }, 120L)
    }
}
