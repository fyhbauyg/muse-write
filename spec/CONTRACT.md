# 灵感续（MuseWrite）双端契约 v1 — FROZEN

> 本文档是 PC 端与 Android 端的**唯一契约**。t2(pc-dev)、t3(android-dev) 并行实现，任何偏离本文档的实现都算缺陷。
> 改契约时由 architect 更新本文件并升 version，同时同步 spec/prompt/continue_v1.txt、spec/config.schema.json、spec/errors.json。
> 状态：**v1 FROZEN**（2026-12-13）。目录骨架、共享提示词包、错误码表、配置 Schema、契约自检脚本已落地，见 §10 / §11。

---

## 0. 不变量（任何实现都不得破坏）

| # | 不变量 | 违反后果 |
|---|---|---|
| I1 | 候选数恒为 **3**。UI 永远给三个可选项，不允许 2 个或 4 个。 | 核心卖点失效 |
| I2 | 提示词只有一份真源 spec/prompt/continue_v1.txt，两端构建时由 shared/scripts/sync_prompt.mjs 复制，字节必须一致（构建前校验 sha256）。 | 双端风格漂移 |
| I3 | 配置字段名两端**完全同名**（snake_case），含义一致：Android 的 SharedPreferences 键名 = PC 的 JSON 键名 = §1 表格字段名，一字不差。 | 无法互导配置、无法互测 |
| I4 | 密钥只来自配置文件 / 环境变量 / 系统钥匙串，**绝不写入日志、绝不进异常堆栈、绝不出现在 UI 明文**。日志统一打码为 ***。 | 泄密 |
| I5 | 界面全中文、图形化。**不允许让用户手写 JSON**（开发者页的「导入配置」除外）。 | 产品定位 |
| I6 | 一次生成 = 读上文 → 模型调用（可能降级多次）→ 恰好 3 条可直接落笔的候选 → 用户点选 → 写回原输入框。 | — |
| I7 | 只做「续写」：不改写、不问答、不润色。除上文与风格/一句自由提示外，不得塞入任何指令。 | 越界 |
| I8 | 无网络/无服务时必须给中文可读错误 + 下一步动作，不能白屏或静默失败。 | 体验 |

---

## 1. 配置 Schema（PC ≡ Android）

### 1.0 存储位置

| 平台 | 位置 | 备注 |
|---|---|---|
| PC | %APPDATA%\MuseWrite\config.json（UTF-8 无 BOM） | 首次运行写默认值；密钥可选单独存 credential.dat（DPAPI） |
| Android | SharedPreferences("musewrite")，键名 = 字段名；可导出/导入 config.json 到 /sdcard/Android/data/com.musewrite/files/config.json | 导出文件与 PC 格式完全一致，可互相拷 |

字段表（★ = 必须实现；默认值即出厂值）。下文所有字段两端同名同义。

### 1.1 连接

| 字段 | 类型 | 默认 | 约束 | 含义 |
|---|---|---|---|---|
| ★ schema_version | int | 1 | 必须 =1 | 配置格式版本 |
| ★ endpoint | string(url) | http://127.0.0.1:8080/v1/chat/completions | 完整 URL，指向 /chat/completions | OpenAI 兼容补全地址。8080=不思考、8081=思考，由用户在此切换 |
| ★ model | string | Qwen3.5 | 1..128 字符 | 请求 model 名。UI 下拉用 GET {base}/models 填充，取不到允许手填 |
| ★ api_key | string | 空 | 可空 | 直接填的密钥，仅 api_key_source=config 时生效 |
| ★ api_key_source | enum | env | config / env / none | 密钥来源：字段 / 环境变量 / 不发送 Authorization |
| ★ api_key_env | string | MUSEWRITE_API_KEY | 环境变量名 | 环境变量读取名 |
| ★ request_extra_headers | object | {} | 值必须 string；键名禁止 authorization / content-type | 追加请求头（如网关的 X-Api-Key） |
| ★ allow_insecure_http | bool | true | — | 允许非环回 http://。环回(127.0.0.1 / localhost)永远允许 |

