# 灵感续 MuseWrite — 双端联调 + 真机验证报告（t4 / qa）

- 时间：2026-12-13 16:05–16:27（Asia/Shanghai）
- 真机：<DEVICE> / Redmi M2007J22C（cannon）Android 12 / SDK 31 / 1080x2340@440dpi
- PC：Windows（<LAN_IP>），模型端点 127.0.0.1:8080（proxyv4.py → llama-server 8081，模型 Qwen3.5）
- 结论一句话：**双端主链路（触发 → 读上文 → 同一模型端点生成三句 → 回填）全部在真机/真桌面跑通，截图与日志留证；两项未通过：Sui(Shizuku) 授权链路（设备未安装 Sui/Shizuku，只能验证 su 兜底）、Windows 11 新版记事本取上文（WinUI3 无 Win32 编辑控件）。**

---

## 1. 通过项（含证据）

### 1.1 PC 端：exe → 全局热键 → 三候选 → 一键回填

| 步骤 | 结果 | 证据 |
|---|---|---|
| 启动打包产物 `pc/dist/灵感续.exe` | 正常启动，读取 `%LOCALAPPDATA%\MuseWrite\config.json` | `[app] start version=0.1.0 config=<USERPROFILE>\AppData\Local\MuseWrite\config.json` |
| 全局热键注册 | **9/9** 全部成功 | `[hotkey] registered=9/9` |
| Ctrl+Alt+Space 取上文 | 取到 30 字中文上文（Win32 WinForms 编辑器，走 WM_GETTEXT 兜底） | `[capture] hwnd=0x170770 method=wm_gettext ctx_chars=30 head=夜里他推开木门，屋里的灯还亮着一盏，桌面` |
| 请求 8080（不思考端口） | HTTP 200，2217ms | `[http] req_id=84dfbf37 status=200 elapsed_ms=2213`；代理日志 `16:22:40 >>> 127.0.0.1 POST /v1/chat/completions` → `200` |
| 三候选渲染 | n=3、未降级 | `[gen] req_id=84dfbf37 attempt=f level=0 elapsed_ms=2217 n=3 degraded=false` |
| 三候选悬浮窗 | 见 `qa/shots/pc_04_candidates.png`（三条中文候选 + 快捷键提示，568x285） | 截图 |
| Ctrl+Alt+1 回填 | 剪贴板粘贴模式写入目标窗口，33 字 | `[insert] hwnd=0x170770 len=33 mode=clipboard_paste` |
| 回填结果 | 编辑器在光标处追加候选 1，原文保留 | `qa/shots/pc_06_pasted.png` |
| 四级降级验证（附带） | 首次仅 1 条 → level=1 补足到 3 条 | `[gen] attempt=0 level=0 picked=1` → `attempt=1 level=1 picked=3` → `n=3 degraded=true` |
| 密钥打码 | 请求头 Authorization 打码为 *** | `headers={... "Authorization": "***"}` |

### 1.2 Android 端：装包 → 浮球 → 三候选 → 点选回填（真机截图）

| 步骤 | 结果 | 证据 |
|---|---|---|
| 装包（release 产物，干净安装） | `Success`，versionName=1.0.0 / minSdk26 / targetSdk34 | `adb install .../release/app-release.apk` → `Success` |
| 无障碍服务 | 已启用并绑定：`Service[label=灵感续 · 读文与回填 ...]` | `dumpsys accessibility` |
| 悬浮球 | `ty=APPLICATION_OVERLAY appop=SYSTEM_ALERT_WINDOW`，148x148，`fl=NOT_FOCUSABLE` | `dumpsys window windows`（Window #10 com.congge.musewrite） |
| 悬浮球可见 | 右侧绿色「续」圆球 | `qa/shots/qa_03_ball.png` |
| 点浮球读上文 | 便签正文 EditText len=32 score=15，选中 focused 节点 | `[a11y] candidate android.widget.EditText len=32 score=15` / `[a11y] target found com.miui.notes:editable:focused;` |
| 请求 8080（PC 局域网 IP） | HTTP 200，3167ms | `[llm] POST http://<LAN_IP>:8080/v1/chat/completions model=Qwen3.5 max_tokens=220`；`[gen] req_id=6c887b5b ... n=3 raw_len=120` |
| 三候选卡片 | 见 `qa/shots/qa_08_cand.png`（「灵感续 · 3 条候选 / req 6c887b5b · 3167ms · 点按写入，长按只复制」+ 3 条中文） | 截图 |
| 点选回填 | `ACTION_SET_TEXT` 成功，光标 66 | `[insert] set_text ok caret=66` / `[insert] mode=set_text ok=true` |
| 回填结果 | 便签字数 26 → 57，正文尾部追加候选 1 | `qa/shots/qa_09_written.png` |
| 错误面板（反例） | 无可编辑框时 MW-E141「当前页面没有可编辑的输入框。先把光标点进要续写的地方。」 | `qa/shots/qa_06_gen.png` |

