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
import android.widget.LinearLayout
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
    private lateinit var cfg: MwConfig
    private lateinit var statusBox: LinearLayout
    private var privText: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val t0 = System.currentTimeMillis()
        com.congge.musewrite.core.Watchdog.stage("MainActivity.onCreate")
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
        com.congge.musewrite.core.Watchdog.stage("首帧已出")
        if (com.congge.musewrite.MuseWriteApp.safeMode) {
            // 安全模式：不发起授权、不查更新，只显示「上次启动异常」
            toast("安全模式：上次启动没有完成，已跳过自愈与更新检查")
            return
        }
        // 再往后放一点：先让界面稳稳可用，再谈授权与更新
        window.decorView.postDelayed({ com.congge.musewrite.core.Watchdog.stage("autoAskShizuku"); runCatching { autoAskShizukuOnce() } }, 3000)
        window.decorView.postDelayed({ com.congge.musewrite.core.Watchdog.stage("checkUpdate"); runCatching { maybeCheckUpdate() } }, 5000)
        askNotificationPermission()
        // 单文件安装即可用：自己打开无障碍。**必须在后台线程**——没有 WRITE_SECURE_SETTINGS 时
        // 会走特权通道（Shizuku 绑定最长 10s，还重试一次），放主线程就是卡开屏。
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
        com.congge.musewrite.core.Watchdog.stage("onResume")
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

        val title = UiKit.label(this, "灵感续", 24f, UiKit.INK)
        title.setTypeface(null, android.graphics.Typeface.BOLD)
        root.addView(title)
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

        val actions2 = LinearLayout(this)
        actions2.orientation = LinearLayout.HORIZONTAL
        actions2.setPadding(0, UiKit.dp(this, 8f), 0, 0)
        actions2.addView(UiKit.button(this, "立即生成三条", false) {
            if (!ReaderService.isConnected()) {
                toast(MwErrors.zh("MW-E140"))
                openAccessibilitySettings()
            } else {
                FloatBallService.send(this, FloatBallService.ACTION_GENERATE)
            }
        })
        actions2.addView(UiKit.spacer(this, 8f))
        actions2.addView(UiKit.button(this, "日志", false) { showLogs() })
        actions2.addView(UiKit.button(this, "设置", false) {
            startActivity(Intent(this, SettingsActivity::class.java))
        })
        root.addView(actions2)

        root.addView(sectionTitle("说明"))
        val help = UiKit.label(
            this,
            "· 无障碍服务负责读光标前上文、把选中的候选写回输入框。\n" +
                "· 特权通道（Shizuku/Sui 或 su）只用于重启无障碍、keyevent 这类辅助，不参与中文回填。\n" +
                "· Sui 授权：拨号盘输入 *#*#784784#*#* 打开 Sui 管理界面，给「灵感续」允许 root。",
            12f,
            UiKit.SUB,
        )
        help.setLineSpacing(UiKit.dp(this, 3f).toFloat(), 1f)
        root.addView(help)
        return scroll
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
        row.addView(UiKit.button(this, "重新探测", false) { probeBridge() })
        row.addView(UiKit.spacer(this, 6f))
        row.addView(UiKit.button(this, "去授权", false) { grantPrivilege() })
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
            val info = withContext(Dispatchers.IO) {
                runCatching { com.congge.musewrite.core.UpdateChecker.check(this@MainActivity, log) }.getOrNull()
            } ?: return@launch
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

    /** 日志：先预览最近内容，再决定要不要导出到「下载」目录。 */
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
            .setPositiveButton("导出") { _, _ ->
                scope.launch {
                    val where = withContext(Dispatchers.IO) { com.congge.musewrite.core.LogViewer.exportToDownloads(this@MainActivity) }
                    toast(if (where == null) "导出失败" else "已导出到 $where")
                }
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