### 1.2 采样与生成

| 字段 | 类型 | 默认 | 约束 | 含义 |
|---|---|---|---|---|
| ★ temperature | float | 0.9 | 0.0..2.0 | 采样温度 |
| ★ top_p | float | 0.95 | 0.05..1.0 | 核采样 |
| ★ max_tokens | int | 220 | 32..2048 | 单次响应上限（三条候选实测 ≤200 token） |
| ★ candidate_count | int | 3 | **只读，恒为 3** | 候选条数；改它 = 违反 I1 |
| ★ context_chars | int | 1200 | 100..4000 | 上文最多取多少字符（从光标向前，按句末标点对齐） |
| ★ context_mode | enum | cursor_prefix | 当前仅此值 | 取上文方式：光标前文本 |
| ★ style_preset | enum | default | default / action / atmosphere / dialogue / suspense / ancient | 风格预设，映射到提示词包 [style.*] 段 |
| ★ system_extra | string | 空 | ≤200 字符 | 追加在 system 末尾的个人偏好（中文） |
| ★ min_chars | int | 8 | 4..200 | 候选最短字符数（清洗后低于此值丢弃） |
| ★ max_chars | int | 160 | 20..600 | 候选最长字符数（超出按句截断） |
| ★ sentences_min | int | 1 | =1 | 每条候选最少句数 |
| ★ sentences_max | int | 3 | =3 | 每条候选最多句数 |
| ★ dedupe | bool | true | — | 是否执行 §3.4 去重 |

### 1.3 超时与降级

| 字段 | 类型 | 默认 | 约束 | 含义 |
|---|---|---|---|---|
| ★ connect_timeout_ms | int | 5000 | 1000..30000 | 建连超时 |
| ★ request_timeout_ms | int | 20000 | 3000..180000 | 整请求超时 |
| ★ retry_max | int | 1 | 0..3 | 网络/5xx 自动重试次数（不用于解析失败） |
| ★ degrade_retry_n | int | 1 | 0..2 | 降级第二级：整包重试次数 |
| ★ degrade_parallel_fill | bool | true | — | 降级第三级：并发单条补足 |
| ★ degrade_parallel_attempts | int | 2 | 1..4 | 并发补足并发数 |
| ★ local_fallback | bool | false | — | 最后一级用内置句补位（默认关） |

### 1.4 回填

| 字段 | 类型 | 默认 | 约束 | 含义 |
|---|---|---|---|---|
| ★ insert_mode | enum | PC clipboard_paste / Android accessibility_set_text | 见 §4 | 主回填方式 |
| ★ insert_restore_focus | bool | true | — | PC：粘贴前先把原窗口还原为前台 |
| ★ insert_paste_delay_ms | int | 60 | 0..1000 | PC：写剪贴板 → 发 Ctrl+V 的间隔 |
| ★ insert_clipboard_restore | bool | true | — | 粘贴后还原用户原剪贴板（延迟 300ms） |
| ★ insert_append_at_cursor | bool | true | — | true=插在光标处；false=追加到文末 |

### 1.5 触发

| 字段 | 类型 | 默认 | 约束 | 含义 |
|---|---|---|---|---|
| ★ hotkey_generate | string | Ctrl+Alt+Space | 形如 Ctrl+Alt+Space | PC 全局热键（生成） |
| ★ hotkey_insert_1 | string | Ctrl+Alt+1 | 同上 | PC：选中第 1 条并回填 |
| ★ hotkey_insert_2 | string | Ctrl+Alt+2 | 同上 | 第 2 条 |
| ★ hotkey_insert_3 | string | Ctrl+Alt+3 | 同上 | 第 3 条 |
| ★ overlay_enabled | bool | true | — | PC 悬浮窗开关 |
| ★ overlay_anchor | enum | cursor | cursor / tray / fixed | 悬浮窗出现位置 |
| ★ float_ball_enabled | bool | true | — | Android 悬浮球开关 |
| ★ float_ball_tap_action | enum | generate | generate / panel | 点按：直接生成 / 只展开面板 |
| ★ float_ball_long_press_action | enum | custom_prompt | custom_prompt / style_picker | 长按：自定义提示 / 换风格 |
| ★ notification_enabled | bool | true | — | Android 常驻通知栏按钮 |

