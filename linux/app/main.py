# -*- coding: utf-8 -*-
"""SkyBOT Linux / Termux 版主程序（纯标准库，Python 3.9+）。

终端运行 `skybot`（或 ./start.sh）-> 字符云朵横幅 -> 本机 HTTP 控制台
http://127.0.0.1:7493 ，只打印地址、不强开浏览器（设置里打开
「启动时自动打开控制台」后，Termux 用 termux-open-url、桌面 Linux
用 xdg-open）。数据目录默认与程序同目录的 skybot-data/
（可用 --data-dir 或环境变量 SKYBOT_DATA_DIR 改），配置、密钥、日志、
插件、知识库全在里面，只存本机，密钥不进日志。
"""
import argparse
import asyncio
import base64
import collections
import hashlib
import importlib.util
import inspect
import io
import json
import os
import re
import secrets
import shutil
import subprocess
import sys
import threading
import types
import time
import urllib.parse
import webbrowser
import zipfile
from datetime import datetime, timedelta
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

APP_DIR = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, APP_DIR)
import astrbot_compat as acompat  # noqa: E402
import platforms  # noqa: E402
import pluginapi  # noqa: E402

sys.modules.setdefault("skybot", pluginapi)
pluginapi.install_astrbot_modules()
VERSION = "1.0.0"
DEFAULT_PORT = 7493  # 控制台统一端口；不用 AstrBot 的 6185（面板）/6199（QQ 连接）
ASTRBOT_PORTS = (6185, 6199)
LEGACY_CONSOLE_PORTS = (7473, 6185, 6199)  # 旧控制台端口，启动时自动迁到 7493
ONEBOT_PORT_BASE = 7493  # QQ 个人号从 7493 起找空位，避开控制台后首个是 7494


def allocate_onebot_port(used, console_port=DEFAULT_PORT):
    """从 7493 起分配 QQ 个人号端口，避开控制台、AstrBot 和已用端口。"""
    port = ONEBOT_PORT_BASE
    used = set(used or ())
    while port in used or port == console_port or port == DEFAULT_PORT \
            or port in ASTRBOT_PORTS:
        port += 1
    return port

PLATFORM_META = {
    "wechat": ("微信机器人", "微信 · ClawBot 扫码登录", "微",
               "linear-gradient(140deg,#3ddc84,#1faa59)",
               "官方扫码连接，掉线后重新扫码即可。"),
    "qq": ("QQ 个人号", "QQ · 兼容 OneBot v11 协议", "Q",
           "linear-gradient(140deg,#57b6ff,#1668c4)",
           "SkyBOT 不是 OneBot，只是适配 OneBot v11 协议；对接 LLBot / NapCat 等程序。"),
    "qqofficial": ("QQ 官方机器人", "QQ 官方 Bot", "官",
                   "linear-gradient(140deg,#8fd0ff,#2f8cff)",
                   "走 QQ 开放平台，群里 @ 触发、私聊直接发；要在开放平台把本机出口 IP 加白名单。"),
    "discord": ("Discord 机器人", "Discord", "D",
                "linear-gradient(140deg,#8b9cf9,#5865f2)",
                "填 Bot Token 连接；普通频道消息要在开发者后台开 MESSAGE CONTENT INTENT。"),
    "telegram": ("Telegram 机器人", "Telegram", "T",
                 "linear-gradient(140deg,#7fd4f7,#229ed9)",
                 "长轮询模式，不需要公网域名；国内网络可能要开代理。"),
    "matrix": ("Matrix 机器人", "Matrix", "M",
               "linear-gradient(140deg,#5ad1c8,#0f8b8d)",
               "填 homeserver 地址和 access token 后连接。"),
}
SECRET_KEYS = {"apiKey", "token", "appSecret", "onebotToken", "adminPassword"}


def now_str():
    return datetime.now().strftime("%H:%M:%S")


def uid(prefix=""):
    return prefix + secrets.token_hex(4)


def default_config():
    bots = []
    port = allocate_onebot_port(())  # 7494（7493 是控制台）
    for plat in ("wechat", "qq", "qqofficial", "discord", "telegram", "matrix"):
        cfg = {}
        if plat == "qq":
            cfg = {"onebotReverse": True, "onebotPort": port,
                   "onebotForward": "", "onebotToken": ""}
            port += 1
        bots.append({"id": uid("bot_"), "platform": plat,
                     "name": PLATFORM_META[plat][0], "enabled": False,
                     "profileId": "profile_default", "cfg": cfg, "wx": {}})
    return {
        "version": VERSION,
        "running": False,
        "settings": {
            "theme": "light", "themeMode": "light", "language": "zh", "accent": "#2f8cff", "fontSize": "standard",
            "port": DEFAULT_PORT, "lan": False,
            "adminUser": "skybot", "adminPassHash": "", "adminSalt": "",
            "mustChangePassword": False,
            "autostart": False, "openBrowser": False, "proxy": "",
            "pipMirror": "https://pypi.tuna.tsinghua.edu.cn/simple",
            "marketUrl": "", "autoCheckUpdate": True,
        },
        "bots": bots,
        "providers": [
            {"id": uid("prov_"), "name": "DeepSeek", "type": "chat",
             "baseUrl": "https://api.deepseek.com", "apiKey": "",
             "models": ["deepseek-chat", "deepseek-reasoner"], "enabled": True},
            {"id": uid("prov_"), "name": "OpenAI 兼容（中转）", "type": "chat",
             "baseUrl": "https://api.openai.com/v1", "apiKey": "",
             "models": ["gpt-4o-mini"], "enabled": True},
            {"id": uid("prov_"), "name": "通义千问", "type": "chat",
             "baseUrl": "https://dashscope.aliyuncs.com/compatible-mode/v1",
             "apiKey": "", "models": ["qwen-max", "qwen-plus"], "enabled": False},
            {"id": uid("prov_"), "name": "本地 Ollama", "type": "chat",
             "baseUrl": "http://127.0.0.1:11434/v1", "apiKey": "",
             "models": ["llama3.1", "qwen2.5:7b"], "enabled": True},
        ],
        "profiles": [{
            "id": "profile_default", "name": "默认配置", "providerId": "",
            "model": "", "backupProviderId": "", "backupModel": "",
            "personaId": "persona_default", "wakeWords": "小天, sky, /",
            "adminIds": "", "contextRounds": 20, "style": "自然口语",
            "groupOnlyAt": True, "kbEnabled": True, "voiceEnabled": False,
            "imageEnabled": True, "keywordReplies": [], "welcome": "",
        }],
        "personas": [{
            "id": "persona_default", "name": "默认助手",
            "prompt": "你是一个友善、靠谱的 AI 助手。说话自然口语化，先给结论再给细节；"
                      "不懂就直说不懂，不要编造。遇到群聊时简短一点，私聊可以展开聊。",
            "opening": "你好呀，有什么可以帮你的？", "temperature": 0.7,
            "examples": "用户：今天好累\n助手：辛苦啦，先歇会儿。想聊聊天还是让我帮你处理点事？",
        }],
        "tasks": [],
        "plugins": {},
    }


