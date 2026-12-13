# t5 一审 + 二审报告：pc/ 与 android/ 逐文件代码审查

审查对象：muse-write 工作区磁盘实现（非声明）。方法：OPS 只读读文件 + grep 取证 + 只读命令探测。
结论：**退回（needs_revision）**。二审结论：**阻断推送**。

- 阻断级（blocker）4 条，高（high）5 条，中（medium）10 条，低（low）6 条。
- 每条带文件:行号；行号来自本轮实际读取，可直接定位。

---

## 一、二审（隐私/密钥/可提交性）—— 结论：阻断推送

### B-1 [blocker] 发布私钥与口令同处一目录，且明文
`android/keystore.properties:1-4`
```
1|storeFile=keystore/musewrite-release.jks
2|storePassword=<REDACTED>
3|keyAlias=musewrite
4|keyPassword=<REDACTED>
```
`android/keystore/musewrite-release.jks` 实测存在（2734 B，ls 输出 `-rwxrwxrwx ... musewrite-release.jks`）。
拿到这两个文件即可签发同包名（`com.congge.musewrite`）release 覆盖安装。**要求：口令移出仓库（环境变量/本机凭据库），jks 移出工作区或至少移出任何将被提交的路径。**

### B-2 [blocker] 工作区不是 git 仓库 → 两个 .gitignore 全部不生效
```
$ git rev-parse --is-inside-work-tree
fatal: not a git repository (or any of the parent directories): .git
NOT_A_GIT_REPO
```
`android/.gitignore`（14 行，含 keystore.properties / *.jks / build/ / local.properties）与 `pc/.gitignore`（含 dist/ / build/ / *.spec）只是文件，未经 git 索引。任何一次 `git init && git add -A` 会把下列内容一次性入库：
- `pc/dist/MuseWrite.exe` 11923578 B、`pc/dist/灵感续.exe` 11923578 B（两个同尺寸二进制）
- `pc/build/MuseWrite/*`（PyInstaller 中间产物，含 `Analysis-00.toc` 195388 B）
- `android/app/build/**`（113 个受检文件里绝大部分）
- `android/local.properties`、`android/keystore.properties`、`android/keystore/*.jks`
**阻断推送**：先 `git init` + 落地忽略规则 + 清除私钥文件，才谈任何 commit/push。

### B-3 [high] 个人绝对路径 / 内网 IP / 设备序列号落在待提交范围
grep 计数（`<LAN_IP_PREFIX>.x.x | <USERPROFILE> | <DEVICE>`）：
- `qa/REPORT.md`：12 处
- `android/README.md`：2 处（含 `G="<GRADLE_HOME>/bin/gradle"`、`adb -s <DEVICE> shell ...`）
- `qa/logs/android-20261213.log`：1 处
- `qa/tmp/musewrite.xml`：1 处
另有 `qa/tmp/magisk.db`（65536 B，Magisk 授权库）。这些不属于源码交付物。

### B-4 [medium] 构建脚本硬编码本机路径（换机即不可构建）
- `android/build-debug.bat:6` `set "GRADLE_HOME=<GRADLE_HOME>"`
- `android/local.properties:2` `sdk.dir=C\:\\Users\\congge\\AppData\\Local\\Android\\Sdk`
- `android/gradle.properties:3` `org.gradle.java.home=C:/Program Files/Java/jdk-17`
建议：build-debug.bat 改为探测 `gradlew.bat`/环境变量，java.home 从 `JAVA_HOME` 取。

### B-5 [low] 源码含 sk- 前缀常量（密钥扫描器会命中）
`pc/muse_write.py:2959-2970`：`logger.add_secret("sk-selftest-123456")`、断言日志无明文。exe 内实测 grep 不到该串（PyInstaller 压缩），但源码在库内会被规则命中。改成 `selftest-key-123456` 即可。

---

## 二、一审：功能正确性与边界

