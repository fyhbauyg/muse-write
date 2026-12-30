# 架构说明（Architecture）

> 对应版本：v1.0.83。本文说明「灵感续 MuseWrite」的分层、模块边界、主链路、跨端契约和当前架构债。

## 1. 一句话概括

MuseWrite 不是“把模型接上就能跑”的单脚本，而是一个 **契约驱动的双端本地客户端**：

- **规格层（spec）是唯一真源**：提示词、配置 schema、错误码、厂商预设都放在 `spec/`，两端消费同一份定义。
- **PC 与 Android 是两个独立实现**，不共享运行时代码，但共享同一套配置字段、提示词包、候选清洗规则和错误语义。
- **无自建服务端**：两端的请求直接发往用户配置的 OpenAI 兼容接口；没有云端账号、遥测或中转服务器。
- **效果优先的容错管线**：一次请求让模型给 3 条候选，再经清洗、整包重试、并发补足、可选的本地兜底，最终固定交付 3 条。

## 2. 系统上下文

```mermaid
flowchart LR
    subgraph PC["Windows PC"]
        PH["热键 / 托盘图标 / 悬浮球"]
        PUI["WPF 设置页 + 三候选悬浮窗"]
        PCFG["config.json<br/>69 字段"]
        PBIZ["提示词组装 / 请求 / 清洗 / 降级"]
        PIN["剪贴板 / WM_GETTEXT / 模拟 Ctrl+V"]
        PH --> PBIZ
        PUI --> PBIZ
        PBIZ --> PCFG
        PBIZ --> PIN
    end

    subgraph AND["Android"]
        AUI["悬浮球 / 灵动岛 / 通知栏"]
        ASET["设置页 + 关于"]
        ACFG["SharedPreferences<br/>同 69 字段"]
        ASVC["无障碍服务 / 剪贴板 / 文件"]
        ABIZ["Generator / HttpLlmClient / 清洗降级"]
        AUI --> ABIZ
        ASET --> ABIZ
        ABIZ --> ACFG
        ABIZ --> ASVC
    end

    SPEC["spec/ 唯一真源<br/>prompt / schema / errors / vendors"]
    LLM["用户配置的<br/>OpenAI 兼容模型服务"]
    GH["GitHub Releases<br/>exe / msi / apk"]

    SPEC -.构建同步.-> PC
    SPEC -.构建同步.-> AND
    PBIZ --> LLM
    ABIZ --> LLM
    GH -.分发.-> PC
    GH -.分发.-> AND
```

## 3. 仓库分层

| 目录 | 职责 | 关键内容 |
|---|---|---|
| `spec/` | 契约与唯一真源 | `config.schema.json`（69 字段）、`errors.json`、`prompt/`（续写模板与文风档）、`vendors.json`（57 个厂商预设）、`prompt/dimensions.v2.json` |
| `shared/` | 双端共享参考实现与同步脚本 | `sanitize.mjs` / `sanitize.kt` 同一清洗规则的两种参考实现；`scripts/sync_prompt.mjs` 把真源同步到两端 |
| `pc/` | Windows 客户端 | `MuseWrite.Core`（配置/提示词/候选/HTTP/日志）、`MuseWrite.App`（.NET 8 + WPF）、`MuseWrite.SelfTest`（126 项自检）、`resources/`、`build.ps1` |
| `android/` | Android 客户端 | Kotlin 原生工程；`core/`、`service/`、`ui/`、`priv/`、`contract/` |
| `installer/` | Windows 打包壳 | `unified.cs`：单 exe「免安装 / 安装」二选一启动器；`Product.wxs`：WiX4 MSI 定义 |
| `tools/` | 质量门禁 | `verify_contract.mjs`、`preflight.mjs`、`secret_scan.mjs`、`render_profiles.mjs`、`style_fingerprint.py` |
| `docs/` | 文档与截图 | `ARCHITECTURE.md`、`screenshots/` |
| `qa/` | 审计记录 | 联调报告、评审记录 |

## 4. 分层视图

### 4.1 PC（C# / .NET 8 / WPF）

