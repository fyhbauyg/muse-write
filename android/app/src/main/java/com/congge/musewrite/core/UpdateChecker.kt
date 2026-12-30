package com.congge.musewrite.core

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 在线更新（**只提示，不自动安装**）：
 * 拉 GitHub 最新 release，与当前 versionName 比较；有新版就返回信息，由界面弹窗让用户自己去下。
 */
object UpdateChecker {

    private const val API = "https://api.github.com/repos/fyhbauyg/muse-write/releases/latest"
    private const val PREF_LAST = "update_last_check"
    private const val PREF_SNOOZE = "update_snooze_until"

    data class Info(val version: String, val pageUrl: String, val notes: String, val apkUrl: String = "")

    sealed class CheckResult {
        abstract val current: String
        data class Update(val info: Info, override val current: String) : CheckResult()
        data class Latest(override val current: String, val latest: String) : CheckResult()
        data class Failed(override val current: String, val reason: String) : CheckResult()
    }

    fun currentVersion(ctx: Context): String = runCatching {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: ""
    }.getOrDefault("")

    fun shouldCheckNow(ctx: Context, force: Boolean): Boolean {
        if (force) return true
        val p = MwConfigStore.prefs(ctx)
        val now = System.currentTimeMillis()
        val snooze = p.getLong(PREF_SNOOZE, 0L)
        if (now < snooze) return false
        val last = p.getLong(PREF_LAST, 0L)
        return now - last > 24 * 3600_000L
    }

    /** 阻塞调用，请在后台线程跑。明确区分「有新版 / 已是最新 / 检查失败」，失败不当成没有新版。 */
    fun checkResult(ctx: Context, log: MwLog): CheckResult {
        val cur = currentVersion(ctx)
        val body = try {
            httpGet(API)
        } catch (e: Exception) {
            val reason = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            log.w("update", "当前 $cur / 检查更新失败：$reason")
            return CheckResult.Failed(cur, reason)
        }
        val json = runCatching { JSONObject(body) }.getOrNull()
        if (json == null) {
            log.w("update", "当前 $cur / 检查更新失败：GitHub 返回内容无法解析")
            return CheckResult.Failed(cur, "GitHub 返回内容无法解析")
        }
        val tag = json.optString("tag_name").trim().removePrefix("v").removePrefix("V")
        if (tag.isBlank()) {
            log.w("update", "当前 $cur / 检查更新失败：Release 信息缺少版本号")
            return CheckResult.Failed(cur, "Release 信息缺少版本号")
        }
        val page = json.optString("html_url")
        val notes = json.optString("body").take(600)
        val apkUrl = runCatching {
            val assets = json.optJSONArray("assets")
            var found = ""
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.optJSONObject(i) ?: continue
                    val name = a.optString("name")
                    if (name.endsWith(".apk", true)) { found = a.optString("browser_download_url"); break }
                }
            }
            found
        }.getOrDefault("")
        MwConfigStore.prefs(ctx).edit().putLong(PREF_LAST, System.currentTimeMillis()).apply()
        val hasNew = newer(tag, cur)
        val rel = when { hasNew -> "可更新到 $tag"; cur == tag -> "已是最新"; else -> "GitHub Release 较旧($tag)，当前版本更新，无需更新" }
        log.i("update", "当前 $cur / GitHub Release $tag / $rel")
        return if (hasNew) CheckResult.Update(Info(tag, page, notes, apkUrl), cur)
        else CheckResult.Latest(cur, tag)
    }

    /** 兼容旧调用：有新版返回 Info，否则 null（调用方若要区分失败请用 checkResult）。 */
    fun check(ctx: Context, log: MwLog): Info? =
        when (val r = checkResult(ctx, log)) { is CheckResult.Update -> r.info; else -> null }

    fun snooze(ctx: Context, days: Int) {
        val until = System.currentTimeMillis() + days * 24L * 3600_000L
        MwConfigStore.prefs(ctx).edit().putLong(PREF_SNOOZE, until).apply()
    }

    /** 1.2.10 > 1.2.9；段数不同按缺失段为 0 处理。 */
    fun newer(latest: String, current: String): Boolean {
        val a = latest.split('.').map { it.toIntOrNull() ?: 0 }
        val b = current.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    private fun httpGet(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 5000
        conn.readTimeout = 8000
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        conn.setRequestProperty("User-Agent", "MuseWrite")
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw java.io.IOException("GitHub API HTTP $code")
            return conn.inputStream.bufferedReader().readText()
        } finally {
            conn.disconnect()
        }
    }
}
