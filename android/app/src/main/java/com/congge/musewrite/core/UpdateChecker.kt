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

    /** 阻塞调用，请在后台线程跑。有新版返回 Info，否则 null。 */
    fun check(ctx: Context, log: MwLog): Info? {
        val cur = currentVersion(ctx)
        val body = runCatching { httpGet(API) }.getOrNull() ?: return null
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
        val tag = json.optString("tag_name").trim().removePrefix("v").removePrefix("V")
        if (tag.isBlank()) return null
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
        return if (hasNew) Info(tag, page, notes, apkUrl) else null
    }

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

    private fun httpGet(url: String): String? = runCatching {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 5000
        conn.readTimeout = 8000
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        conn.setRequestProperty("User-Agent", "MuseWrite")
        val code = conn.responseCode
        if (code !in 200..299) return null
        conn.inputStream.bufferedReader().readText()
    }.getOrNull()
}
