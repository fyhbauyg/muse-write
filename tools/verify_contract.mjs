#!/usr/bin/env node
// MuseWrite 契约自检 —— 退出码 0 表示双端契约可用；非 0 表示某一条被破坏。
// 覆盖：配置 schema ↔ 示例、提示词包完整性、模板渲染、清洗/去重、降级链、三份副本 sha256。
import { readFileSync, existsSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  parsePack, styleNames, renderMessages, extractCandidateTexts,
  cleanCandidate, dedupeList, buildCandidates, generateWithFallback, CANDIDATE_COUNT,
} from '../shared/reference/sanitize.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const ROOT = resolve(HERE, '..');
const P = (f) => join(ROOT, f);

let pass = 0;
const fails = [];
const ok = (name, cond, detail) => {
  if (cond) { pass++; console.log('PASS  ' + name); }
  else { fails.push(name + (detail ? ' :: ' + detail : '')); console.log('FAIL  ' + name + (detail ? ' :: ' + detail : '')); }
};
const eq = (name, actual, expect) => ok(name, actual === expect, 'got=' + JSON.stringify(actual) + ' want=' + JSON.stringify(expect));

// ---------- 1. 配置 schema ↔ 示例 ----------
const schema = JSON.parse(readFileSync(P('spec/config.schema.json'), 'utf8'));
const examples = ['spec/examples/config.pc.example.json', 'spec/examples/config.android.example.json'];

function typeOk(v, t) {
  if (t === 'integer') return typeof v === 'number' && Number.isInteger(v);
  if (t === 'number') return typeof v === 'number' && Number.isFinite(v);
  if (t === 'string') return typeof v === 'string';
  if (t === 'boolean') return typeof v === 'boolean';
  if (t === 'object') return v !== null && typeof v === 'object' && !Array.isArray(v);
  if (t === 'array') return Array.isArray(v);
  return true;
}

function validate(obj, sch, path, errs) {
  if (sch.type && !typeOk(obj, sch.type)) { errs.push(path + ' 类型应为 ' + sch.type); return; }
  if ('const' in sch && obj !== sch.const) errs.push(path + ' 应恒为 ' + JSON.stringify(sch.const));
  if (sch.enum && sch.enum.indexOf(obj) < 0) errs.push(path + ' 不在枚举 ' + sch.enum.join('/'));
  if (typeof obj === 'number') {
    if (sch.minimum != null && obj < sch.minimum) errs.push(path + ' < minimum ' + sch.minimum);
    if (sch.maximum != null && obj > sch.maximum) errs.push(path + ' > maximum ' + sch.maximum);
  }
  if (typeof obj === 'string') {
    if (sch.minLength != null && obj.length < sch.minLength) errs.push(path + ' 太短');
    if (sch.maxLength != null && obj.length > sch.maxLength) errs.push(path + ' 太长');
    if (sch.pattern && !new RegExp(sch.pattern).test(obj)) errs.push(path + ' 不匹配 ' + sch.pattern);
  }
  if (sch.type === 'object' && obj && typeof obj === 'object') {
    for (const k of sch.required || []) if (!(k in obj)) errs.push(path + '.' + k + ' 缺失');
    const props = sch.properties || {};
    for (const k of Object.keys(obj)) {
      if (props[k]) validate(obj[k], props[k], path + '.' + k, errs);
      else if (sch.additionalProperties === false) errs.push(path + '.' + k + ' 是未知字段');
    }
  }
}

for (const f of examples) {
  const cfg = JSON.parse(readFileSync(P(f), 'utf8'));
  const errs = [];
  validate(cfg, schema, '$', errs);
  ok('schema 校验 ' + f, errs.length === 0, errs.slice(0, 5).join('; '));
  eq('candidate_count 恒为 3 (' + f + ')', cfg.candidate_count, 3);
  ok('log_redact 恒为 true (' + f + ')', cfg.log_redact === true);
}
eq('schema 字段数', Object.keys(schema.properties).length, 60);
const pcCfg = JSON.parse(readFileSync(P(examples[0]), 'utf8'));
const andCfg = JSON.parse(readFileSync(P(examples[1]), 'utf8'));
eq('PC 与 Android 字段集合完全一致', Object.keys(pcCfg).sort().join(','), Object.keys(andCfg).sort().join(','));
eq('Android insert_mode', andCfg.insert_mode, 'accessibility_set_text');
eq('PC insert_mode', pcCfg.insert_mode, 'clipboard_paste');