class Core:
    def __init__(self, data_dir):
        self.data_dir = data_dir
        self.config_path = os.path.join(data_dir, "config.json")
        self.stats_path = os.path.join(data_dir, "stats.json")
        self.kb_path = os.path.join(data_dir, "kb.json")
        self.log_path = os.path.join(data_dir, "logs", "skybot.log")
        self.plugins_dir = os.path.join(data_dir, "plugins")
        self.plugin_data_dir = os.path.join(data_dir, "plugin-data")
        os.environ["SKYBOT_PLUGIN_DATA_DIR"] = self.plugin_data_dir
        self.pylibs_dir = os.path.join(data_dir, "pylibs")
        for d in (data_dir, os.path.join(data_dir, "logs"), self.plugins_dir,
                  self.pylibs_dir, self.plugin_data_dir,
                  os.path.join(data_dir, "backups")):
            os.makedirs(d, exist_ok=True)
        if self.pylibs_dir not in sys.path:
            sys.path.insert(0, self.pylibs_dir)
        # embeddable Python 不跑 site，手动处理 pylibs 里的 .pth
        try:
            for name in os.listdir(self.pylibs_dir):
                if name.endswith(".pth"):
                    with open(os.path.join(self.pylibs_dir, name),
                              encoding="utf-8", errors="replace") as f:
                        for line in f:
                            line = line.strip()
                            if line and not line.startswith(("import ", "#")):
                                pth = os.path.join(self.pylibs_dir, line)
                                if os.path.isdir(pth) and pth not in sys.path:
                                    sys.path.insert(0, pth)
        except Exception:
            pass
        self.lock = threading.RLock()
        self.logs = collections.deque(maxlen=1200)
        self.config = self._load_json(self.config_path, None)
        self.first_run = self.config is None
        if self.first_run:
            self.config = default_config()
            # 默认配置绑第一个对话提供商
            prov = self.config["providers"][0]
            self.config["profiles"][0]["providerId"] = prov["id"]
            self.config["profiles"][0]["model"] = prov["models"][0]
            self.save_config()
            self._install_hello_plugin()
        if self._migrate_ports():
            self.save_config()
        self.stats = self._load_json(self.stats_path, {
            "totalMessages": 0, "aiCalls": 0, "aiOk": 0, "tokens": 0,
            "perDay": {}, "users": [], "recent": [], "startedAt": time.time()})
        self.kbs = self._load_json(self.kb_path, [])
        self.runtimes = {}       # bot_id -> BaseBot
        self.running = False
        self.run_started = 0
        self.history = {}        # (bot_id, chat_id) -> [{role, content}]
        self.plugin_handlers = []  # [{plugin_id, kind, arg, fn, ctx}]
        self.plugin_meta = {}      # id -> 插件元数据（plugin.json/metadata.yaml）+ dir
        self.plugin_instances = {}  # id -> [Star 实例]
        self.sessions = {}  # token -> 过期时间戳（长会话 30 天，落盘）
        self._sessions_path = os.path.join(data_dir, "sessions.json")
        try:
            with open(self._sessions_path, encoding="utf-8") as _f:
                _saved = json.load(_f)
            _now = time.time()
            self.sessions = {k: v for k, v in _saved.items()
                             if isinstance(v, (int, float)) and v > _now}
        except Exception:
            self.sessions = {}
        self.initial_password = self._ensure_admin_password()
        self._save_timer = None
        self._apply_proxy()
        self.scan_plugins()
        self.load_plugins()

    def _ensure_admin_password(self):
        """AstrBot 式：固定用户名 skybot；没设密码时生成随机初始密码，
        终端/日志打印，登录后必须改密。已有密码的老用户不受影响。"""
        import hashlib as _hl
        import secrets as _sec
        settings = self.config.setdefault("settings", {})
        settings["adminUser"] = "skybot"
        if settings.get("adminPassHash"):
            return ""
        password = _sec.token_urlsafe(9)
        settings["adminSalt"] = _sec.token_hex(8)
        settings["adminPassHash"] = _hl.sha256(
            (settings["adminSalt"] + password).encode()).hexdigest()
        settings["mustChangePassword"] = True
        self.save_config()
        return password

    def save_sessions(self):
        try:
            tmp = self._sessions_path + ".tmp"
            with open(tmp, "w", encoding="utf-8") as f:
                json.dump(self.sessions, f)
            os.replace(tmp, self._sessions_path)
        except Exception:
            pass

    def _migrate_ports(self):
        """端口统一 7493：旧控制台 7473/6185/6199 -> 7493；
        QQ 个人号撞 AstrBot/控制台或重复时，从 7493 起分配空闲端口
        （7493 已被控制台占用，首个实际分配到 7494）。已有不撞的
        自定义 QQ 端口不强行改动，避免对方程序连不上。"""
        changed = False
        settings = self.config.setdefault("settings", {})
        try:
            port = int(settings.get("port") or DEFAULT_PORT)
        except Exception:
            port = DEFAULT_PORT
        if port in LEGACY_CONSOLE_PORTS or settings.get("port") != port:
            if port in LEGACY_CONSOLE_PORTS:
                port = DEFAULT_PORT
            settings["port"] = port
            changed = True
        # 先保留所有不撞的已有 QQ 端口，重新分配时绕开它们
        reserved = set()
        for bot in self.config.get("bots") or []:
            if bot.get("platform") == "qq":
                try:
                    p = int((bot.get("cfg") or {}).get("onebotPort") or 0)
                except Exception:
                    p = 0
                if p and p not in ASTRBOT_PORTS and p != DEFAULT_PORT \
                        and p != port:
                    reserved.add(p)
        used = set()
        for bot in self.config.get("bots") or []:
            if bot.get("platform") != "qq":
                continue
            cfg = bot.setdefault("cfg", {})
            try:
                p = int(cfg.get("onebotPort") or 0)
            except Exception:
                p = 0
            if not p or p in ASTRBOT_PORTS or p == DEFAULT_PORT \
                    or p == port or p in used:
                p = allocate_onebot_port(used | reserved, console_port=port)
                cfg["onebotPort"] = p
                reserved.add(p)
                changed = True
            used.add(p)
        return changed

    # ---------------- 基础 ----------------
    def _load_json(self, path, default):
        try:
            with open(path, encoding="utf-8") as f:
                return json.load(f)
        except Exception:
            return default

    def _write_json(self, path, obj):
        tmp = path + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(obj, f, ensure_ascii=False, indent=1)
        os.replace(tmp, path)

    def save_config(self):
        with self.lock:
            self._write_json(self.config_path, self.config)

    def save_config_soon(self):
        if self._save_timer:
            self._save_timer.cancel()
        self._save_timer = threading.Timer(2, self.save_config)
        self._save_timer.daemon = True
        self._save_timer.start()

    def save_stats(self):
        with self.lock:
            self._write_json(self.stats_path, self.stats)

    def save_kbs(self):
        with self.lock:
            self._write_json(self.kb_path, self.kbs)

    def _secret_values(self):
        vals = []

        def walk(o):
            if isinstance(o, dict):
                for k, v in o.items():
                    if k in SECRET_KEYS and isinstance(v, str) and len(v) >= 6:
                        vals.append(v)
                    elif k == "wx" and isinstance(v, dict) and v.get("token"):
                        vals.append(v["token"])
                    else:
                        walk(v)
            elif isinstance(o, list):
                for x in o:
                    walk(x)
        walk(self.config)
        return vals

    def log(self, msg, level="INFO"):
        msg = str(msg)
        for s in self._secret_values():
            if s in msg:
                msg = msg.replace(s, "***")
        line = {"time": now_str(), "level": level, "text": msg,
                "ts": time.time()}
        self.logs.append(line)
        try:
            if os.path.exists(self.log_path) and os.path.getsize(self.log_path) > 5 * 1024 * 1024:
                for i in (2, 1):
                    src = "%s.%d" % (self.log_path, i)
                    if os.path.exists(src):
                        os.replace(src, "%s.%d" % (self.log_path, i + 1))
                os.replace(self.log_path, self.log_path + ".1")
            with open(self.log_path, "a", encoding="utf-8") as f:
                f.write("[%s] [%s] %s\n" % (line["time"], level, msg))
        except Exception:
            pass
        print("[%s] %s" % (level, msg), flush=True)

    def _apply_proxy(self):
        platforms.PROXY = (self.config["settings"].get("proxy") or "").strip()

    # ---------------- 启停 ----------------
    def start_all(self):
        with self.lock:
            self.running = True
            self.run_started = time.time()
            self.config["running"] = True
            self.save_config()
            for bot in self.config["bots"]:
                if bot.get("enabled"):
                    self._start_bot(bot)
            self.log("服务已启动（%d 个机器人启用）"
                     % sum(1 for b in self.config["bots"] if b.get("enabled")))

    def stop_all(self):
        with self.lock:
            self.running = False
            self.config["running"] = False
            self.save_config()
            for rt in list(self.runtimes.values()):
                try:
                    rt.stop()
                except Exception:
                    pass
            self.runtimes = {}
            self.log("服务已停止，全部机器人已断开（登录态保留）")

    def _start_bot(self, bot):
        old = self.runtimes.pop(bot["id"], None)
        if old:
            try:
                old.stop()
            except Exception:
                pass
        cls = platforms.BOT_CLASSES.get(bot["platform"])
        if not cls:
            return None
        rt = cls(self, bot)
        self.runtimes[bot["id"]] = rt
        rt.start()
        return rt

    def restart_bot(self, bot_id):
        bot = self.find_bot(bot_id)
        if not bot:
            return
        if self.running and bot.get("enabled"):
            self._start_bot(bot)
        else:
            old = self.runtimes.pop(bot_id, None)
            if old:
                old.stop()

    def find_bot(self, bot_id):
        for b in self.config["bots"]:
            if b["id"] == bot_id:
                return b
        return None

    def welcome_text(self, rt):
        prof = self.profile_for(rt.bot)
        return (prof.get("welcome") or "").strip() if prof else ""

    # ---------------- 配置查询 ----------------
    def profile_for(self, bot):
        pid = bot.get("profileId")
        for p in self.config["profiles"]:
            if p["id"] == pid:
                return p
        return self.config["profiles"][0] if self.config["profiles"] else None

    def provider_by_id(self, pid):
        for p in self.config["providers"]:
            if p["id"] == pid:
                return p
        return None

    def persona_by_id(self, pid):
        for p in self.config["personas"]:
            if p["id"] == pid:
                return p
        return self.config["personas"][0] if self.config["personas"] else None

    # ---------------- AI ----------------
    @staticmethod
    def _api_base(base_url):
        b = (base_url or "").strip().rstrip("/")
        if not b:
            return ""
        if not re.search(r"/v\d+$", b):
            b += "/v1"
        return b

    def plugin_tools_openai(self):
        """插件 @filter.llm_tool / add_llm_tools 注册的工具 -> OpenAI tools。"""
        tools = []
        for h in getattr(self, "plugin_handlers", []):
            if h["kind"] == "llm_tool":
                tools.append({"type": "function", "function": {
                    "name": h["arg"], "description": h.get("description", ""),
                    "parameters": h.get("parameters")
                    or {"type": "object", "properties": {}}}})
        for name, t in getattr(self, "plugin_llm_tools", {}).items():
            tools.append({"type": "function", "function": {
                "name": name, "description": t.get("description", ""),
                "parameters": t.get("parameters")
                or {"type": "object", "properties": {}}}})
        return tools

    def call_plugin_llm_tool(self, name, args, event=None):
        for h in getattr(self, "plugin_handlers", []):
            if h["kind"] == "llm_tool" and h["arg"] == name:
                replies = self._call_plugin_tool(h, args, event)
                return "\n".join(replies) or "（工具无返回）"
        t = getattr(self, "plugin_llm_tools", {}).get(name)
        if t is not None:
            fn = t.get("fn")
            obj = t.get("tool_obj")
            try:
                if obj is not None:
                    out = obj.call(None, **(args or {}))
                elif fn is not None:
                    out = fn(event, **(args or {})) if event is not None \
                        else fn(**(args or {}))
                else:
                    return "工具没有可调用实现"
                if inspect.iscoroutine(out):
                    out = asyncio.run(out)
                return "\n".join(pluginapi.result_to_texts(out)) or str(out or "")
            except Exception as e:
                return "工具调用失败：" + platforms.cut(repr(e), 200)
        return "没有这个工具：" + name

    def _call_plugin_tool(self, h, args, event):
        result_box = {}

        def run():
            ev = event or pluginapi.Event(
                {"text": "", "platform": "", "user_id": "", "chat_id": ""},
                types.SimpleNamespace(id="", name=""))
            pluginapi.set_current_event(ev, self)
            try:
                kwargs = dict(args or {})
                try:
                    params = list(inspect.signature(h["fn"]).parameters.values())
                except (TypeError, ValueError):
                    params = []
                names = [p.name for p in params[1:]]
                call_kwargs = {k: v for k, v in kwargs.items() if k in names}
                out = h["fn"](ev, **call_kwargs)
                replies = []
                if inspect.isasyncgen(out):
                    async def collect():
                        async for item in out:
                            replies.extend(pluginapi.result_to_texts(item))
                    asyncio.run(collect())
                elif inspect.iscoroutine(out):
                    replies.extend(pluginapi.result_to_texts(asyncio.run(out)))
                elif out is not None:
                    replies.extend(pluginapi.result_to_texts(out))
                replies.extend(ev._replies)
                result_box["replies"] = [r for r in replies if r]
            except Exception as e:
                self.log("插件工具 %s 出错：%s"
                         % (h["arg"], platforms.cut(repr(e), 200)), "ERROR")
                result_box["replies"] = ["工具调用失败：" + platforms.cut(e, 120)]
        t = threading.Thread(target=run, daemon=True)
        t.start()
        t.join(30)
        return result_box.get("replies") or ["工具调用超时"]

    def send_to_umo(self, umo, text):
        """AstrBot Context.send_message 主动消息：按 unified_msg_origin 找机器人。"""
        parts = str(umo).split(":", 2)
        if len(parts) != 3:
            return False
        platform, msg_type, chat_id = parts
        for rt in list(self.runtimes.values()):
            if rt.platform == platform and rt.connected:
                return bool(rt.send_text(
                    chat_id, text, {"group": msg_type == "GroupMessage"}))
        return False

    def ai_chat(self, provider, model, messages, temperature=0.7, event=None):
        base = self._api_base(provider.get("baseUrl"))
        if not base or not model:
            raise IOError("模型提供商没配好（缺接口地址或模型名）")
        headers = {}
        if provider.get("apiKey"):
            headers["Authorization"] = "Bearer " + provider["apiKey"]
        payload = {"model": model, "messages": messages,
                   "temperature": temperature}
        tools = self.plugin_tools_openai()
        if tools:
            payload["tools"] = tools
            payload["tool_choice"] = "auto"
        resp = platforms.http_json("POST", base + "/chat/completions",
                                   payload, headers, timeout=120)
        # 插件 LLM 工具调用循环（最多 3 轮）
        for _round in range(3):
            choice0 = (resp.get("choices") or [{}])[0]
            msg0 = choice0.get("message") or {}
            calls = msg0.get("tool_calls") or []
            if not calls:
                break
            messages = list(messages) + [msg0]
            for call in calls:
                fn = call.get("function") or {}
                try:
                    args = json.loads(fn.get("arguments") or "{}")
                except Exception:
                    args = {}
                self.log("插件 LLM 工具已调用：%s" % fn.get("name", ""))
                result = self.call_plugin_llm_tool(
                    fn.get("name", ""), args, event)
                messages.append({"role": "tool",
                                 "tool_call_id": call.get("id", ""),
                                 "content": result})
            payload = {"model": model, "messages": messages,
                       "temperature": temperature}
            if tools:
                payload["tools"] = tools
                payload["tool_choice"] = "auto"
            resp = platforms.http_json("POST", base + "/chat/completions",
                                       payload, headers, timeout=120)
        choice = (resp.get("choices") or [{}])[0]
        text = ((choice.get("message") or {}).get("content") or "").strip()
        usage = resp.get("usage") or {}
        with self.lock:
            self.stats["aiCalls"] += 1
            self.stats["aiOk"] += 1
            self.stats["tokens"] += int(usage.get("total_tokens") or 0)
            self.save_stats()
        if not text:
            raise IOError("模型返回了空回复")
        return text

    def ai_oneshot(self, prompt):
        prof = self.config["profiles"][0] if self.config["profiles"] else {}
        prov = self.provider_by_id(prof.get("providerId"))
        if not prov:
            return ""
        try:
            return self.ai_chat(prov, prof.get("model"),
                                [{"role": "user", "content": prompt}])
        except Exception as e:
            self.log("插件调 AI 失败：" + platforms.cut(e), "WARN")
            return ""

    def fetch_models(self, provider):
        base = self._api_base(provider.get("baseUrl"))
        headers = {}
        if provider.get("apiKey"):
            headers["Authorization"] = "Bearer " + provider["apiKey"]
        resp = platforms.http_json("GET", base + "/models", None, headers, timeout=20)
        return [m.get("id") for m in resp.get("data") or [] if m.get("id")]

    def embed_texts(self, provider, model, texts):
        base = self._api_base(provider.get("baseUrl"))
        headers = {}
        if provider.get("apiKey"):
            headers["Authorization"] = "Bearer " + provider["apiKey"]
        resp = platforms.http_json("POST", base + "/embeddings",
                                   {"model": model, "input": texts}, headers, timeout=60)
        data = sorted(resp.get("data") or [], key=lambda x: x.get("index", 0))
        return [d.get("embedding") for d in data]

    def generate_image(self, prompt):
        """用 media 类型提供商生图，返回图片 bytes。"""
        prov = None
        for p in self.config["providers"]:
            if p.get("type") == "media" and p.get("enabled") and p.get("models"):
                prov = p
                break
        if not prov:
            raise IOError("还没配生图提供商（模型提供商页新增「语音与生图」类型）")
        base = self._api_base(prov.get("baseUrl"))
        headers = {}
        if prov.get("apiKey"):
            headers["Authorization"] = "Bearer " + prov["apiKey"]
        resp = platforms.http_json("POST", base + "/images/generations", {
            "model": prov["models"][0], "prompt": prompt, "n": 1}, headers, timeout=180)
        item = (resp.get("data") or [{}])[0]
        if item.get("b64_json"):
            return base64.b64decode(item["b64_json"])
        if item.get("url"):
            code, raw = platforms.http_req("GET", item["url"], timeout=60)
            if code >= 400:
                raise IOError("下载生成图片失败 HTTP %d" % code)
            return raw
        raise IOError("生图接口没返回图片")

    # ---------------- 知识库 ----------------
    def kb_search(self, query, limit=3):
        results = []
        q = query.lower()
        q_grams = set(q[i:i + 2] for i in range(len(q) - 1))
        embed_prov = next((p for p in self.config["providers"]
                           if p.get("type") == "embed" and p.get("enabled")
                           and p.get("models")), None)
        q_vec = None
        if embed_prov and any(c.get("vec") for kb in self.kbs
                              for d in kb["docs"] for c in d["chunks"]):
            try:
                q_vec = self.embed_texts(embed_prov, embed_prov["models"][0], [query])[0]
            except Exception as e:
                self.log("知识库向量检索失败，改用关键词：" + platforms.cut(e), "WARN")
        for kb in self.kbs:
            for doc in kb["docs"]:
                for chunk in doc["chunks"]:
                    score = 0.0
                    if q_vec and chunk.get("vec"):
                        v = chunk["vec"]
                        dot = sum(a * b for a, b in zip(q_vec, v))
                        norm = (sum(a * a for a in q_vec) ** 0.5) * \
                               (sum(b * b for b in v) ** 0.5) or 1
                        score = dot / norm
                    else:
                        text = chunk["text"].lower()
                        hits = sum(1 for g in q_grams if g in text)
                        score = hits / max(1, len(q_grams))
                    if score > 0.05:
                        results.append({"kb": kb["name"], "doc": doc["name"],
                                        "text": chunk["text"], "score": round(score, 3)})
        results.sort(key=lambda x: -x["score"])
        return results[:limit]

    # ---------------- 插件 ----------------
    def _install_hello_plugin(self):
        d = os.path.join(self.plugins_dir, "hello")
        os.makedirs(d, exist_ok=True)
        with open(os.path.join(d, "plugin.json"), "w", encoding="utf-8") as f:
            json.dump({"id": "hello", "name": "你好示例", "version": "1.0.0",
                       "author": "SkyBOT",
                       "description": "示例 Python 插件：发 /hello 或包含「你好」时回复",
                       "entry": "main.py", "apiVersion": 1,
                       "permissions": ["message.receive", "message.reply", "log", "config"]},
                      f, ensure_ascii=False, indent=1)
        with open(os.path.join(d, "main.py"), "w", encoding="utf-8") as f:
            f.write('from skybot import Star, command, keyword\n\n\n'
                    'class Main(Star):\n'
                    '    @command("hello")\n'
                    '    async def hello(self, event):\n'
                    '        self.context.log("hello 指令被触发")\n'
                    '        count = int(self.context.config("count", "0")) + 1\n'
                    '        self.context.set_config("count", str(count))\n'
                    '        yield event.plain_result(f"你好，我是 Python 插件！这是第 {count} 次打招呼。")\n\n'
                    '    @keyword("你好")\n'
                    '    def greet(self, event):\n'
                    '        return "你好呀（来自 Python 插件）"\n')
        self.config["plugins"]["hello"] = {"enabled": True, "config": {}}
        self.save_config()

    def scan_plugins(self):
        # 大退/杀进程恢复：安装中途被杀留下的 .skybot-bak-* 隐藏备份，
        # 正式目录没了就改回来，完好就合并运行时数据后清理，绝不直接删。
        try:
            import shutil as _sh
            for _name in sorted(os.listdir(self.plugins_dir)):
                if not _name.startswith(".skybot-bak-"):
                    continue
                _backup = os.path.join(self.plugins_dir, _name)
                if not os.path.isdir(_backup):
                    continue
                _rest = _name[len(".skybot-bak-"):]
                _pid = _rest.rsplit("-", 1)[0] if "-" in _rest else _rest
                if not _pid:
                    continue
                _dest = os.path.join(self.plugins_dir, _pid)
                _ok = os.path.isfile(os.path.join(_dest, "main.py")) and (
                    os.path.isfile(os.path.join(_dest, "plugin.json"))
                    or os.path.isfile(os.path.join(_dest, "metadata.yaml"))
                    or os.path.isfile(os.path.join(_dest, "metadata.yml")))
                if not _ok:
                    _sh.rmtree(_dest, ignore_errors=True)
                    os.rename(_backup, _dest)
                    self.log("已恢复安装中途退出留下的插件「%s」" % _pid, "WARN")
                else:
                    for _root, _dirs, _files in os.walk(_backup):
                        _dirs[:] = [d for d in _dirs if d not in
                                    ("pages", "__pycache__")]
                        for _fn in _files:
                            if _fn.endswith((".py", ".pyc")) or _fn in (
                                    "plugin.json", "metadata.yaml",
                                    "metadata.yml", "requirements.txt",
                                    "_conf_schema.json"):
                                continue
                            _src = os.path.join(_root, _fn)
                            _rel = os.path.relpath(_src, _backup)
                            _dst = os.path.join(_dest, _rel)
                            if not os.path.exists(_dst):
                                os.makedirs(os.path.dirname(_dst), exist_ok=True)
                                try:
                                    _sh.copy2(_src, _dst)
                                except Exception:
                                    pass
                    _sh.rmtree(_backup, ignore_errors=True)
        except Exception:
            pass
        self.plugin_meta = {}
        if not os.path.isdir(self.plugins_dir):
            return
        for name in sorted(os.listdir(self.plugins_dir)):
            if name.startswith("."):
                continue
            d = os.path.join(self.plugins_dir, name)
            if not os.path.isdir(d):
                continue
            meta = acompat.scan_plugin_dir(d, name)
            if meta is None:
                continue
            self.plugin_meta[meta.get("id") or name] = meta

    def plugin_enabled(self, pid):
        return bool((self.config["plugins"].get(pid) or {}).get("enabled", True))

    def load_plugins(self):
        # 旧实例先 terminate（AstrBot 插件可能要关连接）
        for insts in list(getattr(self, "plugin_instances", {}).values()):
            for inst in insts:
                term = getattr(inst, "terminate", None)
                if callable(term):
                    try:
                        out = term()
                        if inspect.iscoroutine(out):
                            asyncio.run(out)
                    except Exception:
                        pass
        self.scan_plugins()
        handlers = []
        instances = {}
        for pid, meta in self.plugin_meta.items():
            if not self.plugin_enabled(pid):
                continue
            if "message.receive" not in (meta.get("permissions") or ["message.receive"]):
                continue
            entry = os.path.join(meta["_dir"], meta.get("entry") or "main.py")
            if not os.path.isfile(entry):
                self.log("插件 %s 入口文件不存在：%s" % (pid, entry), "WARN")
                continue
            try:
                mod_name = "skybot_plugin_%s_%s" % (re.sub(r"\W", "_", pid), uid())
                # 包式加载：插件相对导入（from .mixins import ...）可用，
                # 否则 meme_manager 这类多文件插件报 attempted relative import
                import types as _types
                pkg = _types.ModuleType(mod_name)
                pkg.__path__ = [meta["_dir"]]
                pkg.__package__ = mod_name
                sys.modules[mod_name] = pkg
                spec = importlib.util.spec_from_file_location(
                    mod_name + ".main", entry)
                mod = importlib.util.module_from_spec(spec)
                mod.__package__ = mod_name
                sys.modules[mod_name + ".main"] = mod
                if meta["_dir"] not in sys.path:
                    sys.path.insert(0, meta["_dir"])
                spec.loader.exec_module(mod)
                config_obj = pluginapi.AstrBotConfig(
                    self.plugin_config_merged(pid),
                    save_callback=lambda cfg, p=pid: self.plugin_config_save_all(p, cfg))
                ctx = pluginapi.Context(self, pid, meta.get("permissions") or [],
                                        config_obj=config_obj)
                found = []
                for attr in dir(mod):
                    obj = getattr(mod, attr)
                    if inspect.isclass(obj) and issubclass(obj, pluginapi.Star) \
                            and obj is not pluginapi.Star \
                            and obj.__module__ == mod.__name__:
                        inst = self._make_plugin_instance(obj, ctx, config_obj)
                        if getattr(inst, "context", None) is None:
                            inst.context = ctx
                        if getattr(inst, "config", None) is None:
                            inst.config = config_obj
                        instances.setdefault(pid, []).append(inst)
                        for mname in dir(inst):
                            if mname.startswith("_"):
                                continue
                            fn = getattr(inst, mname)
                            if callable(fn):
                                for entry_h in pluginapi.normalize_handlers(fn):
                                    found.append((entry_h, fn))
                if not found and hasattr(mod, "on_message") and callable(mod.on_message) \
                        and not hasattr(mod.on_message, "_skybot_kind"):
                    fn = mod.on_message
                    found.append(({"kind": "module", "arg": ""},
                                  lambda ev, f=fn, c=ctx: f(ev, c)))
                for entry_h, fn in found:
                    handlers.append({"plugin_id": pid, "fn": fn, "ctx": ctx,
                                     "config": config_obj, **entry_h})
                self.log("插件已加载：%s（%s 格式，%d 个处理器）"
                         % (meta.get("name", pid), meta.get("format", "skybot"),
                            len(found)))
            except Exception as e:
                self.log("插件 %s 加载失败（中文提示：看插件代码报错，缺库去插件页 pip 装；"
                         "AstrBot 插件只兼容基础指令/配置/面板）：%s"
                         % (pid, platforms.cut(repr(e), 200)), "ERROR")
        # 指令类优先于 on_message，避免 AstrBot 全量监听抢走指令
        order = {"command": 0, "command_group": 0, "regex": 1, "keyword": 2,
                 "module": 3, "on_message": 4}
        handlers.sort(key=lambda h: order.get(h["kind"], 5))
        self.plugin_handlers = handlers
        self.plugin_instances = instances
        # AstrBot 生命周期：initialize / on_astrbot_loaded（后台跑，不卡加载）
        for h in handlers:
            if h["kind"] == "astrbot_loaded":
                threading.Thread(target=self._call_lifecycle, args=(h,),
                                 daemon=True).start()
        for pid, insts in instances.items():
            for inst in insts:
                init = getattr(inst, "initialize", None)
                if callable(init) and type(inst).initialize is not pluginapi.Star.initialize:
                    threading.Thread(target=self._call_initialize,
                                     args=(pid, init), daemon=True).start()

    @staticmethod
    def _make_plugin_instance(cls, ctx, config_obj):
        """按 __init__ 签名适配 SkyBOT 无参 / AstrBot (context[, config])。"""
        try:
            params = [p for p in inspect.signature(cls.__init__).parameters.values()
                      if p.name != "self" and p.kind in (
                          p.POSITIONAL_ONLY, p.POSITIONAL_OR_KEYWORD, p.VAR_POSITIONAL)]
        except (TypeError, ValueError):
            params = []
        has_var = any(p.kind == p.VAR_POSITIONAL for p in params)
        n = len([p for p in params if p.kind != p.VAR_POSITIONAL])
        if has_var or n >= 2:
            return cls(ctx, config_obj)
        if n == 1:
            return cls(ctx)
        return cls()

    def _call_lifecycle(self, h):
        try:
            out = h["fn"]()
            if inspect.iscoroutine(out):
                asyncio.run(out)
            elif inspect.isasyncgen(out):
                async def drain():
                    async for _ in out:
                        pass
                asyncio.run(drain())
        except Exception as e:
            self.log("插件 %s 生命周期钩子出错：%s"
                     % (h["plugin_id"], platforms.cut(repr(e), 200)), "WARN")

    def _call_initialize(self, pid, init):
        try:
            out = init()
            if inspect.iscoroutine(out):
                asyncio.run(out)
        except Exception as e:
            self.log("插件 %s initialize 出错：%s"
                     % (pid, platforms.cut(repr(e), 200)), "WARN")

    def plugin_config_get(self, pid, key, default=None):
        return ((self.config["plugins"].get(pid) or {}).get("config") or {}).get(key, default)

    def plugin_config_set(self, pid, key, value):
        entry = self.config["plugins"].setdefault(pid, {"enabled": True, "config": {}})
        entry.setdefault("config", {})[key] = value
        self.save_config_soon()

    def plugin_config_merged(self, pid):
        """schema 默认值 + 已保存配置，运行时传给插件 self.config。"""
        meta = self.plugin_meta.get(pid) or {}
        merged = acompat.schema_defaults(meta.get("conf_schema") or {})
        saved = (self.config["plugins"].get(pid) or {}).get("config") or {}
        if isinstance(saved, dict):
            merged.update(json.loads(json.dumps(saved, ensure_ascii=False)))
        return merged

    def plugin_config_save_all(self, pid, incoming):
        """按 _conf_schema 校验后保存，并同步到正在运行的插件实例。"""
        meta = self.plugin_meta.get(pid)
        if meta is None:
            self.scan_plugins()
            meta = self.plugin_meta.get(pid)
        if meta is None:
            raise IOError("插件不存在：" + str(pid))
        merged = acompat.coerce_config(meta.get("conf_schema") or {},
                                       incoming, self.plugin_config_merged(pid))
        entry = self.config["plugins"].setdefault(pid, {"enabled": True, "config": {}})
        entry["config"] = merged
        self.save_config()
        for inst in self.plugin_instances.get(pid, []):
            cfg = getattr(inst, "config", None)
            if isinstance(cfg, dict):
                cfg.clear()
                cfg.update(json.loads(json.dumps(merged, ensure_ascii=False)))
            else:
                inst.config = pluginapi.AstrBotConfig(
                    merged,
                    save_callback=lambda c, p=pid: self.plugin_config_save_all(p, c))
            ctx = getattr(inst, "context", None)
            if ctx is not None and getattr(ctx, "config_obj", None) is not None:
                ctx.config_obj.clear()
                ctx.config_obj.update(
                    json.loads(json.dumps(merged, ensure_ascii=False)))
        return merged

    def dispatch_plugins(self, rt, msg, event):
        """返回回复文本列表；None 表示没插件处理。"""
        text = msg["text"].strip()
        for h in self.plugin_handlers:
            kind, arg = h["kind"], h.get("arg", "")
            if kind in ("llm_request", "llm_response", "decorating_result",
                        "astrbot_loaded", "llm_tool", "waiting_llm_request",
                        "agent_begin", "agent_done", "using_llm_tool",
                        "llm_tool_respond", "after_message_sent"):
                continue
            if not self._handler_scope_ok(h, event):
                continue
            remainder = ""
            if kind in ("command", "command_group"):
                names = [arg] + [str(a).lstrip("/") for a in (h.get("alias") or [])]
                matched = None
                for name in names:
                    for cand in ("/" + name, name):
                        if text == cand:
                            matched, remainder = name, ""
                            break
                        if text.startswith(cand + " "):
                            matched = name
                            remainder = text[len(cand):].strip()
                            break
                    if matched:
                        break
                if not matched:
                    continue
                if kind == "command_group" and remainder:
                    continue  # 子指令由 command 处理器接
            elif kind == "keyword":
                if arg not in text:
                    continue
                remainder = text
            elif kind == "regex":
                try:
                    m = re.search(arg, text)
                except re.error:
                    continue
                if not m:
                    continue
                remainder = text
                event._regex_match = m
            replies = self._call_plugin(h, event, remainder)
            if event._stopped:
                return replies or []
            if replies:
                return replies
        return None

    @staticmethod
    def _handler_scope_ok(h, event):
        et = h.get("event_type")
        if et and et not in ("ALL", "EventMessageType.ALL"):
            if "GROUP" in et and not event.is_group():
                return False
            if "PRIVATE" in et and not event.is_private():
                return False
        plat = h.get("platform")
        if plat and plat not in ("ALL", "PlatformAdapterType.ALL"):
            aliases = {"aiocqhttp": "qq", "qq_official": "qqofficial"}
            want = aliases.get(plat.rsplit(".", 1)[-1].lower(),
                               plat.rsplit(".", 1)[-1].lower())
            if event.platform.lower() != want:
                return False
        return True

    def dispatch_llm_request(self, event, req):
        """AstrBot on_llm_request：可改 req.prompt/system_prompt。"""
        for h in self.plugin_handlers:
            if h["kind"] != "llm_request":
                continue
            self._call_plugin(h, event, "", extra_args=(req,))
            if event._stopped:
                break

    @staticmethod
    def _parse_handler_args(fn, remainder):
        """AstrBot 指令额外参数：按注解把剩余文本拆给 handler。"""
        try:
            params = list(inspect.signature(fn).parameters.values())
        except (TypeError, ValueError):
            return []
        # 第一个参数是 event（bound method 已去掉 self）
        extra = [p for p in params[1:]
                 if p.kind in (p.POSITIONAL_ONLY, p.POSITIONAL_OR_KEYWORD)]
        if not extra:
            return []
        tokens = remainder.split() if remainder else []
        args = []
        for i, p in enumerate(extra):
            ann = p.annotation
            ann_name = getattr(ann, "__name__", str(ann))
            is_greedy = ann_name == "GreedyStr" or i == len(extra) - 1 \
                and ann_name in ("str", "<class 'str'>") and len(tokens) > len(extra) - i
            if is_greedy:
                args.append(" ".join(tokens))
                tokens = []
                continue
            if not tokens:
                if p.default is not inspect.Parameter.empty:
                    args.append(p.default)
                elif ann_name == "int":
                    args.append(0)
                elif ann_name == "float":
                    args.append(0.0)
                elif ann_name == "bool":
                    args.append(False)
                else:
                    args.append("")
                continue
            tok, tokens = tokens[0], tokens[1:]
            try:
                if ann_name == "int":
                    args.append(int(float(tok)))
                elif ann_name == "float":
                    args.append(float(tok))
                elif ann_name == "bool":
                    args.append(tok.lower() in ("true", "1", "yes", "on", "是"))
                else:
                    args.append(tok)
            except ValueError:
                args.append(p.default if p.default is not inspect.Parameter.empty
                            else tok)
        return args

    def _call_plugin(self, h, event, remainder="", extra_args=()):
        result_box = {}

        def run():
            pluginapi.set_current_event(event, self)
            try:
                try:
                    n_params = len(inspect.signature(h["fn"]).parameters)
                except (TypeError, ValueError):
                    n_params = 1
                if n_params == 0:
                    out = h["fn"]()  # command_group 组函数常只写 def g(self)
                elif extra_args:
                    out = h["fn"](event, *extra_args)
                elif h["kind"] == "module":
                    out = h["fn"](event)
                else:
                    out = h["fn"](event, *self._parse_handler_args(
                        h["fn"], remainder))
                replies = []
                if inspect.isasyncgen(out):
                    async def collect():
                        async for item in out:
                            replies.extend(pluginapi.result_to_texts(item))
                    asyncio.run(collect())
                elif inspect.iscoroutine(out):
                    val = asyncio.run(out)
                    replies.extend(pluginapi.result_to_texts(val))
                elif out:
                    replies.extend(pluginapi.result_to_texts(out))
                replies.extend(event._replies)
                event._replies = []
                result_box["replies"] = [r for r in replies if r]
            except Exception as e:
                self.log("插件 %s 处理消息出错：%s"
                         % (h["plugin_id"], platforms.cut(repr(e), 200)), "ERROR")
                result_box["replies"] = []
        t = threading.Thread(target=run, daemon=True)
        t.start()
        t.join(10)
        if t.is_alive():
            self.log("插件 %s 处理超过 10 秒，已跳过（线程无法强杀，重启可清理）"
                     % h["plugin_id"], "WARN")
            return []
        return result_box.get("replies") or []

    # ---------------- 消息管线 ----------------
    def on_message(self, rt, msg):
        threading.Thread(target=self._handle, args=(rt, msg), daemon=True).start()

    def _handle(self, rt, msg, reply_collector=None):
        text = (msg.get("text") or "").strip()
        with self.lock:
            self.stats["totalMessages"] += 1
            today = datetime.now().strftime("%Y-%m-%d")
            self.stats["perDay"][today] = self.stats["perDay"].get(today, 0) + 1
            user_key = "%s:%s" % (msg["platform"], msg["user_id"])
            if user_key not in self.stats["users"]:
                self.stats["users"] = (self.stats["users"] + [user_key])[-2000:]
            self.stats["recent"] = ([{
                "platform": msg["platform"], "bot": rt.name, "group": msg["group"],
                "user": msg["user_id"], "text": text[:120],
                "time": now_str()}] + self.stats["recent"])[:20]
            self.save_stats()
        if not text:
            return []
        prof = self.profile_for(rt.bot) or {}
        replies = []

        def reply(t):
            if not t:
                return
            replies.append(t)
            if reply_collector is not None:
                reply_collector.append(t)
                return
            rt.send_text(msg["chat_id"], t, {
                "group": msg["group"], "msg_id": msg["msg_id"],
                **(msg.get("extra") or {})})

        # 群聊唤醒判断
        wake = [w.strip() for w in (prof.get("wakeWords") or "").split(",") if w.strip()]
        woken = msg.get("mentioned") or not msg["group"]
        body = text
        for w in wake:
            if body.startswith(w):
                woken = True
                body = body[len(w):].strip(" ：:，,")
                break
        if msg["group"] and prof.get("groupOnlyAt", True) and not woken:
            return replies
        if not body:
            body = text

        # 内置指令
        low = body.lower()
        if low in ("/help", "help", "帮助", "/帮助"):
            reply("可用指令：/help 帮助 · /ping 测试 · /状态 看运行状态 · "
                  "/画图 描述 生成图片 · 直接说话我会用 AI 回复")
            return replies
        if low in ("/ping", "ping"):
            reply("pong，我在的")
            return replies
        if low in ("/状态", "状态"):
            online = sum(1 for r in self.runtimes.values() if r.connected)
            reply("SkyBOT %s 运行中，在线机器人 %d 个，累计消息 %d 条"
                  % (VERSION, online, self.stats["totalMessages"]))
            return replies
        if body.startswith("/画图") or body.startswith("画图 "):
            prompt = body.replace("/画图", "", 1).replace("画图", "", 1).strip()
            if not prof.get("imageEnabled", True):
                reply("生图没开，去配置文件里打开「识图 / 生图」")
                return replies
            try:
                img = self.generate_image(prompt)
                if reply_collector is not None:
                    reply("[图片] " + prompt)
                elif not rt.send_image(msg["chat_id"], img, "skybot.jpg", prompt):
                    reply("图片生成了但这个平台发不出去")
            except Exception as e:
                reply("生图失败：" + platforms.cut(e, 120))
            return replies

        # 关键词回复
        for item in prof.get("keywordReplies") or []:
            if item.get("k") and item["k"] in body:
                reply(item.get("v", ""))
                return replies

        # 插件
        event = pluginapi.Event({**msg, "text": body}, rt)
        plugin_replies = self.dispatch_plugins(rt, {**msg, "text": body}, event)
        if plugin_replies is not None:
            for r in plugin_replies:
                reply(r)
            return replies

        # AI（AstrBot on_llm_request 钩子可改提示词）
        persona = self.persona_by_id(prof.get("personaId")) or {}
        system = persona.get("prompt", "")
        if any(h["kind"] == "llm_request" for h in self.plugin_handlers):
            req = pluginapi.ProviderRequest(prompt=body, system_prompt=system)
            self.dispatch_llm_request(event, req)
            if req.prompt:
                body = req.prompt
            if req.system_prompt:
                system = req.system_prompt
        style = prof.get("style")
        if style and style != "自然口语":
            system += "\n回复风格：%s。" % style
        if prof.get("kbEnabled", True) and self.kbs:
            hits = self.kb_search(body, 3)
            if hits:
                system += "\n\n参考知识库内容（优先按这里回答，不知道就说不知道）：\n" + \
                    "\n---\n".join(h["text"] for h in hits)
        key = (rt.id, msg["chat_id"])
        hist = self.history.setdefault(key, [])
        rounds = int(prof.get("contextRounds") or 20)
        messages = [{"role": "system", "content": system}] if system else []
        messages += hist[-rounds * 2:]
        messages.append({"role": "user", "content": body})
        prov = self.provider_by_id(prof.get("providerId"))
        answer = None
        errors = []
        candidates = [(prov, prof.get("model"))]
        backup = self.provider_by_id(prof.get("backupProviderId"))
        if backup and prof.get("backupModel"):
            candidates.append((backup, prof["backupModel"]))
        for p, model in candidates:
            if not p or not p.get("enabled", True):
                continue
            base = p.get("baseUrl") or ""
            if not p.get("apiKey") and "127.0.0.1" not in base and "localhost" not in base:
                errors.append("%s：还没填 API Key" % p.get("name"))
                continue
            try:
                answer = self.ai_chat(p, model, messages,
                                      float(persona.get("temperature", 0.7)),
                                      event=event)
                break
            except Exception as e:
                errors.append("%s：%s" % (p.get("name"), platforms.cut(e, 100)))
                with self.lock:
                    self.stats["aiCalls"] += 1
                    self.save_stats()
        if answer is None:
            if not prov:
                reply("还没配好模型：去控制台「模型提供商」填 API Key，"
                      "再到「配置文件」选模型")
            else:
                reply("模型调用失败（" + "；".join(errors) + "），检查 Key 和网络")
                self.log("AI 回复失败：" + "；".join(errors), "ERROR")
            return replies
        hist.append({"role": "user", "content": body})
        hist.append({"role": "assistant", "content": answer})
        self.history[key] = hist[-80:]
        reply(answer)
        return replies

    # ---------------- 未来任务 ----------------
    def task_next_run(self, task, after=None):
        after = after or datetime.now()
        sch = task.get("schedule") or {}
        typ = sch.get("type", "daily")
        if typ == "once":
            try:
                t = datetime.strptime(sch.get("onceAt", ""), "%Y-%m-%d %H:%M")
            except Exception:
                return None
            return t if t > after else None
        if typ == "interval":
            minutes = max(1, int(sch.get("intervalMin") or 60))
            base = task.get("lastRunTs")
            if base:
                t = datetime.fromtimestamp(base) + timedelta(minutes=minutes)
                while t <= after:
                    t += timedelta(minutes=minutes)
                return t
            return after + timedelta(minutes=minutes)
        hh, mm = 8, 0
        m = re.match(r"(\d{1,2}):(\d{2})", sch.get("time", "08:00"))
        if m:
            hh, mm = int(m.group(1)) % 24, int(m.group(2)) % 60
        t = after.replace(hour=hh, minute=mm, second=0, microsecond=0)
        if typ == "weekly":
            weekday = int(sch.get("weekday") or 0)  # 0=周一
            delta = (weekday - t.weekday()) % 7
            t += timedelta(days=delta)
            if t <= after:
                t += timedelta(days=7)
            return t
        if t <= after:
            t += timedelta(days=1)
        return t

    def scheduler_loop(self):
        while True:
            time.sleep(5)
            if not self.running:
                continue
            now = datetime.now()
            changed = False
            for task in self.config["tasks"]:
                if not task.get("enabled"):
                    continue
                nxt = task.get("nextRunTs")
                if not nxt:
                    t = self.task_next_run(task, now)
                    task["nextRunTs"] = t.timestamp() if t else None
                    changed = True
                    continue
                if now.timestamp() >= nxt:
                    self._run_task(task)
                    t = self.task_next_run(task, now)
                    task["nextRunTs"] = t.timestamp() if t else None
                    if (task.get("schedule") or {}).get("type") == "once":
                        task["enabled"] = False
                    changed = True
            if changed:
                self.save_config()

    def _run_task(self, task):
        action = task.get("action") or {}
        task["lastRunTs"] = time.time()
        try:
            text = action.get("text", "")
            if action.get("type") == "ai":
                text = self.ai_oneshot(action.get("text", ""))
                if not text:
                    raise IOError("AI 生成失败（检查模型配置）")
            rt = self.runtimes.get(action.get("botId"))
            if not rt or not rt.connected:
                raise IOError("目标机器人没在线")
            ok = rt.send_text(action.get("target", ""), text,
                              {"group": bool(action.get("group"))})
            if not ok:
                raise IOError("发送失败，看日志")
            task["lastResult"] = "成功"
            self.log("未来任务「%s」已执行" % task.get("name"))
        except Exception as e:
            task["lastResult"] = "失败：" + platforms.cut(e, 80)
            self.log("未来任务「%s」失败：%s" % (task.get("name"), platforms.cut(e)), "ERROR")

    # ---------------- pip ----------------
    def _pip_exec(self, cmd, env, timeout, on_line=None):
        proc = subprocess.Popen(cmd, stdout=subprocess.PIPE,
                                stderr=subprocess.STDOUT, text=True,
                                env=env, bufsize=1)
        lines = []
        try:
            for line in proc.stdout:
                line = line.rstrip("\n")
                lines.append(line)
                if line.strip():
                    self.log("[pip] " + line)
                if on_line:
                    on_line(line)
            proc.wait(timeout=timeout)
        except subprocess.TimeoutExpired:
            proc.kill()
            raise
        except BaseException:
            proc.kill()
            raise
        return proc.returncode, "\n".join(lines)

    def pip_run(self, args, timeout=300, on_line=None):
        # Linux / Termux 用系统 Python 自带的 pip；缺 pip 时先 ensurepip 补一次
        env = dict(os.environ)
        env["PIP_DISABLE_PIP_VERSION_CHECK"] = "1"
        code, out = self._pip_exec([sys.executable, "-m", "pip"] + args,
                                   env, timeout, on_line)
        if code != 0 and "No module named pip" in out:
            boot = subprocess.run([sys.executable, "-m", "ensurepip",
                                   "--upgrade"], capture_output=True,
                                  text=True, timeout=timeout, env=env)
            for _bl in (boot.stdout or "").splitlines() + (boot.stderr or "").splitlines():
                if _bl.strip():
                    self.log("[pip] " + _bl)
            if boot.returncode == 0:
                code, out = self._pip_exec(
                    [sys.executable, "-m", "pip"] + args, env, timeout, on_line)
            else:
                out += ("\n（中文提示：系统 Python 没有 pip。Termux 先运行 "
                        "pkg install python-pip；Debian/Ubuntu 先运行 "
                        "sudo apt install python3-pip，再重试）")
        return code, out

    def pip_list(self):
        out = []
        if not os.path.isdir(self.pylibs_dir):
            return out
        for name in sorted(os.listdir(self.pylibs_dir)):
            if not name.endswith(".dist-info"):
                continue
            meta_path = os.path.join(self.pylibs_dir, name, "METADATA")
            pkg, version = name[:-10].rsplit("-", 1) if "-" in name[:-10] else (name[:-10], "")
            try:
                with open(meta_path, encoding="utf-8", errors="replace") as f:
                    for line in f:
                        if line.startswith("Name:"):
                            pkg = line[5:].strip()
                        elif line.startswith("Version:"):
                            version = line[8:].strip()
                        elif not line.strip():
                            break
            except Exception:
                pass
            size = 0
            record = os.path.join(self.pylibs_dir, name, "RECORD")
            try:
                with open(record, encoding="utf-8", errors="replace") as f:
                    for line in f:
                        p = os.path.join(self.pylibs_dir, line.split(",")[0])
                        if os.path.isfile(p):
                            size += os.path.getsize(p)
            except Exception:
                pass
            out.append({"name": pkg, "version": version,
                        "size": round(size / 1024 / 1024, 2)})
        return out

    def pip_uninstall(self, pkg):
        removed = False
        for name in os.listdir(self.pylibs_dir):
            if not name.endswith(".dist-info"):
                continue
            dist = name[:-10]
            dist_pkg = dist.rsplit("-", 1)[0] if "-" in dist else dist
            if dist_pkg.lower().replace("_", "-") != pkg.lower().replace("_", "-"):
                continue
            record = os.path.join(self.pylibs_dir, name, "RECORD")
            try:
                with open(record, encoding="utf-8", errors="replace") as f:
                    for line in f:
                        rel = line.split(",")[0].strip()
                        p = os.path.normpath(os.path.join(self.pylibs_dir, rel))
                        if p.startswith(self.pylibs_dir) and os.path.isfile(p):
                            os.remove(p)
            except Exception:
                pass
            shutil.rmtree(os.path.join(self.pylibs_dir, name), ignore_errors=True)
            removed = True
        # 清空目录
        for root, dirs, files in os.walk(self.pylibs_dir, topdown=False):
            for d in dirs:
                p = os.path.join(root, d)
                if not os.listdir(p):
                    os.rmdir(p)
        return removed

    # ---------------- 状态汇总（给界面，密钥脱敏） ----------------
    def public_state(self):
        cfg = json.loads(json.dumps(self.config, ensure_ascii=False))
        for bot in cfg["bots"]:
            for k in list(bot.get("cfg", {})):
                if k in SECRET_KEYS and bot["cfg"][k]:
                    bot["cfg"][k] = ""
                    bot["cfg"]["has_" + k] = True
            wx = bot.pop("wx", {}) or {}
            bot["wxLoggedIn"] = bool(wx.get("token"))
            meta = PLATFORM_META[bot["platform"]]
            bot["platLabel"], bot["letter"], bot["color"], bot["extra"] = \
                meta[1], meta[2], meta[3], meta[4]
            rt = self.runtimes.get(bot["id"])
            bot["connected"] = bool(rt and rt.connected)
            bot["status"] = rt.status if rt else ("已启用，服务未启动" if bot["enabled"]
                                                  else "未启用")
            bot["qrContent"] = getattr(rt, "qr_content", "") if rt else ""
            bot["inviteUrl"] = rt.invite_url() if rt and hasattr(rt, "invite_url") else ""
            bot["selfId"] = getattr(rt, "self_id", "") if rt else ""
        for prov in cfg["providers"]:
            prov["hasKey"] = bool(prov.pop("apiKey", ""))
        cfg["settings"].pop("adminPassHash", None)
        cfg["settings"].pop("adminSalt", None)
        cfg["settings"]["hasAdminPassword"] = bool(
            self.config["settings"].get("adminPassHash"))
        today = datetime.now().strftime("%Y-%m-%d")
        days = []
        for i in range(6, -1, -1):
            d = (datetime.now() - timedelta(days=i)).strftime("%Y-%m-%d")
            days.append({"date": d, "label": "今天" if i == 0 else
                         ["周一", "周二", "周三", "周四", "周五", "周六", "周日"]
                         [datetime.strptime(d, "%Y-%m-%d").weekday()],
                         "count": self.stats["perDay"].get(d, 0)})
        plugins = []
        for pid, meta in self.plugin_meta.items():
            plugins.append({
                "id": pid, "name": meta.get("name", pid),
                "displayName": meta.get("display_name") or meta.get("name", pid),
                "version": meta.get("version", ""), "author": meta.get("author", ""),
                "description": meta.get("description", ""),
                "permissions": meta.get("permissions") or [],
                "dependencies": meta.get("dependencies") or [],
                "requirements": meta.get("requirements") or [],
                "repo": meta.get("repo", ""),
                "format": meta.get("format", "skybot"),
                "hasPages": bool(meta.get("pages")),
                "pages": meta.get("pages") or [],
                "hasSchema": bool(meta.get("conf_schema")),
                "enabled": self.plugin_enabled(pid),
            })
        kbs = []
        for kb in self.kbs:
            kbs.append({"id": kb["id"], "name": kb["name"],
                        "docs": [{"name": d["name"], "chunks": len(d["chunks"])}
                                 for d in kb["docs"]],
                        "chunks": sum(len(d["chunks"]) for d in kb["docs"])})
        tasks = []
        for t in cfg["tasks"]:
            tt = dict(t)
            nxt = t.get("nextRunTs")
            if t.get("enabled") and not nxt:
                nt = self.task_next_run(t)
                nxt = nt.timestamp() if nt else None
            tt["nextRun"] = datetime.fromtimestamp(nxt).strftime("%m-%d %H:%M") if nxt else "—"
            tasks.append(tt)
        return {
            "version": VERSION, "running": self.running,
            "uptimeSec": int(time.time() - self.run_started) if self.running else 0,
            "config": cfg, "plugins": plugins, "kbs": kbs, "tasks": tasks,
            "stats": {
                "todayMessages": self.stats["perDay"].get(today, 0),
                "totalMessages": self.stats["totalMessages"],
                "onlineBots": sum(1 for r in self.runtimes.values() if r.connected),
                "totalBots": len(cfg["bots"]),
                "users": len(self.stats["users"]),
                "aiCalls": self.stats["aiCalls"],
                "aiOkRate": round(100 * self.stats["aiOk"] / self.stats["aiCalls"], 1)
                            if self.stats["aiCalls"] else 100,
                "tokens": self.stats["tokens"],
                "days": days, "recent": self.stats["recent"],
                "dataDir": self.data_dir,
                "dataSizeMB": round(dir_size(self.data_dir) / 1024 / 1024, 1),
                "logSizeMB": round((os.path.getsize(self.log_path)
                                    if os.path.exists(self.log_path) else 0) / 1024 / 1024, 2),
                "dataSizeGB": _gb(dir_size(self.data_dir)),
                "logSizeGB": _gb(os.path.getsize(self.log_path)
                                 if os.path.exists(self.log_path) else 0),
                "pythonVersion": sys.version.split()[0],
                **system_usage(self.data_dir),
            },
        }