### 1.6 日志

| 字段 | 类型 | 默认 | 约束 | 含义 |
|---|---|---|---|---|
| ★ log_enabled | bool | true | — | 总开关 |
| ★ log_dir | string | PC %APPDATA%\MuseWrite\logs / Android /sdcard/Android/data/com.musewrite/files/logs | 可写目录 | 日志目录 |
| ★ log_level | enum | info | error / warn / info / debug | 级别 |
| ★ log_keep_days | int | 7 | 1..90 | 按天切文件，超期删除 |
| ★ log_context | bool | false | — | 是否记上文正文；true 也只记前 80 字符 + 总长 |
| ★ log_redact | bool | true | **恒 true，UI 不可关** | 打码 api_key / Authorization |

> 机器可读版本：spec/config.schema.json（JSON Schema draft-07）。两端加载配置后必须先校验，失败 → MW-E100。
> 遇到未知字段：丢弃并记 WARN unknown_config_key，不得崩。

---

## 2. 提示词模板（唯一真源 spec/prompt/continue_v1.txt）

包结构（INI 风格）：[meta]、[system]、[user]、[system_single]、[user_single]、[style.<name>]。

占位符只有三个：{{CONTEXT}}、{{STYLE}}、{{N}}（单条补足另有 {{AVOID}}）。渲染后**必须**断言无残留 {{。

### 2.1 渲染规则

1. {{CONTEXT}} ← 光标前文本，按 context_chars 从尾部截取，再向前对齐到最近的 。！？… 或换行之后；不足 4 字符 → MW-E160。
2. {{STYLE}} ← [style.<style_preset>] 的整段正文（压成单行）。
3. {{N}} ← 固定 3。
4. system_extra 非空时拼到 system 正文之后，前置「【作者偏好】」一行。
5. 消息体固定两条：system + user。**不塞历史对话** —— 续写只看上文。
6. 长按自定义提示（§5）非空时，追加到 user 消息末尾，前置「【这次想写】」一行，≤120 字符。

### 2.2 硬性文风（已写进 prompt，两端不得放宽）

- 恰好 3 条候选；每条 1~3 句、8~160 字符。
- 第三人称；只用动作、对话、环境、细节推进情节。
- 不写人物心理独白（不出现「他想」「她感到」「心里」「暗自」）。
- 无编号、无引号、无书名号、无解释、无括号注、不重复上文原句。
- 一律简体中文；直接接在上文末尾。
- 三条候选情节走向明显不同。
- 只输出 JSON 字符串数组，不用 markdown 代码块。

### 2.3 风格预设（写在提示词包 [style.*] 段，两端读同一份）

| preset | 中文名 | 指令摘要 |
|---|---|---|
| default | 默认 | 保持原文节奏语气，克制，不加戏剧化修饰 |
| action | 动作 | 加快动作密度，连续肢体动作与位移，短句为主 |
| atmosphere | 氛围 | 加重环境与感官细节（光/声/温度/气味），节奏放慢 |
| dialogue | 对话 | 以对话推进，每句台词带动作或环境锚点 |
| suspense | 悬疑 | 制造信息缺口与不安感，用异常细节暗示危险 |
| ancient | 古风 | 古风白话，用词克制，避免现代词 |

---

## 3. 候选协议

### 3.1 请求

```http
POST {endpoint}
Content-Type: application/json
Authorization: Bearer <api_key>        # 仅当取到非空密钥
User-Agent: MuseWrite/1.0 (<pc|android>)

{"model":"<model>",
 "messages":[{"role":"system","content":"..."},{"role":"user","content":"..."}],
 "temperature":0.9,"top_p":0.95,"max_tokens":220,"stream":false,"n":1}
```

- **一律 n:1**（llama.cpp 与多数兼容端对 n>1 支持不一致），3 条由提示词一次产出。
- stream:false（v1 约束；流式留待 v2）。
- 取文本：choices[0].message.content，缺则回退 choices[0].text，都缺 → MW-E120。
- 取消：PC 用 AbortController，Android 用 OkHttp call.cancel()。
- 连接前校验：allow_insecure_http=false 且非环回且 scheme=http → MW-E105。
- request_extra_headers 只进 header，不进 body。

### 3.2 响应解析（宽松解析，收敛结果）

1. 去 BOM、去 ```json / ``` 围栏、去首尾空白。
2. 取第一个 [ 到最后一个 ]，对截取结果 JSON.parse。
3. 失败 → 按行切分，逐行去编号/引号后当候选（每行 1 条）。
4. 再失败 → 整段当一个候选，交给 §3.3 清洗与截句。
5. 数组元素非 string：若是 {text:...} 取 text，否则丢弃该元素。

### 3.3 清洗规则（顺序固定，两端实现必须逐字一致）

| # | 规则 | 例 |
|---|---|---|
| C1 | 去零宽字符 U+200B..U+200D、U+FEFF；CRLF → LF；多空白压成一个空格，压成单行 | — |
| C2 | 去 markdown 围栏；去行首编号：候选N：、N.、N、、（N）、①②③、-、* | 1. 他推门 → 他推门 |
| C3 | 去成对包裹的引号/书名号/方括号（只去一层）：英文双引号、中文双引号、单引号、《》、【】 | “他推门。” → 他推门。 |
| C4 | 去开头解释前缀（连同紧跟的冒号/逗号/空格）：续写、续写：、候选：、以下是、好的、可以 | 续写：他推门 → 他推门 |
| C5 | 去尾部括号注：（完）、（待续）、(...)，去重复标点 | — |
| C6 | 最多 sentences_max 句：句界为 。！？… 连续串（含闭引号），超出截到第 3 句末 | — |
| C7 | 长度：小于 min_chars 丢弃；大于 max_chars 则回退到最近句号截断，仍超则硬截并补「。」 | — |
| C8 | 去与上文尾部重复：候选开头与上文末 12 字符重叠 ≥8 字符 → 裁掉重叠部分 | — |
| C9 | 空 / 纯标点 / 纯空白 → 丢弃 | — |

### 3.4 去重

归一化键 = 去所有空白 + 去标点 + 全角转半角 + 转小写。

- 键完全相同 → 保留先出现的。
- 一条是另一条的**严格前缀**且前缀长度 ≥ max(8, 0.6 × 短者长) → 保留较长者。
- 清洗后有效条数 < 3 → 进入 §3.5 降级。

### 3.5 降级链（顺序固定，必须实现）

```text
① 一次调用 (n=1, temperature) → 清洗去重
     ├ 满 3 条 → 完成（degraded=false, level=0）
     └ 不足 3 条
② 整包重试 × degrade_retry_n（temperature +0.05，system 追加「这次三条必须差异更大」）
     ├ 满 3 条 → 完成（degraded=true, level=1）
     └ 仍不足
③ 并发补足 × degrade_parallel_attempts（用 [system_single]/[user_single]，{{AVOID}}=已有候选拼接）
     每次只出 1 条；命中即并入；去重后满 3 → 完成（degraded=true, level=2）
     └ 仍不足
④ local_fallback=true → 内置句补位（degraded=true, level=3, source=local）
   false → 失败 MW-E121（若已有 ≥1 条则随结果返回 partial，UI 允许「只用已有」）
```

- 硬错误（网络/鉴权/超时）：先按 retry_max 原样重试；仍失败直接报 UI 错误，**不走 ②③**（②③ 只治「格式不对/不够 3 条」）。
- 单次生成总预算 request_timeout_ms × 3，超出立即中止并报 MW-E110。
- 每次尝试共用同一个 req_id，另记 attempt 序号，便于双端日志对账。

### 3.6 结果对象（core 输出 = UI 唯一输入）

```ts
type Candidate = { id: 0|1|2; text: string; source: "model"|"retry"|"fill"|"local" };
type GenerateResult =
  | { ok: true;  candidates: Candidate[]; degraded: boolean; degrade_level: 0|1|2|3;
      elapsed_ms: number; style: string; req_id: string }
  | { ok: false; code: string; message_zh: string; next_zh: string; partial?: Candidate[] };
```

UI 契约：三张等宽卡片；按 1/2/3 或点击选中；Esc 关闭；卡片右键/长按 = 只复制该条；右上「换一批」= 重新生成。
degraded=true 时卡片区显示灰色角标「降级补足」。

---

## 4. 回填策略

### 4.1 PC：剪贴板 + Ctrl+V（先还原焦点窗口）

1. 触发生成时记录 hwndTarget = GetForegroundWindow()，以及焦点控件信息（GetGUIThreadInfo）。
2. 选定候选 → 若 insert_restore_focus：ShowWindow(hwnd, SW_RESTORE) + SetForegroundWindow(hwnd)，等 80ms 让焦点稳定。
3. 备份剪贴板（若 insert_clipboard_restore）→ OpenClipboard / EmptyClipboard / SetClipboardData(CF_UNICODETEXT)。
4. 等 insert_paste_delay_ms → 用 SendInput 发 Ctrl+V（VK_CONTROL + V；禁用 keybd_event）。
5. 700ms 后还原用户原剪贴板。
6. 打开剪贴板失败（ACCESS_DENIED）→ 重试 3 次 × 50ms → 仍失败 MW-E130。
7. hwndTarget 已销毁 → MW-E132。
8. 有 UIA 时：粘贴后 1.5s 内目标控件文本未变化 → 判定失败，保留剪贴板 + 提示 MW-E131（不阻断、不重复粘贴）。

> 兜底顺序：clipboard_paste → clipboard_only（只写剪贴板 + Toast「已复制，手动 Ctrl+V」）。

### 4.2 Android：无障碍 SET_TEXT 光标位追加，剪贴板兜底

1. getRootInActiveWindow() → 找 isEditable() && isFocused() 的节点；找不到退「最后获得焦点的可编辑节点」。
2. 读 node.text 与 selectionStart/selectionEnd（部分输入框给 -1，则用文本长度）。
3. 拼新文本：insert_append_at_cursor → before = text[0, selStart)、after = text[selEnd, len)，新文本 = before + 候选 + after；否则 text + 候选。
4. Bundle 提交：ACTION_SET_TEXT + ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE = 新文本；成功后 ACTION_SET_SELECTION 把光标放到插入末尾。
5. performAction 返回 false（微信/QQ/WebView 输入框常见）→
   a) ACTION_FOCUS + 再 ACTION_SET_TEXT 重试一次；
   b) 仍失败 → 写系统剪贴板 + ACTION_PASTE；
   c) 仍失败 → MW-E142 + Toast「已复制到剪贴板，长按粘贴」。
