package com.congge.musewrite.core

import android.content.Context
import android.os.Handler
import android.os.Looper

/**
 * 主线程看门狗：主线程超过 6 秒没心跳就把主线程栈写进日志文件。
 * ANR 不是崩溃，系统不会留下我们能读的记录，这个能把卡住的位置抓出来。
 */
object Watchdog {

    @Volatile private var lastBeat = System.currentTimeMillis()
    @Volatile private var stage = "启动"
    private var started = false

    fun start(ctx: Context) {
        if (started) return
        started = true
        val app = ctx.applicationContext
        val main = Handler(Looper.getMainLooper())
        val tick = object : Runnable {
            override fun run() {
                lastBeat = System.currentTimeMillis()
                main.postDelayed(this, 500)
            }
        }
        main.post(tick)
        Thread {
            while (true) {
                runCatching { Thread.sleep(1000) }
                val gap = System.currentTimeMillis() - lastBeat
                if (gap > 6000) {
                    val st = Looper.getMainLooper().thread.stackTrace
                    val top = st.take(18).joinToString("\n    at ") { it.toString() }
                    MwLog.tryWarn("anr", "主线程卡住 " + gap + "ms 阶段=" + stage + "\n    at " + top)
                    lastBeat = System.currentTimeMillis()
                }
            }
        }.apply { isDaemon = true; name = "mw-watchdog" }.start()
    }

    fun stage(name: String) { stage = name }

    fun uncaught(ctx: Context) {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                MwLog.tryWarn(
                    "crash",
                    "未捕获异常 thread=" + t.name + " " + e.javaClass.name + ": " + (e.message ?: "") +
                        "\n" + e.stackTrace.take(12).joinToString("\n    at ")
                )
            }
            prev?.uncaughtException(t, e)
        }
    }
}