def dir_size(path):
    total = 0
    for root, dirs, files in os.walk(path):
        for f in files:
            try:
                total += os.path.getsize(os.path.join(root, f))
            except Exception:
                pass
    return total



# ---------------- terminal banner (plain characters only, no image) ----------------
# Text-only SKYBOT wordmark, no mascot. The six-character artwork itself
# only appears as the web console icon (LOGO_PNG_B64 below).
LOGO_ASCII = []
WORD_ASCII = ['  ____   _  __  __   __  ____     ___    _____', ' / ___| | |/ /  \\ \\ / / | __ )   / _ \\  |_   _|', " \\___ \\ | ' /    \\ V /  |  _ \\  | | | |   | |", ' ___) | | . \\     | |   | |_) | | |_| |   | |', ' |____/  |_|\\_\\    |_|   |____/   \\___/    |_|']
# Web console icon: new six-character logo, 64x64 PNG.
LOGO_PNG_B64 = (
    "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"
)
LOGO_PNG = __import__("base64").b64decode(LOGO_PNG_B64)


def print_banner(url, data_dir):
    """Startup banner: new cloud-mascot logo + SKYBOT wordmark, English only.

    Aurora-purple / white ANSI foreground when attached to a terminal;
    no background colour blocks, no image. Plain text when piped or
    NO_COLOR is set.
    """
    color = sys.stdout.isatty() and not os.environ.get("NO_COLOR")
    purple = "\033[95m" if color else ""
    blue = "\033[94m" if color else ""
    white = "\033[97m" if color else ""
    green = "\033[92m" if color else ""
    dim = "\033[90m" if color else ""
    reset = "\033[0m" if color else ""
    lines = [purple + x + reset for x in LOGO_ASCII]
    lines += [white + x + reset for x in WORD_ASCII]
    lines.append("")
    lines.append(white + "Welcome to SkyBOT CLI!" + reset)
    lines.append(dim + "SkyBOT version:" + reset + " " + VERSION)
    lines.append(green + "[OK]" + reset + " Console ready: " + blue + url + reset)
    lines.append(green + "[OK]" + reset + " Data directory: " + data_dir)
    lines.append(dim + "SkyBOT is running. Press Ctrl+C to stop" + reset)
    try:
        print("\n".join(lines), flush=True)
    except (UnicodeEncodeError, OSError):
        enc = getattr(sys.stdout, "encoding", None) or "utf-8"
        print("\n".join(lines).encode(enc, "replace").decode(enc, "replace"),
              flush=True)


