package com.congge.musewrite.service

import android.app.Notification
import android.content.Context
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import org.json.JSONObject

/**
 * HyperOS 焦点通知 / 超级岛模板（照 ccch1mneyyy/dsh-Go 的 XiaomiFocus.kt 结构重写，未复制其源码文件）。
 * 只有系统通过 canShowFocus 放行时附加 miui.focus.param / miui.focus.pics；否则保持普通通知。
 */
object XiaomiFocus {
    private const val EXTRA_PARAM = "miui.focus.param"
    private const val EXTRA_PICS = "miui.focus.pics"
    private const val PIC_ICON = "miui.focus.pic_icon"
    private const val PROTOCOL_SETTING = "notification_focus_protocol"
    private val PROVIDER = Uri.parse("content://miui.statusbar.notification.public")
    private const val TTL = 60_000L
    @Volatile private var cached: Pair<Long, Boolean>? = null

    private fun rawAllowed(ctx: Context): Boolean {
        if (Build.MANUFACTURER.equals("Xiaomi", true).not() && Build.BRAND.equals("Xiaomi", true).not()
            && !Build.MANUFACTURER.contains("Redmi", true) && !Build.BRAND.contains("Redmi", true) && !Build.BRAND.contains("Xiaomi", true)) return false
        val protocol = runCatching { Settings.System.getInt(ctx.contentResolver, PROTOCOL_SETTING, 0) }.getOrDefault(0)
        if (protocol < 1) return false
        return runCatching {
            val extras = Bundle().apply { putString("package", ctx.packageName) }
            ctx.contentResolver.call(PROVIDER, "canShowFocus", null, extras)?.getBoolean("canShowFocus", false) == true
        }.getOrDefault(false)
    }

    fun allowed(ctx: Context): Boolean {
        val now = SystemClock.elapsedRealtime()
        cached?.let { (at, ok) -> if (now - at < TTL) return ok }
        val ok = rawAllowed(ctx)
        cached = now to ok
        return ok
    }

    fun apply(ctx: Context, builder: Notification.Builder, title: String, text: String, wordRaw: String, icon: Icon) {
        if (!allowed(ctx)) return
        val word = wordRaw.take(6)
        val pic = JSONObject().put("type", 1).put("pic", PIC_ICON)
        val island = JSONObject()
            .put("islandProperty", 1)
            .put("bigIslandArea", JSONObject().put("imageTextInfoLeft",
                JSONObject().put("type", 1).put("picInfo", pic).put("textInfo", JSONObject().put("title", word))))
            .put("smallIslandArea", JSONObject().put("picInfo", pic))
        val paramV2 = JSONObject()
            .put("protocol", 1)
            .put("business", "musewrite_live")
            .put("updatable", true)
            .put("enableFloat", false)
            .put("ticker", "$word · $title")
            .put("aodTitle", word)
            .put("param_island", island)
            .put("baseInfo", JSONObject().put("type", 2).put("title", title).put("content", text))
        val json = JSONObject().put("param_v2", paramV2).toString()
        val pics = Bundle().apply { putParcelable(PIC_ICON, icon) }
        builder.addExtras(Bundle().apply {
            putString(EXTRA_PARAM, json)
            putBundle(EXTRA_PICS, pics)
        })
    }
}
