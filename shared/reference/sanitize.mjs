// MuseWrite 共享候选协议参考实现 v1 —— 与 spec/CONTRACT.md §2/§3 一一对应。
// 这是唯一规范实现：pc-dev 可原样拷成 TS（加类型即可），android-dev 按 sanitize.kt 一一对应。
// 不得在本文件里加业务逻辑；改动必须同时改 CONTRACT.md 并升 version。

export const CANDIDATE_COUNT = 3;

// ---------- §2 提示词包解析与渲染 ----------

export function parsePack(text) {
  const meta = {};
  const sections = {};
  let cur = null;
  const buf = [];
  const flush = () => {
    if (cur === null) return;
    const body = buf.join('\n').replace(/^\n+/, '').replace(/\s+$/, '');
    if (cur === 'meta') {
      for (const line of body.split('\n')) {
        const m = /^([a-z_]+)\s*=\s*(.*)$/.exec(line.trim());
        if (m) meta[m[1]] = m[2];
      }
    } else {
      sections[cur] = body;
    }
    buf.length = 0;
  };
  for (const raw of String(text).split(/\r?\n/)) {
    const line = raw.replace(/\r$/, '');
    if (/^\s*#/.test(line)) continue;
    const s = /^\[([^\]]+)\]\s*$/.exec(line);
    if (s) { flush(); cur = s[1].trim(); continue; }
    if (cur !== null) buf.push(line);
  }
  flush();
  return { meta, sections };
}

export function styleNames(pack) {
  return Object.keys(pack.sections).filter((k) => k.startsWith('style.')).map((k) => k.slice(6));
}

export function renderMessages(pack, opts) {
  const o = opts || {};
  const styleName = o.style || 'default';
  const style = pack.sections['style.' + styleName];
  if (!style) throw new Error('MW-E100 unknown style: ' + styleName);
  const n = o.n || CANDIDATE_COUNT;
  const single = !!o.single;
  const sysTpl = single ? pack.sections['system_single'] : pack.sections['system'];
  const userTpl = single ? pack.sections['user_single'] : pack.sections['user'];
  const ctx = String(o.context == null ? '' : o.context);
  let system = sysTpl;
  if (o.system_extra) system += '\n【作者偏好】\n' + String(o.system_extra).trim();
  let user = userTpl
    .split('{{CONTEXT}}').join(ctx)
    .split('{{STYLE}}').join(style)
    .split('{{N}}').join(String(n));
  if (user.indexOf('{{AVOID}}') >= 0) {
    user = user.split('{{AVOID}}').join(o.avoid && o.avoid.length ? o.avoid.join(' / ') : '（无）');
  }
  if (o.custom_prompt) {
    const cp = String(o.custom_prompt).slice(0, 120);
    user += '\n【这次想写】\n' + cp;
  }
  if (system.indexOf('{{') >= 0 || user.indexOf('{{') >= 0) throw new Error('MW-E100 模板占位符未渲染干净');
  return { system, user, style: styleName };
}

// ---------- §3.2 响应解析 ----------