> 修正 t3 的一处结论：**小米便签的正文在这次运行里是可以被无障碍读到的**（`len=32 score=15`，新建笔记场景）。t3 记录的「便签正文不暴露」只在旧笔记/特定状态出现，非普遍限制。

### 1.3 特权通道：su -c 兜底路径（真机）

| 步骤 | 结果 | 证据 |
|---|---|---|
| 授权前 | 「受限模式（仅无障碍）· Shizuku 未授权; su 不可用: Permission denied」 | `qa/shots/qa_01_main.png` |
| Magisk 超级用户里把「灵感续」开关打开 | 弹「已授予 灵感续 超级用户权限」 | `qa/shots/qa_12_su.png` / `qa/shots/qa_13_toggle.png` |
| 重新探测 | 「**su 就绪 · Shizuku 未就绪，改用 su**」 | `qa/shots/qa_14_suok.png` |

探测实现（只读证明）：`SuBridge.probe()` 执行 `su -c id` 并要求 stdout 含 `uid=0`，满足才返回 `BridgeStatus(Channel.SU, 0, "su 就绪")`。因此该状态即代表特权通道可用；`exec()` 同样走 `su -c <cmd>`（白名单命令：重启无障碍 / input keyevent / settings 读写 / logcat 导出）。

### 1.4 双端同一模型端点连通性

| 来源 | 请求 | 结果 |
|---|---|---|
| PC 本机 | `127.0.0.1:8080 /v1/models`（带 key） | 200，657B（模型 Qwen3.5） |
| PC 局域网 | `<LAN_IP>:8080 /v1/models`（无 key） | 401（说明端口对局域网开放、鉴权生效） |
| 手机（临时 nc） | `<LAN_IP> → <LAN_IP>:8080 /v1/models`（无 key / 带 key） | 401 / **200 657B** |
| 手机 App 生成 | `<LAN_IP> POST /v1/chat/completions` | **200 968B** |
| PC App 生成 | `127.0.0.1 POST /v1/chat/completions` | 200 697B / 200 900B |

代理日志 `C:\llama.cpp\proxy.log` 关键行（手机来源 IP 已出现，才算真通）：
```
16:10:13 >>> <LAN_IP> GET /v1/models
16:10:21 <<< <LAN_IP> /v1/models -> 200 657B
16:13:10 >>> <LAN_IP> POST /v1/chat/completions
16:13:13 <<< <LAN_IP> /v1/chat/completions -> 200 968B
16:22:40 >>> 127.0.0.1 POST /v1/chat/completions
16:22:43 <<< 127.0.0.1 /v1/chat/completions -> 200
```
（Windows 防火墙 Domain/Private/Public 均为 Enabled=False，8080/8081 绑 0.0.0.0，故手机直连可达，无需 adb reverse。）

---

## 2. 未通过 / 受限项（现象 + 根因 + 下一步）

