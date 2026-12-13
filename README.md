# 灵感续（MuseWrite）

**手机上也能用的「自动续写选三句」。**
你在任何输入框写到一半，按一下热键（手机上是点一下悬浮球），工具读走光标前的上文，让本地模型一次给出 **恰好 3 条**可直接落笔的续写候选；点一条，它就自动接在你光标的位置。双端共用同一套提示词、同一套候选清洗规则、同一套配置字段。

| 端 | 产物 | 触发方式 |
|---|---|---|
| Windows | `灵感续.exe`（单文件，无需安装） | 全局热键 `Ctrl+Alt+Space` → 三候选悬浮窗 → `Ctrl+Alt+1/2/3` 或鼠标点选回填 |
| Android | `MuseWrite-v1.0.0.apk`（minSdk 26 / targetSdk 34） | 悬浮球点按 → 三候选浮窗 → 点卡片写回输入框 |

没有云端账号，没有遥测。密钥只从本机配置文件或环境变量读取，日志里一律打码。

---

## 一、安装

### Windows

1. 下载 `MuseWrite-v1.0.0-pc.exe`，双击运行（首次运行会在 `%LOCALAPPDATA%\MuseWrite\config.json` 写默认配置）。
2. 托盘/后台常驻，不占任务栏。按 `Ctrl+Alt+S` 打开设置，填接口地址与模型名。
3. 若热键与其它软件冲突，设置页会提示「热键被其他程序占用（MW-E170）」，换一个组合键即可。

> 单文件 exe 由 PyInstaller 打包，不需要装 Python；若想从源码跑：`python pc\muse_write.py`。

### Android

1. 安装 `MuseWrite-v1.0.0.apk`（release 签名，证书 `CN=MuseWrite`）。
2. 打开 App → 按引导授权：**悬浮窗权限**（必需）、**无障碍服务**（必需，读上文与写回）。
3. 点「启动悬浮球」，屏幕边缘出现半透明小球。
4. 想要更强能力（无障碍被系统杀掉后自动重启、少数机型辅助按键）可再授权**特权通道**：
   - 一级：Sui / Shizuku（同一套 Shizuku API，Sui 由 Magisk 模块提供，开机即绪）；
   - 二级：Magisk 的 `su -c`（需在 Magisk 里放行）。
   - 两者都没有时进入「受限模式：仅无障碍可用」，主链路照常工作。
5. 设置页顶部一行会显示当前通道状态，例如 `su 就绪 · Shizuku 未就绪，改用 su` 或 `受限模式（仅无障碍）`。

> 已开启 `usesCleartextTraffic`，所以 `http://192.168.1.x:8080` 这类局域网明文端点可直接用；换成 `https` 同样支持。

---

## 二、PC 端用法

### 热键

| 热键 | 动作 |
|---|---|
| `Ctrl+Alt+Space` | 读光标前上文 → 请求模型 → 弹出三候选悬浮窗 |
| `Ctrl+Alt+1 / 2 / 3` | 直接选中第 N 条并回填（不用看面板） |
| `Ctrl+Alt+↑ / ↓` | 悬浮窗里上/下切换高亮 |
| `Ctrl+Alt+Enter` | 回填当前高亮那条 |
| `Ctrl+Alt+X` | 收起悬浮窗 |
| `Ctrl+Alt+S` | 打开设置面板 |

悬浮窗内（点进面板后）：`↑↓` 选择、`Enter` 回填、`1/2/3` 直选、`Esc` 关闭；**左键点卡片 = 选中并回填**；**右键点卡片 = 只复制该条**；「换一批」重新生成。

### 它是怎么回填的

1. 按热键时记下你的前台窗口；
2. 用 `Ctrl+C` 取走选区（取不到就退 `WM_GETTEXT`、再退 `WM_COPY`）；
3. 悬浮窗用 `WS_EX_NOACTIVATE` 显示 —— **不抢焦点**，你可以继续在原处打字；
4. 选定候先后：还原目标窗口 → 备份你的剪贴板 → 写入候选 → `SendInput` 发 `Ctrl+V` → 700ms 后把你的原剪贴板还回去。

所以粘贴位置就是你的光标位置；若目标窗口已经关闭会提示 `MW-E132`，剪贴板被占用会提示 `MW-E130`。也可以把回填方式改成 `clipboard_only`（只复制，自己按 `Ctrl+V`）。

### Win11 新版记事本的注意点

新版记事本是 WinUI3，没有传统 Win32 子编辑框，`Ctrl+C` 取不到文本时会报「光标前面没有文字，无法续写（MW-E160）」——换浏览器地址栏、Word、Typora、微信输入框等标准控件即可。

---

## 三、Android 端用法

