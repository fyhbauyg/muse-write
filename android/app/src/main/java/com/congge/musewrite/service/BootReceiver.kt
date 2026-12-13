package com.congge.musewrite.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.Log
import com.congge.musewrite.core.MwConfigStore

/**
 * 开机 / 应用更新 / 解锁后自动把悬浮球拉起来。
 * 只做一件事：配置里开了悬浮球 + 有悬浮窗权限，就 start FloatBallService，失败只记日志绝不崩溃。
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            action != Intent.ACTION_USER_UNLOCKED &&
            action != "android.intent.action.QUICKBOOT_POWERON"
        ) return
        val ctx2 = ctx.applicationContext
        try {
            // 无障碍自愈优先于一切：重启后系统常把它关掉，与悬浮球开关无关。
            val a11y = runCatching {
                com.congge.musewrite.core.PermsHelper.ensureAccessibility(ctx2)
            }.getOrDefault(false)
            Log.i(TAG, "boot: accessibility ensured=" + a11y)
            runCatching { com.congge.musewrite.core.A11yHealJob.schedule(ctx2) }
            val cfg = MwConfigStore.load(ctx2)
            if (!cfg.floatBallEnabled) {
                Log.i(TAG, "boot: float ball disabled in config, skip")
                return
            }
            if (!Settings.canDrawOverlays(ctx2)) {
                Log.w(TAG, "boot: overlay permission missing, skip")
                return
            }
            FloatBallService.start(ctx2)
            Log.i(TAG, "boot: FloatBallService started by " + action)
        } catch (t: Throwable) {
            Log.w(TAG, "boot: start failed: " + t.javaClass.simpleName + " " + t.message)
        }
    }

    companion object {
        private const val TAG = "MuseWriteBoot"
    }
}
