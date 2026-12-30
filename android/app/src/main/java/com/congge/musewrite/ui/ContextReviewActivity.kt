package com.congge.musewrite.ui

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.congge.musewrite.core.ContextWindow
import com.congge.musewrite.core.LastContext
import com.congge.musewrite.core.LastContextData
import com.congge.musewrite.core.MwConfigStore
import com.congge.musewrite.core.MwLog
import com.congge.musewrite.core.ProofIssue
import com.congge.musewrite.core.Proofreader
import com.congge.musewrite.core.TextExtract
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 把「最近一次取到的上下文」与「小说查错结果」合并成一个界面：
 * 上文原文里用不同底色标出错字/用字（红）与逻辑/矛盾（紫），下面列出逐条建议。
 * 首页点「查错」会自动带 auto_check=true 跳到本界面并开始查错。
 */
class ContextReviewActivity : Activity() {

    companion object {
        const val EXTRA_AUTO_CHECK = "auto_check"
        private val TYPO_COLOR = Color.parseColor("#FFC62828")
        private val TYPO_BG = Color.parseColor("#26E53935")
        private val LOGIC_COLOR = Color.parseColor("#FF6A1B9A")
        private val LOGIC_BG = Color.parseColor("#26BA68C8")
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var data = LastContextData("", "", 0L, emptyList(), 0L)
    private var checking = false

    private lateinit var subtitle: TextView
    private lateinit var contextView: TextView
    private lateinit var resultTitle: TextView
    private lateinit var issuesBox: LinearLayout
    private lateinit var statusView: TextView
    private lateinit var progress: ProgressBar
    private var recheckBtn: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        data = loadSnapshot(this)
        setContentView(buildUi())
        refreshUi()
        val auto = intent?.getBooleanExtra(EXTRA_AUTO_CHECK, false) == true
        if (auto) startCheck()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun loadSnapshot(ctx: Context): LastContextData {
        var snap = LastContext.load(ctx)
        if (snap.text.isNotBlank()) return snap
        val cfg = MwConfigStore.load(ctx)
        val src = cfg.str("context_source").ifBlank { "auto" }
        val chars = cfg.int("context_chars").coerceAtLeast(1)
        if (src == "file") {
            val uri = MwConfigStore.prefs(ctx).getString("context_file_uri", "").orEmpty()
            if (uri.isNotBlank()) {
                val text = runCatching { TextExtract.read(ctx, Uri.parse(uri)) }.getOrDefault("")
                if (text.isNotBlank()) {
                    LastContext.save(ctx, ContextWindow.extract(text, text.length, chars), "指定文件")
                    snap = LastContext.load(ctx)
                }
            }
        } else if (src == "clipboard") {
            val clip = runCatching {
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
            }.getOrDefault("")
            if (clip.isNotBlank()) {
                LastContext.save(ctx, ContextWindow.extract(clip, clip.length, chars), "剪贴板")
                snap = LastContext.load(ctx)
            }
        }
        return snap
    }

    private fun buildUi(): View {
        val scroll = ScrollView(this)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        val pad = UiKit.dp(this, 18f)
        root.setPadding(pad, pad, pad, pad)
        scroll.addView(root)

        val title = UiKit.label(this, "上下文与查错", 22f, UiKit.INK)
        title.setTypeface(null, Typeface.BOLD)
        root.addView(title)

        subtitle = UiKit.label(this, "", 12f, UiKit.SUB)
        subtitle.setPadding(0, UiKit.dp(this, 4f), 0, UiKit.dp(this, 10f))
        root.addView(subtitle)

        val legend = LinearLayout(this)
        legend.orientation = LinearLayout.HORIZONTAL
        legend.addView(UiKit.label(this, "■ 错字 / 用字", 12f, TYPO_COLOR))
        legend.addView(UiKit.spacer(this, 12f))
        legend.addView(UiKit.label(this, "■ 逻辑 / 矛盾", 12f, LOGIC_COLOR))
        root.addView(legend)
        val legendHint = UiKit.label(this, "红色标记错字、用字或标点问题；紫色标记前后矛盾、事实或因果逻辑问题。原文中的对应位置会直接标色。", 12f, UiKit.SUB)
        legendHint.setPadding(0, UiKit.dp(this, 4f), 0, UiKit.dp(this, 10f))
        root.addView(legendHint)

        val btns = LinearLayout(this)
        btns.orientation = LinearLayout.HORIZONTAL
        val recheck = UiKit.button(this, "重新查错", true) { startCheck() }
        recheckBtn = recheck
        btns.addView(recheck)
        btns.addView(UiKit.spacer(this, 8f))
        btns.addView(UiKit.button(this, "返回", false) { finish() })
        root.addView(btns)

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        progress.isIndeterminate = true
        progress.visibility = View.GONE
        val lpProgress = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(this, 6f))
        lpProgress.topMargin = UiKit.dp(this, 8f)
        root.addView(progress, lpProgress)

        statusView = UiKit.label(this, "", 12f, UiKit.SUB)
        statusView.setPadding(0, UiKit.dp(this, 4f), 0, 0)
        root.addView(statusView)

        val ctxCard = LinearLayout(this)
        ctxCard.orientation = LinearLayout.VERTICAL
        ctxCard.setPadding(UiKit.dp(this, 14f), UiKit.dp(this, 12f), UiKit.dp(this, 14f), UiKit.dp(this, 12f))
        ctxCard.background = UiKit.round(UiKit.CARD, 12f, UiKit.STROKE, 1f)
        contextView = UiKit.label(this, "", 15f, UiKit.INK)
        contextView.setTextIsSelectable(true)
        contextView.setLineSpacing(UiKit.dp(this, 5f).toFloat(), 1f)
        ctxCard.addView(contextView)
        val lpCard = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpCard.topMargin = UiKit.dp(this, 10f)
        root.addView(ctxCard, lpCard)

        resultTitle = UiKit.label(this, "", 15f, UiKit.ACCENT)
        resultTitle.setTypeface(null, Typeface.BOLD)
        resultTitle.setPadding(0, UiKit.dp(this, 16f), 0, UiKit.dp(this, 6f))
        root.addView(resultTitle)

        issuesBox = LinearLayout(this)
        issuesBox.orientation = LinearLayout.VERTICAL
        root.addView(issuesBox)

        val foot = UiKit.label(this, "查错只标记问题与给出建议，不会自动改写正文。", 12f, UiKit.SUB)
        foot.setPadding(0, UiKit.dp(this, 8f), 0, UiKit.dp(this, 20f))
        root.addView(foot)
        return scroll
    }