def _gb(num_bytes):
    return round(float(num_bytes) / 1024 / 1024 / 1024, 1)


def system_usage(data_dir):
    """Memory / disk usage in GB (one decimal), Linux + Termux friendly."""
    mem_total = mem_avail = 0
    try:
        info = {}
        with open("/proc/meminfo", encoding="utf-8") as f:
            for line in f:
                k, _, v = line.partition(":")
                info[k.strip()] = int(v.split()[0]) * 1024
        mem_total = info.get("MemTotal", 0)
        mem_avail = info.get("MemAvailable", info.get("MemFree", 0))
    except Exception:
        pass
    try:
        disk = shutil.disk_usage(data_dir)
        disk_total, disk_used, disk_free = disk.total, disk.used, disk.free
    except Exception:
        disk_total = disk_used = disk_free = 0
    return {
        "memoryTotalGB": _gb(mem_total),
        "memoryUsedGB": _gb(max(0, mem_total - mem_avail)),
        "memoryFreeGB": _gb(mem_avail),
        "diskTotalGB": _gb(disk_total),
        "diskUsedGB": _gb(disk_used),
        "diskFreeGB": _gb(disk_free),
    }


# ---------------- 控制台 HTTP 服务 + 启动 ----------------
def open_console(url):
    """Linux / Termux：只打印地址，不强开浏览器。

    只有用户在设置里打开「启动时自动打开控制台」时才会走到这里：
    Termux 有 termux-open-url 就用它（需装 Termux:API），桌面 Linux
    有图形界面才用 xdg-open / 默认浏览器，无头环境只打印。
    """
    print("Console: " + url, flush=True)
    opener = shutil.which("termux-open-url")
    if opener:
        try:
            subprocess.Popen([opener, url],
                             stdout=subprocess.DEVNULL,
                             stderr=subprocess.DEVNULL)
            return "termux-open-url"
        except Exception:
            pass
        return "print-only"
    if os.environ.get("DISPLAY") or os.environ.get("WAYLAND_DISPLAY"):
        try:
            if webbrowser.open(url):
                return "browser"
        except Exception:
            pass
    return "print-only"