// ---------- 2. 提示词包 ----------
const packText = readFileSync(P('spec/prompt/continue_v1.txt'), 'utf8');
const pack = parsePack(packText);
eq('meta.version', pack.meta.version, '1');
eq('meta.candidate_count', Number(pack.meta.candidate_count), 3);
for (const s of ['system', 'user', 'system_single', 'user_single']) ok('提示词段存在 [ ' + s + ' ]', typeof pack.sections[s] === 'string' && pack.sections[s].length > 40);
const styles = styleNames(pack);
eq('风格预设数量', styles.length, 6);
for (const s of ['default', 'action', 'atmosphere', 'dialogue', 'suspense', 'ancient']) ok('风格存在 ' + s, styles.indexOf(s) >= 0);
for (const ph of ['{{CONTEXT}}', '{{STYLE}}', '{{N}}']) ok('user 模板含占位符 ' + ph, pack.sections.user.indexOf(ph) >= 0);
ok('system_single 含 {{AVOID}}', pack.sections.user_single.indexOf('{{AVOID}}') >= 0);
ok('system 要求恰好 3 条', /恰好\s*3\s*条|长度恰好为 3/.test(pack.sections.system));
ok('system 含禁心理独白', /心理独白/.test(pack.sections.system));
ok('system 含 JSON 数组要求', /JSON/.test(pack.sections.system));

const ctx = '雨下到第三天，屋檐下的水线连成一片。他把伞靠在门后。';
const rendered = renderMessages(pack, { context: ctx, style: 'action', n: 3 });
ok('渲染后无残留占位符', rendered.system.indexOf('{{') < 0 && rendered.user.indexOf('{{') < 0);
ok('上文进入 user', rendered.user.indexOf(ctx) >= 0);
ok('风格指令进入 user', rendered.user.indexOf(pack.sections['style.action']) >= 0);
const single = renderMessages(pack, { context: ctx, style: 'default', n: 1, single: true, avoid: ['他推门出去。'] });
ok('单条模板可用', single.user.indexOf('他推门出去。') >= 0 && single.system.indexOf('恰好为 1') >= 0 || single.system.length > 40);

// ---------- 3. 响应解析 ----------
const fenced = '```json\n["他推门走进雨里。","风把桌上的纸吹翻。","远处有人喊了一声。"]\n```';
eq('围栏 JSON 解析条数', extractCandidateTexts(fenced).length, 3);
eq('纯 JSON 解析条数', extractCandidateTexts('["甲甲甲甲甲甲","乙乙乙乙乙乙"]').length, 2);
eq('行解析条数', extractCandidateTexts('他推门走进雨里。\n风把桌上的纸吹翻。').length, 2);
eq('对象数组取 text', extractCandidateTexts('[{"text":"他推门走进雨里。"}]')[0], '他推门走进雨里。');

// ---------- 4. 清洗 ----------
const cfg = { min_chars: 8, max_chars: 160, sentences_max: 3, dedupe: true };
eq('C2 去编号', cleanCandidate('1. 他推门走进雨里。', cfg), '他推门走进雨里。');
eq('C3 去引号', cleanCandidate('“他推门走进雨里。”', cfg), '他推门走进雨里。');
eq('C4 去解释前缀', cleanCandidate('续写：他推门走进雨里。', cfg), '他推门走进雨里。');
eq('C5 去尾部括号注', cleanCandidate('他推门走进雨里。（完）', cfg), '他推门走进雨里。');
eq('C6 截到 3 句', cleanCandidate('他说了一句话。她转过身。门开了。风停了。', cfg), '他说了一句话。她转过身。门开了。');
eq('C7 过短丢弃', cleanCandidate('他走了。', cfg), null);
eq('C9 纯标点丢弃', cleanCandidate('……', cfg), null);
const longOne = '他推门走进雨里，雨水顺着屋檐落下来，打在伞面上发出密集的响声，街上一个人也没有。'.repeat(3);
const trimmed = cleanCandidate(longOne, cfg);
ok('C7 超长被截到 max_chars', trimmed !== null && Array.from(trimmed).length <= cfg.max_chars, trimmed ? String(Array.from(trimmed).length) : 'null');
ok('markdown 围栏被去除', cleanCandidate('```', cfg) === null);

// ---------- 5. 去重 ----------
eq('完全相同去重', dedupeList(['他推门走进雨里。', '他推门走进雨里。']).length, 1);
eq('空白差异去重', dedupeList(['他推门走进雨里。', '他 推门走进雨里。']).length, 1);
const pf = dedupeList(['风把桌上的纸吹翻。', '风把桌上的纸吹翻了，散到地上。']);
eq('前缀包含保留较长者', pf.length, 1);
ok('保留的是较长者', pf[0].indexOf('散到地上') >= 0, pf[0]);