### A-1 [blocker] Android 自定义提示面板会读到自己面板的输入框
链路：`FloatBallService.kt:533-576` `showPromptPanel()` → `574 showPanel(root, focusable = true)` → `575 input.requestFocus()`；用户点"生成" → `567-570 startGenerate(p)` → `591 reader.readContext(...)` → `ReaderService.kt:166 currentTarget()` → `101-110 roots()` 把 `rootInActiveWindow` 排在首位、**不排除自身包名** → `117-151 findEditable()` 命中面板里的 EditText（有文字时 score≥10）。
对照证据：同一文件的 `onAccessibilityEvent` 明确排除了自身包名 —— `ReaderService.kt:74-75`
```
74|        val pkg = event.packageName?.toString() ?: return
75|        if (pkg == packageName) return
```
说明作者本意要排除自身窗口，但 `roots()` 漏了同样的过滤。
后果：走"长按→自定义提示→生成"这条路时，上文取到的是用户刚输入的那句提示词，候选质量崩坏；t4 的真机证据只覆盖了"点悬浮球直接生成"，未覆盖此路。
修复：`roots()` 里 `if (w.packageName?.toString() == packageName) continue`，或 `currentTarget()` 丢弃 root.packageName == packageName 的根。

### P-1 [high] PC 取上文会永久吃掉用户原本的剪贴板
- `muse_write.py:1534-1536`：`before = clipboard_get_text()` 只用来比较，**从不回写**；紧接着 `1536 send_ctrl(VK_C)` 覆盖剪贴板。
- `muse_write.py:2557-2559`：`backup = clipboard_get_text()` —— 此时剪贴板已经是"被 Ctrl+C 覆盖后的选中文本"。
- `muse_write.py:2572-2573`：700 ms 后 `clipboard_set_text(backup)` 还原的也是这份被覆盖的内容。
结论：从按下生成热键那一刻起，用户剪贴板原有内容不可恢复（连按 Esc 取消也一样）。
修复：capture 前取 backup，capture 完成后立即还原一次，insert 前再取一次真正的 backup。

### P-2 [high] 取上文以"剪贴板内容变化"判定，内容相同即必然失败
`muse_write.py:1541-1544`
```
1541|        current = clipboard_get_text()
1542|        if current and (len(current), current[:200]) != before_hash:
```
用户刚复制过同一段文本（或反复对同一句按生成）时 `(len, 前200)` 不变 → 判定"没取到"，退化到 WM_GETTEXT/WM_COPY，标准 Edit 也可能失败。t4 的 F2（WinUI3 记事本取不到）只是这一缺陷的一个外化表现。
修复：用 `GetClipboardSequenceNumber()` 前后的序号差判定是否发生了新复制，不再比较内容。

### P-3 [medium] allow_insecure_http 一个开关同时关掉 TLS 证书校验
`muse_write.py:931-933`
```
931|    if parts.scheme == "https":
932|        context = ssl._create_unverified_context() if cfg.get("allow_insecure_http") else None
```
为连本机 `http://127.0.0.1:8080` 打开该开关的用户，之后改用 https 端点时证书校验被静默关闭。应拆成独立的 `allow_insecure_tls`（默认 false）。

### A-2 [medium] Android 完全不读 insert_mode / insert_restore_focus / insert_paste_delay_ms
全仓 grep（`insert_mode|context_mode|insert_restore_focus|insert_paste_delay_ms`）在 Android 侧只命中：schema、`MwConfig.kt:78-80` 默认值、`SettingsActivity.kt:129` 一行说明文字。回填实现硬编码：`FloatBallService.kt:630 reader.writeBack(c.text, cfg.appendAtCursor)`、`ReaderService.kt:203-249`（set_text → focus 重试 → paste）。
且默认值与 schema 不一致：`MwConfig.kt:78 "insert_mode" to "accessibility_set_text"` vs `config.schema.json:250 "default": "clipboard_paste"`。
后果：PC 导出 config.json（clipboard_only）导入 Android 后，Android 仍会写回输入框 —— 跨端"同名同义"被打破。

### A-3 [medium] Android 每条日志都全目录扫描，且发生在主线程
`MwLog.kt:47-59 write()` 内每行都调 `57 prune(d)` → `62-68` `d.listFiles()` + 逐文件 `lastModified()`。
调用点 `ReaderService.kt:135-138` 对**每个候选节点**写一条 DEBUG；而 `readContext` 由 `FloatBallService.kt:591` 在主线程调用（`scope = ... Dispatchers.Main.immediate`，`FloatBallService.kt:93`）。
对照 PC 侧同类清理做了节流：`muse_write.py:788-792` `if now - self._last_purge < 3600: return`。
修复：prune 加时间节流 + 日志写移出主线程。

