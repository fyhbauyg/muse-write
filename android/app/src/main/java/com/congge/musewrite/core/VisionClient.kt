package com.congge.musewrite.core

import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/** 独立 Vision OCR 通道：把截图以 data URL 发给 OpenAI 兼容视觉模型，取回纯文本。 */
class VisionClient(private val cfg: MwConfig, private val log: MwLog) {
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    /** Vision API key：优先专用 vision_api_key；留空时复用已保存的 GLM 厂商密钥。 */
    private fun apiKey(): String {
        val direct = cfg.str("vision_api_key").trim()
        if (direct.isNotEmpty()) return direct
        val vault = runCatching { JSONObject(cfg.str("api_key_by_vendor")) }.getOrNull() ?: return ""
        for (vid in listOf("glm", "glm-coding", "zai", "zai-coding-cn")) {
            val key = KeyVault.activeKey(vault, vid)
            if (key.isNotBlank()) return key
        }
        // 兼容：用户把 GLM 密钥填在了主模型的「API 密钥」里，且 Vision 沿用同一个 GLM 域名。
        val host = cfg.str("vision_api_host").lowercase()
        if (host.contains("bigmodel.cn") || host.contains("z.ai")) {
            val current = cfg.str("api_key").trim()
            if (current.isNotEmpty()) return current
        }
        return ""
    }

    /** 拉取视觉模型列表：GET {vision_api_host}/models。 */
    fun listModels(): List<String> {
        val host = cfg.str("vision_api_host").trim().trimEnd('/').removeSuffix("/chat/completions")
        if (host.isBlank()) throw IllegalStateException("未配置 Vision API 主机")
        val key = apiKey()
        val req = Request.Builder().url(host + "/models")
            .header("Accept", "application/json")
            .apply { if (key.isNotEmpty()) header("Authorization", "Bearer " + key) }
            .get().build()
        val client = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException("Vision API HTTP " + resp.code + "：" + raw.take(160))
            val root = runCatching { JSONObject(raw) }.getOrElse { throw IllegalStateException("返回非 JSON：" + raw.take(120)) }
            val arr = root.optJSONArray("data") ?: root.optJSONArray("models") ?: runCatching { JSONArray(raw) }.getOrNull()
                ?: throw IllegalStateException("返回缺少 data/models")
            val out = ArrayList<String>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i)
                val id = o?.optString("id")?.trim().orEmpty().ifBlank { arr.optString(i).trim() }
                if (id.isNotEmpty() && !out.contains(id)) out.add(id)
            }
            return out
        }
    }

    private fun prepareImage(src: Bitmap): String {
        var bmp = src
        val maxDim = maxOf(bmp.width, bmp.height)
        if (maxDim > 1600) {
            val scale = 1600f / maxDim
            val w = (bmp.width * scale).toInt().coerceAtLeast(1)
            val h = (bmp.height * scale).toInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(bmp, w, h, true)
            if (scaled !== bmp) {
                bmp.recycle()
                bmp = scaled
            }
        }
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
        if (bmp !== src) bmp.recycle()
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    fun ocr(image: Bitmap): String {
        if (!cfg.bool("vision_enabled")) throw IllegalStateException("图片识别通道未启用（vision_enabled=false）")
        val host = cfg.str("vision_api_host").trim()
        val endpoint = ApiUrl.compose(host, cfg.str("vision_api_path"))
        if (host.isBlank() || endpoint.isBlank()) throw IllegalStateException("未配置 Vision API 主机")
        val model = cfg.str("vision_model").trim()
        if (model.isBlank()) throw IllegalStateException("未配置 vision_model")
        val key = apiKey()
        val b64 = prepareImage(image)
        log.i("vision", "POST " + endpoint + " model=" + model + " image_chars=" + b64.length)

        val userContent = JSONArray()
            .put(JSONObject().put("type", "text").put("text", "请完整、顺序转写这张图片里所有可见文字，尽量保留换行和标点；只输出转写文字，不要解释、不要加标题、不要补写图片里没有的内容。"))
            .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64," + b64)))
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", "你是屏幕文字识别器，只做 OCR 转写，不做回答或续写。"))
            .put(JSONObject().put("role", "user").put("content", userContent))
        val body = JSONObject()
            .put("model", model)
            .put("stream", false)
            .put("temperature", 0)
            .put("max_tokens", 1024)
            .put("messages", messages)
        val req = Request.Builder().url(endpoint).post(body.toString().toRequestBody(jsonType))
            .header("Accept", "application/json")
            .apply { if (key.isNotEmpty()) header("Authorization", "Bearer " + key) }
            .build()
        val client = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException("Vision API HTTP " + resp.code + "：" + raw.take(240))
            val root = runCatching { JSONObject(raw) }.getOrElse { throw IllegalStateException("Vision API 返回非 JSON：" + raw.take(160)) }
            val err = root.optJSONObject("error")
            if (err != null) throw IllegalStateException("Vision API 错误：" + err.optString("message", err.toString()))
            val choices = root.optJSONArray("choices") ?: throw IllegalStateException("Vision API 返回缺少 choices")
            val msg = choices.optJSONObject(0)?.optJSONObject("message") ?: throw IllegalStateException("Vision API 返回缺少 message")
            val content = msg.opt("content")
            val text = when (content) {
                is String -> content
                is JSONArray -> {
                    val sb = StringBuilder()
                    for (i in 0 until content.length()) {
                        val part = content.optJSONObject(i) ?: continue
                        val t = part.optString("text")
                        if (t.isNotEmpty()) sb.append(t)
                    }
                    sb.toString()
                }
                else -> ""
            }.trim()
            if (text.isEmpty()) throw IllegalStateException("Vision API 返回空文字")
            log.i("vision", "OCR ok chars=" + text.length)
            return text
        }
    }
}