6. 写入期间置 suppressSelfEvents=true，忽略自己触发的 TYPE_VIEW_TEXT_CHANGED，避免递归采集。
7. 无障碍未连接 → MW-E140（附「去开启」按钮跳 Settings.ACTION_ACCESSIBILITY_SETTINGS）；无可编辑焦点 → MW-E141。

> 特权通道（§6）**不用于主回填**：input text 只支持 ASCII，中文会变问号；它只用于 input keyevent（27=收面板、67=退格）与重启无障碍服务。

---

## 5. 主动触发矩阵

| 平台 | 触发 | 默认 | 动作 | 前置条件 | 失败降级 |
|---|---|---|---|---|---|
| PC | 全局热键 hotkey_generate | Ctrl+Alt+Space | 读焦点上文 → 生成 → 悬浮窗展示 3 条 | RegisterHotKey 成功 | 冲突 → MW-E170 + 设置页提示改键 |
| PC | 悬浮窗按钮「续写」 | 开 | 同上 | 悬浮窗已显示 | 退到托盘菜单项 |
| PC | 托盘菜单「续写 / 换风格 / 设置」 | 开 | 生成 / 切 style_preset / 开设置 | — | — |
| PC | 候选热键 hotkey_insert_N | Ctrl+Alt+1..3 | 选中第 N 条并回填 | 已有生成结果 | 无结果时忽略 + 提示「先按 Ctrl+Alt+Space」 |
| Android | 悬浮球**点按** | 开 | float_ball_tap_action：generate=直接生成并展开面板；panel=只展开面板 | 悬浮窗权限 | 无权限 → 引导去授权（MW-E140） |
| Android | 悬浮球**长按** | 开 | custom_prompt=弹出小面板：风格 chips 一行 + 一句「这次想写什么」自由文本（非 JSON）+ 生成；style_picker=只换风格 | 同上 | 同上 |
| Android | 通知栏常驻按钮 | 开 | 续写 / 换风格 / 暂停悬浮球 | notification_enabled | 通知被禁 → 设置页提示 |
| Android | 无障碍快捷方式（系统级） | 关 | 同「续写」 | 系统支持 | — |

