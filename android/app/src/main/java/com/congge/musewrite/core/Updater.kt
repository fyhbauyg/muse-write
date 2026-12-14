package com.congge.musewrite.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * 点「立即更新」时的自动更新：下载 APK 到 cache/update，再用自家 ApkProvider 的 content:// 拉起系统安装器。
 * 系统安装界面是否点「安装」由用户决定，我们不做静默安装。
 */
object Updater {

    const val AUTHORITY_SUFFIX = ".update.files"

    fun authority(ctx: Context): String = ctx.packageName + AUTHORITY_SUFFIX

    fun apkFile(ctx: Context, version: String): File =
        File(File(ctx.cacheDir, "update"), "MuseWrite-$version.apk")

    /** 阻塞下载，必须在后台线程调用；progress 回调 0..100。 */
    fun download(ctx: Context, url: String, version: String, progress: (Int) -> Unit): File? {
        if (url.isBlank()) return null
        return runCatching {
            val out = apkFile(ctx, version)
            out.parentFile?.mkdirs()
            if (out.exists()) out.delete()
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 60000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "MuseWrite")
            if (conn.responseCode !in 200..299) return null
            val total = conn.contentLength.toLong()
            var done = 0L
            conn.inputStream.use { input ->
                out.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    var lastPct = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val pct = (done * 100 / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct) { lastPct = pct; progress(pct) }
                        }
                    }
                }
            }
            if (out.length() < 100_000) return null
            out
        }.getOrNull()
    }

    /** 拉起系统安装器；返回 false 表示没有可用的安装器。 */
    fun install(ctx: Context, apk: File): Boolean = runCatching {
        val uri = Uri.parse("content://" + authority(ctx) + "/" + apk.name)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(intent)
        true
    }.getOrDefault(false)

    internal fun openPfd(ctx: Context, name: String): ParcelFileDescriptor? = runCatching {
        val f = File(File(ctx.cacheDir, "update"), name)
        if (!f.exists()) return null
        ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }.getOrNull()
}