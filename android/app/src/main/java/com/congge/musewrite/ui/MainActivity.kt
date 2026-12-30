package com.congge.musewrite.ui

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.congge.musewrite.core.ConfigValidator
import com.congge.musewrite.core.MwConfig
import com.congge.musewrite.core.MwConfigStore
import com.congge.musewrite.core.MwErrors
import com.congge.musewrite.core.MwLog
import com.congge.musewrite.priv.BridgeManager
import com.congge.musewrite.service.FloatBallService
import com.congge.musewrite.service.ReaderService
import com.congge.musewrite.contract.Channel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 首页：权限状态 + 一键启动悬浮球 + 去授权。全中文图形化（不变量 I5）。 */
class MainActivity : Activity() {

    companion object {
        @Volatile
        private var askedShizuku = false
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val REQ_LOG_EXPORT = 2003
    private lateinit var cfg: MwConfig
    private lateinit var statusBox: LinearLayout
    private var privText: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val t0 = System.currentTimeMillis()
        cfg = MwConfigStore.load(this)
        MwLog.tryLog("boot", "onCreate: cfg 已载入 " + (System.currentTimeMillis() - t0) + "ms")
        val content = runCatching { buildUi() }.getOrElse { e ->
            MwLog.tryWarn("boot", "buildUi 失败: " + e.javaClass.simpleName + ": " + (e.message ?: ""))
            // 兜底：至少把界面画出来，别停在开屏
            android.widget.TextView(this).apply {
                text = "界面加载失败：" + e.javaClass.simpleName + "\n" + (e.message ?: "")
                textSize = 13f
                setPadding(48, 96, 48, 48)
            }
        }
        setContentView(content)
        com.congge.musewrite.MuseWriteApp.markBootOk(this)
        MwLog.tryLog("boot", "onCreate: 首帧内容已设置 " + (System.currentTimeMillis() - t0) + "ms")
        // 首帧之后再干这些：任何网络/绑服务都不许挡住开屏
        // 再往后放一点：先让界面稳稳可用，再谈授权与更新
        window.decorView.postDelayed({ runCatching { autoAskShizukuOnce() } }, 3000)
        window.decorView.postDelayed({ runCatching { maybeCheckUpdate() } }, 5000)
        askNotificationPermission()
        // 单文件安装即可用：先试自己写，写不动再走特权通道（全在后台线程，不挡界面）
        Thread {
            runCatching {
                if (!ReaderService.isConnected()) {
                    com.congge.musewrite.core.PermsHelper.ensureAccessibility(this)
                }
            }
            runOnUiThread { runCatching { refresh() } }
        }.apply { isDaemon = true }.start()
    }