    private fun refreshUi() {
        val time = if (data.savedAt > 0) SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(data.savedAt)) else ""
        subtitle.text = "来源：" + data.source.ifBlank { "未知" } + " · " + data.text.length + " 字" +
            (if (time.isNotEmpty()) " · " + time else "")

        if (data.text.isBlank()) {
            contextView.setTextColor(UiKit.SUB)
            contextView.text = "还没有获取到上文。\n先在阅读页点一次悬浮球取材；如果设置里选了「只要文件」或「只要剪贴板」，点上方「重新查错」时会自动读取。"
        } else {
            contextView.setTextColor(UiKit.INK)
            contextView.text = decorateContext(data.text, data.issues)
        }

        val issues = data.issues
        val typos = issues.count { it.type != "logic" }
        val logics = issues.size - typos
        resultTitle.text = if (data.checkedAt > 0) {
            "查错结果（" + issues.size + " 处：错字 " + typos + " · 逻辑 " + logics + "）"
        } else {
            "查错结果（尚未查错）"
        }

        issuesBox.removeAllViews()
        if (data.checkedAt > 0) {
            if (issues.isEmpty()) {
                val ok = UiKit.label(this, "未发现错字或逻辑错误。", 14f, UiKit.ACCENT)
                ok.setPadding(0, 0, 0, UiKit.dp(this, 8f))
                issuesBox.addView(ok)
            } else {
                for (issue in issues) issuesBox.addView(issueCard(issue))
            }
        } else if (data.text.isNotBlank()) {
            val hint = UiKit.label(
                this,
                "还没有查错结果。点上方「重新查错」，或回首页点「查错（错字 / 逻辑）」会自动跳到这里并开始查错。",
                13f,
                UiKit.SUB,
            )
            issuesBox.addView(hint)
        }
        statusView.text = if (checking) "正在查错，请稍候…" else ""
    }

    private fun decorateContext(text: String, issues: List<ProofIssue>): CharSequence {
        val sb = SpannableStringBuilder(text)
        for (issue in issues) {
            val q = issue.quote
            if (q.isEmpty()) continue
            val start = text.indexOf(q)
            if (start < 0) continue
            val end = start + q.length
            val color = if (issue.type == "logic") LOGIC_COLOR else TYPO_COLOR
            val bg = if (issue.type == "logic") LOGIC_BG else TYPO_BG
            sb.setSpan(BackgroundColorSpan(bg), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(ForegroundColorSpan(color), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(UnderlineSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sb
    }

    private fun issueCard(issue: ProofIssue): View {
        val isLogic = issue.type == "logic"
        val color = if (isLogic) LOGIC_COLOR else TYPO_COLOR
        val label = if (isLogic) "逻辑 / 矛盾" else "错字 / 用字"
        val sb = SpannableStringBuilder()
        val badge = "● " + label
        sb.append(badge)
        sb.setSpan(ForegroundColorSpan(color), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(StyleSpan(Typeface.BOLD), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.append("  「").append(issue.quote).append("」\n")
        if (issue.suggest.isNotBlank()) sb.append("建议：").append(issue.suggest).append("\n")
        if (issue.reason.isNotBlank()) sb.append("原因：").append(issue.reason).append("\n")
        val tv = UiKit.label(this, sb, 14f, UiKit.INK)
        tv.setLineSpacing(UiKit.dp(this, 3f).toFloat(), 1f)
        tv.setPadding(UiKit.dp(this, 12f), UiKit.dp(this, 10f), UiKit.dp(this, 12f), UiKit.dp(this, 10f))
        tv.background = UiKit.round(UiKit.CARD, 10f, UiKit.STROKE, 1f)
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.bottomMargin = UiKit.dp(this, 8f)
        tv.layoutParams = lp
        return tv
    }

    private fun startCheck() {
        if (checking) return
        checking = true
        progress.visibility = View.VISIBLE
        recheckBtn?.let { it.isEnabled = false; it.alpha = 0.5f }
        refreshUi()
        scope.launch {
            val ctx = this@ContextReviewActivity
            val cfg = MwConfigStore.load(ctx)
            val log = MwLog(ctx, cfg)
            data = loadSnapshot(ctx)
            val outcome = withContext(Dispatchers.IO) { Proofreader.check(ctx, cfg, log) }
            checking = false
            progress.visibility = View.GONE
            recheckBtn?.let { it.isEnabled = true; it.alpha = 1f }
            if (outcome.ok) {
                data = LastContext.load(ctx)
                refreshUi()
                val msg = if (outcome.issues.isEmpty()) "未发现错字或逻辑错误" else "发现 " + outcome.issues.size + " 处问题"
                Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
            } else {
                refreshUi()
                statusView.text = outcome.errorText
                Toast.makeText(ctx, outcome.errorText, Toast.LENGTH_LONG).show()
            }
        }
    }
}
