# 灵感续 MuseWrite v1.0.0

首版发布：手机 + 电脑双端的「自动续写选三句」。

## 资产

| 文件 | 大小 | SHA-256 |
|---|---|---|
| `MuseWrite-v1.0.0-pc.exe` | 11,940,417 B | `b1c4734ad047721685939641cbceede72316fc064f9ba2df2eec22910094433d` |
| `MuseWrite-v1.0.0.apk` | 1,534,300 B | `405abe1314106eb03bad0bc8a6f86ca9c6ac4862f16fb4dd8ddbc631c40dc601` |

## 功能

- PC：全局热键 `Ctrl+Alt+Space` → 不抢焦点悬浮窗 → 三候选；`Ctrl+Alt+1/2/3` 一键回填；图形化设置（6 页 / 49 字段）。
- Android：悬浮球点按续写、长按自定义提示（风格 chips + 一句话）；无障碍读上文与写回，剪贴板兜底；Shizuku(Sui)/su 两级特权通道。
- 共用：同一份提示词真源、同一套候选清洗与四级降级、同一组配置字段（可互导 config.json）。

## 验证记录

- PC `--selftest` 111/111 PASS；`--smoke` SMOKE OK；打包后冻结版 `--selftest`/`--smoke` 均退出码 0。
- 契约自检 `node tools/verify_contract.mjs` 79/79 PASS。
- Android `assembleRelease` BUILD SUCCESSFUL，`apksigner verify` 通过（V2，CN=MuseWrite）。
- 真机联调与审查见仓库 `qa/` 目录（REPORT.md / REVIEW-t5.md / AUDIT-t6.md）。

## 已知限制

- 一级特权通道 Sui/Shizuku 需设备自行安装授权；未安装时自动降级到 su 或「仅无障碍」。
- Win11 WinUI3 记事本、小米便签正文不向无障碍/剪贴板暴露文本，续写会停在 `MW-E160`；请用标准输入框。
- Android 已开启明文 HTTP 以便局域网端点；跨公网请改用 https。
