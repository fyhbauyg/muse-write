# PC 端（C# / .NET 8 / WPF）—— 灵感续 MuseWrite

契约真源：`../spec/CONTRACT.md`（v1 FROZEN）。本目录只放 PC 实现，不改 `spec/`、`shared/`。

## 1. 交付物

| 文件 / 目录 | 作用 |
|---|---|
| `MuseWrite.Core/` | 类库：配置与校验、多 Key 池、提示词、候选清洗、错误码、日志、HTTP 与降级链、Win32 互操作、热键解析 |
| `MuseWrite.App/` | WPF 桌面端（WinExe，`MuseWriteApp.exe`）：悬浮候选窗、悬浮球、托盘、热键、6 标签设置页、更新检查 |
| `MuseWrite.SelfTest/` | 控制台自检：126 项离线检查，不联网、不弹窗 |
| `build.ps1` | 打包脚本：同步资源 → 校验 sha256 → 自检 → `dotnet publish` → payload.zip → 统一启动器 exe |
| `resources/` | 构建产物：`prompt/continue_v1.txt`、`errors.json`、`config.schema.json`、`vendors.json`（来自 `spec/`，**勿手改**） |
| `assets/` | `musewrite.ico` / `musewrite.png` |

## 2. 跑起来

```powershell
# 源码构建
dotnet build MuseWrite.App\MuseWrite.App.csproj -c Release

# 首次直接进设置
pc\MuseWrite.App\bin\Release\net8.0-windows\MuseWriteApp.exe --settings

# 完整打包（自检 → 自包含发布 → 统一 exe）
pwsh -ExecutionPolicy Bypass -File pc\build.ps1
```

产物：
- `pc\dist\MuseWriteApp\MuseWriteApp.exe`：自包含文件夹版（直接运行）
- `pc\dist\MuseWrite-v1.0.86-pc.exe`：统一入口（双击可选「直接使用 / 安装」，带 `--portable` 直接运行）
- `pc\dist\MuseWrite-v1.0.86.msi`：MSI 安装包（内嵌单文件自包含 exe 作为 `MuseWrite.exe`；`build.ps1 -SkipMsi` 可跳过）

## 3. 热键与操作

| 热键 | 动作 | 来源 |
|---|---|---|
| `Ctrl+Alt+Space` | 取光标前上文 → 请求模型 → 三候选悬浮窗 | 配置 `hotkey_generate` |
| `Ctrl+Alt+1/2/3` | 直接选中第 N 条并回填 | 配置 `hotkey_insert_1..3` |
| `Ctrl+Alt+↑ / ↓` | 高亮上一张 / 下一张卡 | 内部固定键 |
| `Ctrl+Alt+Enter` | 回填当前高亮候选 | 内部固定键 |
| `Ctrl+Alt+X` | 收起悬浮窗 | 配置 `hotkey_hide` |
| `Ctrl+Alt+S` | 打开设置面板 | 配置 `hotkey_settings` |

悬浮窗内：`↑↓` 选择、`Enter` 回填、`1/2/3` 直选、`Esc` 关闭；左键点卡片 = 选中并回填，右键点卡片 = 只复制该条；「换一批」重新生成。圆形「续」球：左键单击生成、按住拖动、右键菜单（生成 / 设置 / 隐藏 / 退出）。

## 4. 配置与日志

- 配置：`%LOCALAPPDATA%\MuseWrite\config.json`（UTF-8 无 BOM，原子写：先写 `.tmp` 再 `File.Move(overwrite)`）
- 兼容读取契约旧路径 `%APPDATA%\MuseWrite\config.json`，读到即迁移
- 69 字段与 `spec/config.schema.json` 同名同义；`candidate_count` 恒为 3、`log_redact` 恒为 true（UI 不可关）
- 图形化设置页 6 个标签页（连接 / 采样 / 降级 / 回填 / 快捷键与触发 / 日志），支持 57 项厂商预设、多 Key 池（掩码 / 备注 / 使用 / 编辑 / 删除）、请求头逐行输入、热键捕获
- 查错入口：悬浮球右键菜单、托盘右键菜单的「查错（错字 / 逻辑）」；设置 → 采样 底部保留单个「查看上下文 / 查错结果」。最近一次上文保存在 `%LOCALAPPDATA%\MuseWrite\last_context.json`，查错结果用红/紫高亮合并显示在「上下文与查错」窗口
- 日志：`%APPDATA%\MuseWrite\logs\musewrite-YYYYMMDD.log`，按天切、单文件 >10MB 切 `.1`、超 `log_keep_days` 清理；`api_key` / `Authorization` / `Bearer` 一律打码为 `***`