| 层 | 组件 / 位置 | 职责 |
|---|---|---|
| 表现层 | `MuseWrite.App`：`OverlayWindow`、`SettingsWindow`、`TrayController`、`FloatBallWindow`、`HotkeyManager` | 三候选面板、6 标签设置页、托盘菜单、悬浮球与热键注册 |
| 应用层 | `MuseWrite.App`：`AppController` | 生命周期、触发分发、生成/回填协调、配置应用、更新检查 |
| 领域/生成层 | `MuseWrite.Core`：`Prompt`、`Candidates`、`ApiClient.GenerateWithFallback` | 提示词组装、请求构建、响应解析、3 条收敛与四级降级 |
| 基础设施层 | `MuseWrite.Core`：`Config`、`MwLogger`、`KeyEntry`、`ErrorCatalog`、`AppInfo` | 日志脱敏、schema 校验、`vendor_preset` / 多 Key 存储、资源路径解析 |
| 系统集成 | `MuseWrite.Core`：`Win32`、`Hotkeys`、`DesktopMath` | 剪贴板、`WM_GETTEXT`/`SendInput` 读取与回填、悬浮窗样式、热键解析 |

PC 端拆成三个 .NET 8 项目：`MuseWrite.Core`（纯业务类库）、`MuseWrite.App`（WinExe，WPF 桌面与 WinForms 托盘图标）、`MuseWrite.SelfTest`（控制台自检，126 项离线检查，不联网、不依赖窗口）。配置文件仍为 `%LOCALAPPDATA%\MuseWrite\config.json`（69 字段、UTF-8 无 BOM），与 Android 同名同义。打包由 `pc/build.ps1` 执行 `dotnet publish`（win-x64 自包含文件夹）→ payload.zip → C# 统一启动器 `unified.cs`。

### 4.2 Android（Kotlin 原生视图）

| 层 | 组件 | 职责 |
|---|---|---|
| 契约层 | `contract/Contract.kt`、`core/MwConfig.kt`、`core/ConfigValidator` | 强类型生成结果（`Ok / Fail`）、69 字段配置读写、校验与旧配置迁移 |
| 生成层 | `core/Generator.kt`、`core/HttpLlmClient.kt`、`core/PromptPack.kt`、`core/Thinking.kt`、`core/StylePicker.kt` | 组装提示词、思考参数映射、HTTP 请求、响应抽取、清洗去重、整包重试与并发补足 |
| 连接/模型层 | `core/ApiUrl.kt`、`core/KeyVault.kt`、`core/VendorPresets.kt`、`core/EndpointProbe.kt` | Chatbox 风格主机+路径自动补全、多 Key 池（掩码/备注/当前使用）、57 项厂商预设、端点探测 |
| 系统能力层 | `service/FloatBallService.kt`、`service/ReaderService.kt`、`service/BootReceiver.kt`、`service/XiaomiFocus.kt` | 悬浮球/灵动岛/通知栏；无障碍读上文与写回；开机/保活辅助 |
| 特权层 | `priv/BridgeManager.kt`、`ShizukuBridge.kt`、`SuBridge.kt`、`UserService.kt` | Shizuku/Sui 与 su 的统一桥接，自动申请/探测；失败降级到仅无障碍 |
| 表现层 | `ui/MainActivity.kt`、`ui/SettingsActivity.kt`、`ui/ClipboardActivity.kt`、`ui/UiKit.kt` | 首页、设置（厂商/多 Key/数值输入框）、关于（日志与更新）、统一控件样式 |
| 辅助能力 | `core/MwLog.kt`、`LogViewer.kt`、`UpdateChecker.kt`、`Updater.kt`、`Watchdog.kt`、`A11yHealJob.kt`、`PermsHelper.kt`、`TextExtract.kt`、`ContextWindow.kt` | 按版本隔离日志、SAF 导出、GitHub Release 更新、权限与文本处理 |

依赖：`kotlinx-coroutines-android`（异步）、`OkHttp`（HTTP）、`Shizuku API / Provider`。UI 为原生 `View`，没有 Compose / 第三方 UI 框架。

## 5. 主链路：一次续写

