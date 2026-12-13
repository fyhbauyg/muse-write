package com.congge.musewrite.core

import android.content.ComponentName
import android.content.Context
import android.os.Looper
import android.provider.Settings
import com.congge.musewrite.priv.BridgeManager
import com.congge.musewrite.service.ReaderService
import kotlinx.coroutines.runBlocking

/**
 * 无障碍自愈，两条路：
 * 1) 自己有 WRITE_SECURE_SETTINGS（经 adb/root 授予过）→ 直接写 Settings.Secure，最快；
 * 2) 没有就用特权通道（Sui/Shizuku 或 su）执行 Scene/ASGuard 同款命令：
 *      settings put secure enabled_accessibility_services <pkg/cls>
 *      settings put secure accessibility_enabled 1
 *
 * 硬约束：这条路**只能在后台线程**跑（绑用户服务要时间），且只试一次、超时 6 秒，
 * 绝不在主线程等 binder —— 之前就是它在主线程把开屏卡死过。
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

    /** 返回 true 表示当前已启用。调用方必须在后台线程。 */
    fun ensureAccessibility(ctx: Context): Boolean {
        if (accessibilityEnabled(ctx)) return true
        if (writeDirect(ctx)) {
            MwLog.tryLog("a11y", "已用 WRITE_SECURE_SETTINGS 写回")
            return true
        }
        return enableViaPrivilege(ctx)
    }

    private fun writeDirect(ctx: Context): Boolean = runCatching {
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

    /** 特权通道写法；主线程调用会直接放弃（绝不阻塞界面）。 */
    fun enableViaPrivilege(ctx: Context): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            MwLog.tryWarn("a11y", "主线程不允许走特权通道，已跳过")
            return false
        }
        val r = runCatching {
            runBlocking { BridgeManager.get(ctx).restartAccessibility() }
        }.getOrNull()
        if (r == null) {
            MwLog.tryWarn("a11y", "特权通道不可用")
            return false
        }
        MwLog.tryLog("a11y", "特权通道写无障碍 exit=" + r.exitCode + " err=" + r.stderr.take(60))
        return r.exitCode == 0 && accessibilityEnabled(ctx)
    }
}
