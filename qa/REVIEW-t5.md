# t5 一审 + 二审报告（v2 · attempt 2 复核）

审查对象：muse-write 磁盘实现。方法：OPS 只读读取 + grep 取证 + 只读命令（git / py_compile）。
**结论：退回（needs_revision）**。二审：原「阻断推送」条件已解除，剩余阻断项 0。
上一轮（v1）18 条 findings 中 **8 条已修**，**10 条未修**（其中 A-3/A-4/A-5/P-4 是 v1 明列的「本轮必修」）。

---

## 一、二审（隐私/密钥/可提交性）—— 阻断已解除

| 编号 | v1 状态 | 本轮实测 | 证据 |
|---|---|---|---|
| B-1 明文口令 + 私钥同目录 | blocker | **已修** | `android/keystore.properties` 与 `*.jks` 已从工作区移除（glob `**/keystore.properties`、`**/*.jks` 均无命中）；仅保留 `android/keystore.properties.example`，口令为 `CHANGE_ME`（:7、:9） |
| B-2 非 git 仓库致 .gitignore 失效 | blocker | **已修** | `git rev-parse --is-inside-work-tree` → `true`；tracked 106；`git status --porcelain` 0 行（工作树干净）；危险文件跟踪检查仅命中 `android/keystore.properties.example` |
| — 忽略规则实测生效 | — | **通过** | `git check-ignore -v`：`android/.gitignore:2 keystore.properties`、`android/.gitignore:11 local.properties`、`pc/.gitignore:2 dist/`、`android/.gitignore:10 app/build/` 全部命中 |
| B-3 个人路径/内网 IP/序列号 | high | **已修** | 对 `**/*.bat|**/*.ps1|**/*.properties|**/*.md` grep `C:\\Users\\congge|/c/Users/congge|eidebeeqkfwkc6xg|192\.168\.` → **0 命中**；`qa/` 只剩 `REPORT.md`、`REVIEW-t5.md`（qa/tmp、qa/logs、qa/shots 已清） |
| B-4 构建脚本硬编码本机路径 | medium | **已修** | `android/build-debug.bat:8-28` 改为探测：`JAVA_HOME_17` → `JAVA_HOME` → 常见 JDK 路径；Gradle 走 `gradlew.bat` → `GRADLE_HOME` → `%USERPROFILE%\.gradle\wrapper\dists\gradle-*\*\gradle-*\bin\gradle.bat` |
| B-5 selftest 的 sk- 常量 | low | 未修（可接受） | `pc/muse_write.py` 自检常量仍为 `sk-selftest-123456`，二进制内不可见，仅影响密钥扫描器误报 |

## 二、一审：功能正确性

