package com.congge.musewrite.core

import android.content.Context
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import com.congge.musewrite.core.EndpointProbe

/** 带错误码的模型调用异常（code 见 CONTRACT §7）。 */
class LlmException(
    val code: String,
    val vars: Map<String, String> = emptyMap(),
    val retryable: Boolean = true,
    val httpStatus: Int = 0,
) : Exception(code)

/** CONTRACT §3.1：OpenAI 兼容 /chat/completions，n:1，stream:false，Bearer 取不到就不发。 */
class HttpLlmClient(private val ctx: Context, private val cfg: MwConfig, private val log: MwLog) {

    companion object {
        /** 进程级共享底座：连接池与 dispatcher 复用，超时按实例覆盖。 */
        private val BASE: OkHttpClient = OkHttpClient.Builder().build()
    }


    // 复用同一个连接池/线程池：每次生成都 new 一个 OkHttpClient 会堆出大量空闲线程（一审 A-5）
    private val client: OkHttpClient = BASE.newBuilder()
        .connectTimeout(cfg.int("connect_timeout_ms").toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(cfg.int("request_timeout_ms").toLong(), TimeUnit.MILLISECONDS)
        .writeTimeout(cfg.int("request_timeout_ms").toLong(), TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .build()

    fun baseUrl(): String {
        val ep = cfg.str("endpoint").trim().trimEnd('/')
        return if (ep.endsWith("/chat/completions")) ep.removeSuffix("/chat/completions") else ep.substringBeforeLast('/', ep)
    }

    fun checkEndpoint(): String? = ConfigValidator.validate(cfg)

    private fun applyHeaders(b: Request.Builder) {
        b.header("Content-Type", "application/json")
        b.header("User-Agent", "MuseWrite/1.0 (android)")
        val key = MwConfigStore.apiKey(cfg)
        if (key.isNotEmpty()) b.header("Authorization", "Bearer " + key)
        val extra = cfg.str("request_extra_headers").trim()
        if (extra.startsWith("{")) {
            runCatching { JSONObject(extra) }.getOrNull()?.let { o ->
                val keys = o.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val lower = k.lowercase()
                    if (lower == "authorization" || lower == "content-type") continue
                    val v = o.optString(k, "")
                    if (k.isNotBlank()) b.header(k, v)
                }
            }
        }
    }

    suspend fun chat(system: String, user: String, temperature: Float, maxTokens: Int): String {
        checkEndpoint()?.let { throw LlmException(it, emptyMap(), false) }
        return try {
            chatOnce(system, user, temperature, maxTokens)
        } catch (e: LlmException) {
            // 换网（家里 Wi-Fi ↔ EasyTier）后旧地址必挂，这里自动换一个能通的再试一次。
            if (e.code != "MW-E101" && e.code != "MW-E110") throw e
            val found = EndpointProbe.probe(ctx, MwConfigStore.apiKey(cfg), log) ?: throw e
            cfg.put("api_host", found.base + "/v1")
            cfg.put("api_path", "/chat/completions")
            cfg.put("endpoint", found.base + "/v1/chat/completions")
            MwConfigStore.save(ctx, cfg)
            log.i("llm", "地址不可达，已切到 " + found.base + " 重试")
            chatOnce(system, user, temperature, maxTokens)
        }
    }

    /** 从文本里抠出第一个 JSON 数组片段（模型把候选写进 reasoning_content 时用得上）。 */
    private fun jsonArrayIn(text: String): String? {
        val from = text.indexOf('[')
        val to = text.lastIndexOf(']')
        if (from !in 0 until to) return null
        val sub = text.substring(from, to + 1)
        return runCatching { org.json.JSONArray(sub); sub }.getOrNull()
    }

    private suspend fun chatOnce(
        system: String,
        user: String,
        temperature: Float,
        maxTokens: Int,
        allowGrow: Boolean = true,
    ): String {
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", system))
            .put(JSONObject().put("role", "user").put("content", user))
        val body = JSONObject()
            .put("model", cfg.str("model"))
            .put("messages", messages)
            .put("temperature", temperature.toDouble())
            .put("top_p", cfg.float("top_p").toDouble())
            .put("max_tokens", maxTokens)
            .put("stream", false)
            .put("n", 1)
        val thinkingFields = Thinking.fields(cfg)
        val tk = thinkingFields.keys()
        while (tk.hasNext()) { val k = tk.next(); body.put(k, thinkingFields.get(k)) }
        val payload = body.toString()
        val req = Request.Builder()
            .url(cfg.str("endpoint"))
            .apply { applyHeaders(this) }
            .post(payload.toRequestBody("application/json".toMediaType()))
            .build()
        log.d("llm", "POST " + cfg.str("endpoint") + " model=" + cfg.str("model") + " max_tokens=" + maxTokens + " thinking={" + Thinking.describe(cfg) + "}")
        val text = execute(req)
        var json = runCatching { JSONObject(text) }.getOrNull()
        if (json == null) {
            // 有服务端不按 JSON 回、或夹了 SSE 前缀：先把第一个 {...} 抠出来再试一次
            val from = text.indexOf('{')
            val to = text.lastIndexOf('}')
            if (from in 0 until to) {
                json = runCatching { JSONObject(text.substring(from, to + 1)) }.getOrNull()
            }
            if (json == null) {
                log.w("llm", "响应不是 JSON，前 160 字：" + text.take(160).replace("\n", " "))
                // 极端情况：有的后端的 data 字段直接就是正文，整包当内容用，别整轮报废
                if (text.isNotBlank() && !text.trimStart().startsWith("<")) return text
                throw LlmException("MW-E120", mapOf("detail" to text.take(80)), true)
            }
        }
        val choices = json.optJSONArray("choices")
        val first = if (choices != null && choices.length() > 0) choices.optJSONObject(0) else null
        val msg = first?.optJSONObject("message")
        val content = msg?.optString("content") ?: ""
        if (content.isNotBlank()) return content

        // 空 content 的常见原因：模型把预算全花在思考上（finish_reason=length，正文还没开始写）
        val reasoning = msg?.optString("reasoning_content") ?: ""
        val finish = first?.optString("finish_reason") ?: ""
        if (reasoning.isNotBlank()) {
            jsonArrayIn(reasoning)?.let {
                log.w("llm", "content 为空，改从思考内容里取到候选数组")
                return it
            }
            if (allowGrow) {
                val bigger = (maxTokens * 3).coerceAtMost(2048)
                log.w("llm", "思考占满输出预算(finish=" + finish + ")，max_tokens " + maxTokens + " → " + bigger + " 重试一次")
                val stricter = system + "\n重要：直接输出 JSON 数组，不要写任何思考过程或解释。"
                return chatOnce(stricter, user, temperature, bigger, allowGrow = false)
            }
        }
        if (finish == "length" && allowGrow) {
            val bigger = (maxTokens * 3).coerceAtMost(2048)
            log.w("llm", "输出被截断(finish=length 且正文为空)，max_tokens " + maxTokens + " → " + bigger + " 重试一次")
            return chatOnce(system, user, temperature, bigger, allowGrow = false)
        }
        val legacy = first?.optString("text") ?: ""
        if (legacy.isNotBlank()) return legacy
        log.w("llm", "choices 里没有 content，响应前 160 字：" + text.take(160).replace("\n", " "))
        throw LlmException("MW-E120", mapOf("detail" to text.take(80)), true)
    }

    /** GET {base}/models 填充模型下拉；取不到时设置页允许手填。 */
    suspend fun listModels(): List<String> {
        checkEndpoint()?.let { throw LlmException(it, emptyMap(), false) }
        val base = baseUrl().trimEnd('/')
        val origin = base.replace(Regex("/(v1|api)(/.*)?$"), "")
        val candidates = linkedSetOf(
            "$base/models",
            "$origin/v1/models",
            "$origin/models"
        )
        var lastError: LlmException? = null
        for (url in candidates) {
            try {
                val req = Request.Builder().url(url).apply { applyHeaders(this) }.get().build()
                log.d("llm", "GET " + url)
                val text = execute(req)
                val ids = parseModelIds(text)
                if (ids.isNotEmpty()) return ids
            } catch (e: LlmException) {
                lastError = e
                log.w("llm", "GET " + url + " 失败: " + e.code + " http=" + e.httpStatus)
            }
        }
        if (lastError != null) throw lastError!!
        return emptyList()
    }

    private fun parseModelIds(text: String): List<String> {
        val root = runCatching { JSONObject(text) }.getOrNull()
        val arr = root?.optJSONArray("data") ?: root?.optJSONArray("models") ?: runCatching {
            org.json.JSONArray(text)
        }.getOrNull() ?: return emptyList()
        val out = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val id = arr.optJSONObject(i)?.optString("id")
                ?.ifBlank { arr.optJSONObject(i)?.optString("name") ?: "" }
                ?: arr.optString(i, "")
            if (!id.isNullOrBlank()) out.add(id.trim())
        }
        return out
    }