    override fun onResume() {
        super.onResume()
        runCatching { refresh() }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun buildUi(): View {
        val scroll = ScrollView(this)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        val pad = UiKit.dp(this, 18f)
        root.setPadding(pad, pad, pad, pad)
        scroll.addView(root)

        // 顶栏：标题 + 右上角三个点（点开才出现「关于」「设置」）
        val header = LinearLayout(this)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL
        val title = UiKit.label(this, "灵感续", 24f, UiKit.INK)
        title.setTypeface(null, android.graphics.Typeface.BOLD)
        header.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val more = UiKit.label(this, "⋮", 26f, UiKit.INK)
        more.gravity = Gravity.CENTER
        more.contentDescription = "更多"
        more.setPadding(UiKit.dp(this, 12f), UiKit.dp(this, 2f), UiKit.dp(this, 8f), UiKit.dp(this, 6f))
        more.setOnClickListener { showMoreMenu(more) }
        header.addView(more)
        root.addView(header)
        val sub = UiKit.label(this, "点悬浮球，出三句候选，点一句写回输入框", 13f, UiKit.SUB)
        sub.setPadding(0, UiKit.dp(this, 4f), 0, UiKit.dp(this, 14f))
        root.addView(sub)

        statusBox = LinearLayout(this)
        statusBox.orientation = LinearLayout.VERTICAL
        root.addView(statusBox)

        root.addView(sectionTitle("操作"))
        val actions = LinearLayout(this)
        actions.orientation = LinearLayout.HORIZONTAL
        actions.addView(UiKit.button(this, "启动悬浮球", true) {
            if (!Settings.canDrawOverlays(this)) {
                toast("先允许「显示在其他应用上层」")
                openOverlaySettings()
            } else {
                FloatBallService.start(this)
                toast("悬浮球已启动")
            }
        })
        actions.addView(UiKit.spacer(this, 8f))
        actions.addView(UiKit.button(this, "停止悬浮球", false) {
            FloatBallService.stop(this)
            toast("已停止")
        })
        root.addView(actions)

        root.addView(sectionTitle("查错与上下文"))
        val proofRow = LinearLayout(this)
        proofRow.orientation = LinearLayout.HORIZONTAL
        proofRow.addView(UiKit.button(this, "查错（错字 / 逻辑）", true) {
            startActivity(Intent(this, ContextReviewActivity::class.java).putExtra(ContextReviewActivity.EXTRA_AUTO_CHECK, true))
        })
        proofRow.addView(UiKit.spacer(this, 8f))
        proofRow.addView(UiKit.button(this, "查看上下文 / 查错结果", false) {
            startActivity(Intent(this, ContextReviewActivity::class.java))
        })
        root.addView(proofRow)
        val proofHint = UiKit.label(
            this,
            "查错会用当前模型检查最近一次取到的上文：错字/用字问题标红，逻辑/前后矛盾标紫；查完会自动打开「上下文与查错」界面。",
            12f,
            UiKit.SUB,
        )
        proofHint.setLineSpacing(UiKit.dp(this, 2f).toFloat(), 1f)
        root.addView(proofHint)

        root.addView(sectionTitle("说明"))
        val help = UiKit.label(
            this,
            "· 无障碍服务负责读光标前上文、把选中的候选写回输入框。\n" +
                "· 特权通道（Shizuku/Sui 或 su）只用于重启无障碍、keyevent 这类辅助，不参与中文回填。\n" +
                "· Shizuku/Sui 授权在启动时自动申请；有 root 时自动走 su，无需手动操作。",
            12f,
            UiKit.SUB,
        )
        help.setLineSpacing(UiKit.dp(this, 3f).toFloat(), 1f)
        root.addView(help)
        return scroll
    }

    /** 右上角三个点：点开显示「关于」「设置」两个按钮。 */
    private fun showMoreMenu(anchor: View) {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(UiKit.dp(this, 8f), UiKit.dp(this, 8f), UiKit.dp(this, 8f), UiKit.dp(this, 8f))
        box.background = UiKit.round(UiKit.CARD, 12f, UiKit.STROKE, 1f)
        box.elevation = UiKit.dp(this, 6f).toFloat()
        val popup = android.widget.PopupWindow(box, UiKit.dp(this, 148f), LinearLayout.LayoutParams.WRAP_CONTENT, true)
        popup.isOutsideTouchable = true
        popup.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        popup.elevation = UiKit.dp(this, 8f).toFloat()
        val aboutBtn = UiKit.button(this, "关于", false) { popup.dismiss(); showAboutDialog() }
        val settingsBtn = UiKit.button(this, "设置", true) { popup.dismiss(); startActivity(Intent(this, SettingsActivity::class.java)) }
        box.addView(aboutBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val gap = View(this); gap.layoutParams = LinearLayout.LayoutParams(1, UiKit.dp(this, 8f)); box.addView(gap)
        box.addView(settingsBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        popup.showAsDropDown(anchor, UiKit.dp(this, -92f), UiKit.dp(this, 2f))
    }

    /** 关于（从右上角三个点进入）：版本、可点击仓库地址、检查更新。 */
    private fun showAboutDialog() {
        val repo = "https://github.com/fyhbauyg/muse-write"
        val ver = com.congge.musewrite.core.UpdateChecker.currentVersion(this)
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        val pad = UiKit.dp(this, 20f)
        col.setPadding(pad, UiKit.dp(this, 8f), pad, UiKit.dp(this, 4f))
        col.addView(UiKit.label(this, "灵感续 v" + ver, 16f, UiKit.INK))
        val link = UiKit.label(this, "项目主页 / 更新日志：\n" + repo, 14f, UiKit.ACCENT)
        link.setPadding(0, UiKit.dp(this, 12f), 0, 0)
        link.setOnClickListener {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(repo))) }.onFailure { toast("没有可用的浏览器") }
        }
        link.setOnLongClickListener {
            val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("repo", repo))
            toast("已复制仓库地址")
            true
        }
        col.addView(link)
        val hint = UiKit.label(this, "点地址打开 GitHub；长按复制链接。\n点「检查更新」发现新版本只提示，点「立即更新」自动下载安装。", 12f, UiKit.SUB)
        hint.setPadding(0, UiKit.dp(this, 8f), 0, 0)
        col.addView(hint)

