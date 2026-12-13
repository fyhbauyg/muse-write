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

    /** 装到手机上默认还是 127.0.0.1，电脑端根本不在本机——自动扫网段换掉，省得用户手填。 */
    private fun autoFixEndpoint() {
        val cfg = MwConfigStore.load(this)
        val host = runCatching { java.net.URI(cfg.str("endpoint")).host }.getOrNull().orEmpty()
        val isLocal = host.isBlank() || host == "127.0.0.1" || host.equals("localhost", true)
        if (!isLocal) return
        Thread {
            runCatching {
                val log = MwLog(this, cfg)
                val found = EndpointProbe.probe(this, MwConfigStore.apiKey(cfg), log)
                if (found != null) {
                    cfg.put("endpoint", found.base + "/v1/chat/completions")
                    MwConfigStore.save(this, cfg)
                    log.i("app", "已自动改用 " + found.base)
                }
            }
        }.apply { isDaemon = true }.start()
    }
}
