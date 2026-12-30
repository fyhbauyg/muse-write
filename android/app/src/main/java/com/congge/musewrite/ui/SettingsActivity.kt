package com.congge.musewrite.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.congge.musewrite.contract.Channel
import com.congge.musewrite.core.CfgHints
import com.congge.musewrite.core.ConfigValidator
import com.congge.musewrite.core.EndpointProbe
import com.congge.musewrite.core.LlmException
import com.congge.musewrite.core.HttpLlmClient
import com.congge.musewrite.core.MwConfig
import com.congge.musewrite.core.MwConfigStore
import com.congge.musewrite.core.MwErrors
import com.congge.musewrite.core.MwLog
import com.congge.musewrite.core.PromptPack
import com.congge.musewrite.priv.BridgeManager
import com.congge.musewrite.service.FloatBallService
import com.congge.musewrite.service.ReaderService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 图形化设置页（不变量 I5：不让用户写 JSON）。字段名与 CONTRACT §1 一字不差。 */
class SettingsActivity : Activity() {

    private companion object {
        const val REQ_EXPORT = 1001
        const val REQ_IMPORT = 1002
        private const val REPO_URL = "https://github.com/fyhbauyg/muse-write"
        const val REQ_EXPORT_LOG = 1003
        const val REQ_STYLE = 1004
        const val REQ_CTX_FILE = 1005
    }


    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var cfg: MwConfig
    private val edits = LinkedHashMap<String, EditText>()
    private val switches = LinkedHashMap<String, Switch>()
    private val spinners = LinkedHashMap<String, Spinner>()
    private val uiChecks = LinkedHashMap<String, CheckBox>()
    private val uiDefaults = linkedMapOf(
        "ui_island_enabled" to true,
        "notif_action_generate" to true,
        "notif_action_style" to true,
        "notif_action_toggle" to true,
        "notif_action_panel" to true,
        "notif_action_settings" to true,
    )

    private var vendors: List<com.congge.musewrite.core.VendorPreset> = emptyList()
    private var bindingValues = false
    private var vendorReady = false
    private var updatingApi = false
    private val apiKeyVault = org.json.JSONObject()
    private var lastVendorId = "custom"
    private var apiPreviewLabel: TextView? = null
    private var keyListBox: LinearLayout? = null
    private var visionVendorIds: List<String> = emptyList()
    private var visionVendorSp: Spinner? = null

    private lateinit var styleValues: List<String>
    private lateinit var styleLabels: List<String>
    private var privStatus: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cfg = MwConfigStore.load(this)
        lastVendorId = cfg.str("vendor_preset").ifBlank { "custom" }
        runCatching {
            val srcObj = org.json.JSONObject(com.congge.musewrite.core.KeyVault.normalize(cfg.str("api_key_by_vendor"), lastVendorId, cfg.str("api_key")))
            val ks = srcObj.keys()
            while (ks.hasNext()) { val k = ks.next(); apiKeyVault.put(k, srcObj.get(k)) }
        }
        val pack = PromptPack.load(this)
        styleValues = pack.styleNames()
        styleLabels = styleValues.map { pack.styleLabel(it) }
        vendors = com.congge.musewrite.core.VendorPresets.load(this)
        setContentView(buildUi())
        bindValues()
        bindUiChecks()
        window.decorView.post { vendorReady = true }
        // 启动即自动探测/申请 Shizuku（与 root 自动探测一致），无需用户找探测按钮
        runCatching { probeBridge() }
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

        val title = UiKit.label(this, "设置", 22f, UiKit.INK)
        title.setTypeface(null, android.graphics.Typeface.BOLD)
        root.addView(title)

        // 状态区
        root.addView(section("状态"))
        privStatus = UiKit.label(this, "特权通道：检测中…", 13f, UiKit.SUB)
        root.addView(privStatus)
        val statusActions = LinearLayout(this)
        statusActions.orientation = LinearLayout.HORIZONTAL
        statusActions.setPadding(0, UiKit.dp(this, 6f), 0, 0)
        statusActions.addView(UiKit.button(this, "无障碍授权", true) {
            runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        })
        statusActions.addView(UiKit.spacer(this, 8f))
        statusActions.addView(UiKit.button(this, "灵动岛授权", true) { openLivePromotionSettings() })
        root.addView(statusActions)

        // 连接
        root.addView(section("连接"))
        // 厂商预设：数据来自 Chatbox 与 DSH 的厂商目录（assets/vendors.json）
        val vendorSp = spinnerField(root, "vendor_preset", "厂商预设 vendor_preset（Chatbox / DSH 收录，共 ${vendors.size} 项）", vendors.map { it.id }, vendors.map { it.name })
        vendorSp.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (bindingValues || !vendorReady) return
                applyVendorPreset(position)
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
        root.addView(UiKit.label(this, "选中厂商会自动填入 API 主机、API 路径、默认模型、思考参数格式，并切换成该厂商自己的 API Key；自定义默认全部留空。", 12f, UiKit.SUB))
        val hostInput = editField(root, "api_host", "API 主机 api_host", "例如 http://127.0.0.1:8080/v1", false)
        val pathInput = editField(root, "api_path", "API 路径 api_path", "留空自动补全 /chat/completions", false)
        val previewLabel = UiKit.label(this, "", 12f, UiKit.ACCENT)
        previewLabel.setPadding(0, UiKit.dp(this, 2f), 0, UiKit.dp(this, 4f))
        apiPreviewLabel = previewLabel
        root.addView(previewLabel)
        wireApiAutocomplete(hostInput, pathInput, previewLabel)
        val modelRow = LinearLayout(this)
        modelRow.orientation = LinearLayout.HORIZONTAL
        modelRow.gravity = Gravity.CENTER_VERTICAL
        val modelInput = editField(modelRow, "model", "模型名 model", "Qwen3.5", false, weight = true)
        modelRow.addView(UiKit.spacer(this, 8f))
        modelRow.addView(UiKit.button(this, "拉取列表", false) { fetchModels() })

        root.addView(modelRow)
        // 多 Key 列表（当前厂商）：掩码展示 + 备注 + 使用/编辑/删除；切换厂商显示该厂商自己的列表
        root.addView(UiKit.label(this, "API 密钥（当前厂商可存多把；点「使用」切换生效，密钥以掩码展示）", 12f, UiKit.SUB))
        val keyBox = LinearLayout(this)
        keyBox.orientation = LinearLayout.VERTICAL
        keyBox.setPadding(0, UiKit.dp(this, 6f), 0, 0)
        keyListBox = keyBox
        root.addView(keyBox)
        val addKeyRow = LinearLayout(this)
        addKeyRow.orientation = LinearLayout.HORIZONTAL
        addKeyRow.setPadding(0, UiKit.dp(this, 6f), 0, 0)
        addKeyRow.addView(UiKit.button(this, "＋ 添加 API 密钥", false) { editKeyDialog(null) })
        root.addView(addKeyRow)
        switchField(root, "allow_insecure_http", "允许明文 http:// 连接（不只是本机）")
        root.addView(UiKit.label(this, "说明：默认只放行 127.0.0.1 这类本机地址；模型服务在局域网其它机器上（例如 192.168.x.x）时需要打开这一项。", 12f, UiKit.SUB))
        // 测试连接属于连接配置，放在「连接」区
        val connTestRow = LinearLayout(this)
        connTestRow.orientation = LinearLayout.HORIZONTAL
        connTestRow.setPadding(0, UiKit.dp(this, 8f), 0, 0)
        connTestRow.addView(UiKit.button(this, "测试连接", false) { testConnection() })
        root.addView(connTestRow)

