package com.congge.musewrite.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/** 悬浮窗与设置页共用的轻量 UI 构件（不依赖 AppCompat / Material，构建依赖更少）。 */
object UiKit {

    val INK = Color.parseColor("#FF22201D")
    val SUB = Color.parseColor("#FF6B6660")
    val ACCENT = Color.parseColor("#FF2F6F5B")
    val ACCENT_DIM = Color.parseColor("#FF8FB3A6")
    val CARD = Color.parseColor("#FFFFFFFF")
    val STROKE = Color.parseColor("#FFE2DED7")
    val WARN = Color.parseColor("#FFB4541F")
    val PANEL_BG = Color.parseColor("#FFF7F5F2")

    fun dp(ctx: Context, v: Float): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics,
    ).toInt()

    fun round(color: Int, radiusDp: Float, strokeColor: Int = 0, strokeDp: Float = 0f): GradientDrawable {
        val d = GradientDrawable()
        d.shape = GradientDrawable.RECTANGLE
        d.cornerRadius = dp(AppCtxHolder.ctx, radiusDp).toFloat()
        d.setColor(color)
        if (strokeColor != 0 && strokeDp > 0f) d.setStroke(dp(AppCtxHolder.ctx, strokeDp), strokeColor)
        return d
    }

    fun label(ctx: Context, text: CharSequence, sizeSp: Float, color: Int): TextView {
        val t = TextView(ctx)
        t.text = text
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        t.setTextColor(color)
        t.includeFontPadding = false
        return t
    }

    fun chip(ctx: Context, text: String, selected: Boolean, onClick: () -> Unit): TextView {
        val t = label(ctx, text, 13f, if (selected) Color.WHITE else INK)
        t.setPadding(dp(ctx, 12f), dp(ctx, 6f), dp(ctx, 12f), dp(ctx, 6f))
        t.background = round(if (selected) ACCENT else CARD, 14f, STROKE, 1f)
        t.gravity = Gravity.CENTER
        t.setOnClickListener { onClick() }
        return t
    }

    fun button(ctx: Context, text: String, filled: Boolean, onClick: () -> Unit): TextView {
        val t = label(ctx, text, 14f, if (filled) Color.WHITE else ACCENT)
        t.setPadding(dp(ctx, 14f), dp(ctx, 8f), dp(ctx, 14f), dp(ctx, 8f))
        t.background = round(if (filled) ACCENT else CARD, 10f, if (filled) 0 else STROKE, 1f)
        t.gravity = Gravity.CENTER
        t.setOnClickListener { onClick() }
        return t
    }

    fun row(ctx: Context, vararg children: View): LinearLayout {
        val r = LinearLayout(ctx)
        r.orientation = LinearLayout.HORIZONTAL
        r.gravity = Gravity.CENTER_VERTICAL
        for (c in children) r.addView(c)
        return r
    }

    fun spacer(ctx: Context, w: Float = 0f, h: Float = 0f, weight: Float = 0f): View {
        val v = View(ctx)
        v.layoutParams = LinearLayout.LayoutParams(dp(ctx, w), dp(ctx, h), weight)
        return v
    }
}

/** 让 UiKit 的 shape 构造能拿到 dp 用的 Context（在 Application.onCreate 里设置）。 */
object AppCtxHolder {
    lateinit var ctx: Context
}
