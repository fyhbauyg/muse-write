package com.congge.musewrite.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.congge.musewrite.R
import com.congge.musewrite.contract.Contract
import com.congge.musewrite.core.Generator
import com.congge.musewrite.core.MwConfig
import com.congge.musewrite.core.MwConfigStore
import com.congge.musewrite.core.MwErrors
import com.congge.musewrite.core.MwLog
import com.congge.musewrite.ui.MainActivity
import com.congge.musewrite.ui.SettingsActivity
import com.congge.musewrite.ui.UiKit
import com.congge.musewrite.ui.ContextReviewActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * 悬浮球 + 三候选卡片浮窗（CONTRACT §4.2 / §5）。
 * - 悬浮球：TYPE_APPLICATION_OVERLAY，可拖动，贴边半透明隐藏，点按/长按按配置分派。
 * - 候选卡片：三张等宽卡片，点按回填、长按只复制；右上「换一批」。
 * - 前台服务保活，通知栏常驻按钮（续写 / 换风格 / 收起球）。
 */
class FloatBallService : Service() {

    companion object {
        const val ACTION_START = "com.congge.musewrite.action.START"
        const val ACTION_STOP = "com.congge.musewrite.action.STOP"
        const val ACTION_GENERATE = "com.congge.musewrite.action.GENERATE"
        const val ACTION_STYLE_NEXT = "com.congge.musewrite.action.STYLE_NEXT"
        const val ACTION_TOGGLE_BALL = "com.congge.musewrite.action.TOGGLE_BALL"
    const val ACTION_SHOW_PANEL = "com.congge.musewrite.action.SHOW_PANEL"
    const val ACTION_OPEN_SETTINGS = "com.congge.musewrite.action.OPEN_SETTINGS"
    const val ACTION_CLIPBOARD_RESULT = "com.congge.musewrite.action.CLIPBOARD_RESULT"

        private const val CHANNEL_ID = "musewrite_live_v2"
        private const val NOTIF_ID = 1001

        @Volatile
        var running: Boolean = false
            private set

        fun start(ctx: Context) {
            val i = Intent(ctx, FloatBallService::class.java).setAction(ACTION_START)
            runCatching { ctx.startForegroundService(i) }
        }

        fun stop(ctx: Context) {
            val i = Intent(ctx, FloatBallService::class.java).setAction(ACTION_STOP)
            runCatching { ctx.startService(i) }
        }

        fun send(ctx: Context, action: String) {
            val i = Intent(ctx, FloatBallService::class.java).setAction(action)
            runCatching { ctx.startService(i) }
        }
    }

