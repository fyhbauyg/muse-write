#!/usr/bin/env node
// 提交前的凭据闸门：扫描 git 跟踪文件，命中即非零退出。
// 规则：任何硬编码的 token / key / 口令都不允许进仓库。
import { execFileSync } from "node:child_process";
import { readFileSync, statSync } from "node:fs";

const PATTERNS = [
  [/sk-[A-Za-z0-9_-]{16,}/, "OpenAI 风格 key (sk-)"],
  [/ghp_[A-Za-z0-9]{20,}/, "GitHub PAT (ghp_)"],
  [/github_pat_[A-Za-z0-9_]{20,}/, "GitHub fine-grained PAT"],
  [/xox[baprs]-[A-Za-z0-9-]{10,}/, "Slack token"],
  [/AKIA[0-9A-Z]{16}/, "AWS access key"],
  [/(api[_-]?key|apikey|token|secret|password)\s*[:=]\s*["'][A-Za-z0-9_\-]{8,}["']/i, "疑似硬编码凭据赋值"],
];

const files = execFileSync("git", ["ls-files"], { encoding: "utf8" })
  .split("\n").map((s) => s.trim()).filter(Boolean);

let bad = 0;
for (const f of files) {
  let st;
  try { st = statSync(f); } catch { continue; }
  if (!st.isFile() || st.size > 2 * 1024 * 1024) continue;
  let text = "";
  try { text = readFileSync(f, "utf8"); } catch { continue; }
  if (text.includes("\u0000")) continue;
  const lines = text.split("\n");
  lines.forEach((line, i) => {
    for (const [re, label] of PATTERNS) {
      if (re.test(line)) {
        console.log(`secret_scan: ${f}:${i + 1} 命中 ${label}`);
        bad++;
      }
    }
  });
}
console.log(`secret_scan: files=${files.length} hits=${bad}`);
process.exit(bad === 0 ? 0 : 1);
