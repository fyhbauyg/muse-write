
// 渲染维度库 -> 每个 profile 一个提示词文件（spec/prompt/profiles/<id>.txt）
import fs from "node:fs";
import path from "node:path";
const root = process.argv[2] || ".";
const dims = JSON.parse(fs.readFileSync(path.join(root, "spec/prompt/dimensions.v2.json"), "utf8"));
const outDir = path.join(root, "spec/prompt/profiles");
fs.mkdirSync(outDir, { recursive: true });
const sysBase = (p) => [
  "你是一名中文小说续写引擎。你只输出恰好 3 条互不相同的续写候选，供作者挑选。",
  "硬性要求：",
  '1. 输出必须是长度恰好为 3 的 JSON 字符串数组，例如 ["候选一","候选二","候选三"]。',
  "2. 每条候选 1~3 句、8~160 个字符，直接接在上文末尾，能独立成句。",
  "3. 不得以上文的任何整句开头；与上文连续重合 10 字以上视为复制，必须改写。",
  "4. 不加编号、不加引号、不加书名号、不写解释、不写括号注释。",
  "5. 一律用简体中文。",
  "6. 三条候选的情节走向必须明显不同：例如 继续对话 / 环境突变 / 新动作介入。",
  "7. 除 JSON 数组外不输出任何字符，不使用 markdown 代码块。",
  "",
  "【写作档案】" + p.label,
  "- 人称与视角：" + dims.axes.person[p.person].label + " —— " + dims.axes.person[p.person].rule,
  "- 文风：" + dims.axes.style[p.style].label + " —— " + dims.axes.style[p.style].rule,
  "- 节奏：" + dims.axes.pacing[p.pacing].label + " —— " + dims.axes.pacing[p.pacing].rule,
  "- 对话：" + dims.axes.dialogue[p.dialogue].label + " —— " + dims.axes.dialogue[p.dialogue].rule,
  "- 心理：" + dims.axes.psych[p.psych].label + " —— " + dims.axes.psych[p.psych].rule
].join("\n");
const usrTpl = (p) => "【上文】\n{{CONTEXT}}\n【任务】按系统要求输出恰好 {{N}} 条续写候选的 JSON 数组。";
let n = 0, hashes = [];
for (const p of dims.profiles) {
  const body = ["[meta]", "version=2", "profile=" + p.id, "candidate_count=3", "chars_min=8", "chars_max=160",
    "avg_sent=" + p.targets.avg_sent.join("-"), "", "[system]", sysBase(p), "", "[user]", usrTpl(p), ""].join("\n");
  fs.writeFileSync(path.join(outDir, p.id + ".txt"), body, "utf8");
  const h = (await import("node:crypto")).createHash("sha256").update(body).digest("hex").slice(0, 16);
  hashes.push(p.id + " " + h); n++;
}
fs.writeFileSync(path.join(root, "spec/prompt/profiles/INDEX.md"),
  "# 写作档案索引（由 render_profiles.mjs 生成，勿手改）\n\n| profile | 人称/视角 | 文风 | 节奏 | 对话 | 心理 | 平均句长 |\n|---|---|---|---|---|---|---|\n" +
  dims.profiles.map(p => "| " + p.id + " | " + dims.axes.person[p.person].label + " | " + dims.axes.style[p.style].label + " | " + dims.axes.pacing[p.pacing].label + " | " + dims.axes.dialogue[p.dialogue].label + " | " + dims.axes.psych[p.psych].label + " | " + p.targets.avg_sent.join("-") + " |").join("\n") + "\n", "utf8");
console.log("rendered " + n + " profiles");
console.log(hashes.join("\n"));
