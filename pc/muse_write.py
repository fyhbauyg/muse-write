
#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
灵感续（MuseWrite）PC 端 —— 单文件实现。

契约真源：../spec/CONTRACT.md（v1 FROZEN）。本文件不得偏离契约里的：
  1) 配置 57 字段同名同义（spec/config.schema.json）
  2) 提示词唯一真源 spec/prompt/continue_v1.txt（构建期由 shared/scripts/sync_prompt.mjs 同步到 pc/resources）
  3) 候选三句协议：宽松解析 + C1..C9 清洗 + 去重 + 四级降级
  4) PC 回填：记录前台窗口 → Ctrl+C 取选区 → 剪贴板 + Ctrl+V

用法：
    python muse_write.py              正常启动（全局热键 + 悬浮窗）
    python muse_write.py --settings   启动并直接打开设置
    python muse_write.py --generate   启动后立刻续写一次（用当前前台窗口）
    python muse_write.py --selftest   无网自检（不弹窗、不联网）
    python muse_write.py --config "D:/path/config.json"

热键（前四个来自配置）：
    Ctrl+Alt+Space  生成三候选
    Ctrl+Alt+1/2/3  直接选中第 N 条并回填
内部快捷键（固定，不进配置，避免破坏 49 字段契约）：
    Ctrl+Alt+Up/Down    上一张 / 下一张
    Ctrl+Alt+Enter      回填当前高亮候选
    Ctrl+Alt+X          关闭悬浮窗
    Ctrl+Alt+S          打开设置

