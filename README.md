# 灵感续（MuseWrite）

手机 + 电脑双端的「自动灵感续写（三句候选）」工具：PC 端全局热键 + 悬浮窗，Android 端悬浮球 + 无障碍读入/写回，双端共用一套提示词与候选协议。

## 现在有什么

| 路径 | 内容 | 状态 |
|---|---|---|
| spec/CONTRACT.md | **双端冻结契约**（配置/提示词/候选协议/回填/触发/特权通道/错误码/日志） | v1 FROZEN |
| spec/prompt/continue_v1.txt | 提示词包唯一真源（system/user/单条补全/6 种风格） | 就绪 |
| spec/config.schema.json | 配置 JSON Schema（49 字段，双端同名同义） | 就绪 |
| spec/errors.json | 错误码 + 中文 UI 文案真源 | 就绪 |
| spec/examples/ | PC / Android 示例配置 | 就绪 |
| shared/reference/sanitize.mjs | 清洗/去重/降级链参考实现（可跑） | 就绪 |
| shared/reference/sanitize.kt | 同上 Kotlin 版 + PrivilegedBridge 接口 | 就绪 |
| shared/scripts/sync_prompt.mjs | 真源 → 两端构建产物同步 | 就绪 |
| tools/verify_contract.mjs | 契约自检（79 项） | 全 PASS |
| pc/ | PC 端骨架（t2 实现） | 骨架 |
| android/ | Android 端骨架（t3 实现） | 骨架 |

## 每次改契约后必跑

```bash
cd muse-write
node shared/scripts/sync_prompt.mjs    # 把 spec/ 同步到 pc/resources 与 android assets
node tools/verify_contract.mjs         # 79 项自检，退出码 0 才算契约完好
```

## 铁律（详见 CONTRACT.md §0）

1. 候选永远 3 条。
2. 提示词只有 spec/prompt/continue_v1.txt 一份真源，两端只读副本。
3. 配置字段名两端一字不差，配置可互导。
4. 密钥只从配置/环境变量读，日志统一打码，绝不落明文。
5. 界面全中文图形化，不让用户写 JSON。

## 任务分工

| 谁 | 目录 |
|---|---|
| pc-dev (t2) | pc/ |
| android-dev (t3) | android/ |
| QA (t4) | tests/ reports/ |
| architect | spec/ shared/ tools/ |

## 已知问题 / 下迭代清单（t5 一审三轮后剩余，均非阻断）

### medium
- **A-4 无障碍节点回收**：只有 `ReaderService.kt` 一处 `recycle()`。`rootInActiveWindow`/`windows` 是框架持有对象，贸然回收会在部分 ROM 抛 `IllegalStateException`；下一轮只回收 `getChild()` 拿到的丢弃节点。每次扫描 `guard ≤ 400` 且仅用户手动触发，三轮真机未观察到来节点失效。
- **A-6 Android 剪贴板兜底不还原**：`copyToClipboard` 写回后未把用户原剪贴板放回（PC 端已在 P-1 修好）。
- **P-3 `allow_insecure_http` 同时关掉 TLS 校验**：应拆成两个开关，明文 HTTP 与跳过证书校验分开控制。

### low
A-8、P-5（`muse_write.py` 的 `threading.Timer` 未持有引用）、P-6、P-8、A-9、B-5。

修复顺序建议：A-4 → A-6 → P-3 → low 批量。

## 发布前自检

```bash
node tools/preflight.mjs     # 危险路径 + 密钥模式，非 0 退出即不得发布
node tools/verify_contract.mjs
```

## 已知取舍

- **`android:usesCleartextTraffic="true"`**：本工具默认直连局域网内的本机模型端点（`http://192.168.x.x:8080`、`http://127.0.0.1:9099`），明文 HTTP 是必要条件。想全程走 HTTPS 时请在设置里换成 `https://` 端点，并注意下迭代 P-3 会把「允许明文」与「跳过证书校验」拆成两个独立开关。
- **自检常量 `sk-selftest-…`**：仅出现在 PC `--selftest` 的日志打码断言里，不进入任何产物；部分密钥扫描器会误报，已登记。