| 操作 | 行为 |
|---|---|
| **点按悬浮球** | 直接续写：读当前输入框光标前上文 → 三候选浮窗 |
| **长按悬浮球** | 弹出小面板：一行风格转换 chips（默认/动作/氛围/对话/悬疑/古风）+ 一句「这次想写什么」自由输入（不是 JSON） |
| **点候选卡片** | 通过无障碍 `SET_TEXT` 把候选写回光标处；长按卡片只复制 |
| **通知栏按钮** | 续写 / 换风格 / 暂停悬浮球 |

回填顺序（契约 §4.2）：无障碍 `ACTION_SET_TEXT` + 光标定位 → 失败则 `ACTION_FOCUS` 重试 → 再失败写剪贴板 + `ACTION_PASTE` → 仍失败提示 `MW-E142`（已复制，长按粘贴）。

微信 / QQ / WebView 这类输入框常拒绝 `SET_TEXT`，会自动落到剪贴板方案。**小米便签**的正文不向无障碍暴露文本（只能拿到标题框），用它演示会停在 `MW-E160`；换微信输入框、浏览器地址栏、备忘录标准 EditText 即可正常走完。

---

## 四、配置说明

两端字段**完全同名同义**（49 个），配置可互相拷贝。

### 配置文件在哪

| 端 | 路径 |
|---|---|
| Windows | `%LOCALAPPDATA%\MuseWrite\config.json`（UTF-8 无 BOM）；兼容读取旧路径 `%APPDATA%\MuseWrite\config.json` 并自动迁移 |
| Android | SharedPreferences `musewrite`（键名 = 字段名）；可在设置页导出/导入 `config.json` |

**日常不需要手写 JSON**：两端都有图形化设置页（PC 6 个分页：连接 / 采样 / 降级 / 回填 / 触发 / 日志；Android 同结构），密钥、温度、热键、风格都是点选。

### 关键字段

| 字段 | 默认 | 说明 |
|---|---|---|
| `endpoint` | `http://127.0.0.1:8080/v1/chat/completions` | 完整的 `/v1/chat/completions`。**8080 = 不思考、8081 = 思考**，按需切换 |
| `model` | `Qwen3.5` | 请求里的 model 名；设置页可用 `GET {base}/models` 拉取下拉 |
| `api_key_source` | `env` | `config`=用 `api_key` 字段，`env`=读 `api_key_env` 指定环境变量（默认 `MUSEWRITE_API_KEY`），`none`=不发 Authorization |
| `request_extra_headers` | `{}` | 追加请求头（网关的 `X-Api-Key` 等）；不允许覆盖 `Authorization` / `Content-Type` |
| `allow_insecure_http` | `true` | 允许非环回 `http://`；环回地址永远允许 |
| `temperature` / `top_p` / `max_tokens` | `0.9` / `0.95` / `220` | 采样参数；写小说 0.8~1.0 比较稳 |
| `context_chars` | `1200` | 取光标前多少字，截断处会对齐到整句开头 |
| `style_preset` | `default` | `default / action / atmosphere / dialogue / suspense / ancient`，对应提示词包里的风格段 |
| `min_chars` / `max_chars` | `8` / `160` | 候选长度区间；超长按句号截断，过短丢弃 |
| `candidate_count` | `3` | **只读**：候选恒为 3 条 |
| `degrade_retry_n` / `degrade_parallel_fill` | `1` / `true` | 不够 3 条时的整包重试与并发补足 |
| `local_fallback` | `false` | 最后一级：用内置句补满 3 条（默认关） |
| `insert_mode` | PC `clipboard_paste` / Android `accessibility_set_text` | 回填主方式；PC 可改 `clipboard_only` |
| `insert_restore_focus` / `insert_paste_delay_ms` / `insert_clipboard_restore` | `true` / `60` / `true` | 粘贴前还原窗口、写剪贴板到按 Ctrl+V 的间隔、粘贴后还原剪贴板 |
| `hotkey_generate` / `hotkey_insert_1..3` | `Ctrl+Alt+Space` / `Ctrl+Alt+1..3` | PC 全局热键 |
| `overlay_anchor` | `cursor` | 悬浮窗位置：`cursor`=光标附近，`tray`/`fixed`=右下角 |
| `float_ball_tap_action` / `float_ball_long_press_action` | `generate` / `custom_prompt` | Android 悬浮球点按/长按行为 |
| `log_level` / `log_keep_days` / `log_context` / `log_redact` | `info` / `7` / `false` / `true` | 日志级别、保留天数、是否记上文正文、密钥打码（**恒 true，UI 不可关**） |

Windows 日志默认在 `%APPDATA%\MuseWrite\logs\musewrite-YYYYMMDD.log`，按天切、单文件超 10MB 切 `.1`，超期自动清理；`api_key` / `Authorization` / `Bearer` 一律写成 `***`。

### 三句候选是怎么保证的

