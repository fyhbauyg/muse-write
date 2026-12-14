package com.congge.musewrite.core

import android.content.Context
import org.json.JSONObject

data class VendorPreset(
    val id: String,
    val name: String,
    val endpoint: String,
    val apiHost: String,
    val apiPath: String,
    val models: List<String>,
    val thinkingApi: String,
    val auth: String,
    val note: String,
)

/** 厂商预设目录：assets/vendors.json，由 spec/vendors.json 同步（数据来源 Chatbox providers + DSH pi-ai provider catalog）。 */
object VendorPresets {
    @Volatile private var cached: List<VendorPreset>? = null

    fun load(ctx: Context): List<VendorPreset> {
        cached?.let { return it }
        val list = ArrayList<VendorPreset>()
        runCatching {
            val text = ctx.assets.open("vendors.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
            val arr = JSONObject(text).optJSONArray("vendors") ?: return@runCatching
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                if (id.isBlank()) continue
                val models = ArrayList<String>()
                val ma = o.optJSONArray("models")
                if (ma != null) for (j in 0 until ma.length()) { val m = ma.optString(j); if (m.isNotBlank()) models.add(m) }
                var host = o.optString("api_host")
                var path = o.optString("api_path")
                val ep = o.optString("endpoint")
                if (host.isBlank() && path.isBlank() && ep.isNotBlank()) { val sp = ApiUrl.split(ep); host = sp.first; path = sp.second }
                list.add(VendorPreset(id, o.optString("name", id), ep, host, path, models,
                    o.optString("thinking_api", "auto"), o.optString("auth", "api_key"), o.optString("note")))
            }
        }
        cached = list
        return list
    }
}