```mermaid
sequenceDiagram
    participant U as 用户
    participant T as 触发器(热键/悬浮球)
    participant C as 上下文读取
    participant G as 生成管线
    participant M as OpenAI 兼容服务
    participant R as 回填

    U->>T: 触发生成
    T->>C: 读光标前上文
    C-->>G: 上文 + 取材来源
    G->>G: 配置校验 / 提示词组装(文风三轴+作者偏好)
    G->>M: POST /chat/completions (n=1, 思考参数)
    M-->>G: 文本(可能含推理内容/围栏/编号)
    G->>G: 抽候选 + 清洗 + 去重 + 长度/重复校验
    alt 不足 3 条
        G->>M: 整包重试(更高温度/更强差异要求)
        G->>M: 并发单条补足(带上已有候选避免重复)
        G->>G: 仍不足时可选本地兜底句
    end
    G-->>T: 恰好 3 条候选 + 文风/取材元数据
    T->>U: 展示三候选面板
    U->>R: 点选/热键选一条
    R->>R: 无障碍写回 / 粘贴；失败回退剪贴板
```

关键约束：

- **候选恒为 3 条**，由 `candidate_count` 只读契约固定；真实条数不足时走降级链补足，并可在面板上标「降级补足」。
- **思考强度默认关闭**：Qwen → `enable_thinking` + `thinking_budget`；OpenAI → `reasoning_effort`；DeepSeek → `thinking:{type}`；OpenRouter → `reasoning`；`auto` 按模型/端点识别，未知则不发送。
- **API 地址是派生数据**：`api_host + api_path` 归一化后同步到 `endpoint`；空路径自动补 `/chat/completions`，粘贴完整地址会拆成主机与路径。旧配置自动迁移。

## 6. 数据与配置模型

```mermaid
erDiagram
    CONFIG ||--|| VENDOR_PRESET : selects
    VENDOR_PRESET ||--o{ API_KEY_ENTRY : owns
    CONFIG ||--|| PROMPT_PACK : uses
    CONFIG ||--|| THINKING_POLICY : uses

    CONFIG {
        string vendor_preset
        string api_host
        string api_path
        string endpoint
        string model
        string api_key
        string api_key_by_vendor
        string thinking_effort
        string thinking_api
        number temperature
        number top_p
        number max_tokens
        number context_chars
        string style_preset
        string person_view
        string psych
    }
    API_KEY_ENTRY {
        string key
        string remark
        bool active
    }
    VENDOR_PRESET {
        string id
        string name
        string api_host
        string api_path
        string thinking_api
        string auth
    }
```

- 双端字段同名同义，共 69 个；PC 存 `%LOCALAPPDATA%\MuseWrite\config.json`，Android 存 SharedPreferences，导出/导入 JSON 可直接互拷。
- `api_key_by_vendor` 是 JSON 字符串：`{vendorId: [{key, remark, active}, ...]}`；旧版单 key（`api_key` 或字符串映射）在加载时迁移为单元素数组。每个厂商只会有一条 `active`，请求时的 `api_key` 由此同步。
- `vendors.json` 拆为 `api_host` / `api_path` 后，DeepSeek 这类只给 base 的厂商只填主机即可自动补路径。
- 安全边界：无硬编码密钥；密钥默认空；日志对 `api_key` / `Authorization` / `Bearer` 打码；配置导出为明文，README 已提示不要分享导出文件。

## 7. 容错、可观测性与升级

- **生成容错**：硬错误（连接/鉴权/超时）按 `retry_max` 重试；格式或数量不足才进入整包重试 → 并发补足 → 本地兜底（默认关）四级链。
- **平台容错**：Android 特权通道 Shizuku/Sui → su → 仅无障碍；回填写回失败回退剪贴板，再失败提示已复制；有 Watchdog / A11yHealJob 与开机接收器。
- **错误语义统一**：`spec/errors.json` 生成两端可用错误码（`MW-E10x` 网络、`MW-E14x` 回填、`MW-E17x` 热键等），UI 显示中文解释。
- **日志**：Android 按版本隔离（版本变化归档旧日志），日志查看/导出在「关于」，导出走 SAF 自选位置；PC 有独立日志页。
- **更新**：`UpdateChecker` / `Updater` 读取 GitHub Release；发现新版本提示，支持立即下载安装或打开下载页。
- **构建/发布**：
  - PC：`dotnet publish`（win-x64 自包含文件夹，MuseWriteApp.exe）→ 内嵌 payload.zip + C# 启动器 `unified.cs` → 单文件统一 exe；WiX4 生成 MSI（可选）。
  - Android：Gradle `assembleRelease`，发布签名（keystore 不进仓库）。
  - 两者通过 GitHub Release 分发，Asset 附 SHA-256；`tools/verify_contract.mjs` 校验 schema/errors/vendors 在两端一致。

