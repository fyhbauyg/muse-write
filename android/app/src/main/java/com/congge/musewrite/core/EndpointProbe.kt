package com.congge.musewrite.core

import android.content.Context
import android.net.ConnectivityManager
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * 地址自动探测：不要求用户填任何东西。
 * 1) 先用「缓存地址 + 本机网段常见主机」逐个试 key，谁能返回模型列表就用谁；
 * 2) 都不行就把本机每个网段的 /24 并行扫一遍，收集所有会答 HTTP 的主机，再逐个试 key；
 * 3) 找到后写回配置并记进缓存。网关（.1）不优先，避免把路由器当成模型服务。
 */
object EndpointProbe {

    data class Result(val base: String, val models: List<String>, val apiKey: String = "")

    private val COMMON_PORTS = listOf(8080, 8081, 80)

    fun cachedBases(ctx: Context): List<String> =
        MwConfigStore.prefs(ctx).getString("endpoint_cache", "").orEmpty()
            .split(',').map { it.trim() }.filter { it.startsWith("http") }

    fun remember(ctx: Context, base: String) {
        val list = (listOf(base) + cachedBases(ctx)).distinct().take(5)
        MwConfigStore.prefs(ctx).edit().putString("endpoint_cache", list.joinToString(",")).apply()
    }

    /** 只试用户自己填的那把钥匙，以及「不填」——绝不猜测、不内置任何密钥。 */
    fun keyCandidates(stored: String): List<String> =
        listOf(stored, "").map { it.trim() }.distinct()

    fun probe(ctx: Context, apiKey: String, log: MwLog): Result? = probeWithKeys(ctx, keyCandidates(apiKey), log)

    fun probeWithKeys(ctx: Context, keys: List<String>, log: MwLog): Result? {
        // 1) 快速路径：缓存地址 → 当前地址 → 本机网段 .2/.3/.100/.1
        for (b in quickBases(ctx)) {
            tryKeys(b, keys, log)?.let {
                remember(ctx, b)
                log.i("probe", "采用 " + b + " models=" + it.joinToString(","))
                return Result(b, it, matchedKey)
            }
        }
        // 2) 整段扫描：找出所有会答话的主机，逐个试 key
        log.i("probe", "快速候选未命中，开始扫网段")
        for (subnet in localSubnets()) {
            for (host in sweepResponders(subnet, log)) {
                val base = "http://" + host + ":8080"
                val m = tryKeys(base, keys, log) ?: continue
                remember(ctx, base)
                log.i("probe", "采用 " + base + " models=" + m.joinToString(","))
                return Result(base, m, matchedKey)
            }
        }
        log.w("probe", "全部候选都没通")
        return null
    }

    @Volatile
    private var matchedKey = ""

    private fun tryKeys(base: String, keys: List<String>, log: MwLog): List<String>? {
        for (k in keys) {
            val m = tryModels(base, k, log)
            if (!m.isNullOrEmpty()) { matchedKey = k; return m }
        }
        return null
    }

    private fun quickBases(ctx: Context): List<String> {
        val out = LinkedHashSet<String>()
        cachedBases(ctx).forEach { out.add(it.trimEnd('/')) }
        val current = runCatching { MwConfigStore.load(ctx).str("endpoint") }.getOrDefault("")
        hostOf(current)?.let { h -> COMMON_PORTS.forEach { out.add("http://" + h + ":" + it) } }
        val hosts = ArrayList<String>()
        localSubnets().forEach { s -> listOf("2", "3", "100", "1").forEach { hosts.add(s + "." + it) } }
        gatewayHost(ctx)?.let { hosts.add(it) }
        hosts.forEach { h -> COMMON_PORTS.forEach { out.add("http://" + h + ":" + it) } }
        return out.toList()
    }

    fun tryModels(base: String, apiKey: String, log: MwLog): List<String>? {
        val url = base.trimEnd('/') + "/v1/models"
        val sink = StringBuilder()
        val code = httpGet(url, apiKey, sink)
        if (code !in 200..299) {
            log.d("probe", url + " -> " + code)
            return null
        }
        return parseModelIds(sink.toString())
    }

    fun parseModelIds(text: String): List<String> {
        val root = runCatching { org.json.JSONObject(text) }.getOrNull() ?: return emptyList()
        for (key in listOf("data", "models")) {
            val arr = root.optJSONArray(key) ?: continue
            val out = ArrayList<String>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id").ifBlank { o.optString("name") }.ifBlank { o.optString("model") }
                if (id.isNotBlank()) out.add(id.trim())
            }
            if (out.isNotEmpty()) return out
        }
        return emptyList()
    }

    private fun httpGet(url: String, apiKey: String, sink: StringBuilder): Int = runCatching {
        val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        conn.connectTimeout = 900
        conn.readTimeout = 1500
        conn.requestMethod = "GET"
        if (apiKey.isNotEmpty()) conn.setRequestProperty("Authorization", "Bearer " + apiKey)
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        stream?.use { sink.append(it.readBytes().toString(Charsets.UTF_8)) }
        conn.disconnect()
        code
    }.getOrDefault(-1)

    /** 并行扫 /24 的 8080 端口，收集所有会答 HTTP 的主机（最多 10 个）。 */
    private fun sweepResponders(subnet: String, log: MwLog): List<String> {
        val pool = java.util.concurrent.Executors.newFixedThreadPool(32)
        val hits = java.util.Collections.synchronizedList(ArrayList<String>())
        try {
            (1..254).map { last ->
                pool.submit {
                    if (hits.size >= 10) return@submit
                    val h = subnet + "." + last
                    val code = httpCode("http://" + h + ":8080", "", log)
                    if (code >= 100) { hits.add(h); log.d("probe", "答话 " + h + " http=" + code) }
                }
            }.forEach { runCatching { it.get(3, java.util.concurrent.TimeUnit.SECONDS) } }
        } finally {
            pool.shutdownNow()
        }
        return hits.toList()
    }

    fun httpCode(base: String, apiKey: String, log: MwLog): Int = httpGet(base.trimEnd('/') + "/v1/models", apiKey, StringBuilder())

    private fun localSubnets(): List<String> {
        val out = LinkedHashSet<String>()
        runCatching {
            NetworkInterface.getNetworkInterfaces().toList().forEach { nif ->
                if (!nif.isUp || nif.isLoopback) return@forEach
                nif.inetAddresses.toList().forEach { a ->
                    if (a is Inet4Address && !a.isLoopbackAddress) {
                        (a.hostAddress ?: return@forEach).substringBeforeLast('.', "")
                            .takeIf { it.isNotEmpty() }?.let { out.add(it) }
                    }
                }
            }
        }
        return out.toList()
    }

    private fun gatewayHost(ctx: Context): String? = runCatching {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val lp = cm.getLinkProperties(cm.activeNetwork) ?: return@runCatching null
        lp.routes.firstOrNull { it.isDefaultRoute && it.gateway != null }?.gateway?.hostAddress
    }.getOrNull()

    private fun hostOf(url: String): String? = runCatching { java.net.URI(url).host }.getOrNull()
}