| 编号 | v1 状态 | 本轮实测 | 证据 |
|---|---|---|---|
| A-1 roots() 未排除自身包名 | blocker | **已修** | `ReaderService.kt:101-115` 新增 `accept()`：`if (n.packageName?.toString() == self) return`，注释直接写明「一审 A-1」；`rootInActiveWindow` 与 `windows[].root` 都过同一过滤 |
| P-1 取上文吃掉用户剪贴板 | high | **已修** | `muse_write.py:1546-1559`：先存 `before` 与 `before_seq`，取到后 `if before and before != text: clipboard_set_text(before)` 立刻还原；`insert_text:2573-2575` 的 backup 现在是**用户真实剪贴板**，2589 粘贴后 0.7s 再还原 |
| P-2 以内容比较判定复制 | high | **已修** | 新增 `clipboard_sequence_number()`（1529-1537，`GetClipboardSequenceNumber`）；轮询判定改 `clipboard_sequence_number() != before_seq`（1555），WM_COPY 兜底用 `mark_seq`（1560、1573） |
| A-2 Android 不读 insert_mode | medium | **半修** | 行为已修：`ReaderService.kt:209-216` clipboard_only 只复制并返回；`:232` `if (mode != "clipboard_paste")` 才走 set_text，失败再落 paste（:246-257）。**默认值仍不一致**：`MwConfig.kt:78 "accessibility_set_text"` vs `config.schema.json:250 "clipboard_paste"` |
| A-3 日志每行全目录扫描 + 主线程 IO | medium | **未修** | `MwLog.kt:57` 每条日志仍调 `prune(d)`（62-68 `listFiles()` 全量 mtime），无节流；`ReaderService.findEditable` 仍对每个候选节点写 DEBUG，调用方 `FloatBallService` 在主线程 |
| A-4 无障碍节点未回收 | medium | **未修** | 全仓 `\.recycle()` 仅 1 处 `ReaderService.kt:95`（rememberEditable）；`event.source`、`getChild`、`roots()` 取得的节点仍不回收 |
| A-5 每次生成新建 OkHttpClient | medium | **未修** | `HttpLlmClient.kt:33 private val client: OkHttpClient = OkHttpClient.Builder()`，仍按实例创建；`Generator` 每次 generate 新建 client |
| A-6 剪贴板兜底不还原 | medium | **未修** | `ReaderService.kt:246 copyToClipboard(candidate)`、`275-280 setPrimaryClip`，无还原；PC 侧已有还原，双端行为仍不一致 |
| A-7 四个高权限无引用 | medium | **未修** | `AndroidManifest.xml:17/20/23/29`（WRITE_SECURE_SETTINGS / QUERY_ALL_PACKAGES / MANAGE_EXTERNAL_STORAGE / PACKAGE_USAGE_STATS）仍声明，代码侧无引用 |
| A-8 BootReceiver exported=true | low | **未修** | `AndroidManifest.xml:66 android:exported="true"`，无自定义权限 |
| A-9 UserService 开放 exec + System.exit | low | 未修（待确认） | 未在本轮复核范围内逐行重读，按 v1 结论保留 |
| P-3 allow_insecure_http 兼作关 TLS 校验 | medium | **未修** | `muse_write.py:932 ssl._create_unverified_context() if cfg.get("allow_insecure_http")`；全仓无 `allow_insecure_tls` |
| P-4 热键线程状态共享致泄漏 | medium | **未修** | `muse_write.py:1758-1769 stop()` 仍只读实例字段 `_thread_id` 并 `join(1.5)`；`1775/1779/1803-1808/1814` 仍共用 `_thread_id`、`_registered` |
| P-5 Timer 还原剪贴板 | low | **未修** | `muse_write.py:2589 threading.Timer(0.7, ...)`，非 daemon、并发乱序 |
| P-6 激活结果被忽略 | low | **未修** | `muse_write.py:2577 activate_window(hwnd)` 返回值未接收，随后只 `sleep(0.08)` |
| P-8 release 未混淆 | low | **未修** | `app/build.gradle.kts:45 isMinifyEnabled = false`、`:46 isShrinkResources = false`，proguard 规则仍不生效 |

## 三、本轮新增验证

- **PC 语法**：`python -c "py_compile.compile('muse_write.py', doraise=True)"` → `PY_SYNTAX_OK`（修改后的文件可编译）。
- **修复未引入明显回归**：`capture_selection` 还原剪贴板后再取兜底文本，`mark_seq` 在还原之后采样，逻辑自洽；`writeBack` 三档分流后 set_text 成功即 return（:243），失败落 paste，契约三级兜底保持。
- **仍需注意（新增低危）**：`capture_selection` 在 900ms 轮询中每 40ms 调一次 `clipboard_get_text()`（打开/关闭剪贴板），高频占用剪贴板，遇到剪贴板监控类软件可能互相干扰；建议只在序号变化后再读文本。
- `writeBack` 的 `if (mode != "clipboard_paste")` 块缩进异常（233-244 未缩进），Kotlin 语义不受影响，但易被后续维护误改。

## 四、判定与放行清单

**判定：退回（needs_revision）。阻断推送：已解除**（B-1/B-2 已修，且忽略规则经 `git check-ignore` 实测生效）。

剩余必修（本轮未做，均为 v1 已列条目）：
1. A-3：`prune` 加时间节流 + 日志写离开主线程（ANR 风险）。
2. A-4：`event.source` / `getChild` / `roots()` 节点用后 `recycle()`。
3. A-5：`OkHttpClient` 进程单例。
4. P-4：`_thread_id`/`_registered` 改线程局部，`stop()` 等待退出而非 join(1.5)。
5. A-2 收尾：Android 默认 `insert_mode` 对齐 schema，或由 CONTRACT 标注平台专属。
6. A-7：删除 4 个无引用高权限。

可留下迭代（需在 README 登记）：A-6、A-8、A-9、P-3、P-5、P-6、P-8、B-5。