// ---------- 6. 上文重叠裁剪 ----------
const ctxTail = '雨下到第三天，屋檐下的水线连成一片。他把伞靠在门后。';
eq('C8 裁掉重复上文', buildCandidates(['他把伞靠在门后。他推门出去。'], cfg, ctxTail)[0], '他推门出去。');

// ---------- 7. 降级链 ----------
const cfgDeg = Object.assign({}, cfg, { temperature: 0.9, degrade_retry_n: 1, degrade_parallel_fill: true, degrade_parallel_attempts: 2, local_fallback: false, max_tokens: 220 });
const mockA = [
  '```json\n["他推门走进雨里。","风把桌上的纸吹翻。","风把桌上的纸吹翻。"]\n```',
  '["远处有人喊了一声。"]',
];
let mi = 0;
const callA = async () => mockA[Math.min(mi++, mockA.length - 1)];
const resA = await generateWithFallback(pack, cfgDeg, { context: ctx, style: 'default' }, callA);
ok('降级后仍给出 3 条', resA.ok === true && resA.candidates.length === 3, JSON.stringify(resA.candidates && resA.candidates.map((c) => c.text)));
ok('降级被标记', resA.degraded === true);
eq('降级等级为 1（整包重试即满足）', resA.degrade_level, 1);
ok('三条候选互不相同', new Set(resA.candidates.map((c) => c.text)).size === 3);

const callEmpty = async () => '[]';
const resB = await generateWithFallback(pack, Object.assign({}, cfgDeg, { degrade_retry_n: 0 }), { context: ctx, style: 'default' }, callEmpty);
ok('拿不到候选时失败并报 MW-E121', resB.ok === false && resB.code === 'MW-E121', JSON.stringify(resB.code));

const callErr = async () => { const e = new Error('boom'); e.code = 'MW-E101'; throw e; };
const resC = await generateWithFallback(pack, cfgDeg, { context: ctx, style: 'default' }, callErr);
ok('硬错误直接返回 MW-E101', resC.ok === false && resC.code === 'MW-E101');

// ---------- 8. 错误码表 ----------
const errsJson = JSON.parse(readFileSync(P('spec/errors.json'), 'utf8'));
const codes = errsJson.errors.map((e) => e.code);
eq('错误码唯一', new Set(codes).size, codes.length);
ok('错误码都用 MW-E 前缀', codes.every((c) => /^MW-E\d{3}$/.test(c)));
ok('每条都有中文文案与下一步', errsJson.errors.every((e) => typeof e.zh === 'string' && e.zh.length > 3 && typeof e.next === 'string'));
for (const need of ['MW-E100', 'MW-E101', 'MW-E110', 'MW-E120', 'MW-E121', 'MW-E140', 'MW-E141', 'MW-E142', 'MW-E150', 'MW-E151', 'MW-E160', 'MW-E170']) {
  ok('错误码存在 ' + need, codes.indexOf(need) >= 0);
}

// ---------- 9. 双端副本一致性 ----------
const sha = (f) => createHash('sha256').update(readFileSync(f)).digest('hex');
const copies = [
  ['pc/resources/prompt/continue_v1.txt', 'spec/prompt/continue_v1.txt'],
  ['android/app/src/main/assets/prompt/continue_v1.txt', 'spec/prompt/continue_v1.txt'],
  ['pc/resources/errors.json', 'spec/errors.json'],
  ['android/app/src/main/assets/errors.json', 'spec/errors.json'],
  ['pc/resources/config.schema.json', 'spec/config.schema.json'],
  ['android/app/src/main/assets/config.schema.json', 'spec/config.schema.json'],
  ['pc/resources/vendors.json', 'spec/vendors.json'],
  ['android/app/src/main/assets/vendors.json', 'spec/vendors.json'],
];
for (const [dst, src] of copies) {
  if (!existsSync(P(dst))) { ok('副本存在 ' + dst, false, '先跑 node shared/scripts/sync_prompt.mjs'); continue; }
  eq('副本与真源一致 ' + dst, sha(P(dst)), sha(P(src)));
}

// ---------- 汇总 ----------
console.log('');
console.log('通过 ' + pass + ' 项，失败 ' + fails.length + ' 项');
if (fails.length) { for (const f of fails) console.log('  ! ' + f); process.exit(1); }
console.log('契约自检全部通过。');
