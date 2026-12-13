package com.congge.musewrite.core

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import com.congge.musewrite.priv.BridgeManager
import com.congge.musewrite.contract.ExecResult
import com.congge.musewrite.service.ReaderService
import kotlinx.coroutines.runBlocking

/**
 * 无障碍自愈。两条路，先便宜后特权：
 * 1) 有 WRITE_SECURE_SETTINGS 时直接写 Settings.Secure（同 app 自己的权限，最快）；
 * 2) 写不动就用特权通道（Sui/Shizuku 或 su）执行
 *    `settings put secure enabled_accessibility_services <pkg/cls>` + `settings put secure accessibility_enabled 1`
 *    —— 这也是 Scene / ASGuard 用的同一套做法（从 scene APK 的 dex 里抓到的命令原样）。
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

    /** 特权通道：和 Scene 一样的两条 settings 命令。会阻塞；万一被主线程调用，自己挪到子线程再等。 */
    fun enableViaPrivilege(ctx: Context): Boolean {
        val onMain = android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
        val ok = runCatching {
            if (onMain) {
                MwLog.tryWarn("a11y", "enableViaPrivilege 被主线程调用，已改到子线程执行")
                var out: ExecResult? = null
                val t = Thread {
                    out = runCatching { runBlocking { BridgeManager.get(ctx).restartAccessibility() } }.getOrNull()
                }
                t.start(); t.join(25_000)
                out
            } else {
                runBlocking { BridgeManager.get(ctx).restartAccessibility() }
            }
        }.getOrNull()
        if (ok == null) {
            MwLog.tryWarn("a11y", "特权通道不可用，无法自动开启无障碍")
            return false
        }
        val okExec = ok.exitCode == 0 && !ok.stderr.contains("permission denied", true)
        MwLog.tryLog("a11y", "特权通道开无障碍 exit=" + ok.exitCode + " err=" + ok.stderr.take(80))
        return okExec && accessibilityEnabled(ctx)
    }
}