## 8. 架构评价（给老师看的实话）

### 做得好的地方

1. **契约先行**：配置 schema、错误码、提示词、厂商数据集中管理，避免双端各写一套导致字段和文案漂移。
2. **清晰的主链路与降级策略**：从读取上文到候选收敛、补足、回填有明确状态和失败回退，不只是“调一次 API”。
3. **平台差异封装在边界层**：PC 的系统集成集中在剪贴板/热键，Android 的无障碍/Shizuku 都收在 `service/` 与 `priv/`，生成层不依赖平台 UI。
4. **发布工程完整**：统一 exe、MSI、APK、更新检查、签名、Release、自检、契约校验，不是只能在 IDE 里跑的 Demo。
5. **真实可用性考量**：思考开关兼容多厂商协议、多 Key 与备注、地址自动补全、旧配置迁移、日志脱敏、按版本隔离日志。

### 需要坦诚承认的债

1. **PC 已拆分为 Core/App/SelfTest，但 UI 层仍偏集中**：`SettingsWindow.cs` 仍承载 6 页字段与多 Key/API 联动逻辑；UI 自动化测试覆盖不足，目前靠 `--smoke` 离屏冒烟与手工核对。
2. **Android 有两个“大块头”**：`FloatBallService.kt`（约 47 KB）和 `SettingsActivity.kt`（约 57 KB）职责偏多，后续可拆出 ViewModel/控制器。
3. **契约的“唯一真源”仍靠构建脚本同步**：不是自动代码生成；历史上出现过 `android/assets/errors.json` 与 spec 副本不一致的情况，应把同步纳入强制 CI。
4. **测试形态偏自检**：PC 有 126 项 C# selftest 与 `--smoke` 离屏 GUI 冒烟，但 Android 自动测试较少，很多验收依赖真机实测。
5. **多 Key 尚未自动轮换**：目前是存储 + 备注 + 手动选当前，401/403/429 自动切换尚未实现；日志全池脱敏也只覆盖当前 `api_key`。
6. **厂商预设不等于原生协议全支持**：大部分厂商走 OpenAI 兼容层；Azure/Bedrock/Vertex/Copilot/OAuth 类仅收录条目与说明，需要网关或令牌。
7. **配置明文**：本地存储与导出 JSON 都是明文，没有系统钥匙串/KeyStore 加密；对个人工具可接受，但应在文档中持续提示。

### 一句话回答“有没有架构”

有，而且是**分层清楚、契约驱动的实用架构**：规格层统一、双端独立实现、生成链路有容错与回填闭环、发布链路完整。但它不是教科书式的企业架构，更像一个**工程化程度不错的个人产品原型**——主链路稳定、边界可讲清，局部仍有大文件与手工同步的架构债。

## 9. 关于「看着像纯前端、没有后端」

这是最容易被误解的一点，可以拆成三个问题回答。

### 9.1 如果「后端」指自建服务器：确实没有，而且是故意的

MuseWrite 是 **local-first（本地优先）/ serverless（无自建服务端）** 的桌面与移动原生客户端：

- 没有自建账号系统、中心数据库、业务服务器、API 网关或遥测上报。
- 输入、配置、日志、密钥都留在本机；请求只发往用户自己在设置里填写的 OpenAI 兼容模型服务。
- 这带来隐私、零部署、零服务器成本和低延迟；代价是没有跨设备自动同步、没有服务端统一配额与密钥托管，且每个客户端都要实现一遍业务逻辑。
- 所以如果「后端」指部署在机房的 REST 服务 + 数据库，这个项目确实**没有后端服务器**，这是产品定位，不是漏做。

