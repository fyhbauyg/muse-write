package com.congge.musewrite.core

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import com.congge.musewrite.service.ReaderService

/**
 * 无障碍自愈：重装或被系统关掉后用 WRITE_SECURE_SETTINGS 自己打开，
 * 这也是该权限在代码里的唯一用途（一审 A-7 要求声明了就必须真用）。
 */
object PermsHelper {

    fun accessibilityEnabled(ctx: Context): Boolean {
        val cur = runCatching {
            Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        }.getOrNull() ?: return false
        val cn = ComponentName(ctx, ReaderService::class.java).flattenToString()
        return cur.split(':').any { it.equals(cn, ignoreCase = true) }
    }

    /** 返回 true 表示当前已启用（原本就开着或刚写成功）。 */
    fun ensureAccessibility(ctx: Context): Boolean {
        if (accessibilityEnabled(ctx)) return true
        return runCatching {
            val cn = ComponentName(ctx, ReaderService::class.java).flattenToString()
            val cur = Settings.Secure.getString(
                ctx.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
            val next = if (cur.isBlank()) cn else cur.trimEnd(':') + ":" + cn
            Settings.Secure.putString(
                ctx.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                next
            )
            Settings.Secure.putInt(ctx.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            accessibilityEnabled(ctx)
        }.getOrDefault(false)
    }
}
