package com.congge.musewrite.core

import org.json.JSONArray
import org.json.JSONObject

data class ApiKeyEntry(val key: String, val remark: String, val active: Boolean)

/** 多 Key 池：api_key_by_vendor = { vendorId: [{key, remark, active}] }；旧版 "vendor":"单个key" 自动迁移。 */
object KeyVault {
    fun normalize(raw: String?, fallbackVendor: String, fallbackKey: String): String {
        val out = JSONObject()
        val text = (raw ?: "").trim()
        if (text.isNotEmpty() && text != "{}") {
            runCatching {
                val src = JSONObject(text)
                val vids = src.keys()
                while (vids.hasNext()) {
                    val vid = vids.next()
                    val arr = JSONArray(); val v = src.opt(vid)
                    when (v) {
                        is String -> if (v.isNotBlank()) arr.put(JSONObject().put("key", v).put("remark", "").put("active", true))
                        is JSONArray -> for (i in 0 until v.length()) {
                            val it = v.opt(i)
                            when (it) {
                                is String -> if (it.isNotBlank()) arr.put(JSONObject().put("key", it).put("remark", "").put("active", false))
                                is JSONObject -> if (it.optString("key").isNotBlank()) arr.put(JSONObject().put("key", it.optString("key")).put("remark", it.optString("remark")).put("active", it.optBoolean("active", false)))
                            }
                        }
                    }
                    if (arr.length() > 0) out.put(vid, arr)
                }
            }
        }
        if (!out.has(fallbackVendor)) {
            val arr = JSONArray()
            if (fallbackKey.isNotBlank()) arr.put(JSONObject().put("key", fallbackKey).put("remark", "").put("active", true))
            if (arr.length() > 0) out.put(fallbackVendor, arr)
        }
        return out.toString()
    }

    fun entries(vault: JSONObject, vendor: String): MutableList<ApiKeyEntry> {
        val list = ArrayList<ApiKeyEntry>()
        val arr = vault.optJSONArray(vendor) ?: return list
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val k = o.optString("key")
            if (k.isBlank()) continue
            list.add(ApiKeyEntry(k, o.optString("remark"), o.optBoolean("active", false)))
        }
        return list
    }

    fun save(vault: JSONObject, vendor: String, list: List<ApiKeyEntry>) {
        val arr = JSONArray()
        for (e in list) if (e.key.isNotBlank()) arr.put(JSONObject().put("key", e.key).put("remark", e.remark).put("active", e.active))
        if (arr.length() == 0) vault.remove(vendor) else vault.put(vendor, arr)
    }

    fun activeKey(vault: JSONObject, vendor: String): String {
        val list = entries(vault, vendor)
        return (list.firstOrNull { it.active } ?: list.firstOrNull())?.key ?: ""
    }

    fun mask(key: String): String {
        val k = key.trim()
        if (k.length <= 8) return k.take(2) + "******" + k.takeLast(1)
        return k.take(6) + "******" + k.takeLast(4)
    }

    fun displayRemark(remark: String): String = if (remark.isBlank()) "无备注" else remark
}
