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
