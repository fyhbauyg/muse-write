package com.congge.musewrite.core

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 日志预览 / 导出：给出问题现场，不用连电脑。 */
object LogViewer {

    private fun logDir(ctx: Context): File =
        File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "logs")

    fun readTail(ctx: Context, maxLines: Int = 400): String {
        val dir = logDir(ctx)
        // 只读当前活动日志（musewrite-YYYYMMDD.log）；旧版本归档 archive-v*.log 与 .1 轮转不混入导出
        val active = Regex("^musewrite-\\d{8}\\.log$")
        val files = (dir.listFiles() ?: emptyArray()).filter { it.isFile && active.matches(it.name) }.sortedByDescending { it.lastModified() }
        val sb = StringBuilder()
        sb.append("# MuseWrite 日志导出 · 当前版本 ").append(MwLog.currentVersionLabel()).append(" · 仅含当前版本活动日志\n")
        if (files.isEmpty()) { sb.append("(还没有日志)"); return sb.toString() }
        val f = files.first()
        sb.append("===== ").append(f.name).append(" =====\n")
        val lines = runCatching { f.readLines() }.getOrDefault(emptyList())
        sb.append(lines.takeLast(maxLines).joinToString("\n"))
        return sb.toString()
    }

    /** 导出到用户自选的 Uri（SAF「保存到…」，不需要任何存储权限）。 */
    fun exportToUri(ctx: Context, uri: android.net.Uri) {
        val out = ctx.contentResolver.openOutputStream(uri) ?: throw IllegalStateException("打不开目标文件")
        out.use { it.write(readTail(ctx, 5000).toByteArray(Charsets.UTF_8)) }
    }

    /** 导出到系统「下载」目录（走 MediaStore，不需要存储权限）。返回展示用的位置。 */
    fun exportToDownloads(ctx: Context): String? = runCatching {
        val name = "musewrite-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".txt"
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolver = ctx.contentResolver
        val uri: Uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: return null
        resolver.openOutputStream(uri)?.use { out ->
            out.write(readTail(ctx, 5000).toByteArray())
        } ?: return null
        values.clear()
        values.put(MediaStore.Downloads.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        "下载/" + name
    }.getOrNull()
}