长按自定义提示只追加到 **user 消息末尾**（见 §2 规则 6），不改 system；≤120 字符，超出截断不报错。

---

## 6. 特权通道契约（Android）

### 6.1 定位

主链路是**无障碍**（§4.2）。特权通道只负责无障碍做不到的三件事：

1. 无障碍服务被系统杀掉后自动重启（settings put secure enabled_accessibility_services）。
2. input keyevent 类辅助（仅 ASCII 命令）。
3. 诊断：logcat -d 导出、screencap（可选，默认关）。

### 6.2 一级：Shizuku API（dev.rikka.shizuku），Sui 提供实现

- 依赖：dev.rikka.shizuku:api:13.1.5 + dev.rikka.shizuku:provider:13.1.5。
- Manifest 必须声明（Provider 自动初始化，无需手动包一层）：

```xml
<provider
    android:name="rikka.shizuku.ShizukuProvider"
    android:authorities="${applicationId}.shizuku"
    android:enabled="true"
    android:exported="true"
    android:multiprocess="false"
    android:permission="android.permission.INTERACT_ACROSS_USERS_FULL" />
```

- 授权：Shizuku.addBinderReceivedListener 判断服务在跑 → Shizuku.checkSelfPermission() ≠ PackageManager.PERMISSION_GRANTED 时调 Shizuku.requestPermission(REQ_SHIZUKU)。
- 执行：Shizuku.bindUserService(args, connection) 绑 UserService；service 内用 Shizuku.newProcess(new String[]{"sh","-c",cmd}, null, null)，经 AIDL 回传 exitCode/stdout/stderr。
- **Sui**（Magisk 模块实现的同一套 Shizuku API）：root 域直接提供 Provider，开机即就绪，checkSelfPermission 通常直接 GRANTED。一级通道**不区分** Sui 与官方 Shizuku，统一按 API 判定。

