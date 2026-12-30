# -*- coding: utf-8 -*-
"""SkyBOT 本机控制台 HTTP 接口。仅本机默认；局域网模式要管理员密码。"""
import base64
import copy
import hashlib
import io
import json
import os
import re
import secrets
import shutil
import sys
import subprocess
import tarfile
import threading
import time
import urllib.parse
import urllib.request
import zipfile
from datetime import datetime

import astrbot_compat as acompat
import astrbot_io
import platforms
from main import (ASTRBOT_PORTS, DEFAULT_PORT, LEGACY_CONSOLE_PORTS,
                  PLATFORM_META, VERSION, allocate_onebot_port, uid)

try:
    import qrcodegen
except Exception:
    qrcodegen = None


def qr_svg(content):
    if not qrcodegen or not content:
        return ""
    qr = qrcodegen.QrCode.encode_text(content, qrcodegen.QrCode.Ecc.MEDIUM)
    size = qr.get_size()
    border = 2
    dim = size + border * 2
    parts = []
    for y in range(size):
        for x in range(size):
            if qr.get_module(x, y):
                parts.append("M%d,%dh1v1h-1z" % (x + border, y + border))
    return ('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 %d %d" '
            'width="220" height="220"><rect width="100%%" height="100%%" fill="#fff"/>'
            '<path d="%s" fill="#000"/></svg>' % (dim, dim, "".join(parts)))


def extract_text(name, data):
    ext = os.path.splitext(name)[1].lower()
    if ext in (".txt", ".md", ".csv", ".json", ".log", ".text"):
        return data.decode("utf-8", "replace")
    if ext == ".docx":
        with zipfile.ZipFile(io.BytesIO(data)) as z:
            xml = z.read("word/document.xml").decode("utf-8", "replace")
        xml = re.sub(r"</w:p>", "\n", xml)
        return re.sub(r"<[^>]+>", "", xml)
    raise IOError("暂时只支持 txt / md / csv / json / docx，PDF 请先转成文本再上传")


def chunk_text(text, size=600, overlap=80):
    text = re.sub(r"\n{3,}", "\n\n", text.strip())
    chunks, i = [], 0
    while i < len(text):
        chunks.append(text[i:i + size])
        i += size - overlap
    return [c for c in chunks if c.strip()]



UPDATE_ATOM_URL = os.environ.get(
    "SKYBOT_UPDATE_ATOM_URL",
    "https://github.com/youran717/skybot/releases.atom")
# 只有显式设置 SKYBOT_UPDATE_API_URL（测试 mock）才走 JSON 接口；
# 正式检查更新走 releases.atom 订阅，不吃 api.github.com 未认证限流。
UPDATE_API_URL = os.environ.get("SKYBOT_UPDATE_API_URL", "")


def _ver_tuple(v):
    return tuple(int(x) for x in re.findall(r"\d+", str(v))[:3]) or (0,)


def friendly_update_error(e):
    """更新报错只给简洁中文，不把英文原文/限流细节甩给用户。"""
    m = str(e).lower()
    if "403" in m or "rate limit" in m or "429" in m:
        return "检查更新失败，网络繁忙，稍后再试。"
    if "timed out" in m or "timeout" in m:
        return "检查更新失败，连接超时，检查网络后重试。"
    return "检查更新失败，检查网络后重试。"


def parse_releases_atom(text):
    """解析 GitHub releases.atom，取最新一条，返回与 Release JSON
    兼容的 dict（tag_name/name/html_url/published_at/assets）。
    atom 没有附件列表，assets 留空，由 pick_*_asset 按标签拼下载地址。"""
    import xml.etree.ElementTree as ET
    root = ET.fromstring(text)
    ns = {"a": "http://www.w3.org/2005/Atom"}
    entry = root.find("a:entry", ns)
    if entry is None:
        raise IOError("no release")
    title = (entry.findtext("a:title", "", ns) or "").strip()
    updated = (entry.findtext("a:updated", "", ns) or "").strip()
    link = ""
    for ln in entry.findall("a:link", ns):
        if ln.get("rel") in (None, "alternate"):
            link = ln.get("href") or ""
            break
    m = re.search(r"/releases/tag/([^/\s]+)", link)
    tag = urllib.parse.unquote(m.group(1)) if m else ""
    if not tag:
        m = re.search(r"(v\d+\.\d+\.\d+[^\s]*)", title)
        tag = m.group(1) if m else ""
    if not tag:
        raise IOError("no tag")
    return {"tag_name": tag, "name": title, "html_url": link,
            "published_at": updated, "assets": []}


def pick_linux_asset(release):
    """从 GitHub Release 里挑 Linux 包（skybot-linux-*.tar.gz）。"""
    best = None
    for a in release.get("assets") or []:
        name = a.get("name") or ""
        low = name.lower()
        if "linux" in low and (low.endswith(".tar.gz") or low.endswith(".tgz")):
            digest = a.get("digest") or ""
            sha = digest.split(":", 1)[1].strip().lower() \
                if digest.lower().startswith("sha256:") else ""
            cand = {"name": name, "size": int(a.get("size") or 0),
                    "sizeMB": round(int(a.get("size") or 0) / 1024 / 1024, 4),
                    "sha256": sha,
                    "url": a.get("browser_download_url") or ""}
            if best is None or cand["size"] > best["size"]:
                best = cand
    if best is None and release.get("tag_name"):
        # atom 来源没有附件列表：按发布命名约定拼官方下载地址，
        # 大小/校验值未知，下载时以响应头为准、不校验 sha256。
        tag = release["tag_name"]
        ver = tag[1:] if tag.startswith("v") else tag
        name = "skybot-linux-%s.tar.gz" % ver
        best = {"name": name, "size": 0, "sizeMB": 0, "sha256": "",
                "url": "https://github.com/youran717/skybot/releases"
                       "/download/%s/%s" % (tag, name)}
    return best



def _market_icon(r, repo="", author=""):
    """市场条目图片：优先索引自带 icon/logo/cover/avatar 等字段，
    没有就按 GitHub 仓库推导 logo.png，再退作者头像。"""
    owner = r.get("owner") if isinstance(r.get("owner"), dict) else {}
    img = ""
    for k in ("icon", "logo", "cover", "image", "thumbnail",
              "avatar", "avatar_url", "author_avatar", "owner_avatar"):
        v = r.get(k)
        if isinstance(v, str) and v.strip():
            img = v.strip(); break
    avatar = (owner.get("avatar_url") or r.get("author_avatar")
              or r.get("avatar_url") or "")
    m = re.search(r"github\.com[/:]([\w.-]+)/([\w.-]+?)(?:\.git)?(?:[/?#]|$)",
                  repo or "")
    if not img and m:
        img = ("https://raw.githubusercontent.com/%s/%s/HEAD/logo.png"
               % (m.group(1), m.group(2)))
    if not avatar and (author or m):
        avatar = "https://github.com/%s.png?size=96" % (
            m.group(1) if m else author)
    return img, avatar


def parse_astrbot_market(resp):
    """解析 AstrBot 市场索引，兼容三种形态：
    官方规范的 {$meta, "作者/插件名": {author,name,display_name,desc,
    version,repo,stars,download_url,...}} 字典、旧版列表、
    {plugins: [...]} / {data: [...]} 包裹。返回统一字段并按星标降序。
    """
    records = []
    if isinstance(resp, dict):
        inner = resp.get("plugins") or resp.get("data") or resp.get("items")
        if isinstance(inner, list):
            records = [(str(r.get("name") or ""), r) for r in inner
                       if isinstance(r, dict)]
        elif isinstance(inner, dict):
            records = list(inner.items())
        else:
            records = [(k, v) for k, v in resp.items()
                       if k != "$meta" and isinstance(v, dict)]
    elif isinstance(resp, list):
        records = [(str(r.get("name") or ""), r) for r in resp
                   if isinstance(r, dict)]
    items = []
    for key, r in records:
        repo = (r.get("repo") or r.get("url") or r.get("repository")
                or "").strip()
        download = (r.get("download_url") or r.get("downloadUrl")
                    or "").strip()
        name = (r.get("name") or key.rsplit("/", 1)[-1]).strip()
        if not name or not (repo or download):
            continue
        try:
            stars = int(r.get("stars") or r.get("stargazers_count") or 0)
        except Exception:
            stars = 0
        items.append({
            "id": key or name, "name": name,
            "displayName": r.get("display_name") or r.get("displayName")
                           or name,
            "format": "astrbot",
            "description": r.get("desc") or r.get("description")
                           or r.get("short_desc") or "",
            "author": r.get("author") or (key.split("/")[0]
                                          if "/" in key else ""),
            "version": str(r.get("version") or ""),
            "repo": repo, "downloadUrl": download,
            "stars": stars,
            "updatedAt": r.get("updated_at") or r.get("updatedAt") or "",
            "tags": r.get("tags") or [],
        })
        items[-1]["icon"], items[-1]["avatar"] = _market_icon(
            r, repo, items[-1]["author"])
    items.sort(key=lambda it: (-it["stars"], it["name"].lower()))
    return items