### A-4 [medium] AccessibilityNodeInfo 未回收（常驻服务）
- `ReaderService.kt:82` `val source = event.source ?: return` —— 取得后从不 `recycle()`
- `ReaderService.kt:145-148` `node.getChild(i)` 入队后不回收
- `ReaderService.kt:103-108` `rootInActiveWindow` / `windows[].root` 同样不回收
只有 `rememberEditable`（`92-98`）做了 `obtain` + `recycle` 配对，说明作者知道这套规则但没覆盖全。

### A-5 [medium] 每次生成都新建 OkHttpClient
`Generator.kt:32` `val client = HttpLlmClient(ctx, cfg, log)`（每次 generate 一处），`HttpLlmClient.kt:33` 构造函数里 `OkHttpClient.Builder()...build()` → 新连接池 + 新 Dispatcher，无连接复用。

### A-6 [medium] Android 剪贴板兜底不还原
`ReaderService.kt:231 copyToClipboard(candidate)` → `260-265` 直接 `setPrimaryClip`，无还原；PC 侧有 700 ms 还原（`muse_write.py:2572-2573`）。双端行为不一致。

### A-7 [medium] 4 个高权限声明无任何代码引用
`AndroidManifest.xml`：`17 WRITE_SECURE_SETTINGS`、`20 QUERY_ALL_PACKAGES`、`23 MANAGE_EXTERNAL_STORAGE`、`29 PACKAGE_USAGE_STATS`。对 `UsageStatsManager|getInstalledPackages|Settings.System.put|Environment.isExternalStorageManager` 的 grep 在整个 `app/src/main` 只返回这 4 行 Manifest 本身。权限面虚高，商店审核与隐私审计都会卡。

### P-4 [medium] HotkeyManager 线程状态字段共享，重复保存设置会泄漏全局热键
`muse_write.py`：
- `1742-1753 stop()`：只在 `self._thread_id` 非 0 时发 `WM_QUIT`，然后 `join(1.5)`
- `1759` 新线程写 `self._thread_id`；`1798 finally` 把它清 0
- `1763` `self._registered.append(...)`；`1787-1792` 遍历同一个 list 后 `self._registered = []`
若 `_ready` 之前或 1.5 s 内没退出，新旧两个热键线程并存：同 id 的 `RegisterHotKey` 在第二个线程必失败（错误进 `errors` → MW-E170 弹窗），旧线程 `finally` 把 `_thread_id` 清 0 后，后续 `stop()` 再也发不出 `WM_QUIT`、`_registered` 被清空 → 这 8 个热键占着不放，直到进程退出。
修复：thread_id / registered 改成线程局部，或每次 start 重建 manager 实例。

### P-5 [medium] 剪贴板还原用 threading.Timer，非 daemon 且并发乱序
`muse_write.py:2572-2573` `threading.Timer(0.7, lambda v=backup: clipboard_set_text(v)).start()`。快速连续回填 3 条时 3 个 Timer 各写一次，最终剪贴板内容取决于调度顺序（可能回滚到更早的 backup）；非 daemon 线程还会拖住退出。

### P-6 [low] 激活目标窗口失败被忽略，粘贴可能打进别的前台窗口
`muse_write.py:2560-2562` `if cfg.get("insert_restore_focus", True): activate_window(hwnd); time.sleep(0.08)` —— `activate_window` 的 bool 返回值（1366-1391）无人接收；前台锁（`SetForegroundWindow` 受限）时 `SendInput(V)` 会发给当前真正的前台窗口。

### P-7 [low] 非法热键只写日志，界面无提示
`muse_write.py:2433-2438 add()`：`parse_hotkey` 抛 `ValueError` 只 `log.warn` 并 return；`_warn_hotkeys`（2423-2428）只汇总 `RegisterHotKey` 失败。设置页保存时虽然有 `collect()` 校验（2311-2315），但配置文件被外部改坏时用户只能翻日志。

### P-8 [low] release 未混淆，proguard 规则形同虚设
`app/build.gradle.kts:41 isMinifyEnabled = false`，`proguard-rules.pro` 7 条 keep 规则全部不生效；`IRemoteService`、Shizuku 调用链以原名留在 APK 里。

