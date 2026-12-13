# PC 端（t2 / pc-dev）—— 灵感续 MuseWrite

契约真源：`../spec/CONTRACT.md`（v1 FROZEN）。本目录只放 PC 实现，不改 `spec/`、`shared/`。

## 1. 交付物

| 文件 | 作用 |
|---|---|
| `muse_write.py` | 单文件 PC 端（tkinter + ctypes，约 3000 行）：悬浮窗 / 全局热键 / 取选区 / 三候选 / 回填 / 设置面板 / 日志 / 自检 全在里面 |
| `build.ps1` | PyInstaller 打包脚本（UTF-8 **with BOM**；PowerShell 5.1 靠 BOM 才能读中文） |
| `resources/` | 构建产物：`prompt/continue_v1.txt`、`errors.json`、`config.schema.json`，由 `shared/scripts/sync_prompt.mjs` 从 `spec/` 同步，**勿手改** |
| `dist/MuseWrite.exe`、`dist/灵感续.exe` | 打包结果（单文件，约 11.4 MB），两份同一二进制 |
| `.gitignore` | 忽略 `dist/ build/ *.spec __pycache__` |

## 2. 跑起来

```bat
:: 源码运行
python pc\muse_write.py

:: 首次直接进设置
python pc\muse_write.py --settings

:: 打包（自动同步资源 → 校验 sha256 → 跑自检 → PyInstaller）
powershell -ExecutionPolicy Bypass -File pc\build.ps1
```

双击 `dist\灵感续.exe` 即是产品形态（无控制台窗口）。

## 3. 热键与操作

| 热键 | 动作 | 来源 |
|---|---|---|
| `Ctrl+Alt+Space` | 取光标前上文 → 请求模型 → 三候选悬浮窗 | 配置 `hotkey_generate` |
| `Ctrl+Alt+1/2/3` | 直接选中第 N 条并回填 | 配置 `hotkey_insert_1..3` |
| `Ctrl+Alt+↑ / ↓` | 高亮上一张 / 下一张卡 | 内部固定键（不占配置字段） |
| `Ctrl+Alt+Enter` | 回填当前高亮候选 | 内部固定键 |
| `Ctrl+Alt+X` | 收起悬浮窗 | 内部固定键 |
| `Ctrl+Alt+S` | 打开设置面板 | 内部固定键 |

悬浮窗内（点进面板后）：`↑↓` 选择、`Enter` 回填、`1/2/3` 直选、`Esc` 关闭；**左键点卡片 = 选中并回填**，**右键点卡片 = 只复制该条**；「换一批」重新生成，「设置」开面板。

内部固定键的原因：悬浮窗用 `WS_EX_NOACTIVATE` 实现「不抢焦点」（焦点始终留在编辑器），代价是键盘输入不进面板，所以导航/确认必须走全局热键。

## 4. 配置与日志

- 配置：`%LOCALAPPDATA%\MuseWrite\config.json`（UTF-8 无 BOM，原子写：先写 `.tmp` 再 `os.replace`）
- 兼容读取契约旧路径 `%APPDATA%\MuseWrite\config.json`，读到即迁移到新路径
- 49 字段与 `spec/config.schema.json` 完全同名同义；`candidate_count` 恒为 3、`log_redact` 恒为 true（UI 不可关）
- 图形化设置面板 6 个标签页（连接 / 采样 / 降级 / 回填 / 触发 / 日志），49 字段全覆盖，**没有任何手填 JSON 的地方**；请求头用「键 = 值」逐行输入
- 日志：`%APPDATA%\MuseWrite\logs\musewrite-YYYYMMDD.log`，按天切、单文件 >10MB 切 `.1`、超 `log_keep_days` 清理；`api_key` / `Authorization` / `Bearer` 一律打码为 `***`

## 5. 内部结构（单文件分区）