        // 日志相关功能统一放在「关于」里（设置页不再有日志区）
        val sep = View(this); sep.setBackgroundColor(UiKit.STROKE)
        val sepLp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
        sepLp.topMargin = UiKit.dp(this, 16f); sepLp.bottomMargin = UiKit.dp(this, 12f)
        col.addView(sep, sepLp)
        val logTitle = UiKit.label(this, "日志", 16f, UiKit.INK)
        col.addView(logTitle)
        val logCfg = MwConfigStore.load(this)
        val logEnabled = Switch(this).apply { text = "启用日志 log_enabled"; textSize = 14f; isChecked = logCfg.bool("log_enabled") }
        col.addView(logEnabled)
        val levelRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, UiKit.dp(this@MainActivity, 8f), 0, 0) }
        levelRow.addView(UiKit.label(this, "日志级别 log_level", 13f, UiKit.SUB), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val levels = listOf("error", "warn", "info", "debug")
        val levelSp = android.widget.Spinner(this).apply { adapter = android.widget.ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item, levels).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }; setSelection(levels.indexOf(logCfg.str("log_level")).coerceAtLeast(0)) }
        levelRow.addView(levelSp)
        col.addView(levelRow)
        val daysRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, UiKit.dp(this@MainActivity, 8f), 0, 0) }
        daysRow.addView(UiKit.label(this, "保留天数 log_keep_days（1–90）", 13f, UiKit.SUB), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val daysInput = EditText(this).apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER; setText(com.congge.musewrite.core.MwConfigStore.load(this@MainActivity).int("log_keep_days").toString()); textSize = 14f; gravity = Gravity.END; setPadding(UiKit.dp(this@MainActivity, 4f), 0, UiKit.dp(this@MainActivity, 4f), 0) }
        daysRow.addView(daysInput, LinearLayout.LayoutParams(UiKit.dp(this, 84f), LinearLayout.LayoutParams.WRAP_CONTENT))
        col.addView(daysRow)
        val logContext = Switch(this).apply { text = "记录上文片段 log_context（默认关）"; textSize = 14f; isChecked = logCfg.bool("log_context") }
        col.addView(logContext)
        val logBtns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, UiKit.dp(this@MainActivity, 10f), 0, 0) }
        logBtns.addView(UiKit.button(this, "保存日志设置", true) {
            val next = MwConfigStore.load(this@MainActivity)
            val keep = (daysInput.text?.toString()?.trim()?.toIntOrNull() ?: 7).coerceIn(1, 90)
            next.put("log_enabled", logEnabled.isChecked)
            next.put("log_level", levels[levelSp.selectedItemPosition.coerceIn(0, levels.size - 1)])
            next.put("log_keep_days", keep)
            next.put("log_context", logContext.isChecked)
            MwConfigStore.save(this@MainActivity, next)
            cfg = next
            daysInput.setText(keep.toString())
            toast("日志设置已保存")
        })
        logBtns.addView(UiKit.spacer(this, 8f))
        logBtns.addView(UiKit.button(this, "查看日志 / 导出", false) { showLogs() })
        col.addView(logBtns)
        val logHint = UiKit.label(this, "日志按版本隔离，只含当前版本活动日志；点查看日志可预览并导出到你自己选的位置。", 12f, UiKit.SUB)
        logHint.setPadding(0, UiKit.dp(this, 8f), 0, 0)
        col.addView(logHint)
        val aboutScroll = ScrollView(this).apply { addView(col) }
        android.app.AlertDialog.Builder(this)
            .setTitle("关于")
            .setView(aboutScroll)
            .setPositiveButton("检查更新") { _, _ -> checkUpdateFromAbout() }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun checkUpdateFromAbout() {
        scope.launch {
            toast("正在检查…")
            val log = com.congge.musewrite.core.MwLog(this@MainActivity, cfg)
            val result = withContext(Dispatchers.IO) {
                runCatching { com.congge.musewrite.core.UpdateChecker.checkResult(this@MainActivity, log) }
                    .getOrElse { e -> com.congge.musewrite.core.UpdateChecker.CheckResult.Failed(
                        com.congge.musewrite.core.UpdateChecker.currentVersion(this@MainActivity),
                        e.message ?: e.javaClass.simpleName,
                    ) }
            }
            when (result) {
                is com.congge.musewrite.core.UpdateChecker.CheckResult.Failed -> {
                    toast("检查更新失败：" + result.reason)
                    return@launch
                }
                is com.congge.musewrite.core.UpdateChecker.CheckResult.Latest -> {
                    toast("已是最新版本（" + result.current + "）")
                    return@launch
                }
                is com.congge.musewrite.core.UpdateChecker.CheckResult.Update -> Unit
            }
            val info = (result as com.congge.musewrite.core.UpdateChecker.CheckResult.Update).info
            android.app.AlertDialog.Builder(this@MainActivity)
                .setTitle("有新版本 v" + info.version)
                .setMessage(info.notes)
                .setPositiveButton("立即更新") { _, _ -> autoUpdateFromAbout(info) }
                .setNeutralButton("打开下载页") { _, _ ->
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.pageUrl))) }
                }
                .setNegativeButton("以后再说", null)
                .show()
        }
    }

    private fun autoUpdateFromAbout(info: com.congge.musewrite.core.UpdateChecker.Info) {
        if (info.apkUrl.isBlank()) {
            toast("这次发布没有 APK 附件，改用浏览器打开下载页")
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.pageUrl))) }
            return
        }
        val bar = android.app.ProgressDialog(this).apply {
            setMessage("正在下载 v" + info.version + "…")
            setProgressStyle(android.app.ProgressDialog.STYLE_HORIZONTAL)
            max = 100
            setCancelable(false)
            show()
        }
        scope.launch {
            val apk = withContext(Dispatchers.IO) {
                com.congge.musewrite.core.Updater.download(this@MainActivity, info.apkUrl, info.version) { pct ->
                    runOnUiThread { runCatching { bar.progress = pct } }
                }
            }
            runCatching { bar.dismiss() }
            if (apk == null) {
                toast("下载失败，可以点「打开下载页」手动下载")
                return@launch
            }
            toast("下载完成，正在打开安装界面…")
            if (!com.congge.musewrite.core.Updater.install(this@MainActivity, apk)) {
                toast("系统没有可用的安装器，请允许「安装未知应用」后重试")
            }
        }
    }

    private fun sectionTitle(text: String): TextView {
        val t = UiKit.label(this, text, 14f, UiKit.ACCENT)
        t.setPadding(0, UiKit.dp(this, 16f), 0, UiKit.dp(this, 6f))
        return t
    }

    private fun refresh() {
        cfg = MwConfigStore.load(this)
        statusBox.removeAllViews()
        statusBox.addView(statusRow("无障碍服务", if (ReaderService.isConnected()) "已开启" else "未开启",
            if (ReaderService.isConnected()) null else "去开启") { openAccessibilitySettings() })
        statusBox.addView(statusRow("悬浮窗权限", if (Settings.canDrawOverlays(this)) "已允许" else "未允许",
            if (Settings.canDrawOverlays(this)) null else "去允许") { openOverlaySettings() })
        val notifOn = (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).areNotificationsEnabled()
        statusBox.addView(statusRow("通知权限", if (notifOn) "已允许" else "已关闭", null) { })
        val cfgError = ConfigValidator.validate(cfg)
        statusBox.addView(statusRow("配置检查", if (cfgError == null) "接口地址与模型名已填写" else MwErrors.zh(cfgError),
            if (cfgError == null) null else "去设置") { startActivity(Intent(this, SettingsActivity::class.java)) })

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(0, UiKit.dp(this, 6f), 0, 0)
        val label = UiKit.label(this, "特权通道", 13f, UiKit.SUB)
        row.addView(label, LinearLayout.LayoutParams(UiKit.dp(this, 84f), LinearLayout.LayoutParams.WRAP_CONTENT))
        val value = UiKit.label(this, "检测中…", 13f, UiKit.INK)
        row.addView(value, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        privText = value
        statusBox.addView(row)
        probeBridge()
    }

    private fun statusRow(title: String, value: String, action: String?, onAction: () -> Unit): View {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(0, UiKit.dp(this, 6f), 0, 0)
        val t = UiKit.label(this, title, 13f, UiKit.SUB)
        row.addView(t, LinearLayout.LayoutParams(UiKit.dp(this, 84f), LinearLayout.LayoutParams.WRAP_CONTENT))
        val ok = value.contains("已") || value.contains("填写")
        val v = UiKit.label(this, value, 13f, if (ok) UiKit.ACCENT else UiKit.WARN)
        row.addView(v, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (action != null) row.addView(UiKit.button(this, action, false) { onAction() })
        return row
    }

    private fun probeBridge() {
        val text = privText ?: return
        scope.launch {
            val status = withContext(Dispatchers.IO) { BridgeManager.get(this@MainActivity).probe(force = true) }
            val label = when (status.channel) {
                Channel.SHIZUKU -> "Sui(Shizuku) 就绪"
                Channel.SU -> "su 就绪"
                else -> "受限模式（仅无障碍）"
            }
            val shz = withContext(Dispatchers.IO) {
                runCatching {
                    val bm2 = BridgeManager.get(this@MainActivity)
                    "ping=" + bm2.shizukuServiceRunning() + " granted=" + bm2.shizukuGranted() +
                        " canReq=" + bm2.shizukuCanRequest()
                }.getOrDefault("")
            }
            text.text = label + " · " + status.detail + if (status.channel == Channel.SHIZUKU) "" else "（" + shz + "）"
            text.setTextColor(if (status.channel == Channel.NONE) UiKit.WARN else UiKit.ACCENT)
        }
    }

    /** 重装后 uid 变了，Sui 里那条授权就失效了；这里主动发一次请求，弹框点允许即可。 */
    private fun autoAskShizukuOnce() {
        if (askedShizuku) return
        askedShizuku = true
        val bm = BridgeManager.get(this)
        if (!bm.shizukuServiceRunning()) return
        if (bm.shizukuGranted()) return
        if (!bm.shizukuCanRequest()) return
        val ok = bm.requestShizukuPermission()
        if (ok) toast("已请求 Sui/Shizuku 授权，请在弹框里点「允许」")
    }

    private fun grantPrivilege() {
        val bm = BridgeManager.get(this)
        if (bm.shizukuCanRequest()) {
            bm.requestShizukuPermission()
            toast("如弹出 Shizuku 授权框，请点允许")
            return
        }
        if (bm.shizukuServiceRunning() && !bm.shizukuGranted()) {
            toast("Sui 管理界面：给「灵感续」允许 root")
        }
        runCatching {
            val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode("*#*#784784#*#*")))
            startActivity(intent)
        }.onFailure { toast("拨号盘打不开，请手动输入 *#*#784784#*#*") }
    }

    /** 在线更新：只提示，不自动下载/安装；用户点「去下载」才开浏览器。 */
    private fun maybeCheckUpdate() {
        if (!com.congge.musewrite.core.UpdateChecker.shouldCheckNow(this, false)) return
        scope.launch {
            val log = com.congge.musewrite.core.MwLog(this@MainActivity, cfg)
            val result = withContext(Dispatchers.IO) {
                runCatching { com.congge.musewrite.core.UpdateChecker.checkResult(this@MainActivity, log) }.getOrNull()
            } ?: return@launch
            if (result !is com.congge.musewrite.core.UpdateChecker.CheckResult.Update) return@launch
            val info = result.info
            val cur = com.congge.musewrite.core.UpdateChecker.currentVersion(this@MainActivity)
            android.app.AlertDialog.Builder(this@MainActivity)
                .setTitle("有新版本 v" + info.version)
                .setMessage("当前 v" + cur + "\n\n" + info.notes)
                .setPositiveButton("去下载") { _, _ ->
                    runCatching {
                        startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(info.pageUrl)))
                    }
                }
                .setNegativeButton("以后再说") { _, _ ->
                    com.congge.musewrite.core.UpdateChecker.snooze(this@MainActivity, 3)
                }
                .show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_LOG_EXPORT && resultCode == RESULT_OK && data?.data != null) {
            runCatching { com.congge.musewrite.core.LogViewer.exportToUri(this, data.data!!) }
                .onSuccess { toast("日志已导出到所选位置") }
                .onFailure { toast("导出失败：" + (it.message ?: it.javaClass.simpleName)) }
        }
    }

    /** 日志：先预览最近内容，再决定要不要导出（SAF 系统保存对话框，位置/文件名自选）。 */
    private fun showLogs() {
        val text = com.congge.musewrite.core.LogViewer.readTail(this)
        val tv = android.widget.TextView(this).apply {
            this.text = text
            textSize = 11f
            setTextIsSelectable(true)
            setPadding(24, 16, 24, 16)
        }
        val sv = android.widget.ScrollView(this).apply { addView(tv) }
        android.app.AlertDialog.Builder(this)
            .setTitle("日志（最近 " + text.lineSequence().count() + " 行）")
            .setView(sv)
            .setPositiveButton("导出到…") { _, _ ->
                runCatching {
                    val stamp = android.text.format.DateFormat.format("yyyyMMdd-HHmmss", System.currentTimeMillis())
                    val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TITLE, "musewrite-log-" + stamp + ".txt")
                    }
                    startActivityForResult(intent, REQ_LOG_EXPORT)
                }.onFailure { toast("打不开保存对话框：" + (it.message ?: "")) }
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    /** 小米/红米：自启动开关没开，开机广播会被拦，这里直接跳到对应设置页。 */
    private fun openMiuiAutostart() {
        val candidates = listOf(
            "com.miui.securitycenter/com.miui.permcenter.autostart.AutoStartManagementActivity",
            "com.miui.securitycenter/.autostart.AutoStartManagementActivity",
            "com.miui.powerkeeper/.ui.HiddenAppsConfigActivity"
        )
        for (c in candidates) {
            val parts = c.split("/")
            if (parts.size != 2) continue
            val cn = android.content.ComponentName(parts[0], if (parts[1].startsWith(".")) parts[0] + parts[1] else parts[1])
            val i = android.content.Intent()
            i.component = cn
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { startActivity(i) }.isSuccess) return
        }
        toast("没找到小米自启动页，去「设置→应用→灵感续→自启动」手动开")
    }

    private fun openAccessibilitySettings() {
        runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
    }

    private fun openOverlaySettings() {
        runCatching {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + packageName)))
        }
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            runCatching { requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 12) }
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