### 6.3 二级：su -c

- 探测：Runtime.exec(new String[]{"su","-c","id"})，5s 内输出含 uid=0 才算可用。
- 执行：每次起进程；读 stdout/stderr；waitFor(timeout) 超时后 destroyForcibly()。
- 限制：可能弹 Magisk 授权框；中文参数需 base64 -d | sh，本契约只用 ASCII 命令。

### 6.4 统一接口（t3 必须按此实现，唯一入口）

```kotlin
interface PrivilegedBridge {
    suspend fun probe(): BridgeStatus               // 幂等，任意线程可调，结果缓存 30s
    suspend fun exec(cmd: String, timeoutMs: Long = 8000): ExecResult
    fun availableChannels(): List<Channel>          // 固定优先级 [SHIZUKU, SU]
}

data class BridgeStatus(val channel: Channel, val uid: Int, val detail: String)
enum class Channel { SHIZUKU, SU, NONE }
data class ExecResult(val exitCode: Int, val stdout: String, val stderr: String)  // -1 = 未执行
```

- 选择顺序固定：probe() → 有 SHIZUKU 用 SHIZUKU → 否则 SU → 否则 NONE。
- exec 抛通道类异常（SecurityException / DeadObjectException / 输出含 permission denied）→ 清缓存、降一级重试一次。
- 状态必须显示在 UI：设置页顶部一行「特权通道：Sui(Shizuku) 就绪 / su 就绪 / 不可用」，可点重新探测。