```text
muse_write.py
├─ 路径与资源         app_root / find_resource（_MEIPASS → resources → ../spec 兜底）
├─ 配置               49 字段默认值 / schema 校验 / 未知字段丢弃 / 原子读写
├─ 提示词包           parse_pack / render_messages / build_messages（占位符残留即报错）
├─ 候选协议           extract_candidate_texts / C1..C9 清洗 / 去重 / build_candidates
├─ 错误码             errors.json → 中文文案 + 下一步
├─ 日志               Logger（打码 / 按天切 / 清理）
├─ HTTP               chat_completion（http.client；connect / read 超时分离；retry_max）
├─ 生成编排           generate_with_fallback（①主请求 ②整包重试 ③并发单条补足 ④本地兜底）
├─ Win32              RegisterHotKey 消息泵线程 / SendInput / 剪贴板 / 前后台切换 / 悬浮窗样式
├─ UI                 Overlay（三卡片）/ SettingsDialog（6 tab）/ MuseWriteApp
└─ 自检与冒烟         selftest() 111 项无网检查；smoke_test() 建窗验证
```

## 6. 验证命令与实测结果

```bat
:: 无网自检（不弹窗、不联网、不写真实配置）
python pc\muse_write.py --selftest
:: → 通过 111 项 / 失败 0 项 / 共 111 项

:: GUI 冒烟（建窗口 → 注册热键 → 画三卡片 → 开设置 → 2 秒后自动退出）
python pc\muse_write.py --smoke
:: → SMOKE OK（hotkey_errors=0、overlay 568x266、ws_ex_noactivate=true、ws_ex_toolwindow=true、settings_tabs=6）

:: 打包后再验冻结版
pc\dist\MuseWrite.exe --selftest   → 退出码 0
pc\dist\灵感续.exe --smoke         → 退出码 0
```

自检覆盖：49 字段与 schema 默认值逐项一致、schema 校验负例、提示词渲染无残留占位符、C1..C9 全部规则、去重前缀规则、五类脏数据（围栏 / 编号 / 对象数组 / 整段 / 空）、四级降级 mock、硬错误不降级、错误码表齐全、日志打码、热键解析与回环、端点校验、请求体与请求头、上文截断对齐、悬浮窗贴边收敛、`INPUT` 结构体尺寸、剪贴板读写回环、`RegisterHotKey` / `GetGUIThreadInfo` 可用。

另有一次 loopback 端到端验证（本机 mock OpenAI 兼容服务，不碰外网，26 项全过）：`/v1/models` 取模型、真实 HTTP POST 生成 3 条、Bearer 与追加头透传、`n:1 / stream:false`、401→MW-E102、500→MW-E112、缺 content→MW-E120、404→MW-E104、端口拒绝→MW-E101、脏数据不足 3 条→MW-E121 且带 partial、日志无明文密钥。

## 7. 契约对齐要点（PC 侧）

- **回填**走 `clipboard_paste`：记录目标 hwnd → `ShowWindow/SetForegroundWindow`（含 `AttachThreadInput` 兜底）→ 备份剪贴板 → 写 CF_UNICODETEXT（失败重试 3×50ms → MW-E130）→ 等 `insert_paste_delay_ms` → `SendInput` 发 Ctrl+V → 700ms 后还原剪贴板；`clipboard_only` 模式只写剪贴板并提示手动粘贴
- **取选区**：记录前台 hwnd → Ctrl+C → 轮询剪贴板变化；取不到退 `WM_GETTEXT`（标准 Edit/RichEdit）→ 再退 `WM_COPY`；仍空报 MW-E160
- **悬浮窗**：`overrideredirect` + `WS_EX_TOOLWINDOW`（不进任务栏）+ `WS_EX_TOPMOST` + `WS_EX_NOACTIVATE`（不抢焦点）；定位支持「光标附近 / 右下角」并收敛进工作区
- **单实例**：`CreateMutexW`
- **密钥**：`api_key_source=config` 读配置字段，`env` 读 `api_key_env` 指定的环境变量，`none` 不发 Authorization；源码零硬编码密钥

## 8. 已知边界

| 项 | 现状 | 说明 |
|---|---|---|
| 托盘菜单 | 未做 | 用「悬浮窗设置按钮」+ `Ctrl+Alt+S` 替代；契约里托盘只作为悬浮窗失败时的降级入口 |
| `float_ball_*` / `notification_enabled` | 只读展示 | Android 端字段，PC 侧保持 49 字段同名同义但禁用编辑 |
| `insert_append_at_cursor` | 仅记录 | 剪贴板粘贴模式由目标编辑器光标位置决定，PC 侧不做二次定位 |
| UIA 粘贴校验（契约 §4.1 第 8 步） | 未做 | 需 IUIAutomation 依赖；v1 用「SendInput 返回值 + 失败即 MW-E131」兜底 |