配置位置：%LOCALAPPDATA% 下 MuseWrite/config.json（UTF-8 无 BOM）
兼容读取：%APPDATA% 下 MuseWrite/config.json（契约 §1.0 的旧路径，读到即迁移）
日志：默认 %APPDATA% 下 MuseWrite/logs/musewrite-YYYYMMDD.log，密钥一律打码为 ***
"""

from __future__ import annotations

import argparse
import ctypes
import http.client
import json
import os
import queue
import random
import re
import socket
import ssl
import sys
import threading
import time
import tkinter as tk
from tkinter import ttk, messagebox, filedialog
import traceback
import unicodedata
import urllib.parse
import urllib.request
import subprocess
import webbrowser
import uuid
from datetime import datetime

REPO_URL = "https://github.com/fyhbauyg/muse-write"
APP_NAME = "灵感续"
APP_ID = "MuseWrite"
VERSION = "1.0.81"
CONTRACT_VERSION = 1
CANDIDATE_COUNT = 3
USER_AGENT = "MuseWrite/1.0 (pc)"
IS_WIN = sys.platform == "win32"


# ============================================================================
# 路径与资源
# ============================================================================

def is_frozen() -> bool:
    return bool(getattr(sys, "frozen", False))


def app_root() -> str:
    if is_frozen():
        return os.path.dirname(os.path.abspath(sys.executable))
    return os.path.dirname(os.path.abspath(__file__))


def resource_roots():
    roots = []
    meipass = getattr(sys, "_MEIPASS", None)
    if meipass:
        roots.append(str(meipass))
        roots.append(os.path.join(str(meipass), "resources"))
    here = app_root()
    roots.append(os.path.join(here, "resources"))
    roots.append(here)
    roots.append(os.path.join(os.path.dirname(here), "spec"))
    roots.append(os.path.join(here, "spec"))
    return roots


def find_resource(*parts):
    rel = os.path.join(*parts)
    for root in resource_roots():
        path = os.path.join(root, rel)
        if os.path.isfile(path):
            return path
    return None


def local_appdata() -> str:
    return os.environ.get("LOCALAPPDATA") or os.path.join(os.path.expanduser("~"), "AppData", "Local")


def roaming_appdata() -> str:
    return os.environ.get("APPDATA") or os.path.join(os.path.expanduser("~"), "AppData", "Roaming")


def config_dir() -> str:
    return os.path.join(local_appdata(), APP_ID)


def config_path() -> str:
    return os.path.join(config_dir(), "config.json")


def legacy_config_path() -> str:
    return os.path.join(roaming_appdata(), APP_ID, "config.json")


def expand_path(value: str) -> str:
    if not value:
        return value
    return os.path.expandvars(os.path.expanduser(value))


# ============================================================================
# 配置：默认值 / 校验 / 读写
# ============================================================================

DEFAULT_CONFIG = {
    # 1.1 连接
    "schema_version": 1,
    # 自定义默认：API 主机/路径留空，由用户输入或选择厂商预设自动填入
    "endpoint": "",
    "api_host": "",
    "api_path": "",
    "model": "Qwen3.5",
    "vendor_preset": "custom",
    "api_key": "",
    "api_key_by_vendor": "{}",
    "api_key_source": "env",
    "api_key_env": "MUSEWRITE_API_KEY",
    "request_extra_headers": {},
    "allow_insecure_http": True,
    # 1.2 采样与生成
    "temperature": 0.9,
    "top_p": 0.95,
    "max_tokens": 220,
    # 思考控制：默认关闭思考；请求字段按 thinking_api 选择的协议组装，见 build_thinking_fields
    "thinking_effort": "off",
    "thinking_api": "auto",
    "candidate_count": 3,
    "context_chars": 1200,
    "context_mode": "cursor_prefix",
    "style_preset": "default",
    "person_view": "auto",
    "psych": "auto",
    "context_source": "auto",
    "context_order": "input,screen,clipboard,file,vision",
    "context_file": "",
    "vision_enabled": False,
    "vision_api_host": "",
    "vision_api_path": "",
    "vision_api_key": "",
    "vision_model": "",
    "system_extra": "",
    "min_chars": 8,
    "max_chars": 160,
    "sentences_min": 1,
    "sentences_max": 3,
    "dedupe": True,
    # 1.3 超时与降级
    "connect_timeout_ms": 5000,
    "request_timeout_ms": 20000,
    "retry_max": 1,
    "degrade_retry_n": 1,
    "degrade_parallel_fill": True,
    "degrade_parallel_attempts": 2,
    "local_fallback": False,
    # 1.4 回填
    "insert_mode": "clipboard_paste",
    "insert_restore_focus": True,
    "insert_paste_delay_ms": 60,
    "insert_clipboard_restore": True,
    "insert_append_at_cursor": True,
    # 1.5 触发
    "hotkeys_enabled": True,
    "ball_enabled": True,
    "hotkey_settings": "Ctrl+Alt+S",
    "hotkey_hide": "Ctrl+Alt+X",
    "hotkey_generate": "Ctrl+Alt+Space",
    "hotkey_insert_1": "Ctrl+Alt+1",
    "hotkey_insert_2": "Ctrl+Alt+2",
    "hotkey_insert_3": "Ctrl+Alt+3",
    "overlay_enabled": True,
    "overlay_anchor": "cursor",
    "float_ball_enabled": True,
    "float_ball_tap_action": "generate",
    "float_ball_long_press_action": "custom_prompt",
    "notification_enabled": True,
    # 1.6 日志
    "log_enabled": True,
    "log_dir": "%APPDATA%\\MuseWrite\\logs",
    "log_level": "info",
    "log_keep_days": 7,
    "log_context": False,
    "log_redact": True,
}

_HEADER_FORBIDDEN = ("authorization", "content-type")


def load_schema(path=""):
    if path and os.path.isfile(path):
        with open(path, "r", encoding="utf-8-sig") as fh:
            return json.load(fh)
    found = find_resource("config.schema.json")
    if not found:
        return None
    with open(found, "r", encoding="utf-8-sig") as fh:
        return json.load(fh)


def load_vendors():
    """厂商预设目录（spec/vendors.json，来源 Chatbox providers 定义 + DSH pi-ai provider-data）。"""
    found = find_resource("vendors.json")
    if not found:
        return []
    try:
        with open(found, "r", encoding="utf-8-sig") as fh:
            data = json.load(fh)
        return [v for v in data.get("vendors", []) if isinstance(v, dict) and v.get("id")]
    except Exception:
        return []


def _type_ok(kind, value):
    if kind == "integer":
        return isinstance(value, int) and not isinstance(value, bool)
    if kind == "number":
        return isinstance(value, (int, float)) and not isinstance(value, bool)
    if kind == "string":
        return isinstance(value, str)
    if kind == "boolean":
        return isinstance(value, bool)
    if kind == "object":
        return isinstance(value, dict)
    if kind == "array":
        return isinstance(value, list)
    return True


DEFAULT_API_HOST = "http://127.0.0.1:8080/v1"
DEFAULT_API_PATH = "/chat/completions"


def api_compose(host, path):
    """Chatbox 风格拼接：主机（含 /v1） + API 路径。路径为空/缺前导斜杠时自动补全。"""
    h = str(host or "").strip().rstrip("/")
    p = str(path or "").strip()
    if not h:
        return ""
    if not p:
        p = DEFAULT_API_PATH
    if not p.startswith("/"):
        p = "/" + p
    return h + p


def api_split(endpoint):
    """把完整地址拆成 (api_host, api_path)；找不到 /chat/completions 时路径留空。"""
    ep = str(endpoint or "").strip()
    if not ep:
        return "", ""
    i = ep.find("/chat/completions")
    if i >= 0:
        return ep[:i].rstrip("/"), ep[i:]
    return ep.rstrip("/"), ""


def api_endpoint(cfg):
    """优先由 api_host + api_path 生成 endpoint；二者都空时才回头用旧 endpoint。"""
    host = str(cfg.get("api_host") or "").strip()
    path = str(cfg.get("api_path") or "").strip()
    if host or path:
        return api_compose(host, path)
    return str(cfg.get("endpoint") or "").strip()


def validate_config(cfg, schema=None):
    """按 spec/config.schema.json 校验，返回中文问题列表（空列表 = 通过）。"""
    problems = []
    if schema is None:
        schema = load_schema()
    props = (schema or {}).get("properties", {})
    required = (schema or {}).get("required", list(DEFAULT_CONFIG.keys()))
    for key in required:
        if key not in cfg:
            problems.append("缺少必填字段 " + key)
    for key, value in cfg.items():
        spec = props.get(key)
        if spec is None:
            continue
        kind = spec.get("type")
        if not _type_ok(kind, value):
            problems.append(key + " 类型应为 " + str(kind))
            continue
        if "const" in spec and value != spec["const"]:
            problems.append(key + " 必须等于 " + str(spec["const"]))
        if "enum" in spec and value not in spec["enum"]:
            problems.append(key + " 只能是 " + " / ".join(str(x) for x in spec["enum"]))
        if kind in ("integer", "number"):
            try:
                if "minimum" in spec and value < spec["minimum"]:
                    problems.append(key + " 不能小于 " + str(spec["minimum"]))
                if "maximum" in spec and value > spec["maximum"]:
                    problems.append(key + " 不能大于 " + str(spec["maximum"]))
            except TypeError:
                problems.append(key + " 不是有效数字")
        if kind == "string":
            if "minLength" in spec and len(value) < spec["minLength"]:
                problems.append(key + " 长度不足 " + str(spec["minLength"]))
            if "maxLength" in spec and len(value) > spec["maxLength"]:
                problems.append(key + " 长度超过 " + str(spec["maxLength"]))
        if kind == "object":
            extra = spec.get("additionalProperties")
            if isinstance(extra, dict) and extra.get("type") == "string":
                for hk, hv in value.items():
                    if not isinstance(hv, str):
                        problems.append(key + "." + str(hk) + " 必须是字符串")
            for hk in value.keys():
                if str(hk).strip().lower() in _HEADER_FORBIDDEN:
                    problems.append(key + " 里不允许出现 " + str(hk) + "（契约 §1.1）")
    host = str(cfg.get("api_host") or "").strip()
    path = str(cfg.get("api_path") or "").strip()
    if host and not re.match(r"^https?://[^/\s]+", host):
        problems.append("api_host 应为 http:// 或 https:// 开头的主机地址")
    if path and (" " in path or not path.startswith("/")):
        problems.append("api_path 应以 / 开头且不含空格")
    if host and not path:
        problems.append("api_host 已填但 api_path 为空（OpenAI 兼容一般为 /chat/completions）")
    if isinstance(cfg.get("min_chars"), int) and isinstance(cfg.get("max_chars"), int):
        if cfg["min_chars"] >= cfg["max_chars"]:
            problems.append("min_chars 必须小于 max_chars")
    return problems


def mask_key(key):
    k = str(key or "").strip()
    if len(k) <= 8:
        return k[:2] + "******" + k[-1:] if k else ""
    return k[:6] + "******" + k[-4:]


def key_vault_entry(key, remark="", active=False):
    return {"key": str(key or "").strip(), "remark": str(remark or "").strip(), "active": bool(active)}


def normalize_key_vault(raw, vendor="custom", fallback_key=""):
    """{vendor: [{key,remark,active}]}；兼容旧版 {vendor: "单个key"}，并迁移旧 api_key。"""
    out = {}
    parsed = raw
    if isinstance(raw, str):
        try:
            parsed = json.loads(raw or "{}")
        except Exception:
            parsed = {}
    if isinstance(parsed, dict):
        for vid, val in parsed.items():
            items = []
            if isinstance(val, str):
                if val.strip(): items.append(key_vault_entry(val, "", True))
            elif isinstance(val, list):
                for it in val:
                    if isinstance(it, str):
                        if it.strip(): items.append(key_vault_entry(it, "", False))
                    elif isinstance(it, dict) and str(it.get("key") or "").strip():
                        items.append(key_vault_entry(it.get("key"), it.get("remark", ""), it.get("active", False)))
            if items:
                out[str(vid)] = items
    vid = str(vendor or "custom")
    if vid not in out and str(fallback_key or "").strip():
        out[vid] = [key_vault_entry(fallback_key, "", True)]
    # 每个厂商恰好一条 active；没有就第一条 active
    for items in out.values():
        act = [i for i, e in enumerate(items) if e.get("active")]
        for i, e in enumerate(items):
            e["active"] = (i == (act[0] if act else 0))
    return out


def sanitize_config(raw, warn=None):
    """未知字段丢弃（记 WARN），缺失字段补默认值，类型救不回来的交给校验报错。"""
    cfg = dict(DEFAULT_CONFIG)
    dropped = []
    if isinstance(raw, dict):
        for key, value in raw.items():
            if key in DEFAULT_CONFIG:
                cfg[key] = value
            else:
                dropped.append(str(key))
    if dropped and warn:
        warn("unknown_config_key " + ",".join(dropped))
    # 旧配置迁移：没有 api_host/api_path 时从 endpoint 拆出；自定义空地址保持空
    if isinstance(raw, dict) and ("api_host" not in raw and "api_path" not in raw):
        h0, p0 = api_split(raw.get("endpoint", ""))
        cfg["api_host"], cfg["api_path"] = h0, p0
    if isinstance(raw, dict) and "endpoint" not in raw and ("api_host" in raw or "api_path" in raw):
        cfg["endpoint"] = api_compose(cfg.get("api_host"), cfg.get("api_path"))
    # 多 key：每个厂商一个 [{key,remark,active}] 列表；兼容旧单 key / 旧字符串映射
    old_key = str(cfg.get("api_key") or "").strip(); vid = str(cfg.get("vendor_preset") or "custom")
    vault = normalize_key_vault(cfg.get("api_key_by_vendor") if isinstance(raw, dict) and "api_key_by_vendor" in raw else ("{}" if raw is None else None), vid, old_key)
    cfg["api_key_by_vendor"] = json.dumps(vault, ensure_ascii=False)
    # endpoint 始终与主机+路径保持一致（若提供了 host/path）
    if str(cfg.get("api_host") or "").strip() or str(cfg.get("api_path") or "").strip():
        cfg["endpoint"] = api_compose(cfg.get("api_host"), cfg.get("api_path"))
    # candidate_count 是契约只读字段，恒为 3
    cfg["candidate_count"] = CANDIDATE_COUNT
    cfg["schema_version"] = CONTRACT_VERSION
    return cfg, dropped


def _coerce_numbers(cfg):
    """JSON 里 0.9 可能被写成字符串，这里做一次温和矫正（不做隐式降级）。"""
    int_keys = ("max_tokens", "context_chars", "min_chars", "max_chars", "sentences_min",
                "sentences_max", "connect_timeout_ms", "request_timeout_ms", "retry_max",
                "degrade_retry_n", "degrade_parallel_attempts", "insert_paste_delay_ms",
                "log_keep_days", "schema_version", "candidate_count")
    float_keys = ("temperature", "top_p")
    for key in int_keys:
        value = cfg.get(key)
        if isinstance(value, bool):
            continue
        if isinstance(value, float) and value.is_integer():
            cfg[key] = int(value)
        elif isinstance(value, str) and re.fullmatch(r"-?\d+", value.strip() or "x"):
            cfg[key] = int(value.strip())
    for key in float_keys:
        value = cfg.get(key)
        if isinstance(value, str):
            try:
                cfg[key] = float(value.strip())
            except ValueError:
                pass
    return cfg


def load_config(explicit_path="", warn=None):
    """读取配置：显式路径 → %LOCALAPPDATA% → 契约旧路径 %APPDATA%。返回 (cfg, 实际路径)。"""
    candidates = []
    if explicit_path:
        candidates.append(explicit_path)
    candidates.append(config_path())
    candidates.append(legacy_config_path())
    for path in candidates:
        if not path or not os.path.isfile(path):
            continue
        try:
            with open(path, "r", encoding="utf-8-sig") as fh:
                raw = json.load(fh)
        except (OSError, ValueError) as exc:
            if warn:
                warn("配置文件读取失败 " + os.path.basename(path) + "：" + str(exc))
            continue
        cfg, dropped = sanitize_config(raw, warn=warn)
        cfg = _coerce_numbers(cfg)
        problems = validate_config(cfg)
        for item in problems:
            if warn:
                warn("config_invalid " + item)
        target = explicit_path or config_path()
        if path != target:
            if warn:
                warn("从旧路径迁移配置 " + path + " -> " + target)
            try:
                save_config(target, cfg)
            except OSError:
                pass
        return cfg, target
    cfg = dict(DEFAULT_CONFIG)
    cfg = _coerce_numbers(cfg)
    return cfg, (explicit_path or config_path())


def save_config(path, cfg):
    os.makedirs(os.path.dirname(os.path.abspath(path)), exist_ok=True)
    payload = json.dumps(cfg, ensure_ascii=False, indent=2, sort_keys=True)
    tmp = path + ".tmp"
    with open(tmp, "w", encoding="utf-8", newline="\n") as fh:
        fh.write(payload)
        fh.write("\n")
    os.replace(tmp, path)
    return path


# ============================================================================
# 提示词包（与 shared/reference/sanitize.mjs 一一对应）
# ============================================================================

class Pack:
    def __init__(self, meta, sections):
        self.meta = meta
        self.sections = sections

    def style_names(self):
        return [k[6:] for k in self.sections.keys() if k.startswith("style.")]

    def style_text(self, name):
        return self.sections.get("style." + name)


def parse_pack(text):
    meta = {}
    sections = {}
    cur = None
    buf = []

    def flush():
        if cur is None:
            return
        body = "\n".join(buf).lstrip("\n").rstrip()
        if cur == "meta":
            for line in body.split("\n"):
                m = re.match(r"^([a-z_]+)\s*=\s*(.*)$", line.strip())
                if m:
                    meta[m.group(1)] = m.group(2)
        else:
            sections[cur] = body
        del buf[:]

    for raw in str(text).split("\n"):
        line = raw.rstrip("\r")
        if re.match(r"^\s*#", line):
            continue
        m = re.match(r"^\[([^\]]+)\]\s*$", line)
        if m:
            flush()
            cur = m.group(1).strip()
            continue
        if cur is not None:
            buf.append(line)
    flush()
    return Pack(meta, sections)


def load_pack(path=""):
    if path and os.path.isfile(path):
        with open(path, "r", encoding="utf-8-sig") as fh:
            return parse_pack(fh.read())
    found = find_resource("prompt", "continue_v1.txt")
    if not found:
        raise FileNotFoundError("找不到提示词包 continue_v1.txt（应在 pc/resources/prompt/ 或 spec/prompt/）")
    with open(found, "r", encoding="utf-8-sig") as fh:
        return parse_pack(fh.read())



# ============================================================================
# 与手机端同步的写作自由度：人称与视角 / 心理描写 / 自动选文风 / 取材来源
# ============================================================================
PERSON_LABELS = {
    "auto": "自动（跟随文风预设）",
    "third_objective": "第三人称客观（只写外部动作，不写任何人的心理）",
    "third_limited": "第三人称限知（只写主角看到听到的）",
    "third_omniscient": "第三人称全知（其他人物的心思也能写）",
    "first": "第一人称「我」",
    "second": "第二人称「你」",
}
PSYCH_LABELS = {
    "auto": "自动（跟随文风预设）",
    "none": "不写心理（只用动作、环境、对话推进）",
    "light": "少量心理（点到为止）",
    "free": "心理自由（可以大段内心独白）",
}
CONTEXT_SOURCE_LABELS = {
    "auto": "自动：按优先级顺序取第一个有文字的来源",
    "accessibility": "只要输入框（选区或整段文字）",
    "screen": "只要屏幕文字（无障碍整屏，Android）",
    "clipboard": "只要剪贴板（先复制再生成）",
    "file": "只要文件（下面选的那个）",
    "vision": "只要图片识别（视觉模型 OCR，Android）",
}
PC_CONTEXT_SOURCES = ["auto", "accessibility", "clipboard", "file"]
THINKING_EFFORT_LABELS = {"off": "关闭（默认，不思考）", "low": "低（思考预算 1024）", "medium": "中（思考预算 4096）", "high": "高（思考预算 8192）"}
THINKING_API_LABELS = {"auto": "自动（按模型名识别）", "qwen": "Qwen3.x / Qwen3.5（enable_thinking + thinking_budget）", "openai": "OpenAI 系（reasoning_effort）", "deepseek": "DeepSeek（thinking；V4 加 reasoning_effort）", "openrouter": "OpenRouter（reasoning）", "none": "不发送思考参数"}
ENUM_LABELS = {"person_view": PERSON_LABELS, "psych": PSYCH_LABELS, "context_source": CONTEXT_SOURCE_LABELS,
               "thinking_effort": THINKING_EFFORT_LABELS, "thinking_api": THINKING_API_LABELS}
ENUM_VALUE_BY_LABEL = {k: {v: k for k, v in m.items()} for k, m in ENUM_LABELS.items()}
STYLE_KEY_BY_LABEL = {"默认文风": "default", "动作": "action", "氛围": "atmosphere", "对话": "dialogue", "悬疑": "suspense", "古风": "ancient"}


def person_hint(v):
    return {
        "third_objective": "第三人称客观（摄像机视角）：像摄影机一样只写外部可观察的动作、表情、场景和对话；不进入任何人物（包括主角）的内心，不写「他想」「他感到」「他知道」这类句子。",
        "third_limited": "第三人称限知：只写主角能看到听到感知到的，不越界写别人心里想什么。",
        "third_omniscient": "第三人称全知：可以写其他人物的内心和全局状况。",
        "first": "第一人称：用「我」来叙述。",
        "second": "第二人称：用「你」来叙述。",
    }.get(str(v or "auto"), "")


def psych_hint(v):
    return {
        "none": "不写心理描写：只用动作、环境、对话推进，不要「他想」「他觉得」这类内心句。",
        "light": "心理描写点到为止：最多一句，不展开。",
        "free": "心理描写自由：可以写内心活动和情绪流动。",
    }.get(str(v or "auto"), "")


def preference_hints(cfg):
    """把三轴设置翻成给模型的【作者偏好】文本；system_extra 永远放最后（优先级最高）。"""
    parts = []
    h1 = person_hint(cfg.get("person_view"))
    h2 = psych_hint(cfg.get("psych"))
    if h1:
        parts.append(h1)
    if h2:
        parts.append(h2)
    user = str(cfg.get("system_extra") or "").strip()
    if user:
        parts.append(user)
    return "\n".join(parts)


# ---- 自动选文风：和 Android StylePicker.kt 同源（tools/style_fingerprint.py） ----
_STYLE_PSYCH_WORDS = ["心想", "觉得", "感到", "意识到", "心里", "情绪", "思绪", "记得", "似乎", "仿佛",
                      "难过", "开心", "愤怒", "害怕", "犹豫", "沉默", "怔", "恍惚"]
_STYLE_DIALOGUE_MARKS = ["“", "「", "『", "\""]


def _style_count(s, sub):
    if not sub:
        return 0
    return s.count(sub)


def style_analyze(text):
    clean = text.strip()
    sentences = [x.strip() for x in re.split(r"[。！？…\n]", clean) if x.strip()]
    avg = (sum(len(x) for x in sentences) / len(sentences)) if sentences else 0.0
    short_ratio = (sum(1 for x in sentences if len(x) <= 12) / len(sentences)) if sentences else 0.0
    lines = clean.split("\n")
    dialogue_lines = sum(1 for l in lines if any(m in l for m in _STYLE_DIALOGUE_MARKS))
    dialogue_ratio = (dialogue_lines / len(lines)) if lines else 0.0
    psych = sum(clean.count(w) for w in _STYLE_PSYCH_WORDS)
    psych_ratio = (psych * 100.0 / len(clean)) if clean else 0.0
    n = max(len(clean), 1)
    first = (clean.count("我") + clean.count("我们")) / n
    second = (clean.count("你") + clean.count("你们")) / n
    third = (clean.count("他") + clean.count("她") + clean.count("他们")) / n
    quotes = sum(clean.count(m) for m in _STYLE_DIALOGUE_MARKS) / n
    ellipsis = clean.count("…") / n
    return {"avg": avg, "short": short_ratio, "dialogue": dialogue_ratio, "psych": psych_ratio,
            "first": first, "second": second, "third": third, "quotes": quotes, "ellipsis": ellipsis, "length": len(clean)}


STYLE_PROFILE_LABELS = {
    "third_limited_baimiao": "第三人称限知 · 白描", "third_limited_wangwen": "第三人称限知 · 网文",
    "third_limited_lenglie": "第三人称限知 · 冷冽", "third_limited_xuanyi": "第三人称限知 · 悬疑",
    "third_limited_gudian": "第三人称限知 · 古风", "third_limited_yishi": "第三人称限知 · 意识流",
    "third_omniscient_classic": "第三人称全知 · 白描", "first_baimiao": "第一人称 · 白描",
    "first_inner": "第一人称 · 心理自由", "second_person": "第二人称 · 白描",
    "third_limited_action": "第三人称限知 · 动作", "third_limited_romance": "第三人称限知 · 情感",
}


def style_pick(text):
    """拿用户自己的文章算指纹，返回 {profile,label,style_id,style_label,person_view,psych,reason,length} 或 None。"""
    fp = style_analyze(text or "")
    if fp["length"] < 40:
        return None
    person = "second" if (fp["second"] > fp["first"] and fp["second"] > fp["third"]) else ("first" if fp["first"] > fp["third"] else "third")
    slow = fp["avg"] >= 26
    fast = fp["avg"] <= 16
    talkative = fp["dialogue"] >= 0.35 or fp["quotes"] >= 0.004
    quiet = fp["dialogue"] <= 0.12
    inner = fp["psych"] >= 0.30
    if person == "second":
        profile = "second_person"
    elif person == "first":
        profile = "first_inner" if inner else "first_baimiao"
    elif inner and slow:
        profile = "third_limited_yishi"
    elif inner:
        profile = "third_limited_romance"
    elif fast and quiet:
        profile = "third_limited_lenglie"
    elif fast and talkative:
        profile = "third_limited_wangwen"
    elif fast:
        profile = "third_limited_action"
    elif slow:
        profile = "third_limited_xuanyi"
    elif talkative:
        profile = "third_limited_romance"
    elif fp["avg"] >= 30:
        profile = "third_omniscient_classic"
    else:
        profile = "third_limited_baimiao"
    style_map = {
        "third_limited_lenglie": "action", "third_limited_action": "action", "third_limited_wangwen": "action",
        "third_limited_xuanyi": "suspense", "third_limited_gudian": "ancient", "third_limited_romance": "dialogue",
        "third_limited_yishi": "atmosphere", "third_limited_baimiao": "atmosphere",
        "third_omniscient_classic": "atmosphere", "first_baimiao": "atmosphere", "second_person": "atmosphere",
        "first_inner": "atmosphere",
    }
    sid = style_map.get(profile, "default")
    pv = {"first_baimiao": "first", "first_inner": "first", "second_person": "second",
          "third_omniscient_classic": "third_omniscient",
          "third_limited_baimiao": "third_objective", "third_limited_lenglie": "third_objective",
          "third_limited_action": "third_objective"}.get(profile, "third_limited")
    ps = {"first_inner": "free", "third_limited_yishi": "free", "third_limited_romance": "free",
          "third_limited_xuanyi": "light", "second_person": "light"}.get(profile, "none")
    reason = "人称=%s 平均句长=%.1f 短句率=%.0f%% 对话行比=%.0f%% 心理词密度=%.2f" % (
        person, fp["avg"], fp["short"] * 100, fp["dialogue"] * 100, fp["psych"])
    return {"profile": profile, "label": STYLE_PROFILE_LABELS.get(profile, profile), "style_id": sid,
            "style_label": style_label_zh(sid), "person_view": pv, "psych": ps, "reason": reason, "length": fp["length"]}


def read_context_file(path):
    """读用户选的上文文件：txt / md 直读，.docx 解出正文；其它按文本尽力读。"""
    path = expand_path(str(path or ""))
    if not path or not os.path.isfile(path):
        raise FileNotFoundError("找不到上文文件：" + str(path))
    low = path.lower()
    if low.endswith(".docx"):
        import zipfile
        with zipfile.ZipFile(path) as z:
            xml = z.read("word/document.xml").decode("utf-8", "ignore")
        xml = re.sub(r"</w:p>", "\n", xml)
        xml = re.sub(r"<w:tab[^>]*/>", "\t", xml)
        xml = re.sub(r"<[^>]+>", "", xml)
        import html as _html
        return _html.unescape(xml).strip()
    with open(path, "r", encoding="utf-8-sig", errors="ignore") as fh:
        return fh.read()


def render_messages(pack, opts):
    """渲染 system + user。占位符残留直接抛错（契约 §2.1）。"""
    o = opts or {}
    style_name = o.get("style") or "default"
    style = pack.style_text(style_name)
    if style is None:
        raise MWError("MW-E100", detail="未知风格 " + str(style_name))
    n = o.get("n") or CANDIDATE_COUNT
    single = bool(o.get("single"))
    sys_tpl = pack.sections.get("system_single") if single else pack.sections.get("system")
    user_tpl = pack.sections.get("user_single") if single else pack.sections.get("user")
    if not sys_tpl or not user_tpl:
        raise MWError("MW-E100", detail="提示词包缺少 system/user 段")
    ctx = "" if o.get("context") is None else str(o.get("context"))
    system = sys_tpl
    extra = (o.get("system_extra") or "").strip()
    if extra:
        system = system + "\n【作者偏好】\n" + extra
    user = user_tpl.replace("{{CONTEXT}}", ctx).replace("{{STYLE}}", style).replace("{{N}}", str(n))
    if "{{AVOID}}" in user:
        avoid = o.get("avoid") or []
        user = user.replace("{{AVOID}}", " / ".join(avoid) if avoid else "（无）")
    custom = o.get("custom_prompt")
    if custom:
        user = user + "\n【这次想写】\n" + str(custom)[:120]
    if "{{" in system or "{{" in user:
        raise MWError("MW-E100", detail="模板占位符未渲染干净")
    return {"system": system, "user": user, "style": style_name}


def build_messages(rendered):
    """契约 §2.1 规则 5：消息体固定两条（system + user），不塞历史对话。"""
    return [
        {"role": "system", "content": rendered["system"]},
        {"role": "user", "content": rendered["user"]},
    ]


# ============================================================================
# 候选协议：解析 / C1..C9 清洗 / 去重 / 组装
# ============================================================================

RE_ZERO_WIDTH = re.compile("[\u200b-\u200d\ufeff]")
RE_FENCE = re.compile(r"\x60\x60\x60[a-zA-Z]*\s*|\x60\x60\x60")
RE_NUMBERING = re.compile(
    r"^\s*(?:候选\s*\d{1,2}\s*[:：.、]?\s*|\d{1,2}\s*[.、)）:：]\s*|"
    r"[（(]\s*\d{1,2}\s*[）)]\s*|[①②③④⑤⑥⑦⑧⑨]\s*|[-*•]\s+)"
)
RE_EXPLAIN_PREFIX = re.compile(r"^(?:续写|候选|以下是|好的|可以|当然|这是)\s*[:：,，]\s*")
RE_TAIL_NOTE = re.compile(r"[（(]\s*(?:完|待续|未完待续|\.\.\.|…)\s*[）)]\s*$")
RE_DUP_PUNCT = re.compile(r"([。！？…，,])\1+")
RE_PURE_PUNCT = re.compile(r"^[。！？…，、；：\"'“”‘’（）【】《》「」\-\s]*$")
RE_DEDUPE_STRIP = re.compile(r"[，。！？…、；：\"'“”‘’（）【】《》「」\-,.!?;:'\"()\[\]]")
RE_TRAIL_JUNK = re.compile(r"[，,、；;：:\s]+$")
RE_SENT_END = "。！？…"

QUOTE_PAIRS = (("\"", "\""), ("“", "”"), ("‘", "’"), ("《", "》"), ("【", "】"), ("「", "」"), ("'", "'"))


RE_THINK_BLOCK = re.compile(r"(?is)<think(?:ing)?>.*?</think(?:ing)?>")
RE_THINK_TAG = re.compile(r"(?i)</?think(?:ing)?>")
RE_JSON_STR = re.compile(r'"((?:[^"\\]|\\.)*)"')


def _strip_think_markup(text):
    """去掉推理模型输出的 think 块与残留标签（只看最终答案）。"""
    s = "" if text is None else str(text)
    s = RE_ZERO_WIDTH.sub("", s)
    if re.search(r"(?i)<think(?:ing)?>", s):
        s = RE_THINK_BLOCK.sub("", s)
        # 只有开标签没有闭标签：取最后一个闭标签之后；否则把开标签后的内容当思考丢掉
        if re.search(r"(?i)<think(?:ing)?>", s):
            if re.search(r"(?i)</think(?:ing)?>", s):
                s = re.split(r"(?i)</think(?:ing)?>", s)[-1]
            else:
                s = re.split(r"(?i)<think(?:ing)?>", s)[0]
    s = RE_THINK_TAG.sub("", s)
    return s


def _decode_json_arrays(s):
    """找出文本里所有语法合法的 JSON 数组（字符串或 {"text": ...}），按出现顺序返回。"""
    dec = json.JSONDecoder()
    arrays = []
    i = 0
    while True:
        j = s.find("[", i)
        if j < 0:
            break
        try:
            obj, end = dec.raw_decode(s[j:])
        except ValueError:
            i = j + 1
            continue
        if isinstance(obj, list):
            out = []
            for item in obj:
                if isinstance(item, str) and item.strip():
                    out.append(item)
                elif isinstance(item, dict) and isinstance(item.get("text"), str) and item["text"].strip():
                    out.append(item["text"])
            if out:
                arrays.append(out)
        i = j + max(1, int(end))
    return arrays


def extract_candidate_texts(raw_content):
    """契约 §3.2：宽松解析，围栏 → 数组 → 逐行 → 整段。
    兼容 Qwen 等推理模型：剥离 <think>…</think>/残留 </think> 标签；正文里出现多个 JSON 数组时取最后一个合法数组
    （前面的通常是思考草稿）；数组里引号被写成 ""…"" 时先修复再解析；仍不行再从引号串里捞候选。"""
    s = _strip_think_markup(raw_content).strip()
    if not s:
        return []
    # ① 所有语法合法的 JSON 数组，取最后一个（最终答案）
    arrays = _decode_json_arrays(s)
    if arrays:
        return arrays[-1]
    # ② 修复被写成 ""…"" 的数组（推理模型吐字时的重复引号）
    for m in re.finditer(r"\[[^\[\]]*\]", s, re.S):
        seg = m.group(0)
        if '""' not in seg:
            continue
        for variant in (seg.replace('""', '"'),):
            try:
                obj = json.loads(variant)
            except ValueError:
                continue
            if isinstance(obj, list):
                out = [x for x in obj if isinstance(x, str) and x.strip()]
                if out:
                    arrays.append(out)
    if arrays:
        return arrays[-1]
    # ③ 看起来是（坏掉的）JSON 数组：直接从成对的 ASCII 双引号里捞候选，过滤空串/标记
    looks_json = s.lstrip().startswith("[") or "```json" in s or "]```" in s or "**/" in s
    if looks_json:
        quoted = []
        seen = set()
        for m in RE_JSON_STR.finditer(s):
            raw = m.group(1)
            try:
                val = json.loads('"' + raw + '"')
            except Exception:
                val = raw
            val = val.strip()
            if not val or val in seen:
                continue
            if re.fullmatch(r"(?i)json|js|\*\*/|```\w*", val):
                continue
            seen.add(val)
            quoted.append(val)
        if quoted:
            return quoted
    # ④ 原逻辑：去围栏、按行拆
    no_fence = re.sub(r"^\x60\x60\x60[a-zA-Z]*\s*", "", s)
    no_fence = re.sub(r"\x60\x60\x60\s*$", "", no_fence)
    no_fence = no_fence.replace("\x60\x60\x60", "").strip()
    z = no_fence.find("[")
    e = no_fence.rfind("]")
    if z >= 0 and e > z:
        try:
            arr = json.loads(no_fence[z:e + 1])
        except ValueError:
            arr = None
        if isinstance(arr, list):
            out = []
            for item in arr:
                if isinstance(item, str) and item.strip():
                    out.append(item)
                elif isinstance(item, dict) and isinstance(item.get("text"), str) and item["text"].strip():
                    out.append(item["text"])
            if out:
                return out
    lines = []
    for l in no_fence.split("\n"):
        l = l.strip()
        if not l:
            continue
        if re.fullmatch(r"(?i)</?think(?:ing)?>|\*\*/|```\w*|json|js|\[\]?", l):
            continue
        lines.append(l)
    if len(lines) > 1:
        return lines
    return [lines[0]] if lines else []


def sentence_split(s):
    out = []
    cur = ""
    for ch in s:
        cur += ch
        if ch in RE_SENT_END:
            out.append(cur)
            cur = ""
    if cur.strip():
        out.append(cur)
    return [x for x in out if x.strip()]


def clean_candidate(raw, cfg):
    """契约 §3.3 的 C1..C9，顺序固定。"""
    c = cfg or {}
    min_chars = int(c.get("min_chars", 8))
    max_chars = int(c.get("max_chars", 160))
    max_sent = int(c.get("sentences_max", 3))
    s = "" if raw is None else str(raw)
    # C1
    s = RE_ZERO_WIDTH.sub("", s)
    if re.search(r"(?i)</?think(?:ing)?>", s):
        # 候选里混进推理残留：只取最后一个闭标签之后；若只剩标签则丢弃
        s = _strip_think_markup(s)
        if not s.strip():
            return None
    s = re.sub(r"\r\n?", "\n", s)
    s = re.sub(r"\s+", " ", s).strip()
    # 去掉推理服务偶尔包在候选外面的 markdown 小尾巴：**/ ```json ```js 等
    s = re.sub(r"^\*\*/\s*", "", s)
    s = re.sub(r"^\x60\x60\x60(?:json|js|javascript)?\s*", "", s, flags=re.I)
    s = re.sub(r"\s*\*\*/\s*\x60\x60\x60(?:json|js|javascript)?\s*$", "", s, flags=re.I)
    s = re.sub(r"\s*\x60\x60\x60(?:json|js|javascript)?\s*$", "", s, flags=re.I)
    s = s.strip()
    # C2
    s = RE_FENCE.sub("", s).strip()
    for _ in range(2):
        s = RE_NUMBERING.sub("", s).strip()
    # C3：只剥一层成对包裹
    for _ in range(2):
        changed = False
        for left, right in QUOTE_PAIRS:
            chars = list(s)
            if len(chars) > 1 and chars[0] == left and chars[-1] == right:
                s = "".join(chars[1:-1]).strip()
                changed = True
        if not changed:
            break
    # C4
    s = RE_EXPLAIN_PREFIX.sub("", s).strip()
    # C5
    s = RE_TAIL_NOTE.sub("", s).strip()
    s = RE_DUP_PUNCT.sub(r"\1", s).strip()
    # C9（先做空/纯标点判定，避免后面除零式怪状）
    if not s or RE_PURE_PUNCT.fullmatch(s):
        return None
    # C6
    sentences = sentence_split(s)
    if len(sentences) > max_sent:
        s = "".join(sentences[:max_sent])
    # C7
    if len(s) < min_chars:
        return None
    if len(s) > max_chars:
        base = "".join(sentences[:max_sent])
        cut = base[:max_chars]
        last_stop = max(cut.rfind("。"), cut.rfind("！"), cut.rfind("？"), cut.rfind("…"))
        if last_stop >= min_chars - 1:
            s = cut[:last_stop + 1]
        else:
            t = RE_TRAIL_JUNK.sub("", s[:max_chars])
            s = t + "。"
        if len(s) < min_chars:
            return None
    return s


def strip_context_overlap(text, context_tail):
    """契约 C8：候选开头与上文末 12 字符重叠 ≥8 就裁掉重叠部分。"""
    tail = list(str(context_tail or ""))
    t = list(str(text or ""))
    if not tail or not t:
        return text
    max_n = min(len(t), len(tail))
    for n in range(max_n, 7, -1):
        if "".join(t[:n]) == "".join(tail[len(tail) - n:]):
            return "".join(t[n:])
    return text


def dedupe_key(s):
    t = unicodedata.normalize("NFKC", str(s)).lower()
    t = re.sub(r"\s+", "", t)
    return RE_DEDUPE_STRIP.sub("", t)


def dedupe_list(texts):
    out = []
    for t in texts:
        key = dedupe_key(t)
        if not key:
            continue
        skip = False
        for i, kept in enumerate(out):
            other = dedupe_key(kept)
            if other == key:
                skip = True
                break
            short_len = min(len(other), len(key))
            need = max(8, int(short_len * 0.6))
            if other.startswith(key) and len(key) >= need:
                skip = True
                break
            if key.startswith(other) and len(other) >= need:
                out[i] = t
                skip = True
                break
        if not skip:
            out.append(t)
    return out


def build_candidates(raw_texts, cfg, context_tail):
    cleaned = []
    for raw in raw_texts:
        t = clean_candidate(raw, cfg)
        if not t:
            continue
        t = strip_context_overlap(t, context_tail).strip()
        if not t:
            continue
        cleaned.append(t)
    if (cfg or {}).get("dedupe") is False:
        return cleaned
    return dedupe_list(cleaned)


LOCAL_FALLBACK = [
    "窗外的风忽然停了，桌上的纸页还在轻轻翻动。",
    "他把手里的东西放下，转过身看向门口。",
    "远处传来一阵闷响，像什么东西塌了下去。",
]


# ============================================================================
# 错误码（真源 spec/errors.json）
# ============================================================================

class MWError(Exception):
    def __init__(self, code, detail="", **fmt):
        self.code = code
        self.detail = detail
        self.fmt = dict(fmt)
        if detail:
            self.fmt.setdefault("detail", detail)
        super().__init__(code + (": " + detail if detail else ""))

    def __str__(self):
        return self.code + (": " + self.detail if self.detail else "")


_CATALOG = {"path": None, "data": None}


def load_catalog(path=""):
    if _CATALOG["data"] is not None and not path:
        return _CATALOG["data"]
    target = path or find_resource("errors.json")
    data = {"errors": []}
    if target and os.path.isfile(target):
        try:
            with open(target, "r", encoding="utf-8-sig") as fh:
                data = json.load(fh)
        except (OSError, ValueError):
            data = {"errors": []}
    table = {}
    for item in data.get("errors", []):
        if isinstance(item, dict) and item.get("code"):
            table[item["code"]] = item
    _CATALOG["path"] = target
    _CATALOG["data"] = table
    return table


def _fill(tpl, mapping):
    def rep(m):
        return str(mapping.get(m.group(1), ""))
    return re.sub(r"\{\{\s*([A-Za-z0-9_]+)\s*\}\}", rep, tpl or "")


def error_text(code, **fmt):
    table = load_catalog()
    item = table.get(code)
    if not item:
        return "出了点问题：" + str(code)
    return _fill(item.get("zh", code), fmt)


def error_next(code, **fmt):
    table = load_catalog()
    item = table.get(code)
    if not item:
        return "重试一次；仍失败请导出日志。"
    return _fill(item.get("next", ""), fmt)


def error_retryable(code):
    item = load_catalog().get(code)
    return bool(item and item.get("retryable"))


# ============================================================================
# 日志（按天切文件 + 密钥打码）
# ============================================================================

_SECRET_RE = re.compile(
    r"(?i)(api[-_]?key|token|secret|password|authorization|x-api-key)\s*[:=]\s*([^\s,;\"']+)"
)


class Logger:
    LEVELS = {"error": 0, "warn": 1, "info": 2, "debug": 3}

    def __init__(self, cfg, catalog_path=""):
        self.cfg = cfg or {}
        self.enabled = bool(self.cfg.get("log_enabled", True))
        self.level = str(self.cfg.get("log_level", "info"))
        self.dir = expand_path(str(self.cfg.get("log_dir") or os.path.join(local_appdata(), APP_ID, "logs")))
        self.keep_days = int(self.cfg.get("log_keep_days", 7) or 7)
        self.log_context = bool(self.cfg.get("log_context", False))
        self.secrets = set()
        self._lock = threading.Lock()
        self._last_purge = 0.0
        if self.enabled:
            try:
                os.makedirs(self.dir, exist_ok=True)
            except OSError:
                self.enabled = False

    def _rank(self, level):
        return self.LEVELS.get(level, 2)

    def add_secret(self, value):
        if value:
            self.secrets.add(str(value))

    def redact(self, text):
        s = str(text)
        for secret in sorted(self.secrets, key=len, reverse=True):
            if secret:
                s = s.replace(secret, "***")
        s = _SECRET_RE.sub(lambda m: m.group(1) + ": ***", s)
        s = re.sub(r"(?i)(bearer)\s+[A-Za-z0-9._\-]{6,}", r"\1 ***", s)
        return s

    def context_brief(self, text):
        t = str(text or "")
        if self.log_context:
            return "ctx_chars=" + str(len(t)) + " head=" + self.redact(t[:80])
        return "ctx_chars=" + str(len(t)) + " head=" + self.redact(t[:20])

    def log(self, level, tag, message):
        if not self.enabled:
            return
        if self._rank(level) > self._rank(self.level):
            return
        line = "%s %-5s [%s] %s" % (
            datetime.now().astimezone().isoformat(timespec="milliseconds"),
            level.upper(),
            tag,
            self.redact(message),
        )
        with self._lock:
            try:
                path = os.path.join(self.dir, "musewrite-" + datetime.now().strftime("%Y%m%d") + ".log")
                if os.path.isfile(path) and os.path.getsize(path) > 10 * 1024 * 1024:
                    try:
                        os.replace(path, path + ".1")
                    except OSError:
                        pass
                with open(path, "a", encoding="utf-8", newline="\n") as fh:
                    fh.write(line + "\n")
                self._purge(path)
            except OSError:
                pass

    def _purge(self, current):
        now = time.time()
        if now - self._last_purge < 3600:
            return
        self._last_purge = now
        cutoff = now - max(1, self.keep_days) * 86400
        try:
            for name in os.listdir(self.dir):
                if not name.startswith("musewrite-") or not name.endswith(".log"):
                    continue
                full = os.path.join(self.dir, name)
                if full == current:
                    continue
                try:
                    if os.path.getmtime(full) < cutoff:
                        os.remove(full)
                except OSError:
                    pass
        except OSError:
            pass

    def error(self, tag, message):
        self.log("error", tag, message)

    def warn(self, tag, message):
        self.log("warn", tag, message)

    def info(self, tag, message):
        self.log("info", tag, message)

    def debug(self, tag, message):
        self.log("debug", tag, message)

    def exception(self, tag, message="异常"):
        self.log("error", tag, message + " " + self.redact(traceback.format_exc(limit=3).replace("\n", " | ")))


# ============================================================================
# 上下文裁剪（契约 §2.1：按 context_chars 尾部截取，再向前对齐到句首）
# ============================================================================

def trim_context(text, limit):
    t = str(text or "")
    if limit and len(t) > int(limit):
        start = len(t) - int(limit)
        previous = t[start - 1] if start > 0 else ""
        t = t[start:]
        # 只在上一次截断正好切在句子中间时才对齐：丢掉被切开的半句，从整句开头接上
        if previous and previous not in "。！？…\n":
            for i, ch in enumerate(t):
                if ch in "。！？…\n":
                    if i + 1 < len(t):
                        t = t[i + 1:]
                    break
    return t.strip()


# ============================================================================
# HTTP（OpenAI 兼容 /v1/chat/completions）
# ============================================================================

def is_loopback(host):
    h = (host or "").strip("[]").lower()
    if h in ("localhost", "::1"):
        return True
    return h.startswith("127.")


def validate_endpoint(cfg):
    url = api_endpoint(cfg)
    if not url:
        raise MWError("MW-E105", detail="endpoint 为空")
    try:
        parts = urllib.parse.urlsplit(url)
    except ValueError:
        raise MWError("MW-E105", detail=url)
    if parts.scheme not in ("http", "https") or not parts.hostname:
        raise MWError("MW-E105", detail=url)
    if not parts.path or parts.path == "/":
        raise MWError("MW-E104", detail="endpoint 缺少 /v1/chat/completions")
    if parts.scheme == "http" and not is_loopback(parts.hostname) and not cfg.get("allow_insecure_http"):
        raise MWError("MW-E105", detail="allow_insecure_http=false 且目标不是环回地址")
    return url


def models_url(cfg):
    url = api_endpoint(cfg)
    parts = urllib.parse.urlsplit(url)
    path = parts.path or "/v1/chat/completions"
    for suffix in ("/chat/completions", "/completions"):
        if path.endswith(suffix):
            path = path[: -len(suffix)]
            break
    if not path:
        path = "/v1"
    return urllib.parse.urlunsplit((parts.scheme, parts.netloc, path + "/models", "", ""))


def resolve_api_key(cfg):
    """密钥只有一个来源：设置里填的那个；空着就不发 Authorization。"""
    return str(cfg.get("api_key") or "").strip()


def build_headers(cfg, api_key):
    headers = {
        "Content-Type": "application/json",
        "Accept": "application/json",
        "User-Agent": USER_AGENT,
    }
    if api_key:
        headers["Authorization"] = "Bearer " + api_key
    extra = cfg.get("request_extra_headers") or {}
    if isinstance(extra, dict):
        for key, value in extra.items():
            if str(key).strip().lower() in _HEADER_FORBIDDEN:
                continue
            headers[str(key)] = str(value)
    return headers


# 思考控制：默认 off（不发思考，Qwen3.x 显式 enable_thinking=false）。
# 参数映射参考 Chatbox（src/shared/utils/reasoning-control.ts）与 DSH 的推理强度做法：
# - Qwen3.x/Qwen3.5：enable_thinking + thinking_budget（低 1024 / 中 4096 / 高 8192）
# - OpenAI 系：reasoning_effort（关闭用 none/minimal；o 系列不接受关闭参数则不发）
# - DeepSeek：thinking.type（V4 另加 reasoning_effort low/high/max）
# - OpenRouter：reasoning.effort / reasoning.enabled=false
THINKING_EFFORTS = ("off", "low", "medium", "high")
THINKING_APIS = ("auto", "qwen", "openai", "deepseek", "openrouter", "none")
QWEN_THINKING_BUDGET = {"low": 1024, "medium": 4096, "high": 8192}
DEEPSEEK_EFFORT_BY_LEVEL = {"low": "low", "medium": "high", "high": "max"}


def resolve_thinking_api(cfg):
    api = str(cfg.get("thinking_api") or "auto").strip().lower()
    if api not in THINKING_APIS:
        api = "auto"
    if api != "auto":
        return api
    model = str(cfg.get("model") or "").strip().lower()
    endpoint = api_endpoint(cfg).lower()
    if "openrouter" in endpoint:
        return "openrouter"
    if "qwen3" in model or model.startswith("qwq"):
        return "qwen"
    if "deepseek" in model:
        return "deepseek"
    if re.search(r"(?:^|[/_:-])(?:gpt-5(?:[.\-]|$)|gpt-6|gpt-oss|o[1-9](?:[.\-]|$))", model):
        return "openai"
    return "none"


def build_thinking_fields(cfg):
    """返回要合并进 OpenAI 兼容请求体的思考参数字典；默认 off 也会发关闭参数（无法关闭的模型除外）。"""
    effort = str(cfg.get("thinking_effort") or "off").strip().lower()
    if effort not in THINKING_EFFORTS:
        effort = "off"
    api = resolve_thinking_api(cfg)
    model = str(cfg.get("model") or "").strip().lower()
    if api == "none":
        return {}
    if api == "qwen":
        if effort == "off":
            return {"enable_thinking": False}
        return {"enable_thinking": True, "thinking_budget": QWEN_THINKING_BUDGET[effort]}
    if api == "openai":
        if effort != "off":
            return {"reasoning_effort": effort}
        if re.search(r"(?:^|[/_:-])o[1-9](?:[.\-]|$)", model):
            return {}  # o 系列不支持关闭思考，交给服务端默认
        if re.search(r"gpt-5\.[1-9]|gpt-6", model):
            return {"reasoning_effort": "none"}
        return {"reasoning_effort": "minimal"}
    if api == "deepseek":
        if effort == "off":
            return {"thinking": {"type": "disabled"}}
        fields = {"thinking": {"type": "enabled"}}
        if re.search(r"deepseek[-_]?v?4(?:[.\-]|$)", model):
            fields["reasoning_effort"] = DEEPSEEK_EFFORT_BY_LEVEL[effort]
        return fields
    if api == "openrouter":
        if effort == "off":
            return {"reasoning": {"enabled": False, "exclude": True}}
        return {"reasoning": {"effort": effort, "exclude": False}}
    return {}


def build_body(cfg, messages, temperature, max_tokens=None):
    body = {
        "model": str(cfg.get("model") or ""),
        "messages": messages,
        "temperature": round(float(temperature), 3),
        "top_p": float(cfg.get("top_p", 0.95)),
        "max_tokens": int(max_tokens or cfg.get("max_tokens") or 220),
        "stream": False,
        "n": 1,
    }
    body.update(build_thinking_fields(cfg))
    return body


def _open_connection(cfg, url, connect_timeout):
    parts = urllib.parse.urlsplit(url)
    host = parts.hostname
    port = parts.port or (443 if parts.scheme == "https" else 80)
    if parts.scheme == "https":
        context = ssl._create_unverified_context() if cfg.get("allow_insecure_http") else None
        return http.client.HTTPSConnection(host, port, timeout=connect_timeout, context=context)
    return http.client.HTTPConnection(host, port, timeout=connect_timeout)


def _post_once(cfg, url, payload, log, req_id, attempt=0):
    parts = urllib.parse.urlsplit(url)
    path = parts.path or "/"
    if parts.query:
        path = path + "?" + parts.query
    api_key = resolve_api_key(cfg)
    headers = build_headers(cfg, api_key)
    if log:
        log.add_secret(api_key)
        if log.level == "debug":
            shown = {}
            for key, value in headers.items():
                shown[key] = "***" if key.lower() in ("authorization",) else value
            log.debug("http", "req_id=" + req_id + " POST " + url + " headers=" + json.dumps(shown, ensure_ascii=False))
    connect_timeout = max(0.5, int(cfg.get("connect_timeout_ms", 5000)) / 1000.0)
    request_timeout = max(1.0, int(cfg.get("request_timeout_ms", 20000)) / 1000.0)
    conn = None
    started = time.time()
    try:
        conn = _open_connection(cfg, url, connect_timeout)
        conn.connect()
        try:
            if conn.sock is not None:
                conn.sock.settimeout(request_timeout)
        except OSError:
            pass
        conn.request("POST", path, body=payload, headers=headers)
        resp = conn.getresponse()
        raw = resp.read()
        status = resp.status
    except (socket.timeout, TimeoutError):
        raise MWError("MW-E110", **{"timeout": int(request_timeout)})
    except (ConnectionRefusedError, socket.gaierror, ssl.SSLError):
        raise MWError("MW-E101", **{"endpoint": url})
    except (http.client.HTTPException, OSError):
        raise MWError("MW-E101", **{"endpoint": url})
    finally:
        try:
            if conn is not None:
                conn.close()
        except Exception:
            pass
    text = raw.decode("utf-8", "replace")
    if status == 401:
        raise MWError("MW-E102", detail="HTTP 401")
    if status == 403:
        raise MWError("MW-E103", detail="HTTP 403")
    if status == 404:
        raise MWError("MW-E104", detail="HTTP 404")
    if status == 429:
        raise MWError("MW-E111", detail="HTTP 429")
    if status >= 500:
        raise MWError("MW-E112", detail="HTTP " + str(status))
    if status != 200:
        raise MWError("MW-E999", detail="HTTP " + str(status))
    try:
        data = json.loads(text)
    except ValueError:
        raise MWError("MW-E120", detail="响应不是 JSON")
    content = None
    choices = data.get("choices") if isinstance(data, dict) else None
    if isinstance(choices, list) and choices:
        first = choices[0]
        if isinstance(first, dict):
            message = first.get("message")
            if isinstance(message, dict):
                content = message.get("content")
            if content is None:
                content = first.get("text")
    if content is None:
        raise MWError("MW-E120", detail="响应缺少 choices[0].message.content")
    if log:
        log.debug("http", "req_id=%s status=%d elapsed_ms=%d resp_head=%s" % (
            req_id, status, int((time.time() - started) * 1000), str(content)[:200]))
    return str(content)


def chat_completion(cfg, messages, temperature, log=None, req_id="", cancel=None):
    url = validate_endpoint(cfg)
    body = build_body(cfg, messages, temperature)
    if log:
        extra = {k: body[k] for k in ("enable_thinking", "thinking_budget", "reasoning_effort", "thinking", "reasoning") if k in body}
        log.i("llm", "req_id=%s 思考强度=%s 协议=%s 附加字段=%s" % (
            req_id, str(cfg.get("thinking_effort") or "off"), resolve_thinking_api(cfg), json.dumps(extra, ensure_ascii=False, sort_keys=True)))
    payload = json.dumps(body, ensure_ascii=False).encode("utf-8")
    attempts = max(0, int(cfg.get("retry_max", 1) or 0)) + 1
    last = None
    for i in range(attempts):
        if cancel is not None and cancel.is_set():
            raise MWError("MW-E000", detail="已取消")
        try:
            return _post_once(cfg, url, payload, log, req_id, attempt=i)
        except MWError as exc:
            last = exc
            if exc.code == "MW-E000":
                raise
            if error_retryable(exc.code) and i + 1 < attempts:
                if log:
                    log.warn("http", "req_id=%s attempt=%d retry=1 code=%s" % (req_id, i, exc.code))
                time.sleep(0.25 * (i + 1))
                continue
            raise
    raise last if last is not None else MWError("MW-E999", detail="未知错误")


def list_models(cfg, log=None):
    """GET {base}/models：设置页填充模型下拉。取不到就抛 MWError，UI 仍允许手填。"""
    validate_endpoint(cfg)
    url = models_url(cfg)
    parts = urllib.parse.urlsplit(url)
    api_key = resolve_api_key(cfg)
    headers = build_headers(cfg, api_key)
    headers.pop("Content-Type", None)
    connect_timeout = max(0.5, int(cfg.get("connect_timeout_ms", 5000)) / 1000.0)
    conn = None
    try:
        conn = _open_connection(cfg, url, connect_timeout)
        conn.connect()
        conn.request("GET", parts.path or "/v1/models", headers=headers)
        resp = conn.getresponse()
        raw = resp.read()
        status = resp.status
    except (socket.timeout, TimeoutError):
        raise MWError("MW-E110", **{"timeout": int(connect_timeout)})
    except (OSError, http.client.HTTPException):
        raise MWError("MW-E101", **{"endpoint": url})
    finally:
        try:
            if conn is not None:
                conn.close()
        except Exception:
            pass
    if status == 401:
        raise MWError("MW-E102")
    if status == 404:
        raise MWError("MW-E104")
    if status >= 400:
        raise MWError("MW-E999", detail="HTTP " + str(status))
    try:
        data = json.loads(raw.decode("utf-8", "replace"))
    except ValueError:
        raise MWError("MW-E120", detail="模型列表不是 JSON")
    items = data.get("data") if isinstance(data, dict) else None
    out = []
    if isinstance(items, list):
        for item in items:
            if isinstance(item, dict) and item.get("id"):
                out.append(str(item["id"]))
            elif isinstance(item, str):
                out.append(item)
    if log:
        log.info("models", "count=" + str(len(out)))
    return out


# ============================================================================
# 生成编排：四级降级（契约 §3.5，与 reference/sanitize.mjs 同序同义）
# ============================================================================

def generate_with_fallback(pack, cfg, ctx, call_model, log=None, req_id="", cancel=None):
    started = time.time()
    context = str(ctx.get("context") or "")
    context_tail = context[-24:]
    picked = []

    def push(texts, source):
        for raw in texts:
            for text in build_candidates([raw], cfg, context_tail):
                keys = [dedupe_key(item["text"]) for item in picked]
                if dedupe_key(text) in keys:
                    continue
                if len(picked) < CANDIDATE_COUNT:
                    picked.append({"id": len(picked), "text": text, "source": source})

    def attempt(single, temperature, avoid, extra_system=None):
        opts = dict(ctx)
        opts["single"] = single
        opts["n"] = 1
        opts["temperature"] = temperature
        opts["avoid"] = avoid
        hint = str(ctx.get("author_hints") or "").strip()
        base_extra = str(cfg.get("system_extra") or ctx.get("system_extra") or "").strip()
        parts = [p for p in (hint, base_extra, (extra_system or "").strip()) if p]
        opts["system_extra"] = "\n".join(parts)
        rendered = render_messages(pack, opts)
        content = call_model({"messages": build_messages(rendered), "temperature": temperature,
                              "max_tokens": cfg.get("max_tokens"), "rendered": rendered})
        return extract_candidate_texts(content)

    def failure(exc):
        code = getattr(exc, "code", None) or "MW-E999"
        fmt = dict(getattr(exc, "fmt", {}) or {})
        if log:
            log.error("gen", "req_id=" + req_id + " failed=" + code + " " + str(exc))
        return {
            "ok": False,
            "code": code,
            "message_zh": error_text(code, **fmt),
            "next_zh": error_next(code),
            "partial": picked[:],
            "req_id": req_id,
            "elapsed_ms": int((time.time() - started) * 1000),
        }

    level = 0
    degraded = False
    # ① 主请求
    try:
        push(attempt(False, float(cfg.get("temperature", 0.9)), None), "model")
    except MWError as exc:
        return failure(exc)
    except Exception as exc:  # 未知异常也收敛成中文错误
        return failure(MWError("MW-E999", detail=str(exc)))
    if log:
        log.info("gen", "req_id=%s attempt=0 level=0 picked=%d %s" % (
            req_id, len(picked), log.context_brief(context)))
    # ② 整包重试
    for i in range(int(cfg.get("degrade_retry_n", 1) or 0)):
        if len(picked) >= CANDIDATE_COUNT:
            break
        if cancel is not None and cancel.is_set():
            break
        degraded, level = True, 1
        try:
            push(attempt(False, float(cfg.get("temperature", 0.9)) + 0.05, None,
                         extra_system="这次三条必须差异更大。"), "retry")
        except Exception:
            if log:
                log.warn("gen", "req_id=" + req_id + " level=1 attempt_failed")
        if log:
            log.info("gen", "req_id=%s attempt=%d level=1 picked=%d" % (req_id, i + 1, len(picked)))
    # ③ 并发补足（每次只出 1 条）
    fills = 0 if cfg.get("degrade_parallel_fill") is False else int(cfg.get("degrade_parallel_attempts", 2) or 0)
    for i in range(fills):
        if len(picked) >= CANDIDATE_COUNT:
            break
        if cancel is not None and cancel.is_set():
            break
        degraded, level = True, 2
        avoid = [item["text"] for item in picked]
        try:
            push(attempt(True, float(cfg.get("temperature", 0.9)) + 0.1, avoid), "fill")
        except Exception:
            if log:
                log.warn("gen", "req_id=" + req_id + " level=2 attempt_failed")
        if log:
            log.info("gen", "req_id=%s attempt=f%d level=2 picked=%d" % (req_id, i + 1, len(picked)))
    # ④ 内置兜底
    if len(picked) < CANDIDATE_COUNT and cfg.get("local_fallback") is True:
        degraded, level = True, 3
        push(LOCAL_FALLBACK, "local")
    elapsed = int((time.time() - started) * 1000)
    if len(picked) < CANDIDATE_COUNT:
        got = len(picked)
        if log:
            log.warn("gen", "req_id=%s failed=MW-E121 got=%d level=%d elapsed_ms=%d" % (req_id, got, level, elapsed))
        return {
            "ok": False,
            "code": "MW-E121",
            "message_zh": error_text("MW-E121", got=got),
            "next_zh": error_next("MW-E121"),
            "partial": picked[:],
            "degraded": degraded,
            "degrade_level": level,
            "req_id": req_id,
            "elapsed_ms": elapsed,
        }
    if log:
        log.info("gen", "req_id=%s attempt=f level=%d elapsed_ms=%d n=%d degraded=%s style=%s" % (
            req_id, level, elapsed, len(picked), str(degraded).lower(), str(ctx.get("style") or "default")))
    return {
        "ok": True,
        "candidates": picked[:CANDIDATE_COUNT],
        "degraded": degraded,
        "degrade_level": level,
        "elapsed_ms": elapsed,
        "style": str(ctx.get("style") or "default"),
        "req_id": req_id,
    }


# ============================================================================
# Win32（ctypes）：全局热键 / 取选区 / 剪贴板 / 回填 / 悬浮窗样式
# ============================================================================

if IS_WIN:
    from ctypes import wintypes

    ULONG_PTR = ctypes.c_size_t
    user32 = ctypes.WinDLL("user32", use_last_error=True)
    kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)

    VK_CONTROL = 0x11
    VK_C = 0x43
    VK_V = 0x56
    CF_UNICODETEXT = 13
    GMEM_MOVEABLE = 0x0002
    INPUT_KEYBOARD = 1
    KEYEVENTF_KEYUP = 0x0002
    WM_HOTKEY = 0x0312
    WM_QUIT = 0x0012
    WM_COPY = 0x0301
    WM_GETTEXT = 0x000D
    WM_GETTEXTLENGTH = 0x000E
    SMTO_ABORTIFHUNG = 0x0002
    MOD_ALT = 0x0001
    MOD_CONTROL = 0x0002
    MOD_SHIFT = 0x0004
    MOD_WIN = 0x0008
    MOD_NOREPEAT = 0x4000
    GWL_EXSTYLE = -20
    WS_EX_NOACTIVATE = 0x08000000
    WS_EX_TOOLWINDOW = 0x00000080
    WS_EX_TOPMOST = 0x00000008
    WS_EX_APPWINDOW = 0x00040000
    HWND_TOPMOST = -1
    SWP_NOSIZE = 0x0001
    SWP_NOMOVE = 0x0002
    SWP_NOACTIVATE = 0x0010
    SWP_SHOWWINDOW = 0x0040
    SWP_FRAMECHANGED = 0x0020
    SWP_HIDEWINDOW = 0x0080
    GA_ROOT = 2
    SW_RESTORE = 9
    SPI_GETWORKAREA = 0x0030

    class POINT(ctypes.Structure):
        _fields_ = [("x", ctypes.c_long), ("y", ctypes.c_long)]

    class RECT(ctypes.Structure):
        _fields_ = [("left", ctypes.c_long), ("top", ctypes.c_long),
                    ("right", ctypes.c_long), ("bottom", ctypes.c_long)]

    class GUITHREADINFO(ctypes.Structure):
        _fields_ = [
            ("cbSize", wintypes.DWORD),
            ("flags", wintypes.DWORD),
            ("hwndActive", wintypes.HWND),
            ("hwndFocus", wintypes.HWND),
            ("hwndCapture", wintypes.HWND),
            ("hwndMenuOwner", wintypes.HWND),
            ("hwndMoveSize", wintypes.HWND),
            ("hwndCaret", wintypes.HWND),
            ("rcCaret", RECT),
        ]

    class MOUSEINPUT(ctypes.Structure):
        _fields_ = [("dx", ctypes.c_long), ("dy", ctypes.c_long), ("mouseData", wintypes.DWORD),
                    ("dwFlags", wintypes.DWORD), ("time", wintypes.DWORD), ("dwExtraInfo", ULONG_PTR)]

    class KEYBDINPUT(ctypes.Structure):
        _fields_ = [("wVk", wintypes.WORD), ("wScan", wintypes.WORD), ("dwFlags", wintypes.DWORD),
                    ("time", wintypes.DWORD), ("dwExtraInfo", ULONG_PTR)]

    class HARDWAREINPUT(ctypes.Structure):
        _fields_ = [("uMsg", wintypes.DWORD), ("wParamL", wintypes.WORD), ("wParamH", wintypes.WORD)]

    class INPUTUNION(ctypes.Union):
        _fields_ = [("mi", MOUSEINPUT), ("ki", KEYBDINPUT), ("hi", HARDWAREINPUT)]

    class INPUT(ctypes.Structure):
        _fields_ = [("type", wintypes.DWORD), ("u", INPUTUNION)]

    class MSG(ctypes.Structure):
        _fields_ = [("hwnd", wintypes.HWND), ("message", wintypes.UINT),
                    ("wParam", ctypes.c_size_t), ("lParam", ctypes.c_ssize_t),
                    ("time", wintypes.DWORD), ("pt", POINT)]

    user32.GetForegroundWindow.restype = wintypes.HWND
    user32.SetForegroundWindow.argtypes = [wintypes.HWND]
    user32.SetForegroundWindow.restype = wintypes.BOOL
    user32.BringWindowToTop.argtypes = [wintypes.HWND]
    user32.ShowWindow.argtypes = [wintypes.HWND, ctypes.c_int]
    user32.IsWindow.argtypes = [wintypes.HWND]
    user32.IsIconic.argtypes = [wintypes.HWND]
    user32.GetWindowThreadProcessId.argtypes = [wintypes.HWND, ctypes.c_void_p]
    user32.GetWindowThreadProcessId.restype = wintypes.DWORD
    user32.AttachThreadInput.argtypes = [wintypes.DWORD, wintypes.DWORD, wintypes.BOOL]
    user32.GetCursorPos.argtypes = [ctypes.POINTER(POINT)]
    user32.SystemParametersInfoW.argtypes = [wintypes.UINT, wintypes.UINT, ctypes.c_void_p, wintypes.UINT]
    user32.GetAncestor.argtypes = [wintypes.HWND, wintypes.UINT]
    user32.GetAncestor.restype = wintypes.HWND
    user32.GetWindowLongW.argtypes = [wintypes.HWND, ctypes.c_int]
    user32.GetWindowLongW.restype = ctypes.c_long
    user32.SetWindowLongW.argtypes = [wintypes.HWND, ctypes.c_int, ctypes.c_long]
    user32.SetWindowLongW.restype = ctypes.c_long
    user32.SetWindowPos.argtypes = [wintypes.HWND, wintypes.HWND, ctypes.c_int, ctypes.c_int,
                                    ctypes.c_int, ctypes.c_int, wintypes.UINT]
    user32.SetWindowPos.restype = wintypes.BOOL
    user32.OpenClipboard.argtypes = [wintypes.HWND]
    user32.OpenClipboard.restype = wintypes.BOOL
    user32.GetClipboardData.argtypes = [wintypes.UINT]
    user32.GetClipboardData.restype = ctypes.c_void_p
    user32.SetClipboardData.argtypes = [wintypes.UINT, ctypes.c_void_p]
    user32.SetClipboardData.restype = ctypes.c_void_p
    user32.SendInput.argtypes = [wintypes.UINT, ctypes.POINTER(INPUT), ctypes.c_int]
    user32.SendInput.restype = wintypes.UINT
    user32.RegisterHotKey.argtypes = [wintypes.HWND, ctypes.c_int, wintypes.UINT, wintypes.UINT]
    user32.RegisterHotKey.restype = wintypes.BOOL
    user32.UnregisterHotKey.argtypes = [wintypes.HWND, ctypes.c_int]
    user32.GetMessageW.argtypes = [ctypes.POINTER(MSG), wintypes.HWND, wintypes.UINT, wintypes.UINT]
    user32.GetMessageW.restype = ctypes.c_int
    user32.PostThreadMessageW.argtypes = [wintypes.DWORD, wintypes.UINT, ctypes.c_size_t, ctypes.c_ssize_t]
    user32.PostThreadMessageW.restype = wintypes.BOOL
    user32.GetGUIThreadInfo.argtypes = [wintypes.DWORD, ctypes.POINTER(GUITHREADINFO)]
    user32.GetGUIThreadInfo.restype = wintypes.BOOL
    user32.SendMessageTimeoutW.argtypes = [wintypes.HWND, wintypes.UINT, ctypes.c_size_t,
                                           ctypes.c_ssize_t, wintypes.UINT, wintypes.UINT,
                                           ctypes.POINTER(ctypes.c_size_t)]
    user32.SendMessageTimeoutW.restype = ctypes.c_size_t
    kernel32.GetCurrentThreadId.restype = wintypes.DWORD
    kernel32.GlobalAlloc.argtypes = [wintypes.UINT, ctypes.c_size_t]
    kernel32.GlobalAlloc.restype = ctypes.c_void_p
    kernel32.GlobalLock.argtypes = [ctypes.c_void_p]
    kernel32.GlobalLock.restype = ctypes.c_void_p
    kernel32.GlobalUnlock.argtypes = [ctypes.c_void_p]
    kernel32.GlobalFree.argtypes = [ctypes.c_void_p]
    kernel32.GlobalFree.restype = ctypes.c_void_p
    kernel32.CreateMutexW.argtypes = [ctypes.c_void_p, wintypes.BOOL, wintypes.LPCWSTR]
    kernel32.CreateMutexW.restype = wintypes.HANDLE


def get_foreground_window():
    if not IS_WIN:
        return 0
    try:
        u = ctypes.windll.user32
        u.GetForegroundWindow.restype = ctypes.c_void_p
        return int(u.GetForegroundWindow() or 0)
    except Exception:
        return 0


def window_alive(hwnd):
    if not IS_WIN or not hwnd:
        return False
    return bool(user32.IsWindow(hwnd))


def activate_window(hwnd):
    """还原并前置目标窗口；失败返回 False（调用方决定是否继续粘贴）。"""
    if not IS_WIN or not hwnd or not user32.IsWindow(hwnd):
        return False
    if user32.IsIconic(hwnd):
        user32.ShowWindow(hwnd, SW_RESTORE)
    if int(user32.GetForegroundWindow() or 0) == int(hwnd):
        return True
    if user32.SetForegroundWindow(hwnd):
        return True
    # AttachThreadInput 兜底：绕过前台锁定策略
    try:
        target_tid = user32.GetWindowThreadProcessId(hwnd, None)
        fg = user32.GetForegroundWindow()
        fg_tid = user32.GetWindowThreadProcessId(fg, None) if fg else 0
        cur_tid = kernel32.GetCurrentThreadId()
        attached = False
        if fg_tid and fg_tid != target_tid:
            attached = bool(user32.AttachThreadInput(cur_tid, fg_tid, True))
        user32.BringWindowToTop(hwnd)
        ok = bool(user32.SetForegroundWindow(hwnd))
        if attached:
            user32.AttachThreadInput(cur_tid, fg_tid, False)
        return ok
    except Exception:
        return False


def clipboard_get_text():
    if not IS_WIN:
        return ""
    for _ in range(3):
        if user32.OpenClipboard(None):
            break
        time.sleep(0.05)
    else:
        return ""
    try:
        handle = user32.GetClipboardData(CF_UNICODETEXT)
        if not handle:
            return ""
        pointer = kernel32.GlobalLock(handle)
        if not pointer:
            return ""
        try:
            return ctypes.wstring_at(pointer)
        finally:
            kernel32.GlobalUnlock(handle)
    finally:
        user32.CloseClipboard()


def clipboard_set_text(text, retries=3):
    """写剪贴板；被占用时按契约重试 3 次 × 50ms。"""
    if not IS_WIN:
        return False
    data = (str(text) + "\x00").encode("utf-16-le")
    for attempt in range(max(1, retries)):
        if not user32.OpenClipboard(None):
            time.sleep(0.05)
            continue
        try:
            if not user32.EmptyClipboard():
                time.sleep(0.05)
                continue
            handle = kernel32.GlobalAlloc(GMEM_MOVEABLE, len(data))
            if not handle:
                time.sleep(0.05)
                continue
            pointer = kernel32.GlobalLock(handle)
            if not pointer:
                kernel32.GlobalFree(handle)
                time.sleep(0.05)
                continue
            ctypes.memmove(pointer, data, len(data))
            kernel32.GlobalUnlock(handle)
            if not user32.SetClipboardData(CF_UNICODETEXT, handle):
                kernel32.GlobalFree(handle)
                time.sleep(0.05)
                continue
            return True
        finally:
            user32.CloseClipboard()
    return False


def _key_input(vk, up=False):
    item = INPUT()
    item.type = INPUT_KEYBOARD
    item.u.ki.wVk = int(vk)
    item.u.ki.wScan = 0
    item.u.ki.dwFlags = KEYEVENTF_KEYUP if up else 0
    item.u.ki.time = 0
    item.u.ki.dwExtraInfo = 0
    return item


def press_combo(modifiers, vk):
    """用 SendInput 发组合键（契约 §4.1 明确禁用 keybd_event）。"""
    if not IS_WIN:
        return False
    items = [_key_input(m, False) for m in modifiers]
    items.append(_key_input(vk, False))
    items.append(_key_input(vk, True))
    items.extend(_key_input(m, True) for m in reversed(modifiers))
    array = (INPUT * len(items))(*items)
    sent = user32.SendInput(len(items), array, ctypes.sizeof(INPUT))
    return int(sent or 0) == len(items)


def send_ctrl(vk):
    return press_combo([VK_CONTROL], vk)


def get_gui_thread_info():
    if not IS_WIN:
        return None
    fg = user32.GetForegroundWindow()
    if not fg:
        return None
    tid = user32.GetWindowThreadProcessId(fg, None)
    if not tid:
        return None
    info = GUITHREADINFO()
    info.cbSize = ctypes.sizeof(GUITHREADINFO)
    if not user32.GetGUIThreadInfo(tid, ctypes.byref(info)):
        return None
    return info


def focused_edit_hwnd():
    info = get_gui_thread_info()
    if not info or not info.hwndFocus:
        return 0
    return int(info.hwndFocus)


def _send_message_timeout(hwnd, message, wparam=0, lparam=0, timeout=300):
    if not IS_WIN or not hwnd:
        return False, 0
    out = ctypes.c_size_t(0)
    ok = user32.SendMessageTimeoutW(hwnd, message, wparam, lparam, SMTO_ABORTIFHUNG,
                                    timeout, ctypes.byref(out))
    return bool(ok), int(out.value)


def read_focused_edit_text(max_chars=8000):
    """光标所在输入框的全文（Ctrl+C 取不到时的兜底，只对标准 Edit/RichEdit 有效）。"""
    hwnd = focused_edit_hwnd()
    if not hwnd:
        return ""
    ok, length = _send_message_timeout(hwnd, WM_GETTEXTLENGTH)
    if not ok or length <= 0:
        return ""
    capacity = min(int(length), max_chars * 2) + 2
    buffer = ctypes.create_unicode_buffer(capacity)
    ok, got = _send_message_timeout(hwnd, WM_GETTEXT, capacity,
                                   ctypes.addressof(buffer))
    if not ok or got <= 0:
        return ""
    return buffer.value[:max_chars]


def clipboard_sequence_number():
    """剪贴板变更序号：内容每被写入一次 +1，比「文本是否相同」可靠（P-2）。"""
    if not IS_WIN:
        return 0
    try:
        u = ctypes.windll.user32
        u.GetClipboardSequenceNumber.restype = wintypes.DWORD
        return int(u.GetClipboardSequenceNumber())
    except Exception:
        return 0


def capture_selection(log=None, timeout_ms=900):
    """契约 §4.1 第 1 步：记录前台窗口 → Ctrl+C → 读剪贴板。返回 (文本, hwnd)。

    取文不得吃掉用户原剪贴板（P-1）：先存原文与序号，读完立刻把原文放回。
    """
    if not IS_WIN:
        return "", 0
    hwnd = get_foreground_window()
    before = clipboard_get_text()
    before_seq = clipboard_sequence_number()
    send_ctrl(VK_C)
    text = ""
    deadline = time.time() + max(0.15, timeout_ms / 1000.0)
    while time.time() < deadline:
        time.sleep(0.04)
        current = clipboard_get_text()
        if current and clipboard_sequence_number() != before_seq:
            text = current
            break
    if before and before != text:
        clipboard_set_text(before)
    mark_seq = clipboard_sequence_number()
    method = "ctrl_c"
    if not text:
        fallback = read_focused_edit_text()
        if fallback:
            text = fallback
            method = "wm_gettext"
    if not text:
        focus = focused_edit_hwnd()
        if focus:
            _send_message_timeout(focus, WM_COPY)
            time.sleep(0.08)
            current = clipboard_get_text()
            if current and clipboard_sequence_number() != mark_seq:
                text = current
                method = "wm_copy"
    if log:
        log.info("capture", "hwnd=%s method=%s %s" % (hex(hwnd) if hwnd else "0", method, log.context_brief(text)))
    return text, hwnd


IGNORED_FOREGROUND_CLASSES = {
    "Shell_TrayWnd", "Shell_SecondaryTrayWnd", "Progman", "WorkerW", "MultitaskingViewFrame",
    "ForegroundStaging", "Windows.UI.Core.CoreWindow", "ApplicationFrameWindow_Taskbar", "TkTopLevel",
}


def _win_api():
    u = ctypes.windll.user32
    try:
        u.GetForegroundWindow.restype = ctypes.c_void_p
        u.GetWindowThreadProcessId.argtypes = [ctypes.c_void_p, ctypes.POINTER(wintypes.DWORD)]
        u.GetWindowThreadProcessId.restype = wintypes.DWORD
        u.GetClassNameW.argtypes = [ctypes.c_void_p, wintypes.LPWSTR, ctypes.c_int]
        u.GetClassNameW.restype = ctypes.c_int
        u.IsWindow.argtypes = [ctypes.c_void_p]
        u.IsWindow.restype = wintypes.BOOL
        u.IsIconic.argtypes = [ctypes.c_void_p]
        u.IsIconic.restype = wintypes.BOOL
        u.ShowWindow.argtypes = [ctypes.c_void_p, ctypes.c_int]
        u.BringWindowToTop.argtypes = [ctypes.c_void_p]
        u.SetForegroundWindow.argtypes = [ctypes.c_void_p]
        u.AttachThreadInput.argtypes = [wintypes.DWORD, wintypes.DWORD, wintypes.BOOL]
        u.GetWindowTextLengthW.argtypes = [ctypes.c_void_p]
        u.GetWindowTextW.argtypes = [ctypes.c_void_p, wintypes.LPWSTR, ctypes.c_int]
    except Exception:
        pass
    return u


def window_class_name(hwnd):
    try:
        buf = ctypes.create_unicode_buffer(256)
        _win_api().GetClassNameW(ctypes.c_void_p(int(hwnd)), buf, 256)
        return buf.value
    except Exception:
        return ""


def window_pid(hwnd):
    try:
        pid = wintypes.DWORD(0)
        _win_api().GetWindowThreadProcessId(ctypes.c_void_p(int(hwnd)), ctypes.byref(pid))
        return int(pid.value)
    except Exception:
        return 0


def refocus_window(hwnd):
    """把焦点还给刚才的编辑窗口（点悬浮球/托盘后前台可能变成任务栏或我们自己）。"""
    if not IS_WIN or not hwnd:
        return False
    u = _win_api()
    try:
        if not u.IsWindow(ctypes.c_void_p(int(hwnd))):
            return False
        if int(u.GetForegroundWindow() or 0) == int(hwnd):
            return True
        cur_tid = int(kernel32.GetCurrentThreadId())
        target_tid = int(u.GetWindowThreadProcessId(ctypes.c_void_p(int(hwnd)), None) or 0)
        attached = False
        if cur_tid and target_tid and cur_tid != target_tid:
            attached = bool(u.AttachThreadInput(cur_tid, target_tid, True))
        try:
            ctypes.windll.user32.keybd_event(0x12, 0, 0, 0)
            ctypes.windll.user32.keybd_event(0x12, 0, 2, 0)
        except Exception:
            pass
        if u.IsIconic(ctypes.c_void_p(int(hwnd))):
            u.ShowWindow(ctypes.c_void_p(int(hwnd)), 9)
        u.BringWindowToTop(ctypes.c_void_p(int(hwnd)))
        u.SetForegroundWindow(ctypes.c_void_p(int(hwnd)))
        time.sleep(0.12)
        if attached:
            u.AttachThreadInput(cur_tid, target_tid, False)
        return int(u.GetForegroundWindow() or 0) == int(hwnd)
    except Exception:
        return False


def copy_text_from_window(hwnd, select_all=False, log=None, timeout_ms=800):
    """从指定窗口复制文字：先 Ctrl+C 取选区；select_all=True 时 Ctrl+A→Ctrl+C 取整段，再用→把光标收回到文末。
    全程不破坏用户剪贴板（读完还原）。"""
    if not IS_WIN:
        return ""
    ok_focus = refocus_window(hwnd) if hwnd else True
    before = clipboard_get_text()
    before_seq = clipboard_sequence_number()
    text = ""
    try:
        if select_all:
            send_ctrl(0x41)   # VK_A
            time.sleep(0.07)
        send_ctrl(VK_C)
        deadline = time.time() + max(0.15, timeout_ms / 1000.0)
        while time.time() < deadline:
            time.sleep(0.04)
            cur_seq = clipboard_sequence_number()
            current = clipboard_get_text()
            if current and (cur_seq != before_seq or current != before):
                text = current
                break
    finally:
        if select_all:
            try:
                press_combo([], 0x27)   # VK_RIGHT：把全选折叠到文末，避免之后粘贴覆盖整篇
                time.sleep(0.05)
            except Exception:
                pass
        if before and before != text:
            try:
                clipboard_set_text(before)
            except Exception:
                pass
    if log:
        log.info("capture", "copy hwnd=%s focus=%s mode=%s %s chars=%d" % (
            hex(int(hwnd)) if hwnd else "0", "ok" if ok_focus else "fail",
            "all" if select_all else "selection", log.context_brief(text), len(text)))
    return text


def pointer_pos():
    if not IS_WIN:
        return (0, 0)
    point = POINT()
    if user32.GetCursorPos(ctypes.byref(point)):
        return (int(point.x), int(point.y))
    return (0, 0)


def work_area():
    """主屏可用工作区 (left, top, right, bottom)。"""
    if not IS_WIN:
        return (0, 0, 1920, 1080)
    rect = RECT()
    if user32.SystemParametersInfoW(SPI_GETWORKAREA, 0, ctypes.byref(rect), 0):
        return (int(rect.left), int(rect.top), int(rect.right), int(rect.bottom))
    return (0, 0, 1920, 1080)


def clamp_to_workarea(x, y, width, height, area):
    left, top, right, bottom = area
    x = max(left + 8, min(int(x), right - width - 8))
    y = max(top + 8, min(int(y), bottom - height - 8))
    return int(x), int(y)


def overlay_position(anchor, width, height, area=None, cursor=None):
    """overlay_anchor: cursor → 光标附近；tray / fixed → 右下角。"""
    area = area or work_area()
    left, top, right, bottom = area
    if str(anchor or "cursor") == "cursor":
        cx, cy = cursor if cursor else pointer_pos()
        x, y = cx + 18, cy + 22
        if x + width > right - 8:
            x = cx - width - 18
        if y + height > bottom - 8:
            y = cy - height - 22
    else:
        x, y = right - width - 24, bottom - height - 24
    return clamp_to_workarea(x, y, width, height, area)


def win_set_overlay_styles(hwnd):
    """无边框 + 置顶 + 不进任务栏 + 不抢焦点（WS_EX_NOACTIVATE）。"""
    if not IS_WIN or not hwnd:
        return False
    try:
        root = int(user32.GetAncestor(hwnd, GA_ROOT) or hwnd)
        style = int(user32.GetWindowLongW(root, GWL_EXSTYLE) or 0)
        style = style | WS_EX_NOACTIVATE | WS_EX_TOOLWINDOW | WS_EX_TOPMOST
        style = style & ~WS_EX_APPWINDOW
        user32.SetWindowLongW(root, GWL_EXSTYLE, style)
        user32.SetWindowPos(root, HWND_TOPMOST, 0, 0, 0, 0,
                            SWP_NOMOVE | SWP_NOSIZE | SWP_NOACTIVATE | SWP_FRAMECHANGED)
        return True
    except Exception:
        return False


def win_show_no_activate(hwnd, x, y, width, height):
    if not IS_WIN or not hwnd:
        return False
    try:
        root = int(user32.GetAncestor(hwnd, GA_ROOT) or hwnd)
        user32.SetWindowPos(root, HWND_TOPMOST, int(x), int(y), int(width), int(height),
                            SWP_NOACTIVATE | SWP_SHOWWINDOW)
        return True
    except Exception:
        return False


def win_hide(hwnd):
    if not IS_WIN or not hwnd:
        return False
    try:
        root = int(user32.GetAncestor(hwnd, GA_ROOT) or hwnd)
        user32.SetWindowPos(root, HWND_TOPMOST, -32000, -32000, 0, 0,
                            SWP_NOSIZE | SWP_NOACTIVATE | SWP_HIDEWINDOW)
        return True
    except Exception:
        return False


VK_NAME_MAP = {
    "space": 0x20, "enter": 0x0D, "return": 0x0D, "tab": 0x09, "esc": 0x1B, "escape": 0x1B,
    "backspace": 0x08, "delete": 0x2E, "del": 0x2E, "insert": 0x2D, "ins": 0x2D,
    "up": 0x26, "down": 0x28, "left": 0x25, "right": 0x27,
    "home": 0x24, "end": 0x23, "pageup": 0x21, "pagedown": 0x22,
    "minus": 0xBD, "equal": 0xBB, "plus": 0xBB, "comma": 0xBC, "period": 0xBE,
    "slash": 0xBF, "backslash": 0xDC, "semicolon": 0xBA, "quote": 0xDE,
    "leftbracket": 0xDB, "rightbracket": 0xDD, "grave": 0xC0,
}

MOD_NAMES = {"alt": MOD_ALT, "control": MOD_CONTROL, "ctrl": MOD_CONTROL,
             "shift": MOD_SHIFT, "win": MOD_WIN, "meta": MOD_WIN, "cmd": MOD_WIN, "super": MOD_WIN}


def parse_hotkey(spec):
    """Ctrl+Alt+Space → (mods|MOD_NOREPEAT, vk)。校验失败抛 ValueError（中文原因）。"""
    raw = str(spec or "").replace("＋", "+").replace(" ", "")
    parts = [p for p in raw.split("+") if p]
    mods = 0
    vk = None
    for part in parts:
        low = part.lower()
        if low in MOD_NAMES:
            mods |= MOD_NAMES[low]
            continue
        if vk is not None:
            raise ValueError("组合键里只能有一个主键")
        if re.fullmatch(r"[A-Za-z]", part):
            vk = ord(part.upper())
        elif re.fullmatch(r"[0-9]", part):
            vk = ord(part)
        elif re.fullmatch(r"[Ff]([1-9]|1[0-9]|2[0-4])", part):
            vk = 0x70 + int(part[1:]) - 1
        elif low in VK_NAME_MAP:
            vk = VK_NAME_MAP[low]
        else:
            raise ValueError("认不出这个按键：" + part)
    if vk is None:
        raise ValueError("缺少主键（例如 Ctrl+Alt+Space）")
    if mods == 0:
        raise ValueError("至少要有一个修饰键（Ctrl / Alt / Shift / Win）")
    return mods | MOD_NOREPEAT, vk


def format_hotkey(mods, vk):
    names = []
    if mods & MOD_CONTROL:
        names.append("Ctrl")
    if mods & MOD_ALT:
        names.append("Alt")
    if mods & MOD_SHIFT:
        names.append("Shift")
    if mods & MOD_WIN:
        names.append("Win")
    for name, code in VK_NAME_MAP.items():
        if code == vk and name not in ("plus", "return", "del", "ins", "escape"):
            names.append(name.capitalize())
            break
    else:
        if 0x41 <= vk <= 0x5A or 0x30 <= vk <= 0x39:
            names.append(chr(vk))
        elif 0x70 <= vk <= 0x87:
            names.append("F" + str(vk - 0x70 + 1))
        else:
            names.append("VK" + str(vk))
    return "+".join(names)


class HotkeyManager:
    """独立线程跑 RegisterHotKey + GetMessage 循环，回调里只做入队，不碰 Tk。"""

    def __init__(self, log=None):
        self.log = log
        self.errors = []
        self._lock = threading.Lock()
        self._bindings = {}
        self._registered = []
        self._thread = None
        self._thread_id = 0
        self._ready = threading.Event()

    def start(self, bindings):
        self.stop()
        with self._lock:
            self._bindings = dict(bindings)
        self.errors = []
        self._ready.clear()
        if not IS_WIN:
            return [("all", "非 Windows 平台", 0)]
        self._thread = threading.Thread(target=self._run, name="mw-hotkeys", daemon=True)
        self._thread.start()
        self._ready.wait(2.0)
        return list(self.errors)

    def stop(self):
        thread_id = self._thread_id
        thread = self._thread
        if IS_WIN and thread_id:
            for _ in range(3):
                try:
                    user32.PostThreadMessageW(thread_id, WM_QUIT, 0, 0)
                except Exception:
                    break
                time.sleep(0.05)
        if thread is not None:
            # 必须等热键真正 Unregister 完，否则下一轮 start() 会撞 "already registered"（一审 P-4）
            thread.join(3.0)
            if thread.is_alive() and self.log:
                self.log.error("hotkey", "线程 3s 内未退出，热键可能残留")
        if self._registered and self.log:
            self.log.warn("hotkey", "残留热键 id=" + str(self._registered))
        with self._lock:
            self._registered = []
        self._thread = None
        self._thread_id = 0

    def _run(self):
        try:
            with self._lock:
                items = list(self._bindings.items())
            self._thread_id = int(kernel32.GetCurrentThreadId())
            for hotkey_id, entry in items:
                mods, vk, _callback = entry
                if user32.RegisterHotKey(None, hotkey_id, mods, vk):
                    self._registered.append(hotkey_id)
                else:
                    code = ctypes.get_last_error()
                    try:
                        label = format_hotkey(mods, vk)
                    except Exception:
                        label = "id=" + str(hotkey_id)
                    self.errors.append((hotkey_id, label, int(code or 0)))
            self._ready.set()
            msg = MSG()
            while True:
                got = user32.GetMessageW(ctypes.byref(msg), None, 0, 0)
                if got in (0, -1):
                    break
                if msg.message == WM_HOTKEY:
                    hotkey_id = int(msg.wParam)
                    with self._lock:
                        entry = self._bindings.get(hotkey_id)
                    if entry is not None:
                        try:
                            entry[2]()
                        except Exception:
                            if self.log:
                                self.log.exception("hotkey", "回调异常 id=" + str(hotkey_id))
        except Exception:
            if self.log:
                self.log.exception("hotkey", "热键线程异常")
            self._ready.set()
        finally:
            # 任何退出路径都要释放热键（一审 P-4）
            for hotkey_id in list(self._registered):
                try:
                    user32.UnregisterHotKey(None, hotkey_id)
                except Exception:
                    pass
            self._registered = []
            self._thread_id = 0


# ============================================================================
# 悬浮窗（无边框 / 置顶 / 不进任务栏 / 不抢焦点）
# ============================================================================

STYLE_LABELS_ZH = {
    "default": "默认文风", "action": "动作", "atmosphere": "氛围",
    "dialogue": "对话", "suspense": "悬疑", "ancient": "古风",
}


def style_label_zh(key):
    """提示词包里的英文风格 key → 界面上看得懂的中文名。"""
    k = str(key or "default")
    return STYLE_LABELS_ZH.get(k, k)


class Overlay:
    WIDTH = 568
    BG = "#1b1d22"
    CARD_BG = "#262932"
    CARD_BG_SEL = "#33465e"
    FG = "#e9eaee"
    MUTED = "#9aa1ad"
    ACCENT = "#4f8bd6"
    ERR = "#e06c75"

    def __init__(self, app):
        self.app = app
        self.win = tk.Toplevel(app.root)
        apply_window_icon(self.win)
        self.win.withdraw()
        self.win.overrideredirect(True)
        self.win.attributes("-topmost", True)
        self.win.configure(bg=self.BG)
        self.hwnd = 0
        self.index = 0
        self.candidates = []
        self.result = None
        self.kind = "idle"
        self._build()
        self._prepare_window()

    def _button(self, parent, text, command):
        btn = tk.Button(parent, text=text, command=command, bd=0, relief="flat",
                        bg="#2f3540", fg=self.FG, activebackground=self.ACCENT,
                        activeforeground="#ffffff", font=("Microsoft YaHei UI", 8),
                        padx=10, pady=1, cursor="hand2")
        return btn

    def _build(self):
        # 顶栏：只留小标题 + 状态小字（右上角 ✕ 已去掉，关闭改到左下角）
        header = tk.Frame(self.win, bg=self.BG)
        header.pack(fill="x", padx=12, pady=(6, 2))
        self.title_label = tk.Label(header, text="灵感续 · 三候选", bg=self.BG, fg=self.ACCENT,
                                    font=("Microsoft YaHei UI", 9, "bold"))
        self.title_label.pack(side="left")
        self.meta_label = tk.Label(header, text="", bg=self.BG, fg=self.MUTED,
                                   font=("Microsoft YaHei UI", 8))
        self.meta_label.pack(side="left", padx=(8, 0))

        self.body = tk.Frame(self.win, bg=self.BG)
        self.body.pack(fill="both", expand=True, padx=8, pady=(0, 2))
        self.cards = []
        for i in range(CANDIDATE_COUNT):
            card = tk.Frame(self.body, bg=self.CARD_BG, highlightthickness=1,
                            highlightbackground="#333844", cursor="hand2")
            card.pack(fill="x", pady=3)
            inner = tk.Frame(card, bg=self.CARD_BG, cursor="hand2")
            inner.pack(fill="x", padx=8, pady=5)
            badge = tk.Label(inner, text=str(i + 1), bg=self.CARD_BG, fg=self.ACCENT, width=2,
                             anchor="n", font=("Microsoft YaHei UI", 10, "bold"), cursor="hand2")
            badge.pack(side="left", anchor="n")
            text = tk.Label(inner, text="", bg=self.CARD_BG, fg=self.FG, justify="left",
                            anchor="w", wraplength=self.WIDTH - 100,
                            font=("Microsoft YaHei UI", 10), cursor="hand2")
            text.pack(side="left", fill="x", expand=True, padx=(6, 0))
            for widget in (card, inner, badge, text):
                widget.bind("<Button-1>", lambda e, n=i: self.on_click(n))
                widget.bind("<Button-3>", lambda e, n=i: self.on_copy(n))
            self.cards.append({"frame": card, "inner": inner, "badge": badge, "text": text})

        # 底栏：左下角「关闭」（与手机端一致），右下角只留「换一批」；中间是状态提示
        footer = tk.Frame(self.win, bg=self.BG)
        footer.pack(fill="x", padx=8, pady=(1, 4))
        close_btn = self._button(footer, "关闭", self.hide)
        close_btn.pack(side="left")
        self.regenerate_btn = self._button(footer, "换一批", self.app.regenerate)
        self.regenerate_btn.pack(side="right")
        self.status_label = tk.Label(footer, text="", bg=self.BG, fg=self.MUTED, anchor="w",
                                     justify="left", wraplength=self.WIDTH - 190,
                                     font=("Microsoft YaHei UI", 8))
        self.status_label.pack(side="left", fill="x", expand=True, padx=(8, 6))
        # 底部补充提示：平时不占位（避免面板底部留白），只有出错/提示带第二行说明时才临时出现
        self.hint_label = tk.Label(self.win, text="", bg=self.BG, fg="#7c8492", anchor="w",
                                   justify="left", wraplength=self.WIDTH - 24,
                                   font=("Microsoft YaHei UI", 7))

        self.win.bind("<Up>", lambda e: self.move(-1))
        self.win.bind("<Down>", lambda e: self.move(1))
        self.win.bind("<Return>", lambda e: self.app.insert(self.index))
        self.win.bind("<KP_Enter>", lambda e: self.app.insert(self.index))
        self.win.bind("<Escape>", lambda e: self.hide())
        self.win.bind("<Key-1>", lambda e: self.app.insert(0))
        self.win.bind("<Key-2>", lambda e: self.app.insert(1))
        self.win.bind("<Key-3>", lambda e: self.app.insert(2))

    def set_hint(self, text):
        """底部补充说明：空文本时不占任何高度；非空才临时显示一行/两行。"""
        text = str(text or "")
        try:
            self.set_hint(text)
            if text.strip():
                if not self.hint_label.winfo_ismapped():
                    self.hint_label.pack(fill="x", padx=12, pady=(0, 4))
            else:
                self.hint_label.pack_forget()
        except Exception:
            pass

    def _prepare_window(self):
        self.win.geometry("%dx%d+%d+%d" % (self.WIDTH, 260, -32000, -32000))
        try:
            self.win.deiconify()
            self.win.update_idletasks()
            self.hwnd = int(self.win.winfo_id())
            win_set_overlay_styles(self.hwnd)
        except Exception:
            pass
        finally:
            self.win.withdraw()

    def _paint(self, index):
        for i, entry in enumerate(self.cards):
            selected = (i == index) and self.kind == "result"
            bg = self.CARD_BG_SEL if selected else self.CARD_BG
            for widget in (entry["frame"], entry["inner"], entry["badge"], entry["text"]):
                widget.configure(bg=bg)
            entry["frame"].configure(highlightbackground=self.ACCENT if selected else "#333844")
            entry["badge"].configure(fg="#ffffff" if selected else self.ACCENT)

    def select(self, index, repaint=True):
        if not self.cards:
            return
        self.index = max(0, min(int(index), len(self.cards) - 1))
        if repaint:
            self._paint(self.index)

    def move(self, delta):
        if self.kind != "result":
            return
        self.select((self.index + delta) % CANDIDATE_COUNT)

    def show(self, min_height=132):
        try:
            self.win.deiconify()
            self.win.update_idletasks()
            if not self.hwnd:
                self.hwnd = int(self.win.winfo_id())
            height = max(int(min_height), int(self.win.winfo_reqheight()))
            width = self.WIDTH
            x, y = overlay_position(self.app.cfg.get("overlay_anchor", "cursor"), width, height)
            self.win.geometry("%dx%d+%d+%d" % (width, height, x, y))
            self.win.update_idletasks()
            win_set_overlay_styles(self.hwnd)
            win_show_no_activate(self.hwnd, x, y, width, height)
        except Exception:
            pass

    def show_startup_hint(self, seconds=20):
        """启动后先把面板亮一下，让人知道程序已经在跑；几秒后自动收起。"""
        self.kind = "idle"
        self.result = None
        self.candidates = []
        self._reset_cards()
        self.cards[0]["text"].configure(text="灵感续已就绪（v" + VERSION + "）")
        self.cards[1]["text"].configure(text="点左下角绿色「续」球，或双击托盘图标：生成三条候选")
        self.cards[2]["text"].configure(text="右键「续」球 / 托盘图标：打开设置、退出")
        self.meta_label.configure(text="后台待命中", fg=self.MUTED)
        self.status_label.configure(text="选中后点卡片写入，右键只复制。")
        self.set_hint("")
        self.show(min_height=168)
        try:
            self.win.after(int(seconds * 1000), self.hide)
        except Exception:
            pass

    def hide(self):
        self.kind = "idle"
        try:
            self.win.withdraw()
        except Exception:
            pass

    def _reset_cards(self):
        for entry in self.cards:
            entry["text"].configure(text="")
            entry["frame"].configure(bg=self.CARD_BG, highlightbackground="#333844")
            entry["inner"].configure(bg=self.CARD_BG)
            entry["badge"].configure(bg=self.CARD_BG, fg=self.ACCENT)
            entry["text"].configure(bg=self.CARD_BG)

    def show_busy(self):
        self.kind = "busy"
        self.result = None
        self.candidates = []
        self._reset_cards()
        self.cards[0]["text"].configure(text="正在续写…")
        self.meta_label.configure(text="请求中", fg=self.MUTED)
        self.status_label.configure(text="正在请求模型；等三条候选出来再选。　Esc 可关掉面板")
        self.set_hint("")
        self.show()

    def show_result(self, res):
        self.kind = "result"
        self.result = res
        self.candidates = list(res.get("candidates") or [])[:CANDIDATE_COUNT]
        self._reset_cards()
        for i, entry in enumerate(self.cards):
            if i < len(self.candidates):
                entry["text"].configure(text=self.candidates[i]["text"])
            else:
                entry["text"].configure(text="（这条空着，点「换一批」再来）", fg=self.MUTED)
        badge = " · 降级补足" if res.get("degraded") else ""
        src = str(res.get("source_label") or "")
        src_txt = (" · 上文：" + src) if src else ""
        self.meta_label.configure(text="%s · 用时 %.1f 秒%s%s" % (style_label_zh(res.get("style")), float(res.get("elapsed_ms") or 0) / 1000.0, badge, src_txt), fg=self.MUTED)
        self.status_label.configure(text="点一张卡片直接回填；↑↓ 选、Enter 确认；右键只复制。")
        self.set_hint("")
        self.select(0, repaint=False)
        self._paint(self.index)
        self.show()

    def show_error(self, message, next_text="", keep=False):
        self.kind = "error"
        if not keep:
            self._reset_cards()
        self.meta_label.configure(text="出错了", fg=self.ERR)
        self.status_label.configure(text=str(message))
        self.set_hint(str(next_text))
        self.show()

    def show_note(self, message, next_text=""):
        self.meta_label.configure(text="提示", fg=self.MUTED)
        self.status_label.configure(text=str(message))
        self.set_hint(str(next_text))
        self.show()

    def on_click(self, index):
        if self.kind != "result":
            return
        self.select(index)
        self.app.insert(index)

    def on_copy(self, index):
        if self.kind != "result" or index >= len(self.candidates):
            return
        text = self.candidates[index]["text"]
        if clipboard_set_text(text):
            self.status_label.configure(text="已复制第 " + str(index + 1) + " 条到剪贴板。")
        else:
            self.status_label.configure(text=error_text("MW-E130"))


# ============================================================================
# 设置面板（全图形化，不要求用户写 JSON）
# ============================================================================

FIELD_TABS = [
    ("连接", [
        ("vendor_preset", "厂商预设", "vendor", "收录自 Chatbox 与 DSH 的厂商预置。选一个厂商会填入 API 主机、API 路径、默认模型、思考参数格式；之后仍可手动改。自定义模式默认 API 设定为空白。"),
        ("api_host", "API 主机", "str", "如 http://127.0.0.1:8080/v1 或 https://api.deepseek.com。默认留空；填了主机后空路径会自动补全 /chat/completions"),
        ("api_path", "API 路径", "str", "如 /chat/completions。留空时按主机自动补全；也可以直接粘贴完整接口到主机，系统会自动拆成主机+路径"),
        ("model", "模型名", "model", "从 /v1/models 拉取；取不到可直接手填"),
        ("api_key", "API 密钥", "keymanager", "当前厂商的密钥列表：掩码展示 Key 与备注，可添加/编辑/删除，点「使用」切换当前生效 Key；每个厂商各自保存自己的列表"),
        ("api_key_by_vendor", "各厂商密钥", "hidden", ""),
        ("request_extra_headers", "追加请求头", "headers", "每行一个：键 = 值；键名不能是 Authorization / Content-Type"),
        ("allow_insecure_http", "允许非环回 http", "bool", "环回地址（127.0.0.1 / localhost）永远允许"),
        ("schema_version", "配置版本", "readonly", "契约固定为 1"),
    ]),
    ("采样", [
        ("temperature", "温度", "float", "0.0 ~ 2.0，写小说 0.8~1.0"),
        ("top_p", "Top P", "float", "0.05 ~ 1.0"),
        ("max_tokens", "最大 tokens", "int", "32 ~ 2048，三条候选实测 200 以内"),
        ("thinking_effort", "思考强度", "enum", "默认「关闭」不思考；低/中/高为思考预算低 1024 / 中 4096 / 高 8192。仅控制请求参数，实际是否执行由模型和接口服务决定（本地代理若强制开关，以代理为准）"),
        ("thinking_api", "思考参数格式", "enum", "一般保持自动：Qwen3.x/Qwen3.5→enable_thinking+thinking_budget；OpenAI→reasoning_effort；DeepSeek→thinking；OpenRouter→reasoning。模型名自定义识别不到时可手动指定"),
        ("context_chars", "上文长度", "int", "从光标前最多取多少字，100 ~ 4000"),
        ("context_mode", "取上文方式", "enum", "当前只有 cursor_prefix（光标前文本）"),
        ("context_source", "从哪儿取上文", "enum", "自动＝选中文字 / 当前输入框整段 → 文件；剪贴板需单独选「只要剪贴板」"),
        ("context_file", "上文文件（txt / md / docx）", "file", "「从哪儿取上文」选「只要文件」或自动兜底时读它"),
        ("person_view", "人称与视角", "enum", "自由度 1：谁在说。自动＝跟随文风预设；第三人称客观＝只写外部动作，谁的心理都不写"),
        ("psych", "心理描写", "enum", "自由度 2：能不能写心里想什么。自动＝跟随文风预设"),
        ("style_preset", "文风", "style", "自由度 3：句子长什么样。读提示词包里的 [style.*] 段；下方可按你的文章自动推荐"),
        ("system_extra", "作者偏好（可空）", "text", "追加到 system 末尾，最多 200 字"),
        ("min_chars", "候选最短字数", "int", "短于这个值直接丢弃"),
        ("max_chars", "候选最长字数", "int", "超出按句号截断"),
        ("sentences_min", "最少句数", "int_readonly", "契约固定为 1"),
        ("sentences_max", "最多句数", "int", "契约固定为 3"),
        ("dedupe", "开启去重", "bool", "键相同或前缀包含时只留较长的一条"),
        ("candidate_count", "候选条数", "readonly", "契约固定为 3"),
    ]),
    ("降级", [
        ("connect_timeout_ms", "建连超时（ms）", "int", "1000 ~ 30000"),
        ("request_timeout_ms", "整请求超时（ms）", "int", "3000 ~ 180000"),
        ("retry_max", "网络重试次数", "int", "0 ~ 3，只用于网络/5xx"),
        ("degrade_retry_n", "整包重试次数", "int", "0 ~ 2，只有「不够 3 条」才用"),
        ("degrade_parallel_fill", "并发单条补足", "bool", "还差几条就并发补几次"),
        ("degrade_parallel_attempts", "补足并发数", "int", "1 ~ 4"),
        ("local_fallback", "内置句兜底", "bool", "默认关；开了才会用本地句子凑满 3 条"),
    ]),
    ("回填", [
        ("insert_mode", "回填方式", "enum", "clipboard_paste=剪贴板+Ctrl+V；clipboard_only=只复制"),
        ("insert_restore_focus", "粘贴前还原窗口", "bool", "先把刚才的编辑窗口还原为前台"),
        ("insert_paste_delay_ms", "写入后延迟（ms）", "int", "0 ~ 1000，写剪贴板到按 Ctrl+V 的间隔"),
        ("insert_clipboard_restore", "粘贴后还原剪贴板", "bool", "700ms 后把你原来的剪贴板还回去"),
        ("insert_append_at_cursor", "插在光标处", "bool", "关掉则追加到文末（PC 端由粘贴位置决定）"),
    ]),
    ("快捷键与触发", [
        ("hotkeys_enabled", "启用快捷键（总开关）", "bool", "关掉后所有快捷键都不生效；托盘和悬浮面板仍可用，再打开即恢复"),
        ("hotkey_settings", "打开设置的热键", "hotkey", "默认 Ctrl+Alt+S"),
        ("hotkey_hide", "收起面板的热键", "hotkey", "默认 Ctrl+Alt+X"),
        ("hotkey_generate", "生成热键", "hotkey", "点「捕获」后按下组合键，例如 Ctrl+Alt+Space"),
        ("hotkey_insert_1", "选第 1 条热键", "hotkey", "默认 Ctrl+Alt+1"),
        ("hotkey_insert_2", "选第 2 条热键", "hotkey", "默认 Ctrl+Alt+2"),
        ("hotkey_insert_3", "选第 3 条热键", "hotkey", "默认 Ctrl+Alt+3"),
        ("ball_enabled", "显示圆形悬浮球（「续」球）", "bool", "屏幕上常驻的圆球：左键单击续写、按住拖动、右键菜单；与手机端一致"),
        ("overlay_enabled", "显示结果面板", "bool", "关掉后只靠热键回填，不弹面板"),
        ("overlay_anchor", "悬浮窗位置", "enum", "cursor=光标附近，tray/fixed=右下角"),
        ("float_ball_enabled", "悬浮球（Android）", "bool", "PC 端不适用，仅保持双端字段一致"),
        ("float_ball_tap_action", "悬浮球点按（Android）", "enum", "PC 端不适用"),
        ("float_ball_long_press_action", "悬浮球长按（Android）", "enum", "PC 端不适用"),
        ("notification_enabled", "常驻通知（Android）", "bool", "PC 端不适用"),
    ]),
    ("日志", [
        ("log_enabled", "写日志", "bool", "关掉就不再落盘"),
        ("log_dir", "日志目录", "dir", "支持 %APPDATA% 这类环境变量"),
        ("log_level", "日志级别", "enum", "debug 会记请求头（密钥已打码）"),
        ("log_keep_days", "保留天数", "int", "1 ~ 90"),
        ("log_context", "记录上文正文", "bool", "关掉只记长度和前 20 字"),
        ("log_redact", "密钥打码", "readonly", "契约要求恒为 true，不可改"),
    ]),
]



# ============================================================================
# 现代化界面主题（深绿主色，与 Android 端一致）
# ============================================================================
MW_PALETTE = {
    "bg": "#EEF3F0", "card": "#FFFFFF", "accent": "#2F6F5B", "accent_dark": "#24594A",
    "text": "#1B2A24", "muted": "#6B7A74", "border": "#D6E2DC", "tab": "#DCE8E2",
}


def apply_window_icon(win):
    """给 Tk 窗口换上软件图标（资源目录或源码 assets 目录里的 musewrite.ico）。"""
    try:
        base = getattr(sys, "_MEIPASS", None) or os.path.dirname(os.path.abspath(sys.executable))
        cands = [os.path.join(base, "resources", "musewrite.ico"),
                 os.path.join(os.path.dirname(os.path.abspath(__file__)), "assets", "musewrite.ico")]
        for ico in cands:
            if os.path.exists(ico):
                win.iconbitmap(ico)
                return True
    except Exception:
        pass
    return False


def apply_mw_theme(root):
    """全局 ttk 主题：clam + 深绿点缀 + 微软雅黑，去掉原生灰色老气外观。"""
    p = MW_PALETTE
    try:
        style = ttk.Style(root)
        try:
            style.theme_use("clam")
        except Exception:
            pass

        def sc(name, **kw):
            try:
                style.configure(name, **kw)
            except Exception:
                pass

        def sm(name, **kw):
            try:
                style.map(name, **kw)
            except Exception:
                pass

        font = ("Microsoft YaHei UI", 10)
        sc(".", background=p["bg"], foreground=p["text"], font=font)
        sc("TFrame", background=p["bg"])
        sc("Card.TFrame", background=p["card"])
        sc("Bar.TFrame", background=p["bg"])
        sc("TLabel", background=p["bg"], foreground=p["text"])
        sc("Card.TLabel", background=p["card"], foreground=p["text"])
        sc("Muted.TLabel", background=p["bg"], foreground=p["muted"], font=("Microsoft YaHei UI", 9))
        sc("Hint.TLabel", background=p["card"], foreground=p["muted"], font=("Microsoft YaHei UI", 9))
        sc("Title.TLabel", background=p["bg"], foreground=p["accent"], font=("Microsoft YaHei UI", 18, "bold"))
        sc("Sub.TLabel", background=p["bg"], foreground=p["muted"], font=("Microsoft YaHei UI", 9))
        sc("Link.TLabel", background=p["bg"], foreground="#1D6FD8", font=("Microsoft YaHei UI", 9))
        # 按钮
        sc("TButton", background="#FFFFFF", foreground=p["text"], bordercolor=p["border"], lightcolor="#FFFFFF",
           darkcolor="#FFFFFF", borderwidth=1, focusthickness=0, padding=(14, 6), relief="flat", font=font)
        sm("TButton", background=[("active", "#E8F1EC"), ("pressed", "#D8E8E0"), ("disabled", "#F1F5F3")],
           bordercolor=[("active", p["accent"])], foreground=[("disabled", "#A0AEA8")])
        sc("Accent.TButton", background=p["accent"], foreground="#FFFFFF", bordercolor=p["accent"], lightcolor=p["accent"],
           darkcolor=p["accent"], borderwidth=0, padding=(18, 7), relief="flat", font=("Microsoft YaHei UI", 10, "bold"))
        sm("Accent.TButton", background=[("active", p["accent_dark"]), ("pressed", p["accent_dark"])],
           foreground=[("active", "#FFFFFF")], lightcolor=[("active", p["accent_dark"])], darkcolor=[("active", p["accent_dark"])])
        # 勾选框
        sc("TCheckbutton", background=p["card"], foreground=p["text"], focuscolor=p["card"], indicatorcolor="#FFFFFF",
           indicatormargin=(0, 0, 8, 0), font=font)
        sm("TCheckbutton", background=[("active", p["card"])], indicatorcolor=[("selected", p["accent"]), ("active", "#EAF3EE")],
           foreground=[("disabled", p["muted"])])
        # 输入框 / 下拉
        sc("TEntry", fieldbackground="#FFFFFF", foreground=p["text"], bordercolor=p["border"], lightcolor=p["border"],
           darkcolor=p["border"], padding=5, relief="flat")
        sm("TEntry", bordercolor=[("focus", p["accent"])], lightcolor=[("focus", p["accent"])], darkcolor=[("focus", p["accent"])])
        sc("TCombobox", fieldbackground="#FFFFFF", background="#FFFFFF", foreground=p["text"], bordercolor=p["border"],
           lightcolor=p["border"], darkcolor=p["border"], arrowcolor=p["accent"], padding=4)
        sm("TCombobox", fieldbackground=[("readonly", "#FFFFFF")], selectbackground=[("readonly", "#FFFFFF")],
           selectforeground=[("readonly", p["text"])], bordercolor=[("focus", p["accent"])])
        # 选项卡
        sc("TNotebook", background=p["bg"], borderwidth=0, tabmargins=(2, 0, 2, 0))
        sc("TNotebook.Tab", background=p["tab"], foreground=p["muted"], padding=(16, 9), borderwidth=0,
           font=("Microsoft YaHei UI", 10))
        sm("TNotebook.Tab", background=[("selected", p["card"]), ("active", "#E7F1EC")],
           foreground=[("selected", p["accent"]), ("active", p["text"])], expand=[("selected", (0, 0, 0, 0))])
        # 滚动条
        sc("Vertical.TScrollbar", background="#C9D8D1", troughcolor="#F3F7F5", bordercolor="#F3F7F5", arrowcolor=p["accent"], relief="flat")
    except Exception:
        pass


# PC 设置页不展示的字段：仅安卓使用、只读契约常量、以及内部隐藏字段（配置仍保留以兼容双端互拷）
PC_UI_HIDDEN_KEYS = {
    "float_ball_enabled", "float_ball_tap_action", "float_ball_long_press_action", "notification_enabled",
    "schema_version", "candidate_count", "sentences_min", "log_redact",
    "context_order", "vision_enabled", "vision_api_host", "vision_api_path", "vision_api_key", "vision_model",
}


class SettingsDialog:
    WIN_BG = "#F3F3F3"
    WIN_CARD = "#FFFFFF"
    WIN_TEXT = "#1A1A1A"
    WIN_MUTED = "#6B6B6B"
    WIN_BORDER = "#E3E3E3"

    def __init__(self, app):
        self.app = app
        self.cfg = dict(app.cfg)
        self.vars = {}
        self.kinds = {}
        self.widgets = {}
        self.pages = []
        self.nav_items = []
        self.win = tk.Toplevel(app.root)
        apply_window_icon(self.win)
        self.win.title("灵感续 · 设置")
        self.win.geometry("880x640")
        self.win.minsize(800, 580)
        self.win.configure(bg=self.WIN_BG)
        self.win.protocol("WM_DELETE_WINDOW", self.close)
        self.schema = load_schema() or {}
        self.vendors = load_vendors()
        self.vendor_by_label = {v.get("name", v["id"]): v for v in self.vendors}
        old_vid = str(self.cfg.get("vendor_preset") or "custom")
        old_key = str(self.cfg.get("api_key") or "").strip()
        self.key_by_vendor = normalize_key_vault(self.cfg.get("api_key_by_vendor"), old_vid, old_key)
        self.key_rows_frame = None
        self.enums = {}
        for key, spec in (self.schema.get("properties") or {}).items():
            if isinstance(spec, dict) and isinstance(spec.get("enum"), list):
                self.enums[key] = list(spec["enum"])
        self.styles = app.pack.style_names() or ["default"]
        BG = self.WIN_BG
        nav_font = ("Microsoft YaHei UI", 10)
        nav_font_b = ("Microsoft YaHei UI", 10, "bold")

        shell = tk.Frame(self.win, bg=BG)
        shell.pack(fill="both", expand=True)

        # ---------- 左侧导航（仿 Win11 设置的纵向导航，紧凑） ----------
        sidebar = tk.Frame(shell, bg=BG, width=178)
        sidebar.pack(side="left", fill="y", padx=(10, 0), pady=(8, 8))
        sidebar.pack_propagate(False)

        brand = tk.Frame(sidebar, bg=BG)
        brand.pack(fill="x", padx=10, pady=(2, 10))
        tk.Label(brand, text="灵感续", bg=BG, fg=self.WIN_TEXT, font=("Microsoft YaHei UI", 13, "bold")).pack(anchor="w")
        tk.Label(brand, text="偏好设置", bg=BG, fg=self.WIN_MUTED, font=("Microsoft YaHei UI", 8)).pack(anchor="w")

        tabs = [(name, [sp for sp in specs if sp[0] not in PC_UI_HIDDEN_KEYS]) for name, specs in FIELD_TABS]
        for i, (tab_name, specs) in enumerate(tabs):
            rowf = tk.Frame(sidebar, bg=BG)
            rowf.pack(fill="x", pady=1)
            bar = tk.Frame(rowf, bg=BG, width=3, height=28)
            bar.pack(side="left", fill="y")
            bar.pack_propagate(False)
            btn = tk.Button(rowf, text="  " + tab_name, anchor="w", bd=0, relief="flat", bg=BG, fg=self.WIN_TEXT,
                            activebackground="#E7EFEA", activeforeground=self.WIN_TEXT, font=nav_font,
                            padx=8, pady=4, cursor="hand2", highlightthickness=0,
                            command=lambda idx=i: self._select_page(idx))
            btn.pack(side="left", fill="x", expand=True)
            self.nav_items.append({"row": rowf, "bar": bar, "btn": btn})

        # 侧栏底部：关于信息
        about = tk.Frame(sidebar, bg=BG)
        about.pack(side="bottom", fill="x", padx=10, pady=(8, 0))
        tk.Frame(about, bg=self.WIN_BORDER, height=1).pack(fill="x", pady=(0, 8))
        link = tk.Label(about, text="项目主页 / 更新日志\n" + REPO_URL, bg=BG, fg="#0067C0",
                        font=("Microsoft YaHei UI", 8), justify="left", anchor="w", cursor="hand2", wraplength=158)
        link.pack(anchor="w")
        link.bind("<Button-1>", lambda e: webbrowser.open(REPO_URL))
        tk.Label(about, text="当前版本 v" + VERSION, bg=BG, fg=self.WIN_MUTED, font=("Microsoft YaHei UI", 8)).pack(anchor="w", pady=(4, 0))

        # ---------- 右侧内容 ----------
        main = tk.Frame(shell, bg=BG)
        main.pack(side="left", fill="both", expand=True, padx=(16, 16), pady=(10, 10))
        pages_box = tk.Frame(main, bg=BG)
        pages_box.pack(fill="both", expand=True)
        pages_box.grid_rowconfigure(0, weight=1)
        pages_box.grid_columnconfigure(0, weight=1)

        for i, (tab_name, specs) in enumerate(tabs):
            page = tk.Frame(pages_box, bg=BG)
            page.grid(row=0, column=0, sticky="nsew")
            tk.Label(page, text=tab_name, bg=BG, fg=self.WIN_TEXT, font=("Microsoft YaHei UI", 15, "bold")).pack(anchor="w", pady=(0, 8))
            holder = tk.Frame(page, bg=self.WIN_CARD, highlightbackground=self.WIN_BORDER, highlightthickness=1)
            holder.pack(fill="both", expand=True)
            canvas = tk.Canvas(holder, bg=self.WIN_CARD, highlightthickness=0, bd=0)
            vsb = ttk.Scrollbar(holder, orient="vertical", command=canvas.yview)
            canvas.configure(yscrollcommand=vsb.set)
            vsb.pack(side="right", fill="y")
            canvas.pack(side="left", fill="both", expand=True)
            card = ttk.Frame(canvas, style="Card.TFrame", padding=(22, 12, 22, 16))
            win_id = canvas.create_window((0, 0), window=card, anchor="nw")
            card.columnconfigure(1, weight=1)
            card.bind("<Configure>", lambda e, c=canvas: c.configure(scrollregion=c.bbox("all")))
            canvas.bind("<Configure>", lambda e, c=canvas, w=win_id: c.itemconfigure(w, width=e.width))
            canvas.bind("<Enter>", lambda e, c=canvas: c.bind_all("<MouseWheel>", lambda ev, cc=c: cc.yview_scroll(int(-ev.delta / 120), "units")))
            canvas.bind("<Leave>", lambda e, c=canvas: c.unbind_all("<MouseWheel>"))
            for row, (key, label, kind, hint) in enumerate(specs):
                self._build_row(card, row, key, label, kind, hint)
            if tab_name == "连接":
                self._build_conn_helpers(card, len(specs))
            if any(spec[0] == "style_preset" for spec in specs):
                self._build_style_helpers(card, len(specs))
            card.columnconfigure(0, minsize=140)
            self.pages.append(page)

        # 底部：状态行 + 操作按钮
        self.status = tk.Label(main, text="配置保存在：" + app.config_file, bg=BG, fg=self.WIN_MUTED,
                               font=("Microsoft YaHei UI", 8), anchor="w")
        self.status.pack(fill="x", pady=(6, 2))
        bar = tk.Frame(main, bg=BG)
        bar.pack(fill="x", pady=(2, 0))
        ttk.Button(bar, text="打开配置目录", command=self.open_config_dir).pack(side="left")
        ttk.Button(bar, text="保存", style="Accent.TButton", command=self.save).pack(side="right")
        ttk.Button(bar, text="取消", command=self.close).pack(side="right", padx=(0, 8))

        # API 主机/路径联动：空路径自动补 /chat/completions；粘贴完整地址自动拆分
        self._updating_api = False
        if "api_host" in self.vars:
            self.vars["api_host"].trace_add("write", self._on_api_field_changed)
        if "api_path" in self.vars:
            self.vars["api_path"].trace_add("write", self._on_api_field_changed)
        self._update_api_preview()
        self._refresh_key_manager()
        self._sync_parallel_attempts()
        if "degrade_parallel_fill" in self.vars:
            self.vars["degrade_parallel_fill"].trace_add("write", lambda *a: self._sync_parallel_attempts())
        self._select_page(0)

    def _sync_parallel_attempts(self):
        """「补足并发数」只在开启「并发单条补足」时可编辑；关闭时置灰，避免看起来像无用冗余项。"""
        widget = self.widgets.get("degrade_parallel_attempts")
        var = self.vars.get("degrade_parallel_fill")
        if widget is None or var is None:
            return
        enabled = bool(var.get())
        try:
            widget.configure(state="normal" if enabled else "disabled")
        except Exception:
            pass

    def _on_api_field_changed(self, *args):
        if getattr(self, "_updating_api", False):
            return
        host = (self.vars.get("api_host").get() if "api_host" in self.vars else "") or ""
        path = (self.vars.get("api_path").get() if "api_path" in self.vars else "") or ""
        changed = False
        if "/chat/completions" in host:
            h, p = api_split(host.strip())
            host, path = h, p
            changed = True
        elif host.strip() and not path.strip():
            path = DEFAULT_API_PATH
            changed = True
        if changed:
            self._updating_api = True
            try:
                if "api_host" in self.vars:
                    self.vars["api_host"].set(host)
                if "api_path" in self.vars:
                    self.vars["api_path"].set(path)
            finally:
                self._updating_api = False
        self._update_api_preview(host, path)

    def _update_api_preview(self, host=None, path=None):
        if "api_host" not in self.vars or "api_path" not in self.vars:
            return
        if host is None:
            host = self.vars["api_host"].get()
        if path is None:
            path = self.vars["api_path"].get()
        full = api_compose(host, path)
        label = getattr(self, "api_preview_label", None)
        if label is not None:
            label.configure(text=("预览：" + full) if full else "预览：（填写 API 主机后自动补全 /chat/completions）")

    def _select_page(self, index):
        """左侧导航切换页面（仿 Win11 设置：选中项浅底 + 左侧强调条）。"""
        if not self.pages:
            return
        index = max(0, min(int(index), len(self.pages) - 1))
        for i, item in enumerate(self.nav_items):
            if i == index:
                item["row"].configure(bg="#E9F1ED")
                item["bar"].configure(bg=MW_PALETTE["accent"])
                item["btn"].configure(bg="#E9F1ED", fg=MW_PALETTE["accent"], font=("Microsoft YaHei UI", 10, "bold"))
            else:
                item["row"].configure(bg=self.WIN_BG)
                item["bar"].configure(bg=self.WIN_BG)
                item["btn"].configure(bg=self.WIN_BG, fg=self.WIN_TEXT, font=("Microsoft YaHei UI", 10))
        self.pages[index].tkraise()

    def _build_row(self, parent, row, key, label, kind, hint):
        anchor = ttk.Label(parent, text=label, style="Card.TLabel")
        anchor.grid(row=row * 2, column=0, sticky="w", pady=(9, 0), padx=(0, 14))
        self.kinds[key] = kind
        if kind == "hidden":
            return
        value = self.cfg.get(key, DEFAULT_CONFIG.get(key))
        if kind == "bool":
            var = tk.BooleanVar(value=bool(value))
            widget = ttk.Checkbutton(parent, variable=var)
        elif kind == "enum":
            raw_values = self.enums.get(key) or [str(value)]
            if key == "context_source":
                raw_values = [v for v in raw_values if v in PC_CONTEXT_SOURCES]
            labels_map = ENUM_LABELS.get(key, {})
            options = [labels_map.get(v, v) for v in raw_values]
            cur = "" if value is None else str(value)
            if key == "context_source" and cur not in raw_values:
                cur = "auto"
            var = tk.StringVar(value=labels_map.get(cur, cur))
            widget = ttk.Combobox(parent, textvariable=var, values=options, state="readonly")
        elif kind == "vendor":
            options = [v.get("name", v["id"]) for v in self.vendors]
            cur_id = str(value or "custom")
            cur_label = next((v.get("name", v["id"]) for v in self.vendors if v["id"] == cur_id), cur_id)
            var = tk.StringVar(value=cur_label)
            widget = ttk.Combobox(parent, textvariable=var, values=options, state="readonly")
            widget.bind("<<ComboboxSelected>>", lambda e: self._apply_vendor())
        elif kind == "style":
            options = [style_label_zh(x) for x in self.styles]
            cur = str(value if value is not None else "default")
            var = tk.StringVar(value=style_label_zh(cur))
            widget = ttk.Combobox(parent, textvariable=var, values=options, state="readonly")
        elif kind == "model":
            options = [str(value)] if value else []
            var = tk.StringVar(value=str(value if value is not None else ""))
            widget = ttk.Combobox(parent, textvariable=var, values=options, state="normal")
        elif kind == "keymanager":
            var = None
            widget = ttk.Frame(parent, style="Card.TFrame")
            self.key_rows_frame = widget
        elif kind == "secret":
            var = tk.StringVar(value=str(value or ""))
            widget = ttk.Entry(parent, textvariable=var, show="*")
            widget.bind("<FocusOut>", lambda e: None)
        elif kind == "readonly":
            var = tk.StringVar(value=str(value))
            widget = ttk.Entry(parent, textvariable=var, state="readonly")
        elif kind == "int_readonly":
            var = tk.StringVar(value=str(value))
            widget = ttk.Entry(parent, textvariable=var, state="readonly")
        elif kind == "hotkey":
            var = tk.StringVar(value=str(value or ""))
            holder = ttk.Frame(parent, style="Card.TFrame")
            widget = ttk.Entry(holder, textvariable=var)
            widget.pack(side="left", fill="x", expand=True)
            ttk.Button(holder, text="捕获", width=6,
                       command=lambda k=key: self.capture_hotkey(k)).pack(side="left", padx=(6, 0))
            widget = holder
        elif kind == "headers":
            widget = tk.Text(parent, height=3, width=42, wrap="none", bg="#FFFFFF", fg=MW_PALETTE["text"], relief="flat", highlightthickness=1, highlightbackground=MW_PALETTE["border"], highlightcolor=MW_PALETTE["accent"], font=("Consolas", 10))
            lines = []
            if isinstance(value, dict):
                lines = [str(k) + " = " + str(v) for k, v in value.items()]
            widget.insert("1.0", "\n".join(lines))
            var = None
        elif kind == "text":
            widget = tk.Text(parent, height=2, width=42, wrap="word", bg="#FFFFFF", fg=MW_PALETTE["text"], relief="flat", highlightthickness=1, highlightbackground=MW_PALETTE["border"], highlightcolor=MW_PALETTE["accent"], font=("Microsoft YaHei UI", 10))
            widget.insert("1.0", str(value or ""))
            var = None
        elif kind == "dir":
            var = tk.StringVar(value=str(value or ""))
            holder = ttk.Frame(parent, style="Card.TFrame")
            widget = ttk.Entry(holder, textvariable=var)
            widget.pack(side="left", fill="x", expand=True)
            ttk.Button(holder, text="选择…", width=7,
                       command=lambda k=key: self.pick_dir(k)).pack(side="left", padx=(6, 0))
            widget = holder
        elif kind == "file":
            var = tk.StringVar(value=str(value or ""))
            holder = ttk.Frame(parent, style="Card.TFrame")
            widget = ttk.Entry(holder, textvariable=var)
            widget.pack(side="left", fill="x", expand=True)
            ttk.Button(holder, text="选择…", width=7,
                       command=lambda k=key: self.pick_file(k)).pack(side="left", padx=(6, 0))
            widget = holder
        else:
            var = tk.StringVar(value="" if value is None else str(value))
            widget = ttk.Entry(parent, textvariable=var)
        widget.grid(row=row * 2, column=1, sticky="ew")
        self.vars[key] = var
        self.widgets[key] = widget
        if hint:
            ttk.Label(parent, text=hint, style="Hint.TLabel").grid(
                row=row * 2 + 1, column=1, sticky="w", pady=(2, 4))
        if key == "api_path":
            self.api_preview_label = ttk.Label(parent, text="", style="Hint.TLabel")
            self.api_preview_label.grid(row=row * 2 + 2, column=1, sticky="w", pady=(0, 4))

    def _apply_vendor(self):
        """选厂商预设：填 API 主机/路径、model、thinking_api，并切换该厂商自己的 key。"""
        var = self.vars.get("vendor_preset")
        v = self.vendor_by_label.get(var.get()) if var is not None else None
        if not v:
            return
        new_id = str(v.get("id"))
        self.cfg["vendor_preset"] = new_id
        if v.get("id") == "custom":
            if "api_host" in self.vars:
                self.vars["api_host"].set("")
            if "api_path" in self.vars:
                self.vars["api_path"].set("")
            self._refresh_key_manager()
            return
        host = str(v.get("api_host") or "")
        path = str(v.get("api_path") or "")
        if not host and v.get("endpoint"):
            host, path = api_split(v["endpoint"])
        if "api_host" in self.vars:
            self.vars["api_host"].set(host)
        if "api_path" in self.vars:
            self.vars["api_path"].set(path or "/chat/completions")
        models = [str(x) for x in (v.get("models") or []) if str(x)]
        if "model" in self.vars:
            w = self.widgets.get("model")
            if isinstance(w, ttk.Combobox):
                w.configure(values=models)
            if models:
                self.vars["model"].set(models[0])
        api = str(v.get("thinking_api") or "auto")
        if "thinking_api" in self.vars:
            self.vars["thinking_api"].set(THINKING_API_LABELS.get(api, api))
        note = str(v.get("note") or "")
        auth = str(v.get("auth") or "api_key")
        msg = "已选厂商：" + str(v.get("name")) + "；已填入接口地址 / 默认模型 / 思考参数格式，点「保存」生效。"
        if models:
            msg += " 模型可手动改成该厂商的其他模型。"
        if auth == "oauth" or note:
            msg += " " + note
        try:
            self.status.configure(text=msg)
        except Exception:
            pass

        self._refresh_key_manager()

    def _refresh_key_manager(self):
        """当前厂商的 Key 列表（DeepSeek 开放平台风格）：掩码 Key | 备注 | 使用/当前 | 编辑 | 删除。"""
        frame = getattr(self, "key_rows_frame", None)
        if frame is None:
            return
        for w in frame.winfo_children():
            w.destroy()
        vid = str(self.cfg.get("vendor_preset") or "custom")
        items = self.key_by_vendor.get(vid, [])
        if not items:
            ttk.Label(frame, text="还没有 API Key，点下方「＋ 添加 API 密钥」。", style="Hint.TLabel").grid(row=0, column=0, columnspan=4, sticky="w", pady=(0, 4))
        head_row = 0 if not items else 0
        if items:
            ttk.Label(frame, text="Key（掩码）", style="Hint.TLabel").grid(row=0, column=0, sticky="w")
            ttk.Label(frame, text="备注", style="Hint.TLabel").grid(row=0, column=1, sticky="w", padx=(12, 12))
            ttk.Label(frame, text="操作", style="Hint.TLabel").grid(row=0, column=2, sticky="w")
        start = 1
        for i, e in enumerate(items):
            ttk.Label(frame, text=mask_key(e.get("key")), style="Card.TLabel").grid(row=start + i, column=0, sticky="w", pady=2)
            ttk.Label(frame, text=str(e.get("remark") or "无备注"), style="Card.TLabel").grid(row=start + i, column=1, sticky="w", padx=(12, 12), pady=2)
            btns = ttk.Frame(frame, style="Card.TFrame")
            btns.grid(row=start + i, column=2, sticky="w", pady=2)
            if e.get("active"):
                ttk.Label(btns, text="● 当前使用", foreground=MW_PALETTE["accent"]).pack(side="left", padx=(0, 6))
            else:
                ttk.Button(btns, text="使用", width=5, command=lambda ix=i: self._key_set_active(ix)).pack(side="left", padx=(0, 4))
            ttk.Button(btns, text="编辑", width=5, command=lambda ix=i: self._key_edit_dialog(ix)).pack(side="left", padx=(0, 4))
            ttk.Button(btns, text="删除", width=5, command=lambda ix=i: self._key_delete(ix)).pack(side="left")
        ttk.Button(frame, text="＋ 添加 API 密钥", command=lambda: self._key_edit_dialog(None)).grid(row=start + len(items), column=0, columnspan=2, sticky="w", pady=(8, 2))

    def _key_set_active(self, index):
        vid = str(self.cfg.get("vendor_preset") or "custom")
        items = self.key_by_vendor.get(vid, [])
        for i, e in enumerate(items):
            e["active"] = (i == index)
        self._refresh_key_manager()

    def _key_delete(self, index):
        vid = str(self.cfg.get("vendor_preset") or "custom"); items = self.key_by_vendor.get(vid, [])
        if not (0 <= index < len(items)): return
        e = items[index]
        if not messagebox.askyesno(APP_NAME, "确定删除 " + mask_key(e.get("key")) + "（" + str(e.get("remark") or "无备注") + "）？"):
            return
        items.pop(index)
        if items and not any(x.get("active") for x in items): items[0]["active"] = True
        if not items: self.key_by_vendor.pop(vid, None)
        self._refresh_key_manager()

    def _key_edit_dialog(self, index):
        vid = str(self.cfg.get("vendor_preset") or "custom"); items = self.key_by_vendor.get(vid, [])
        existing = items[index] if index is not None and 0 <= index < len(items) else None
        win = tk.Toplevel(self.win); win.title("编辑 API 密钥" if existing else "添加 API 密钥"); win.configure(bg=self.WIN_BG); win.transient(self.win); win.resizable(False, False)
        frm = ttk.Frame(win, style="Card.TFrame", padding=18); frm.pack(fill="both", expand=True, padx=12, pady=12)
        ttk.Label(frm, text="API Key（保存后列表中只显示掩码）", style="Card.TLabel").grid(row=0, column=0, sticky="w")
        key_var = tk.StringVar(value=str(existing.get("key") if existing else ""))
        key_entry = ttk.Entry(frm, textvariable=key_var, width=56); key_entry.grid(row=1, column=0, sticky="ew", pady=(3, 10))
        ttk.Label(frm, text="备注（例如：默认项目 / 小号 / 备用）", style="Card.TLabel").grid(row=2, column=0, sticky="w")
        remark_var = tk.StringVar(value=str(existing.get("remark") if existing else ""))
        ttk.Entry(frm, textvariable=remark_var, width=56).grid(row=3, column=0, sticky="ew", pady=(3, 12))
        def save():
            k = key_var.get().strip(); r = remark_var.get().strip()
            if not k:
                messagebox.showwarning(APP_NAME, "请填写 API Key", parent=win); return
            if existing is None:
                items.append(key_vault_entry(k, r, not any(x.get("active") for x in items)))
            else:
                existing["key"] = k; existing["remark"] = r
            self.key_by_vendor[vid] = items
            win.destroy(); self._refresh_key_manager()
        bar = ttk.Frame(frm, style="Card.TFrame"); bar.grid(row=4, column=0, sticky="e")
        ttk.Button(bar, text="取消", command=win.destroy).pack(side="right", padx=(8, 0))
        ttk.Button(bar, text="保存", style="Accent.TButton", command=save).pack(side="right")
        win.bind("<Return>", lambda ev: save()); win.update_idletasks(); win.grab_set(); key_entry.focus_set()

    def pick_file(self, key):
        var = self.vars.get(key)
        if var is None:
            return
        chosen = filedialog.askopenfilename(
            title="选一个文件当上文",
            filetypes=[("文本 / Word", "*.txt *.md *.docx"), ("所有文件", "*.*")])
        if chosen:
            var.set(chosen)

    def _build_conn_helpers(self, card, row):
        """「连接」页底部：测试连接 / 拉模型（属于连接配置，不放全局底栏）。"""
        holder = ttk.Frame(card, style="Card.TFrame")
        holder.grid(row=row * 2 + 1, column=0, columnspan=2, sticky="w", pady=(14, 4))
        ttk.Button(holder, text="测试连接 / 拉模型", command=self.test_connection).pack(side="left")

    def _build_style_helpers(self, card, row):
        """「采样」页底部：用我的文章自动选风格 / 恢复默认风格。"""
        holder = ttk.Frame(card, style="Card.TFrame")
        holder.grid(row=row * 2 + 1, column=0, columnspan=2, sticky="w", pady=(14, 4))
        ttk.Button(holder, text="用我的文章自动选风格…", command=self.auto_pick_style).pack(side="left")

    def auto_pick_style(self):
        chosen = filedialog.askopenfilename(
            title="选一篇你自己写的小说 / 片段（txt / md / docx）",
            filetypes=[("文本 / Word", "*.txt *.md *.docx"), ("所有文件", "*.*")])
        if not chosen:
            return
        try:
            text = read_context_file(chosen)
        except Exception as exc:
            messagebox.showerror(APP_NAME, "读不了这个文件：" + str(exc))
            return
        pick = style_pick(text)
        if pick is None:
            messagebox.showinfo(APP_NAME, "这段文字太短（至少 40 个字才能判断风格）。")
            return
        ok = messagebox.askyesno(
            APP_NAME,
            "推荐文风：" + pick["style_label"] + "\n\n"
            "细腻档：" + pick["label"] + "\n" + pick["reason"] + "\n字数：" + str(pick["length"]) + "\n\n"
            "将把三轴设为：\n"
            "  人称与视角 → " + PERSON_LABELS.get(pick["person_view"], pick["person_view"]) + "\n"
            "  心理描写   → " + PSYCH_LABELS.get(pick["psych"], pick["psych"]) + "\n"
            "  文风       → " + pick["style_label"] + "\n\n"
            "点「是」填入上面的值（再点底部「保存」生效）。")
        if ok:
            self.vars["style_preset"].set(pick["style_label"])
            self.vars["person_view"].set(PERSON_LABELS.get(pick["person_view"], pick["person_view"]))
            self.vars["psych"].set(PSYCH_LABELS.get(pick["psych"], pick["psych"]))
            try:
                self.status.configure(text="已填入推荐风格「" + pick["style_label"] + "」等三项，点「保存」生效。")
            except Exception:
                pass

    def _text_value(self, key):
        widget = self.widgets.get(key)
        if isinstance(widget, tk.Text):
            return widget.get("1.0", "end").strip()
        return ""

    def capture_hotkey(self, key):
        var = self.vars.get(key)
        if var is None:
            return
        var.set("请按组合键…")
        self.win.focus_force()

        def on_key(event):
            state = int(event.state)
            mods = []
            if state & 0x0004:
                mods.append("Ctrl")
            if state & 0x20000 or state & 0x0008:
                mods.append("Alt")
            if state & 0x0001:
                mods.append("Shift")
            name = event.keysym
            if name in ("Control_L", "Control_R", "Alt_L", "Alt_R", "Shift_L", "Shift_R", "Super_L", "Super_R"):
                return
            if not mods:
                var.set("要带 Ctrl / Alt / Shift")
                return
            if re.fullmatch(r"[a-z]", name):
                name = name.upper()
            elif name == "space":
                name = "Space"
            elif name == "Return":
                name = "Enter"
            elif name == "Escape":
                name = "Esc"
            var.set("+".join(mods + [name]))
            try:
                self.win.unbind("<KeyPress>")
            except Exception:
                pass

        self.win.bind("<KeyPress>", on_key)

    def pick_dir(self, key):
        var = self.vars.get(key)
        if var is None:
            return
        chosen = filedialog.askdirectory(initialdir=expand_path(var.get() or "") or None)
        if chosen:
            var.set(chosen)

    def open_config_dir(self):
        target = os.path.dirname(os.path.abspath(self.app.config_file))
        try:
            os.makedirs(target, exist_ok=True)
            os.startfile(target)
        except Exception as exc:
            messagebox.showwarning(APP_NAME, "打不开配置目录：" + str(exc))

    def parse_headers(self):
        raw = self._text_value("request_extra_headers")
        out = {}
        for line in raw.split("\n"):
            line = line.strip()
            if not line:
                continue
            if "=" in line:
                key, value = line.split("=", 1)
            elif ":" in line:
                key, value = line.split(":", 1)
            else:
                return None, "请求头要写成 键 = 值：" + line
            key = key.strip()
            value = value.strip()
            if not key:
                return None, "请求头缺少键名：" + line
            if key.lower() in _HEADER_FORBIDDEN:
                return None, "不允许自定义 " + key + "（契约 §1.1）"
            out[key] = value
        return out, ""

    def collect(self):
        cfg = dict(self.cfg)
        problems = []
        for key, kind in self.kinds.items():
            widget = self.widgets.get(key)
            var = self.vars.get(key)
            if kind == "bool":
                cfg[key] = bool(var.get())
            elif kind == "int":
                text = (var.get() or "").strip()
                if not re.fullmatch(r"-?\d+", text):
                    problems.append(key + " 需要整数")
                    continue
                cfg[key] = int(text)
            elif kind == "float":
                text = (var.get() or "").strip()
                try:
                    cfg[key] = float(text)
                except ValueError:
                    problems.append(key + " 需要数字")
            elif kind in ("headers",):
                parsed, reason = self.parse_headers()
                if parsed is None:
                    problems.append(reason)
                else:
                    cfg[key] = parsed
            elif kind == "text":
                cfg[key] = self._text_value(key)
            elif kind in ("readonly", "int_readonly", "hidden"):
                continue
            elif kind == "keymanager":
                continue
            else:
                val = (var.get() or "").strip() if var is not None else ""
                if kind == "enum":
                    val = ENUM_VALUE_BY_LABEL.get(key, {}).get(val, val)
                elif kind == "style":
                    val = STYLE_KEY_BY_LABEL.get(val, val)
                elif kind == "vendor":
                    v = self.vendor_by_label.get(val)
                    val = v["id"] if v else "custom"
                cfg[key] = val
        if "api_key_by_vendor" in self.kinds:
            cur_vid = str(cfg.get("vendor_preset") or "custom")
            vault = normalize_key_vault(self.key_by_vendor, cur_vid, "")
            self.key_by_vendor = vault
            cfg["api_key_by_vendor"] = json.dumps(vault, ensure_ascii=False)
            items = vault.get(cur_vid, [])
            picked = next((x for x in items if x.get("active")), items[0] if items else None)
            cfg["api_key"] = (picked or {}).get("key", "")
            cfg["api_key_source"] = "config" if cfg["api_key"] else cfg.get("api_key_source", "config")
        if "api_host" in self.vars or "api_path" in self.vars:
            h = (self.vars["api_host"].get() or "").strip() if "api_host" in self.vars else ""
            pp = (self.vars["api_path"].get() or "").strip() if "api_path" in self.vars else ""
            if h and not pp:
                pp = DEFAULT_API_PATH
            if h and not h.startswith(("http://", "https://")):
                problems.append("API 主机 需要 http:// 或 https:// 开头")
            if pp and not pp.startswith("/"):
                pp = "/" + pp
            cfg["api_host"] = h
            cfg["api_path"] = pp
            cfg["endpoint"] = api_compose(h, pp)
        cfg["candidate_count"] = CANDIDATE_COUNT
        cfg["sentences_min"] = 1
        if "log_redact" in cfg:
            cfg["log_redact"] = True
        for key in ("hotkey_generate", "hotkey_insert_1", "hotkey_insert_2", "hotkey_insert_3"):
            try:
                parse_hotkey(cfg.get(key))
            except ValueError as exc:
                problems.append(key + "：" + str(exc))
        return cfg, problems

    def save(self):
        cfg, problems = self.collect()
        if problems:
            messagebox.showerror(APP_NAME, "还有几处要改：\n\n" + "\n".join(problems))
            return
        errors = validate_config(cfg, self.schema)
        if errors:
            messagebox.showerror(APP_NAME, "配置校验没过：\n\n" + "\n".join(errors))
            return
        try:
            self.app.apply_config(cfg)
        except Exception as exc:
            messagebox.showerror(APP_NAME, "保存失败：" + str(exc))
            return
        self.close()

    def test_connection(self):
        cfg, problems = self.collect()
        if problems:
            messagebox.showerror(APP_NAME, "先修好配置：\n\n" + "\n".join(problems))
            return
        self.status.configure(text="正在连接 " + str(cfg.get("endpoint")) + " …")

        def run():
            try:
                models = list_models(cfg, self.app.log)
                message = "连接成功，拿到 " + str(len(models)) + " 个模型：\n" + "\n".join(models[:10])
                self.app.post(lambda: self._on_models(cfg, models, message, None))
            except MWError as exc:
                text = error_text(exc.code, **exc.fmt) + "\n" + error_next(exc.code)
                self.app.post(lambda: self._on_models(cfg, [], None, text))
            except Exception as exc:
                detail = str(exc)
                self.app.post(lambda: self._on_models(cfg, [], None, "测试失败：" + detail))

        threading.Thread(target=run, name="mw-test", daemon=True).start()

    def _on_models(self, cfg, models, message, error):
        if error:
            self.status.configure(text="测试失败：" + error.replace("\n", " "))
            messagebox.showerror(APP_NAME, error)
            return
        widget = self.widgets.get("model")
        if isinstance(widget, ttk.Combobox) and models:
            widget.configure(values=models)
        self.status.configure(text="连接正常：" + str(len(models)) + " 个模型，已填入下拉。")
        messagebox.showinfo(APP_NAME, message)

    def close(self):
        try:
            self.win.unbind("<KeyPress>")
            self.win.destroy()
        except Exception:
            pass
        self.app.settings_dialog = None


# ============================================================================
# 主程序
# ============================================================================

# ============================================================================
# 托盘图标（Win32 Shell_NotifyIcon，无第三方依赖）
# ============================================================================
class TrayIcon:
    WM_TRAY = 0x0400 + 21
    WM_SHOW_SETTINGS = 0x8000 + 55   # 再次启动 exe 时由第二个实例发给已运行实例
    ID = 1
    MENU_GENERATE, MENU_SETTINGS, MENU_REPO, MENU_QUIT = 1001, 1002, 1003, 1004

    def __init__(self, app):
        self.app = app
        self.hwnd = None
        self._thread = None
        self._wndproc = None

    def start(self):
        if not IS_WIN:
            return
        self._thread = threading.Thread(target=self._run, name="mw-tray", daemon=True)
        self._thread.start()

    def stop(self):
        try:
            if self.hwnd:
                nid = self._nid()
                ctypes.windll.shell32.Shell_NotifyIconW(2, ctypes.byref(nid))
                ctypes.windll.user32.PostMessageW(self.hwnd, 0x0010, 0, 0)
        except Exception:
            pass

    def _notify_struct(self):
        class NOTIFYICONDATAW(ctypes.Structure):
            _fields_ = [
                ("cbSize", wintypes.DWORD),
                ("hWnd", wintypes.HWND),
                ("uID", wintypes.UINT),
                ("uFlags", wintypes.UINT),
                ("uCallbackMessage", wintypes.UINT),
                ("hIcon", wintypes.HICON),
                ("szTip", wintypes.WCHAR * 128),
                ("dwState", wintypes.DWORD),
                ("dwStateMask", wintypes.DWORD),
                ("szInfo", wintypes.WCHAR * 256),
                ("uVersion", wintypes.UINT),
                ("szInfoTitle", wintypes.WCHAR * 64),
                ("dwInfoFlags", wintypes.DWORD),
            ]
        return NOTIFYICONDATAW

    def _nid(self):
        cls = self._notify_struct()
        nid = cls()
        nid.cbSize = ctypes.sizeof(cls)
        nid.hWnd = self.hwnd
        nid.uID = self.ID
        nid.uFlags = 0x1 | 0x2 | 0x4
        nid.uCallbackMessage = self.WM_TRAY
        nid.hIcon = self._icon()
        nid.szTip = "灵感续 MuseWrite v" + VERSION
        return nid

    def _icon(self):
        try:
            h = ctypes.windll.shell32.ExtractIconW(None, sys.executable, 0)
            if h:
                return h
        except Exception:
            pass
        try:
            return ctypes.windll.user32.LoadIconW(None, ctypes.c_wchar_p(32512))
        except Exception:
            return None

    def _run(self):
        try:
            self._run_inner()
        except Exception:
            import traceback as _tb
            try:
                self.app.log.error("tray", "thread crashed: " + _tb.format_exc().replace("\n", " | "))
            except Exception:
                pass

    def _run_inner(self):
        user32 = ctypes.windll.user32
        kernel32 = ctypes.windll.kernel32
        # 关键：64 位下句柄必须按指针宽度声明，否则打包后的 exe 模块基址 > 2^31 会 OverflowError 导致托盘线程直接死掉
        kernel32.GetModuleHandleW.restype = ctypes.c_void_p
        kernel32.GetModuleHandleW.argtypes = [wintypes.LPCWSTR]
        user32.CreateWindowExW.restype = ctypes.c_void_p
        user32.CreateWindowExW.argtypes = [wintypes.DWORD, wintypes.LPCWSTR, wintypes.LPCWSTR, wintypes.DWORD,
                                            ctypes.c_int, ctypes.c_int, ctypes.c_int, ctypes.c_int,
                                            wintypes.HWND, wintypes.HMENU, wintypes.HINSTANCE, wintypes.LPVOID]
        user32.RegisterClassW.restype = wintypes.ATOM
        user32.RegisterClassW.argtypes = [ctypes.c_void_p]
        user32.DefWindowProcW.restype = ctypes.c_ssize_t
        user32.DefWindowProcW.argtypes = [wintypes.HWND, wintypes.UINT, wintypes.WPARAM, wintypes.LPARAM]
        user32.DestroyWindow.argtypes = [wintypes.HWND]
        user32.PostQuitMessage.argtypes = [ctypes.c_int]
        user32.DispatchMessageW.argtypes = [ctypes.c_void_p]
        user32.GetMessageW.argtypes = [ctypes.c_void_p, wintypes.HWND, wintypes.UINT, wintypes.UINT]
        WNDPROC = ctypes.WINFUNCTYPE(ctypes.c_ssize_t, wintypes.HWND, wintypes.UINT,
                                     wintypes.WPARAM, wintypes.LPARAM)

        def on_message(hwnd, msg, wparam, lparam):
            try:
                if msg == self.WM_SHOW_SETTINGS:
                    self.app.root.after(0, self.app.open_settings)
                    return 0
                if msg == self.WM_TRAY:
                    event = int(lparam) & 0xFFFF
                    if event in (0x0204, 0x0205):
                        self._menu(hwnd)
                    elif event == 0x0203:
                        self.app.root.after(0, self.app.generate)
                    return 0
                if msg == 0x0010:
                    user32.DestroyWindow(hwnd)
                    user32.PostQuitMessage(0)
                    return 0
            except Exception:
                pass
            return user32.DefWindowProcW(hwnd, msg, wparam, lparam)

        self._wndproc = WNDPROC(on_message)
        class WNDCLASSW(ctypes.Structure):
            _fields_ = [
                ("style", wintypes.UINT), ("lpfnWndProc", ctypes.c_void_p),
                ("cbClsExtra", ctypes.c_int), ("cbWndExtra", ctypes.c_int),
                ("hInstance", wintypes.HINSTANCE), ("hIcon", wintypes.HICON),
                ("hCursor", wintypes.HANDLE), ("hbrBackground", wintypes.HBRUSH),
                ("lpszMenuName", wintypes.LPCWSTR), ("lpszClassName", wintypes.LPCWSTR),
            ]
        wc = WNDCLASSW()
        wc.lpfnWndProc = ctypes.cast(self._wndproc, ctypes.c_void_p)
        wc.hInstance = kernel32.GetModuleHandleW(None)
        wc.lpszClassName = "MuseWriteTrayWnd"
        user32.RegisterClassW(ctypes.byref(wc))
        self.hwnd = user32.CreateWindowExW(0, wc.lpszClassName, "MuseWriteTray",
                                           0, 0, 0, 0, 0, None, None, wc.hInstance, None)
        if not self.hwnd:
            try:
                self.app.log.warn("app", "tray CreateWindowExW failed err=" + str(ctypes.get_last_error()))
            except Exception:
                pass
            return
        nid = self._nid()
        ok_add = ctypes.windll.shell32.Shell_NotifyIconW(0, ctypes.byref(nid))
        try:
            self.app.log.info("app", "tray add ok=" + str(bool(ok_add)) + " hwnd=" + str(self.hwnd))
        except Exception:
            pass
        msg = wintypes.MSG()
        while user32.GetMessageW(ctypes.byref(msg), None, 0, 0) > 0:
            user32.TranslateMessage(ctypes.byref(msg))
            user32.DispatchMessageW(ctypes.byref(msg))

    def _menu(self, hwnd):
        user32 = ctypes.windll.user32
        menu = user32.CreatePopupMenu()
        on = bool(self.app.cfg.get("hotkeys_enabled", True))
        gen = str(self.app.cfg.get("hotkey_generate") or "Ctrl+Alt+Space")
        st = str(self.app.cfg.get("hotkey_settings") or "Ctrl+Alt+S")
        user32.AppendMenuW(menu, 0x0000, self.MENU_GENERATE, "生成三条候选（%s）" % (gen if on else "快捷键总开关已关闭"))
        user32.AppendMenuW(menu, 0x0000, self.MENU_SETTINGS, "设置（%s）" % (st if on else "打开设置里开启快捷键"))
        user32.AppendMenuW(menu, 0x0800, 0, None)
        user32.AppendMenuW(menu, 0x0000, self.MENU_REPO, "打开项目主页 / 更新日志")
        user32.AppendMenuW(menu, 0x0800, 0, None)
        user32.AppendMenuW(menu, 0x0000, self.MENU_QUIT, "退出")
        pt = wintypes.POINT()
        user32.GetCursorPos(ctypes.byref(pt))
        user32.SetForegroundWindow(hwnd)
        cmd = user32.TrackPopupMenu(menu, 0x0100, pt.x, pt.y, 0, hwnd, None)
        user32.PostMessageW(hwnd, 0, 0, 0)
        user32.DestroyMenu(menu)
        if cmd == self.MENU_GENERATE:
            self.app.root.after(0, self.app.generate)
        elif cmd == self.MENU_SETTINGS:
            self.app.root.after(0, self.app.open_settings)
        elif cmd == self.MENU_REPO:
            try:
                webbrowser.open(REPO_URL)
            except Exception:
                pass
        elif cmd == self.MENU_QUIT:
            self.app.root.after(0, self.app.quit)


class FloatBall:
    """屏幕常驻的圆形悬浮球（与手机端「续」球对齐）：
    左键单击=生成三条候选；按住拖动=移动位置；右键=菜单（生成/设置/隐藏/退出）。"""

    SIZE = 58
    COLOR = "#2F6F5B"

    def __init__(self, app):
        self.app = app
        self._drag = None
        self._moved = False
        self.win = tk.Toplevel(app.root)
        apply_window_icon(self.win)
        self.win.overrideredirect(True)
        self.win.configure(bg=self.COLOR)
        try:
            self.win.attributes("-topmost", True)
        except Exception:
            pass
        self.canvas = tk.Canvas(self.win, width=self.SIZE, height=self.SIZE, highlightthickness=0,
                                bg=self.COLOR, cursor="hand2")
        self.canvas.pack()
        self.canvas.create_oval(1, 1, self.SIZE - 1, self.SIZE - 1, fill=self.COLOR, outline="#24594A")
        self.canvas.create_text(self.SIZE // 2, self.SIZE // 2 - 1, text="续", fill="#ffffff",
                                font=("Microsoft YaHei UI", 15, "bold"))
        x, y = self._load_pos()
        self.win.geometry("%dx%d+%d+%d" % (self.SIZE, self.SIZE, x, y))
        self.canvas.bind("<ButtonPress-1>", self._press)
        self.canvas.bind("<B1-Motion>", self._motion)
        self.canvas.bind("<ButtonRelease-1>", self._release)
        self.canvas.bind("<Button-3>", self._menu)
        self.win.withdraw()
        self._shape()

    def _pos_file(self):
        return os.path.join(local_appdata(), APP_ID, "ball.json")

    def _load_pos(self):
        try:
            with open(self._pos_file(), "r", encoding="utf-8") as f:
                d = json.load(f)
            x, y = int(d.get("x")), int(d.get("y"))
            sw, sh = self.app.root.winfo_screenwidth(), self.app.root.winfo_screenheight()
            if 0 <= x <= sw - self.SIZE and 0 <= y <= sh - self.SIZE:
                return x, y
        except Exception:
            pass
        return self.app.root.winfo_screenwidth() - self.SIZE - 36, self.app.root.winfo_screenheight() // 2 - self.SIZE // 2

    def _save_pos(self, x, y):
        try:
            os.makedirs(os.path.dirname(self._pos_file()), exist_ok=True)
            with open(self._pos_file(), "w", encoding="utf-8") as f:
                json.dump({"x": int(x), "y": int(y)}, f)
        except Exception:
            pass

    def _shape(self):
        try:
            self.win.update_idletasks()
            hwnd = int(self.win.winfo_id())
            root = int(ctypes.windll.user32.GetAncestor(hwnd, 2) or hwnd)   # GA_ROOT
            rgn = ctypes.windll.gdi32.CreateEllipticRgn(0, 0, self.SIZE + 1, self.SIZE + 1)
            ctypes.windll.user32.SetWindowRgn(root, rgn, True)
            win_set_overlay_styles(root)
        except Exception:
            pass

    def show(self):
        self.win.deiconify()
        self.win.lift()
        try:
            self.win.attributes("-topmost", True)
        except Exception:
            pass
        self._shape()

    def hide(self):
        self.win.withdraw()

    def _press(self, e):
        self._drag = (e.x_root, e.y_root, self.win.winfo_x(), self.win.winfo_y())
        self._moved = False

    def _motion(self, e):
        if not self._drag:
            return
        sx, sy, wx, wy = self._drag
        dx, dy = e.x_root - sx, e.y_root - sy
        if abs(dx) + abs(dy) > 4:
            self._moved = True
        if self._moved:
            self.win.geometry("+%d+%d" % (wx + dx, wy + dy))

    def _release(self, e):
        d, moved = self._drag, self._moved
        self._drag = None
        if moved:
            self._save_pos(self.win.winfo_x(), self.win.winfo_y())
            return
        self.app.generate()

    def _menu(self, e):
        m = tk.Menu(self.app.root, tearoff=0)
        m.add_command(label="生成三条候选", command=lambda: self.app.root.after(0, self.app.generate))
        m.add_command(label="打开设置", command=lambda: self.app.root.after(0, self.app.open_settings))
        m.add_separator()
        m.add_command(label="隐藏悬浮球（设置里可再打开）", command=self._hide_from_menu)
        m.add_command(label="退出", command=lambda: self.app.root.after(0, self.app.quit))
        try:
            m.tk_popup(e.x_root, e.y_root)
        finally:
            m.grab_release()

    def _hide_from_menu(self):
        self.hide()
        cfg = dict(self.app.cfg)
        cfg["ball_enabled"] = False
        try:
            self.app.apply_config(cfg)
        except Exception:
            pass


class MuseWriteApp:
    def __init__(self, cfg, config_file):
        self.cfg = cfg
        self.config_file = config_file
        load_catalog(find_resource("errors.json") or "")
        self.pack = load_pack()
        self.log = Logger(cfg)
        self.root = tk.Tk()
        self.root.withdraw()
        self.root.title(APP_NAME)
        apply_window_icon(self.root)
        apply_mw_theme(self.root)
        try:
            self.root.option_add("*Font", ("Microsoft YaHei UI", 10))
        except Exception:
            pass
        self.root.report_callback_exception = self._tk_exception
        self.queue = queue.Queue()
        self.overlay = Overlay(self)
        self.settings_dialog = None
        self.hotkeys = HotkeyManager(self.log)
        self.worker = None
        self.cancel_event = threading.Event()
        self.target_hwnd = 0
        self.context = ""
        self.result = None
        self.root.after(40, self._pump)
        self.last_editor_hwnd = 0
        self.last_source_label = ""
        try:
            self.root.after(260, self._track_foreground)
        except Exception:
            pass
        errors = self.register_hotkeys()
        if errors:
            self.root.after(900, lambda: self._warn_hotkeys(errors))

    # ---- 基础设施 ----
    def _track_foreground(self):
        """持续记住最后一个不是本程序/任务栏的前台窗口，供取材时定位真正的编辑窗口。"""
        try:
            h = get_foreground_window()
            if h and window_pid(h) != os.getpid():
                cls = window_class_name(h)
                if cls and cls not in IGNORED_FOREGROUND_CLASSES:
                    self.last_editor_hwnd = h
        except Exception:
            pass
        try:
            self.root.after(220, self._track_foreground)
        except Exception:
            pass

    def post(self, callback):
        self.queue.put(callback)

    def _tk_exception(self, exc_type, exc_value, exc_tb):
        self.log.exception("ui", "Tk 回调异常 " + str(exc_value))

    def _pump(self):
        while True:
            try:
                callback = self.queue.get_nowait()
            except queue.Empty:
                break
            try:
                callback()
            except Exception as exc:
                self.log.exception("ui", "任务异常 " + str(exc))
        self.root.after(40, self._pump)

    def _warn_hotkeys(self, errors):
        labels = []
        for hotkey_id, label, code in errors:
            labels.append(str(label) + "（错误码 " + str(code) + "）")
        text = error_text("MW-E170") + "\n" + "、".join(labels) + "\n" + error_next("MW-E170")
        messagebox.showwarning(APP_NAME, text)

    def register_hotkeys(self):
        if not bool(self.cfg.get("hotkeys_enabled", True)):
            try:
                self.hotkeys.stop()
            except Exception:
                pass
            self.log.info("hotkey", "总开关关闭，未注册任何热键")
            return []
        bindings = {}

        def add(hotkey_id, spec, callback):
            try:
                mods, vk = parse_hotkey(spec)
            except ValueError as exc:
                self.log.warn("hotkey", "解析失败 " + str(spec) + "：" + str(exc))
                return
            bindings[hotkey_id] = (mods, vk, callback)

        add(1, self.cfg.get("hotkey_generate"), lambda: self.post(self.generate))
        add(2, self.cfg.get("hotkey_insert_1"), lambda: self.post(lambda: self.insert(0)))
        add(3, self.cfg.get("hotkey_insert_2"), lambda: self.post(lambda: self.insert(1)))
        add(4, self.cfg.get("hotkey_insert_3"), lambda: self.post(lambda: self.insert(2)))
        # 内部固定导航键：不占配置字段，保证不抢焦点时也能纯键盘操作
        add(101, "Ctrl+Alt+Up", lambda: self.post(lambda: self.overlay.move(-1)))
        add(102, "Ctrl+Alt+Down", lambda: self.post(lambda: self.overlay.move(1)))
        add(103, "Ctrl+Alt+Enter", lambda: self.post(lambda: self.insert(self.overlay.index)))
        add(104, str(self.cfg.get("hotkey_hide") or "Ctrl+Alt+X"), lambda: self.post(self.overlay.hide))
        add(105, str(self.cfg.get("hotkey_settings") or "Ctrl+Alt+S"), lambda: self.post(self.open_settings))
        errors = self.hotkeys.start(bindings)
        for hotkey_id, label, code in errors:
            self.log.warn("hotkey", "注册失败 " + str(label) + " code=" + str(code))
        self.log.info("hotkey", "registered=" + str(len(bindings) - len(errors)) + "/" + str(len(bindings)))
        return errors

    # ---- 配置 ----
    def apply_config(self, cfg):
        problems = validate_config(cfg)
        if problems:
            raise ValueError("；".join(problems))
        saved = save_config(self.config_file, cfg)
        self.cfg = dict(cfg)
        self.log = Logger(self.cfg)
        self.log.info("config", "saved " + saved)
        self.register_hotkeys()
        try:
            b = getattr(self, "ball", None)
            if b is not None:
                if bool(self.cfg.get("ball_enabled", True)):
                    b.show()
                else:
                    b.hide()
        except Exception:
            pass

    # ---- 生成 ----
    def _pick_editor_hwnd(self):
        """挑出真正要取材的编辑窗口：优先用后台持续记下的「最后一个非本程序的前台窗口」。"""
        last = int(getattr(self, "last_editor_hwnd", 0) or 0)
        if last and window_alive(last):
            return last
        fg = get_foreground_window()
        if fg and window_pid(fg) != os.getpid() and window_class_name(fg) not in IGNORED_FOREGROUND_CLASSES:
            return fg
        return 0

    def gather_context(self):
        """按「从哪儿取上文」取材：输入框（选区或整段文字）/ 剪贴板 / 文件。
        自动 = 选中文字 → 当前输入框整段 → 指定文件；剪贴板只在明确选择「只要剪贴板」时使用（避免拿到过期剪贴板）。"""
        src = str(self.cfg.get("context_source") or "auto")
        if src not in ("auto", "accessibility", "clipboard", "file"):
            # screen / vision 是 Android 专用来源；PC 上回退到自动链（输入框 → 文件）
            src = "auto"
        log = getattr(self, "log", None)
        self.last_source_label = "未知"
        if src == "file":
            try:
                text = read_context_file(self.cfg.get("context_file"))
                self.last_source_label = "指定文件"
                if log:
                    log.info("capture", "source=file chars=%d %s" % (len(text), log.context_brief(text)))
                return text, get_foreground_window()
            except Exception as exc:
                if log:
                    log.warn("capture", "source=file failed: " + str(exc))
                return "", get_foreground_window()
        if src == "clipboard":
            text = clipboard_get_text() or ""
            self.last_source_label = "剪贴板"
            if log:
                log.info("capture", "source=clipboard chars=%d %s" % (len(text), log.context_brief(text)))
            return text, get_foreground_window()
        hwnd = self._pick_editor_hwnd()
        text = ""
        if hwnd:
            # 1) 先看有没有选中文字
            text = copy_text_from_window(hwnd, select_all=False, log=log)
            if len((text or "").strip()) >= 2:
                self.last_source_label = "输入框"
            else:
                # 2) 没选中（或只选了一个字）→ 取当前输入框整段文字
                full = copy_text_from_window(hwnd, select_all=True, log=log)
                if len((full or "").strip()) >= 2:
                    text = full
                    self.last_source_label = "输入框"
        if len((text or "").strip()) < 2:
            # 3) 输入框拿不到 → 用指定文件兜底（仅自动模式）
            if src == "auto":
                try:
                    ftext = read_context_file(self.cfg.get("context_file"))
                    if len((ftext or "").strip()) >= 2:
                        self.last_source_label = "指定文件"
                        if log:
                            log.info("capture", "source=file(fallback) chars=%d" % len(ftext))
                        return ftext, hwnd or get_foreground_window()
                except Exception:
                    pass
            self.last_source_label = "未取到"
        if log:
            log.info("capture", "gather done source=%s chars=%d" % (self.last_source_label, len(text or "")))
        return text, hwnd or get_foreground_window()

    def generate(self, custom_prompt=""):
        if self.worker is not None and self.worker.is_alive():
            self.overlay.show_note("正在续写，等这一批出来再点。")
            return
        text, hwnd = self.gather_context()
        self.target_hwnd = hwnd or get_foreground_window()
        limit = int(self.cfg.get("context_chars", 1200) or 1200)
        context = trim_context(text, limit)
        if not (context or "").strip():
            # 真的没取到任何文字：把本轮取材来源说清楚，别再让用户以为是「光标前没字」这么含糊
            src_label = getattr(self, "last_source_label", "未取到")
            msg = "没有取到上文（来源：" + str(src_label) + "）。"
            if src_label in ("输入框", "未取到", "未知"):
                msg += "请先在输入框里写上正文，光标停在里面，再点「续」球；如果刚点过别处，点回输入框再试。"
            elif src_label == "剪贴板":
                msg += "当前设置为只用剪贴板：先复制一段文字再生成。"
            elif src_label == "指定文件":
                msg += "当前设置为只用文件：检查「上文文件」路径是否存在、文件是否为空。"
            self.overlay.show_error(msg, "也可以在设置 →「从哪儿取上文」里换一种来源。")
            self.log.warn("gen", "context_empty source=" + str(src_label) + " chars=0")
            return
        self.context = context
        self.cancel_event.clear()
        req_id = uuid.uuid4().hex[:8]
        style = str(self.cfg.get("style_preset") or "default")
        self.log.info("gen", "req_id=%s start style=%s" % (req_id, style))
        self.overlay.show_busy()
        ctx = {"context": context, "style": style, "custom_prompt": custom_prompt or "",
               "author_hints": preference_hints(self.cfg)}

        def call_model(args):
            return chat_completion(self.cfg, args["messages"], args["temperature"],
                                   self.log, req_id, self.cancel_event)

        def run():
            try:
                res = generate_with_fallback(self.pack, self.cfg, ctx, call_model,
                                             log=self.log, req_id=req_id, cancel=self.cancel_event)
            except Exception as exc:
                self.log.exception("gen", "生成线程异常")
                code = "MW-E999"
                res = {"ok": False, "code": code, "message_zh": error_text(code, detail=str(exc)),
                       "next_zh": error_next(code), "req_id": req_id}
            self.post(lambda: self.on_result(res))

        self.worker = threading.Thread(target=run, name="mw-gen", daemon=True)
        self.worker.start()

    def regenerate(self):
        self.generate()

    def on_result(self, res):
        try:
            res["source_label"] = getattr(self, "last_source_label", "")
        except Exception:
            pass
        self.result = res
        if not res.get("ok"):
            partial = res.get("partial") or []
            if partial:
                self.overlay.show_result({"ok": True, "candidates": partial,
                                          "degraded": True, "degrade_level": res.get("degrade_level") or 2,
                                          "elapsed_ms": res.get("elapsed_ms") or 0,
                                          "style": self.cfg.get("style_preset")})
                self.overlay.status_label.configure(
                    text=str(res.get("message_zh")) + "（先给你已有的 " + str(len(partial)) + " 条）")
                self.overlay.set_hint(str(res.get("next_zh") or ""))
                return
            self.overlay.show_error(res.get("message_zh") or error_text("MW-E999"),
                                    res.get("next_zh") or "")
            return
        self.overlay.show_result(res)

    # ---- 回填 ----
    def insert(self, index):
        if not self.result or not self.result.get("ok"):
            self.overlay.show_note("还没有候选。先按 " + str(self.cfg.get("hotkey_generate")) + " 生成三条。")
            return
        candidates = self.result.get("candidates") or []
        if index < 0 or index >= len(candidates):
            return
        text = candidates[index]["text"]
        code = self.insert_text(text)
        if code is None:
            self.overlay.hide()
        else:
            self.overlay.show_error(error_text(code), error_next(code), keep=True)

    def insert_text(self, text):
        cfg = self.cfg
        mode = str(cfg.get("insert_mode") or "clipboard_paste")
        if mode == "clipboard_only":
            if clipboard_set_text(text):
                self.overlay.show_note("已复制到剪贴板，手动 Ctrl+V 一下。")
                return None
            return "MW-E130"
        hwnd = self.target_hwnd
        if not window_alive(hwnd):
            hwnd = get_foreground_window()
            if not window_alive(hwnd):
                clipboard_set_text(text)
                return "MW-E132"
        backup = ""
        if cfg.get("insert_clipboard_restore", True):
            backup = clipboard_get_text()
        if cfg.get("insert_restore_focus", True):
            activate_window(hwnd)
            time.sleep(0.08)
        if not clipboard_set_text(text):
            self.log.error("insert", "clipboard_access_denied hwnd=" + hex(hwnd))
            return "MW-E130"
        delay = max(0, int(cfg.get("insert_paste_delay_ms", 60) or 0))
        if delay:
            time.sleep(delay / 1000.0)
        if not send_ctrl(VK_V):
            self.log.error("insert", "sendinput_failed hwnd=" + hex(hwnd))
            return "MW-E131"
        if backup and cfg.get("insert_clipboard_restore", True):
            threading.Timer(0.7, lambda v=backup: clipboard_set_text(v)).start()
        self.log.info("insert", "hwnd=%s len=%d mode=%s" % (hex(hwnd), len(text), mode))
        return None

    # ---- 设置 ----
    def open_settings(self):
        dlg = getattr(self, "settings_dialog", None)
        if dlg is not None:
            try:
                dlg.win.deiconify()
                dlg.win.lift()
                dlg.win.focus_force()
                return
            except Exception:
                self.settings_dialog = None
            try:
                self.settings_dialog.win.deiconify()
                self.settings_dialog.win.lift()
                return
            except Exception:
                self.settings_dialog = None
        self.settings_dialog = SettingsDialog(self)

    # ---- 在线更新（只提示，不自动装） ----
    def check_update_async(self):
        threading.Thread(target=self._check_update_worker, daemon=True).start()

    def _check_update_worker(self):
        try:
            req = urllib.request.Request(
                "https://api.github.com/repos/fyhbauyg/muse-write/releases/latest",
                headers={"Accept": "application/vnd.github+json", "User-Agent": "MuseWrite"},
            )
            with urllib.request.urlopen(req, timeout=8) as r:
                data = json.loads(r.read().decode("utf-8", "ignore"))
            tag = str(data.get("tag_name", "")).strip().lstrip("vV")
            page = str(data.get("html_url", ""))
            notes = str(data.get("body") or "")[:400]
            asset_url = ""
            try:
                cands = []
                for a in (data.get("assets") or []):
                    name = str(a.get("name") or "")
                    url = str(a.get("browser_download_url") or "")
                    if not url:
                        continue
                    if name.lower().endswith("-pc.exe"):
                        cands.insert(0, url)
                    elif name.lower().endswith("-setup.exe"):
                        cands.append(url)
                asset_url = cands[0] if cands else ""
            except Exception:
                asset_url = ""
            if not tag:
                return
            if self._newer(tag, VERSION):
                self.root.after(0, lambda: self._show_update(tag, page, notes, asset_url))
        except Exception:
            pass

    @staticmethod
    def _newer(latest, current):
        a = [int(x) if x.isdigit() else 0 for x in latest.split(".")]
        b = [int(x) if x.isdigit() else 0 for x in current.split(".")]
        for i in range(max(len(a), len(b))):
            x = a[i] if i < len(a) else 0
            y = b[i] if i < len(b) else 0
            if x != y:
                return x > y
        return False

    def _show_update(self, tag, page, notes, asset_url=""):
        """有新版：点「立即更新」自动下载并替换自身；「打开下载页」只是手动兜底。"""
        try:
            win = tk.Toplevel(self.root)
            apply_window_icon(win)
            win.title("有新版本 v" + tag)
            win.configure(bg="#f3f4f6")
            win.geometry("470x320")
            win.attributes("-topmost", True)
            ttk.Label(win, text="有新版本 v" + tag, font=("Microsoft YaHei UI", 12, "bold")).pack(
                anchor="w", padx=14, pady=(14, 4))
            ttk.Label(win, text="当前版本 v" + VERSION + "　→　最新 v" + tag,
                      foreground="#374151").pack(anchor="w", padx=14)
            txt = tk.Text(win, height=7, wrap="word", relief="flat")
            txt.pack(fill="both", expand=True, padx=14, pady=8)
            txt.insert("1.0", (notes or "").strip() or "（这次没有写更新说明）")
            txt.configure(state="disabled")
            tip = ttk.Label(win, text="点「立即更新」会自动下载新版本并替换当前程序，完成后自动重启；不想现在更新就点「以后再说」。",
                            foreground="#6b7280", wraplength=430, justify="left")
            tip.pack(anchor="w", padx=14)
            row = ttk.Frame(win)
            row.pack(fill="x", padx=14, pady=12)
            def do_update():
                win.destroy()
                self._start_self_update(asset_url, page, tag)
            ttk.Button(row, text="立即更新", command=do_update).pack(side="right")
            ttk.Button(row, text="以后再说", command=win.destroy).pack(side="right", padx=(0, 8))
            ttk.Button(row, text="打开下载页",
                       command=lambda: (webbrowser.open(page) if page else None, win.destroy())
                       ).pack(side="left")
        except Exception:
            pass

    # ---- 自动更新：下载 → 替换自身 → 重启 ----
    def _start_self_update(self, asset_url, page, tag):
        if not asset_url:
            if page:
                webbrowser.open(page)
            return
        win = tk.Toplevel(self.root)
        apply_window_icon(win)
        win.title("正在更新到 v" + tag)
        win.configure(bg="#f3f4f6")
        win.geometry("420x150")
        win.attributes("-topmost", True)
        ttk.Label(win, text="正在下载 v" + tag + " …", font=("Microsoft YaHei UI", 10)).pack(
            anchor="w", padx=14, pady=(16, 6))
        bar = ttk.Progressbar(win, maximum=100, length=380)
        bar.pack(padx=14, pady=4)
        note = ttk.Label(win, text="下载完成后会自动替换并重启，配置不会丢。", foreground="#6b7280")
        note.pack(anchor="w", padx=14, pady=(6, 0))

        def worker():
            try:
                target = os.path.join(tempfile.gettempdir(), "MuseWrite-update-" + str(tag) + ".exe")
                req = urllib.request.Request(asset_url, headers={"User-Agent": "MuseWrite"})
                with urllib.request.urlopen(req, timeout=30) as r, open(target, "wb") as f:
                    total = int(r.headers.get("Content-Length") or 0)
                    done = 0
                    while True:
                        chunk = r.read(64 * 1024)
                        if not chunk:
                            break
                        f.write(chunk)
                        done += len(chunk)
                        if total:
                            pct = min(100, int(done * 100 / total))
                            self.root.after(0, lambda p=pct: bar.configure(value=p))
                if os.path.getsize(target) < 1_000_000:
                    raise RuntimeError("下载的文件太小")
                self.log.info("update", "downloaded " + str(os.path.getsize(target)) + " bytes -> " + target)
                self.root.after(0, lambda: self._apply_update(target))
            except Exception as exc:
                self.log.error("update", "下载失败 " + str(exc))
                self.root.after(0, lambda: note.configure(text="下载失败：" + str(exc), foreground="#b91c1c"))

        threading.Thread(target=worker, daemon=True).start()

    def _apply_update(self, new_path):
        try:
            cur = os.path.abspath(sys.executable if getattr(sys, "frozen", False) else sys.argv[0])
            backup = cur + ".old"
            try:
                if os.path.exists(backup):
                    os.remove(backup)
            except Exception:
                pass
            os.rename(cur, backup)          # 运行中的 exe 允许改名
            try:
                shutil.copyfile(new_path, cur)
            except Exception:
                if not os.path.exists(cur) and os.path.exists(backup):
                    os.rename(backup, cur)
                raise
            self.log.info("update", "replaced " + cur + " (backup " + backup + ")")
            subprocess.Popen([cur], close_fds=True)
            self.quit()
        except Exception as exc:
            self.log.error("update", "替换失败 " + str(exc))
            try:
                messagebox.showerror("更新失败", "替换程序失败：%s\n\n可以手动下载：%s" % (exc, REPO_URL + "/releases/latest"))
            except Exception:
                pass

    # ---- 生命周期 ----
    def quit(self):
        try:
            if getattr(self, "tray", None):
                self.tray.stop()
        except Exception:
            pass
        try:
            self.hotkeys.stop()
            self.cancel_event.set()
            self.root.destroy()
        except Exception:
            pass

    def run(self):
        self.check_update_async()
        # 程序是热键驱动的悬浮面板，默认没有主窗口；不亮一下会被当成"没启动"
        try:
            if self.cfg.get("overlay_on_start", True):
                self.root.after(250, lambda: self.overlay.show_startup_hint())
        except Exception:
            pass
        try:
            self.ball = FloatBall(self)
            if bool(self.cfg.get("ball_enabled", True)):
                self.root.after(200, self.ball.show)
        except Exception as exc:
            self.log.warn("app", "ball failed: " + str(exc))
        try:
            self.tray = TrayIcon(self)
            self.tray.start()
            self.log.info("app", "tray started")
        except Exception as exc:
            self.log.warn("app", "tray failed: " + str(exc))
        self.root.mainloop()


def acquire_single_instance():
    if not IS_WIN:
        return None
    try:
        kernel32.SetLastError(0)
        handle = kernel32.CreateMutexW(None, True, "Local\\MuseWrite.PC.Instance")
        if not handle:
            return None
        if ctypes.get_last_error() == 183:  # ERROR_ALREADY_EXISTS
            return None
        return handle
    except Exception:
        return None


def smoke_test(timeout_s=1.8):
    """GUI 冒烟：建窗口 → 注册热键 → 画三张卡片 → 开设置面板 → 自动退出。

    只用于本机验证「能跑能装」：不联网、不取选区、不写剪贴板。
    """
    cfg, path_value = load_config("")
    app = MuseWriteApp(cfg, path_value)
    report = {"config": path_value}

    def step():
        overlay = app.overlay
        report["hotkey_errors"] = len(app.hotkeys.errors)
        report["overlay_hwnd_created"] = bool(overlay.hwnd)
        overlay.show_result({
            "ok": True,
            "candidates": [
                {"id": 0, "text": "他把窗推开一条缝，雨声立刻涌进来。", "source": "model"},
                {"id": 1, "text": "桌上的茶已经凉透，他端起来又放下。", "source": "model"},
                {"id": 2, "text": "门外传来两下敲门声，随后停住了。", "source": "model"},
            ],
            "degraded": False, "degrade_level": 0, "elapsed_ms": 18, "style": "default",
        })
        try:
            overlay.win.update_idletasks()
        except Exception:
            pass
        report["overlay_kind"] = overlay.kind
        report["overlay_geometry"] = overlay.win.winfo_geometry()
        report["overlay_cards"] = len(overlay.cards)
        report["overlay_first_text_ok"] = "雨声" in str(overlay.cards[0]["text"].cget("text"))
        if IS_WIN and overlay.hwnd:
            root_hwnd = int(user32.GetAncestor(overlay.hwnd, GA_ROOT) or overlay.hwnd)
            style = int(user32.GetWindowLongW(root_hwnd, GWL_EXSTYLE) or 0)
            report["ws_ex_noactivate"] = bool(style & WS_EX_NOACTIVATE)
            report["ws_ex_toolwindow"] = bool(style & WS_EX_TOOLWINDOW)
            report["window_alive"] = bool(window_alive(root_hwnd))
        app.open_settings()
        report["settings_open"] = app.settings_dialog is not None
        if app.settings_dialog is not None:
            report["settings_tabs"] = len(getattr(app.settings_dialog, "pages", []))
            report["settings_notebook"] = 1 if report.get("settings_tabs") else 0
            app.settings_dialog.close()

    app.root.after(250, step)
    app.root.after(int(timeout_s * 1000), app.quit)
    app.run()

    ok = bool(
        report.get("hotkey_errors") == 0
        and report.get("overlay_hwnd_created")
        and report.get("overlay_kind") == "result"
        and report.get("overlay_cards") == CANDIDATE_COUNT
        and report.get("overlay_first_text_ok")
        and report.get("settings_open")
        and report.get("settings_tabs") == len(FIELD_TABS)
        and (not IS_WIN or (report.get("ws_ex_noactivate") and report.get("ws_ex_toolwindow")
                            and report.get("window_alive")))
    )
    report["smoke"] = "OK" if ok else "FAIL"
    try:
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    except Exception:
        pass
    print(json.dumps(report, ensure_ascii=False, indent=2))
    print("SMOKE " + report["smoke"])
    return 0 if ok else 1


def main(argv=None):
    parser = argparse.ArgumentParser(description="灵感续（MuseWrite）PC 端")
    parser.add_argument("--selftest", action="store_true", help="无网自检，不弹窗不联网")
    parser.add_argument("--smoke", action="store_true", help="GUI 冒烟：建窗口/注册热键/画三卡片/开设置，2 秒后自动退出")
    parser.add_argument("--verbose", action="store_true", help="自检时打印每项细节")
    parser.add_argument("--settings", action="store_true", help="启动后直接打开设置")
    parser.add_argument("--generate", action="store_true", help="启动后立刻续写一次")
    parser.add_argument("--config", default="", help="指定配置文件路径")
    parser.add_argument("--version", action="store_true")
    args = parser.parse_args(argv)

    if args.version:
        print(APP_NAME + " " + VERSION + "（契约 v" + str(CONTRACT_VERSION) + "）")
        return 0
    if args.selftest:
        return selftest(verbose=args.verbose)
    if args.smoke:
        if not IS_WIN:
            print("--smoke 需要 Windows 桌面环境。")
            return 2
        return smoke_test()
    if not IS_WIN:
        print("PC 端依赖 Win32 API，只能在 Windows 上运行。")
        return 2
    handle = acquire_single_instance()
    if handle is None:
        # 已有实例：把「打开设置」消息发给它的托盘窗口（相当于用户再次点快捷方式）
        try:
            u = ctypes.windll.user32
            u.FindWindowW.restype = ctypes.c_void_p
            u.FindWindowW.argtypes = [wintypes.LPCWSTR, wintypes.LPCWSTR]
            u.PostMessageW.argtypes = [wintypes.HWND, wintypes.UINT, wintypes.WPARAM, wintypes.LPARAM]
            hwnd = u.FindWindowW("MuseWriteTrayWnd", "MuseWriteTray")
            if hwnd:
                u.PostMessageW(hwnd, 0x8000 + 55, 0, 0)
                return 0
        except Exception:
            pass
        msg = ("\u7075\u611f\u7eed\u5df2\u7ecf\u5728\u8fd0\u884c\u4e86\uff08\u540c\u4e00\u4e2a\u7528\u6237\u53ea\u5141\u8bb8\u4e00\u4e2a\u5b9e\u4f8b\uff09\u3002\n\n"
               "\u5b83\u6ca1\u6709\u4e3b\u7a97\u53e3\uff0c\u662f\u70ed\u952e\u9a71\u52a8\u7684\u60ac\u6d6e\u9762\u677f\uff1a\n"
               "\u3000Ctrl+Alt+Space\u3000\u751f\u6210\u4e09\u6761\u5019\u9009\n"
               "\u3000Ctrl+Alt+S\u3000\u3000\u6253\u5f00\u8bbe\u7f6e\n"
               "\u3000Ctrl+Alt+X\u3000\u3000\u6536\u8d77\u9762\u677f")
        print(msg)
        try:
            ctypes.windll.user32.MessageBoxW(None, msg, "\u7075\u611f\u7eed", 0x40)
        except Exception:
            pass
        return 3
    cfg, path = load_config(args.config)
    app = MuseWriteApp(cfg, path)
    app.log.info("app", "start version=" + VERSION + " config=" + path)
    if args.settings:
        app.root.after(120, app.open_settings)
    if args.generate:
        app.root.after(400, app.generate)
    app.run()
    return 0


# ============================================================================
# 自检（--selftest：完全不联网、不弹窗）
# ============================================================================

def selftest(verbose=False):
    import hashlib
    import shutil
    import tempfile

    checks = []

    def check(name, ok, detail=""):
        checks.append((str(name), bool(ok), str(detail)))

    def skip(name, detail=""):
        """环境受限（例如剪贴板被别的程序占着）时记为 SKIP，不算失败。"""
        checks.append((str(name), None, "SKIP: " + str(detail)))

    def clean(text, **over):
        cfg = dict(DEFAULT_CONFIG)
        cfg.update(over)
        return clean_candidate(text, cfg)

    # ---------- 1. 配置骨架 ----------
    schema = load_schema()
    check("config.schema.json 可加载", schema is not None, find_resource("config.schema.json") or "未找到")
    required = set((schema or {}).get("required") or [])
    check("配置字段数与契约一致（69）", len(DEFAULT_CONFIG) == 69, "实际 " + str(len(DEFAULT_CONFIG)))
    check("默认字段集合与 schema required 一致", set(DEFAULT_CONFIG) == required,
          "多出 " + str(sorted(set(DEFAULT_CONFIG) - required)) + " 缺少 " + str(sorted(required - set(DEFAULT_CONFIG))))
    props = (schema or {}).get("properties") or {}
    mismatch = []
    for key, value in DEFAULT_CONFIG.items():
        spec = props.get(key) or {}
        if "default" in spec and spec["default"] != value:
            mismatch.append(key + " schema=" + str(spec["default"]) + " 代码=" + str(value))
    check("默认值与 schema default 完全一致", not mismatch, "; ".join(mismatch))
    check("默认配置通过校验", validate_config(DEFAULT_CONFIG, schema) == [], str(validate_config(DEFAULT_CONFIG, schema)))

    bad = dict(DEFAULT_CONFIG)
    bad["temperature"] = 5
    check("温度越界被拦下", any("temperature" in x for x in validate_config(bad, schema)))
    bad2 = dict(DEFAULT_CONFIG)
    bad2["endpoint"] = 123
    check("endpoint 类型错误被拦下", any("endpoint" in x for x in validate_config(bad2, schema)))
    bad3 = dict(DEFAULT_CONFIG)
    bad3["request_extra_headers"] = {"Authorization": "x"}
    check("禁止 Authorization 自定义头", any("Authorization" in x for x in validate_config(bad3, schema)))
    bad4 = dict(DEFAULT_CONFIG)
    bad4["min_chars"] = 300
    check("min_chars >= max_chars 被拦下", any("min_chars" in x for x in validate_config(bad4, schema)))
    dropped = []
    cfg2, gone = sanitize_config({"schema_version": 1, "unknown_key": 1, "candidate_count": 7},
                                 warn=lambda m: dropped.append(m))
    check("未知字段被丢弃并 WARN", gone == ["unknown_key"] and dropped and "unknown_key" in dropped[0], str(dropped))
    check("candidate_count 强制为 3", cfg2["candidate_count"] == 3, str(cfg2["candidate_count"]))

    tmpdir = tempfile.mkdtemp(prefix="mw-selftest-")
    try:
        target = os.path.join(tmpdir, "config.json")
        save_config(target, DEFAULT_CONFIG)
        with open(target, "rb") as fh:
            raw_bytes = fh.read()
        check("配置写成 UTF-8 无 BOM", not raw_bytes.startswith(b"\xef\xbb\xbf"), raw_bytes[:3].hex())
        loaded, used = load_config(target)
        check("配置写盘再读回一致", loaded == DEFAULT_CONFIG, used)
        check("配置路径在 %LOCALAPPDATA%\\MuseWrite", config_path().endswith(os.path.join(APP_ID, "config.json")), config_path())

        # ---------- 2. 提示词包 ----------
        pack = load_pack()
        check("提示词包 6 个风格", sorted(pack.style_names()) == sorted(
            ["default", "action", "atmosphere", "dialogue", "suspense", "ancient"]), str(pack.style_names()))
        check("提示词包 meta.candidate_count=3", pack.meta.get("candidate_count") == "3", str(pack.meta.get("candidate_count")))
        messages = render_messages(pack, {"context": "他推开门，屋里的灯还亮着。", "style": "default",
                                          "n": 3, "system_extra": "别用网络流行语"})
        check("渲染后没有残留占位符", "{{" not in messages["system"] and "{{" not in messages["user"])
        check("system 带上作者偏好", "【作者偏好】" in messages["system"] and "别用网络流行语" in messages["system"])
        check("user 带上上文", "他推开门，屋里的灯还亮着。" in messages["user"] and "{{N}}" not in messages["user"])
        single = render_messages(pack, {"context": "他推开门。", "style": "action", "single": True,
                                        "avoid": ["甲", "乙"], "custom_prompt": "这次想写打斗"})
        check("single 模板替换 AVOID", "甲 / 乙" in single["user"] and "{{AVOID}}" not in single["user"])
        check("自定义提示追加到 user 末尾", single["user"].rstrip().endswith("这次想写打斗"), single["user"][-30:])
        try:
            render_messages(pack, {"context": "x", "style": "not-exist"})
            check("未知风格抛 MW-E100", False)
        except MWError as exc:
            check("未知风格抛 MW-E100", exc.code == "MW-E100", exc.code)
        res_copy = find_resource("prompt", "continue_v1.txt")
        spec_copy = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "spec", "prompt", "continue_v1.txt")
        if is_frozen():
            # 打包后 spec/ 不在 exe 里：副本一致性由 pc/build.ps1 第 2/6 步在构建期校验
            check("提示词副本与 spec 真源一致（打包版由 build.ps1 校验）", bool(res_copy), str(res_copy))
        elif res_copy and os.path.isfile(spec_copy):
            with open(res_copy, "rb") as fh:
                a = hashlib.sha256(fh.read()).hexdigest()
            with open(spec_copy, "rb") as fh:
                b = hashlib.sha256(fh.read()).hexdigest()
            check("pc/resources 提示词与 spec 真源一致", a == b, a[:12] + " vs " + b[:12])
        else:
            check("pc/resources 提示词与 spec 真源一致", False, "缺文件 " + str(res_copy))

        # ---------- 3. 响应解析 ----------
        fenced = "\x60\x60\x60json\n[\"他推开门，屋里的灯还亮着。\", \"门外的雨声忽然大了。\", \"桌上的茶已经凉透。\"]\n\x60\x60\x60"
        texts = extract_candidate_texts(fenced)
        check("解析去 markdown 围栏", len(texts) == 3 and texts[0].startswith("他推开门"), str(texts))
        obj = extract_candidate_texts("[{\"text\":\"他推开门，屋里的灯还亮着。\"},{\"text\":\"门外的雨声忽然大了。\"}]")
        check("解析对象数组取 text", obj == ["他推开门，屋里的灯还亮着。", "门外的雨声忽然大了。"], str(obj))
        by_line = extract_candidate_texts("1. 他推开门，屋里的灯还亮着。\n2. 门外的雨声忽然大了。")
        check("解析逐行兜底", len(by_line) == 2, str(by_line))
        single_block = extract_candidate_texts("他推开门，屋里的灯还亮着。门外的雨声忽然大了。")
        check("解析整段兜底", single_block == ["他推开门，屋里的灯还亮着。门外的雨声忽然大了。"], str(single_block))

        # ---------- 4. 清洗 C1..C9 ----------
        check("C1 去零宽与 CRLF", clean("\u200b他推开门，屋里的灯还亮着。\r\n") == "他推开门，屋里的灯还亮着。")
        check("C2 去序号 1.", clean("1. 他推开门，屋里的灯还亮着。") == "他推开门，屋里的灯还亮着。")
        check("C2 去序号 候选2：", clean("候选2：他推开门，屋里的灯还亮着。") == "他推开门，屋里的灯还亮着。")
        check("C2 去圈号 ②", clean("②他推开门，屋里的灯还亮着。") == "他推开门，屋里的灯还亮着。")
        check("C3 去成对中文引号", clean("“他推开门，屋里的灯还亮着。”") == "他推开门，屋里的灯还亮着。")
        check("C3 去《》", clean("《他推开门，屋里的灯还亮着。》") == "他推开门，屋里的灯还亮着。")
        check("C4 去解释前缀 续写：", clean("续写：他推开门，屋里的灯还亮着。") == "他推开门，屋里的灯还亮着。")
        check("C5 去尾部括号注", clean("他推开门，屋里的灯还亮着。（完）") == "他推开门，屋里的灯还亮着。")
        check("C5 去重复标点", clean("他推开门，屋里的灯还亮着。。") == "他推开门，屋里的灯还亮着。")
        check("C6 超句数截断", clean("他推门。灯亮着。雨下了。茶凉了。") == "他推门。灯亮着。雨下了。", clean("他推门。灯亮着。雨下了。茶凉了。"))
        check("C7 低于最短字数丢弃", clean("他推门。") is None, str(clean("他推门。")))
        long_text = "他推开门，屋里的灯还亮着，桌上摊着没写完的稿子，窗外的雨把玻璃敲得噼啪响，屋角的水壶还在冒气，" * 4
        trimmed = clean(long_text, max_chars=60)
        check("C7 超长按句截断且不超上限", trimmed is not None and len(trimmed) <= 60, str(len(trimmed or "")))
        check("C9 纯标点丢弃", clean("。。。！！！") is None)
        check("C9 空白丢弃", clean("    ") is None)
        check("C8 裁掉与上文重叠的开头",
              strip_context_overlap("屋里的灯还亮着。他抬手关掉。", "他推开门，屋里的灯还亮着。") == "他抬手关掉。",
              strip_context_overlap("屋里的灯还亮着。他抬手关掉。", "他推开门，屋里的灯还亮着。"))

        # ---------- 5. 去重 ----------
        check("去重：完全相同只留一条", dedupe_list(["他推开门。", "他推开门。"]) == ["他推开门。"])
        check("去重：前缀更短的被替换成长句",
              dedupe_list(["他推开门，屋里的灯还亮着。", "他推开门，屋里的灯还亮着。桌上的茶凉了。"]) ==
              ["他推开门，屋里的灯还亮着。桌上的茶凉了。"])
        built = build_candidates(["他推开门，屋里的灯还亮着。", "他推开门，屋里的灯还亮着。"], DEFAULT_CONFIG, "")
        check("build_candidates 去重生效", len(built) == 1, str(built))

        # ---------- 6. 降级链 ----------
        cfg0 = dict(DEFAULT_CONFIG)
        ctx = {"context": "他推开门，屋里的灯还亮着。他站在门口没动。", "style": "default"}
        three = "[\"他抬手把窗推开一条缝。\",\"门外的雨声忽然大了。\",\"桌上的茶已经凉透。\"]"

        seen = {}

        def mock_fixed(payload):
            seen.update(payload)
            return three

        res = generate_with_fallback(pack, cfg0, ctx, mock_fixed)
        sent = seen.get("messages")
        check("发给模型的消息是 role/content 列表",
              isinstance(sent, list) and [m.get("role") for m in sent] == ["system", "user"],
              str(type(sent)) + " " + str(sent)[:120])
        check("system 消息非空且含硬性要求", bool(sent) and "恰好 3 条" in sent[0]["content"], str(sent)[:80])
        check("user 消息带上文", bool(sent) and "他站在门口没动" in sent[1]["content"])
        check("请求 temperature 透传", seen.get("temperature") == 0.9, str(seen.get("temperature")))
        check("① 一次成功 level=0", res["ok"] and res["degrade_level"] == 0 and not res["degraded"], str(res.get("degrade_level")))
        check("① 恰好 3 条候选", len(res["candidates"]) == 3, str(len(res.get("candidates") or [])))
        check("① source=model", all(c["source"] == "model" for c in res["candidates"]))
        check("① 候选 id 连续 0/1/2", [c["id"] for c in res["candidates"]] == [0, 1, 2], str([c["id"] for c in res["candidates"]]))

        seq = ["[\"他抬手把窗推开一条缝。\"]", "[\"门外的雨声忽然大了。\",\"桌上的茶已经凉透。\",\"他把外套挂到椅背上。\"]"]
        state = {"i": 0}

        def mock_seq(payload):
            index = min(state["i"], len(seq) - 1)
            state["i"] += 1
            return seq[index]

        res = generate_with_fallback(pack, cfg0, ctx, mock_seq)
        check("② 不够 3 条触发整包重试 level=1", res["ok"] and res["degrade_level"] == 1 and res["degraded"], str(res.get("degrade_level")))
        check("② 重试后满 3 条", len(res["candidates"]) == 3)

        seq2 = ["[\"他抬手把窗推开一条缝。\",\"门外的雨声忽然大了。\"]",
                "[\"他抬手把窗推开一条缝。\",\"门外的雨声忽然大了。\"]",
                "[\"桌上的茶已经凉透。\"]"]
        state2 = {"i": 0}

        def mock_seq2(payload):
            index = min(state2["i"], len(seq2) - 1)
            state2["i"] += 1
            return seq2[index]

        res = generate_with_fallback(pack, cfg0, ctx, mock_seq2)
        check("③ 并发补足 level=2", res["ok"] and res["degrade_level"] == 2, str(res.get("degrade_level")))
        check("③ 补足后满 3 条", len(res["candidates"]) == 3)
        check("③ 补足来源标记 fill", any(c["source"] == "fill" for c in res["candidates"]),
              str([c["source"] for c in res["candidates"]]))

        cfg_fallback = dict(cfg0)
        cfg_fallback["local_fallback"] = True
        cfg_fallback["degrade_parallel_fill"] = False
        cfg_fallback["degrade_retry_n"] = 0
        res = generate_with_fallback(pack, cfg_fallback, ctx, lambda p: "[\"他抬手把窗推开一条缝。\"]")
        check("④ 内置兜底 level=3", res["ok"] and res["degrade_level"] == 3, str(res.get("degrade_level")))
        check("④ 兜底来源标记 local", any(c["source"] == "local" for c in res["candidates"]),
              str([c["source"] for c in res["candidates"]]))

        cfg_no = dict(cfg_fallback)
        cfg_no["local_fallback"] = False
        res = generate_with_fallback(pack, cfg_no, ctx, lambda p: "[\"他抬手把窗推开一条缝。\"]")
        check("④ 关掉兜底报 MW-E121", (not res["ok"]) and res["code"] == "MW-E121", str(res.get("code")))
        check("④ MW-E121 带 partial", len(res.get("partial") or []) == 1, str(len(res.get("partial") or [])))
        check("④ MW-E121 文案带条数", "1" in res["message_zh"], res["message_zh"])

        calls = {"n": 0}

        def boom(payload):
            calls["n"] += 1
            raise MWError("MW-E101", **{"endpoint": "http://x"})

        res = generate_with_fallback(pack, cfg0, ctx, boom)
        check("硬错误直接失败不降级", (not res["ok"]) and res["code"] == "MW-E101" and calls["n"] == 1,
              res.get("code") + " calls=" + str(calls["n"]))
        check("硬错误文案是中文", "连不上" in res["message_zh"], res["message_zh"])

        # ---------- 7. 错误码 ----------
        catalog = load_catalog()
        needed = ["MW-E100", "MW-E101", "MW-E102", "MW-E103", "MW-E104", "MW-E105", "MW-E110",
                  "MW-E111", "MW-E112", "MW-E120", "MW-E121", "MW-E122", "MW-E130", "MW-E131",
                  "MW-E132", "MW-E140", "MW-E141", "MW-E142", "MW-E150", "MW-E151", "MW-E160",
                  "MW-E170", "MW-E999"]
        missing = [c for c in needed if c not in catalog]
        check("错误码表齐全", not missing, "缺 " + str(missing))
        check("错误码占位符可替换", "http://y" in error_text("MW-E101", endpoint="http://y"), error_text("MW-E101", endpoint="http://y"))
        check("未知错误码有兜底文案", "MW-E777" in error_text("MW-E777"), error_text("MW-E777"))

        # ---------- 8. 日志打码 ----------
        log_cfg = dict(DEFAULT_CONFIG)
        log_cfg["log_dir"] = os.path.join(tmpdir, "logs")
        log_cfg["log_level"] = "debug"
        logger = Logger(log_cfg)
        logger.add_secret("sk-selftest-123456")
        logger.info("selftest", "Authorization: Bearer sk-selftest-123456 api_key=sk-selftest-123456")
        logger.warn("selftest", "token: abcdef123456")
        log_files = []
        for name in os.listdir(log_cfg["log_dir"]):
            log_files.append(os.path.join(log_cfg["log_dir"], name))
        content = ""
        for path in log_files:
            with open(path, "r", encoding="utf-8") as fh:
                content += fh.read()
        check("日志文件已落盘", bool(log_files), str(log_files))
        check("日志里没有明文密钥", "sk-selftest-123456" not in content, content[:120])
        check("日志密钥被替换成 ***", "***" in content, content[:120])
        brief = Logger(dict(log_cfg, log_context=False)).context_brief("甲" * 50)
        check("log_context=false 只记前 20 字与长度", "ctx_chars=50" in brief and "甲" * 21 not in brief, brief)

        # ---------- 9. 热键解析 ----------
        mods, vk = parse_hotkey("Ctrl+Alt+Space")
        check("解析 Ctrl+Alt+Space", vk == 0x20 and mods & MOD_CONTROL and mods & MOD_ALT and mods & MOD_NOREPEAT,
              hex(mods) + " " + hex(vk))
        mods2, vk2 = parse_hotkey("Ctrl+Shift+F5")
        check("解析 Ctrl+Shift+F5", vk2 == 0x74 and mods2 & MOD_SHIFT, hex(vk2))
        check("解析 Ctrl+Alt+1", parse_hotkey("Ctrl+Alt+1")[1] == 0x31)
        check("热键格式化回环", format_hotkey(*parse_hotkey("Ctrl+Alt+1")) == "Ctrl+Alt+1", format_hotkey(*parse_hotkey("Ctrl+Alt+1")))
        for key in ("hotkey_generate", "hotkey_insert_1", "hotkey_insert_2", "hotkey_insert_3"):
            try:
                parse_hotkey(DEFAULT_CONFIG[key])
                ok = True
            except ValueError:
                ok = False
            check("默认热键可解析：" + key, ok, DEFAULT_CONFIG[key])
        try:
            parse_hotkey("Space")
            check("无修饰键被拒", False)
        except ValueError:
            check("无修饰键被拒", True)
        try:
            parse_hotkey("Ctrl+Alt+AB")
            check("非法的键名被拒", False)
        except ValueError:
            check("非法的键名被拒", True)

        # ---------- 10. 端点 / 请求体 ----------
        sample_ep = dict(DEFAULT_CONFIG, endpoint="http://127.0.0.1:8080/v1/chat/completions", api_host="", api_path="")
        check("自定义默认 API 主机/路径/地址均为空", DEFAULT_CONFIG["vendor_preset"] == "custom" and DEFAULT_CONFIG["api_host"] == "" and DEFAULT_CONFIG["api_path"] == "" and DEFAULT_CONFIG["endpoint"] == "")
        check("示例 endpoint 合法", validate_endpoint(sample_ep) == sample_ep["endpoint"])
        check("API 主机空路径自动补全 /chat/completions", api_compose("https://api.deepseek.com", "") == "https://api.deepseek.com/chat/completions")
        check("粘贴完整地址自动拆分为主机+路径", api_split("https://api.deepseek.com/v1/chat/completions") == ("https://api.deepseek.com/v1", "/chat/completions"))
        _mig, _ = sanitize_config({"endpoint": "https://api.deepseek.com/v1/chat/completions", "api_key": ""})
        check("旧配置迁移拆出主机与路径", _mig["api_host"] == "https://api.deepseek.com/v1" and _mig["api_path"] == "/chat/completions" and _mig["endpoint"] == "https://api.deepseek.com/v1/chat/completions")
        try:
            validate_endpoint(dict(DEFAULT_CONFIG, endpoint="ftp://x/y"))
            check("非 http(s) 被拒 MW-E105", False)
        except MWError as exc:
            check("非 http(s) 被拒 MW-E105", exc.code == "MW-E105", exc.code)
        try:
            validate_endpoint(dict(DEFAULT_CONFIG, endpoint="http://127.0.0.1:8080/"))
            check("缺路径被拒 MW-E104", False)
        except MWError as exc:
            check("缺路径被拒 MW-E104", exc.code == "MW-E104", exc.code)
        try:
            validate_endpoint(dict(DEFAULT_CONFIG, endpoint="http://10.0.0.9/v1/chat/completions",
                                   allow_insecure_http=False))
            check("allow_insecure_http=false 拦下非环回 http", False)
        except MWError as exc:
            check("allow_insecure_http=false 拦下非环回 http", exc.code == "MW-E105", exc.code)
        check("环回 http 永远允许", validate_endpoint(dict(DEFAULT_CONFIG, endpoint="http://127.0.0.1:8081/v1/chat/completions",
                                                          allow_insecure_http=False)).endswith("/v1/chat/completions"))
        check("models_url 推导", models_url(sample_ep) == "http://127.0.0.1:8080/v1/models", models_url(sample_ep))
        check("models_url 8081 思考端口", models_url(dict(DEFAULT_CONFIG, endpoint="http://127.0.0.1:8081/v1/chat/completions")) ==
              "http://127.0.0.1:8081/v1/models", models_url(dict(DEFAULT_CONFIG, endpoint="http://127.0.0.1:8081/v1/chat/completions")))
        check("密钥直接用配置里那把", resolve_api_key(dict(DEFAULT_CONFIG, api_key="sk-cfg")) == "sk-cfg")
        check("密钥留空则不发送", resolve_api_key(dict(DEFAULT_CONFIG, api_key="")) == "")
        headers = build_headers(dict(DEFAULT_CONFIG, request_extra_headers={"X-Api-Key": "abc", "Authorization": "bad"}), "sk-1")
        check("请求头带 Bearer", headers.get("Authorization") == "Bearer sk-1", str(headers.get("Authorization")))
        check("追加请求头生效", headers.get("X-Api-Key") == "abc")
        check("追加头覆盖不了 Authorization", "bad" not in headers.get("Authorization", ""))
        body = build_body(DEFAULT_CONFIG, [{"role": "system", "content": "x"}], 0.9)
        check("请求体 n=1 stream=false", body["n"] == 1 and body["stream"] is False)
        check("请求体字段齐全", set(["model", "messages", "temperature", "top_p", "max_tokens"]).issubset(body.keys()), str(sorted(body.keys())))
        check("请求体 max_tokens=220", body["max_tokens"] == 220, str(body["max_tokens"]))
        # 思考强度（默认 off；Qwen3.5 显式关闭；档位预算与 Chatbox 对齐）
        check("思考默认关闭：enable_thinking=false", body.get("enable_thinking") is False and "thinking_budget" not in body, str(body.keys()))
        check("思考低档预算 1024", build_thinking_fields(dict(DEFAULT_CONFIG, thinking_effort="low")) == {"enable_thinking": True, "thinking_budget": 1024})
        check("思考中档预算 4096", build_thinking_fields(dict(DEFAULT_CONFIG, thinking_effort="medium")) == {"enable_thinking": True, "thinking_budget": 4096})
        check("思考高档预算 8192", build_thinking_fields(dict(DEFAULT_CONFIG, thinking_effort="high")) == {"enable_thinking": True, "thinking_budget": 8192})
        check("OpenAI reasoning_effort 映射", build_thinking_fields(dict(DEFAULT_CONFIG, model="gpt-5.1", thinking_effort="high")) == {"reasoning_effort": "high"})
        check("DeepSeek thinking 开关", build_thinking_fields(dict(DEFAULT_CONFIG, model="deepseek-chat", thinking_effort="off")) == {"thinking": {"type": "disabled"}})

        # ---------- 11. 上文裁剪 / 悬浮窗定位 ----------
        ctx_text = "第一句。第二句。第三句。"
        trimmed = trim_context(ctx_text, 8)
        check("上文按字数截断", len(trimmed) <= 8, trimmed)
        check("上文对齐到整句开头", trimmed == "第二句。第三句。", trimmed)
        check("截断处半句被丢掉",
              trim_context("他推开门，屋里的灯还亮着。他抬手关掉。", 14) == "他抬手关掉。",
              trim_context("他推开门，屋里的灯还亮着。他抬手关掉。", 14))
        check("没超长就不裁剪", trim_context("第三句。", 100) == "第三句。", trim_context("第三句。", 100))
        check("上文不足 4 字会被判空", len(trim_context("。", 100)) < 4)
        area = (0, 0, 1920, 1040)
        x, y = overlay_position("cursor", 560, 300, area=area, cursor=(1919, 1039))
        check("光标贴边时悬浮窗回到屏内", 8 <= x <= 1920 - 560 - 8 and 8 <= y <= 1040 - 300 - 8, str((x, y)))
        x2, y2 = overlay_position("tray", 560, 300, area=area)
        check("tray 锚点贴右下角", x2 == 1920 - 560 - 24 and y2 == 1040 - 300 - 24, str((x2, y2)))
        check("clamp 不越界", clamp_to_workarea(-50, -50, 400, 200, area) == (8, 8), str(clamp_to_workarea(-50, -50, 400, 200, area)))

        # ---------- 12. Win32 结构体 / 剪贴板 / 热键 API ----------
        if IS_WIN:
            expected_input = 40 if ctypes.sizeof(ctypes.c_void_p) == 8 else 28
            check("INPUT 结构体尺寸正确", ctypes.sizeof(INPUT) == expected_input, str(ctypes.sizeof(INPUT)))
            original = clipboard_get_text()
            marker = "MuseWrite自检-" + uuid.uuid4().hex[:8]
            ok_write = clipboard_set_text(marker)
            read_back = clipboard_get_text()
            if not ok_write and not read_back:
                skip("剪贴板写入/读回一致", "剪贴板被其他程序占用（OpenClipboard 失败）")
            else:
                check("剪贴板写入/读回一致", ok_write and read_back == marker, read_back[:40])
            if original:
                clipboard_set_text(original)
            hotkey_ok = False
            try:
                mods3, vk3 = parse_hotkey("Ctrl+Alt+Shift+F13")
                hotkey_ok = bool(user32.RegisterHotKey(None, 990001, mods3, vk3))
                error_code = ctypes.get_last_error()
                if hotkey_ok:
                    user32.UnregisterHotKey(None, 990001)
                else:
                    hotkey_ok = (int(error_code or 0) == 1409)
            except Exception:
                hotkey_ok = False
            check("RegisterHotKey API 可用", hotkey_ok)
            info = get_gui_thread_info()
            check("GetGUIThreadInfo 可调用", info is None or isinstance(info, GUITHREADINFO))
            check("work_area 合理", 0 <= work_area()[2] <= 20000, str(work_area()))
        else:
            check("Win32 结构体（非 Windows 跳过）", True, "skip")

        # ---------- 13. 汇总 ----------
        passed = sum(1 for _, ok, _ in checks if ok is True)
        skipped = sum(1 for _, ok, _ in checks if ok is None)
        failed = sum(1 for _, ok, _ in checks if ok is False)
        print("灵感续 PC 端自检 · 契约 v" + str(CONTRACT_VERSION) + " · " + APP_NAME + " " + VERSION)
        print("=" * 68)
        for name, ok, detail in checks:
            if ok is None:
                print("SKIP  " + name + ("    [" + detail + "]" if detail else ""))
            elif ok and not verbose:
                print("PASS  " + name)
            elif ok:
                print("PASS  " + name + ("    [" + detail + "]" if detail else ""))
            else:
                print("FAIL  " + name + ("    [" + detail + "]" if detail else ""))
        print("=" * 68)
        print("通过 " + str(passed) + " 项 / 跳过 " + str(skipped) + " 项 / 失败 " + str(failed) + " 项 / 共 " + str(len(checks)) + " 项")
        return 0 if failed == 0 else 1
    finally:
        shutil.rmtree(tmpdir, ignore_errors=True)


if __name__ == "__main__":
    sys.exit(main())