### A-8 [low] BootReceiver exported=true 且无 permission 保护
`AndroidManifest.xml:63-73`：`android:exported="true"` 收 `BOOT_COMPLETED/QUICKBOOT_POWERON/MY_PACKAGE_REPLACED/USER_UNLOCKED`，无自定义权限 → 任意应用可构造同名广播触发前台服务启动。系统广播本身不需要 exported=true 才能收到。

### A-9 [low] UserService.destroy() 在 Shizuku 宿主进程里 System.exit(0)
`priv/UserService.kt:20-23`。官方示例写法，但一旦被误调会连带结束 Sui/Shizuku 的 UserService 进程；命令入口应只放行常量表里的命令（`BridgeManager.kt:92-107` 目前确实只有 3 条，但 `exec(String)` 是全开放字符串）。

---

## 三、通过的项（已实证，不是口头声明）

| 项 | 证据 |
|---|---|
| 密钥不硬编码，只从 config/env 读 | `muse_write.py:886-895 resolve_api_key`；`MwConfig.kt:158-162 apiKey`；grep 全仓无 sk-/ghp_ 真实密钥 |
| 日志密钥打码 | `muse_write.py:744-755`（secrets 集合 + api_key/Authorization/Bearer 三类正则）；`MwLog.kt:70-79`（四道正则） |
| 契约只读字段强制 | `muse_write.py:283-285`（candidate_count=3、schema_version）、`2307-2310`（collect 强制）、`validate_config:239-242`（const/enum） |
| 超时/重试分层正确 | PC `951-960` connect 与 read 分离、`1028-1032` 只对 retryable 退避重试；Android `HttpLlmClient.kt:34-37` 三超时 + `retryOnConnectionFailure(false)`、`149-156` 401/403/404 不重试、429/5xx 重试 |
| 取消是"真取消" | `HttpLlmClient.kt:116-127` `invokeOnCancellation { call.cancel() }`；PC `1020/1152/1168` cancel_event 检查 |
| 浮窗不抢焦点 | PC `1614-1618` WS_EX_NOACTIVATE|TOOLWINDOW|TOPMOST + `1629-1630` SWP_NOACTIVATE；Android 待触发/生成中/结果/失败面板一律 `FLAG_NOT_FOCUSABLE`（`360-364`，调用点 414/427/467/525） |
| 配置健壮性 | `sanitize_config:271-286` 未知键丢弃、缺省补齐；`save_config:351-358` tmp+os.replace 原子写；`load_config:314-345` 旧路径迁移；Android `MwConfig.kt:105-121` unknown 收集 |
| 无障碍不自触发 | `ReaderService.kt:73-75`（suppress + 自身包名过滤）、`217`、`246-248`（600 ms 后复位） |
| 回填三级兜底 + 错误码 | `ReaderService.kt:217-249` set_text → focus 重试 → paste → MW-E142；`251-258` 光标复位 |
| 断网/超时映射到契约错误码 | `HttpLlmClient.kt:135-144`（E110/E101）、`146-156`（E102/E103/E104/E111/E112）；`muse_write.py:967-992` 同构；中文文案来自 errors.json |
| 降级链与契约同序 | PC `1136-1182`（①主请求②整包重试③单条补足④local_fallback）、`1180` 仅 local_fallback=true 才走第 4 级；Android `Generator.kt:36-135` 同序 + `budget = request_timeout_ms*3` 兜底 |

---

## 四、判定与放行清单

**判定：退回（needs_revision）。二审：阻断推送。**

放行前必须完成：
1. 移除/隔离 `android/keystore.properties` 与 `android/keystore/musewrite-release.jks`；口令改环境变量（B-1）。
2. `git init` 落地忽略规则并验证 `git status` 干净：dist/、build/、local.properties、*.jks、qa/tmp/、qa/shots/ 不入库（B-2、B-3）。
3. 修 A-1（roots 排除自身包名）——这是唯一影响主功能正确性的 blocker。
4. 修 P-1、P-2（剪贴板丢失、复制判定）——直接影响"取上文→回填"这条核心链。
5. 补齐 A-2（Android 读 insert_mode）或把该字段在 schema 标注"PC 专用"，二者取一，但必须与 CONTRACT §1"同名同义"一致。
6. A-3、A-4、A-5、P-4 列为本迭代必修（性能/泄漏/热键），可与上一条并行。
7. B-4、A-7、P-3、P-8、A-8、A-9 可留到下个迭代，但需在 README 登记为已知项。