### F1 Sui(Shizuku) 授权链路无法在本机验证 —— 阻塞（设备侧缺组件）
- 现象：应用只能显示「Shizuku 未授权」；点「去授权」不会出现 Sui 授权弹窗。
- 根因：设备上**没有安装 Sui / Shizuku 服务**。`pm list packages | grep -Ei 'shizuku|sui'` 无结果，只有 `com.topjohnwu.magisk`。应用内置的 provider 只是客户端，缺服务端，`ShizukuBridge.probe()` 必然返回未授权。
- 下一步：①装 Sui（`*#*#784784#*#*` 打开 Sui 管理界面）后复测「允许后 PrivilegedBridge 走 Shizuku 成功」；②若不做 Sui，则把 CONTRACT §6.4 的「一级 Shizuku」在验收环境里降级为「su 优先」，并在 README 写明分发前提。

### F2 Windows 11 新版记事本取上文失败 —— 兼容性缺陷（PC）
- 现象：在 Win11 记事本里按 Ctrl+Alt+Space，日志 `[capture] hwnd=0x1809aa method=ctrl_c ctx_chars=0 head=` → `[gen] context_too_short chars=0`，悬浮窗显示「光标前面没有文字，无法续写。先写一两句，或把光标放到已有段落末尾。」
- 根因：Win11 记事本是 WinUI3/打包应用，文本框**不是 Win32 子 Edit**：`GetGUIThreadInfo.hwndFocus` 拿不到输入框句柄，`WM_GETTEXT`/`WM_COPY` 兜底都为空；同时它对本程序发出的 Ctrl+C 没有把选区写进剪贴板（改由 QA 工具发 Ctrl+C 时才成功，见下）。→ 三级取文全部落空。
- 复现：`notepad.exe` → 输入文字 → 全选 → Ctrl+Alt+Space。
- 下一步（建议由 t2 修）：①首选 `IUIAutomation TextPattern` 取光标前文本（对 WinUI3/Electron/Chromium 均有效，正好补上 t2 已知的「UIA 粘贴校验未做」）；②Ctrl+C 失败时增加「剪贴板内容未变化 → 也算成功」的判据区分（本次 QA 手工 Ctrl+C 后剪贴板确实有 36 字，程序自己发 Ctrl+C 却读到空，说明它按「剪贴板必须变化」判定，遇到剪贴板里已有相同文本会误判为空）；③回填侧仍正常（同一入口粘贴成功），所以只需修读取。

### F3 release APK 覆盖安装签名冲突 —— 分发注意项
- 现象：`adb install -r app-release.apk` → `INSTALL_FAILED_UPDATE_INCOMPATIBLE: signatures do not match previously installed version`。
- 根因：设备上原有安装是 **debug 签名**（t3 自测遗留），release 包用本地 keystore 签名（CN=MuseWrite）。
- 已处理：`adb uninstall` 后重新 `adb install` → Success（v1.0.0）。
- 下一步：正式分发只用一种签名；升级前提示用户卸载调试包。

### F4 QA 环境的桌面自动化限制（非产品问题，记录以免误判）
- `adb shell input tap/text/keyevent` 在本机被拒（`INJECT_EVENTS`/`WRITE_SECURE_SETTINGS`），必须走 `adb shell su -c 'input ...'` 转发；`settings put secure enabled_accessibility_services` 同样需要 su。
- `adb install -r` 与 `adb pull` 对 `/data/data`、`/data/adb` 需先 `su -c cp` 到 `/sdcard`。
- 桌面侧：程序化启动的进程可能落在 DSH 隐藏桌面，且 PyInstaller 单文件在 `explorer-shell` 启动时偶发 `Could not create temporary directory!`；用 `Start-Process` 从当前会话启动可正常工作（本次即如此）。
- 结论：以上只影响自动化取证方式，不影响产品行为。

---

## 3. 复现步骤（命令清单）