class Api:
    def __init__(self, core, ui_html):
        self.core = core
        self.ui_html = ui_html
        self._market_cache = {}  # source -> (ts, result)
        self._install_jobs = {}
        self._install_lock = threading.Lock()
        self._update_lock = threading.Lock()
        self._update = {"status": "idle", "downloaded": 0, "total": 0,
                        "percent": 0, "speedMBps": 0, "file": "",
                        "path": "", "sha256": "", "expectedSha256": "",
                        "verified": False, "version": "", "message": ""}

    # ---------- 鉴权 ----------
    def need_login(self, handler):
        # AstrBot 式：控制台一律先登录（固定用户名 skybot），长会话 30 天
        s = self.core.config["settings"]
        if not s.get("adminPassHash"):
            return False
        cookie = handler.headers.get("Cookie", "")
        m = re.search(r"skybot_session=([A-Za-z0-9_-]+)", cookie)
        if not m:
            return True
        expiry = self.core.sessions.get(m.group(1), 0)
        return not (isinstance(expiry, (int, float)) and expiry > time.time())

    def login(self, username, password):
        s = self.core.config["settings"]
        if (username or "").strip() != "skybot":
            return None
        h = hashlib.sha256((s.get("adminSalt", "") + password).encode()).hexdigest()
        if s.get("adminPassHash") and secrets.compare_digest(h, s["adminPassHash"]):
            token = secrets.token_urlsafe(32)
            self.core.sessions[token] = time.time() + 30 * 24 * 3600
            self.core.save_sessions()
            return token
        return None

    # ---------- 路由 ----------
    def handle(self, handler, method, path, query, body):
        core = self.core
        if path == "/api/ping":
            return 200, {"app": "skybot", "version": VERSION}
        if path == "/api/login" and method == "POST":
            token = self.login(body.get("username", "skybot"),
                               body.get("password", ""))
            if token:
                return 200, {"ok": True,
                             "mustChangePassword": bool(
                                 core.config["settings"].get(
                                     "mustChangePassword"))}, {
                    "Set-Cookie": "skybot_session=%s; Path=/; HttpOnly; "
                                  "Max-Age=2592000; SameSite=Lax" % token}
            return 401, {"error": "用户名或密码不对（用户名固定 skybot，"
                                  "初始密码看终端日志）"}
        if path == "/api/logout" and method == "POST":
            cookie = handler.headers.get("Cookie", "")
            m = re.search(r"skybot_session=([A-Za-z0-9_-]+)", cookie)
            if m:
                core.sessions.pop(m.group(1), None)
                core.save_sessions()
            return 200, {"ok": True}, {
                "Set-Cookie": "skybot_session=; Path=/; HttpOnly; Max-Age=0"}
        if self.need_login(handler):
            return 401, {"error": "需要管理员密码登录", "needLogin": True}
        if method == "POST" and handler.headers.get("X-Skybot") != "1":
            return 403, {"error": "请求来源不对"}

        cfg = core.config
        try:
            if path == "/api/state":
                return 200, core.public_state()
            if path == "/api/run" and method == "POST":
                # 0.5.2 起跟 AstrBot 一样终端启动即全部启动，
                # 网页不再单独启动/关闭全局；此接口只回状态，不停机器人。
                return 200, {"ok": True, "running": core.running,
                             "note": "终端启动后全部自动连接，网页不能单独启停全局"}
            if path == "/api/quit" and method == "POST":
                core.stop_all()
                core.log("用户从控制台退出 SkyBOT")
                threading.Timer(0.5, lambda: os._exit(0)).start()
                return 200, {"ok": True}
            if path == "/api/logs":
                level = query.get("level", [""])[0]
                q = query.get("q", [""])[0].lower()
                rows = [l for l in core.logs
                        if (not level or l["level"] == level)
                        and (not q or q in l["text"].lower())]
                return 200, {"logs": rows[-400:]}
            if path == "/api/logs/export":
                text = ""
                if os.path.exists(core.log_path):
                    with open(core.log_path, encoding="utf-8", errors="replace") as f:
                        text = f.read()
                return 200, ("__raw__", text.encode(), "text/plain; charset=utf-8",
                             "skybot-log.txt")
            if path == "/api/qr":
                return 200, {"svg": qr_svg(query.get("content", [""])[0])}

            # ---------- 机器人 ----------
            if path == "/api/bots/save" and method == "POST":
                bot = body.get("bot") or {}
                existing = core.find_bot(bot.get("id", ""))
                try:
                    _console_port = int(cfg["settings"].get("port")
                                        or DEFAULT_PORT)
                except Exception:
                    _console_port = DEFAULT_PORT
                # 手填 QQ 端口先拦截再改配置，拦截时不污染旧配置
                _plat = existing.get("platform") if existing \
                    else bot.get("platform")
                _incoming_port = (bot.get("cfg") or {}).get("onebotPort")
                if _plat == "qq" and _incoming_port not in (None, ""):
                    try:
                        _p = int(_incoming_port)
                    except Exception:
                        return 400, {"error": "WS端口要填数字，例如 7494"
                                              "（中文提示）"}
                    _others = set()
                    for _b in cfg["bots"]:
                        if _b.get("platform") == "qq" and _b is not existing:
                            try:
                                _others.add(int((_b.get("cfg") or {})
                                                .get("onebotPort") or 0))
                            except Exception:
                                pass
                    if _p in ASTRBOT_PORTS or _p == DEFAULT_PORT \
                            or _p == _console_port or _p in _others:
                        return 400, {"error": "WS端口 %d 和 AstrBot/"
                                              "SkyBOT控制台/其他QQ机器人撞了，"
                                              "换 7494 起的端口（中文提示）" % _p}
                if existing:
                    old_cfg = existing.get("cfg", {})
                    for k, v in (bot.get("cfg") or {}).items():
                        if k.startswith("has_"):
                            continue
                        if k in ("token", "appSecret", "onebotToken") and v == "" \
                                and old_cfg.get(k):
                            continue  # 空 = 不改密钥
                        old_cfg[k] = v
                    existing["cfg"] = old_cfg
                    existing["name"] = bot.get("name") or existing["name"]
                    existing["enabled"] = bool(bot.get("enabled"))
                    existing["profileId"] = bot.get("profileId") or existing["profileId"]
                    target = existing
                else:
                    plat = bot.get("platform")
                    if plat not in PLATFORM_META:
                        return 400, {"error": "平台不对"}
                    target = {"id": uid("bot_"), "platform": plat,
                              "name": bot.get("name") or PLATFORM_META[plat][0],
                              "enabled": bool(bot.get("enabled", True)),
                              "profileId": bot.get("profileId") or "profile_default",
                              "cfg": {k: v for k, v in (bot.get("cfg") or {}).items()
                                      if not k.startswith("has_")},
                              "wx": {}}
                    if plat == "qq" and not target["cfg"].get("onebotPort"):
                        used = []
                        for b in cfg["bots"]:
                            if b["platform"] == "qq":
                                try:
                                    used.append(int(b["cfg"].get("onebotPort")
                                                    or 0))
                                except Exception:
                                    pass
                        # 从 7493 起找空位，避开控制台后首个是 7494
                        target["cfg"]["onebotPort"] = allocate_onebot_port(
                            used, console_port=_console_port)
                        target["cfg"].setdefault("onebotReverse", True)
                    cfg["bots"].append(target)
                if target.get("platform") == "qq":
                    try:
                        _p = int(target["cfg"].get("onebotPort") or 0)
                    except Exception:
                        _p = 0
                    _others = set()
                    for _b in cfg["bots"]:
                        if _b.get("platform") == "qq" and _b is not target:
                            try:
                                _others.add(int((_b.get("cfg") or {})
                                                .get("onebotPort") or 0))
                            except Exception:
                                pass
                    if not _p or _p in ASTRBOT_PORTS \
                            or _p == DEFAULT_PORT or _p == _console_port \
                            or _p in _others:
                        # 手填撞口已在上面拦截；这里只兜底旧配置残留
                        _p = allocate_onebot_port(
                            _others, console_port=_console_port)
                    target["cfg"]["onebotPort"] = _p
                core.save_config()
                core.restart_bot(target["id"])
                core.log("机器人配置已保存：%s" % target["name"])
                return 200, {"ok": True, "id": target["id"]}
            if path == "/api/bots/delete" and method == "POST":
                bot = core.find_bot(body.get("id", ""))
                if not bot:
                    return 404, {"error": "机器人不存在"}
                rt = core.runtimes.pop(bot["id"], None)
                if rt:
                    rt.stop()
                cfg["bots"] = [b for b in cfg["bots"] if b["id"] != bot["id"]]
                core.save_config()
                return 200, {"ok": True}
            if path == "/api/bots/wechat-connect" and method == "POST":
                bot = core.find_bot(body.get("id", ""))
                if not bot or bot["platform"] != "wechat":
                    return 404, {"error": "微信机器人不存在"}
                if not core.running:
                    core.start_all()
                bot["enabled"] = True
                core.save_config()
                rt = core.runtimes.get(bot["id"])
                if not rt or not isinstance(rt, platforms.WeixinBot):
                    rt = core._start_bot(bot)
                rt.connect_qr()
                return 200, {"ok": True}
            if path == "/api/bots/wechat-verify" and method == "POST":
                rt = core.runtimes.get(body.get("id", ""))
                if rt and hasattr(rt, "submit_verify"):
                    rt.submit_verify(body.get("code", ""))
                    return 200, {"ok": True}
                return 400, {"error": "微信连接流程没在跑"}
            if path == "/api/bots/wechat-disconnect" and method == "POST":
                bot = core.find_bot(body.get("id", ""))
                rt = core.runtimes.get(body.get("id", ""))
                if rt and hasattr(rt, "disconnect"):
                    rt.disconnect()
                elif bot:
                    bot["wx"] = {}
                    core.save_config()
                return 200, {"ok": True}
            if path == "/api/bots/send-test" and method == "POST":
                rt = core.runtimes.get(body.get("id", ""))
                if not rt or not rt.connected:
                    return 400, {"error": "机器人没在线"}
                ok = rt.send_text(body.get("target", ""), body.get("text", "SkyBOT 测试消息"),
                                  {"group": bool(body.get("group"))})
                return 200, {"ok": ok}

            # ---------- 提供商 ----------
            if path == "/api/providers/save" and method == "POST":
                prov = body.get("provider") or {}
                existing = core.provider_by_id(prov.get("id", ""))
                models = prov.get("models") or []
                if isinstance(models, str):
                    models = [m.strip() for m in re.split(r"[,，\n]", models) if m.strip()]
                if existing:
                    existing.update({"name": prov.get("name") or existing["name"],
                                     "type": prov.get("type") or existing["type"],
                                     "baseUrl": prov.get("baseUrl", ""),
                                     "models": models,
                                     "enabled": bool(prov.get("enabled", True))})
                    if prov.get("apiKey"):
                        existing["apiKey"] = prov["apiKey"]
                    target = existing
                else:
                    target = {"id": uid("prov_"), "name": prov.get("name") or "未命名提供商",
                              "type": prov.get("type") or "chat",
                              "baseUrl": prov.get("baseUrl", ""),
                              "apiKey": prov.get("apiKey", ""), "models": models,
                              "enabled": bool(prov.get("enabled", True))}
                    cfg["providers"].append(target)
                core.save_config()
                return 200, {"ok": True, "id": target["id"]}
            if path == "/api/providers/delete" and method == "POST":
                cfg["providers"] = [p for p in cfg["providers"]
                                    if p["id"] != body.get("id")]
                core.save_config()
                return 200, {"ok": True}
            if path == "/api/providers/models" and method == "POST":
                prov = core.provider_by_id(body.get("id", ""))
                if not prov:
                    # 用表单里还没保存的地址/Key 试
                    prov = {"baseUrl": body.get("baseUrl", ""),
                            "apiKey": body.get("apiKey", "")}
                models = core.fetch_models(prov)
                if body.get("id") and core.provider_by_id(body["id"]):
                    core.provider_by_id(body["id"])["models"] = models
                    core.save_config()
                return 200, {"models": models}
            if path == "/api/providers/test" and method == "POST":
                prov = core.provider_by_id(body.get("id", ""))
                if not prov:
                    return 404, {"error": "提供商不存在"}
                model = body.get("model") or (prov["models"][0] if prov["models"] else "")
                t0 = time.time()
                text = core.ai_chat(prov, model,
                                    [{"role": "user", "content": "只回复两个字：在的"}])
                return 200, {"ok": True, "reply": text,
                             "seconds": round(time.time() - t0, 2)}

            # ---------- 配置文件 / 人格 ----------
            if path == "/api/profiles/save" and method == "POST":
                prof = body.get("profile") or {}
                existing = next((p for p in cfg["profiles"] if p["id"] == prof.get("id")), None)
                if existing:
                    existing.update({k: v for k, v in prof.items() if k != "id"})
                    target = existing
                else:
                    target = dict(cfg["profiles"][0]) if cfg["profiles"] else {}
                    target.update(prof)
                    target["id"] = uid("profile_")
                    target.setdefault("name", "未命名配置")
                    cfg["profiles"].append(target)
                core.save_config()
                return 200, {"ok": True, "id": target["id"]}
            if path == "/api/profiles/delete" and method == "POST":
                if len(cfg["profiles"]) <= 1:
                    return 400, {"error": "至少保留一个配置文件"}
                cfg["profiles"] = [p for p in cfg["profiles"] if p["id"] != body.get("id")]
                core.save_config()
                return 200, {"ok": True}
            if path == "/api/personas/save" and method == "POST":
                per = body.get("persona") or {}
                existing = next((p for p in cfg["personas"] if p["id"] == per.get("id")), None)
                if existing:
                    existing.update({k: v for k, v in per.items() if k != "id"})
                    target = existing
                else:
                    target = {"id": uid("persona_"), "name": per.get("name") or "未命名人格",
                              "prompt": per.get("prompt", ""), "opening": per.get("opening", ""),
                              "temperature": per.get("temperature", 0.7),
                              "examples": per.get("examples", "")}
                    cfg["personas"].append(target)
                core.save_config()
                return 200, {"ok": True, "id": target["id"]}
            if path == "/api/personas/delete" and method == "POST":
                if len(cfg["personas"]) <= 1:
                    return 400, {"error": "至少保留一个人格"}
                cfg["personas"] = [p for p in cfg["personas"] if p["id"] != body.get("id")]
                core.save_config()
                return 200, {"ok": True}
            if path == "/api/chat-test" and method == "POST":
                prof = next((p for p in cfg["profiles"]
                             if p["id"] == body.get("profileId")), cfg["profiles"][0])
                persona = core.persona_by_id(body.get("personaId") or prof.get("personaId")) or {}
                prov = core.provider_by_id(prof.get("providerId"))
                if not prov:
                    return 400, {"error": "还没配好模型提供商"}
                messages = []
                if persona.get("prompt"):
                    messages.append({"role": "system", "content": persona["prompt"]})
                messages.append({"role": "user", "content": body.get("text", "你好")})
                text = core.ai_chat(prov, prof.get("model"), messages,
                                    float(persona.get("temperature", 0.7)))
                return 200, {"reply": text}
            if path == "/api/simulate" and method == "POST":
                # 本机模拟一条消息走完整管线（试聊/自检用，不发到任何平台）
                bot = core.find_bot(body.get("botId", "")) or (cfg["bots"][0] if cfg["bots"] else None)
                if not bot:
                    return 400, {"error": "没有机器人"}
                rt = core.runtimes.get(bot["id"]) or platforms.BOT_CLASSES[bot["platform"]](core, bot)
                collector = []
                replies = core._handle(rt, {
                    "platform": bot["platform"], "group": bool(body.get("group")),
                    "chat_id": "simulate", "user_id": "simulate", "msg_id": "",
                    "text": body.get("text", ""), "mentioned": True,
                    "kind": "text", "extra": {}}, reply_collector=collector)
                return 200, {"replies": replies}

            # ---------- 知识库 ----------
            if path == "/api/kb/save" and method == "POST":
                kb = next((k for k in core.kbs if k["id"] == body.get("id")), None)
                if kb:
                    kb["name"] = body.get("name") or kb["name"]
                else:
                    kb = {"id": uid("kb_"), "name": body.get("name") or "未命名知识库",
                          "docs": []}
                    core.kbs.append(kb)
                core.save_kbs()
                return 200, {"ok": True, "id": kb["id"]}
            if path == "/api/kb/delete" and method == "POST":
                core.kbs = [k for k in core.kbs if k["id"] != body.get("id")]
                core.save_kbs()
                return 200, {"ok": True}
            if path == "/api/kb/upload" and method == "POST":
                kb = next((k for k in core.kbs if k["id"] == body.get("kbId")), None)
                if not kb:
                    return 404, {"error": "知识库不存在"}
                data = base64.b64decode(body.get("dataBase64", ""))
                text = extract_text(body.get("name", "doc.txt"), data)
                chunks = [{"text": c} for c in chunk_text(text)]
                embed_prov = next((p for p in cfg["providers"]
                                   if p.get("type") == "embed" and p.get("enabled")
                                   and p.get("models")), None)
                if embed_prov and chunks:
                    try:
                        vecs = []
                        for i in range(0, len(chunks), 32):
                            vecs += core.embed_texts(
                                embed_prov, embed_prov["models"][0],
                                [c["text"] for c in chunks[i:i + 32]])
                        for c, v in zip(chunks, vecs):
                            c["vec"] = v
                    except Exception as e:
                        core.log("知识库向量化失败，先用关键词检索：" + platforms.cut(e), "WARN")
                kb["docs"] = [d for d in kb["docs"] if d["name"] != body.get("name")]
                kb["docs"].append({"name": body.get("name", "doc"), "chunks": chunks})
                core.save_kbs()
                core.log("知识库「%s」已加入文档 %s（%d 个片段）"
                         % (kb["name"], body.get("name"), len(chunks)))
                return 200, {"ok": True, "chunks": len(chunks)}
            if path == "/api/kb/search" and method == "POST":
                return 200, {"results": core.kb_search(body.get("query", ""), 5)}

            # ---------- 未来任务 ----------
            if path == "/api/tasks/save" and method == "POST":
                task = body.get("task") or {}
                existing = next((t for t in cfg["tasks"] if t["id"] == task.get("id")), None)
                if existing:
                    existing.update({k: v for k, v in task.items()
                                     if k not in ("id", "nextRun")})
                    target = existing
                else:
                    target = dict(task)
                    target["id"] = uid("task_")
                    target.setdefault("enabled", True)
                    cfg["tasks"].append(target)
                target.pop("nextRun", None)
                nxt = core.task_next_run(target)
                target["nextRunTs"] = nxt.timestamp() if nxt else None
                core.save_config()
                return 200, {"ok": True, "id": target["id"]}
            if path == "/api/tasks/delete" and method == "POST":
                cfg["tasks"] = [t for t in cfg["tasks"] if t["id"] != body.get("id")]
                core.save_config()
                return 200, {"ok": True}
            if path == "/api/tasks/parse" and method == "POST":
                return 200, {"task": parse_task_text(body.get("text", ""))}
            if path == "/api/tasks/run-now" and method == "POST":
                task = next((t for t in cfg["tasks"] if t["id"] == body.get("id")), None)
                if not task:
                    return 404, {"error": "任务不存在"}
                core._run_task(task)
                core.save_config()
                return 200, {"ok": True, "result": task.get("lastResult")}

            # ---------- 插件 ----------
            if path == "/api/plugins/toggle" and method == "POST":
                entry = cfg["plugins"].setdefault(body.get("id"),
                                                   {"enabled": True, "config": {}})
                entry["enabled"] = bool(body.get("enabled"))
                core.save_config()
                core.load_plugins()
                return 200, {"ok": True}
            if path == "/api/plugins/delete" and method == "POST":
                meta = core.plugin_meta.get(body.get("id"))
                if not meta:
                    return 404, {"error": "插件不存在"}
                shutil.rmtree(meta["_dir"], ignore_errors=True)
                cfg["plugins"].pop(body.get("id"), None)
                core.save_config()
                core.load_plugins()
                return 200, {"ok": True}
            if path == "/api/plugins/install-zip" and method == "POST":
                data = base64.b64decode(body.get("dataBase64", ""))
                if body.get("async"):
                    job_id = self._job_start(
                        "本地插件包",
                        lambda prog: self._install_plugin_zip(data, prog))
                    return 200, {"ok": True, "jobId": job_id}
                return 200, self._install_plugin_zip(data)
            if path in ("/api/plugins/install-github", "/api/plugins/install-link") \
                    and method == "POST":
                # 市场安装和填链接导入共用这条路：仓库地址或 zip 链接
                link = body.get("repo") or body.get("url") or body.get("link") or ""
                if body.get("async"):
                    job_id = self._job_start(
                        "插件下载安装",
                        lambda prog: self._install_plugin_link(link, prog))
                    return 200, {"ok": True, "jobId": job_id}
                return 200, self._install_plugin_link(link)
            if path == "/api/plugins/install-cancel" and method == "POST":
                job = self._install_jobs.get(body.get("id", ""))
                if not job:
                    return 404, {"error": "安装任务不存在（可能已过期）"}
                with self._install_lock:
                    if job["status"] == "running":
                        job["cancel"] = True
                        job["stage"] = "正在取消…"
                        job["logs"].append("用户取消安装")
                core.log("插件安装已取消（用户点取消按钮）", "WARN")
                return 200, {"ok": True}
            if path.startswith("/api/plugins/web/"):
                rest = path[len("/api/plugins/web/"):]
                pid, _, endpoint = rest.partition("/")
                import pluginapi as _papi
                files = {}
                if isinstance(body, dict) and body.get("__upload__"):
                    import base64 as _b64
                    files["file"] = _papi.PluginUploadFile(
                        body.get("filename", ""),
                        _b64.b64decode(body.get("__upload__", "")),
                        body.get("contentType", ""))
                    body = body.get("body") or {}
                q = {k: v[0] for k, v in query.items()}
                code, data, ctype, fname = _papi.dispatch_web_api(
                    core, pid, method, endpoint, q, body, files)
                if isinstance(data, (bytes, bytearray)):
                    return code, ("__raw__", bytes(data), ctype, fname)
                return code, data
            if path == "/api/plugins/install-progress":
                job = self._install_jobs.get(query.get("id", [""])[0])
                if not job:
                    return 404, {"error": "安装任务不存在（可能已过期）"}
                with self._install_lock:
                    out = {k: v for k, v in job.items()
                           if not k.startswith("_")}
                    return 200, dict(out, logs=list(job["logs"]))
            if path == "/api/plugins/market":
                source = (query.get("source", ["skybot"])[0] or "skybot").lower()
                q = (query.get("q", [""])[0] or "").strip()
                try:
                    limit = max(1, min(200, int(query.get("limit", ["60"])[0])))
                except Exception:
                    limit = 60
                return 200, self._plugin_market(source, q, limit)
            if path == "/api/plugins/config" and method == "GET":
                pid = query.get("id", [""])[0]
                meta = core.plugin_meta.get(pid)
                if not meta:
                    core.scan_plugins()
                    meta = core.plugin_meta.get(pid)
                if not meta:
                    return 404, {"error": "插件不存在"}
                return 200, {"id": pid, "name": meta.get("name", pid),
                             "format": meta.get("format", "skybot"),
                             "schema": meta.get("conf_schema") or {},
                             "config": core.plugin_config_merged(pid),
                             "pages": meta.get("pages") or [],
                             "hasPages": bool(meta.get("pages"))}
            if path == "/api/plugins/config" and method == "POST":
                pid = body.get("id", "")
                if pid not in core.plugin_meta:
                    core.scan_plugins()
                if pid not in core.plugin_meta:
                    return 404, {"error": "插件不存在"}
                try:
                    config = core.plugin_config_save_all(pid, body.get("config") or {})
                except IOError as e:
                    return 400, {"error": str(e)}
                core.log("插件配置已保存：%s" % pid)
                return 200, {"ok": True, "id": pid, "config": config}
            if path.startswith("/plugin-pages/") and method == "GET":
                return self._serve_plugin_page(path)
            if path == "/api/plugins/reload" and method == "POST":
                core.load_plugins()
                return 200, {"ok": True}
            if path == "/api/plugins/check-updates":
                return 200, {"updates": self._plugin_updates()}

            # ---------- pip ----------
            if path == "/api/pip/list":
                return 200, {"packages": core.pip_list()}
            if path == "/api/pip/install" and method == "POST":
                spec = (body.get("spec") or "").strip()
                if not re.fullmatch(r"[A-Za-z0-9_.\-]+(\[[A-Za-z0-9_,\-]+\])?"
                                    r"([<>=!~]=?[A-Za-z0-9_.\*]+)?", spec):
                    return 400, {"error": "库名格式不对，如 requests 或 httpx==0.27"}
                mirror = body.get("mirror") or cfg["settings"].get("pipMirror")
                args = ["install", "--target", core.pylibs_dir, "--upgrade", spec]
                if mirror:
                    args += ["-i", mirror]
                core.log("pip 正在安装 %s …" % spec)
                code, out = core.pip_run(args)
                if code != 0:
                    core.log("pip 安装失败：" + platforms.cut(out[-400:], 400), "ERROR")
                    return 400, {"error": "pip 安装失败（中文提示：检查网络/镜像源/库名）",
                                 "detail": out[-800:]}
                core.log("pip 已安装 %s" % spec)
                core.load_plugins()
                return 200, {"ok": True, "packages": core.pip_list()}
            if path == "/api/pip/uninstall" and method == "POST":
                core.log("pip 正在卸载 %s …" % body.get("name", ""))
                ok = core.pip_uninstall(body.get("name", ""))
                core.log("pip 卸载%s：%s" % ("完成" if ok else "未找到", body.get("name", "")))
                return 200, {"ok": ok, "packages": core.pip_list()}

            # ---------- 数据 ----------
            if path == "/api/backup":
                buf = io.BytesIO()
                with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as z:
                    z.writestr("config.json", json.dumps(cfg, ensure_ascii=False, indent=1))
                    z.writestr("kb.json", json.dumps(core.kbs, ensure_ascii=False))
                    z.writestr("stats.json", json.dumps(core.stats, ensure_ascii=False))
                    for root, dirs, files in os.walk(core.plugins_dir):
                        for f in files:
                            p = os.path.join(root, f)
                            z.write(p, "plugins/" + os.path.relpath(p, core.plugins_dir))
                name = "skybot-backup-%s.zip" % datetime.now().strftime("%Y%m%d%H%M")
                core.log("已生成备份 %s（里面含密钥，自己保管好）" % name)
                return 200, ("__raw__", buf.getvalue(), "application/zip", name)
            if path == "/api/restore" and method == "POST":
                data = base64.b64decode(body.get("dataBase64", ""))
                with zipfile.ZipFile(io.BytesIO(data)) as z:
                    names = z.namelist()
                    if "config.json" not in names:
                        return 400, {"error": "这不是 SkyBOT 备份包（缺 config.json）"}
                    core.stop_all()
                    core.config = json.loads(z.read("config.json").decode("utf-8"))
                    if "kb.json" in names:
                        core.kbs = json.loads(z.read("kb.json").decode("utf-8"))
                        core.save_kbs()
                    for n in names:
                        if n.startswith("plugins/") and not n.endswith("/"):
                            dest = os.path.normpath(os.path.join(core.data_dir, n))
                            if dest.startswith(core.data_dir):
                                os.makedirs(os.path.dirname(dest), exist_ok=True)
                                with open(dest, "wb") as f:
                                    f.write(z.read(n))
                core.save_config()
                core._apply_proxy()
                core.load_plugins()
                core.log("备份已恢复")
                return 200, {"ok": True}
            if path == "/api/cleanup" and method == "POST":
                freed = 0
                for root, dirs, files in os.walk(core.data_dir):
                    if "__pycache__" in root:
                        for f in files:
                            p = os.path.join(root, f)
                            freed += os.path.getsize(p)
                            os.remove(p)
                for i in (1, 2, 3):
                    p = "%s.%d" % (core.log_path, i)
                    if os.path.exists(p):
                        freed += os.path.getsize(p)
                        os.remove(p)
                return 200, {"ok": True, "freedMB": round(freed / 1024 / 1024, 2),
                             "freedGB": round(freed / 1024 / 1024 / 1024, 1)}
            if path == "/api/reset" and method == "POST":
                # 先备份再重置
                backup = os.path.join(core.data_dir, "backups",
                                      "before-reset-%s.zip"
                                      % datetime.now().strftime("%Y%m%d%H%M%S"))
                with zipfile.ZipFile(backup, "w", zipfile.ZIP_DEFLATED) as z:
                    z.write(core.config_path, "config.json")
                    if os.path.exists(core.kb_path):
                        z.write(core.kb_path, "kb.json")
                core.stop_all()
                from main import default_config
                core.config = default_config()
                prov = core.config["providers"][0]
                core.config["profiles"][0]["providerId"] = prov["id"]
                core.config["profiles"][0]["model"] = prov["models"][0]
                core.kbs = []
                core.save_config()
                core.save_kbs()
                core.load_plugins()
                core.log("已重置全部配置（重置前备份在 backups 文件夹）", "WARN")
                return 200, {"ok": True}

            # ---------- AstrBot 配置导入导出 ----------
            if path == "/api/astrbot/export":
                include = query.get("secrets", ["0"])[0] in ("1", "true", "yes")
                data = astrbot_io.export_astrbot(cfg, include_secrets=include)
                core.log("已导出 AstrBot 兼容配置（%s）"
                         % ("含密钥，自己保管好" if include else "密钥已脱敏"),
                         "WARN" if include else "INFO")
                return 200, ("__raw__",
                             json.dumps(data, ensure_ascii=False, indent=2).encode(),
                             "application/json; charset=utf-8",
                             "skybot-astrbot-config.json")
            if path in ("/api/astrbot/import-preview", "/api/astrbot/import") \
                    and method == "POST":
                text = body.get("text") or ""
                if not text and body.get("dataBase64"):
                    text = base64.b64decode(body["dataBase64"]).decode(
                        "utf-8-sig", "replace")
                try:
                    plan = astrbot_io.plan_import(
                        astrbot_io.parse_import_text(text), cfg)
                except ValueError as e:
                    return 400, {"error": str(e)}
                if path.endswith("import-preview"):
                    return 200, {"preview": plan["summary"]}
                summary = astrbot_io.apply_import(plan, cfg, uid)
                core.save_config()
                c = summary["counts"]
                core.log("已导入 AstrBot 配置：提供商 %d、人格 %d、配置文件 %d、"
                         "机器人 %d（机器人先禁用，手动启用）"
                         % (c["providers"], c["personas"], c["profiles"], c["bots"]))
                return 200, {"ok": True, "summary": summary}

            # ---------- 设置 ----------
            if path == "/api/settings/save" and method == "POST":
                s = cfg["settings"]
                incoming = body.get("settings") or {}
                # 手填控制台端口先拦截再改配置，拦截时不污染旧配置
                try:
                    _sp = int(incoming.get("port", s.get("port"))
                              or DEFAULT_PORT)
                except Exception:
                    return 400, {"error": "控制台端口要填数字，例如 7493"
                                          "（中文提示）"}
                if "port" in incoming and _sp in LEGACY_CONSOLE_PORTS:
                    return 400, {"error": "控制台端口 %d 是旧端口/AstrBot "
                                          "的端口，SkyBOT 统一用 7493，"
                                          "别撞（中文提示）" % _sp}
                _qq_ports = set()
                for _b in cfg["bots"]:
                    if _b.get("platform") == "qq":
                        try:
                            _qq_ports.add(int((_b.get("cfg") or {})
                                              .get("onebotPort") or 0))
                        except Exception:
                            pass
                if "port" in incoming and _sp in _qq_ports:
                    return 400, {"error": "控制台端口 %d 和 QQ 个人号端口"
                                          "撞了，SkyBOT 统一用 7493"
                                          "（中文提示）" % _sp}
                for k in ("theme", "accent", "fontSize", "lan", "autostart",
                          "openBrowser", "proxy", "pipMirror", "marketUrl",
                          "language", "themeMode",
                          "autoCheckUpdate"):
                    if k in incoming:
                        s[k] = incoming[k]
                s["port"] = _sp
                if incoming.get("adminPassword"):
                    s["adminSalt"] = secrets.token_hex(8)
                    s["adminPassHash"] = hashlib.sha256(
                        (s["adminSalt"] + incoming["adminPassword"]).encode()).hexdigest()
                    s["mustChangePassword"] = False
                # 不再允许清空密码（AstrBot 式固定登录）；clearAdminPassword 忽略
                core.save_config()
                core._apply_proxy()
                self._apply_autostart(bool(s.get("autostart")))
                return 200, {"ok": True,
                             "note": "端口/局域网改动要重启 SkyBOT 才生效"}
            if path == "/api/settings/open-folder" and method == "POST":
                # Linux 桌面用 xdg-open，Termux 用 termux-open；
                # 都没有就把路径回给界面显示，不假装打开了
                for opener in ("xdg-open", "termux-open"):
                    exe = shutil.which(opener)
                    if exe:
                        subprocess.Popen([exe, core.data_dir],
                                         stdout=subprocess.DEVNULL,
                                         stderr=subprocess.DEVNULL)
                        return 200, {"ok": True, "opened": True,
                                     "path": core.data_dir}
                return 200, {"ok": True, "opened": False,
                             "path": core.data_dir,
                             "note": "这台机器没有图形文件管理器，"
                                     "数据目录是 " + core.data_dir}
            if path == "/api/settings/selfcheck":
                checks = []
                checks.append(("数据目录可写", os.access(core.data_dir, os.W_OK)))
                checks.append(("Python 环境", True))
                try:
                    code, out = core.pip_run(["--version"], timeout=30)
                    checks.append(("pip 可用", code == 0))
                except Exception:
                    checks.append(("pip 可用", False))
                checks.append(("插件目录", os.path.isdir(core.plugins_dir)))
                checks.append(("已加载插件处理器 %d 个" % len(core.plugin_handlers), True))
                online = sum(1 for r in core.runtimes.values() if r.connected)
                checks.append(("在线机器人 %d 个" % online, True))
                return 200, {"checks": [{"name": n, "ok": bool(o)} for n, o in checks]}
            if path == "/api/settings/check-update":
                try:
                    resp = self._latest_release()
                    latest = resp.get("tag_name", "")
                    asset = pick_linux_asset(resp)
                    return 200, {"current": VERSION, "latest": latest,
                                 "hasUpdate": bool(latest) and _ver_tuple(latest) > _ver_tuple(VERSION),
                                 "asset": ({k: asset[k] for k in
                                            ("name", "size", "sizeMB", "sha256")}
                                           if asset else None)}
                except Exception as e:
                    return 400, {"error": friendly_update_error(e)}
            if path == "/api/settings/download-update" and method == "POST":
                # 应用内下载：后端重新查最新 Release 并挑 Linux 包，
                # 不接受前端传的任意下载地址，不跳外部浏览器
                with self._update_lock:
                    if self._update["status"] == "downloading":
                        return 200, {"ok": True, "started": False,
                                     "update": dict(self._update)}
                try:
                    resp = self._latest_release()
                except Exception as e:
                    return 400, {"error": friendly_update_error(e)}
                asset = pick_linux_asset(resp)
                if not asset or not asset["url"]:
                    return 400, {"error": "最新版本还没有 Linux 包"
                                          "（skybot-linux-*.tar.gz），"
                                          "先别更新，等发布后再试"}
                with self._update_lock:
                    self._update = {"status": "downloading", "downloaded": 0,
                                    "total": asset["size"], "percent": 0,
                                    "speedMBps": 0, "file": asset["name"],
                                    "path": "", "sha256": "",
                                    "expectedSha256": asset["sha256"],
                                    "verified": False,
                                    "version": resp.get("tag_name", ""),
                                    "message": "正在下载…"}
                threading.Thread(target=self._download_update,
                                 args=(asset,), daemon=True).start()
                return 200, {"ok": True, "started": True,
                             "update": dict(self._update)}
            if path == "/api/settings/update-status":
                with self._update_lock:
                    return 200, {"update": dict(self._update)}

            return 404, {"error": "接口不存在：" + path}
        except Exception as e:
            core.log("接口 %s 出错：%s" % (path, platforms.cut(repr(e), 200)), "ERROR")
            return 500, {"error": str(e)}

    def _apply_autostart(self, enable):
        """Linux 开机自启：systemd 用户服务（可选，不依赖 systemd 运行）。

        Termux 没有 systemd：只写日志提示用 Termux:Boot，见 README。
        """
        core = self.core
        if shutil.which("termux-info") or "com.termux" in os.environ.get("PREFIX", ""):
            if enable:
                core.log("Termux 没有 systemd，开机自启请装 Termux:Boot 后"
                         "按 README 放启动脚本（中文提示）", "WARN")
            return
        unit_dir = os.path.expanduser("~/.config/systemd/user")
        unit_path = os.path.join(unit_dir, "skybot.service")
        systemctl = shutil.which("systemctl")
        try:
            if enable:
                install_dir = os.path.dirname(os.path.dirname(
                    os.path.abspath(__file__)))
                launcher = os.path.join(install_dir, "skybot")
                cmd = ('"%s" --no-browser' % launcher) if os.path.isfile(launcher) \
                    else ('"%s" "%s" --no-browser'
                          % (sys.executable,
                             os.path.join(install_dir, "app", "main.py")))
                os.makedirs(unit_dir, exist_ok=True)
                with open(unit_path, "w", encoding="utf-8") as f:
                    f.write("[Unit]\nDescription=SkyBOT\n"
                            "After=network-online.target\n\n"
                            "[Service]\nType=simple\n"
                            "WorkingDirectory=%s\nExecStart=%s\n"
                            "Restart=on-failure\nRestartSec=5\n\n"
                            "[Install]\nWantedBy=default.target\n"
                            % (install_dir, cmd))
                if systemctl:
                    subprocess.run([systemctl, "--user", "daemon-reload"],
                                   capture_output=True, timeout=20)
                    r = subprocess.run([systemctl, "--user", "enable",
                                        "skybot.service"],
                                       capture_output=True, text=True,
                                       timeout=20)
                    if r.returncode != 0:
                        core.log("开机自启启用失败（中文提示：可手动运行 "
                                 "systemctl --user enable skybot）："
                                 + platforms.cut(r.stderr, 120), "WARN")
                        return
                core.log("已写入 systemd 用户服务 " + unit_path)
            else:
                if systemctl:
                    subprocess.run([systemctl, "--user", "disable",
                                    "skybot.service"],
                                   capture_output=True, timeout=20)
                if os.path.isfile(unit_path):
                    os.remove(unit_path)
                if systemctl:
                    subprocess.run([systemctl, "--user", "daemon-reload"],
                                   capture_output=True, timeout=20)
        except Exception as e:
            core.log("开机自启设置失败（中文提示）：" + platforms.cut(e), "WARN")

    def _latest_release(self):
        # 主来源 releases.atom（不吃 API 限流）；显式配了
        # SKYBOT_UPDATE_API_URL（测试）才走 JSON 接口。
        if UPDATE_API_URL:
            return platforms.http_json(
                "GET", UPDATE_API_URL, None,
                {"Accept": "application/vnd.github+json"}, 15)
        code, raw = platforms.http_req(
            "GET", UPDATE_ATOM_URL, None,
            {"Accept": "application/atom+xml"}, 15)
        if code >= 400:
            raise IOError("HTTP %d" % code)
        return parse_releases_atom(raw.decode("utf-8", "replace"))

    def _download_update(self, asset):
        """流式下载 Linux 更新包到 <数据目录>/updates/，带进度与 sha256 校验。"""
        core = self.core
        name = os.path.basename(asset["name"])
        dest_dir = os.path.join(core.data_dir, "updates")
        os.makedirs(dest_dir, exist_ok=True)
        dest = os.path.join(dest_dir, name)
        part = dest + ".part"
        started = time.time()
        downloaded = 0
        hasher = hashlib.sha256()
        try:
            req = urllib.request.Request(
                asset["url"], headers={"User-Agent": platforms.UA})
            with platforms._opener().open(req, timeout=60) as resp, \
                    open(part, "wb") as out:
                total = int(resp.headers.get("Content-Length")
                            or asset["size"] or 0)
                while True:
                    chunk = resp.read(128 * 1024)
                    if not chunk:
                        break
                    out.write(chunk)
                    hasher.update(chunk)
                    downloaded += len(chunk)
                    elapsed = max(0.001, time.time() - started)
                    with self._update_lock:
                        self._update.update({
                            "downloaded": downloaded, "total": total,
                            "percent": round(100 * downloaded / total, 1)
                            if total else 0,
                            "speedMBps": round(downloaded / elapsed
                                               / 1024 / 1024, 2)})
            sha = hasher.hexdigest()
            expected = (asset.get("sha256") or "").lower()
            if expected and sha != expected:
                os.remove(part)
                with self._update_lock:
                    self._update.update({
                        "status": "error", "sha256": sha, "verified": False,
                        "message": "下载完成但 sha256 校验对不上，文件已删，"
                                   "请重新下载（中文提示）"})
                core.log("更新包 sha256 校验失败，已删除 " + name, "ERROR")
                return
            os.replace(part, dest)
            with self._update_lock:
                self._update.update({
                    "status": "installing", "downloaded": downloaded,
                    "total": downloaded, "percent": 100, "path": dest,
                    "sha256": sha, "verified": bool(expected),
                    "message": "下载完成，正在直接安装新版…"})
            core.log("更新包已下载到 " + dest + "，开始直接安装")
            install_dir = self._install_linux_update(dest)
            if os.environ.get("SKYBOT_UPDATE_NO_RESTART"):
                with self._update_lock:
                    self._update.update({
                        "status": "done",
                        "message": "新版已直接安装到 " + install_dir
                                   + "，skybot-data 数据保留。"
                                     "（测试模式未自动重启）"})
                return
            with self._update_lock:
                self._update.update({
                    "status": "restarting",
                    "message": "新版已安装，SkyBOT 正在自动重启，"
                               "几秒后页面会自动刷新。"})
            core.log("新版已安装，自动重启 SkyBOT")
            threading.Timer(1.2, self._restart_self,
                            args=(install_dir,)).start()
        except Exception as e:
            try:
                if os.path.exists(part):
                    os.remove(part)
            except Exception:
                pass
            with self._update_lock:
                self._update.update({
                    "status": "error",
                    "message": "下载失败（中文提示：检查网络后重试）："
                               + platforms.cut(e, 120)})
            core.log("更新包下载失败：" + platforms.cut(e, 160), "ERROR")


    def _install_linux_update(self, tar_path):
        """解压更新包覆盖安装目录（不动 skybot-data），返回安装目录。
        安装目录默认 app/ 的上一级，SKYBOT_INSTALL_DIR 可指定（测试）。"""
        core = self.core
        app_dir = os.path.dirname(os.path.abspath(__file__))
        install_dir = os.environ.get("SKYBOT_INSTALL_DIR") or (
            os.path.dirname(app_dir)
            if os.path.basename(app_dir) == "app" else app_dir)
        install_dir = os.path.abspath(install_dir)
        staging = os.path.join(core.data_dir, "updates", "staging")
        shutil.rmtree(staging, ignore_errors=True)
        os.makedirs(staging, exist_ok=True)
        with tarfile.open(tar_path, "r:gz") as tar:
            for m in tar.getmembers():
                parts = [x for x in m.name.replace("\\", "/").split("/")
                         if x not in ("", ".")]
                if not parts or ".." in parts:
                    continue
                rel = os.path.join(*parts[1:]) if len(parts) > 1 else ""
                if not rel or rel.split(os.sep)[0] == "skybot-data":
                    continue
                target = os.path.join(staging, rel)
                if not os.path.abspath(target).startswith(
                        os.path.abspath(staging) + os.sep):
                    continue
                if m.isdir():
                    os.makedirs(target, exist_ok=True)
                elif m.isfile():
                    os.makedirs(os.path.dirname(target), exist_ok=True)
                    src = tar.extractfile(m)
                    if src is None:
                        continue
                    with src, open(target, "wb") as out:
                        shutil.copyfileobj(src, out)
        if not os.path.isfile(os.path.join(staging, "app", "main.py")):
            raise IOError("更新包里没有 app/main.py，已取消安装，"
                          "旧版不受影响")
        for root, dirs, files in os.walk(staging):
            if "skybot-data" in dirs:
                dirs.remove("skybot-data")
            rel_root = os.path.relpath(root, staging)
            for name in files:
                rel = name if rel_root == "." else os.path.join(rel_root, name)
                dst = os.path.join(install_dir, rel)
                os.makedirs(os.path.dirname(dst), exist_ok=True)
                shutil.copy2(os.path.join(root, name), dst)
        for name in ("skybot", "start.sh", "install.sh"):
            f = os.path.join(install_dir, name)
            if os.path.isfile(f):
                os.chmod(f, 0o755)
        shutil.rmtree(staging, ignore_errors=True)
        return install_dir

    def _restart_self(self, install_dir):
        """exec 原地重启新版（同参数），终端不退出、端口不变。"""
        core = self.core
        try:
            core.save_config()
        except Exception:
            pass
        try:
            core.stop_all()
        except Exception:
            pass
        main_py = os.path.join(install_dir, "app", "main.py")
        try:
            os.execv(sys.executable,
                     [sys.executable, main_py] + sys.argv[1:])
        except Exception as e:
            core.log("自动重启失败（中文提示：终端里重新运行 skybot）："
                     + platforms.cut(e, 120), "ERROR")
            os._exit(1)

    # AstrBot 官方插件市场索引（官方文档 plugin-market 规范；默认官方源，
    # 失败回退官方插件集合仓库与 jsDelivr 镜像）。设置里 marketUrl 可改
    # 成自己的索引地址，环境变量 SKYBOT_ASTRBOT_MARKET_URL 可覆盖（测试用）。
    ASTRBOT_MARKET_URLS = (
        "https://cloud.astrbot.app/api/v1/market/plugins.json",
        "https://github.com/AstrBotDevs/AstrBot_Plugins_Collection"
        "/raw/refs/heads/main/plugin_cache_original.json",
        "https://cdn.jsdelivr.net/gh/AstrBotDevs/AstrBot_Plugins_Collection"
        "@main/plugin_cache_original.json",
    )

    @staticmethod
    def _ver_key(v):
        parts = []
        for seg in str(v or "").strip().lstrip("vV").replace("-", ".").split("."):
            num = ""
            for ch in seg:
                if ch.isdigit():
                    num += ch
                else:
                    break
            parts.append(int(num) if num else 0)
        return tuple(parts) or (0,)

    def _plugin_updates(self):
        """启动检查插件更新：拉双市场与已装版本比对。"""
        core = self.core
        core.scan_plugins()
        def norm(s):
            v = str(s or "").strip().lower()
            for pre in ("astrbot_plugin_", "astrbot-plugin-",
                        "skybot-plugin-", "astrbot_", "skybot_"):
                if v.startswith(pre):
                    v = v[len(pre):]
            return "".join(ch for ch in v if ch.isalnum())
        installed = {}
        for pid, meta in (core.plugin_meta or {}).items():
            for key in (pid, meta.get("name"), meta.get("display_name")):
                k = norm(key)
                if k:
                    installed[k] = (pid, meta)
        out = {}
        for source in ("astrbot", "skybot"):
            try:
                items = self._plugin_market(source, "", 100000)["items"]
            except Exception:
                continue
            for it in items:
                ver = str(it.get("version") or "").strip()
                if not ver:
                    continue
                hit = None
                for key in (it.get("id"), it.get("name"),
                            it.get("displayName")):
                    hit = installed.get(norm(key))
                    if hit:
                        break
                if not hit:
                    repo = str(it.get("repo") or "")
                    tail = repo.rstrip("/").rsplit("/", 1)[-1]
                    hit = installed.get(norm(tail))
                if not hit:
                    continue
                pid, meta = hit
                if self._ver_key(ver) <= self._ver_key(meta.get("version")):
                    continue
                old = out.get(pid)
                if old and self._ver_key(old["newVersion"]) >= self._ver_key(ver):
                    continue
                out[pid] = {
                    "id": pid,
                    "name": meta.get("display_name") or meta.get("name") or pid,
                    "version": meta.get("version") or "",
                    "newVersion": ver,
                    "link": it.get("downloadUrl") or it.get("repo") or "",
                }
        return sorted(out.values(), key=lambda x: x["name"])

    def _plugin_market(self, source="skybot", q="", limit=60):
        """插件市场双切换：skybot = GitHub topic:skybot-plugin；
        astrbot = AstrBot 官方市场索引。安装都走 _install_plugin_link。"""
        if source not in ("skybot", "astrbot"):
            raise IOError("市场来源不对：填 skybot 或 astrbot（中文提示）")
        ts, cached = self._market_cache.get(source, (0, None))
        if cached is None or time.time() - ts >= 300:
            cached = (self._market_skybot() if source == "skybot"
                      else self._market_astrbot())
            self._market_cache[source] = (time.time(), cached)
        items = cached["items"]
        if q:
            needle = q.lower()
            items = [it for it in items if needle in " ".join(
                str(it.get(k) or "") for k in
                ("name", "displayName", "author", "description")).lower()]
        return {"source": source, "items": items[:limit],
                "total": len(items), "note": cached["note"]}

    def _market_skybot(self):
        url = ("https://api.github.com/search/repositories"
               "?q=topic%3Askybot-plugin&sort=updated&per_page=50")
        try:
            resp = platforms.http_json(
                "GET", url, None,
                {"Accept": "application/vnd.github+json"}, 20)
        except Exception as e:
            raise IOError("SkyBOT 市场加载失败（中文提示：检查网络，"
                          "GitHub 接口可能限流）：" + platforms.cut(e, 120))
        items = []
        for repo in resp.get("items") or []:
            topics = repo.get("topics") or []
            if topics and "skybot-plugin" not in topics:
                continue
            items.append({
                "id": repo.get("name", ""), "name": repo.get("name", ""),
                "displayName": repo.get("name", ""), "format": "skybot",
                "description": repo.get("description") or "",
                "author": (repo.get("owner") or {}).get("login", ""),
                "version": "", "repo": repo.get("html_url", ""),
                "downloadUrl": "",
                "stars": repo.get("stargazers_count", 0),
                "updatedAt": repo.get("updated_at", ""),
                "icon": ("https://raw.githubusercontent.com/%s/%s/HEAD/logo.png"
                         % ((repo.get("owner") or {}).get("login", ""),
                            repo.get("name", ""))),
                "avatar": (repo.get("owner") or {}).get("avatar_url", ""),
            })
        return {"items": items,
                "note": "SkyBOT 市场：GitHub 上带 skybot-plugin topic 的仓库。"
                        "点安装会下载仓库插件包并导入。"}

    def _market_astrbot(self):
        custom = (os.environ.get("SKYBOT_ASTRBOT_MARKET_URL")
                  or self.core.config["settings"].get("marketUrl")
                  or "").strip()
        urls = [custom] if custom else list(self.ASTRBOT_MARKET_URLS)
        last_err = None
        for url in urls:
            try:
                resp = platforms.http_json("GET", url, None, None, 30)
                items = parse_astrbot_market(resp)
                if items:
                    return {"items": items,
                            "note": "AstrBot 官方插件市场（索引：%s）。"
                                    "点安装走 AstrBot 插件导入：优先下市场给的"
                                    " zip，没有就下仓库源码。插件等于在本机"
                                    "运行代码，只装信任来源。" % url}
                last_err = IOError("索引里没有插件条目")
            except Exception as e:
                last_err = e
        raise IOError("AstrBot 市场加载失败（中文提示：检查网络；官方索引"
                      "打不开时可在系统设置里换市场索引 URL）："
                      + platforms.cut(last_err, 120))

    def _serve_plugin_page(self, path):
        """托管插件 pages/ 静态面板，注入 bridge；路径穿越一律 404。"""
        core = self.core
        rest = path[len("/plugin-pages/"):]
        pid, _, rel = rest.partition("/")
        pid = urllib.parse.unquote(pid)
        rel = urllib.parse.unquote(rel)
        meta = core.plugin_meta.get(pid)
        if not meta:
            core.scan_plugins()
            meta = core.plugin_meta.get(pid)
        if not meta or not meta.get("pages"):
            return 404, {"error": "这个插件没有扩展面板"}
        page_name = rel.split("/")[0] if rel else meta["pages"][0]["name"]
        if page_name not in [p["name"] for p in meta["pages"]]:
            return 404, {"error": "面板页面不存在"}
        if not rel:
            rel = page_name + "/"
        target = acompat.resolve_page_file(meta["_dir"], rel)
        if not target:
            return 404, {"error": "面板文件不存在"}
        with open(target, "rb") as f:
            data = f.read()
        ext = os.path.splitext(target)[1].lower()
        ctype = acompat.CONTENT_TYPES.get(ext, "application/octet-stream")
        if ext in (".html", ".htm"):
            html = data.decode("utf-8", "replace")
            data = acompat.inject_bridge(html, pid, page_name).encode("utf-8")
        return 200, ("__raw__", data, ctype, ""), {
            "Cache-Control": "no-store",
            "X-Content-Type-Options": "nosniff"}


    # ---------- 插件安装实时进度 ----------
    def _job_start(self, label, fn):
        job_id = uid("job_")
        job = {"id": job_id, "label": label, "status": "running",
               "stage": "准备中", "percent": 0, "logs": [],
               "result": None, "error": "", "cancel": False,
               "_cleanup": None}
        with self._install_lock:
            self._install_jobs[job_id] = job
            # 只留最近 20 个任务
            while len(self._install_jobs) > 20:
                self._install_jobs.pop(next(iter(self._install_jobs)))

        def prog(stage, percent, log=None):
            if job.get("cancel"):
                raise IOError("已取消安装")
            with self._install_lock:
                job["stage"] = stage
                job["percent"] = max(job["percent"],
                                     min(100, int(percent)))
                if log:
                    job["logs"].append(str(log))
                    del job["logs"][:-300]

        def _set_cleanup(fn_cleanup):
            job["_cleanup"] = fn_cleanup
        prog.set_cleanup = _set_cleanup

        def _run_cleanup():
            fn_cleanup = job.get("_cleanup")
            if not fn_cleanup:
                return
            job["_cleanup"] = None
            try:
                note = fn_cleanup()
                with self._install_lock:
                    job["logs"].append(note or "已删除本次安装已装的数据")
            except Exception as e:
                self.core.log("取消安装后清理已装数据失败：" + str(e), "WARN")

        def run():
            try:
                result = fn(prog)
                if job.get("cancel"):
                    raise IOError("已取消安装")
                with self._install_lock:
                    job["status"] = "done"
                    job["stage"] = "安装完成"
                    job["percent"] = 100
                    job["result"] = result
                    job["logs"].append("安装完成")
            except Exception as e:
                cancelled = job.get("cancel") or "已取消" in str(e)
                with self._install_lock:
                    if cancelled:
                        job["status"] = "cancelled"
                        job["stage"] = "已取消"
                        job["error"] = "已取消安装"
                        job["logs"].append("安装已取消，正在删除本次已装的数据…")
                    else:
                        job["status"] = "error"
                        job["stage"] = "安装失败"
                        job["error"] = str(e)
                        job["logs"].append("安装失败：" + str(e))
                if cancelled:
                    _run_cleanup()
                    with self._install_lock:
                        job["logs"].append("安装已取消")
                        job["stage"] = "已取消（已装数据已删除）"

        threading.Thread(target=run, daemon=True).start()
        return job_id

    def _install_plugin_zip(self, data, prog=None):
        self._pending_cancel_cleanup = None
        try:
            return self._install_plugin_zip_inner(data, prog)
        except Exception:
            cleanup = getattr(self, "_pending_cancel_cleanup", None)
            if cleanup:
                try:
                    cleanup()
                except Exception:
                    pass
            raise

    def _install_plugin_zip_inner(self, data, prog=None):
        core = self.core
        with zipfile.ZipFile(io.BytesIO(data)) as z:
            names = [n.replace("\\", "/") for n in z.namelist()]
            prefix, fmt = acompat.find_zip_plugin_root(names)
            if prefix is None:
                raise IOError("插件包里没有 plugin.json，也没有 metadata.yaml + main.py，"
                              "不是 SkyBOT / AstrBot 插件包")
            if fmt == "skybot":
                meta = json.loads(z.read(prefix + "plugin.json").decode("utf-8-sig"))
                pid = meta.get("id") or ""
                if not re.fullmatch(r"[a-z0-9][a-z0-9\-]*", pid):
                    raise IOError("plugin.json 的 id 不合法（小写字母数字连字符）")
                display = meta.get("name", pid)
                version = meta.get("version", "")
            else:
                meta_name = prefix + ("metadata.yaml"
                                      if prefix + "metadata.yaml" in names
                                      else "metadata.yml")
                metadata = acompat.parse_yaml(
                    z.read(meta_name).decode("utf-8-sig", "replace"))
                fallback = prefix.strip("/") or "astrbot-plugin"
                pid = acompat.sanitize_plugin_id(metadata.get("name") or fallback,
                                                 fallback)
                display = metadata.get("display_name") or metadata.get("name") or pid
                version = str(metadata.get("version") or "")
            if prog:
                prog("解压插件包", 58, "插件「%s」v%s，开始解压" % (display, version))
            dest = os.path.join(core.plugins_dir, pid)
            # 取消回滚快照：旧插件先改名备份（不直接删），配置和 pylibs
            # 记下安装前状态；取消时删本次已装数据、旧版恢复。
            backup = os.path.join(core.plugins_dir, ".skybot-bak-" + pid + "-" + uid(""))
            had_old = os.path.isdir(dest)
            if had_old:
                os.rename(dest, backup)
            cfg_plugins = core.config.setdefault("plugins", {})
            had_cfg = pid in cfg_plugins
            old_cfg = copy.deepcopy(cfg_plugins.get(pid))
            try:
                pylibs_before = set(os.listdir(core.pylibs_dir))
            except Exception:
                pylibs_before = set()
            cleaned = {"done": False}

            def _cleanup_cancel():
                if cleaned["done"]:
                    return "本次已装数据已删除"
                cleaned["done"] = True
                shutil.rmtree(dest, ignore_errors=True)
                if had_old and os.path.isdir(backup):
                    os.rename(backup, dest)
                if had_cfg:
                    cfg_plugins[pid] = old_cfg
                else:
                    cfg_plugins.pop(pid, None)
                try:
                    core.save_config()
                except Exception:
                    pass
                removed = 0
                try:
                    for name in os.listdir(core.pylibs_dir):
                        if name not in pylibs_before:
                            pth = os.path.join(core.pylibs_dir, name)
                            if os.path.isdir(pth):
                                shutil.rmtree(pth, ignore_errors=True)
                            elif os.path.isfile(pth):
                                os.remove(pth)
                            removed += 1
                except Exception:
                    pass
                try:
                    core.scan_plugins()
                    core.load_plugins()
                except Exception:
                    pass
                core.log("插件安装已取消：已删除本次已装数据"
                         "（插件目录%s、配置%s、新装依赖 %d 项）"
                         % ("，旧版已恢复" if had_old else "",
                            "已恢复" if had_cfg else "已删除", removed),
                         "WARN")
                return ("已删除本次已装的数据"
                        + ("，旧版插件已恢复" if had_old else "")
                        + "，新装依赖删除 %d 项" % removed)
            if prog is not None and hasattr(prog, "set_cleanup"):
                prog.set_cleanup(_cleanup_cancel)
            self._pending_cancel_cleanup = _cleanup_cancel
            os.makedirs(dest)
            files = [n for n in names if n.startswith(prefix)
                     and not n.endswith("/")]
            done_files = 0
            for n in names:
                if not n.startswith(prefix) or n.endswith("/"):
                    continue
                rel = n[len(prefix):]
                target = os.path.normpath(os.path.join(dest, rel))
                if not target.startswith(dest + os.sep):
                    continue
                os.makedirs(os.path.dirname(target), exist_ok=True)
                with open(target, "wb") as f:
                    f.write(z.read(n))
                done_files += 1
                if prog and files:
                    prog("解压插件包",
                         58 + 17 * done_files // len(files),
                         "解压 %d/%d %s" % (done_files, len(files), rel))
        core.config["plugins"].setdefault(pid, {"enabled": True, "config": {}})
        core.config["plugins"][pid]["enabled"] = True
        core.save_config()
        core.scan_plugins()
        installed = core.plugin_meta.get(pid) or {}
        deps = list(installed.get("dependencies") or [])
        dep_note = self._install_plugin_deps(pid, deps, prog)
        if prog:
            prog("加载插件", 96, "正在加载插件…")
        core.load_plugins()
        core.log("插件已安装：%s v%s（%s 格式）" % (display, version, fmt))
        if had_old:
            # 更新/重装保留旧目录里的运行时数据（新包没有的文件合并回来）
            try:
                for _root, _dirs, _files in os.walk(backup):
                    _dirs[:] = [d for d in _dirs if d not in
                                ("pages", "__pycache__")]
                    for _fn in _files:
                        if _fn.endswith((".py", ".pyc")) or _fn in (
                                "plugin.json", "metadata.yaml", "metadata.yml",
                                "requirements.txt", "_conf_schema.json"):
                            continue
                        _src = os.path.join(_root, _fn)
                        _dst = os.path.join(dest, os.path.relpath(_src, backup))
                        if not os.path.exists(_dst):
                            os.makedirs(os.path.dirname(_dst), exist_ok=True)
                            shutil.copy2(_src, _dst)
            except Exception:
                pass
            shutil.rmtree(backup, ignore_errors=True)
        cleaned["done"] = True
        if prog is not None and hasattr(prog, "set_cleanup"):
            prog.set_cleanup(None)
        return {"ok": True, "id": pid, "name": display, "format": fmt,
                "hasPages": bool(installed.get("pages")),
                "hasSchema": bool(installed.get("conf_schema")),
                "requirements": installed.get("requirements") or [],
                "note": dep_note}

    # 无轮子/重编译库：跳过并降级（faiss 用内置纯 Python 替身）
    _HEAVY_DEPS = {"faiss-cpu", "faiss", "faiss-gpu", "torch", "tensorflow",
                   "jax", "cupy", "paddle", "onnxruntime-gpu"}
    # 有内置纯 Python 替身的库：quart/werkzeug/pillow/faiss 三端都不
    # pip 下载；pydantic/pyyaml/mcp 在 Termux/安卓无轮子走替身，
    # 桌面 Linux/Windows 有轮子仍 pip 真装。
    _STUB_DEPS = {"pydantic", "pydantic-core", "pyyaml", "mcp",
                  "faiss-cpu", "faiss", "faiss-gpu", "quart",
                  "werkzeug", "pillow"}
    _STUB_ALWAYS = {"faiss-cpu", "faiss", "faiss-gpu", "quart",
                    "werkzeug", "pillow"}
    # 插件没写进 requirements 的常用库：扫 import 自动补
    _IMPORT_PKG = {"mcp": "mcp", "yaml": "pyyaml", "PIL": "pillow",
                   "bs4": "beautifulsoup4", "Crypto": "pycryptodome",
                   "httpx": "httpx", "aiohttp": "aiohttp",
                   "requests": "requests", "openai": "openai",
                   "pydantic": "pydantic", "fastapi": "fastapi",
                   "uvicorn": "uvicorn", "websockets": "websockets",
                   "dotenv": "python-dotenv", "schedule": "schedule",
                   "dateutil": "python-dateutil", "lxml": "lxml",
                   "qrcode": "qrcode", "numpy": "numpy",
                   "pandas": "pandas", "jieba": "jieba",
                   "playwright": "playwright", "selenium": "selenium",
                   "quart": "quart", "werkzeug": "werkzeug",
                   "flask": "flask", "sqlalchemy": "sqlalchemy",
                   "redis": "redis", "jwt": "pyjwt",
                   "cryptography": "cryptography", "cv2": "opencv-python",
                   "sklearn": "scikit-learn", "matplotlib": "matplotlib",
                   "loguru": "loguru", "tenacity": "tenacity",
                   "aiofiles": "aiofiles", "apscheduler": "apscheduler",
                   "emoji": "emoji", "pypinyin": "pypinyin",
                   "markdown": "markdown", "feedparser": "feedparser",
                   "psutil": "psutil", "tiktoken": "tiktoken",
                   "chromadb": "chromadb", "boto3": "boto3",
                   "oss2": "oss2", "qiniu": "qiniu", "minio": "minio"}

    def _scan_missing_imports(self, pid, declared):
        """扫插件源码 import，常用库没声明也自动补装。"""
        import ast as _ast
        core = self.core
        pdir = os.path.join(core.plugins_dir, pid)
        found = set()
        for base, _dirs, files in os.walk(pdir):
            if "pages" in base:
                continue
            for fn in files:
                if not fn.endswith(".py"):
                    continue
                try:
                    tree = _ast.parse(open(os.path.join(base, fn),
                                           encoding="utf-8",
                                           errors="ignore").read())
                except Exception:
                    continue
                for node in _ast.walk(tree):
                    names = []
                    if isinstance(node, _ast.Import):
                        names = [a.name.split(".")[0] for a in node.names]
                    elif isinstance(node, _ast.ImportFrom) and node.module:
                        names = [node.module.split(".")[0]]
                    for n in names:
                        if n in self._IMPORT_PKG:
                            found.add(self._IMPORT_PKG[n])
        declared_names = {re.split(r"[<>=!~\[ ]", d)[0].strip().lower()
                          for d in declared}
        return sorted(p for p in found if p.lower() not in declared_names)

    def _install_plugin_deps(self, pid, deps, prog=None):
        """依赖逐个自动下载：先只下轮子，无轮子重编译库跳过降级，
        其余失败也跳过不拦插件安装；没声明的常用库扫 import 补。"""
        core = self.core
        deps = [d for d in deps if d and not d.startswith("-")]
        extra = self._scan_missing_imports(pid, deps)
        if extra:
            core.log("插件 %s 扫到用到但没声明的库，自动补装：%s"
                     % (pid, "、".join(extra)))
            if prog:
                prog("依赖检查", 79,
                     "扫到插件用到但没声明的库，自动补装：" + "、".join(extra))
            deps = deps + extra
        if not deps:
            core.log("插件 %s 没有需要 pip 安装的依赖" % pid)
            if prog:
                prog("依赖检查", 92, "没有需要 pip 安装的依赖")
            return ""
        mirror = core.config["settings"].get("pipMirror")
        installed, skipped = [], []
        total = len(deps)
        core.log("插件 %s 开始安装依赖（共 %d 个）：%s"
                 % (pid, total, "、".join(deps)))
        for i, dep in enumerate(deps):
            pct = 78 + int(16 * i / max(total, 1))
            name = re.split(r"[<>=!~\[ ]", dep)[0].strip().lower()
            _termux = bool(os.environ.get("TERMUX_VERSION")) or \
                "/data/data/com.termux" in sys.prefix or \
                "android" in sys.platform
            if name in self._STUB_DEPS and (name in self._STUB_ALWAYS
                                            or _termux):
                installed.append(dep)
                msg = ("%s 已用内置纯 Python 替身，不用 pip 下载"
                       "（yaml/pydantic/mcp/faiss/quart/PIL 常用 API）" % dep)
                core.log("插件 %s %s" % (pid, msg))
                if prog:
                    prog("pip 安装依赖", pct, msg)
                continue
            if name in self._HEAVY_DEPS:
                skipped.append(dep)
                msg = ("跳过 %s：没有可用轮子/需本地编译，已降级"
                       "（faiss 等有内置纯 Python 替身）" % dep)
                core.log("插件 %s %s" % (pid, msg), "WARN")
                if prog:
                    prog("pip 安装依赖", pct, msg)
                continue
            core.log("插件 %s 下载依赖 %d/%d：%s" % (pid, i + 1, total, dep))
            if prog:
                prog("pip 安装依赖", pct,
                     "下载依赖 %d/%d：%s" % (i + 1, total, dep))
            ok = False
            for only_binary in (True, False):
                args = ["install", "--target", core.pylibs_dir,
                        "--disable-pip-version-check"]
                if only_binary:
                    args.append("--only-binary=:all:")
                if mirror:
                    args += ["-i", mirror]
                args.append(dep)
                try:
                    code, out = core.pip_run(
                        args, timeout=300,
                        on_line=(lambda line: prog("pip 安装依赖", pct, line))
                        if prog else None)
                except Exception as e:
                    if "已取消" in str(e):
                        raise
                    code, out = 1, str(e)
                if code == 0:
                    ok = True
                    break
                if only_binary and ("No matching distribution" in out
                                    or "Could not find a version" in out):
                    core.log("插件 %s 依赖 %s 没有现成轮子，试源码安装…"
                             % (pid, dep), "WARN")
                    if prog:
                        prog("pip 安装依赖", pct,
                             "%s 没有现成轮子，试源码安装…" % dep)
                    continue
                break
            if ok:
                installed.append(dep)
                core.log("插件 %s 依赖已安装：%s" % (pid, dep))
            else:
                skipped.append(dep)
                msg = "依赖 %s 没装上，已跳过降级（插件照常启用）" % dep
                core.log("插件 %s %s" % (pid, msg), "WARN")
                if prog:
                    prog("pip 安装依赖", pct, msg)
        core.log("插件 %s 依赖处理完：装上 %d 个，跳过 %d 个"
                 % (pid, len(installed), len(skipped)))
        if prog:
            prog("pip 安装依赖", 94,
                 "依赖处理完：装上 %d 个，跳过 %d 个"
                 % (len(installed), len(skipped)))
        notes = []
        if installed:
            notes.append("依赖已安装：" + "、".join(installed))
        if skipped:
            notes.append("已跳过无轮子/失败依赖（降级运行）："
                         + "、".join(skipped))
        return "；".join(notes)

    def _download_plugin(self, url, prog=None):
        def on_dl(got, total):
            if not prog:
                return
            if total:
                prog("下载插件包", 5 + 50 * got // total,
                     "下载 %.1f / %.1f MB" % (got / 1048576, total / 1048576))
            else:
                prog("下载插件包", 20, "已下载 %.1f MB" % (got / 1048576))
        if prog:
            prog("下载插件包", 5, "开始下载插件包…")
        return platforms.http_download(url, timeout=120, on_progress=on_dl)

    def _install_plugin_link(self, link, prog=None):
        """填链接导入：GitHub 仓库（SkyBOT/AstrBot 都可）或直接 zip 链接。"""
        link = (link or "").strip()
        if not link:
            raise IOError("先填 GitHub 仓库地址或 zip 下载链接")
        # 直接 zip 链接
        if re.match(r"https?://", link) and \
                urllib.parse.urlparse(link).path.lower().endswith(".zip"):
            code, raw = self._download_plugin(link, prog)
            if code >= 400:
                raise IOError("下载插件 zip 失败 HTTP %d" % code)
            return self._install_plugin_zip(raw, prog)
        m = re.search(r"github\.com/([\w.\-]+)/([\w.\-]+)", link)
        if m:
            owner, name = m.group(1), m.group(2)
        elif re.fullmatch(r"[\w.\-]+/[\w.\-]+", link):
            owner, name = link.split("/")
        else:
            raise IOError("链接格式不对：填 https://github.com/作者/仓库，"
                          "或以 .zip 结尾的下载链接")
        name = name[:-4] if name.endswith(".git") else name
        # 1) 最新 Release 里的 zip（SkyBOT 插件常规发法）
        try:
            resp = platforms.http_json(
                "GET", "https://api.github.com/repos/%s/%s/releases/latest"
                % (owner, name), None,
                {"Accept": "application/vnd.github+json"}, 20)
            assets = resp.get("assets") or []
            asset = next((a for a in assets
                          if a["name"].startswith("skybot-plugin-")
                          and a["name"].endswith(".zip")),
                         next((a for a in assets if a["name"].endswith(".zip")), None))
        except Exception:
            asset = None
        if asset:
            if prog:
                prog("查找安装包", 3, "找到 Release 安装包 " + asset["name"])
            code, raw = self._download_plugin(asset["browser_download_url"], prog)
            if code >= 400:
                raise IOError("下载插件包失败 HTTP %d" % code)
            return self._install_plugin_zip(raw, prog)
        # 2) 没有 Release 就下仓库源码 zip（AstrBot 插件常见：一层目录含 metadata.yaml）
        if prog:
            prog("查找安装包", 3, "没有 Release 安装包，下载仓库源码包…")
        code, raw = self._download_plugin(
            "https://api.github.com/repos/%s/%s/zipball" % (owner, name), prog)
        if code >= 400 or not raw[:2] == b"PK":
            raise IOError("这个仓库下不到插件包（HTTP %d）：确认仓库存在且公开，"
                          "或改填 zip 下载链接" % code)
        return self._install_plugin_zip(raw, prog)

    # 旧名字保留，避免外部调用断
    _install_plugin_github = _install_plugin_link


