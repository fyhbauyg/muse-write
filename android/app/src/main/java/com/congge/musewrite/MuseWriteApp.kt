package com.congge.musewrite

import android.app.Application
import android.content.Context
import com.congge.musewrite.core.A11yHealJob
import com.congge.musewrite.core.EndpointProbe
import com.congge.musewrite.core.MwConfigStore
import com.congge.musewrite.core.MwErrors
import com.congge.musewrite.core.MwLog
import com.congge.musewrite.core.PermsHelper
import com.congge.musewrite.core.Watchdog
import com.congge.musewrite.ui.AppCtxHolder

class MuseWriteApp : Application() {

    companion object {
        @Volatile var safeMode = false
            private set

        private const val PREF_BOOT = "boot_pending_at"

        /** 首帧出来了就清掉标记；清不掉说明上次没走到首帧，下次进安全模式。 */
        fun markBootOk(ctx: Context) {
            runCatching { MwConfigStore.prefs(ctx).edit().remove(PREF_BOOT).apply() }
        }
    }

    override fun onCreate() {
        super.onCreate()
        AppCtxHolder.ctx = this
        MwLog.attach(this)
        // 安全模式：上一次启动没走到首帧（卡死/被杀），这次只留最必要的东西，保证界面能出来
        val prefs = MwConfigStore.prefs(this)
        val pending = prefs.getLong(PREF_BOOT, 0L)
        safeMode = pending > 0L && System.currentTimeMillis() - pending < 5 * 60_000L
        prefs.edit().putLong(PREF_BOOT, System.currentTimeMillis()).apply()
        MwLog.tryLog("boot", if (safeMode) "进入安全模式（上次启动未到首帧）" else "正常启动")
        // 先装看门狗：ANR 不产生崩溃记录，卡住的主线程栈只有它能抓到
        Watchdog.uncaught(this)
        Watchdog.start(this)
        Watchdog.stage("app.onCreate")
        MwErrors.ensure(this)
        if (safeMode) {
            // 安全模式下不碰特权通道、不探测、不排期，先让用户能操作界面
            Watchdog.stage("安全模式：跳过自愈/探测")
            return
        }
        // 自愈放到后台：特权通道要起进程/绑服务，别卡启动。
        Thread { runCatching { PermsHelper.ensureAccessibility(this) } }.apply { isDaemon = true }.start()
        runCatching { A11yHealJob.schedule(this) }
        runCatching { autoConfigure() }
        // 日志自动落一份到「下载」：万一按钮点不动，也能直接把文件发出来
        Thread {
            runCatching { Thread.sleep(3000) }
            Watchdog.stage("导出日志快照")
            runCatching { com.congge.musewrite.core.LogViewer.exportToDownloads(this) }
        }.apply { isDaemon = true }.start()
    }

    /**
     * 用户不想填任何东西：地址、key、模型都自己搞定。
     * 顺序：先用已存配置试 → 不行就按「常见 key」逐个试探测 → 把能用的地址/key/模型写回。
     */
    private fun autoConfigure() {
        val cfg = MwConfigStore.load(this)
        Thread {
            runCatching {
                val log = MwLog(this, cfg)
                val storedKey = MwConfigStore.apiKey(cfg)
                val current = runCatching { java.net.URI(cfg.str("endpoint")) }.getOrNull()
                if (current?.host != null) {
                    val base0 = (current.scheme ?: "http") + "://" + current.host +
                        ":" + (if (current.port > 0) current.port else 80)
                    // 已存配置能通就什么都不做
                    for (k in EndpointProbe.keyCandidates(storedKey)) {
                        val m = EndpointProbe.tryModels(base0, k, log) ?: continue
                        if (m.isEmpty()) continue
                        log.i("app", "已存地址可用 " + base0 + " models=" + m.joinToString(","))
                        applyFound(cfg, base0, m, k)
                        return@runCatching
                    }
                }
                val found = EndpointProbe.probeWithKeys(this, EndpointProbe.keyCandidates(storedKey), log)
                    ?: return@runCatching
                applyFound(cfg, found.base, found.models, found.apiKey)
                log.i("app", "自动配置完成 " + found.base + " key=" + (if (found.apiKey.isEmpty()) "(无)" else "(已填)")
                    + " model=" + cfg.str("model"))
            }
        }.apply { isDaemon = true }.start()
    }

    private fun applyFound(cfg: com.congge.musewrite.core.MwConfig, base: String, models: List<String>, key: String) {
        cfg.put("endpoint", base + "/v1/chat/completions")
        if (models.isNotEmpty() && cfg.str("model").isBlank()) cfg.put("model", models.first())
        if (models.isNotEmpty()) cfg.put("model", models.first())
        if (key.isNotEmpty() && MwConfigStore.apiKey(cfg) != key) {
            cfg.put("api_key", key)
            cfg.put("api_key_source", "config")
        }
        MwConfigStore.save(this, cfg)
    }
}
