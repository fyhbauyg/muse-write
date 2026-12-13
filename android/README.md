# Android 端（t3 / android-dev）— 灵感续

契约见 `../spec/CONTRACT.md`（v1 FROZEN）。本目录只放 Android 实现，不改 `spec/` 与 `shared/`。

- 包名 / applicationId：`com.congge.musewrite`
- minSdk 26 / targetSdk 34 / compileSdk 36（本机 SDK 只装了 android-36、android-37.0）
- 依赖：kotlinx-coroutines-android 1.8.1、okhttp 4.12.0、dev.rikka.shizuku:api+provider 13.1.5
- 不依赖 AppCompat / Material：设置页与悬浮面板都是代码构建的原生控件，减依赖、减体积

## 构建

本机默认 `JAVA_HOME` 是 jdk-1.8，AGP 8.13 需要 JDK 17+；`gradle.properties` 里已写死
`org.gradle.java.home=C:/Program Files/Java/jdk-17`，命令行构建时也要把 jdk-17 放到 PATH：

```bash
# 本机可用的 Gradle 8.14.3（.gradle/wrapper/dists 里有一份完整的 -all 分发）
export PATH="/c/Program Files/Java/jdk-17/bin:$PATH"
G="<GRADLE_HOME>/bin/gradle"
cd muse-write/android
"$G" assembleDebug        # 或 assembleRelease
```

Windows 下也可直接双击 / 调用 `build-debug.bat`（内部已固定 jdk-17 与 Gradle 路径）。

仓库源：`dl.google.com` 在本机不可达，`settings.gradle.kts` 优先走 aliyun 镜像，
Maven Central 直连可用（Shizuku 的 api/provider 在 Central）。

## 签名

- `keystore.properties` + `keystore/musewrite-release.jks` 是本机 release 签名，**已 gitignore，不提交**。
- 模板见 `keystore.properties.example`；换机器按注释里的 keytool 命令重新生成一份即可。
- 没有 keystore 时 `assembleRelease` 会回退到 debug 签名（便于 CI 出包，正式分发请补齐）。

## 目录

```text
android/app/src/main/
├─ AndroidManifest.xml        # 悬浮窗/前台服务(specialUse)/无障碍/ShizukuProvider
├─ assets/                    # sync 产物：prompt/continue_v1.txt、errors.json、config.schema.json
├─ aidl/com/congge/musewrite/priv/IRemoteService.aidl   # Shizuku UserService 的 binder
├─ res/values, res/xml, res/drawable
└─ java/com/congge/musewrite/
   ├─ MuseWriteApp.kt         # Application：错误码表预加载
   ├─ contract/Contract.kt    # 直接拷自 shared/reference/sanitize.kt（逻辑未改，仅换包名）
   ├─ core/                   # MwConfig / MwErrors / PromptPack / ContextWindow / MwLog / HttpLlmClient / Generator
   ├─ priv/                   # PrivilegedBridge 两级实现：ShizukuBridge(Sui) + SuBridge + BridgeManager + UserService
   ├─ service/ReaderService.kt       # 无障碍：读光标上文 + SET_TEXT 回填 + 剪贴板兜底
   ├─ service/FloatBallService.kt    # 悬浮球 + 三候选卡片 + 自定义提示面板 + 常驻通知
   └─ ui/                     # MainActivity（状态/一键启动）、SettingsActivity（图形化设置）、UiKit
```

## 契约落点

| 契约条目 | 实现 |
|---|---|
| I1 候选恒 3 | `Contract.CANDIDATE_COUNT=3`；UI 只渲染三条；`candidate_count` 只读 |
| I2 提示词唯一真源 | 只读 assets 副本，`node ../shared/scripts/sync_prompt.mjs` 后再构建 |
| I3 配置同名 | SharedPreferences 键名 = CONTRACT §1 字段名；可导入导出 config.json |
| I4 密钥打码 | `MwLog.redact` 抹掉 api_key / Authorization / key|token|secret；日志只记长度与 req_id |
| §2.1 上文抽取 | `ContextWindow.extract`：按 context_chars 截尾并向前对齐到句末之后 |
| §3.2/3.3/3.4 | `Contract.extractCandidateTexts/cleanCandidate/dedupeList`（与参考实现逐字一致） |
| §3.5 降级链 | `Generator`：主请求 → 整包重试(temperature+0.05) → 并发单条补足({{AVOID}}) → local_fallback |
| §4.2 回填 | `ReaderService.writeBack`：ACTION_SET_TEXT + ACTION_SET_SELECTION → ACTION_FOCUS 重试 → 剪贴板 + ACTION_PASTE → MW-E142 |
| §6.4 特权通道 | `BridgeManager`：probe 缓存 30s，SHIZUKU → SU → NONE，失败清缓存降级重试一次 |
| §6.5 UI 状态 | 设置页/首页顶部一行「特权通道：Sui(Shizuku) 就绪 / su 就绪 / 受限模式」+ 重新探测 + 去授权 |

