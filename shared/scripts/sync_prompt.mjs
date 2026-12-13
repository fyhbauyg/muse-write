
// 同步 spec/ 真源 -> PC resources 与 Android assets（幂等）
import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
const root = process.argv[2] || ".";
const pairs = [
  ["spec/prompt/continue_v1.txt", "prompt/continue_v1.txt"],
  ["spec/errors.json", "errors.json"],
  ["spec/config.schema.json", "config.schema.json"],
  ["spec/prompt/dimensions.v2.json", "prompt/dimensions.v2.json"],
];
const dirs = [["spec/prompt/profiles", "prompt/profiles"]];
const targets = ["pc/resources", "android/app/src/main/assets"];
const sha = (b) => crypto.createHash("sha256").update(b).digest("hex").slice(0, 16);
let n = 0;
for (const t of targets) {
  for (const [src, rel] of pairs) {
    const from = path.join(root, src), to = path.join(root, t, rel);
    fs.mkdirSync(path.dirname(to), { recursive: true });
    const buf = fs.readFileSync(from);
    fs.writeFileSync(to, buf);
    console.log("SYNC " + t.padEnd(28) + rel + "  sha256=" + sha(buf));
    n++;
  }
  for (const [srcDir, relDir] of dirs) {
    const fromDir = path.join(root, srcDir), toDir = path.join(root, t, relDir);
    fs.mkdirSync(toDir, { recursive: true });
    const files = fs.readdirSync(fromDir).filter(f => f.endsWith(".txt") || f.endsWith(".md"));
    for (const f of files) {
      const buf = fs.readFileSync(path.join(fromDir, f));
      fs.writeFileSync(path.join(toDir, f), buf);
      n++;
    }
    console.log("SYNC " + t.padEnd(28) + relDir + "/  " + files.length + " files");
  }
}
console.log("\n完成：" + n + " 个文件已同步（源：spec/）。改动请只改 spec/，再跑本脚本。");
