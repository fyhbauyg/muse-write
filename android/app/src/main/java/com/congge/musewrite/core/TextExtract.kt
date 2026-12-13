package com.congge.musewrite.core

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

/** 从用户选的文件里取纯文本：支持 txt/md 等纯文本，以及 .docx（zip + word/document.xml，不依赖任何第三方库）。 */
object TextExtract {

    fun displayName(ctx: Context, uri: Uri): String =
        runCatching {
            ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (i >= 0 && c.moveToFirst()) c.getString(i) else ""
            } ?: ""
        }.getOrDefault("")

    /** 返回纯文本；读不出来抛异常（由调用方提示）。 */
    fun read(ctx: Context, uri: Uri): String {
        val name = displayName(ctx, uri).lowercase()
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalStateException("读不到文件")
        return when {
            name.endsWith(".docx") -> docxToText(bytes)
            name.endsWith(".doc") -> throw IllegalStateException("老式 .doc 解析不了，请用 Word 另存为 .docx 或 .txt")
            else -> decodeText(bytes)
        }
    }

    private fun decodeText(bytes: ByteArray): String {
        val utf8 = runCatching { bytes.toString(Charsets.UTF_8) }.getOrDefault("")
        // 简单判定：UTF-8 解码出现大量替换符就试 GB18030（中文老 txt 常见）
        val bad = utf8.count { it == '\uFFFD' }
        if (bad > 0 && bad * 20 > utf8.length) {
            return runCatching { bytes.toString(charset("GB18030")) }.getOrDefault(utf8)
        }
        return utf8.removePrefix("\uFEFF")
    }

    /** docx 就是 zip：取 word/document.xml，去掉标签，保留段落换行。 */
    fun docxToText(zipBytes: ByteArray): String {
        var xml: String? = null
        ZipInputStream(zipBytes.inputStream()).use { zis ->
            var e = zis.nextEntry
            while (e != null) {
                if (e.name == "word/document.xml") {
                    xml = readAll(zis).toString(Charsets.UTF_8)
                    break
                }
                e = zis.nextEntry
            }
        }
        val raw = xml ?: throw IllegalStateException("这个 docx 里没有 word/document.xml")
        val withBreaks = raw
            .replace("</w:p>", "\n")
            .replace("<w:br/>", "\n")
            .replace("<w:tab/>", "\t")
        val noTags = withBreaks.replace(Regex("<[^>]+>"), "")
        return noTags
            .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&apos;", "'")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    private fun readAll(i: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = i.read(buf)
            if (n <= 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
