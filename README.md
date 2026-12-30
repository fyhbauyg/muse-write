# 灵感续（MuseWrite）

**写到一半卡住了？点一下，让模型给你三条能直接接上的候选。**

灵感续是一个手机 + Windows 双端的续写小工具：读取光标前的上文，调用你配置的 OpenAI 兼容模型，一次生成 **3 条**可直接落笔的续写候选。点选一条即可写回输入框；它不绑定任何模型厂商、没有云端账号、没有遥测。

- 最新正式版：[v1.0.81](https://github.com/fyhbauyg/muse-write/releases/tag/v1.0.81)
- Windows：`MuseWrite-vX.Y.Z-pc.exe`（单文件，可选「直接使用」或「安装」）、`MuseWrite-vX.Y.Z.msi`
- Android：`MuseWrite-vX.Y.Z.apk`（包名 `com.wiwi.musewrite`）
- 架构说明：[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)（分层、主链路、跨端契约、容错与架构债）

---

## 截图

### Android

<table>
<tr>
<td align="center"><img src="docs/screenshots/android-overlay.jpg" width="260" alt="Android 三候选悬浮窗"><br><sub>三候选悬浮窗：显示本次文风与取材来源，点卡片写回</sub></td>
<td align="center"><img src="docs/screenshots/android-main.jpg" width="260" alt="Android 首页"><br><sub>首页：服务状态、特权通道、启动 / 停止悬浮球</sub></td>
<td align="center"><img src="docs/screenshots/android-settings.jpg" width="260" alt="Android 设置"><br><sub>设置 → 连接：厂商预设、API 主机 / 路径、预览、多 Key 列表与测试连接</sub></td>
</tr>
</table>

### Windows

<table>
<tr>
<td align="center"><img src="docs/screenshots/pc-settings.png" width="430" alt="PC 设置界面"><br><sub>PC 设置界面</sub></td>
<td align="center"><img src="docs/screenshots/pc-overlay.png" width="430" alt="PC 候选悬浮窗"><br><sub>PC 候选悬浮窗（三候选面板）</sub></td>
</tr>
</table>

> PC 两张截图来自早期版本，保留了当时的界面布局；当前版本已重新整理设置页排版（例如「测试连接 / 拉模型」位于「连接」页内），并新增厂商预设与多 Key 列表。

---

## 主要功能

### 续写与回填

- **一次三候选**：请求固定 `n: 1`，模型一次输出三条；统一清洗（去围栏、去编号、引号/方括号包装、解释前缀、重复与过长内容）后呈现；候选开头与上文重叠的内容（包括短到「嘿嘿」这种）会被裁掉。
- **不够三条自动补足**：整包重试 → 并发单条补足 → 可选的本地兜底句；硬错误（网络、鉴权、超时）走独立重试。
- **Android**：悬浮球点按直接续写；长按可选风格；候选面板点卡片通过无障碍写回，失败自动回退剪贴板方案；结果标题旁显示取材来源（输入框 / 剪贴板 / 指定文件）。
- **Windows**：可配置全局热键触发三候选面板；左键点候选回填到原光标处，右键只复制；「换一批」重新生成。支持从输入框、剪贴板或指定文件作为上下文来源。

### 查错与上下文（双端）

- 最近一次成功取到的上文自动保存：Android 用 `musewrite_last_context` SharedPreferences；Windows 用 `%LOCALAPPDATA%\MuseWrite\last_context.json`。
- **查错（错字 / 逻辑）**：用当前配置模型检查上文，只找 `typo`（错字、用字、标点、重复字）与 `logic`（前后矛盾、事实/时间/人物/地点/因果错误），不改写正文；模型返回无法解析时明确报错，不当成「没有问题」。
- **合并界面「上下文与查错」**：显示最近一次上文、来源、字数、时间；原文中 **红色=错字 / 用字**、**紫色=逻辑 / 前后矛盾**，下方列出原文片段、建议与原因；带「重新查错」。
- 入口：Android 主页的「查看获取到的上下文」按钮 + 长按悬浮球面板里的「查错」按钮；Windows 悬浮球右键菜单 / 托盘右键菜单里的「查错（错字 / 逻辑）」+ 设置页的「查看上下文 / 查错结果」。使用查错后会自动打开该界面。

### 厂商预设与 API 设置（双端）

- **57 个厂商预设**：从 Chatbox 与 DSH 的开源厂商定义整理而来（`spec/vendors.json`），覆盖 OpenAI、Claude、Gemini、DeepSeek、Qwen、MiniMax、Kimi / Moonshot、SiliconFlow、OpenRouter、Ollama、LM Studio、Groq、xAI、Mistral、Perplexity、火山引擎、智谱、混元、小米 MiMo、OpenRouter、Together、Fireworks、NVIDIA NIM 等。
- **Chatbox 风格连接配置**：
  - `api_host`（API 主机，如 `http://127.0.0.1:8000/v1` 或 `https://api.deepseek.com`）
  - `api_path`（API 路径，如 `/chat/completions`）
  - 实时「预览：」完整请求地址；内部 `endpoint` 自动同步。
- **自动补全 API 路径**：输入主机后空路径自动补 `/chat/completions`；直接粘贴完整接口会自动拆成主机与路径；兼容仅给 base 地址的厂商（如 DeepSeek）。
- **自定义默认空白**：默认厂商预设置为「自定义 / 本地 OpenAI 兼容」，API 主机、API 路径、API Key 均留空，不预填本地地址。选「自定义」不覆盖你已保存的主机 / 路径。
- **只支持 OpenAI 兼容 Chat Completions 传输层**：Claude / Gemini 走官方或第三方的 OpenAI 兼容端点；Azure、Bedrock、Vertex、GitHub Copilot、Chatbox AI 等需要专属 OAuth 或云签名的厂商仅收录条目与说明，需使用兼容网关或令牌，未逐一联网实测。

### 多 Key 管理（双端）

- 每个厂商预设各自保存一组 API Key，切厂商自动切到该厂商的密钥列表，不串用。
- 列表按**掩码**展示 Key（如 `sk-343f******c3ea`）与**备注**（如「默认项目 / 小号 / 备用」）。
- 支持 **＋ 添加 API 密钥、使用（设为当前生效）、编辑、删除**；当前生效行显示「● 当前使用」。删除当前 Key 时自动把剩余第一条设为当前。
- 请求使用的 `api_key` 取当前厂商标为「当前使用」的那条；第一把添加的 Key 自动成为当前。
- 旧版单 Key 配置（`api_key` 或旧 `api_key_by_vendor` 单字符串映射）自动迁移为带 `key / remark / active` 的列表。
- **边界**：当前多 Key 是存储、备注与手动切换当前 Key，尚未实现遇到 401/403/429 自动轮换下一把重试；配置导出为明文 JSON（含密钥），请勿分享导出的配置文件。

### 思考强度

- `thinking_effort`：`off`（默认关闭）/ `low` / `medium` / `high`。
- `thinking_api`：`auto`（按模型识别）/ `qwen` / `openai` / `deepseek` / `openrouter` / `none`。
- 映射参考 Chatbox 与 DSH：
  - Qwen3.x / Qwen3.5：`enable_thinking` + `thinking_budget`（1024 / 4096 / 8192）。
  - OpenAI 系：`reasoning_effort`（关闭时按模型使用 `none` / `minimal`；o 系列无法关闭时不发）。
  - DeepSeek：`thinking: {type: disabled|enabled}`，部分版本另加 `reasoning_effort`。
  - OpenRouter：`reasoning: {effort}` 或 `{enabled: false, exclude: true}`。
- 实际是否执行由模型与接口服务决定；本地代理若硬编码思考开关，以代理为准。

### 设置界面

**Android**
- 设置最上方只保留「无障碍授权」「灵动岛授权」；Shizuku / Sui / root 自动申请与探测。
- 「连接」区：厂商预设、API 主机、API 路径、预览、模型名与拉取列表、多 Key 列表、允许明文 http、测试连接。
- 全部数值滑块旁配数字输入框，与滑块双向同步并夹到允许范围。
- 主页右上角 `⋮` 菜单：关于 / 设置；设置内不再重复「关于」。
- 日志功能移入「关于」：启用日志、日志级别、保留天数、记录上文片段、保存日志设置、查看日志 / 导出；导出走系统保存对话框，自选位置与文件名；日志按版本隔离。
- 删除「恢复默认风格」按钮。

**Windows**
- 6 个设置页：连接 / 采样 / 降级 / 回填 / 快捷键与触发 / 日志。
- 「连接」页内：厂商预设、API 主机、API 路径、预览、模型名、多 Key 列表面板；「测试连接 / 拉模型」也在「连接」页卡片底部。
- 「采样」页底部保留单个「查看上下文 / 查错结果」按钮；查错入口在悬浮球右键菜单与托盘右键菜单。
- 全局底栏只保留：打开配置目录 / 取消 / 保存。
- 不展示安卓专用控件（悬浮球 / 通知相关），也不展示只读契约字段（配置版本、候选条数、最少句数、密钥打码）；字段仍保留在配置中以兼容双端互拷。
- 「补足并发数」在关闭「并发单条补足」时置灰。

---

## 安装与使用

### Windows

1. 从 [Releases](https://github.com/fyhbauyg/muse-write/releases/latest) 下载 `MuseWrite-v1.0.81-pc.exe` 或 `.msi`。
2. 统一 exe 双击后可选「直接使用（免安装）」或「安装」，安装时可选择位置与快捷方式。
3. 启动后在托盘或悬浮球右键菜单打开设置，填写 API 主机、API 路径、模型名与 API Key，点「测试连接 / 拉模型」。
4. 默认触发：`Ctrl+Alt+Space` 生成三候选；`Ctrl+Alt+1/2/3` 选第 1/2/3 条；`Ctrl+Alt+X` 收起面板；`Ctrl+Alt+S` 打开设置。均可在设置里修改。
5. 悬浮窗内：`↑/↓` 选择、`Enter` 回填、`1/2/3` 直选、`Esc` 关闭；左键点卡片 = 回填，右键点卡片 = 只复制该条。

> 新版 WinUI3 记事本没有传统 Win32 子编辑框，取不到选区文本时请换浏览器输入框、标准编辑框、Typora、Office 等。

### Android

1. 下载并安装 `MuseWrite-v1.0.81.apk`（minSdk 26，targetSdk 34）。
2. 打开 App，完成 **悬浮窗权限**、**无障碍服务**授权；有 Shizuku / Sui / root 时自动申请和探测，也可在设置页点「无障碍授权」「灵动岛授权」。
3. 返回首页点「启动悬浮球」，屏幕边缘出现绿色「续」球。
4. 在任意可编辑输入框写好上文，点悬浮球生成候选，点一张卡片写回；微信 / QQ / WebView 等拒绝直接写回的输入框会自动落到剪贴板粘贴方案。

---

## 配置

双端共用同一套字段（共 **69** 个，见 `spec/config.schema.json`），配置可以互相导入导出。

| 端 | 存储位置 |
|---|---|
| Windows | `%LOCALAPPDATA%\MuseWrite\config.json`（UTF-8）；兼容旧路径并自动迁移 |
| Android | 应用私有 SharedPreferences（键名 = 字段名）；设置页可导出 / 导入 `config.json` |

### 关键字段

| 字段 | 默认 | 说明 |
|---|---|---|
| `vendor_preset` | `custom` | 厂商预设 id（57 项，见 `spec/vendors.json`） |
| `api_host` | 空 | API 主机（含 `/v1` 等前缀）；自定义默认留空 |
| `api_path` | 空 | API 路径；主机成形后空路径自动补 `/chat/completions` |
| `endpoint` | 空 | 由 `api_host + api_path` 自动拼接的完整请求地址（内部同步字段） |
| `model` | `Qwen3.5` | 请求里的模型名 |
| `api_key` | 空 | 当前生效的 Key（由多 Key 列表同步得出） |
| `api_key_by_vendor` | `{}` | 多 Key 池：`{厂商id: [{key, remark, active}]}` 的 JSON 字符串 |
| `api_key_source` | `env` | 兼容字段；当前以配置里选中的 Key 为准 |
| `request_extra_headers` | `{}` | 追加请求头；不能覆盖 `Authorization` / `Content-Type` |
| `allow_insecure_http` | `true` | 允许非环回明文 http；默认只放行本机地址，局域网服务需打开 |
| `thinking_effort` / `thinking_api` | `off` / `auto` | 思考强度与参数协议 |
| `temperature` / `top_p` / `max_tokens` | `0.9` / `0.95` / `220` | 采样参数 |
| `context_chars` | `1200` | 取光标前多少字作为上文 |
| `person_view` / `psych` / `style_preset` | `auto` / `auto` / `default` | 文风三轴：人称与视角、心理描写、文风预设；可用「用我的文章自动选风格」推断 |
| `min_chars` / `max_chars` | `8` / `160` | 候选长度区间 |
| `degrade_retry_n` / `degrade_parallel_fill` / `degrade_parallel_attempts` | `1` / `true` / `2` | 整包重试与并发单条补足 |
| `local_fallback` | `false` | 内置句兜底，默认关闭 |
| `insert_mode` | PC `clipboard_paste` / Android `accessibility_set_text` | 回填方式 |
| `log_level` / `log_keep_days` / `log_context` / `log_redact` | `info` / `7` / `false` / `true` | 日志级别、保留天数、是否记上文正文、密钥打码（恒 true） |

### Android 多来源上下文（ABD）

- `context_source`：`auto` 按下方优先级顺序 / `accessibility` 输入框 / `screen` 无障碍整屏文字 / `clipboard` / `file` / `vision` 图片识别 OCR。
- `context_order`：默认 `input,screen,clipboard,file,vision`，逗号分隔，越靠前越优先；自动模式取第一个有可用文本的来源。
- 屏幕文字（A/B）：遍历所有窗口的可见无障碍节点，排除自身悬浮窗、系统界面和输入法，过滤按钮/状态栏/重复文本，按屏幕坐标排序后取末尾 `context_chars`；页面无文字时会短暂等待再重试一次。
- 图片识别（D）：`vision_enabled`（默认关闭）、`vision_api_host` / `vision_api_path` / `vision_api_key` / `vision_model` 为独立 OpenAI 兼容 Vision 通道。触发时先隐藏悬浮球/候选面板/灵动岛，用 Android 11+ `AccessibilityService.takeScreenshot()` 截图（无需 root），再以 JPEG base64 发给视觉模型做纯文字 OCR，结果作为上下文交主文本模型；`FLAG_SECURE` 页面会被系统拒绝并自动回退其他来源。
- 隐私：截图仅在你显式选择 `vision` 或自动顺序轮到且已开启 `vision_enabled` 时发送到配置的 Vision API；不落盘、不上传其他服务器。

---

## 从源码构建 / 自测

```powershell
# Windows（.NET SDK 8）
dotnet run --project pc\MuseWrite.SelfTest -c Release -- --verbose   # 126 项离线自检
pwsh -ExecutionPolicy Bypass -File pc\build.ps1                     # 自检 + 自包含发布 + 统一启动器
pc\dist\MuseWriteApp\MuseWriteApp.exe --smoke --smoke-report smoke.json   # GUI 冒烟

# Android（JDK 17 + Gradle 8.14.3）
cd android
cmd /c "gradle.bat assembleRelease --console=plain"
```

目录：

```
spec/        配置 schema、错误码、提示词真源、vendors.json
pc/          Windows 端（C# .NET 8 / WPF 三项目 + resources + 打包脚本）
android/     Android 端（Kotlin；core/ ui/ 等，assets 内置 vendors.json 与 schema）
installer/   统一 exe 启动器（unified.cs）与 WiX MSI 定义
shared/      双端共享脚本与参考实现
tools/       契约校验脚本
docs/        screenshots/ 等文档图片
```

---

## 发布与校验

最新正式版见 [Releases](https://github.com/fyhbauyg/muse-write/releases/latest)。v1.0.81 资产：

| 文件 | 大小 | SHA-256 |
|---|---|---|
| `MuseWrite-v1.0.81-pc.exe` | 12,542,976 B | `D949770525020BE1D04A52A27519DCA05A3E31093297A071083BB51E5BF8F4B8` |
| `MuseWrite-v1.0.81.msi` | 12,320,768 B | `1F42674EE9308C317AE51E353BDA5D311A971D6D6A779CCF88A89000ADFE9DC7` |
| `MuseWrite-v1.0.81.apk` | 1,615,477 B | `B9A232D3234037A706BFBB5802CE91AB0E0E69733DF0E39240CDA3B3328A241D` |

- 安卓 versionCode 81 / versionName 1.0.81；APK 与 PC 产物使用发布签名校验（V2），签名材料不进仓库。
- 校验命令：`certutil -hashfile <文件> SHA256`（Windows）或 `sha256sum <文件>`。

## 版本记录

### v1.0.81
- PC 设置页去冗余：隐藏安卓专用控件与只读契约字段，并发补足数联动置灰，去掉重复版本显示与死代码。
- 双端多 Key 列表（掩码 + 备注 + 使用 / 编辑 / 删除），每厂商独立保存。
- 厂商预设 57 项；自定义默认 API 空白；API 主机 / 路径自动补全；DeepSeek 等仅 base 地址可用。
- 思考强度默认关闭；Android 数值输入框、日志移至关于并走系统保存对话框、修复 API 主机输入时光标跳句首与厂商下拉误清空设置。

更早版本见 [Releases 页面](https://github.com/fyhbauyg/muse-write/releases)。