def serve(core, port, lan):
    sys.modules.setdefault("main", sys.modules[__name__])
    from api import Api
    ui_path = os.path.join(APP_DIR, "ui.html")
    with open(ui_path, encoding="utf-8") as f:
        ui_html = f.read()
    api = Api(core, ui_html)

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, fmt, *args):
            pass

        def _send(self, code, payload, headers=None):
            if isinstance(payload, tuple) and payload and payload[0] == "__raw__":
                _, data, ctype, filename = payload
                self.send_response(code)
                self.send_header("Content-Type", ctype)
                if filename:
                    self.send_header("Content-Disposition",
                                     "attachment; filename*=UTF-8''" +
                                     urllib.parse.quote(filename))
                for k, v in (headers or {}).items():
                    self.send_header(k, v)
                self.send_header("Content-Length", str(len(data)))
                self.end_headers()
                self.wfile.write(data)
                return
            data = json.dumps(payload, ensure_ascii=False).encode("utf-8") \
                if not isinstance(payload, bytes) else payload
            self.send_response(code)
            self.send_header("Content-Type",
                             "application/json; charset=utf-8"
                             if not isinstance(payload, bytes)
                             else "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(data)))
            self.send_header("Cache-Control", "no-store")
            for k, v in (headers or {}).items():
                self.send_header(k, v)
            self.end_headers()
            self.wfile.write(data)

        def _dispatch(self, method):
            parsed = urllib.parse.urlparse(self.path)
            path = parsed.path
            query = urllib.parse.parse_qs(parsed.query)
            body = {}
            length = int(self.headers.get("Content-Length") or 0)
            if length:
                raw = self.rfile.read(length)
                try:
                    body = json.loads(raw.decode("utf-8"))
                except Exception:
                    body = {}
            if path in ("/", "/index.html"):
                if api.need_login(self):
                    self._send(200, LOGIN_HTML.encode("utf-8"))
                else:
                    self._send(200, ui_html.encode("utf-8"))
                return
            if path in ("/favicon.ico", "/logo.png"):
                self._send(200, ("__raw__", LOGO_PNG, "image/png", None))
                return
            result = api.handle(self, method, path, query, body)
            self._send(result[0], result[1], result[2] if len(result) > 2 else None)

        def do_GET(self):
            self._dispatch("GET")

        def do_POST(self):
            self._dispatch("POST")

    host = "0.0.0.0" if lan else "127.0.0.1"
    last_err = None
    if port in LEGACY_CONSOLE_PORTS:
        port = DEFAULT_PORT
    for p in range(port, port + 10):
        if p in LEGACY_CONSOLE_PORTS:
            continue
        try:
            server = ThreadingHTTPServer((host, p), Handler)
            return server, p
        except OSError as e:
            last_err = e
    raise IOError("控制台端口 %d-%d 都被占用：%s" % (port, port + 9, last_err))


LOGIN_HTML = """<!DOCTYPE html><html lang="zh-CN"><head><meta charset="utf-8">
<title>SkyBOT 登录</title><link rel="icon" type="image/png" href="/logo.png"><style>body{font-family:"Microsoft YaHei",sans-serif;
background:linear-gradient(160deg,#e9f3fe,#dcecfb);display:grid;place-items:center;
height:100vh;margin:0}.card{background:#fff;border-radius:16px;padding:32px;width:320px;
box-shadow:0 8px 28px rgba(47,140,255,.15)}h1{font-size:20px;color:#16324f}
input{width:100%;padding:10px;border:1px solid #d7e6f5;border-radius:10px;box-sizing:border-box}
button{width:100%;margin-top:14px;padding:11px;border:none;border-radius:11px;color:#fff;
background:linear-gradient(90deg,#2f8cff,#57b6ff);font-weight:600;cursor:pointer}
#err{color:#ef5b6b;font-size:13px;margin-top:10px}</style></head><body>
<div class="card"><img src="/logo.png" alt="SkyBOT" style="width:72px;height:72px;border-radius:18px;display:block;margin:0 auto 10px"><h1 style="text-align:center">SkyBOT 控制台</h1><p style="color:#6b87a3;font-size:13px">
用户名固定 skybot，初始密码看终端日志，登录后请改密码</p><input id="user" placeholder="用户名" value="skybot" style="margin-bottom:10px"><input id="pw" type="password" placeholder="密码"
onkeydown="if(event.key==='Enter')go()"><button onclick="go()">登录</button>
<div id="err"></div></div><script>
async function go(){const r=await fetch('/api/login',{method:'POST',
headers:{'Content-Type':'application/json','X-Skybot':'1'},
body:JSON.stringify({username:document.getElementById('user').value,password:document.getElementById('pw').value})});
if(r.ok)location.reload();else document.getElementById('err').textContent='用户名或密码不对';}
</script></body></html>"""


def already_running(port):
    try:
        code, raw = platforms.http_req(
            "GET", "http://127.0.0.1:%d/api/ping" % port, timeout=2)
        return code == 200 and b'"skybot"' in raw
    except Exception:
        return False


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--data-dir", default=os.environ.get("SKYBOT_DATA_DIR", ""))
    ap.add_argument("--port", type=int, default=0)
    ap.add_argument("--no-browser", action="store_true")
    args = ap.parse_args()
    # 数据目录默认与程序同目录：<安装目录>/skybot-data
    # （app/ 的上一级就是安装目录；--data-dir / SKYBOT_DATA_DIR 可改）
    install_dir = os.path.dirname(APP_DIR) \
        if os.path.basename(APP_DIR) == "app" else APP_DIR
    data_dir = args.data_dir or os.path.join(install_dir, "skybot-data")
    data_dir = os.path.abspath(data_dir)
    core = Core(data_dir)
    settings = core.config["settings"]
    port = args.port or int(settings.get("port") or DEFAULT_PORT)
    if port in LEGACY_CONSOLE_PORTS:
        port = DEFAULT_PORT
    if already_running(port):
        url = "http://127.0.0.1:%d/" % port
        print("SkyBOT is already running. Console: " + url, flush=True)
        core.log("SkyBOT is already running. Console: " + url)
        if not args.no_browser and settings.get("openBrowser"):
            open_console(url)
        return
    server, real_port = serve(core, port, bool(settings.get("lan")))
    url = "http://127.0.0.1:%d/" % real_port
    print_banner(url, data_dir)
    core.log("SkyBOT %s console started: %s (data directory %s)" % (VERSION, url, data_dir))
    if core.initial_password:
        print("=" * 56, flush=True)
        print("SkyBOT 初始登录账号（首次登录后请改密码）", flush=True)
        print("  用户名: skybot", flush=True)
        print("  初始密码: " + core.initial_password, flush=True)
        print("=" * 56, flush=True)
        core.log("初始登录账号 skybot，初始密码见终端（首次登录后请改密码）")
    threading.Thread(target=core.scheduler_loop, daemon=True).start()
    # 跟 AstrBot 一样：终端启动后全部启动，网页不再单独启停全局
    core.start_all()
    core.log("终端启动完成，全部已启用机器人自动连接（网页只看状态和配置）")
    if not args.no_browser and settings.get("openBrowser"):
        threading.Timer(0.6, lambda: open_console(url)).start()
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        core.stop_all()


if __name__ == "__main__":
    main()