```bash
# A. 模型端点（PC 8080 不思考 / 8081 思考）
curl -s -H 'Authorization: Bearer <KEY>' http://127.0.0.1:8080/v1/models | head -c 200
curl -s -H 'Authorization: Bearer <KEY>' http://<LAN_IP>:8080/v1/models | head -c 120

# B. Android 装包 + 权限
adb install <PATH>/android/app/build/outputs/apk/release/app-release.apk
adb shell su -c 'settings put secure enabled_accessibility_services com.congge.musewrite/com.congge.musewrite.service.ReaderService; settings put secure accessibility_enabled 1'
adb shell appops get com.congge.musewrite SYSTEM_ALERT_WINDOW     # 期望 allow
adb shell dumpsys accessibility | grep 'Bound services'           # 期望 灵感续 · 读文与回填
adb shell dumpsys window windows | grep -A4 'APPLICATION_OVERLAY' # 期望 com.congge.musewrite 148x148

# C. 手机端配置（也可在图形设置里改）：endpoint 指到 PC 局域网
adb push qa/tmp/musewrite.xml /data/local/tmp/musewrite.xml
adb shell su -c 'cp /data/local/tmp/musewrite.xml /data/data/com.congge.musewrite/shared_prefs/musewrite.xml && chown u0_a220:u0_a220 /data/data/com.congge.musewrite/shared_prefs/musewrite.xml && chmod 660 /data/data/com.congge.musewrite/shared_prefs/musewrite.xml && chcon u:object_r:app_data_file:s0:c220,c256,c512,c768 /data/data/com.congge.musewrite/shared_prefs/musewrite.xml'

# D. 手机端链路：便签新建笔记 → 输入上文 → 点浮球 → 点候选
adb shell am start -n com.miui.notes/.ui.NotesListActivity
adb shell su -c 'input tap <新建> ; input text "..." ; input tap <浮球>' ; adb shell screencap -p /sdcard/x.png

# E. PC 端链路
powershell -Command "Start-Process '<PATH>/pc/dist/灵感续.exe'"   # 桌面会话内启动
# 焦点放到目标编辑器 → Ctrl+Alt+Space → Ctrl+Alt+1
# 证据：%APPDATA%\MuseWrite\logs\musewrite-YYYYMMDD.log 的 [capture]/[gen]/[insert] 与 C:\llama.cpp\proxy.log

# F. 特权通道
adb shell dumpsys package com.congge.musewrite | grep userId    # uid=10220
# Magisk → 超级用户 → 灵感续 → 打开；应用内「重新探测」→ 期望「su 就绪 · Shizuku 未就绪，改用 su」
```

---

## 4. 证据文件

| 文件 | 说明 |
|---|---|
| `qa/shots/qa_01_main.png` | Android 首页（授权前：受限模式） |
| `qa/shots/qa_03_ball.png` | 无障碍已开启 + 悬浮球出现 |
| `qa/shots/qa_06_gen.png` | MW-E141 无输入框错误面板 |
| `qa/shots/qa_08_cand.png` | **真机三候选卡片（req 6c887b5b）** |
| `qa/shots/qa_09_written.png` | **点选回填后便签正文（26→57 字）** |
| `qa/shots/qa_12_su.png` `qa_13_toggle.png` | Magisk 超级用户授权 |
| `qa/shots/qa_14_suok.png` | **「su 就绪 · Shizuku 未就绪，改用 su」** |
| `qa/shots/pc_02_overlay.png` | PC 悬浮窗错误态（中文文案） |
| `qa/shots/pc_04_candidates.png` | **PC 三候选悬浮窗（2217ms，未降级）** |
| `qa/shots/pc_06_pasted.png` | **PC 回填后编辑器文本** |
| `qa/logs/android-20261213.log` | 真机全量日志（含 a11y/llm/gen/insert 行） |
| `C:\llama.cpp\proxy.log` | 代理侧来源 IP 与状态码 |
| `%APPDATA%\MuseWrite\logs\musewrite-20261213.log` | PC 全量日志 |

## 5. 给后续任务的结论
1. 双端共用同一份提示词/候选协议、同一端点：**已验证**（两端请求同一 `/v1/chat/completions`，均返回 3 条中文候选，PC 走 8080 不思考）。
2. 触发到回填的闭环两端都可交付；Android 端在便签上可直接演示（无需 adb reverse）。
3. 上线前必须解决 F1（Sui 缺失导致一级通道永远不可用）与 F2（Win11 记事本取不到上文）；F3 只需分发策略。
