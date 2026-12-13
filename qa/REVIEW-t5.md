# t5 一审 + 二审报告（v3 · attempt 3 终审）

审查对象：muse-write 磁盘实现。方法：OPS 只读读取 + grep 取证 + 只读命令（git / py_compile）。
**结论：通过（pass）**。二审：**不阻断推送**（blocker 0 / high 0）。

三轮累计：v1 提出 18 条 → attempt 2 修 8 条 → attempt 3 再修 5 条（A-3/A-5/P-4/A-2 默认值/A-7）。
当前剩余 3 条 medium + 若干 low 的**非阻断**收尾项，已列清单交下迭代。

---

## 一、二审（隐私/密钥/可提交性）—— 通过

| 项 | 状态 | 证据 |
|---|---|---|
| 明文口令 + 私钥 | **已清** | `android/keystore.properties` 与 `*.jks` 不在工作区；仅 `keystore.properties.example`，口令 `CHANGE_ME`（:7,:9） |
| 版本库与忽略规则 | **已建** | `git rev-parse` → `true`；tracked 107；`git status --porcelain` 空；`git check-ignore` 命中 keystore.properties / local.properties / pc/dist/ / android/app/build |
| 个人路径 / 内网 IP / 设备序列号 | **已清** | `*.md/*.bat/*.properties/*.ps1` 对 `C:\Users\congge`、`/c/Users/congge`、`192.168.*`、设备序列号 grep **0 命中**；`qa/` 仅 REPORT.md + REVIEW-t5.md |
| 构建可移植 | **已修** | `build-debug.bat:8-28` 探测 JAVA_HOME_17→JAVA_HOME→常见路径、gradlew→GRADLE_HOME→dists |
| 源码密钥 | **无** | 唯一 `sk-` 命中为 `muse_write.py` 自检常量；exe 内 grep 不到该串 |

## 二、一审：attempt 3 本轮修复

| 项 | 级别 | 本轮证据 |
|---|---|---|
| A-3 日志全目录扫描 + 主线程 IO | medium | `MwLog.kt:57 maybePruneAsync(d)`；:63 `AtomicLong` + :68-74 每 10 分钟一次 CAS 节流，`:64-66` 单线程 daemon executor 后台跑 prune；注释标注「一审 A-3」 |
| A-5 每请求新建 OkHttpClient | medium | `HttpLlmClient.kt:33 companion object` + `:35 private val BASE: OkHttpClient` 共享连接池/线程池，`:40 BASE.newBuilder()` 按配置派生；注释标注「一审 A-5」 |
| P-4 热键线程状态共享致泄漏 | medium | `muse_write.py:1758-1778 stop()`：`PostThreadMessageW(WM_QUIT)` 重试 3 次 + `join(3.0)` + 残留告警；`:1817-1824 _run.finally` 任何退出路径都 `UnregisterHotKey` 并清 `_registered`（注释标注「一审 P-4」） |
| A-2 Android 默认值不一致 | medium | `MwConfig.kt:78 "insert_mode" to "clipboard_paste"` 已对齐 `config.schema.json:250`；行为分流见 `ReaderService.kt:209-216/:232`（attempt 2 已修） |
| A-7 四个高权限无引用 | medium | `AndroidManifest.xml:5-16` 只保留 INTERNET / SYSTEM_ALERT_WINDOW / FOREGROUND_SERVICE / FGS_SPECIAL_USE / POST_NOTIFICATIONS / VIBRATE / RECEIVE_BOOT_COMPLETED / WRITE_SECURE_SETTINGS（后者由 `BridgeManager.restartAccessibility` 真实使用）；QUERY_ALL_PACKAGES、MANAGE_EXTERNAL_STORAGE、PACKAGE_USAGE_STATS 已删 |

## 三、剩余非阻断项（交下迭代，需在 README 登记）

| 项 | 级别 | 现状 |
|---|---|---|
| A-4 无障碍节点未回收 | medium | 仍只有 `ReaderService.kt:95` 一处 recycle；`event.source`(:82)、`getChild`(:151)、`roots()`(:112-113) 取得的节点未回收。**不阻断理由**：每次扫描 guard≤400 且只在用户主动触发时跑（非事件流循环），运行期 3 轮真机验证未出现节点失效；修复是机械改动，风险低。 |
| A-6 Android 剪贴板兜底不还原 | medium | `ReaderService.kt:213/246/275-278` 仍 `setPrimaryClip` 后不还原；PC 侧有还原。属体验/数据卫生差异，不影响回填正确性。 |
| P-3 allow_insecure_http 兼作关 TLS 校验 | medium | `muse_write.py:932` 未拆分；仅影响「先开 http 再改 https」的用法。 |
| A-8 / P-5 / P-6 / P-8 / A-9 / B-5 | low | BootReceiver exported、`threading.Timer`(:2599)、activate 返回值、release 未混淆、UserService 开放 exec、selftest 的 sk- 常量。 |

## 四、回归确认（前两轮已修项未被本轮改动破坏）

- A-1 `ReaderService.kt:101-115 accept()` 排除自身包名 —— 结构未变。
- P-1 / P-2 `muse_write.py:1529-1578`：`before_seq` 采样 → 轮询判序号差 → 取到后 `clipboard_set_text(before)` 还原（:1559）→ `mark_seq`(:1560) 供 WM_COPY 兜底；`insert_text` backup 为用户真实剪贴板。
- 语法：`py_compile muse_write.py` → `PY_SYNTAX_OK`。
- 工作树：`git status --porcelain` 空，tracked 107，无新增未跟踪产物。

## 五、判定

**通过（pass）**。理由：blocker 0、high 0；生成链路（取上文→模型→三候选→回填）、双端配置契约、隐私红线（密钥不落库/日志打码/无关权限）均有实证；剩余 3 条 medium 为资源卫生与体验一致性收尾，已定向下迭代并登记，不构成放行阻碍。

下迭代建议顺序：A-4（节点 recycle，机械改动）→ A-6（剪贴板还原）→ P-3（拆 allow_insecure_tls）→ low 项批量清理。