        // 生成
        root.addView(section("生成"))
        seekField(root, "temperature", "温度 temperature", 0, 200, 100f, "%.2f")
        seekField(root, "top_p", "核采样 top_p", 5, 100, 100f, "%.2f")
        seekField(root, "max_tokens", "单次上限 max_tokens", 32, 2048, 1f, "%.0f")
        spinnerField(root, "thinking_effort", "思考强度 thinking_effort", listOf("off", "low", "medium", "high"), listOf("关闭（默认，不思考）", "低（思考预算 1024）", "中（思考预算 4096）", "高（思考预算 8192）"))
        spinnerField(root, "thinking_api", "思考参数格式 thinking_api", listOf("auto", "qwen", "openai", "deepseek", "openrouter", "none"), listOf("自动（按模型名识别）", "Qwen3.x / Qwen3.5（enable_thinking + thinking_budget）", "OpenAI 系（reasoning_effort）", "DeepSeek（thinking；V4 加 reasoning_effort）", "OpenRouter（reasoning）", "不发送思考参数"))
        root.addView(UiKit.label(this, "默认关闭思考；低/中/高只是请求里的思考预算/强度参数，实际是否执行由模型和接口服务决定（本地代理若强制开关，以代理为准）。", 12f, UiKit.SUB))
        seekField(root, "context_chars", "上文长度 context_chars", 100, 4000, 1f, "%.0f")
        spinnerField(root, "person_view", "人称与视角（自由度 1）", CfgHints.PERSON_VALUES, CfgHints.PERSON_LABELS)
        spinnerField(root, "psych", "心理描写（自由度 2）", CfgHints.PSYCH_VALUES, CfgHints.PSYCH_LABELS)
        spinnerField(root, "style_preset", "文风（自由度 3）", styleValues, styleLabels)
        root.addView(UiKit.label(this, "三者独立：人称决定「谁在说」，心理决定「能不能写心里想什么」，文风决定「句子长什么样」。选「自动」表示跟着文风预设走。", 12f, UiKit.SUB))
        val autoStyle = LinearLayout(this)
        autoStyle.orientation = LinearLayout.HORIZONTAL
        autoStyle.addView(UiKit.button(this, "用我的文章自动选风格", false) {
            runCatching {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    putExtra(
                        Intent.EXTRA_MIME_TYPES,
                        arrayOf(
                            "text/*",
                            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                            "application/msword",
                            "application/octet-stream"
                        )
                    )
                }
                startActivityForResult(intent, REQ_STYLE)
            }.onFailure { toast("打不开文件选择器：" + (it.message ?: "")) }
        })
        root.addView(autoStyle)
        root.addView(UiKit.label(this, "选一篇你自己写的小说/片段：支持 txt / md / .docx（Word 另存为 docx 即可；老的 .doc 请先另存）。", 12f, UiKit.SUB))
        editField(root, "system_extra", "个人偏好 system_extra（≤200 字，中文）", "例如：句子再冷一点", false)
        seekField(root, "min_chars", "候选最短 min_chars", 4, 200, 1f, "%.0f")
        seekField(root, "max_chars", "候选最长 max_chars", 20, 600, 1f, "%.0f")
        switchField(root, "dedupe", "候选去重 dedupe")
        val readOnly = UiKit.label(this, "候选条数 candidate_count = 3（只读，契约不变量 I1）", 12f, UiKit.SUB)
        readOnly.setPadding(0, UiKit.dp(this, 2f), 0, 0)
        root.addView(readOnly)

        root.addView(section("图片识别（视觉模型 OCR）"))
        switchField(root, "vision_enabled", "启用图片识别通道（截图会发送到下面配置的 Vision API）")
        // vendors 已含 custom 项，直接完整复用，避免重复/漏项；与主模型共用同一份厂商目录
        val visionPresetNames = vendors.map { if (it.id == "custom") "自定义 / 未选择预设" else it.name }
        visionVendorIds = vendors.map { it.id }
        root.addView(UiKit.label(this, "图片识别厂商预设（完整 ${vendors.size} 项，与主模型共用 Chatbox / DSH 厂商目录；选中自动填 Host、路径和视觉模型）", 12f, UiKit.SUB))
        val visionPresetSp = Spinner(this)
        visionPresetSp.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, visionPresetNames).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        visionPresetSp.setPadding(0, UiKit.dp(this, 4f), 0, UiKit.dp(this, 4f))
        root.addView(visionPresetSp)
        visionVendorSp = visionPresetSp
        visionPresetSp.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (bindingValues || !vendorReady) return
                applyVisionVendorPreset(position)
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
        root.addView(UiKit.label(this, "选中后会自动填入 Vision 主机、路径和该厂商的视觉模型；也可在下面手动修改，或点「拉取列表」从接口读取真实模型。", 12f, UiKit.SUB))
        editField(root, "vision_api_host", "Vision API 主机 vision_api_host", "例如 https://api.openai.com/v1", false)
        editField(root, "vision_api_path", "Vision API 路径 vision_api_path", "留空自动补 /chat/completions", false)
        editField(root, "vision_api_key", "Vision API 密钥 vision_api_key", "留空自动复用已保存的 GLM API 密钥", false, password = true)
        val visionModelRow = LinearLayout(this)
        visionModelRow.orientation = LinearLayout.HORIZONTAL
        visionModelRow.gravity = Gravity.CENTER_VERTICAL
        val visionModelInput = editField(visionModelRow, "vision_model", "视觉模型 vision_model", "例如 glm-5v-turbo / gpt-4o-mini", false, weight = true)
        visionModelRow.addView(UiKit.spacer(this, 8f))
        visionModelRow.addView(UiKit.button(this, "拉取列表", false) { fetchVisionModels() })
        root.addView(visionModelRow)
        root.addView(UiKit.label(this, "仅在「从哪儿取上文」选 vision、或自动顺序轮到 vision 且已开启时才会截图上传；会先隐藏 MuseWrite 自己的悬浮窗。Android 11+ 用无障碍截图，FLAG_SECURE 页面会被系统拦下并自动回退其他来源。", 12f, UiKit.SUB))

        // 回填
        root.addView(section("回填"))
        switchField(root, "insert_append_at_cursor", "插在光标处（关掉 = 追加到文末）")
        val modeInfo = UiKit.label(this, "回填方式 insert_mode = accessibility_set_text（失败自动退剪贴板 + 长按粘贴）", 12f, UiKit.SUB)
        root.addView(modeInfo)

        // 触发
        root.addView(section("触发"))
        spinnerField(root, "float_ball_tap_action", "点按悬浮球", listOf("generate", "panel"), listOf("直接生成三条", "只展开面板"))
        spinnerField(root, "float_ball_long_press_action", "长按悬浮球",
            listOf("custom_prompt", "style_picker"), listOf("弹自定义提示", "只换风格"))
        // 入口多选：只选「用哪些入口」，不用逐项配按钮
        root.addView(section("悬浮入口（可多选）"))
        root.addView(UiKit.label(this, "只选要用哪几种入口，可同时开多个。悬浮窗 = 悬浮球 + 候选面板；灵动岛 = 顶部胶囊（点按生成、长按设置）；通知栏 = 常驻通知上的生成/换文风/面板/设置按钮（安卓自带能力，不需要 Shizuku）。", 12f, UiKit.SUB))
        checkField(root, "float_ball_enabled", "悬浮窗（悬浮球 + 候选面板）")
        checkField(root, "ui_island_enabled", "灵动岛（顶部胶囊）")
        checkField(root, "notification_enabled", "通知栏（常驻通知与快捷按钮）")

        root.addView(section("续写取材"))
        spinnerField(
            root, "context_source", "从哪儿取上文",
            listOf("auto", "accessibility", "screen", "clipboard", "file", "vision"),
            listOf(
                "自动：按下方优先级顺序依次尝试",
                "只要输入框（无障碍读光标前正文）",
                "只要屏幕文字（无障碍整屏识别）",
                "只要剪贴板（先复制再点悬浮球）",
                "只要文件（设置里选的那个文件）",
                "只要图片识别（截图交给视觉模型 OCR）"
            )
        )
        editField(root, "context_order", "取材优先级 context_order",
            "input,screen,clipboard,file,vision（逗号分隔，越前越优先）", false)
        val ctxRow = LinearLayout(this)
        ctxRow.orientation = LinearLayout.HORIZONTAL
        ctxRow.addView(UiKit.button(this, "选一个文件当上文", false) {
            runCatching {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/*", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "application/octet-stream"))
                }
                startActivityForResult(intent, REQ_CTX_FILE)
            }.onFailure { toast("打不开文件选择器：" + (it.message ?: "")) }
        })
        ctxRow.addView(UiKit.spacer(this, 8f))
        ctxRow.addView(UiKit.button(this, "清除", false) {
            MwConfigStore.prefs(this).edit().remove("context_file_uri").apply()
            toast("已清除，改回自动读取无障碍/剪贴板")
        })
        root.addView(ctxRow)
        val cur = MwConfigStore.prefs(this).getString("context_file_uri", "").orEmpty()
        root.addView(UiKit.label(this,
            if (cur.isBlank()) "当前：自动（无障碍读不到时试剪贴板）" else "当前：文件 " + cur.takeLast(40),
            12f, UiKit.SUB))
        root.addView(UiKit.label(this, "编辑器（如 MT 文本编辑器）不把正文暴露给无障碍时，指定这个 txt/docx，续写就取它末尾当上文。", 12f, UiKit.SUB))

        val ctxViewRow = LinearLayout(this)
        ctxViewRow.orientation = LinearLayout.HORIZONTAL
        ctxViewRow.setPadding(0, UiKit.dp(this, 10f), 0, 0)
        ctxViewRow.addView(UiKit.button(this, "查看获取到的上下文 / 查错结果", false) {
            startActivity(Intent(this, ContextReviewActivity::class.java))
        })
        root.addView(ctxViewRow)
        root.addView(UiKit.label(
            this,
            "打开后显示最近一次取到的上文，以及查错结果：红色=错字/用字，紫色=逻辑/矛盾；也可在界面里点「重新查错」。",
            12f,
            UiKit.SUB,
        ))

        // 操作按钮放在整个设置页最底部，改完图片识别等下面字段后顺手就能保存
        val save = LinearLayout(this)
        save.orientation = LinearLayout.HORIZONTAL
        save.setPadding(0, UiKit.dp(this, 18f), 0, 0)
        save.addView(UiKit.button(this, "保存", true) { saveAndExit() })
        save.addView(UiKit.spacer(this, 8f))
        save.addView(UiKit.button(this, "恢复默认", false) { resetToDefault() })
        root.addView(save)

        val io = LinearLayout(this)
        io.orientation = LinearLayout.HORIZONTAL
        io.setPadding(0, UiKit.dp(this, 8f), 0, 0)
        io.addView(UiKit.button(this, "导出配置", false) { exportConfig() })
        io.addView(UiKit.spacer(this, 8f))
        io.addView(UiKit.button(this, "导入配置", false) { importConfig() })
        root.addView(io)

        val foot = UiKit.label(this, "配置字段与 PC 端完全同名，导出的 config.json 可直接互拷。", 12f, UiKit.SUB)
        foot.setPadding(0, UiKit.dp(this, 12f), 0, UiKit.dp(this, 24f))
        root.addView(foot)

        probeBridge()
        return scroll
    }

    private fun section(text: String): TextView {
        val t = UiKit.label(this, text, 15f, UiKit.ACCENT)
        t.setPadding(0, UiKit.dp(this, 18f), 0, UiKit.dp(this, 6f))
        return t
    }

    private fun inputField(hint: String, numeric: Boolean, password: Boolean = false): EditText {
        val e = EditText(this)
        e.hint = hint
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        e.setTextColor(UiKit.INK)
        e.setHintTextColor(UiKit.SUB)
        e.background = UiKit.round(UiKit.CARD, 10f, UiKit.STROKE, 1f)
        e.setPadding(UiKit.dp(this, 10f), UiKit.dp(this, 8f), UiKit.dp(this, 10f), UiKit.dp(this, 8f))
        var type = InputType.TYPE_CLASS_TEXT
        if (numeric) type = InputType.TYPE_CLASS_NUMBER
        if (password) type = type or InputType.TYPE_TEXT_VARIATION_PASSWORD
        e.inputType = type
        val lp = LinearLayout.LayoutParams(
            if (numeric) LinearLayout.LayoutParams.MATCH_PARENT else LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        lp.topMargin = UiKit.dp(this, 6f)
        e.layoutParams = lp
        return e
    }

    private fun editField(
        parent: LinearLayout,
        key: String,
        label: String,
        hint: String,
        numeric: Boolean,
        password: Boolean = false,
        weight: Boolean = false,
    ): EditText {
        val cap = UiKit.label(this, label, 12f, UiKit.SUB)
        cap.setPadding(0, UiKit.dp(this, 10f), 0, 0)
        parent.addView(cap)
        val e = inputField(hint, numeric, password)
        if (weight) e.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        parent.addView(e)
        edits[key] = e
        return e
    }

    private fun checkField(parent: LinearLayout, key: String, label: String) {
        val cb = CheckBox(this)
        cb.text = label
        cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        cb.setTextColor(UiKit.INK)
        cb.setPadding(0, UiKit.dp(this, 4f), 0, UiKit.dp(this, 2f))
        cb.isChecked = getSharedPreferences("musewrite_ui", MODE_PRIVATE).getBoolean(key, uiDefaults[key] ?: true)
        parent.addView(cb)
        uiChecks[key] = cb
    }

    private fun bindUiChecks() {
        val sp = getSharedPreferences("musewrite_ui", MODE_PRIVATE)
        for ((key, cb) in uiChecks) {
            cb.isChecked = when (key) {
                "float_ball_enabled", "notification_enabled" -> cfg.bool(key)
                else -> sp.getBoolean(key, uiDefaults[key] ?: true)
            }
        }
    }

    private fun saveUiChecks() {
        val e = getSharedPreferences("musewrite_ui", MODE_PRIVATE).edit()
        for ((key, cb) in uiChecks) {
            if (key == "float_ball_enabled" || key == "notification_enabled") continue
            e.putBoolean(key, cb.isChecked)
        }
        e.apply()
    }

    private fun resetUiChecks() {
        val e = getSharedPreferences("musewrite_ui", MODE_PRIVATE).edit()
        for ((key, def) in uiDefaults) e.putBoolean(key, def)
        e.apply()
        bindUiChecks()
    }

    private fun switchField(parent: LinearLayout, key: String, label: String) {
        val s = Switch(this)
        s.text = label
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        s.setTextColor(UiKit.INK)
        s.setPadding(0, UiKit.dp(this, 6f), 0, UiKit.dp(this, 2f))
        parent.addView(s)
        switches[key] = s
    }

    private fun spinnerField(parent: LinearLayout, key: String, label: String, values: List<String>, labels: List<String>): Spinner {
        val cap = UiKit.label(this, label, 12f, UiKit.SUB)
        cap.setPadding(0, UiKit.dp(this, 10f), 0, 0)
        parent.addView(cap)
        val sp = Spinner(this)
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        sp.adapter = adapter
        sp.tag = values
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.topMargin = UiKit.dp(this, 4f)
        sp.layoutParams = lp
        parent.addView(sp)
        spinners[key] = sp
        return sp
    }

    private data class KeyDraft(val key: String, val remark: String, val active: Boolean)

    /** 当前厂商的 Key 列表：掩码 Key | 备注 | 使用/当前 | 编辑 | 删除（参考 DeepSeek 开放平台密钥列表）。 */
    private fun renderKeyRows() {
        val box = keyListBox ?: return
        box.removeAllViews()
        val vid = lastVendorId
        val list = com.congge.musewrite.core.KeyVault.entries(apiKeyVault, vid)
        if (list.isEmpty()) {
            box.addView(UiKit.label(this, "还没有 API Key，点下面「添加 API 密钥」。", 12f, UiKit.SUB))
            return
        }
        for ((idx, e) in list.withIndex()) {
            val card = LinearLayout(this)
            card.orientation = LinearLayout.VERTICAL
            card.setPadding(UiKit.dp(this, 10f), UiKit.dp(this, 8f), UiKit.dp(this, 10f), UiKit.dp(this, 8f))
            card.background = UiKit.round(UiKit.CARD, 10f, UiKit.STROKE, 1f)
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.bottomMargin = UiKit.dp(this, 6f)
            card.layoutParams = lp
            val top = LinearLayout(this); top.orientation = LinearLayout.HORIZONTAL; top.gravity = Gravity.CENTER_VERTICAL
            val masked = UiKit.label(this, com.congge.musewrite.core.KeyVault.mask(e.key), 14f, UiKit.INK)
            top.addView(masked, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (e.active) top.addView(UiKit.label(this, "● 当前使用", 12f, UiKit.ACCENT))
            else top.addView(UiKit.button(this, "使用", false) { setActiveKey(idx) })
            card.addView(top)
            val remark = UiKit.label(this, "备注：" + com.congge.musewrite.core.KeyVault.displayRemark(e.remark), 12f, UiKit.SUB)
            remark.setPadding(0, UiKit.dp(this, 4f), 0, UiKit.dp(this, 4f))
            card.addView(remark)
            val btns = LinearLayout(this); btns.orientation = LinearLayout.HORIZONTAL
            btns.addView(UiKit.button(this, "编辑", false) { editKeyDialog(idx) })
            btns.addView(UiKit.spacer(this, 8f))
            btns.addView(UiKit.button(this, "删除", false) { deleteKeyDialog(idx) })
            card.addView(btns)
            box.addView(card)
        }
    }

    private fun setActiveKey(index: Int) {
        val vid = lastVendorId
        val list = com.congge.musewrite.core.KeyVault.entries(apiKeyVault, vid)
        val updated = list.mapIndexed { i, e -> e.copy(active = i == index) }.toMutableList()
        com.congge.musewrite.core.KeyVault.save(apiKeyVault, vid, updated)
        renderKeyRows()
    }

    private fun editKeyDialog(index: Int?) {
        val vid = lastVendorId
        val list = com.congge.musewrite.core.KeyVault.entries(apiKeyVault, vid).toMutableList()
        val existing = if (index != null) list.getOrNull(index) else null
        val box = LinearLayout(this); box.orientation = LinearLayout.VERTICAL
        val pad = UiKit.dp(this, 20f); box.setPadding(pad, UiKit.dp(this, 8f), pad, 0)
        val keyInput = EditText(this).apply {
            hint = "API Key（完整粘贴，保存后只显示掩码）"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setText(existing?.key ?: "")
        }
        box.addView(UiKit.label(this, "API Key", 12f, UiKit.SUB)); box.addView(keyInput)
        val remarkInput = EditText(this).apply {
            hint = "备注，例如：默认项目 / 小号 / 备用"
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            setText(existing?.remark ?: "")
        }
        val rmLabel = UiKit.label(this, "备注", 12f, UiKit.SUB); rmLabel.setPadding(0, UiKit.dp(this, 10f), 0, 0)
        box.addView(rmLabel); box.addView(remarkInput)
        val dlg = AlertDialog.Builder(this).setTitle(if (index == null) "添加 API 密钥" else "编辑 API 密钥")
            .setView(box).setPositiveButton("保存", null).setNegativeButton("取消", null).create()
        dlg.show()
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val k = keyInput.text?.toString()?.trim().orEmpty()
            val r = remarkInput.text?.toString()?.trim().orEmpty()
            if (k.isEmpty()) { toast("请填写 API Key"); return@setOnClickListener }
            if (index == null) {
                val hasActive = list.any { it.active }
                list.add(com.congge.musewrite.core.ApiKeyEntry(k, r, !hasActive))
            } else if (existing != null) {
                list[index] = com.congge.musewrite.core.ApiKeyEntry(k, r, existing.active)
            }
            com.congge.musewrite.core.KeyVault.save(apiKeyVault, vid, list)
            renderKeyRows(); dlg.dismiss()
        }
    }

    private fun deleteKeyDialog(index: Int) {
        val vid = lastVendorId
        val list = com.congge.musewrite.core.KeyVault.entries(apiKeyVault, vid).toMutableList()
        val e = list.getOrNull(index) ?: return
        AlertDialog.Builder(this).setTitle("删除 API 密钥")
            .setMessage("确定删除 " + com.congge.musewrite.core.KeyVault.mask(e.key) + "（" + com.congge.musewrite.core.KeyVault.displayRemark(e.remark) + "）？")
            .setPositiveButton("删除") { _, _ ->
                list.removeAt(index)
                if (list.isNotEmpty() && list.none { it.active }) list[0] = list[0].copy(active = true)
                com.congge.musewrite.core.KeyVault.save(apiKeyVault, vid, list)
                renderKeyRows()
            }.setNegativeButton("取消", null).show()
    }

    private fun wireApiAutocomplete(hostInput: EditText, pathInput: EditText, preview: TextView) {
        fun refresh() {
            if (updatingApi) return
            val rawH = hostInput.text?.toString() ?: ""
            val rawP = pathInput.text?.toString() ?: ""
            val normalized = com.congge.musewrite.core.ApiUrl.normalize(rawH, rawP)
            if (normalized.first != rawH || normalized.second != rawP) {
                updatingApi = true
                try {
                    if (normalized.first != rawH) {
                        val sel = hostInput.selectionStart.coerceAtLeast(0)
                        hostInput.setText(normalized.first)
                        hostInput.setSelection(sel.coerceIn(0, normalized.first.length))
                    }
                    if (normalized.second != rawP) {
                        val sel = pathInput.selectionStart.coerceAtLeast(0)
                        pathInput.setText(normalized.second)
                        pathInput.setSelection(sel.coerceIn(0, normalized.second.length))
                    }
                } finally { updatingApi = false }
            }
            val full = com.congge.musewrite.core.ApiUrl.compose(normalized.first, normalized.second)
            preview.text = if (full.isBlank()) "预览：（填写 API 主机后自动补全 /chat/completions）" else "预览：$full"
        }
        val watcher = object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) {
                if (bindingValues || updatingApi) return
                refresh()
            }
        }
        hostInput.addTextChangedListener(watcher)
        pathInput.addTextChangedListener(watcher)
        preview.tag = "apiPreview"
    }

    private fun applyVendorPreset(position: Int) {
        val v = vendors.getOrNull(position) ?: return
        // Spinner 首次布局/打开设置时会对当前项自动回调一次：同一个厂商不重复应用，否则自定义会把已保存的 API 主机/路径清空
        if (v.id == lastVendorId) return
        // 密钥池已按厂商独立存放；这里只切换当前厂商并刷新密钥列表
        val newId = v.id
        lastVendorId = newId
        renderKeyRows()
        updatingApi = true
        try {
            if (v.id == "custom") {
                edits["api_host"]?.setText("")
                edits["api_path"]?.setText("")
                val idx0 = com.congge.musewrite.core.Thinking.APIS.indexOf("auto")
                if (idx0 >= 0) spinners["thinking_api"]?.setSelection(idx0)
            } else {
                if (v.apiHost.isNotBlank()) edits["api_host"]?.setText(v.apiHost)
                edits["api_path"]?.setText(v.apiPath.ifBlank { com.congge.musewrite.core.ApiUrl.DEFAULT_PATH })
                if (v.models.isNotEmpty()) edits["model"]?.setText(v.models.first())
                val idx = com.congge.musewrite.core.Thinking.APIS.indexOf(v.thinkingApi)
                if (idx >= 0) spinners["thinking_api"]?.setSelection(idx)
            }
        } finally { updatingApi = false }
        // 手动刷新预览
        val full2 = com.congge.musewrite.core.ApiUrl.compose(edits["api_host"]?.text?.toString(), edits["api_path"]?.text?.toString())
        apiPreviewLabel?.text = if (full2.isBlank()) "预览：（填写 API 主机后自动补全 /chat/completions）" else "预览：$full2"
        // 不弹底部 toast：选完厂商看输入框与密钥列表变化即可
    }

    private fun seekField(parent: LinearLayout, key: String, label: String, min: Int, max: Int, scale: Float, fmt: String) {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(0, UiKit.dp(this, 10f), 0, 0)
        val cap = UiKit.label(this, label, 12f, UiKit.SUB)
        row.addView(cap, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        // 数值输入框：和滑块双向同步，可直接键入精确数值；范围仍限制在 min..max
        val input = EditText(this)
        input.inputType = if (fmt.contains(".")) (InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL) else InputType.TYPE_CLASS_NUMBER
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        input.setTextColor(UiKit.ACCENT)
        input.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        input.setPadding(UiKit.dp(this, 4f), 0, UiKit.dp(this, 4f), 0)
        input.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        row.addView(input, LinearLayout.LayoutParams(UiKit.dp(this, 86f), LinearLayout.LayoutParams.WRAP_CONTENT))
        parent.addView(row)
        val bar = SeekBar(this)
        bar.max = max - min
        bar.tag = intArrayOf(min, max)
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        bar.layoutParams = lp
        parent.addView(bar)
        bars[key] = bar to input

        fun render(rawScaled: Int) {
            val clamped = rawScaled.coerceIn(min, max)
            input.setText(String.format(java.util.Locale.US, fmt, clamped.toFloat() / scale))
        }
        fun commitInput() {
            val typed = input.text?.toString()?.trim()?.toDoubleOrNull()
            if (typed == null) { render(min + bar.progress); return }
            val scaled = (typed * scale).coerceIn(min.toDouble(), max.toDouble()).toInt()
            val p = (scaled - min).coerceIn(0, max - min)
            if (bar.progress != p) bar.progress = p else render(scaled)
            input.setSelection(input.text?.length ?: 0)
        }
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val scaled = min + progress
                if (!input.hasFocus()) render(scaled)
                else if (fromUser) render(scaled)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        input.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) commitInput() }
        input.setOnEditorActionListener { _, _, _ -> commitInput(); input.clearFocus(); true }
    }

    private val bars = LinkedHashMap<String, Pair<SeekBar, EditText>>()

    private fun bindValues() {
        cfg = MwConfigStore.load(this)
        bindingValues = true
        for ((key, e) in edits) {
            e.setText(cfg.str(key))
        }
        for ((key, s) in switches) {
            s.isChecked = cfg.bool(key)
        }
        try {
            for ((key, sp) in spinners) {
                val values = (sp.tag as List<*>)?.map { it.toString() } ?: emptyList()
                val idx = values.indexOf(cfg.str(key)).let { if (it < 0) 0 else it }
                sp.setSelection(idx)
            }
            for ((key, pair) in bars) {
                val bar = pair.first
                val input = pair.second
                val min = (bar.tag as IntArray)[0]
                val max = (bar.tag as IntArray)[1]
                val scale = if (key == "temperature" || key == "top_p") 100f else 1f
                val current = if (key == "temperature" || key == "top_p") cfg.float(key) else cfg.int(key).toFloat()
                val scaled = (current * scale).toInt().coerceIn(min, max)
                bar.progress = scaled - min
                val fmt = if (key == "temperature" || key == "top_p") "%.2f" else "%.0f"
                input.setText(String.format(java.util.Locale.US, fmt, current))
            }
        } finally { bindingValues = false }
        apiPreviewLabel?.text = com.congge.musewrite.core.ApiUrl.compose(cfg.str("api_host"), cfg.str("api_path")).let {
            if (it.isBlank()) "预览：（填写 API 主机后自动补全 /chat/completions）" else "预览：$it"
        }
        lastVendorId = cfg.str("vendor_preset").ifBlank { "custom" }
        renderKeyRows()
        visionVendorSp?.let { sp ->
            val host = cfg.str("vision_api_host").trim().trimEnd('/')
            val path = cfg.str("vision_api_path").trim()
            var idx = 0
            if (host.isNotBlank()) {
                for (i in 1 until visionVendorIds.size) {
                    val v = vendors.firstOrNull { it.id == visionVendorIds[i] } ?: continue
                    if (v.apiHost.trimEnd('/') == host && (path.isBlank() || v.apiPath == path)) { idx = i; break }
                }
                if (idx == 0) {
                    for (i in 1 until visionVendorIds.size) {
                        val v = vendors.firstOrNull { it.id == visionVendorIds[i] } ?: continue
                        if (v.apiHost.trimEnd('/') == host) { idx = i; break }
                    }
                }
            }
            sp.setSelection(idx)
        }
    }

    private fun pickVisionModel(models: List<String>): String {
        val signals = listOf("vision", "-vl", "vl-", "4o", "omni", "5v", "4v", "3v", "2v")
        return models.firstOrNull { m -> val l = m.lowercase(); signals.any { l.contains(it) } }
            ?: models.firstOrNull().orEmpty()
    }

    private fun applyVisionVendorPreset(position: Int) {
        if (bindingValues || !vendorReady) return
        val id = visionVendorIds.getOrNull(position) ?: return
        if (id == "custom") {
            edits["vision_api_host"]?.setText("")
            edits["vision_api_path"]?.setText("")
            edits["vision_model"]?.setText("")
            return
        }
        val v = vendors.firstOrNull { it.id == id } ?: return
        edits["vision_api_host"]?.setText(v.apiHost)
        edits["vision_api_path"]?.setText(v.apiPath.ifBlank { com.congge.musewrite.core.ApiUrl.DEFAULT_PATH })
        val vm = pickVisionModel(v.models)
        if (vm.isNotBlank()) edits["vision_model"]?.setText(vm)
    }

    private fun collect(cfg: MwConfig) {
        for ((key, e) in edits) cfg.put(key, e.text?.toString()?.trim() ?: "")
        for ((key, s) in switches) cfg.put(key, s.isChecked)
        for ((key, sp) in spinners) {
            val values = (sp.tag as? List<*>)?.map { it.toString() } ?: emptyList()
            val i = sp.selectedItemPosition.coerceIn(0, values.size - 1)
            if (values.isNotEmpty()) cfg.put(key, values[i])
        }
        for ((key, pair) in bars) {
            val bar = pair.first
            val input = pair.second
            val min = (bar.tag as IntArray)[0]
            val max = (bar.tag as IntArray)[1]
            val scale = if (key == "temperature" || key == "top_p") 100f else 1f
            // 优先采用输入框里的精确数值（滑块只作快捷拖动），并夹到允许范围
            val scaled = input.text?.toString()?.trim()?.toDoubleOrNull()?.let { typed ->
                (typed * scale).coerceIn(min.toDouble(), max.toDouble()).toInt()
            }
                ?: if (key == "temperature" || key == "top_p") cfg.float(key).times(scale).toInt() else cfg.int(key)
            val s = scaled.coerceIn(min, max)
            if (key == "temperature" || key == "top_p") cfg.put(key, s.toFloat() / scale) else cfg.put(key, s)
        }
        // API 主机 + 路径：自动补全并同步完整 endpoint
        var host = edits["api_host"]?.text?.toString()?.trim().orEmpty()
        var path = edits["api_path"]?.text?.toString()?.trim().orEmpty()
        if (host.contains("/chat/completions")) { val sp = com.congge.musewrite.core.ApiUrl.split(host); host = sp.first; path = sp.second }
        if (host.isNotEmpty() && path.isEmpty()) path = com.congge.musewrite.core.ApiUrl.DEFAULT_PATH
        if (path.isNotEmpty() && !path.startsWith("/")) path = "/$path"
        cfg.put("api_host", host); cfg.put("api_path", path)
        cfg.put("endpoint", com.congge.musewrite.core.ApiUrl.compose(host, path))
        // 多 Key：池里已按厂商隔离保存；api_key 始终取当前厂商标为「当前使用」的那一把
        val vid = cfg.str("vendor_preset").ifBlank { "custom" }
        val listNow = com.congge.musewrite.core.KeyVault.entries(apiKeyVault, vid)
        val picked = listNow.firstOrNull { it.active } ?: listNow.firstOrNull()
        if (picked != null && listNow.none { it.active }) {
            val fixed = listNow.mapIndexed { i, e -> e.copy(active = i == 0) }
            com.congge.musewrite.core.KeyVault.save(apiKeyVault, vid, fixed)
            cfg.put("api_key", picked.key)
        } else cfg.put("api_key", picked?.key ?: "")
        cfg.put("api_key_by_vendor", apiKeyVault.toString())
        cfg.put("candidate_count", 3)
        cfg.put("schema_version", 1)
    }

    private fun saveAndExit() {
        val next = cfg.copyOf()
        collect(next)
        uiChecks["float_ball_enabled"]?.let { next.put("float_ball_enabled", it.isChecked) }
        uiChecks["notification_enabled"]?.let { next.put("notification_enabled", it.isChecked) }
        val error = ConfigValidator.validate(next)
        if (error != null) {
            toast(MwErrors.zh(error))
            return
        }
        MwConfigStore.save(this, next)
        cfg = next
        saveUiChecks()
        // 让悬浮服务立刻重载：灵动岛显示/隐藏、通知栏按钮增减即时生效
        runCatching { FloatBallService.start(this) }
        toast("已保存")
        finish()
    }

    private fun resetToDefault() {
        MwConfigStore.save(this, MwConfig.default())
        cfg = MwConfigStore.load(this)
        bindValues()
        resetUiChecks()
        runCatching { FloatBallService.start(this) }
        toast("已恢复默认值")
    }

    private fun testConnection() {
        val next = cfg.copyOf()
        collect(next)
        val error = ConfigValidator.validate(next)
        if (error != null) {
            toast(MwErrors.zh(error))
            return
        }
        toast("正在连接…")
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val client = HttpLlmClient(this@SettingsActivity, next, MwLog(this@SettingsActivity, next))
                    client.chat("你好", "回复 ok 两个字符", 0.1f, 8)
                }
            }
            result.onSuccess { toast("连接成功：" + it.take(40)) }
                .onFailure { e ->
                    val code = (e as? com.congge.musewrite.core.LlmException)?.code ?: "MW-E999"
                    toast(MwErrors.zh(code, mapOf("endpoint" to next.str("endpoint"))))
                }
        }
    }

    private fun showModels(models: List<String>) {
        AlertDialog.Builder(this@SettingsActivity)
            .setTitle("选择模型")
            .setItems(models.toTypedArray()) { _, which ->
                edits["model"]?.setText(models[which])
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showVisionModels(models: List<String>) {
        AlertDialog.Builder(this@SettingsActivity)
            .setTitle("选择视觉模型")
            .setItems(models.toTypedArray()) { _, which ->
                edits["vision_model"]?.setText(models[which])
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun fetchVisionModels() {
        val next = cfg.copyOf()
        collect(next)
        if (next.str("vision_api_host").trim().isBlank()) {
            toast("先填 Vision API 主机")
            return
        }
        scope.launch {
            var failure: String? = null
            val models = withContext(Dispatchers.IO) {
                runCatching {
                    com.congge.musewrite.core.VisionClient(next, MwLog(this@SettingsActivity, next)).listModels()
                }.onFailure { failure = it.message ?: it.javaClass.simpleName }.getOrDefault(emptyList())
            }
            if (models.isEmpty()) {
                toast(if (failure == null) "接口没返回任何模型，可直接手填模型名" else "取视觉模型列表失败：" + failure)
                return@launch
            }
            showVisionModels(models)
        }
    }

    /** 只做一件事：拿当前地址打一次 /v1/models，把真实结果说出来，排障用。 */
    private fun showLogsDialog() {
        val text = com.congge.musewrite.core.LogViewer.readTail(this)
        val tv = TextView(this).apply {
            this.text = text
            textSize = 11f
            setTextIsSelectable(true)
            setPadding(24, 16, 24, 16)
        }
        AlertDialog.Builder(this)
            .setTitle("日志（最近 " + text.lineSequence().count() + " 行）")
            .setView(ScrollView(this).apply { addView(tv) })
            .setPositiveButton("导出") { _, _ ->
                runCatching {
                    val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TITLE, "musewrite-log.txt")
                    }
                    startActivityForResult(intent, REQ_EXPORT_LOG)
                }.onFailure { toast("打不开保存对话框：" + (it.message ?: "")) }
            }
            .setNegativeButton("关闭", null)
            .show()
    }


    private fun checkUpdateNow() {
        val next = cfg.copyOf()
        scope.launch {
            toast("正在检查…")
            val result = withContext(Dispatchers.IO) {
                runCatching { com.congge.musewrite.core.UpdateChecker.checkResult(this@SettingsActivity, MwLog(this@SettingsActivity, next)) }
                    .getOrElse { e -> com.congge.musewrite.core.UpdateChecker.CheckResult.Failed(
                        com.congge.musewrite.core.UpdateChecker.currentVersion(this@SettingsActivity),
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
            AlertDialog.Builder(this@SettingsActivity)
                .setTitle("有新版本 v" + info.version)
                .setMessage(info.notes)
                .setPositiveButton("立即更新") { _, _ -> autoUpdate(info) }
                .setNeutralButton("打开下载页") { _, _ ->
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(info.pageUrl))) }
                }
                .setNegativeButton("以后再说", null)
                .show()
        }
    }


    /** 点「立即更新」：后台下载 APK → 拉起系统安装器。 */
    private fun autoUpdate(info: com.congge.musewrite.core.UpdateChecker.Info) {
        if (info.apkUrl.isBlank()) {
            toast("这次发布没有 APK 附件，改用浏览器打开下载页")
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(info.pageUrl))) }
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
                com.congge.musewrite.core.Updater.download(this@SettingsActivity, info.apkUrl, info.version) { pct ->
                    runOnUiThread { runCatching { bar.progress = pct } }
                }
            }
            runCatching { bar.dismiss() }
            if (apk == null) {
                toast("下载失败，可以点「打开下载页」手动下载")
                return@launch
            }
            toast("下载完成，正在打开安装界面…")
            if (!com.congge.musewrite.core.Updater.install(this@SettingsActivity, apk)) {
                toast("系统没有可用的安装器，请允许「安装未知应用」后重试")
            }
        }
    }

    private fun testModelsEndpoint() {
        val next = cfg.copyOf()
        collect(next)
        scope.launch {
            val msg = withContext(Dispatchers.IO) {
                runCatching {
                    val u = java.net.URI(next.str("endpoint"))
                    val host = u.host ?: return@runCatching "地址解析失败"
                    val port = if (u.port > 0) u.port else if (u.scheme == "https") 443 else 80
                    val base = (u.scheme ?: "http") + "://" + host + ":" + port
                    val models = EndpointProbe.tryModels(base, MwConfigStore.apiKey(next), MwLog(this@SettingsActivity, next))
                    if (models == null) "打不通或非 2xx：$base/v1/models" else "OK：$base 模型=" + models.joinToString(",")
                }.getOrElse { it.message ?: it.javaClass.simpleName }
            }
            toast(msg)
        }
    }

    private fun probeEndpoint() {
        val next = cfg.copyOf()
        collect(next)
        scope.launch {
            val found = withContext(Dispatchers.IO) {
                runCatching {
                    EndpointProbe.probe(this@SettingsActivity, MwConfigStore.apiKey(next), MwLog(this@SettingsActivity, next))
                }.getOrNull()
            }
            if (found == null) {
                toast("扫描了本机网段和 8080/8081/80，没找到可用的模型服务")
                return@launch
            }
            edits["api_host"]?.setText(found.base + "/v1"); edits["api_path"]?.setText("/chat/completions"); apiPreviewLabel?.text = "预览：" + found.base + "/v1/chat/completions"
            toast("已填好 " + found.base)
            showModels(found.models)
        }
    }

    private fun fetchModels() {
        val next = cfg.copyOf()
        collect(next)
        val error = ConfigValidator.validate(next)
        if (error != null) {
            toast(MwErrors.zh(error))
            return
        }
        scope.launch {
            var failure: String? = null
            val models = withContext(Dispatchers.IO) {
                runCatching {
                    HttpLlmClient(this@SettingsActivity, next, MwLog(this@SettingsActivity, next)).listModels()
                }.onFailure { e ->
                    failure = if (e is LlmException) {
                        val s = if (e.httpStatus > 0) "（HTTP " + e.httpStatus + "）" else ""
                        MwErrors.zh(e.code, e.vars) + s
                    } else {
                        e.message ?: e.javaClass.simpleName
                    }
                }.getOrDefault(emptyList())
            }
            if (models.isEmpty()) {
                // 自动兜底：换网段/换网卡后老地址失效，直接扫一遍本机网段。
                val found = withContext(Dispatchers.IO) {
                    runCatching {
                        EndpointProbe.probe(this@SettingsActivity, MwConfigStore.apiKey(next), MwLog(this@SettingsActivity, next))
                    }.getOrNull()
                }
                if (found != null && found.models.isNotEmpty()) {
                    edits["api_host"]?.setText(found.base + "/v1"); edits["api_path"]?.setText("/chat/completions"); apiPreviewLabel?.text = "预览：" + found.base + "/v1/chat/completions"
                    toast("已自动改用 " + found.base + "，点「拉取列表」确认")
                    showModels(found.models)
                    return@launch
                }
                val why = failure
                toast(if (why == null) "接口没返回任何模型，可直接手填模型名" else "取模型列表失败：" + why)
                return@launch
            }
            showModels(models)

        }
    }

    private fun exportConfig() {
        val next = cfg.copyOf()
        runCatching { collect(next) }
        runCatching {
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
                putExtra(Intent.EXTRA_TITLE, "musewrite-config.json")
            }
            startActivityForResult(intent, REQ_EXPORT)
        }.onFailure { toast("打不开保存对话框：" + (it.message ?: "")) }
    }

    private fun importConfig() {
        runCatching {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            startActivityForResult(intent, REQ_IMPORT)
        }.onFailure { toast("打不开文件选择器：" + (it.message ?: "")) }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        when (requestCode) {
            REQ_EXPORT -> {
                val next = cfg.copyOf()
                runCatching { collect(next) }
                runCatching { MwConfigStore.exportToUri(this, uri, next) }
                    .onSuccess { toast("已导出到所选位置") }
                    .onFailure { toast("导出失败：" + (it.message ?: it.javaClass.simpleName)) }
            }
            REQ_CTX_FILE -> {
                runCatching {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                MwConfigStore.prefs(this).edit().putString("context_file_uri", uri.toString()).apply()
                val name = com.congge.musewrite.core.TextExtract.displayName(this, uri)
                toast("已设为上文来源：" + (if (name.isBlank()) "所选文件" else name))
                recreate()
            }
            REQ_STYLE -> {
                val text = runCatching {
                    com.congge.musewrite.core.TextExtract.read(this, uri)
                }.onFailure { toast("读不了这个文件：" + (it.message ?: it.javaClass.simpleName)) }.getOrNull().orEmpty()
                if (text.trim().length < 40) {
                    toast("这段文字太短（至少几十个字才能判断风格）")
                    return
                }
                val pick = com.congge.musewrite.core.StylePicker.pick(text)
                if (pick == null) {
                    toast("文字太少，判断不了")
                    return
                }
                AlertDialog.Builder(this)
                    .setTitle("推荐风格：" + pick.styleLabel)
                    .setMessage(
                        "细腻档：" + pick.label + "\n" + pick.reason +
                            "\n\n将把「风格预设」切到：" + pick.styleLabel + "（" + pick.styleId + "）" +
                            "\n字数：" + pick.fp.length
                    )
                    .setPositiveButton("用这个") { _, _ ->
                        cfg = MwConfigStore.load(this)
                        cfg.put("style_preset", pick.styleId)
                        cfg.put("person_view", pick.personView)
                        cfg.put("psych", pick.psych)
                        MwConfigStore.save(this, cfg)
                        bindValues()
                        toast("已切到「" + pick.styleLabel + "」，人称=" + pick.personView + "，心理=" + pick.psych)
                    }
                    .setNegativeButton("不用", null)
                    .show()
            }
            REQ_EXPORT_LOG -> {
                runCatching { com.congge.musewrite.core.LogViewer.exportToUri(this, uri) }
                    .onSuccess { toast("日志已导出到所选位置") }
                    .onFailure { toast("导出失败：" + (it.message ?: it.javaClass.simpleName)) }
            }
            REQ_IMPORT -> {
                runCatching { MwConfigStore.importFromUri(this, uri) }
                    .onSuccess { pair ->
                        MwConfigStore.save(this, pair.first)
                        cfg = pair.first
                        bindValues()
                        val unknown = if (pair.second.isEmpty()) "" else "（忽略未知字段 " + pair.second.size + " 个）"
                        toast("已导入" + unknown)
                    }
                    .onFailure { e -> toast("导入失败：" + (e.message ?: e.javaClass.simpleName)) }
            }
        }
    }

    private fun probeBridge() {
        scope.launch {
            val bm = BridgeManager.get(this@SettingsActivity)
            val running = bm.shizukuServiceRunning()
            val grantedNow = bm.shizukuGranted()
            val canAsk = bm.shizukuCanRequest()
            com.congge.musewrite.core.MwLog.tryLog("priv", "probe: ping=" + running + " granted=" + grantedNow + " canRequest=" + canAsk)
            // 修复：以前探测只查状态，从没主动申请 Shizuku/Sui 授权。服务在跑、未授权且可申请时先弹系统授权框。
            if (bm.shizukuServiceRunning() && !bm.shizukuGranted()) {
                if (bm.shizukuCanRequest()) {
                    val asked = bm.requestShizukuPermission()
                    privStatus?.text = if (asked) "正在请求 Sui/Shizuku 授权，请在弹出的窗口里点「允许」…" else "请求 Sui/Shizuku 授权失败（requestPermission 返回 false）"
                    privStatus?.setTextColor(UiKit.ACCENT)
                    com.congge.musewrite.core.MwLog.tryLog("priv", "probe: requestShizukuPermission returned=" + asked)
                    if (asked) return@launch
                } else {
                    privStatus?.text = "Shizuku 服务在运行，但已被拒绝/需要到 Sui 或系统设置里手动授权（不能再次弹窗）"
                    privStatus?.setTextColor(UiKit.WARN)
                    com.congge.musewrite.core.MwLog.tryLog("priv", "probe: shizuku running but not granted and cannot request rationale=" + bm.shizukuGranted())
                }
            }
            val status = withContext(Dispatchers.IO) { bm.probe(force = true) }
            val label = when (status.channel) {
                Channel.SHIZUKU -> "Sui(Shizuku) 就绪"
                Channel.SU -> "su 就绪"
                else -> "受限模式：仅无障碍可用"
            }
            privStatus?.text = "特权通道：" + label + " · " + status.detail
            privStatus?.setTextColor(if (status.channel == Channel.NONE) UiKit.WARN else UiKit.ACCENT)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == com.congge.musewrite.priv.ShizukuBridge.REQ_SHIZUKU) {
            val granted = grantResults.isNotEmpty() && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED
            com.congge.musewrite.core.MwLog.tryLog("priv", "probe: Shizuku permission result granted=" + granted)
            toast(if (granted) "Sui/Shizuku 已授权，正在重新探测…" else "Sui/Shizuku 授权被拒绝")
            probeBridge()
        }
    }

    private fun openSuiOrShizuku() {
        // Sui 管理器 / 官方 Shizuku 的常见包名；找到哪个就打开哪个
        val pkgs = listOf("com.welladay.sui", "com.welladay.sui.debug", "moe.shizuku.privileged.api", "moe.shizuku.manager")
        for (pkg in pkgs) {
            val intent = packageManager.getLaunchIntentForPackage(pkg)
            if (intent != null) {
                runCatching { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .onSuccess { toast("已打开 " + pkg + "，请在授权管理里允许「灵感续」"); return }
            }
        }
        // 没装可见管理器（例如 Sui 只以系统内嵌页面存在）：先试着打开 Sui 的授权页，再退回系统应用详情
        val appDetail = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(appDetail) }
        toast("没找到可启动的 Sui/Shizuku 管理器，已打开本应用详情；请到 Sui 应用或 Magisk/KernelSU 模块页面授权")
    }

    private fun openLivePromotionSettings() {
        val i = Intent("android.settings.APP_NOTIFICATION_PROMOTION_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        i.putExtra("android.provider.extra.APP_PACKAGE", packageName)
        runCatching { startActivity(i) }.onFailure {
            runCatching { startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)) }
        }
    }

    private fun dialSui() {
        runCatching {
            startActivity(Intent(Intent.ACTION_DIAL, android.net.Uri.parse("tel:" + android.net.Uri.encode("*#*#784784#*#*"))))
        }.onFailure { toast("拨号盘打不开，请手动输入 *#*#784784#*#*") }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