## 5. 内部结构

```text
pc/
├─ MuseWrite.Core/
│  ├─ AppInfo.cs      路径 / 资源查找 / Cfg 扩展
│  ├─ Config.cs       69 字段默认值 / schema 校验 / 未知字段丢弃 / 多 Key 池 / 原子读写
│  ├─ Prompt.cs       提示词包解析 / 渲染 / 文风指纹 / 上文裁剪 / 文件与 docx 读取
│  ├─ Candidates.cs   宽松解析 / C1..C9 清洗 / 去重 / 组装
│  ├─ Errors.cs       errors.json 目录 / MWException
│  ├─ Logging.cs      日志打码 / 按天切 / 清理
│  ├─ ApiClient.cs    OpenAI 兼容请求 / 思考参数 / 模型列表 / 四级降级
│  ├─ ContextReview.cs 最近一次上文持久化 / 查错请求与 JSON 解析
│  ├─ Hotkeys.cs      热键解析与格式化
│  ├─ DesktopMath.cs  悬浮窗定位与边界收敛
│  └─ Win32.cs        剪贴板 / WM_GETTEXT / SendInput / 前后台 / 悬浮窗样式 / 单实例
├─ MuseWrite.App/
│  ├─ Program.cs      参数 / 单实例 / 启动 WPF Application
│  ├─ AppController.cs 生命周期 / 取材 / 生成 / 回填 / 更新检查 / smoke
│  ├─ OverlayWindow.cs  三候选悬浮窗
│  ├─ FloatBallWindow.cs 悬浮球
│  ├─ SettingsWindow.cs 6 标签设置页
│  ├─ ContextReviewWindow.cs 「上下文与查错」合并窗口
│  ├─ HotkeyManager.cs RegisterHotKey + HwndSource 消息钩子
│  └─ TrayController.cs WinForms NotifyIcon 托盘
└─ MuseWrite.SelfTest/
   └─ Program.cs      120 项离线自检
```

## 6. 验证命令

```powershell
# 126 项离线自检
dotnet run --project MuseWrite.SelfTest -c Release -- --verbose

# 自包含 app 冒烟（写 JSON 报告并离屏渲染预览 PNG；生成环节需要 mock 服务）
pc\dist\MuseWriteApp\MuseWriteApp.exe --config test.json --smoke --smoke-report report.json --preview-dir preview
```

自检覆盖：69 字段与 schema 默认值逐项一致、schema 校验负例、提示词渲染无残留占位符、C1..C9 全部规则、去重前缀规则、脏数据解析、四级降级 mock、硬错误不降级、错误码表齐全、日志打码、热键解析与回环、端点校验、请求体与请求头、思考强度映射、上文截断对齐、悬浮窗贴边收敛、`INPUT` 结构体尺寸、剪贴板读写回环、`RegisterHotKey` / `GetGUIThreadInfo` 可用。

## 7. 已知边界

| 项 | 现状 | 说明 |
|---|---|---|
| `float_ball_*` / `notification_enabled` | 只读保留 | Android 字段，PC 设置页隐藏但配置仍保留，保证双端互拷 |
| `insert_append_at_cursor` | 仅记录 | 剪贴板粘贴模式由目标编辑器光标位置决定，PC 侧不做二次定位 |
| UIA 粘贴校验（契约 §4.1 第 8 步） | 未做 | 用 `SendInput` 返回值 + 失败即 `MW-E131` 兜底 |
| UI 自动化 | 仅 smoke | `--smoke` 验证窗口结构、渲染与 mock 生成；菜单/拖拽/托盘交互依赖手工核对 |
