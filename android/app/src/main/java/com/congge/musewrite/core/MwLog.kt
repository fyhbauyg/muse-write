package com.congge.musewrite.core

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * CONTRACT §8：日志按天切文件，超 log_keep_days 删除；I4 红线 —— api_key / Authorization 落盘前统一打码。
 */
class MwLog(private val ctx: Context, @Volatile var cfg: MwConfig) {

    companion object {
        @Volatile
        private var appCtx: Context? = null

        @Volatile private var attachedCtx: Context? = null
        @Volatile private var attachedVersion: String = ""

        fun attach(ctx: Context) {
            val app = ctx.applicationContext
            appCtx = app
            val version = runCatching {
                val pm = app.packageManager
                val pkg = if (android.os.Build.VERSION.SDK_INT >= 33) pm.getPackageInfo(app.packageName, android.content.pm.PackageManager.PackageInfoFlags.of(0)) else @Suppress("DEPRECATION") pm.getPackageInfo(app.packageName, 0)
                val name = pkg.versionName ?: "?"
                val code = if (android.os.Build.VERSION.SDK_INT >= 28) pkg.longVersionCode else @Suppress("DEPRECATION") pkg.versionCode.toLong()
                "$name($code)"
            }.getOrDefault("?")
            attachedVersion = version
            if (attachedCtx === app) return
            attachedCtx = app
            // 版本变化就归档旧日志：同一天的旧版本行不再混进新版本日志，避免把 1.0.68 的 ping=false 误当成 1.0.70 的结果
            runCatching {
                val sp = app.getSharedPreferences("musewrite_log_meta", Context.MODE_PRIVATE)
                val last = sp.getString("log_version", null)
                val cfg = MwConfigStore.load(app)
                val custom = cfg.str("log_dir")
                val dir = if (custom.isNotBlank()) File(custom) else File(app.getExternalFilesDir(null) ?: app.filesDir, "logs")
                if (last != version && dir.isDirectory) {
                    // 包括 last==null（首次带版本标记启动）：只要已有当天活动日志，就一定是升级前旧包写的，先归档
                    val day = SimpleDateFormat("yyyyMMdd", Locale.CHINA).format(Date())
                    val f = File(dir, "musewrite-" + day + ".log")
                    if (f.exists()) {
                        val tag = (last ?: "prev").replace(Regex("[^0-9A-Za-z._()-]"), "_")
                        val archived = File(dir, "archive-v" + tag + "-" + f.name.removePrefix("musewrite-"))
                        if (archived.exists()) archived.delete()
                        f.renameTo(archived)
                    }
                }
                if (last != version) sp.edit().putString("log_version", version).commit()
            }
        }

        fun currentVersionLabel(): String = attachedVersion

        /** 给没有 MwConfig 的底层组件（特权通道）写日志用；失败静默，绝不抛。 */
        fun tryLog(tag: String, msg: String) {
            val c = appCtx ?: return
            runCatching { MwLog(c, MwConfigStore.load(c)).i(tag, msg) }
        }

        fun tryWarn(tag: String, msg: String) {
            val c = appCtx ?: return
            runCatching { MwLog(c, MwConfigStore.load(c)).w(tag, msg) }
        }
    }

    private val lock = Any()
    private val stamp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.CHINA)
    private val dayFmt = SimpleDateFormat("yyyyMMdd", Locale.CHINA)

    fun dir(): File {
        val custom = cfg.str("log_dir")
        val base = if (custom.isNotBlank()) File(custom) else File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "logs")
        if (!base.exists()) base.mkdirs()
        return base
    }

    fun e(tag: String, msg: String) = write("ERROR", tag, msg)
    fun w(tag: String, msg: String) = write("WARN", tag, msg)
    fun i(tag: String, msg: String) = write("INFO", tag, msg)
    fun d(tag: String, msg: String) = write("DEBUG", tag, msg)

    private fun levelValue(level: String): Int = when (level.uppercase(Locale.US)) {
        "ERROR" -> 3
        "WARN" -> 2
        "INFO" -> 1
        else -> 0
    }

    private fun write(level: String, tag: String, msg: String) {
        if (!cfg.bool("log_enabled")) return
        val threshold = when (cfg.str("log_level")) {
            "error" -> 3
            "warn" -> 2
            "debug" -> 0
            else -> 1
        }
        if (levelValue(level) < threshold) return
        val line = stamp.format(Date()) + " " + level + "  [" + tag + "] " + redact(msg) + "\n"
        synchronized(lock) {
            runCatching {
                val d = dir()
                val f = File(d, "musewrite-" + dayFmt.format(Date()) + ".log")
                if (f.exists() && f.length() > 10L * 1024 * 1024) {
                    val old = File(d, f.name + ".1")
                    if (old.exists()) old.delete()
                    f.renameTo(old)
                }
                f.appendText(line, Charsets.UTF_8)
                maybePruneAsync(d)
            }
        }
    }

    // prune 全目录扫描很贵：一个进程最多每 10 分钟跑一次，且丢到后台线程（一审 A-3）
    private val lastPruneAt = java.util.concurrent.atomic.AtomicLong(0L)
    private val pruneExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "mw-log-prune").apply { isDaemon = true }
    }

    private fun maybePruneAsync(d: File) {
        val now = System.currentTimeMillis()
        val last = lastPruneAt.get()
        if (now - last < 10L * 60L * 1000L) return
        if (!lastPruneAt.compareAndSet(last, now)) return
        runCatching { pruneExecutor.execute { runCatching { prune(d) } } }
    }

    private fun prune(d: File) {
        val keep = cfg.int("log_keep_days").coerceIn(1, 90)
        val cutoff = System.currentTimeMillis() - keep * 24L * 3600L * 1000L
        d.listFiles()?.forEach { f ->
            if (f.isFile && f.name.startsWith("musewrite-") && f.lastModified() < cutoff) f.delete()
        }
    }

    private fun redact(s: String): String {
        var out = s
        runCatching {
            val key = MwConfigStore.apiKey(cfg)
            if (key.length >= 4) out = out.replace(key, "***")
        }
        out = out.replace(Regex("(?i)(authorization\\s*[:=]\\s*)\\S+"), "$1***")
        out = out.replace(Regex("(?i)(bearer\\s+)\\S+"), "$1***")
        out = out.replace(Regex("(?i)(\"?(?:api[_-]?key|token|secret|password)\"?\\s*[:=]\\s*\"?)[^\"\\s,}]+"), "$1***")
        return out
    }
}
