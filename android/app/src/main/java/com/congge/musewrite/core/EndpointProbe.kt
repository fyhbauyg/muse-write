package com.congge.musewrite.core

import android.content.Context
import android.net.ConnectivityManager
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket

/**
 * 地址自动探测：手机和电脑不在同一网段、或电脑换了网卡时，192.168.x.y 会失效。
 * 这里枚举「本机各网段的 .1/.2/.3 + 网关」× 常见端口（8080/8081/80），
 * 逐个 GET /v1/models，第一个回 200 且能解析出模型名的就是它。
 */
object EndpointProbe {

    data class Result(val base: String, val models: List<String>)

    private val COMMON_PORTS = listOf(8080, 8081, 80)

    /** 记住打通过的地址：换网（家里 Wi-Fi ↔ EasyTier）时直接用，不用每次扫网段。 */
    fun cachedBases(ctx: Context): List<String> =
        MwConfigStore.prefs(ctx).getString("endpoint_cache", "").orEmpty()
            .split(',').map { it.trim() }.filter { it.startsWith("http") }

    fun remember(ctx: Context, base: String) {
        val list = (listOf(base) + cachedBases(ctx)).distinct().take(5)
        MwConfigStore.prefs(ctx).edit().putString("endpoint_cache", list.joinToString(",")).apply()
    }

    fun probe(ctx: Context, apiKey: String, log: MwLog): Result? {
        val current = runCatching {
            MwConfigStore.load(ctx).str("endpoint")
        }.getOrDefault("")
        val hosts = LinkedHashSet<String>()
        cachedBases(ctx).forEach { b -> hostOf(b)?.let { hosts.add(it) } }
        hostOf(current)?.let { hosts.add(it) }
        localSubnetHosts().forEach { hosts.add(it) }
        gatewayHost(ctx)?.let { hosts.add(it) }
        val ports = LinkedHashSet<Int>()
        portOf(current)?.let { ports.add(it) }
        ports.addAll(COMMON_PORTS)

        log.d("probe", "候选 " + hosts.joinToString(",") + " 端口 " + ports.joinToString(","))
        for (h in hosts) {
            for (p in ports) {
                val base = "http://" + h + ":" + p
                val models = tryModels(base, apiKey, log) ?: continue
                if (models.isNotEmpty()) {
                    log.i("probe", "采用 " + base + " models=" + models.joinToString(","))
                    remember(ctx, base)
                    return Result(base, models)
                }
            }
        }

        // 常见猜测没中就整段 /24 扫一遍：EasyTier / Wi-Fi 换网时电脑不一定在 .1/.2。
        log.i("probe", "猜测未命中，开始扫网段")
        for (subnet in localSubnets()) {
            val hit = sweepSubnet(subnet, ports.elementAt(0), apiKey, log) ?: continue
            remember(ctx, hit.first)
            return Result(hit.first, hit.second)
        }
        log.w("probe", "全部候选都没通")
        return null
    }

    /** 直接查 /v1/models；兼容 OpenAI 的 data[].id 与本机 llama 的 models[].name。 */
    fun tryModels(base: String, apiKey: String, log: MwLog): List<String>? {
        val url = base.trimEnd('/') + "/v1/models"
        val out = StringBuilder()
        val code = httpGet(url, apiKey, out)
        if (code !in 200..299) {
            log.d("probe", url + " -> " + code)
            return null
        }
        return parseModelIds(out.toString())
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

    private fun httpGet(url: String, apiKey: String, sink: StringBuilder): Int {
        return runCatching {
            val u = java.net.URL(url)
            val conn = u.openConnection() as java.net.HttpURLConnection
            conn.connectTimeout = 1200
            conn.readTimeout = 2000
            conn.requestMethod = "GET"
            if (apiKey.isNotEmpty()) conn.setRequestProperty("Authorization", "Bearer " + apiKey)
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            stream?.use { sink.append(it.readBytes().toString(Charsets.UTF_8)) }
            conn.disconnect()
            code
        }.getOrDefault(-1)
    }

    /** 本机所有非回环 IPv4 网段（含 EasyTier 的 tun，如 192.168.100.x）。 */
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

    /** 并行扫一个 /24 的指定端口，第一个回 200 且能解析出模型名的就是它。 */
    private fun sweepSubnet(subnet: String, port: Int, apiKey: String, log: MwLog): Pair<String, List<String>>? {
        val pool = java.util.concurrent.Executors.newFixedThreadPool(24)
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        val found = java.util.concurrent.atomic.AtomicReference<Pair<String, List<String>>?>(null)
        val myIp = runCatching { localSubnets() }.getOrDefault(emptyList()).let { "" }
        try {
            val futures = (1..254).map { last ->
                pool.submit {
                    if (stop.get()) return@submit
                    val h = subnet + "." + last
                    if (h == myIp) return@submit
                    val base = "http://" + h + ":" + port
                    val models = tryModels(base, apiKey, log) ?: return@submit
                    if (models.isNotEmpty() && stop.compareAndSet(false, true)) {
                        log.i("probe", "扫到 " + base + " models=" + models.joinToString(","))
                        found.set(base to models)
                    }
                }
            }
            futures.forEach { runCatching { it.get(4, java.util.concurrent.TimeUnit.SECONDS) } }
        } finally {
            pool.shutdownNow()
        }
        return found.get()
    }

    private fun localSubnetHosts(): List<String> {
        val out = ArrayList<String>()
        runCatching {
            NetworkInterface.getNetworkInterfaces().toList().forEach { nif ->
                if (!nif.isUp || nif.isLoopback) return@forEach
                nif.inetAddresses.toList().forEach { a ->
                    if (a is Inet4Address && !a.isLoopbackAddress) {
                        val ip = a.hostAddress ?: return@forEach
                        val prefix = ip.substringBeforeLast('.', "")
                        if (prefix.startsWith("192.168.") || prefix.startsWith("10.") ||
                            prefix.startsWith("172.16.") || prefix.startsWith("172.17.") ||
                            prefix.startsWith("172.18.") || prefix.startsWith("172.19.")
                        ) {
                            for (last in listOf("1", "2", "3", "100")) out.add(prefix + "." + last)
                        }
                    }
                }
            }
        }
        return out
    }

    private fun gatewayHost(ctx: Context): String? = runCatching {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val lp = cm.getLinkProperties(cm.activeNetwork) ?: return null
        lp.routes.firstOrNull { it.isDefaultRoute && it.gateway != null }?.gateway?.hostAddress
    }.getOrNull()

    private fun hostOf(url: String): String? = runCatching {
        java.net.URI(url).host
    }.getOrNull()

    private fun portOf(url: String): Int? = runCatching {
        val p = java.net.URI(url).port
        if (p > 0) p else null
    }.getOrNull()
}