### 6.5 降级条件（写死）

| 条件 | 结果 | UI 文案 |
|---|---|---|
| Shizuku 服务未运行 / Provider 未初始化 | 降 SU | 「Shizuku 未就绪，改用 su」 |
| checkSelfPermission ≠ GRANTED 且用户拒绝 | 降 SU | 「Shizuku 未授权」→ MW-E151 |
| UserService bind 超时（3s） | 降 SU | 「Shizuku 绑定超时」 |
| su 返回非 0 或超时 | NONE | 「受限模式：仅无障碍可用」→ MW-E150 |
| 两通道均无 | 功能仍可用（仅缺第 1 项自动重启） | 设置页灰字「受限模式」 |

> 安全：exec 的 cmd **只允许内部常量表**（重启无障碍 / input keyevent / settings 读写 / logcat 导出 / screencap），不接受用户输入拼接；写日志前整条命令按 I4 打码。

---

## 7. 错误码与中文 UI 文案

机器可读真源：spec/errors.json（两端生成常量：PC 直接读该文件，Android 由 sync 拷成 assets/errors.json）。
UI 只显示 zh 主句，next 作副标题或按钮文案。

| 码 | HTTP | 可重试 | 中文 UI | 下一步 |
|---|---|---|---|---|
| MW-E100 | — | 否 | 配置不完整，请先填写接口地址和模型名。 | 打开设置页补齐 |
| MW-E101 | — | 是 | 连不上模型服务（{{endpoint}}）。 | 确认本地服务已启动、端口正确 |
| MW-E102 | 401 | 否 | 密钥被拒绝，服务端返回 401。 | 检查 api_key / MUSEWRITE_API_KEY |
| MW-E103 | 403 | 否 | 没有权限访问该模型。 | 确认 key 与 model 匹配 |
| MW-E104 | 404 | 否 | 接口路径不存在。 | endpoint 要是完整的 /v1/chat/completions |
| MW-E105 | — | 否 | 接口地址不是合法 URL。 | 参照示例改写 |
| MW-E110 | — | 是 | 模型响应超时（{{timeout}} 秒）。 | 调大超时 / 缩短上文 |
| MW-E111 | 429 | 是 | 请求太频繁，被限流了。 | 等几秒再试 |
| MW-E112 | 5xx | 是 | 模型服务内部错误。 | 稍后重试 / 看服务端日志 |
| MW-E120 | — | 是 | 模型返回的内容不是 JSON 数组。 | 已自动重试；降低 temperature |
| MW-E121 | — | 是 | 只拿到 {{got}} 条可用候选，不足 3 条。 | 再点一次生成 / 缩短上文 |
| MW-E122 | — | 否 | 候选全部重复。 | 提高 temperature / 换风格 |
| MW-E130 | — | 是 | 剪贴板被其他程序占用。 | 关掉占用者再试 |
| MW-E131 | — | 是 | 粘贴没有生效。 | 已复制到剪贴板，手动 Ctrl+V |
| MW-E132 | — | 是 | 找不到刚才的输入窗口。 | 点回编辑窗口重新生成 |
| MW-E140 | — | 否 | 无障碍服务未开启，读不到输入框内容。 | 设置 → 无障碍 → 打开 |
| MW-E141 | — | 否 | 当前页面没有可编辑的输入框。 | 先把光标点进要续写处 |
| MW-E142 | — | 是 | 输入框拒绝写入，已改为复制到剪贴板。 | 长按 → 粘贴 |
| MW-E150 | — | 否 | 特权通道不可用（Shizuku 与 su 都没有响应）。 | 启动 Sui/Shizuku 并授权 |
| MW-E151 | — | 否 | Shizuku 未授权给灵感续。 | Shizuku → 授权管理 → 允许 |
| MW-E160 | — | 否 | 光标前面没有文字，无法续写。 | 先写一两句 |
| MW-E170 | — | 否 | 热键被其他程序占用。 | 换一个组合键 |
| MW-E999 | — | 是 | 出了点问题：{{detail}} | 重试 / 导出日志 |

