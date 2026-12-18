package com.congge.musewrite.service

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.view.Display
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.congge.musewrite.core.ContextWindow
import com.congge.musewrite.core.MwConfigStore
import com.congge.musewrite.core.MwErrors
import com.congge.musewrite.core.MwLog

/**
 * CONTRACT §4.2：读焦点 Editable 的文本与光标位，ACTION_SET_TEXT 优先回填，剪贴板兜底。
 * 自己触发的 TYPE_VIEW_TEXT_CHANGED 必须忽略，避免递归采集。
 */
class ReaderService : AccessibilityService() {

    data class Target(val node: AccessibilityNodeInfo, val text: String, val selStart: Int, val selEnd: Int)

    data class ReadResult(val ok: Boolean, val context: String, val code: String)

    data class WriteResult(val ok: Boolean, val mode: String, val code: String, val message: String)

    companion object {
        @Volatile
        var instance: ReaderService? = null
            private set

        @Volatile
        var connected: Boolean = false
            private set

        fun isConnected(): Boolean = connected && instance != null
    }

    private val handler = Handler(Looper.getMainLooper())
    private var lastEditable: AccessibilityNodeInfo? = null
    private var log: MwLog? = null

    @Volatile
    private var suppressSelfEvents = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        connected = true
        logger().i("a11y", "service connected")
    }

    override fun onDestroy() {
        instance = null
        connected = false
        super.onDestroy()
    }

    override fun onInterrupt() = Unit

    private fun logger(): MwLog {
        val existing = log
        if (existing != null) return existing
        val created = MwLog(this, MwConfigStore.load(this))
        log = created
        return created
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (suppressSelfEvents) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == packageName) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_FOCUSED,
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED,
            AccessibilityEvent.TYPE_VIEW_CLICKED,
            -> {
                val source = event.source ?: return
                if (isEditableNode(source)) rememberEditable(source)
            }
            else -> Unit
        }
    }

    private fun isEditableNode(node: AccessibilityNodeInfo): Boolean =
        node.isEditable || node.className?.toString()?.contains("EditText") == true

    private fun rememberEditable(node: AccessibilityNodeInfo) {
        runCatching {
            val copy = AccessibilityNodeInfo.obtain(node)
            lastEditable?.let { runCatching { it.recycle() } }
            lastEditable = copy
        }
    }

    /** 候选根节点：活动窗口 + 所有交互窗口（部分 ROM 的编辑器在独立窗口里）。 */
    private fun roots(): List<AccessibilityNodeInfo> {
        // 必须排除自己的包：候选面板本身是可聚焦 EditText，否则「长按→自定义提示→生成」
        // 会把面板里的提示词当成上文（一审 A-1）。
        val out = ArrayList<AccessibilityNodeInfo>()
        val self = packageName
        fun accept(node: AccessibilityNodeInfo?) {
            val n = node ?: return
            val pkg = runCatching { n.packageName?.toString() }.getOrNull()
            if (pkg == self) return
            // 系统界面/通知栏/输入法窗口里的「carrier」不是用户的编辑框：以前误把状态栏文字当上文、把候选往系统节点写
            if (pkg == "com.android.systemui" || pkg == "com.android.inputmethod.latin") return
            if (out.any { it === n }) return
            out.add(n)
        }
        runCatching { rootInActiveWindow }.getOrNull()?.let { accept(it) }
        runCatching { windows?.forEach { w -> accept(w.root) } }
        return out
    }

    /**
     * 在窗口树里挑最像「正在续写的输入框」的节点：
     * 打分 = 聚焦(4) + 有正文(2) + 有光标位(1)，同分取文本更长者。
     * 小米便签这类界面里标题框和正文框都是 EditText，只按「第一个」会拿到空标题框。
     */
    private fun findEditable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var guard = 0
        var best: AccessibilityNodeInfo? = null
        var bestScore = -1
        var bestLen = -1
        while (queue.isNotEmpty() && guard < 400) {
            guard++
            val node = queue.removeFirst()
            if (isEditableNode(node)) {
                val text = runCatching { node.text?.toString() ?: "" }.getOrDefault("")
                var score = 0
                // 没文字的节点直接跳过：MT 编辑器那种「editable 但 text 为空」的节点候选上去也读不出上文
                if (text.isEmpty()) {
                    for (i in 0 until node.childCount) {
                        val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                        queue.add(child)
                    }
                    continue
                }
                // 有正文的一律优先
                score += 10
                if (runCatching { node.isFocused }.getOrDefault(false)) score += 4
                val hasCaret = runCatching { node.textSelectionStart >= 0 }.getOrDefault(false)
                if (hasCaret) score += 1
                logger().d(
                    "a11y",
                    "candidate " + node.className + " len=" + text.length + " score=" + score,
                )
                if (score > bestScore || (score == bestScore && text.length > bestLen)) {
                    best = node
                    bestScore = score
                    bestLen = text.length
                }
            }
            for (i in 0 until node.childCount) {
                val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                if (child != null) queue.add(child)
            }
        }
        return best
    }

    /**
     * 兜底：不少编辑器（MT 的文本编辑器、部分笔记）把正文画在自定义 View 里，节点不是 EditText，
     * 但会把文字暴露成 text。这里找「有文字且聚焦/有光标」的节点当载体，否则读不到上文。
     */
    private fun findTextCarrier(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var guard = 0
        var best: AccessibilityNodeInfo? = null
        var bestScore = -1
        while (queue.isNotEmpty() && guard < 400) {
            guard++
            val node = queue.removeFirst()
            val text = runCatching { node.text?.toString() ?: "" }.getOrDefault("")
            if (text.isNotEmpty()) {
                var score = text.length.coerceAtMost(50)
                if (runCatching { node.isFocused }.getOrDefault(false)) score += 30
                val sel = runCatching { node.textSelectionStart }.getOrDefault(-1)
                if (sel >= 0) score += 20
                if (isEditableNode(node)) score += 40
                if (score > bestScore) {
                    bestScore = score
                    best = node
                }
            }
            for (i in 0 until node.childCount) {
                val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                queue.add(child)
            }
        }
        return best
    }

    private fun toTarget(node: AccessibilityNodeInfo): Target {
        val text = runCatching { node.text?.toString() ?: "" }.getOrDefault("")
        var start = -1
        var end = -1
        runCatching {
            start = node.textSelectionStart
            end = node.textSelectionEnd
        }
        if (start < 0 || start > text.length) start = text.length
        if (end < 0 || end > text.length) end = start
        return Target(node, text, start, end)
    }

    fun currentTarget(requireInput: Boolean = false): Target? {
        // 先看系统报告的「输入焦点」节点：微信等自绘输入框 (mmui::ChatInputField) 的 text 可能不暴露，
        // 但节点本身仍是焦点输入控件，回填时可以尝试 ACTION_SET_TEXT / ACTION_PASTE。
        val focus = runCatching { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
        if (focus != null) {
            val fp = runCatching { focus.packageName?.toString() ?: "" }.getOrDefault("")
            val fc = runCatching { focus.className?.toString() ?: "" }.getOrDefault("")
            if (fp.isNotEmpty() && fp != packageName && fp != "com.android.systemui") {
                val looksInput = isEditableNode(focus) || fc.contains("Edit", true) || fc.contains("Input", true) || fc.contains("ChatInput", true)
                if (looksInput) {
                    logger().i("a11y", "target found(focus) pkg=" + fp + " class=" + fc + " len=" + runCatching { focus.text?.length ?: 0 }.getOrDefault(0))
                    return toTarget(focus)
                }
            }
        }
        val list = roots()
        var diagnostics = StringBuilder()
        for (root in list) {
            val editable = findEditable(root)
            if (editable != null) {
                val focused = editable.isFocused
                diagnostics.append(root.packageName).append(":editable:").append(if (focused) "focused" else "unfocused").append(";")
                logger().i("a11y", "target found(editable len=" + runCatching { editable.text?.length ?: 0 }.getOrDefault(0) + ") " + diagnostics)
                return toTarget(editable)
            }
            val carrier = if (requireInput) null else findTextCarrier(root)
            if (carrier != null) {
                diagnostics.append(root.packageName).append(":carrier;")
                logger().i("a11y", "target found(carrier) " + diagnostics)
                return toTarget(carrier)
            }
            diagnostics.append(root.packageName).append(":none;")
        }
        val last = lastEditable
        if (last != null) {
            val alive = runCatching { last.refresh() && isEditableNode(last) }.getOrDefault(false)
            if (alive) {
                logger().d("a11y", "target from cache " + diagnostics)
                return toTarget(last)
            }
        }
        logger().w("a11y", "no editable target; roots=" + list.size + " detail=" + diagnostics)
        return null
    }

    /** 读光标前上文（§2.1），失败给出 MW-E141 / MW-E160。 */
    fun readContext(contextChars: Int): ReadResult {
        // 读上文时 input 必须来自真正的输入框/输入焦点；静态正文不能冒充输入框，
        // 否则在普通阅读页上 input 永远“成功”，auto 顺序里的 screen 永远轮不到。
        val target = currentTarget(requireInput = true) ?: return ReadResult(false, "", "MW-E141")
        var ctx = ContextWindow.extract(target.text, target.selStart, contextChars)
        if (ctx.isEmpty() && target.text.isNotEmpty()) {
            // 光标位不可用（有些编辑器给 0 或 -1）时，退化为「取正文末尾」当上文，总比直接报 E160 有用
            logger().i("a11y", "caret unusable(selStart=" + target.selStart + ")，改用正文末尾作上文")
            ctx = ContextWindow.extract(target.text, target.text.length, contextChars)
        }
        if (ctx.trim().isEmpty()) return ReadResult(false, "", "MW-E160")   // 与 PC 一致：只要有字就生成，不再卡 4 字/10 字门槛
        logger().d("a11y", "read ctx_chars=" + ctx.length + " sel=" + target.selStart + "/" + target.text.length)
        return ReadResult(true, ctx, "")
    }

    /** A+B 通用整屏文字：遍历所有窗口可见节点，按 bounds 排序、去重、过滤 UI 噪声，取末尾作为上文。 */
    fun readScreenContext(contextChars: Int): ReadResult {
        var blocks = collectScreenBlocks()
        if (blocks.isEmpty()) {
            // 页面可能刚切换/正在渲染，等一小段再取一次（对应 B 的稳定等待）
            runCatching { Thread.sleep(120L) }
            blocks = collectScreenBlocks()
        }
        if (blocks.isEmpty()) return ReadResult(false, "", "MW-E141")
        val joined = blocks.joinToString("\n").trim()
        if (joined.isEmpty()) return ReadResult(false, "", "MW-E160")
        val ctx = ContextWindow.extract(joined, joined.length, contextChars)
        if (ctx.trim().isEmpty()) return ReadResult(false, "", "MW-E160")
        logger().i("a11y", "screen text blocks=" + blocks.size + " total=" + joined.length + " ctx=" + ctx.length)
        return ReadResult(true, ctx, "")
    }

    private data class ScreenBlock(val top: Int, val left: Int, val bottom: Int, val text: String)

    private fun isNoiseText(text: String, node: AccessibilityNodeInfo): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return true
        if (t.length == 1 && t[0] in "0123456789%") return true
        if (Regex("^\\d{1,2}:\\d{2}(:\\d{2})?$").matches(t)) return true
        if (Regex("^[0-9]+%?$").matches(t)) return true
        if (Regex("^[0-9]+[kKmMgG]?/?[sS]?$").matches(t)) return true
        if (Regex("^(WiFi|5G|4G|3G|LTE|HD|VoLTE|蓝牙|静音|未知)$", RegexOption.IGNORE_CASE).matches(t)) return true
        val shortUi = setOf("返回", "更多", "发送", "搜索", "关闭", "取消", "确定", "完成", "编辑", "删除", "收藏", "分享", "复制", "粘贴", "设置", "清空", "表情", "语音", "图片", "拍照", "相册", "位置", "加号", "菜单", "输入")
        if (t in shortUi) return true
        // 按钮/输入区控件通常是 clickable 且文本很短；正文段落即便可点击，通常也较长
        if (runCatching { node.isClickable }.getOrDefault(false) && t.length <= 10) return true
        return false
    }

    private fun collectScreenBlocks(): List<ScreenBlock> {
        val blocks = ArrayList<ScreenBlock>()
        val seen = HashSet<String>()
        val height = resources.displayMetrics.heightPixels
        fun addText(text: String, node: AccessibilityNodeInfo) {
            val t = text.trim()
            if (isNoiseText(t, node)) return
            val rect = Rect(); runCatching { node.getBoundsInScreen(rect) }.getOrNull()
            if (rect.width() <= 0 || rect.height() <= 0) return
            if (rect.bottom <= 0 || rect.top >= height) return
            val key = t.replace(Regex("\\s+"), " ")
            if (!seen.add(key)) return
            blocks.add(ScreenBlock(rect.top, rect.left, rect.bottom, t))
        }
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 40) return
            if (!runCatching { node.isVisibleToUser }.getOrDefault(true)) return
            val text = runCatching { node.text?.toString() ?: node.contentDescription?.toString() ?: "" }.getOrDefault("").trim()
            var childText = false
            val children = ArrayList<AccessibilityNodeInfo>()
            for (i in 0 until node.childCount.coerceAtMost(80)) {
                val c = runCatching { node.getChild(i) }.getOrNull() ?: continue
                children.add(c)
                if (runCatching { !c.text.isNullOrBlank() || !c.contentDescription.isNullOrBlank() }.getOrDefault(false)) childText = true
            }
            // 有可读子节点的容器不重复收父节点文本；文本节点通常就是叶子 staticText/span
            if (text.isNotEmpty() && !childText && !isEditableNode(node)) addText(text, node)
            for (c in children) walk(c, depth + 1)
        }
        for (root in roots()) walk(root, 0)
        blocks.sortWith(compareBy<ScreenBlock> { it.top }.thenBy { it.left })
        return blocks
    }

    /** Android 11+ 非 root 可直接用无障碍截图；FLAG_SECURE 会走 onFailure(errorCode=2)。 */
    fun captureScreen(onDone: (Bitmap?) -> Unit) {
        if (Build.VERSION.SDK_INT < 30) {
            logger().w("shot", "无障碍截图需要 Android 11+")
            onDone(null); return
        }
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    var bmp: Bitmap? = null
                    try {
                        val hw = result.hardwareBuffer
                        val wrapped = if (hw != null) Bitmap.wrapHardwareBuffer(hw, result.colorSpace) else null
                        if (wrapped != null) bmp = wrapped.copy(Bitmap.Config.ARGB_8888, false)
                        hw?.close()
                        if (wrapped != null) wrapped.recycle()
                    } catch (e: Throwable) {
                        logger().w("shot", "截图结果转换失败 " + (e.message ?: e.javaClass.simpleName))
                    }
                    onDone(bmp)
                }
                override fun onFailure(errorCode: Int) {
                    logger().w("shot", "无障碍截图失败 error=" + errorCode + "（2 表示 FLAG_SECURE/系统保护窗口）")
                    onDone(null)
                }
            })
        } catch (e: Throwable) {
            logger().w("shot", "takeScreenshot 调用失败 " + (e.message ?: e.javaClass.simpleName))
            onDone(null)
        }
    }

    /**
     * 回填：ACTION_SET_TEXT + ACTION_SET_SELECTION -> ACTION_FOCUS 重试 -> 剪贴板 + ACTION_PASTE -> MW-E142。
     */
    fun writeBack(candidate: String, appendAtCursor: Boolean): WriteResult {
        // 尊重 insert_mode（一审 A-2）：clipboard_only 只复制，clipboard_paste 只走粘贴
        val mode = runCatching { MwConfigStore.load(this).str("insert_mode") }
            .getOrDefault("accessibility_set_text")
        if (mode == "clipboard_only") {
            copyToClipboard(candidate)
            logger().i("insert", "clipboard_only len=" + candidate.length)
            return WriteResult(true, "clipboard_only", "", "已复制，请手动粘贴")
        }
        val target = currentTarget() ?: return WriteResult(false, "none", "MW-E141", MwErrors.render("MW-E141").first)
        val text = target.text
        val start = target.selStart.coerceIn(0, text.length)
        val end = target.selEnd.coerceIn(start, text.length)
        val newText: String
        val caret: Int
        if (appendAtCursor) {
            newText = text.substring(0, start) + candidate + text.substring(end)
            caret = start + candidate.length
        } else {
            newText = text + candidate
            caret = newText.length
        }
        suppressSelfEvents = true
        try {
            if (mode != "clipboard_paste") {
            val bundle = Bundle()
            bundle.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, newText)
            var ok = runCatching { target.node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, bundle) }.getOrDefault(false)
            if (!ok) {
                runCatching { target.node.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
                ok = runCatching { target.node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, bundle) }.getOrDefault(false)
            }
            if (ok) {
                moveCaret(target.node, caret)
                logger().i("insert", "set_text ok caret=" + caret)
                return WriteResult(true, "set_text", "", "已写入输入框")
            }
            }
            copyToClipboard(candidate)
            var pasted = runCatching {
                target.node.performAction(AccessibilityNodeInfo.ACTION_FOCUS) &&
                    target.node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            }.getOrDefault(false)
            if (!pasted) {
                runCatching { target.node.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
                pasted = runCatching { target.node.performAction(AccessibilityNodeInfo.ACTION_PASTE) }.getOrDefault(false)
            }
            if (pasted) {
                logger().w("insert", "paste fallback")
                return WriteResult(true, "paste", "", "已粘贴到输入框")
            }
            logger().e("insert", "set_text + paste both failed")
            return WriteResult(false, "clipboard", "MW-E142", MwErrors.render("MW-E142").first)
        } finally {
            handler.postDelayed({ suppressSelfEvents = false }, 600L)
        }
    }

    private fun moveCaret(node: AccessibilityNodeInfo, caret: Int) {
        runCatching {
            val b = Bundle()
            b.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, caret)
            b.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, caret)
            node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, b)
        }
    }

    fun copyToClipboard(text: String) {
        runCatching {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("MuseWrite", text))
        }
    }
}