请求固定 `n:1`（兼容性最好），让模型一次输出 3 条。拿到后用同一套清洗规则（去围栏 / 去编号 / 去成对引号 / 去解释前缀 / 去尾部括号注 / 限句数 / 限长度 / 裁掉与上文重复的开头 / 去空与纯标点）逐条收敛，再按归一化键去重。

不够 3 条时按四级降级：① 主请求 → ② 整包重试（温度 +0.05，system 追加「这次三条必须差异更大」）→ ③ 并发单条补足（用单条模板，把已有候选塞进 `{{AVOID}}`）→ ④ 本地兜底句（默认关）。网络/鉴权/超时这类硬错误只按 `retry_max` 原样重试，不进降级链。

面板上出现灰色「降级补足」角标，就说明这次是补出来的。

---

## 五、常见问题

| 现象 | 原因 | 下一步 |
|---|---|---|
| `MW-E101` 连不上模型服务 | 端点没起或端口写错 | 确认 llama.cpp / 代理已启动；Android 端确认与 PC 在同一网段、防火墙放行 |
| `MW-E102` / `MW-E103` | 密钥被拒 / 无权限 | 检查 `api_key` 或 `MUSEWRITE_API_KEY`，确认该 key 能用该模型 |
| `MW-E104` | 路径不对 | `endpoint` 要写成完整的 `.../v1/chat/completions` |
| `MW-E105` | 地址非法 / 非环回明文被禁 | 补全 scheme 与 host，或把 `allow_insecure_http` 打开 |
| `MW-E120` / `MW-E121` | 模型没按格式给 3 条 | 已自动重试与补足；持续出现就降 temperature 或缩短上文 |
| `MW-E140` / `MW-E141` | 无障碍未开 / 没有可编辑输入框 | 系统设置 → 无障碍 → 打开本应用；先把光标点进输入框 |
| `MW-E160` | 光标前没有文字 | 先写一两句；WinUI3 记事本 / 小米便签读不到正文，换标准输入框 |
| `MW-E170` | 热键被占用 | 设置页换组合键 |

---

## 六、构建与开发

```
pc/build.ps1                        # PC：同步资源 → 校验提示词 sha256 → 自检 → PyInstaller
python pc/muse_write.py --selftest   # PC 无网自检（111 项：配置/提示词/清洗/降级/热键/日志打码…）
python pc/muse_write.py --smoke      # PC GUI 冒烟（建窗、注册热键、三卡片、设置页）
android/build-debug.bat assembleRelease   # Android：需 JDK 17 + Gradle 8.14.3
node shared/scripts/sync_prompt.mjs  # 提示词/错误码/schema 真源 → 两端资源
node tools/verify_contract.mjs       # 契约自检（79 项），双端改动前后都要跑
```

- **提示词只有一份真源**：`spec/prompt/continue_v1.txt`，两端只读构建副本，构建期校验 sha256 一致。
- **契约**：`spec/CONTRACT.md`（v1 FROZEN）固定了 49 字段配置、候选三句协议、双端回填策略、错误码与日志红线。
- **签名材料不进仓库**：`~/.musewrite/keystore.properties` 与 `.jks` 只在本机，仓库里只有 `keystore.properties.example` 模板。

### 目录

```
spec/          契约、提示词真源、配置 schema、错误码
shared/        双语言参考实现（mjs / kt）与同步脚本
pc/            Windows 端（单文件 muse_write.py + build.ps1 + dist/灵感续.exe）
android/       Android 端（Kotlin，悬浮球 + 无障碍 + 特权通道）
qa/            联调报告、代码审查、隐私审计
release/       发布资产校验和（SHA256SUMS.txt）
```

## 七、发布资产

v1.0.0 的两个二进制与发布页完全一致，可自行核对：

```
b1c4734ad047721685939641cbceede72316fc064f9ba2df2eec22910094433d  MuseWrite-v1.0.0-pc.exe   (11,940,417 B)
405abe1314106eb03bad0bc8a6f86ca9c6ac4862f16fb4dd8ddbc631c40dc601  MuseWrite-v1.0.0.apk      (1,534,300 B)
```

Windows 验证：`certutil -hashfile MuseWrite-v1.0.0-pc.exe SHA256`
APK 签名：`CN=MuseWrite`，证书 SHA-256 `0097f64032fb3fce4b848a8f67f1489aca278e051884907b3b0d876038bf6da8`（V2 签名）

## 版本记录

### v1.0.1（当前）
- APK 首次打开时用 `WRITE_SECURE_SETTINGS` **自动打开无障碍**（无该权限则保留「去开启」手动路径），装完就能用。
- 修复项：A-1 面板自捕获、A-2 insert_mode、A-3 日志节流、A-5 连接池复用、A-7 权限收敛、P-1/P-2 剪贴板、P-4 热键释放。

### v1.0.0
- 首个双端版本：PC 全局热键 + 悬浮窗三候选；Android 悬浮球 + 无障碍读写回填。