**日志红线**：api_key、Authorization 头、request_extra_headers 中键名含 key/token/secret/auth 的值，落盘前统一替换 ***；异常只记 class:message，不记请求体。

---

## 8. 日志

- 文件：{log_dir}/musewrite-YYYYMMDD.log，行格式：

```text
2026-12-13T15:40:01.123+08:00 INFO  [gen] req_id=ab12c9d0 attempt=0 style=default ctx_chars=812 elapsed_ms=1840 n=3 degraded=false
```

- 每次生成一个 req_id（8 位 hex）贯穿全部尝试与降级，双端对账用。
- log_context=false 时只记 ctx_chars + 前 20 字符摘要。
- 级别：error（失败）/ warn（降级、兜底）/ info（一次生成摘要）/ debug（已打码的请求体 + 响应前 200 字符）。
- 滚动：按天；超 log_keep_days 删除；单文件 >10MB 立即切 .1。

---

## 9. 双端共享与同步

```text
spec/prompt/continue_v1.txt    ← 唯一真源（只改这里）
        │  node shared/scripts/sync_prompt.mjs
        ├→ pc/resources/prompt/continue_v1.txt                （产物，勿手改）
        └→ android/app/src/main/assets/prompt/continue_v1.txt  （产物，勿手改）
spec/errors.json               ← 错误码真源 → PC 直接读；Android 同步为 assets/errors.json
spec/config.schema.json        ← 配置真源 → 两端加载即校验
```

node shared/scripts/sync_prompt.mjs 幂等；node tools/verify_contract.mjs 校验三份副本 sha256 一致，不一致退出码 1。

---

## 10. 目录骨架（已落地）

```text
muse-write/
├─ spec/
│  ├─ CONTRACT.md             ← 本文件（冻结契约）
│  ├─ config.schema.json      ← 配置 JSON Schema（两端共用）
│  ├─ errors.json             ← 错误码真源
│  ├─ prompt/continue_v1.txt  ← 提示词包唯一真源
│  └─ examples/               ← PC / Android 示例配置（同结构，默认值不同）
├─ shared/
│  ├─ reference/sanitize.mjs  ← 清洗/去重/降级 参考实现（可跑；pc-dev 拷成 .ts 加类型）
│  ├─ reference/sanitize.kt   ← 同上 Kotlin 版 + PrivilegedBridge（android-dev 直接拷）
│  └─ scripts/sync_prompt.mjs ← 提示词 + 错误码同步
├─ tools/
│  └─ verify_contract.mjs     ← 契约自检（schema / 渲染 / 清洗用例 / 降级模拟 / 副本一致性）
├─ pc/                        ← t2 地盘（骨架 src/ resources/）
└─ android/                   ← t3 地盘（骨架 app/src/main/{java,assets,res}）
```

**并行切分（互不重叠）**

| 谁 | 拥有 | 不得碰 |
|---|---|---|
| pc-dev (t2) | pc/** | android/**、spec/prompt/** |
| android-dev (t3) | android/** | pc/**、spec/prompt/** |
| QA (t4) | tests/**、reports/** | 两端源码 |
| architect | spec/**、shared/**、tools/** | — |

---

## 11. 验收口径

1. node tools/verify_contract.mjs 退出码 0 且全部 PASS：schema 校验、提示词渲染无残留占位符、清洗用例、降级补足模拟、副本 sha256 一致。
2. 两端对同一份 mock 响应（围栏 / 编号 / 重复 / 超长 / 不足 3 条 五类脏数据）产出**相同 text**（source 可不同）。
3. grep -ri "api_key" logs/ 结果中不得出现真实密钥。
4. Android：Shizuku(Sui) 授权后 probe() 返回 SHIZUKU；禁用 Sui 后返回 SU；两者都关返回 NONE 且 UI 显示受限模式。