export function extractCandidateTexts(rawContent) {
  let s = String(rawContent == null ? '' : rawContent);
  s = s.replace(/[\u200B-\u200D\uFEFF]/g, '').trim();
  const noFence = s.replace(/^```[a-zA-Z]*\s*/g, '').replace(/```\s*$/g, '').replace(/```/g, '').trim();
  const from = noFence.indexOf('[');
  const to = noFence.lastIndexOf(']');
  if (from >= 0 && to > from) {
    try {
      const arr = JSON.parse(noFence.slice(from, to + 1));
      if (Array.isArray(arr)) {
        const out = [];
        for (const item of arr) {
          if (typeof item === 'string') out.push(item);
          else if (item && typeof item === 'object' && typeof item.text === 'string') out.push(item.text);
        }
        if (out.length) return out;
      }
    } catch (e) { /* 落到行解析 */ }
  }
  const byLine = noFence.split(/\r?\n/).map((l) => l.trim()).filter(Boolean);
  if (byLine.length > 1) return byLine;
  return noFence ? [noFence] : [];
}

// ---------- §3.3 清洗 ----------

const ZERO_WIDTH = /[\u200B-\u200D\uFEFF]/g;
const FENCE = /```[a-zA-Z]*\s*|```/g;
const NUMBERING = /^\s*(?:候选\s*\d{1,2}\s*[:：.、]?\s*|\d{1,2}\s*[.、)）:：]\s*|[（(]\s*\d{1,2}\s*[）)]\s*|[①②③④⑤⑥⑦⑧⑨]\s*|[-*•]\s+)/;
const EXPLAIN_PREFIX = /^(?:续写|候选|以下是|好的|可以|当然|这是)\s*[:：,，]\s*/;
const TAIL_NOTE = /[（(]\s*(?:完|待续|未完待续|\.\.\.|…)\s*[）)]\s*$/g;
const DUP_PUNCT = /([。！？…，,])\1+/g;
const PURE_PUNCT = /^[。！？…，、；："'“”‘’（）【】《》「」\-\s]*$/;

const QUOTE_PAIRS = [['"', '"'], ['“', '”'], ['‘', '’'], ['《', '》'], ['【', '】'], ['「', '」'], ["'", "'"]];

const arrOf = (s) => Array.from(s);

export function sentenceSplit(s) {
  const out = [];
  let cur = '';
  for (const ch of arrOf(s)) {
    cur += ch;
    if ('。！？…'.indexOf(ch) >= 0) {
      out.push(cur);
      cur = '';
    }
  }
  if (cur.trim()) out.push(cur);
  return out.filter((x) => x.trim().length > 0);
}

export function cleanCandidate(raw, cfg) {
  const c = cfg || {};
  const minChars = c.min_chars == null ? 8 : c.min_chars;
  const maxChars = c.max_chars == null ? 160 : c.max_chars;
  const maxSent = c.sentences_max == null ? 3 : c.sentences_max;
  let s = String(raw == null ? '' : raw);
  s = s.replace(ZERO_WIDTH, '').replace(/\r\n?/g, '\n');
  s = s.replace(/\s+/g, ' ').trim();
  s = s.replace(FENCE, '').trim();
  for (let i = 0; i < 2; i++) s = s.replace(NUMBERING, '').trim();
  for (let i = 0; i < 2; i++) {
    let changed = false;
    for (const p of QUOTE_PAIRS) {
      const a = arrOf(s);
      if (a.length > 1 && a[0] === p[0] && a[a.length - 1] === p[1]) { s = a.slice(1, -1).join('').trim(); changed = true; }
    }
    if (!changed) break;
  }
  s = s.replace(EXPLAIN_PREFIX, '').trim();
  s = s.replace(TAIL_NOTE, '').trim();
  s = s.replace(DUP_PUNCT, '$1').trim();
  if (!s || PURE_PUNCT.test(s)) return null;
  const sentences = sentenceSplit(s);
  if (sentences.length > maxSent) s = sentences.slice(0, maxSent).join('');
  let a = arrOf(s);
  if (a.length < minChars) return null;
  if (a.length > maxChars) {
    const cut = arrOf(sentences.slice(0, maxSent).join('')).slice(0, maxChars).join('');
    const lastStop = Math.max(cut.lastIndexOf('。'), cut.lastIndexOf('！'), cut.lastIndexOf('？'), cut.lastIndexOf('…'));
    if (lastStop >= minChars - 1) s = cut.slice(0, lastStop + 1);
    else {
      let t = a.slice(0, maxChars).join('').replace(/[，,、；;：:\s]+$/, '');
      s = t + '。';
    }
    a = arrOf(s);
    if (a.length < minChars) return null;
  }
  return s;
}

export function stripContextOverlap(text, contextTail) {
  const tail = Array.from(String(contextTail || ''));
  const t = Array.from(String(text || ''));
  if (!tail.length || !t.length) return text;
  const maxN = Math.min(t.length, tail.length);
  for (let n = maxN; n >= 8; n--) {
    if (t.slice(0, n).join('') === tail.slice(tail.length - n).join('')) return t.slice(n).join('');
  }
  return text;
}

// ---------- §3.4 去重 ----------

export function dedupeKey(s) {
  let t = String(s).normalize('NFKC').toLowerCase();
  t = t.replace(/\s+/g, '');
  t = t.replace(/[，。！？…、；："'“”‘’（）【】《》「」\-.,!?;:'"()\[\]]/g, '');
  return t;
}

export function dedupeList(texts) {
  const out = [];
  for (const t of texts) {
    const k = dedupeKey(t);
    if (!k) continue;
    let skip = false;
    for (let i = 0; i < out.length; i++) {
      const ok = dedupeKey(out[i]);
      if (ok === k) { skip = true; break; }
      const shortLen = Math.min(ok.length, k.length);
      const need = Math.max(8, Math.floor(shortLen * 0.6));
      if (ok.startsWith(k) && k.length >= need) { out[i] = out[i]; skip = true; break; }
      if (k.startsWith(ok) && ok.length >= need) { out[i] = t; skip = true; break; }
    }
    if (!skip) out.push(t);
  }
  return out;
}

export function buildCandidates(rawTexts, cfg, contextTail) {
  const c = cfg || {};
  const cleaned = [];
  for (const raw of rawTexts) {
    let t = cleanCandidate(raw, c);
    if (!t) continue;
    t = stripContextOverlap(t, contextTail);
    t = t.trim();
    if (!t) continue;
    cleaned.push(t);
  }
  const list = c.dedupe === false ? cleaned : dedupeList(cleaned);
  return list;
}

// ---------- §3.5 降级链（唯一编排实现，注入 callModel 便于测试） ----------

export async function generateWithFallback(pack, cfg, ctx, callModel) {
  const c = cfg || {};
  const started = Date.now();
  const contextTail = Array.from(String(ctx.context || '')).slice(-24).join('');
  const picked = [];
  const push = (texts, source) => {
    for (const raw of texts) {
      const got = buildCandidates([raw], c, contextTail);
      for (const t of got) {
        const keys = picked.map((p) => dedupeKey(p.text));
        if (keys.indexOf(dedupeKey(t)) >= 0) continue;
        if (picked.length < CANDIDATE_COUNT) picked.push({ id: picked.length, text: t, source });
      }
    }
  };
  const attempt = async (single, temperature, avoid) => {
    const msgs = renderMessages(pack, Object.assign({}, ctx, { single, n: 1, temperature, avoid }));
    const content = await callModel({ messages: msgs, temperature, max_tokens: c.max_tokens });
    return extractCandidateTexts(content);
  };

  // ① 主请求
  let level = 0;
  let degraded = false;
  try {
    push(await attempt(false, c.temperature), 'model');
  } catch (err) {
    return { ok: false, code: err && err.code ? err.code : 'MW-E999', message_zh: String(err && err.message || err), partial: picked.slice() };
  }
  // ② 整包重试
  for (let i = 0; i < (c.degrade_retry_n == null ? 1 : c.degrade_retry_n) && picked.length < CANDIDATE_COUNT; i++) {
    degraded = true; level = 1;
    try { push(await attempt(false, (c.temperature || 0.9) + 0.05), 'retry'); } catch (e) { /* 继续降级 */ }
  }
  // ③ 并发补足
  const fills = c.degrade_parallel_fill === false ? 0 : (c.degrade_parallel_attempts == null ? 2 : c.degrade_parallel_attempts);
  for (let i = 0; i < fills && picked.length < CANDIDATE_COUNT; i++) {
    degraded = true; level = 2;
    const avoid = picked.map((p) => p.text);
    try { push(await attempt(true, (c.temperature || 0.9) + 0.1, avoid), 'fill'); } catch (e) { /* 继续降级 */ }
  }
  // ④ 内置兜底
  if (picked.length < CANDIDATE_COUNT && c.local_fallback === true) {
    degraded = true; level = 3;
    push(LOCAL_FALLBACK, 'local');
  }
  if (picked.length < CANDIDATE_COUNT) {
    return { ok: false, code: 'MW-E121', got: picked.length, degraded, degrade_level: level, partial: picked.slice(), elapsed_ms: Date.now() - started };
  }
  return { ok: true, candidates: picked.slice(0, CANDIDATE_COUNT), degraded, degrade_level: level, elapsed_ms: Date.now() - started };
}

export const LOCAL_FALLBACK = [
  '窗外的风忽然停了，桌上的纸页还在轻轻翻动。',
  '他把手里的东西放下，转过身看向门口。',
  '远处传来一阵闷响，像什么东西塌了下去。',
];
