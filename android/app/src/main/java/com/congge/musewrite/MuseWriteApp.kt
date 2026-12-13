package com.congge.musewrite

import android.app.Application
import com.congge.musewrite.core.A11yHealJob
import com.congge.musewrite.core.EndpointProbe
import com.congge.musewrite.core.MwConfigStore
import com.congge.musewrite.core.MwErrors
import com.congge.musewrite.core.MwLog
import com.congge.musewrite.core.PermsHelper
import com.congge.musewrite.ui.AppCtxHolder

class MuseWriteApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppCtxHolder.ctx = this
        MwErrors.ensure(this)
        // 只要进程被拉起（冷启动 / 开机广播 / 定时任务），就把无障碍补回来。
        runCatching { PermsHelper.ensureAccessibility(this) }
        runCatching { A11yHealJob.schedule(this) }
        runCatching { autoFixEndpoint() }
    }

    /**
     * 换网段后旧地址（192.168.x.y / 127.0.0.1）都会失效。
     * 启动时先验一次当前地址，不通就扫本机网段自动换掉，省得用户手填。
     */
    private fun autoFixEndpoint() {
        val cfg = MwConfigStore.load(this)
        Thread {
            runCatching {
                val log = MwLog(this, cfg)
                val key = MwConfigStore.apiKey(cfg)
                val current = runCatching { java.net.URI(cfg.str("endpoint")) }.getOrNull() ?: return@runCatching
                val scheme = current.scheme ?: "http"
                val base0 = scheme + "://" + current.host + ":" + (if (current.port > 0) current.port else 80)
                val ok = EndpointProbe.tryModels(base0, key, log)?.isNotEmpty() == true
                log.i("app", "当前地址 " + base0 + " 可用=" + ok)
                if (ok) return@runCatching
                val found = EndpointProbe.probe(this, key, log) ?: return@runCatching
                cfg.put("endpoint", found.base + "/v1/chat/completions")
                MwConfigStore.save(this, cfg)
                log.i("app", "已自动改用 " + found.base + " models=" + found.models.joinToString(","))
            }
        }.apply { isDaemon = true }.start()
    }
}