    private suspend fun execute(req: Request): String {
        val call = client.newCall(req)
        val response: Response = suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { runCatching { call.cancel() } }
            call.enqueue(object : Callback {
                override fun onFailure(c: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(mapIo(e))
                }

                override fun onResponse(c: Call, r: Response) {
                    if (cont.isActive) cont.resume(r) else r.close()
                }
            })
        }
        return response.use { r ->
            val code = r.code
            val body = r.body?.string() ?: ""
            if (code in 200..299) body else throw httpError(code, body)
        }
    }

    private fun mapIo(e: IOException): LlmException {
        val endpoint = cfg.str("endpoint")
        val timeoutSec = (cfg.int("request_timeout_ms") / 1000).toString()
        return when (e) {
            is SocketTimeoutException -> LlmException("MW-E110", mapOf("timeout" to timeoutSec), true)
            is ConnectException -> LlmException("MW-E101", mapOf("endpoint" to endpoint), true)
            is UnknownHostException -> LlmException("MW-E101", mapOf("endpoint" to endpoint), true)
            else -> LlmException("MW-E101", mapOf("endpoint" to endpoint), true)
        }
    }

    private fun httpError(status: Int, body: String): LlmException {
        val snippet = body.take(160)
        log.w("llm", "http " + status + " body=" + snippet)
        return when {
            status == 401 -> LlmException("MW-E102", emptyMap(), false, status)
            status == 403 -> LlmException("MW-E103", emptyMap(), false, status)
            status == 404 -> LlmException("MW-E104", emptyMap(), false, status)
            status == 429 -> LlmException("MW-E111", emptyMap(), true, status)
            status >= 500 -> LlmException("MW-E112", emptyMap(), true, status)
            else -> LlmException("MW-E999", mapOf("detail" to ("HTTP " + status)), true, status)
        }
    }
}