## 权限与授权步骤（真机）

1. **无障碍**：设置 → 无障碍 → 已下载的服务 → 灵感续 · 读文与回填 → 打开。
2. **悬浮窗**：首页「悬浮窗权限 · 去允许」。
3. **通知**（Android 13+）：首次启动会请求 POST_NOTIFICATIONS。
4. **Sui（一级特权通道）**：拨号盘输入 `*#*#784784#*#*` 打开 Sui 管理界面 →
   给「灵感续」允许 root。之后首页/设置页「重新探测通道」显示「Sui(Shizuku) 就绪」。
   已内置 `dev.rikka.shizuku:api+provider` 与 `${applicationId}.shizuku` authority，不需要装 Shizuku 本体。
5. **su 兜底**：Sui 没授权时自动降级到 `su -c`（首次会弹 Magisk 授权框）。
6. 两通道都没有时进入受限模式：只有无障碍可用（主链路不受影响）。

## 装包自测

```bash
adb -s <DEVICE> install -r app/build/outputs/apk/debug/app-debug.apk
adb -s <DEVICE> shell am start -n com.congge.musewrite/.ui.MainActivity
```

## 说明 / 与契约的差异

- CONTRACT §1.0 里 Android 外部目录写的是 `/sdcard/Android/data/com.musewrite/files/logs`；
  实际 applicationId 按任务要求是 `com.congge.musewrite`，所以 `log_dir` 默认留空，
  运行时用 `getExternalFilesDir(null)/logs` 解析（即 `…/com.congge.musewrite/files/logs`）。
  字段名与语义不变，导出的 config.json 与 PC 端仍可互拷。
- 特权通道不参与中文回填（§4.2 备注）：`input text` 只支持 ASCII，会变问号。
- `android:usesCleartextTraffic="true"`：契约允许 http:// 端点（默认 127.0.0.1:8080），
  Android 9+ 默认禁明文，必须显式打开，否则所有请求都会以 MW-E101 失败。

## 真机自测记录（Redmi M2007J22C / Android 12，2026-12-13）

| 项 | 结果 |
|---|---|
| `gradle assembleDebug` / `assembleRelease` | BUILD SUCCESSFUL（AGP 8.13.0 + Gradle 8.14.3 + JDK 17） |
| `adb install -r` | Success；release APK 由本地 keystore 签名（SHA-256 0097f640…） |
| 首页/设置页 | 全中文图形化，状态行显示 无障碍/悬浮窗/通知/配置检查/特权通道 |
| 特权通道 | Sui 未授权且 su 被拒 → `受限模式（仅无障碍）· Shizuku 未授权; su 不可用: Permission denied`；Magisk 放行后 → `su 就绪 · Shizuku 未就绪，改用 su` |
| 悬浮球 | TYPE_APPLICATION_OVERLAY 显示、可拖动；前台服务常驻通知（3 个动作） |
| 无障碍读取 | 枚举到 5 个窗口根节点；debug 日志 `candidate android.widget.EditText len=… score=…`、`no editable target; roots=5 detail=…` 均按预期 |
| 错误面板 | MW-E140 / MW-E141 / MW-E160 / MW-E101 均按契约显示中文主句 + 下一步 + 「去开启无障碍 / 再试一次 / 关闭」 |
| 生成链路 | 读到上文后发起请求，日志按 §8 打 `req_id=… attempt=… error=MW-E101`，硬错误只按 retry_max 重试，不进降级链 |

未在真机跑通的一项：**小米便签的正文不向无障碍暴露文本**（只有标题是 `EditText` 且 `text` 为空），
所以用便签做端到端演示时只能得到 MW-E160。换到微信/QQ/浏览器地址栏这类标准输入框即可；
如需复现，可用 `node tools/mock-openai.mjs 18080` + `adb reverse tcp:18080 tcp:18080`，
把 `endpoint` 指到 `http://127.0.0.1:18080/v1/chat/completions`，三条候选由内置 mock 返回。