def parse_task_text(text):
    """一句话建任务的粗解析：每天/每周X/明天 HH:MM + 内容。"""
    text = (text or "").strip()
    schedule = {"type": "daily", "time": "08:00"}
    cn = {"一": 1, "二": 2, "两": 2, "三": 3, "四": 4, "五": 5, "六": 6,
          "七": 7, "八": 8, "九": 9, "十": 10, "十一": 11, "十二": 12}
    m = re.search(r"(每天|每日)?\s*(上午|下午|晚上|早上)?\s*"
                  r"(\d{1,2}|十[一二]?|[一二两三四五六七八九])[:：点](\d{2})?", text)
    if m:
        hh = int(m.group(3)) if m.group(3).isdigit() else cn[m.group(3)]
        if m.group(2) in ("下午", "晚上") and hh < 12:
            hh += 12
        schedule["time"] = "%02d:%02d" % (hh % 24, int(m.group(4) or 0))
    week = {"一": 0, "二": 1, "三": 2, "四": 3, "五": 4, "六": 5, "日": 6, "天": 6}
    mw = re.search(r"每周([一二三四五六日天])", text)
    if mw:
        schedule = {"type": "weekly", "weekday": week[mw.group(1)],
                    "time": schedule["time"]}
    elif "明天" in text:
        d = datetime.now().date().toordinal() + 1
        from datetime import date
        schedule = {"type": "once",
                    "onceAt": "%s %s" % (date.fromordinal(d).isoformat(), schedule["time"])}
    elif "每小时" in text:
        schedule = {"type": "interval", "intervalMin": 60}
    content = re.sub(r"(每天|每日|每周[一二三四五六日天]|明天|每小时|上午|下午|晚上|早上|"
                     r"(\d{1,2}|十[一二]?|[一二两三四五六七八九])[:：点]\d{0,2}|"
                     r"在.+?(群|频道)里?|发|提醒我?)", "", text).strip(" ，,。")
    return {"name": content[:20] or "新任务", "schedule": schedule,
            "action": {"type": "send", "text": content or text}}