### 9.2 如果「后端」指业务逻辑与数据层：有，而且在客户端内部分层

前端 / 后端不是简单按“代码在浏览器里还是服务器上”划分；桌面和移动 App 是原生客户端，本身就可以是 full-stack local application。项目里的“后端逻辑”包括：

| 后端职责 | PC 实现 | Android 实现 |
|---|---|---|
| 配置 schema 校验、旧配置迁移 | `sanitize_config` / `validate_config` | `MwConfig.kt` / `ConfigValidator` |
| 密钥池（多厂商、备注、当前生效） | `normalize_key_vault` / 设置对话框 | `KeyVault.kt` / `VendorPresets.kt` |
| API 主机 + 路径归一化、地址校验 | `api_compose` / `api_split` / `validate_endpoint` | `ApiUrl.kt` / `EndpointProbe.kt` |
| 提示词与文风拼装 | `Prompt.Pack` / `Prompt.RenderMessages` / `ApiClient.BuildBody` | `PromptPack.kt` / `StylePicker.kt` / `Thinking.kt` |
| HTTP 调用、鉴权头、思考参数协议 | `chat_completion` / `build_headers` | `HttpLlmClient.kt` |
| 候选解析、清洗、去重、长度与重复校验 | 清洗函数与生成管线 | `Contract.kt` / `Generator.kt` / `sanitize.kt` 参考实现 |
| 3 条不足时的重试、并发补足、本地兜底 | `generate_with_fallback` | `Generator.kt` 降级链 |
| 日志脱敏、按版本隔离 | `Logger` | `MwLog.kt` / `LogViewer.kt` |
| 系统集成与回填 | 剪贴板、Win32 `WM_GETTEXT`、`SendInput` | 无障碍 `ReaderService`、`FloatBallService`、Shizuku/Su |
| 更新与发布 | 更新检查 | `UpdateChecker.kt` / `Updater.kt` / `ApkProvider.kt` |

Android 端 30 多个 Kotlin 文件中，真正的 UI 只有 `ui/` 下几个文件；主体代码在 `core/`、`service/`、`priv/`。PC 端是三个 C# 项目：`MuseWrite.Core` 承载网络、解析、降级、配置迁移、日志等业务与基础设施，`MuseWrite.App` 承载 WPF 窗口、托盘、热键与 Win32 系统集成，`MuseWrite.SelfTest` 承载离线自检。

一句话：**没有远端后端，不等于没有后端逻辑；它是把应用服务、领域逻辑和数据适配都放在本机客户端里的 full-stack local app。**

### 9.3 这个系统的“后端”到底是谁

从数据流看，系统的远程计算后端是**用户配置的模型服务**：

```text
本机客户端（UI + 应用服务 + 领域管线 + 本地存储）
        │  HTTPS/HTTP、Bearer API Key、OpenAI Chat Completions
        ▼
用户配置的模型推理服务（外部后端 / BYO backend）
        ▲
        └── GitHub Releases：只负责版本分发与更新检查，不参与业务数据
```

因此更准确的架构标签是：

> **Contract-driven dual-client + BYO inference backend（契约驱动双端客户端 + 自带推理后端）**。

### 9.4 如果课程或老师要求必须有自建后端，应该怎么改

这不是当前产品的必需项，但如果要做成“前端 + 后端”展示，可以在不破坏 local-first 的前提下增加一个**可选的薄服务端**：

- 模型 API 网关：统一代理 OpenAI 兼容请求、托管 Key、限流与用量统计；
- 提示词 / 厂商预设 / 错误码下发：替代手工同步资源，提供版本化配置；
- 可选的配置 / Key 加密同步服务；
- 可选匿名遥测统计（默认关闭）。

这属于新增产品形态（多一个服务端部署与运维成本），不是修 bug；当前架构既然已经明确没有自建服务端，就应该把“无后端服务器、客户端内分层、自带模型推理后端”讲清楚，而不是硬说有一个不存在的服务端。