    private lateinit var wm: WindowManager
    private var cfg: MwConfig = MwConfig.default()
    private lateinit var log: MwLog
    private lateinit var generator: Generator
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())

    private var ball: View? = null
    private var ballLp: WindowManager.LayoutParams? = null
    private var panel: View? = null
    private var panelLp: WindowManager.LayoutParams? = null
    private var candidates: List<Contract.Candidate> = emptyList()
    private var currentStyle: String = "default"
    private var generateJob: Job? = null
    /** 本轮上文取自哪里（输入框/剪贴板/文件），用来在候选面板上显示。 */
    @Volatile private var lastSourceLabel = ""

    // ---- 灵动岛胶囊 + 通知栏快捷操作（入口可在设置里多选） ----
    private var island: View? = null
    private var islandLp: WindowManager.LayoutParams? = null
    private var islandText: android.widget.TextView? = null
    private var lastResult: Contract.GenerateResult.Ok? = null
    // Android 10+ 剪贴板读取中转：透明 Activity 读到的文字 + 时间
    @Volatile private var gatedClip: String = ""
    @Volatile private var gatedClipAt: Long = 0L
    @Volatile private var clipboardGateTriedAt: Long = 0L
    // 系统实时活动通知状态（Android 16 Live Updates）
    private var liveTitle: String = "灵感续 · 待命"
    private var liveText: String = "点按通知打开；悬浮球/灵动岛可生成三条候选"
    private var liveShort: String = "灵感续"
    private var liveProgress: Int = 100
    private var liveIndeterminate: Boolean = false

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        reloadConfig()
        startForegroundWithNotification()
        running = true
        if (!canOverlay()) {
            toast("缺少悬浮窗权限：去「设置」里允许显示在其他应用上层")
            return
        }
        if (cfg.floatBallEnabled) showBall()
        syncIsland()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        reloadConfig()
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_GENERATE -> startGenerate("")
            ACTION_STYLE_NEXT -> cycleStyle()
            ACTION_TOGGLE_BALL -> toggleBall()
            ACTION_SHOW_PANEL -> togglePanelFromNotice()
            ACTION_OPEN_SETTINGS -> openSettings()
            ACTION_CLIPBOARD_RESULT -> {
                gatedClip = intent.getStringExtra("clip") ?: ""
                gatedClipAt = System.currentTimeMillis()
                log.i("ui", "剪贴板中转返回 len=" + gatedClip.length)
                startGenerate(intent.getStringExtra("prompt") ?: "")
            }
            else -> {
                if (canOverlay()) {
                    if (cfg.floatBallEnabled) { if (ball == null) showBall() } else removeBall()
                }
            }
        }
        if (canOverlay()) syncIsland()
        refreshNotification()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        running = false
        generateJob?.cancel()
        scope.cancel()
        removePanel()
        removeBall()
        removeIsland()
        runCatching { stopForeground(true) }
        super.onDestroy()
    }

    // ---------- 配置 ----------

    private fun reloadConfig() {
        cfg = MwConfigStore.load(this)
        log = MwLog(this, cfg)
        generator = Generator(this, cfg, log)
        // 始终跟随设置里的「文风」：以前只在 currentStyle 无效时才取 cfg.stylePreset，
        // 而初始值 default 永远有效，导致设置成「对话」这里还一直显示「默认」。
        val styles = generator.styles()
        val want = cfg.stylePreset
        currentStyle = when {
            styles.contains(want) -> want
            styles.contains(currentStyle) -> currentStyle
            else -> styles.firstOrNull() ?: "default"
        }
    }

    /** 面板上切文风后写回配置，和设置页共用同一个 style_preset，双向同步。 */
    private fun persistStyle() {
        cfg.put("style_preset", currentStyle)
        runCatching { com.congge.musewrite.core.MwConfigStore.save(this, cfg) }
    }

    // ---------- 通知 ----------

    private fun startForegroundWithNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT,
            )
            ch.description = getString(R.string.notif_channel_desc)
            nm.createNotificationChannel(ch)
        }
        runCatching { startForeground(NOTIF_ID, buildNotification()) }
            .onFailure { startForeground(NOTIF_ID, simpleNotification()) }
    }

    private fun pending(action: String): PendingIntent {
        val i = Intent(this, FloatBallService::class.java).setAction(action)
        return PendingIntent.getService(
            this, action.hashCode(), i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    @android.annotation.TargetApi(36)
    private fun applyLiveStyle(b: Notification.Builder) {
        // 照 DSH Go LiveActivity.kt：
        // 1) Android 16 QPR1+ 用 Bundle 布尔 extra "android.requestPromotedOngoing"（不是反射方法调用）
        // 2) 进行中的实时活动用 ProgressStyle + 单个 Segment 颜色轨道 + indeterminate；空闲/结束用 BigTextStyle + shortCriticalText
        // 3) HyperOS 额外套 miui.focus.param 模板（XiaomiFocus，需系统 canShowFocus 放行）
        val color = android.graphics.Color.parseColor("#2F6F5B")
        val extras = Bundle().apply { putBoolean("android.requestPromotedOngoing", true) }
        b.addExtras(extras)
        if (liveIndeterminate) {
            val seg = Notification.ProgressStyle.Segment(1).setColor(color)
            runCatching {
                b.setStyle(Notification.ProgressStyle()
                    .setProgressSegments(listOf(seg))
                    .setProgressIndeterminate(true))
            }.onFailure { log.w("ui", "ProgressStyle failed " + (it.message ?: "")) }
            b.setCategory(Notification.CATEGORY_PROGRESS)
            // 兜底：个别 ROM 不认识 Segment 重载时仍保留经典不确定进度
            runCatching { b.setProgress(0, 0, true) }
        } else {
            runCatching { b.setStyle(Notification.BigTextStyle().bigText("$liveText　$liveShort")) }
            b.setCategory(Notification.CATEGORY_STATUS)
        }
        runCatching { b.setShortCriticalText(liveShort) }
        val icon = Icon.createWithResource(this, R.drawable.ic_stat_notify)
        val xiaomi = com.congge.musewrite.service.XiaomiFocus.allowed(this)
        if (xiaomi) runCatching { com.congge.musewrite.service.XiaomiFocus.apply(this, b, liveTitle, liveText, liveShort, icon) }
        val canPost = runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.javaClass.getMethod("canPostPromotedNotifications").invoke(nm)
        }.getOrNull()
        log.i("ui", "live-activity extras=1 indeterminate=" + liveIndeterminate + " xiaomiFocus=" + xiaomi + " canPostPromoted=" + canPost)
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val icon = Icon.createWithResource(this, R.drawable.ic_stat_notify)
        val b = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_notify)
            .setContentTitle(liveTitle)
            .setContentText(liveText)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
        val wantIsland = uiPrefs().getBoolean("ui_island_enabled", true)
        if (wantIsland) {
            if (android.os.Build.VERSION.SDK_INT >= 36) {
                runCatching { applyLiveStyle(b) }.onFailure { log.w("ui", "live style failed " + (it.message ?: "")) }
            } else {
                if (liveIndeterminate) b.setProgress(0, 0, true)
                // 低版本 HyperOS 焦点通知同样可用
                runCatching { com.congge.musewrite.service.XiaomiFocus.apply(this, b, liveTitle, liveText, liveShort, icon) }
            }
        }
        if (cfg.notificationEnabled) {
            val up = uiPrefs()
            if (up.getBoolean("notif_action_generate", true))
                b.addAction(Notification.Action.Builder(icon, "生成三条", pending(ACTION_GENERATE)).build())
            if (up.getBoolean("notif_action_style", true))
                b.addAction(Notification.Action.Builder(icon, "换文风", pending(ACTION_STYLE_NEXT)).build())
            if (up.getBoolean("notif_action_panel", true))
                b.addAction(Notification.Action.Builder(icon, "候选面板", pending(ACTION_SHOW_PANEL)).build())
            if (up.getBoolean("notif_action_toggle", true))
                b.addAction(Notification.Action.Builder(icon, "悬浮球", pending(ACTION_TOGGLE_BALL)).build())
            if (up.getBoolean("notif_action_settings", true))
                b.addAction(Notification.Action.Builder(icon, "设置", pending(ACTION_OPEN_SETTINGS)).build())
        }
        return b.build()
    }

    /** 设置保存后刷新常驻通知（按钮增减/实时活动状态立即生效）。 */
    private fun refreshNotification() {
        if (!running) return
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildNotification())
        }
    }

    /** 通知栏「候选面板」按钮：有上批结果就重新展示；再点一次收起。 */
    private fun togglePanelFromNotice() {
        if (panel != null) { removePanel(); return }
        val last = lastResult
        if (last != null) showResult(last) else showIdlePanel()
    }

    private fun uiPrefs() = getSharedPreferences("musewrite_ui", MODE_PRIVATE)

    private fun islandIdleText(): String = "● 灵感续 · " + generator.styleShortLabel(currentStyle)

    private fun setIslandState(text: String) {
        runCatching { islandText?.text = text }
        // 同步成系统实时活动通知的标题/进度：生成中=不确定进度，完成=100%，出错=0%
        if (text.contains("续写中") || text.contains("读取剪贴板")) {
            liveIndeterminate = true; liveProgress = 0; liveShort = "续写中"
            liveTitle = if (text.contains("读取")) "灵感续 · 读取剪贴板" else "灵感续 · 正在续写"
            liveText = "正在生成三条候选，可点「候选面板」或等待完成"
        } else if (text.contains("已出")) {
            liveIndeterminate = false; liveProgress = 100; liveShort = "已出候选"
            liveTitle = "灵感续 · 已出候选"
            liveText = text.replace("● 灵感续 · ", "") + "，点开查看/回填；下拉可用快捷按钮"
        } else if (text.contains("出错")) {
            liveIndeterminate = false; liveProgress = 0; liveShort = "出错了"
            liveTitle = "灵感续 · 出错了"
            liveText = "这次没拿到候选，点开面板看原因或再试一次"
        } else {
            liveIndeterminate = false; liveProgress = 100; liveShort = "灵感续"
            liveTitle = text.replace("● ", "")
            liveText = "点按通知可打开；悬浮球/灵动岛可生成三条候选"
        }
        refreshNotification()
    }

    private fun removeIsland() {
        island?.let { runCatching { wm.removeView(it) } }
        island = null
        islandLp = null
        islandText = null
    }

    /** 低版本（无 Android 16 Live Updates）退回顶部胶囊浮窗；Android 16+ 用系统实时活动通知，不画它。 */
    private fun showIsland() {
        if (island != null || !canOverlay()) return
        val pill = android.widget.TextView(this)
        pill.text = islandIdleText()
        pill.textSize = 13f
        pill.setTextColor(android.graphics.Color.parseColor("#B7F4D8"))
        pill.gravity = Gravity.CENTER
        pill.isSingleLine = true
        val ph = UiKit.dp(this, 14f)
        val pv = UiKit.dp(this, 6f)
        pill.setPadding(ph, pv, ph, pv)
        pill.background = UiKit.round(
            android.graphics.Color.parseColor("#E61A2823"), 22f,
            android.graphics.Color.parseColor("#2F6F5B"), 1f,
        )
        pill.setOnClickListener { startGenerate("") }
        pill.setOnLongClickListener { openSettings(); true }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        )
        lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        lp.y = UiKit.dp(this, 8f)
        runCatching { wm.addView(pill, lp) }.onSuccess {
            island = pill; islandLp = lp; islandText = pill
            log.i("ui", "island overlay shown (API<36)")
        }.onFailure { log.w("ui", "island add failed " + (it.message ?: "")) }
    }

    private fun canPromoteOngoing(): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 36) return false
        return runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.javaClass.getMethod("canPostPromotedNotifications").invoke(nm) as? Boolean ?: false
        }.getOrDefault(false)
    }

    private fun syncIsland() {
        val want = uiPrefs().getBoolean("ui_island_enabled", true)
        // 只有系统真的允许 promoted ongoing（canPostPromoted=true）才交给系统实时活动；
        // 否则（API<36 或 OEM 未开放给本应用）自动退回顶部胶囊，保证开了「灵动岛」就一定能看到。
        if (want && !canPromoteOngoing()) {
            if (island == null) showIsland()
        } else {
            removeIsland()
        }
        if (!want) setIslandState("● 灵感续 · " + generator.styleShortLabel(currentStyle))
    }

    private fun simpleNotification(): Notification =
        Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_notify)
            .setContentTitle(getString(R.string.notif_title))
            .setOngoing(true)
            .build()

    // ---------- 悬浮球 ----------

    private fun canOverlay(): Boolean = Settings.canDrawOverlays(this)

    private fun showBall() {
        if (ball != null) return
        val size = UiKit.dp(this, 54f)
        val v = TextView(this)
        v.text = "续"
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        v.setTextColor(Color.WHITE)
        v.gravity = Gravity.CENTER
        v.background = UiKit.round(UiKit.ACCENT, 27f, Color.parseColor("#40FFFFFF"), 1f)
        v.elevation = UiKit.dp(this, 8f).toFloat()
        val lp = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        )
        lp.gravity = Gravity.TOP or Gravity.START
        val dm = resources.displayMetrics
        lp.x = dm.widthPixels - size - UiKit.dp(this, 10f)
        // 放在屏幕上部 1/3：输入法弹出时（IME 窗口层级高于悬浮窗）球不会被键盘盖住
        lp.y = dm.heightPixels / 3
        attachBallTouch(v, lp, size)
        val added = runCatching { wm.addView(v, lp) }.isSuccess
        if (!added) {
            toast("悬浮球添加失败：检查悬浮窗权限")
            return
        }
        ball = v
        ballLp = lp
    }

    private fun removeBall() {
        ball?.let { runCatching { wm.removeView(it) } }
        ball = null
        ballLp = null
    }

    private fun toggleBall() {
        if (ball == null) showBall() else removeBall()
    }

    private fun attachBallTouch(v: View, lp: WindowManager.LayoutParams, size: Int) {
        val slop = UiKit.dp(this, 6f).toFloat()
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        var longFired = false
        val longPress = Runnable {
            if (!dragging) {
                longFired = true
                onLongPress()
            }
        }
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    startX = lp.x
                    startY = lp.y
                    dragging = false
                    longFired = false
                    v.alpha = 1f
                    handler.postDelayed(longPress, 460L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) {
                        dragging = true
                        handler.removeCallbacks(longPress)
                    }
                    if (dragging) {
                        val dm = resources.displayMetrics
                        lp.x = (startX + dx).toInt().coerceIn(-size / 2, dm.widthPixels - size / 2)
                        lp.y = (startY + dy).toInt().coerceIn(0, dm.heightPixels - size)
                        runCatching { wm.updateViewLayout(v, lp) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(longPress)
                    if (dragging) {
                        settleEdge(v, lp, size)
                    } else if (!longFired) {
                        onTap()
                    }
                    true
                }
                else -> {
                    handler.removeCallbacks(longPress)
                    false
                }
            }
        }
    }

    /** 贴边：停到最近的屏幕边缘，半透明隐藏；再触摸就恢复不透明。 */
    private fun settleEdge(v: View, lp: WindowManager.LayoutParams, size: Int) {
        val dm = resources.displayMetrics
        val margin = UiKit.dp(this, 8f)
        lp.x = if (lp.x + size / 2 < dm.widthPixels / 2) -size / 4 else dm.widthPixels - size + size / 4 - margin
        lp.x = lp.x.coerceIn(-size / 2, dm.widthPixels - size / 2)
        runCatching { wm.updateViewLayout(v, lp) }
        v.alpha = 0.6f
    }

    private fun onTap() {
        when (cfg.tapAction) {
            "panel" -> showIdlePanel()
            else -> startGenerate("")
        }
    }

    private fun onLongPress() {
        when (cfg.longPressAction) {
            "style_picker" -> cycleStyle()
            else -> showPromptPanel()
        }
    }

    private fun cycleStyle() {
        val styles = generator.styles()
        if (styles.isEmpty()) return
        val idx = styles.indexOf(currentStyle).let { if (it < 0) 0 else it }
        currentStyle = styles[(idx + 1) % styles.size]
        persistStyle()
        if (lastResult == null) setIslandState(islandIdleText())
        toast("风格：" + generator.styleShortLabel(currentStyle))
    }

    // ---------- 面板 ----------

    private fun removePanel() {
        panel?.let { runCatching { wm.removeView(it) } }
        panel = null
        panelLp = null
    }

    private fun showPanel(content: View, focusable: Boolean) {
        removePanel()
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            if (focusable) {
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
            } else {
                // 结果/加载面板不能抢输入焦点，也不能把目标 App 的输入法顶掉，否则微信等自绘输入框在点候选后无法粘贴。
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
            },
            PixelFormat.TRANSLUCENT,
        )
        // 面板默认放在屏幕上方（不再贴底）：不挡底部输入框与弹出的键盘；按住标题行「≡」可上下拖动，位置会记住
        lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        val prefs = getSharedPreferences("musewrite_ui", MODE_PRIVATE)
        val maxTop = (resources.displayMetrics.heightPixels * 0.55f).toInt().coerceAtLeast(0)
        val wantY = if (prefs.contains("panel_y")) prefs.getInt("panel_y", UiKit.dp(this, 64f)) else UiKit.dp(this, 64f)
        lp.y = wantY.coerceIn(0, maxTop)
        lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING or WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED
        runCatching { wm.addView(content, lp) }
        panel = content
        panelLp = lp
    }

    private fun panelRoot(): LinearLayout {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        val pad = UiKit.dp(this, 12f)
        root.setPadding(pad, pad, pad, pad)
        root.background = UiKit.round(UiKit.PANEL_BG, 16f, UiKit.STROKE, 1f)
        root.elevation = UiKit.dp(this, 12f).toFloat()
        return root
    }

    private fun header(title: String, root: LinearLayout, suffix: String = "") {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        // 标题 + 附加信息（用时/上文来源）合成同一行；左侧 ≡ 也是拖动把手
        val handle = UiKit.label(this, "≡", 15f, UiKit.SUB)
        handle.setPadding(0, 0, UiKit.dp(this, 6f), 0)
        row.addView(handle)
        val t = UiKit.label(this, title, 13f, UiKit.INK)
        if (suffix.isNotBlank()) {
            row.addView(t, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            val sfx = UiKit.label(this, suffix, 11f, UiKit.SUB)
            sfx.isSingleLine = true
            sfx.ellipsize = android.text.TextUtils.TruncateAt.END
            row.addView(sfx, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        } else {
            row.addView(t, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        val style = UiKit.label(this, generator.styleShortLabel(currentStyle), 12f, UiKit.ACCENT)
        style.setPadding(UiKit.dp(this, 8f), UiKit.dp(this, 3f), UiKit.dp(this, 8f), UiKit.dp(this, 3f))
        style.background = UiKit.round(UiKit.CARD, 10f, UiKit.STROKE, 1f)
        style.setOnClickListener { cycleStyle() }
        row.addView(style)
        // 按住标题行上下拖动，松手记住位置（避免只能固定挡某一处）
        row.setOnTouchListener(object : View.OnTouchListener {
            var downRaw = 0f
            var startY = 0
            var moved = false
            val slop = android.view.ViewConfiguration.get(this@FloatBallService).scaledTouchSlop
            override fun onTouch(v: View, e: android.view.MotionEvent): Boolean {
                val lp = panelLp ?: return false
                val content = panel ?: return false
                when (e.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        downRaw = e.rawY; startY = lp.y; moved = false; return true
                    }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        val dy = e.rawY - downRaw
                        if (!moved && kotlin.math.abs(dy) > slop) moved = true
                        if (moved) {
                            val maxTop = (resources.displayMetrics.heightPixels * 0.72f).toInt()
                            lp.y = (startY + dy.toInt()).coerceIn(0, maxTop)
                            runCatching { wm.updateViewLayout(content, lp) }
                        }
                        return true
                    }
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                        if (moved) {
                            getSharedPreferences("musewrite_ui", MODE_PRIVATE).edit().putInt("panel_y", lp.y).apply()
                        }
                        return true
                    }
                }
                return false
            }
        })
        root.addView(row)
    }

    private fun showIdlePanel() {
        val root = panelRoot()
        header("灵感续 · 待触发", root)
        val hint = UiKit.label(this, "点按悬浮球即可生成三条候选；长按换自定义提示。", 13f, UiKit.SUB)
        hint.setPadding(0, UiKit.dp(this, 10f), 0, UiKit.dp(this, 4f))
        root.addView(hint)
        val actions = LinearLayout(this)
        actions.orientation = LinearLayout.HORIZONTAL
        actions.addView(UiKit.button(this, "生成", true) { startGenerate("") })
        actions.addView(UiKit.spacer(this, 8f))
        actions.addView(UiKit.button(this, "设置", false) { openSettings() })
        actions.addView(UiKit.spacer(this, 8f))
        actions.addView(UiKit.button(this, "关闭", false) { removePanel() })
        root.addView(actions)
        showPanel(root, focusable = false)
    }

    private fun showLoading(prompt: String) {
        setIslandState("◌ 灵感续 · 续写中…")
        val root = panelRoot()
        header("灵感续 · 生成中", root)
        val hint = UiKit.label(this, if (prompt.isBlank()) "正在让模型写三条候选…" else "正在按「" + prompt + "」写三条候选…", 13f, UiKit.SUB)
        hint.setPadding(0, UiKit.dp(this, 10f), 0, UiKit.dp(this, 6f))
        root.addView(hint)
        root.addView(UiKit.button(this, "取消", false) {
            generateJob?.cancel()
            removePanel()
        })
        showPanel(root, focusable = false)
    }

    private fun showResult(result: Contract.GenerateResult.Ok) {
        lastResult = result
        setIslandState("● 灵感续 · 已出 " + result.candidates.size + " 条")
        val root = panelRoot()
        // 标题、用时、上文来源全部合成一行（原来标题一行 + req/ms/提示 又一行）
        val srcTag = if (lastSourceLabel.isEmpty()) "" else " · 上文：" + lastSourceLabel
        val secs = String.format(java.util.Locale.US, "%.1f", result.elapsedMs / 1000.0)
        header("灵感续 · 3 条候选", root, " · " + secs + " 秒" + srcTag)

        val list = LinearLayout(this)
        list.orientation = LinearLayout.VERTICAL
        list.setPadding(0, UiKit.dp(this, 8f), 0, 0)
        result.candidates.forEachIndexed { index, c -> list.addView(card(index, c)) }
        val scroll = ScrollView(this)
        scroll.addView(list)
        root.addView(scroll)

        val actions = LinearLayout(this)
        actions.orientation = LinearLayout.HORIZONTAL
        actions.setPadding(0, UiKit.dp(this, 8f), 0, 0)
        actions.addView(UiKit.button(this, "换一批", false) { startGenerate("") })
        actions.addView(UiKit.spacer(this, 8f))
        actions.addView(UiKit.button(this, "关闭", false) { removePanel() })
        root.addView(actions)
        showPanel(root, focusable = false)
    }

    private fun card(index: Int, c: Contract.Candidate): View {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.VERTICAL
        row.background = UiKit.round(UiKit.CARD, 12f, UiKit.STROKE, 1f)
        val pad = UiKit.dp(this, 12f)
        row.setPadding(pad, pad, pad, pad)
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.topMargin = UiKit.dp(this, 6f)
        row.layoutParams = lp
        row.addView(UiKit.label(this, "候选 " + (index + 1), 11f, UiKit.ACCENT_DIM))
        val body = UiKit.label(this, c.text, 15f, UiKit.INK)
        body.setLineSpacing(UiKit.dp(this, 3f).toFloat(), 1f)
        body.setPadding(0, UiKit.dp(this, 4f), 0, 0)
        row.addView(body)
        row.isClickable = true
        row.setOnClickListener { insert(c) }
        row.setOnLongClickListener {
            copyOnly(c.text)
            true
        }
        return row
    }

    private fun showFail(f: Contract.GenerateResult.Fail) {
        setIslandState("● 灵感续 · 出错了")
        val root = panelRoot()
        header("灵感续 · 没拿到 3 条", root)
        val code = UiKit.label(this, f.code, 12f, UiKit.WARN)
        code.setPadding(0, UiKit.dp(this, 8f), 0, 0)
        root.addView(code)
        val zh = UiKit.label(this, f.messageZh, 14f, UiKit.INK)
        zh.setPadding(0, UiKit.dp(this, 4f), 0, 0)
        root.addView(zh)
        if (f.nextZh.isNotBlank()) {
            val next = UiKit.label(this, f.nextZh, 12f, UiKit.SUB)
            next.setPadding(0, UiKit.dp(this, 2f), 0, 0)
            root.addView(next)
        }
        if (f.partial.isNotEmpty()) {
            val list = LinearLayout(this)
            list.orientation = LinearLayout.VERTICAL
            list.setPadding(0, UiKit.dp(this, 8f), 0, 0)
            f.partial.forEachIndexed { i, c -> list.addView(card(i, c)) }
            root.addView(list)
        }
        val actions = LinearLayout(this)
        actions.orientation = LinearLayout.HORIZONTAL
        actions.setPadding(0, UiKit.dp(this, 8f), 0, 0)
        actions.addView(UiKit.button(this, "再试一次", true) { startGenerate("") })
        actions.addView(UiKit.spacer(this, 8f))
        if (f.code == "MW-E140") {
            actions.addView(UiKit.button(this, "去开启无障碍", false) { openAccessibilitySettings() })
            actions.addView(UiKit.spacer(this, 8f))
        }
        actions.addView(UiKit.button(this, "关闭", false) { removePanel() })
        root.addView(actions)
        showPanel(root, focusable = false)
    }

    private fun showError(code: String) {
        val pair = MwErrors.render(code)
        showFail(Contract.GenerateResult.Fail(code, pair.first, pair.second, emptyList()))
    }

    private fun showPromptPanel() {
        val root = panelRoot()
        header("灵感续 · 这次想写什么", root)
        val input = EditText(this)
        input.hint = "一句话提示（可留空，最长 120 字）"
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        input.setTextColor(UiKit.INK)
        input.setHintTextColor(UiKit.SUB)
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        input.maxLines = 3
        input.background = UiKit.round(UiKit.CARD, 10f, UiKit.STROKE, 1f)
        val ip = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        ip.topMargin = UiKit.dp(this, 8f)
        input.layoutParams = ip
        input.setPadding(UiKit.dp(this, 10f), UiKit.dp(this, 8f), UiKit.dp(this, 10f), UiKit.dp(this, 8f))
        root.addView(input)

        val chips = LinearLayout(this)
        chips.orientation = LinearLayout.HORIZONTAL
        chips.setPadding(0, UiKit.dp(this, 8f), 0, 0)
        generator.styles().forEach { s ->
            val chip = UiKit.chip(this, generator.styleShortLabel(s), s == currentStyle) {
                currentStyle = s
                persistStyle()
                showPromptPanel()
            }
            val clp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            clp.rightMargin = UiKit.dp(this, 6f)
            chips.addView(chip, clp)
        }
        root.addView(chips)

        // 人称与心理也放到面板里，取一段直接点上，不用回设置页
        val personRow = LinearLayout(this)
        personRow.orientation = LinearLayout.HORIZONTAL
        personRow.setPadding(0, UiKit.dp(this, 6f), 0, 0)
        val curPerson = cfg.str("person_view").ifBlank { "auto" }
        listOf(
            "auto" to "自动", "third_objective" to "客观", "third_limited" to "限知",
            "third_omniscient" to "全知", "first" to "第一", "second" to "第二"
        ).forEach { (v, label) ->
            val chip = UiKit.chip(this, label, v == curPerson) {
                cfg.put("person_view", v)
                MwConfigStore.save(this, cfg)
                showPromptPanel()
            }
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.rightMargin = UiKit.dp(this, 6f)
            personRow.addView(chip, lp)
        }
        root.addView(personRow)

        val psychRow = LinearLayout(this)
        psychRow.orientation = LinearLayout.HORIZONTAL
        psychRow.setPadding(0, UiKit.dp(this, 6f), 0, 0)
        val curPsych = cfg.str("psych").ifBlank { "auto" }
        listOf("auto" to "心理自动", "none" to "不写心理", "light" to "少量", "free" to "自由")
            .forEach { (v, label) ->
                val chip = UiKit.chip(this, label, v == curPsych) {
                    cfg.put("psych", v)
                    MwConfigStore.save(this, cfg)
                    showPromptPanel()
                }
                val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                lp.rightMargin = UiKit.dp(this, 6f)
                psychRow.addView(chip, lp)
            }
        root.addView(psychRow)

        val actions = LinearLayout(this)
        actions.orientation = LinearLayout.HORIZONTAL
        actions.setPadding(0, UiKit.dp(this, 10f), 0, 0)
        actions.addView(UiKit.button(this, "生成", true) {
            val p = input.text?.toString()?.trim()?.take(120) ?: ""
            startGenerate(p)
        })
        actions.addView(UiKit.spacer(this, 8f))
        actions.addView(UiKit.button(this, "查错", false) {
            removePanel()
            runCatching {
                startActivity(Intent(this@FloatBallService, ContextReviewActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra(ContextReviewActivity.EXTRA_AUTO_CHECK, true)
                })
            }.onFailure { toast("打不开查错界面：" + (it.message ?: "")) }
        })
        actions.addView(UiKit.spacer(this, 8f))
        actions.addView(UiKit.button(this, "取消", false) { removePanel() })
        root.addView(actions)
        showPanel(root, focusable = true)
        input.requestFocus()
    }

    // ---------- 生成与回填 ----------

    private fun startGenerate(prompt: String) {
        reloadConfig()
        if (!ReaderService.isConnected()) {
            showError("MW-E140")
            return
        }
        val reader = ReaderService.instance
        if (reader == null) {
            showError("MW-E140")
            return
        }
        log.i("ui", "触发续写 prompt=" + prompt + " contextChars=" + cfg.contextChars + " source=" + cfg.str("context_source"))
        generateJob?.cancel()
        generateJob = scope.launch {
            var context = ""
            var label = ""
            var lastCode = "MW-E141"
            val srcSel = cfg.str("context_source").ifBlank { "auto" }
            val rawOrder = if (srcSel == "auto") cfg.str("context_order") else srcSel
            val order = rawOrder.split(",").map { it.trim().lowercase() }.filter { it.isNotEmpty() }
                .ifEmpty { listOf("input", "screen", "clipboard", "file", "vision") }
            // 兼容旧枚举：accessibility = 输入框；input 也指向输入框
            for (token in order) {
                val src = if (token == "accessibility") "input" else token
                when (src) {
                    "input" -> {
                        val read = reader.readContext(cfg.contextChars)
                        if (read.ok && read.context.isNotEmpty()) { context = read.context; label = "输入框"; break }
                        lastCode = read.code
                        log.i("ui", "取材 input 失败 code=" + read.code)
                    }
                    "screen" -> {
                        val read = reader.readScreenContext(cfg.contextChars)
                        if (read.ok && read.context.isNotEmpty()) { context = read.context; label = "屏幕文字"; break }
                        lastCode = read.code
                        log.i("ui", "取材 screen 失败 code=" + read.code)
                    }
                    "clipboard" -> {
                        val now = System.currentTimeMillis()
                        val direct = runCatching {
                            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.primaryClip?.getItemAt(0)?.coerceToText(this@FloatBallService)?.toString().orEmpty()
                        }.getOrDefault("")
                        val clip = when {
                            direct.trim().isNotEmpty() -> direct
                            now - gatedClipAt < 8000L -> gatedClip
                            else -> ""
                        }
                        if (clip.trim().isNotEmpty()) {
                            context = com.congge.musewrite.core.ContextWindow.extract(clip, clip.length, cfg.contextChars)
                            label = "剪贴板"; break
                        }
                        lastCode = "MW-E141"
                        log.i("ui", "取材 clipboard 为空")
                    }
                    "file" -> {
                        val uriStr = com.congge.musewrite.core.MwConfigStore.prefs(this@FloatBallService).getString("context_file_uri", "").orEmpty()
                        if (uriStr.isNotBlank()) {
                            val fileText = withContext(Dispatchers.IO) {
                                runCatching { com.congge.musewrite.core.TextExtract.read(this@FloatBallService, android.net.Uri.parse(uriStr)) }.getOrNull().orEmpty()
                            }
                            if (fileText.trim().isNotEmpty()) {
                                context = com.congge.musewrite.core.ContextWindow.extract(fileText, fileText.length, cfg.contextChars)
                                label = "指定文件"; break
                            }
                        }
                        log.i("ui", "取材 file 为空")
                    }
                    "vision" -> {
                        if (!cfg.bool("vision_enabled")) { log.i("ui", "取材 vision 已关闭，跳过"); continue }
                        val text = captureVisionText(reader)
                        if (text.isNotBlank()) {
                            context = com.congge.musewrite.core.ContextWindow.extract(text, text.length, cfg.contextChars)
                            label = "图片识别"; break
                        }
                        lastCode = "MW-E141"
                        log.w("ui", "取材 vision 为空/失败")
                    }
                }
            }
            if (context.isEmpty() && (srcSel == "auto" || srcSel == "clipboard")) {
                // 已有旧版透明 Activity 剪贴板读取兜底：仅当自动链全部失败且最近没试过时使用
                val now = System.currentTimeMillis()
                if (now - clipboardGateTriedAt > 5000L) {
                    clipboardGateTriedAt = now
                    log.i("ui", "自动取材全部为空，拉起透明剪贴板读取中转")
                    runCatching {
                        startActivity(Intent(this@FloatBallService, com.congge.musewrite.ui.ClipboardActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                            .putExtra("prompt", prompt))
                    }.onFailure { log.w("ui", "clipboard gate launch failed " + (it.message ?: "")) }
                    setIslandState("◌ 灵感续 · 读取剪贴板…")
                    return@launch
                }
            }
            if (context.isEmpty()) {
                log.w("ui", "读上文失败 code=" + lastCode + " source=" + srcSel)
                if (srcSel == "vision" && !cfg.bool("vision_enabled")) {
                    showFail(Contract.GenerateResult.Fail("MW-E999", "图片识别通道未启用", "设置 → 图片识别 打开开关并填写 Vision API 主机、模型、密钥，或改用其他取材来源。"))
                } else if (lastCode == "MW-E141") {
                    showFail(Contract.GenerateResult.Fail("MW-E141",
                        "找不到可自动读取的文字（输入框、屏幕文字、剪贴板、文件、图片识别都没拿到）。",
                        "可直接选一种取材来源重试；或复制文字到剪贴板。微信等自绘输入框优先在设置里把「从哪儿取上文」改为屏幕文字/剪贴板/图片识别。"))
                } else {
                    showError(lastCode)
                }
                return@launch
            }
            lastSourceLabel = label
            log.i("ui", "上文已取到 len=" + context.length + " 来源=" + label)
            // 最近一次取到的上文留给「上下文与查错」界面查看
            runCatching { com.congge.musewrite.core.LastContext.save(this@FloatBallService, context, label) }
            val style = currentStyle
            val extra = cfg.str("system_extra")
            log.i("ui", "style=" + currentStyle + " extraLen=" + extra.length + " 准备发请求")
            runCatching { showLoading(prompt) }.onFailure { log.w("ui", "showLoading 失败 " + it) }
            var failure: Throwable? = null
            val result = withContext(Dispatchers.IO) {
                runCatching { generator.generate(context, style, prompt) }
                    .onFailure { failure = it }
                    .getOrNull()
            }
            if (result == null) {
                val detail = failure?.let { it.javaClass.simpleName + ": " + (it.message ?: "") } ?: "generator crashed"
                log.w("ui", "生成异常 " + detail)
                val pair = MwErrors.render("MW-E999", mapOf("detail" to detail))
                showFail(Contract.GenerateResult.Fail("MW-E999", pair.first, pair.second, emptyList()))
                return@launch
            }
            when (result) {
                is Contract.GenerateResult.Ok -> {
                    candidates = result.candidates
                    log.i("ui", "req_id=" + result.reqId + " ok n=" + result.candidates.size + " degraded=" + result.degraded)
                    showResult(result)
                }
                is Contract.GenerateResult.Fail -> {
                    log.e("ui", "gen failed code=" + result.code)
                    showFail(result)
                }
            }
        }
    }

    /** 隐藏自己的悬浮球/面板/灵动岛 → 无障碍截图 → 独立 Vision 通道 OCR → 恢复悬浮层。 */
    private suspend fun captureVisionText(reader: ReaderService): String {
        if (android.os.Build.VERSION.SDK_INT < 30) {
            log.w("vision", "Android 10 及以下不支持无障碍截图，跳过 vision")
            return ""
        }
        val ballWas = ball?.visibility
        val panelWas = panel?.visibility
        val islandWas = island?.visibility
        try {
            runCatching { ball?.visibility = View.INVISIBLE }
            runCatching { panel?.visibility = View.INVISIBLE }
            runCatching { island?.visibility = View.INVISIBLE }
            kotlinx.coroutines.delay(150L)
            val bmp = kotlinx.coroutines.suspendCancellableCoroutine<android.graphics.Bitmap?> { cont ->
                reader.captureScreen { shot -> if (cont.isActive) cont.resumeWith(Result.success(shot)) }
            }
            if (bmp == null) { log.w("vision", "截图失败，vision 跳过"); return "" }
            return try {
                withContext(Dispatchers.IO) {
                    if (looksBlankForOcr(bmp)) {
                        log.w("vision", "截图内容几乎全黑，疑似 FLAG_SECURE/黑屏窗口，vision 跳过")
                        return@withContext ""
                    }
                    runCatching { com.congge.musewrite.core.VisionClient(cfg, log).ocr(bmp) }
                        .onFailure { log.w("vision", "OCR 失败 " + it.message) }.getOrDefault("")
                }
            } finally { runCatching { bmp.recycle() } }
        } finally {
            runCatching { if (ballWas != null) ball?.visibility = ballWas }
            runCatching { if (panelWas != null) panel?.visibility = panelWas }
            runCatching { if (islandWas != null) island?.visibility = islandWas }
        }
    }

    /** 采样画面中央，整片纯黑时视为 FLAG_SECURE/黑屏：takeScreenshot 可能成功返回全黑图而不是走 onFailure。 */
    private fun looksBlankForOcr(bmp: android.graphics.Bitmap): Boolean {
        val w = bmp.width; val h = bmp.height
        if (w < 10 || h < 10) return true
        val stepX = maxOf(1, w / 64); val stepY = maxOf(1, h / 64)
        var dark = 0; var total = 0
        var y = h / 10
        while (y < h * 9 / 10) {
            var x = w / 10
            while (x < w * 9 / 10) {
                val c = bmp.getPixel(x, y)
                val sum = android.graphics.Color.red(c) + android.graphics.Color.green(c) + android.graphics.Color.blue(c)
                if (sum < 24) dark++
                total++
                x += stepX
            }
            y += stepY
        }
        return total > 0 && dark.toDouble() / total >= 0.995
    }

    private fun insert(c: Contract.Candidate) {
        val reader = ReaderService.instance
        if (reader == null) {
            showError("MW-E140")
            return
        }
        val res = reader.writeBack(c.text, cfg.appendAtCursor)
        log.i("insert", "mode=" + res.mode + " ok=" + res.ok + " code=" + res.code)
        if (res.ok) {
            Toast.makeText(this, res.message, Toast.LENGTH_SHORT).show()
            removePanel()
            return
        }
        // 微信等自绘输入框拒绝无障碍写入（mode=none/MW-E141 或 mode=clipboard/MW-E142）：候选先放剪贴板，
        // 再用特权通道（Shizuku / su）向当前焦点输入框发 KEYCODE_PASTE 粘贴键。以前只在 mode==clipboard 时走这里，漏了 mode=none。
        run {
            reader.copyToClipboard(c.text)
            log.i("insert", "a11y write failed -> privileged KEYCODE_PASTE(279)")
            // 先收起候选面板，把输入焦点还给目标 App，再注入粘贴键；否则 KEYCODE_PASTE 会发给面板自己。
            removePanel()
            scope.launch {
                kotlinx.coroutines.delay(250L)
                val r = runCatching {
                    com.congge.musewrite.priv.BridgeManager.get(this@FloatBallService).inputKeyEvent(279)
                }.getOrNull()
                val ok = r != null && r.exitCode == 0 && !r.stderr.contains("denied", ignoreCase = true)
                log.i("insert", "priv_paste keyevent=279 exit=" + (r?.exitCode ?: -1) + " stderr=" + (r?.stderr ?: "").take(80) + " ok=" + ok)
                if (ok) {
                    Toast.makeText(this@FloatBallService, "已通过特权通道粘贴", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this@FloatBallService, "特权通道粘贴未成功，候选已复制到剪贴板", Toast.LENGTH_LONG).show()
                }
            }
            return
        }
        Toast.makeText(this, res.message, Toast.LENGTH_SHORT).show()
    }

    private fun copyOnly(text: String) {
        runCatching {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("MuseWrite", text))
            toast("已复制这一条")
        }
    }

    // ---------- 外部跳转 ----------

    private fun openSettings() {
        startActivity(Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun openAccessibilitySettings() {
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
