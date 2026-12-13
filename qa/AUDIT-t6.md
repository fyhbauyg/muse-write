# t6 二审：隐私与密钥审计

审计对象：muse-write 全仓 + 构建产物（pc/dist 与 android APK）
方法：OPS 全仓 grep（排除 build/dist）→ 4 个产物逐字节正则 + APK 解包（zip/dex/assets）→ git 跟踪与 .gitignore 复核 → 命中项逐条定性
**结论：可发布**（未发现真实凭据、内网地址、个人路径泄漏；构建产物内无嵌入敏感串）

---

## 一、扫描矩阵与结果

| 类别 | 模式 | 范围 | 命中（去噪后） | 判定 |
|---|---|---|---|---|
| OpenAI 风格密钥 | `sk-[A-Za-z0-9_-]{10,}` | 源码 + exe×2 + apk×2 + apk 内 dex/assets | 源码 3 处，全部为自检常量 `sk-selftest-123456`（muse_write.py:2985/2986/2996）；**产物内 0** | 误报，非真实密钥 |
| GitHub PAT | `ghp_`、`github_pat_`、`gho_`、`x-access-token` | 同上 | 0 | 通过 |
| Bearer 明文 | `Bearer [A-Za-z0-9._-]{12,}` | 同上 | 0（仅自检样例串被 sk- 规则先行覆盖） | 通过 |
| api_key / password / token 赋值 | `api_key[\"']?\s*[:=]\s*[\"'](.{4,})` 等三条 | 源码 + 4 个产物 | 产物 **[]**（空）；源码 1 处 = `api_key=sk-sel...` 自检样例 | 通过 |
| 私钥块 | `BEGIN (RSA|EC )?PRIVATE KEY` | 全仓 + 产物 | 0；`*.jks` 已不在工作区 | 通过 |
| 内网 IP | `192.168.*` / `10.*` / `172.16-31.*` | 全仓 + 产物 | 源码 1 处 `10.0.0.9`（muse_write.py:3040 自检断言"非环回 http 应被 MW-E105 拒绝"的占位地址）；产物 0 | 占位，非真实网段 |
| 个人绝对路径 | `C:[\\/]+Users[\\/]+<name>` | 全仓 + 产物 | `android/local.properties:2 sdk.dir=C:\Users\congge\AppData\Local\Android\Sdk`（**已 gitignore、未跟踪**）；qa/REVIEW-t5.md 1 处为审计报告自引用；**产物 0** | 不入库，可发布（见提醒 1） |
| 设备序列号 | `eidebeeqkfwkc6xg` | 全仓 + 产物 | 0 | 通过 |
| 中文口令词 | `密码` / `密钥` | 全仓 + 产物 | 仅出现在 schema/errors 字段描述与 UI 文案（`assert 密钥只从配置或环境变量读` 一类说明），无值跟随 | 通过 |

## 二、构建产物实测

| 产物 | 大小 | 扫描方式 | 结果 |
|---|---|---|---|
| `pc/dist/MuseWrite.exe` | 11923578 B | 全字节 + 正则可打印串 | sk-/ghp/Bearer/私钥/内网 IP/个人路径/序列号 **全部 0**；`api_key`/`password` 赋值 **0** |
| `pc/dist/灵感续.exe` | 11923578 B | 同上 | 同上（与上面同内容双名） |
| `android/app/build/outputs/apk/release/app-release.apk` | 1514309 B | 包体 + 解包逐条（classes.dex、assets/config.schema.json、assets/errors.json 等） | 敏感模式 **全部 0**；仅「密钥」中文描述命中（字段说明文本） |
| `android/app/build/outputs/apk/debug/app-debug.apk` | 2103842 B | 同上 | 同上 |

说明：`sk-selftest-123456` 未出现在 exe 中（PyInstaller 压缩的 PYZ 不保留该原样串），与 `grep -a` 复核一致。

## 三、仓库与忽略规则

- `git ls-files` = 107；`git status --porcelain` = 0 行（工作树干净）。
- 危险跟踪检查（keystore/jks/local.properties/config.json/*.log/logs/dist/build/*.exe/*.apk/.env/secret/credential）唯一命中：`android/keystore.properties.example`（模板，口令为 `CHANGE_ME`）。
- 根 `.gitignore` 覆盖：pc/dist/、pc/build/、*.spec、android/app/build/、.gradle/、build/、*.jks、*.keystore、keystore.properties、local.properties、qa/logs/、qa/tmp/、qa/shots/、*.log、*.db、*.exe、*.apk、config.json、ai_relay.config.json。
- 仓库内无 `*.log` 与运行期 config；仅 build/outputs/logs/manifest-merger-*.txt（位于已忽略的 build/ 内）。
- 运行期日志目录默认 `%APPDATA%\MuseWrite\logs`（muse_write.py:184/729），不落在仓库。

## 四、提醒（不影响本次「可发布」定性）

1. `android/local.properties` 含本机 SDK 绝对路径，靠 `.gitignore` 兜住。任何人执行 `git add -f` 会绕过忽略规则——建议 commit 钩子或 CI 再加一道 `git ls-files | grep -Ei 'local\.properties|\.jks'` 拦截。
2. `pc/muse_write.py:2985` 的自检常量建议改为非 `sk-` 前缀（如 `selftest-key-123456`），避免第三方密钥扫描器把源码误报为泄漏。
3. APK 保留 `android:usesCleartextTraffic="true"`（连本机 http 端点所需），属功能需要而非泄漏；发布说明里应写明。

## 五、结论

**可发布。** 未发现真实密钥、PAT、内网地址、个人路径进入仓库或 release；4 个构建产物逐字节扫描无敏感嵌入。以上 3 条提醒为加固建议，不构成阻断。
