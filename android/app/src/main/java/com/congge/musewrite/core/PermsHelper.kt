package com.congge.musewrite.core

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import com.congge.musewrite.service.ReaderService

/**
 * 无障碍自愈：只用应用自己的 WRITE_SECURE_SETTINGS 直接写 Settings.Secure。
 * 不碰 Shizuku / su —— 那条路要绑用户服务，曾经把启动卡住过，回退到稳定实现。
 */
object PermsHelper {

    private fun component(ctx: Context): String =
        ComponentName(ctx, ReaderService::class.java).flattenToString()

    fun accessibilityEnabled(ctx: Context): Boolean {
        val cur = runCatching {
            Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        }.getOrNull() ?: return false
        val cn = component(ctx)
        return cur.split(':').any { it.equals(cn, ignoreCase = true) }
    }

    /** 返回 true 表示当前已启用（原本就开着或刚写成功）。 */
    fun ensureAccessibility(ctx: Context): Boolean {
        if (accessibilityEnabled(ctx)) return true
        return runCatching {
            val cn = component(ctx)
            val cur = Settings.Secure.getString(
                ctx.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
            val next = if (cur.isBlank()) cn else cur.trimEnd(':') + ":" + cn
            Settings.Secure.putString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, next)
            Settings.Secure.putInt(ctx.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            accessibilityEnabled(ctx)
        }.getOrDefault(false)
    }
}
