// 发布前守门：危险路径不得被跟踪 + 密钥模式不得出现在跟踪文件里。
// 用法：node tools/preflight.mjs （退出码非 0 即不得发布）
import { execFileSync } from "node:child_process";
import fs from "node:fs";

const DANGER_PATHS = [
  /keystore\.properties$/,
  /\.(jks|keystore)$/,
  /(^|\/)local\.properties$/,
  /(^|\/)(pc\/dist|pc\/build|android\/app\/build)\//,
  /(^|\/)qa\/(logs|tmp|shots)\//,
  /\.(exe|apk|log|db)$/,
];

const SECRET_PATTERNS = [
  /sk-[A-Za-z0-9]{16,}/,
  /ghp_[A-Za-z0-9]{16,}/,
  /github_pat_[A-Za-z0-9_]{16,}/,
  /x-access-token:[^@\s]+@/,
  /BEGIN [A-Z ]*PRIVATE KEY/,
];

const tracked = execFileSync("git", ["ls-files"], { encoding: "utf8" })
  .split("\n")
  .filter(Boolean);

let bad = 0;
for (const f of tracked) {
  if (DANGER_PATHS.some((re) => re.test(f))) {
    console.error("[危险路径已跟踪] " + f);
    bad++;
  }
}

const TEXT_EXT = /\.(m?[jt]s|json|kt|kts|py|md|txt|xml|bat|ps1|gradle|properties|example|yml|yaml|gitignore)$/i;
for (const f of tracked) {
  if (!TEXT_EXT.test(f) && !f.endsWith(".gitignore")) continue;
  if (f === "tools/preflight.mjs") continue;
  let src = "";
  try {
    src = fs.readFileSync(f, "utf8");
  } catch {
    continue;
  }
  src.split("\n").forEach((line, i) => {
    for (const re of SECRET_PATTERNS) {
      if (re.test(line)) {
        if (/sk-selftest-/.test(line)) continue; // 自检常量，README 已登记
        console.error("[疑似密钥] " + f + ":" + (i + 1) + " " + line.trim().slice(0, 120));
        bad++;
        break;
      }
    }
  });
}

// 凭据闸门：任何硬编码凭据直接判失败
try {
  const out = execFileSync("node", ["tools/secret_scan.mjs"], { encoding: "utf8" });
  const hits = /hits=(\d+)/.exec(out);
  if (hits && Number(hits[1]) > 0) {
    console.log(out.trim());
    bad += Number(hits[1]);
  }
} catch (e) {
  console.log("preflight: secret_scan 失败 " + (e?.stdout || e?.message || ""));
  bad += 1;
}

console.log("preflight: tracked=" + tracked.length + " problems=" + bad);
process.exit(bad === 0 ? 0 : 1);
