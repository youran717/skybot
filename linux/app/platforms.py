# -*- coding: utf-8 -*-
"""SkyBOT Linux / Termux 版六平台连接层（纯标准库）。

协议与安卓版源码一致：
- 微信 ClawBot：腾讯 iLink 扫码 + 长轮询（ilinkai.weixin.qq.com）
- QQ 个人号：兼容 OneBot v11（反向 WS 监听 + 正向 WS 连接）
- QQ 官方 Bot：bots.qq.com 取 token + 网关 WS + 被动回复 REST
- Discord：Gateway WS + REST 回复
- Telegram：Bot API 长轮询
- Matrix：homeserver /sync 长轮询
密钥只在本机内存/配置里，只发给对应平台官方接口，不写日志。
"""
import base64
import hashlib
import json
import os
import re
import socket
import ssl
import struct
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid

UA = "SkyBot/0.6.1 (Linux)"
PROXY = ""  # 由主程序按设置写入，如 http://127.0.0.1:7890


def _opener():
    if PROXY:
        return urllib.request.build_opener(
            urllib.request.ProxyHandler({"http": PROXY, "https": PROXY}))
    return urllib.request.build_opener()


def http_req(method, url, body=None, headers=None, timeout=20):
    """返回 (status, bytes)。HTTP 错误不抛，网络错误抛。"""
    data = None
    h = {"User-Agent": UA}
    if headers:
        h.update(headers)
    if body is not None:
        if isinstance(body, (dict, list)):
            data = json.dumps(body, ensure_ascii=False).encode("utf-8")
            h.setdefault("Content-Type", "application/json; charset=utf-8")
        elif isinstance(body, str):
            data = body.encode("utf-8")
        else:
            data = body
    req = urllib.request.Request(url, data=data, headers=h, method=method)
    try:
        with _opener().open(req, timeout=timeout) as r:
            return r.status, r.read()
    except urllib.error.HTTPError as e:
        return e.code, e.read() if e.fp else b""


def http_download(url, timeout=90, on_progress=None):
    """流式下载，返回 (status, bytes)；on_progress(已下字节, 总字节或0) 实时回调。"""
    req = urllib.request.Request(url, headers={"User-Agent": UA}, method="GET")
    try:
        with _opener().open(req, timeout=timeout) as r:
            total = int(r.headers.get("Content-Length") or 0)
            chunks, got = [], 0
            while True:
                chunk = r.read(65536)
                if not chunk:
                    break
                chunks.append(chunk)
                got += len(chunk)
                if on_progress:
                    on_progress(got, total)
            return r.status, b"".join(chunks)
    except urllib.error.HTTPError as e:
        return e.code, e.read() if e.fp else b""


def http_json(method, url, body=None, headers=None, timeout=20):
    code, raw = http_req(method, url, body, headers, timeout)
    text = raw.decode("utf-8", "replace")
    if code >= 400:
        raise IOError("HTTP %d %s" % (code, text[:200]))
    return json.loads(text) if text.strip() else {}


def cut(s, n=140):
    s = str(s)
    return s if len(s) <= n else s[:n] + "…"


# ---------------------------------------------------------------- WebSocket
class WsConn:
    """最小 WebSocket 连接（客户端 masked / 服务端 unmasked）。"""

    def __init__(self, sock, client_side):
        self.sock = sock
        self.client_side = client_side
        self.buf = b""
        self.lock = threading.Lock()
        self.closed = False

    def _read_exact(self, n):
        while len(self.buf) < n:
            chunk = self.sock.recv(65536)
            if not chunk:
                raise IOError("连接已关闭")
            self.buf += chunk
        out, self.buf = self.buf[:n], self.buf[n:]
        return out

    def read_text(self):
        """读一条完整文本消息；ping 自动回 pong；close 返回 None。"""
        payload = b""
        while True:
            head = self._read_exact(2)
            fin = head[0] & 0x80
            op = head[0] & 0x0F
            masked = head[1] & 0x80
            ln = head[1] & 0x7F
            if ln == 126:
                ln = struct.unpack(">H", self._read_exact(2))[0]
            elif ln == 127:
                ln = struct.unpack(">Q", self._read_exact(8))[0]
            mask = self._read_exact(4) if masked else None
            data = self._read_exact(ln) if ln else b""
            if mask:
                data = bytes(b ^ mask[i % 4] for i, b in enumerate(data))
            if op == 8:  # close
                self.close()
                return None
            if op == 9:  # ping
                self._send_frame(0xA, data)
                continue
            if op == 10:  # pong
                continue
            payload += data
            if fin:
                return payload.decode("utf-8", "replace")

    def _send_frame(self, op, data):
        if isinstance(data, str):
            data = data.encode("utf-8")
        head = bytearray([0x80 | op])
        mask_bit = 0x80 if self.client_side else 0
        ln = len(data)
        if ln < 126:
            head.append(mask_bit | ln)
        elif ln < 65536:
            head.append(mask_bit | 126)
            head += struct.pack(">H", ln)
        else:
            head.append(mask_bit | 127)
            head += struct.pack(">Q", ln)
        with self.lock:
            if self.closed:
                raise IOError("连接已关闭")
            if self.client_side:
                mask = os.urandom(4)
                head += mask
                data = bytes(b ^ mask[i % 4] for i, b in enumerate(data))
            self.sock.sendall(bytes(head) + data)

    def send_text(self, text):
        self._send_frame(0x1, text)

    def close(self):
        if self.closed:
            return
        self.closed = True
        try:
            self.sock.shutdown(socket.SHUT_RDWR)
        except Exception:
            pass
        try:
            self.sock.close()
        except Exception:
            pass


def _read_http_head(sock):
    buf = b""
    while b"\r\n\r\n" not in buf:
        chunk = sock.recv(4096)
        if not chunk:
            raise IOError("握手时连接关闭")
        buf += chunk
        if len(buf) > 65536:
            raise IOError("握手响应过大")
    head, _, rest = buf.partition(b"\r\n\r\n")
    return head.decode("iso-8859-1", "replace"), rest


def ws_connect(url, headers=None, timeout=20):
    u = urllib.parse.urlparse(url)
    tls = u.scheme in ("wss", "https")
    host = u.hostname
    port = u.port or (443 if tls else 80)
    if PROXY and not tls:
        pass  # ws 明文走代理意义不大，直接连
    sock = socket.create_connection((host, port), timeout=timeout)
    if tls:
        if PROXY:
            sock.close()
            sock = _proxy_connect(host, port, timeout)
        ctx = ssl.create_default_context()
        sock = ctx.wrap_socket(sock, server_hostname=host)
    sock.settimeout(None)
    path = u.path or "/"
    if u.query:
        path += "?" + u.query
    key = base64.b64encode(os.urandom(16)).decode()
    lines = [
        "GET %s HTTP/1.1" % path,
        "Host: %s:%d" % (host, port),
        "Upgrade: websocket",
        "Connection: Upgrade",
        "Sec-WebSocket-Key: %s" % key,
        "Sec-WebSocket-Version: 13",
        "User-Agent: %s" % UA,
    ]
    if headers:
        for k, v in headers.items():
            lines.append("%s: %s" % (k, v))
    sock.sendall(("\r\n".join(lines) + "\r\n\r\n").encode())
    head, rest = _read_http_head(sock)
    if " 101" not in head.split("\r\n")[0]:
        sock.close()
        raise IOError("WebSocket 握手失败：" + cut(head.split("\r\n")[0], 120))
    conn = WsConn(sock, client_side=True)
    conn.buf = rest
    return conn


def _proxy_connect(host, port, timeout):
    pu = urllib.parse.urlparse(PROXY)
    sock = socket.create_connection((pu.hostname, pu.port or 80), timeout=timeout)
    req = "CONNECT %s:%d HTTP/1.1\r\nHost: %s:%d\r\n\r\n" % (host, port, host, port)
    sock.sendall(req.encode())
    head, _ = _read_http_head(sock)
    if " 200" not in head.split("\r\n")[0]:
        sock.close()
        raise IOError("代理 CONNECT 失败：" + cut(head.split("\r\n")[0], 100))
    return sock


# ---------------------------------------------------------------- 基类
class BaseBot:
    platform = ""

    def __init__(self, core, bot):
        self.core = core
        self.bot = bot  # 配置 dict（引用主配置，改完保存后重建 runtime）
        self.connected = False
        self.status = "未连接"
        self.want_run = False
        self.generation = 0
        self.extra = {}  # 给界面看的附加状态（二维码等），不含密钥

    @property
    def id(self):
        return self.bot["id"]

    @property
    def name(self):
        return self.bot.get("name") or self.id

    def log(self, msg, level="INFO"):
        self.core.log("[%s] %s" % (self.name, msg), level)

    def set_state(self, connected, text):
        self.connected = connected
        self.status = text

    def start(self):
        raise NotImplementedError

    def stop(self):
        self.want_run = False
        self.generation += 1
        self.set_state(False, "未连接")

    def send_text(self, target, text, reply_to=None):
        return False

    def send_image(self, target, data, filename="image.jpg", caption=""):
        return False

    def _thread(self, fn, name):
        t = threading.Thread(target=fn, name=name, daemon=True)
        t.start()
        return t

    def emit(self, group, chat_id, user_id, msg_id, text, mentioned=True,
             kind="text", extra=None):
        self.core.on_message(self, {
            "platform": self.platform, "group": group,
            "chat_id": str(chat_id), "user_id": str(user_id),
            "msg_id": str(msg_id or ""), "text": text or "",
            "mentioned": mentioned, "kind": kind, "extra": extra or {},
        })


# ---------------------------------------------------------------- 微信
class WeixinBot(BaseBot):
    platform = "wechat"
    FIXED_BASE = "https://ilinkai.weixin.qq.com"
    CHANNEL_VERSION = "2.4.10"
    CLIENT_VERSION = (2 << 16) | (4 << 8) | 10

    def __init__(self, core, bot):
        super().__init__(core, bot)
        self.qr_content = ""
        self.pending_verify = None
        self._active_sock = None

    # 登录态存 bot 配置的 wx 字段（本机 config.json）
    @property
    def wx(self):
        return self.bot.setdefault("wx", {})

    def has_login(self):
        return bool(self.wx.get("token"))

    def _base(self):
        b = (self.wx.get("base_url") or "").strip()
        return b.rstrip("/") if b.startswith("https://") else self.FIXED_BASE

    def _headers(self, token=None):
        h = {
            "Content-Type": "application/json",
            "AuthorizationType": "ilink_bot_token",
            "X-WECHAT-UIN": base64.b64encode(
                str(int.from_bytes(os.urandom(4), "big")).encode()).decode(),
            "iLink-App-Id": "bot",
            "iLink-App-ClientVersion": str(self.CLIENT_VERSION),
        }
        if token:
            h["Authorization"] = "Bearer " + token.strip()
        return h

    def _post(self, url, body, token=None, timeout=15):
        code, raw = http_req("POST", url, body, self._headers(token), timeout)
        if code >= 400:
            raise IOError("HTTP %d" % code)
        return json.loads(raw.decode("utf-8", "replace") or "{}")

    def _base_info(self):
        return {"channel_version": self.CHANNEL_VERSION, "bot_agent": "SkyBot/2.0"}

    def start(self):
        self.stop()
        self.want_run = True
        gen = self.generation
        if self.has_login():
            self.log("微信已有登录态，恢复长轮询（不用重新扫码）")
            self._thread(lambda: self._monitor(gen), "wx-monitor")
        else:
            self.set_state(False, "未连接，点「扫码连接」")
            self.want_run = False

    def connect_qr(self):
        self.stop()
        self.want_run = True
        gen = self.generation
        self.pending_verify = None
        self.qr_content = ""
        self.set_state(False, "正在向微信申请二维码…")
        self._thread(lambda: self._qr_flow(gen), "wx-qr")

    def submit_verify(self, code):
        code = (code or "").strip()
        if code:
            self.pending_verify = code
            self.set_state(False, "已提交数字验证码，正在验证…")

    def disconnect(self):
        token, base = self.wx.get("token", ""), self._base()
        self.stop()
        self.bot["wx"] = {}
        self.core.save_config()
        self.qr_content = ""
        self.set_state(False, "已断开，本地登录态已清除")
        self.log("微信已断开，本地登录态已清除")
        if token:
            self._thread(lambda: self._notify(base, token, False), "wx-stop")

    def stop(self):
        super().stop()
        self.qr_content = ""

    def _notify(self, base, token, start):
        try:
            self._post(base + "/ilink/bot/msg/" + ("notifystart" if start else "notifystop"),
                       {"base_info": self._base_info()}, token, 10)
        except Exception:
            pass

    def _qr_flow(self, gen):
        refresh = 0
        try:
            while self.want_run and gen == self.generation:
                body = {"local_token_list": [self.wx["token"]] if self.has_login() else []}
                qr = self._post(self.FIXED_BASE + "/ilink/bot/get_bot_qrcode?bot_type=3",
                                body, None, 15)
                qrcode = qr.get("qrcode", "")
                img = qr.get("qrcode_img_content", "")
                if not qrcode or not img:
                    self.set_state(False, "连接失败：微信没有返回二维码，请重试")
                    return
                self.qr_content = img
                poll_base = self.FIXED_BASE
                self.set_state(False, "请用微信扫描二维码，并在微信里确认连接")
                self.log("微信二维码已生成，等待扫码")
                need_refresh = False
                while self.want_run and gen == self.generation and not need_refresh:
                    url = poll_base + "/ilink/bot/get_qrcode_status?qrcode=" + \
                        urllib.parse.quote(qrcode)
                    if self.pending_verify:
                        url += "&verify_code=" + urllib.parse.quote(self.pending_verify)
                    try:
                        code, raw = http_req("GET", url, None, {
                            "iLink-App-Id": "bot",
                            "iLink-App-ClientVersion": str(self.CLIENT_VERSION)}, 40)
                        if code >= 400:
                            raise IOError("HTTP %d" % code)
                        st = json.loads(raw.decode("utf-8", "replace") or "{}")
                    except Exception as e:
                        if not self.want_run or gen != self.generation:
                            return
                        if self.pending_verify:
                            continue
                        self.log("微信扫码状态查询失败，继续等待：" + cut(e), "WARN")
                        time.sleep(2)
                        continue
                    status = st.get("status", "wait")
                    if status == "wait":
                        pass
                    elif status == "scaned":
                        self.pending_verify = None
                        self.set_state(False, "已扫码，请在微信里确认连接")
                    elif status == "need_verifycode":
                        retry = self.pending_verify is not None
                        self.pending_verify = None
                        self.set_state(False, "数字不对，请重新输入微信里显示的数字"
                                       if retry else "请输入微信里显示的数字验证码")
                        while (self.want_run and gen == self.generation
                               and self.pending_verify is None):
                            time.sleep(0.3)
                        continue
                    elif status == "scaned_but_redirect":
                        host = st.get("redirect_host", "")
                        if re.fullmatch(r"[A-Za-z0-9._-]+", host or ""):
                            poll_base = "https://" + host
                            self.log("微信扫码已重定向到就近节点，继续等待确认")
                        self.set_state(False, "已扫码，请在微信里确认连接")
                    elif status in ("expired", "verify_code_blocked"):
                        refresh += 1
                        self.pending_verify = None
                        if refresh > 3:
                            self.qr_content = ""
                            self.set_state(False, "二维码多次失效，请点「扫码连接」再试")
                            return
                        self.set_state(False, "二维码已过期，正在刷新…")
                        need_refresh = True
                    elif status == "binded_redirect":
                        self.qr_content = ""
                        if self.has_login():
                            self.log("微信提示已绑定本机已有登录态，直接恢复连接")
                            self._thread(lambda: self._monitor(gen), "wx-monitor")
                        else:
                            self.set_state(False, "这个微信已绑定过其他实例，微信没有发新登录态。"
                                                  "请先在微信 ClawBot 插件里解除原绑定，再回来扫码")
                        return
                    elif status == "confirmed":
                        token = st.get("bot_token", "")
                        account = st.get("ilink_bot_id", "")
                        if not token or not account:
                            self.set_state(False, "连接失败：微信确认了但没返回登录态，请重新扫码")
                            return
                        if self.wx.get("account_id") not in ("", None, account):
                            self.bot["wx"] = {}
                        base = st.get("baseurl", "")
                        self.wx.update({
                            "token": token, "account_id": account,
                            "base_url": base if base.startswith("https://") else self.FIXED_BASE,
                            "user_id": st.get("ilink_user_id", self.wx.get("user_id", "")),
                        })
                        self.core.save_config()
                        self.qr_content = ""
                        self.pending_verify = None
                        self.log("微信扫码连接成功，登录态已保存在本机")
                        self._thread(lambda: self._monitor(gen), "wx-monitor")
                        return
                    else:
                        self.log("微信扫码状态未知（%s），继续等待" % status, "WARN")
                    time.sleep(1)
        except Exception as e:
            if self.want_run and gen == self.generation:
                self.set_state(False, "连接失败：申请二维码出错，请检查网络后重试（%s）" % cut(e, 80))
                self.log("微信申请二维码失败：" + cut(e), "ERROR")

    def _monitor(self, gen):
        token, base = self.wx.get("token", ""), self._base()
        self.set_state(True, "已连接（微信 ClawBot），长轮询收消息中")
        self._notify(base, token, True)
        next_timeout, failures = 35, 0
        while self.want_run and gen == self.generation:
            try:
                resp = self._post(base + "/ilink/bot/getupdates", {
                    "get_updates_buf": self.wx.get("cursor", ""),
                    "base_info": self._base_info()}, token, next_timeout + 10)
                lp = resp.get("longpolling_timeout_ms", 0)
                if lp:
                    next_timeout = max(5, min(60, lp // 1000))
                ret, err = resp.get("ret", 0), resp.get("errcode", 0)
                if ret == -14 or err == -14:
                    self.set_state(False, "微信登录已失效，请重新扫码连接")
                    self.log("微信登录失效（errcode -14），已停止长轮询", "WARN")
                    return
                if ret or err:
                    failures += 1
                    self.log("微信收消息接口报错 ret=%s errcode=%s，稍后重试" % (ret, err), "WARN")
                    time.sleep(30 if failures >= 3 else 2)
                    if failures >= 3:
                        failures = 0
                    continue
                failures = 0
                if not self.connected:
                    self.set_state(True, "已连接（微信 ClawBot），长轮询收消息中")
                cursor = resp.get("get_updates_buf", "")
                if cursor and cursor != self.wx.get("cursor"):
                    self.wx["cursor"] = cursor
                    self.core.save_config_soon()
                for m in resp.get("msgs") or []:
                    self._inbound(m)
            except Exception as e:
                if not self.want_run or gen != self.generation:
                    return
                failures += 1
                self.log("微信长轮询失败，稍后重试：" + cut(e), "WARN")
                if self.connected:
                    self.set_state(True, "已连接，网络中断重试中…")
                time.sleep(30 if failures >= 3 else 2)
                if failures >= 3:
                    failures = 0

    def _inbound(self, msg):
        if msg.get("message_type", 1) == 2:
            return
        sender = msg.get("from_user_id", "")
        if not sender:
            return
        owner = self.wx.get("user_id", "")
        if owner and owner != sender:
            self.log("微信收到非绑定账号消息，已忽略")
            return
        text, kind = "", 0
        for item in msg.get("item_list") or []:
            t = item.get("type", 0)
            if t == 1 and (item.get("text_item") or {}).get("text"):
                text, kind = item["text_item"]["text"], 1
                break
            if t == 3:
                v = item.get("voice_item") or {}
                if v.get("text"):
                    text, kind = v["text"], 3
                    break
                kind = 3
            elif t in (2, 4, 5):
                kind = t
        kind_name = {1: "text", 3: "voice", 2: "image"}.get(kind, "other")
        self.emit(False, sender, sender, "", text, True, kind_name,
                  {"context_token": msg.get("context_token", "")})

    def send_text(self, target, text, reply_to=None):
        token = self.wx.get("token", "")
        if not token:
            return False
        ctx = (reply_to or {}).get("context_token", "") if isinstance(reply_to, dict) else ""
        try:
            rest = text or ""
            while rest:
                chunk, rest = rest[:2000], rest[2000:]
                msg = {
                    "from_user_id": "", "to_user_id": target,
                    "client_id": "skybot-" + str(uuid.uuid4()),
                    "message_type": 2, "message_state": 2,
                    "item_list": [{"type": 1, "text_item": {"text": chunk}}],
                }
                if ctx:
                    msg["context_token"] = ctx
                resp = self._post(self._base() + "/ilink/bot/sendmessage",
                                  {"msg": msg, "base_info": self._base_info()}, token, 15)
                if resp.get("ret", 0):
                    raise IOError("微信发送失败 ret=%s %s" % (resp.get("ret"), resp.get("errmsg", "")))
            return True
        except Exception as e:
            self.log("微信回复失败：" + cut(e), "ERROR")
            return False


# ---------------------------------------------------------------- QQ 个人号 OneBot
class OneBotBot(BaseBot):
    platform = "qq"

    def __init__(self, core, bot):
        super().__init__(core, bot)
        self.conn = None
        self.server_sock = None
        self.self_id = ""

    def start(self):
        self.stop()
        self.want_run = True
        gen = self.generation
        cfg = self.bot.get("cfg", {})
        if cfg.get("onebotReverse", True):
            port = int(cfg.get("onebotPort") or 7494)
            self._thread(lambda: self._listen(gen, port), "onebot-listen")
        if (cfg.get("onebotForward") or "").strip():
            self._thread(lambda: self._forward(gen, cfg["onebotForward"].strip(),
                                               (cfg.get("onebotToken") or "").strip()),
                         "onebot-forward")
        if not cfg.get("onebotReverse", True) and not (cfg.get("onebotForward") or "").strip():
            self.set_state(False, "未配置：开反向监听或填正向地址")

    def stop(self):
        super().stop()
        if self.conn:
            self.conn.close()
            self.conn = None
        if self.server_sock:
            port = int(self.bot.get("cfg", {}).get("onebotPort") or 7494)
            try:
                self.server_sock.close()
            except Exception:
                pass
            self.server_sock = None
            # 唤醒阻塞在 accept 的监听线程，让它立刻释放端口
            try:
                w = socket.create_connection(("127.0.0.1", port), timeout=1)
                w.close()
            except Exception:
                pass

    def _listen(self, gen, port):
        srv = None
        last_err = None
        for _ in range(20):  # 快速停启时等旧监听释放端口
            if not self.want_run or gen != self.generation:
                return
            try:
                srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
                srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
                srv.bind(("0.0.0.0", port))
                break
            except OSError as e:
                last_err = e
                srv.close()
                srv = None
                time.sleep(0.5)
        try:
            if srv is None:
                raise last_err
            srv.listen(5)
            srv.settimeout(1)
            self.server_sock = srv
            self.set_state(self.connected, "等待 QQ 个人号连接（OneBot 反向 WS 监听 %d）" % port)
            self.log("QQ 个人号连接监听（兼容 OneBot v11）ws://0.0.0.0:%d" % port)
        except Exception as e:
            self.set_state(False, "监听端口 %d 失败：%s（中文提示：端口可能被占用，换一个端口）"
                           % (port, cut(e, 80)))
            self.log("OneBot 监听失败：" + cut(e), "ERROR")
            return
        token = (self.bot.get("cfg", {}).get("onebotToken") or "").strip()
        while self.want_run and gen == self.generation:
            try:
                client, addr = srv.accept()
            except socket.timeout:
                continue
            except Exception:
                break
            self._thread(lambda c=client, a=addr: self._serve(gen, c, a, token),
                         "onebot-conn")
        try:
            srv.close()
        except Exception:
            pass

    def _serve(self, gen, client, addr, token):
        try:
            client.settimeout(15)
            head, rest = _read_http_head(client)
            if token:
                ok = ("Authorization: Bearer " + token) in head or \
                     ("access_token=" + urllib.parse.quote(token)) in head or \
                     ("access_token=" + token) in head
                if not ok:
                    client.sendall(b"HTTP/1.1 401 Unauthorized\r\n\r\n")
                    client.close()
                    self.log("OneBot 连接被拒：token 不对（%s）" % addr[0], "WARN")
                    return
            m = re.search(r"Sec-WebSocket-Key:\s*(\S+)", head, re.I)
            if not m:
                client.sendall(b"HTTP/1.1 400 Bad Request\r\n\r\n")
                client.close()
                return
            accept = base64.b64encode(hashlib.sha1(
                (m.group(1) + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").encode()).digest()).decode()
            client.sendall(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n"
                            "Connection: Upgrade\r\nSec-WebSocket-Accept: %s\r\n\r\n"
                            % accept).encode())
            client.settimeout(None)
            conn = WsConn(client, client_side=False)
            conn.buf = rest
            if self.conn:
                self.conn.close()
            self.conn = conn
            self.set_state(True, "已连接（QQ 个人号 · OneBot v11）")
            self.log("QQ 个人号已连接（OneBot v11 协议）%s" % addr[0])
            self._pump(gen, conn)
        except Exception as e:
            if self.want_run and gen == self.generation:
                self.log("OneBot 连接结束：" + cut(e), "WARN")
        finally:
            try:
                client.close()
            except Exception:
                pass
            if self.conn is not None and self.conn.sock is client:
                self.conn = None
                if self.want_run and gen == self.generation:
                    port = int(self.bot.get("cfg", {}).get("onebotPort") or 7494)
                    self.set_state(False, "已断开，等待重连（监听 %d）" % port)

    def _forward(self, gen, url, token):
        backoff = 3
        while self.want_run and gen == self.generation:
            try:
                headers = {"Authorization": "Bearer " + token} if token else None
                conn = ws_connect(url, headers)
                self.conn = conn
                self.set_state(True, "已连接（QQ 个人号 · OneBot 正向 WS）")
                self.log("QQ 个人号正向 WS 已连接")
                backoff = 3
                self._pump(gen, conn)
            except Exception as e:
                if not self.want_run or gen != self.generation:
                    return
                self.set_state(False, "正向连接失败：%s，%d 秒后重试" % (cut(e, 80), backoff))
                self.log("OneBot 正向连接失败（中文提示：检查地址和 token，"
                         "对方程序要开正向 WS 服务端）：" + cut(e), "WARN")
            time.sleep(backoff)
            backoff = min(backoff * 2, 60)

    def _pump(self, gen, conn):
        while self.want_run and gen == self.generation:
            msg = conn.read_text()
            if msg is None:
                break
            try:
                ev = json.loads(msg)
            except Exception:
                continue
            self._event(conn, ev)

    def _event(self, conn, ev):
        if ev.get("post_type") == "meta_event":
            if ev.get("self_id"):
                self.self_id = str(ev["self_id"])
            return
        if ev.get("post_type") != "message":
            if ev.get("post_type") == "notice" and ev.get("notice_type") == "group_increase":
                gid = ev.get("group_id")
                if gid and str(ev.get("user_id")) != self.self_id:
                    welcome = self.core.welcome_text(self)
                    if welcome:
                        self._send(conn, "group", gid, welcome)
            return
        if ev.get("self_id"):
            self.self_id = str(ev["self_id"])
        group = ev.get("message_type") == "group"
        user_id = str(ev.get("user_id", ""))
        if user_id and user_id == self.self_id:
            return
        raw = ev.get("raw_message") or ""
        if not raw and isinstance(ev.get("message"), str):
            raw = ev["message"]
        if not raw and isinstance(ev.get("message"), list):
            parts = []
            for seg in ev["message"]:
                t, d = seg.get("type"), seg.get("data") or {}
                if t == "text":
                    parts.append(d.get("text", ""))
                elif t == "at":
                    parts.append("[CQ:at,qq=%s]" % d.get("qq", ""))
                elif t == "image":
                    parts.append("[CQ:image,url=%s]" % d.get("url", ""))
            raw = "".join(parts)
        mentioned = not group
        if self.self_id and ("[CQ:at,qq=%s]" % self.self_id) in raw:
            mentioned = True
        text = re.sub(r"\[CQ:at,qq=[^\]]+\]", "", raw)
        text = re.sub(r"\[CQ:[^\]]+\]", "", text).strip()
        chat_id = str(ev.get("group_id") if group else user_id)
        self.emit(group, chat_id, user_id, ev.get("message_id", ""), text, mentioned,
                  "text", {"group_id": str(ev.get("group_id", ""))})

    def _send(self, conn, kind, target, text):
        action = "send_group_msg" if kind == "group" else "send_private_msg"
        params = {"message": text}
        params["group_id" if kind == "group" else "user_id"] = int(target) \
            if str(target).isdigit() else target
        conn.send_text(json.dumps({"action": action, "params": params,
                                   "echo": "skybot-" + uuid.uuid4().hex[:8]},
                                  ensure_ascii=False))

    def send_text(self, target, text, reply_to=None):
        if not self.conn:
            return False
        kind = "group" if (reply_to or {}).get("group") else "private"
        try:
            rest = text or ""
            while rest:
                chunk, rest = rest[:4500], rest[4500:]
                self._send(self.conn, kind, target, chunk)
            return True
        except Exception as e:
            self.log("QQ 个人号回复失败：" + cut(e), "ERROR")
            return False

    def send_image(self, target, data, filename="image.jpg", caption=""):
        if not self.conn:
            return False
        cq = "[CQ:image,file=base64://%s]" % base64.b64encode(data).decode()
        return self.send_text(target, (caption + "\n" if caption else "") + cq)


# ---------------------------------------------------------------- QQ 官方
class QqOfficialBot(BaseBot):
    platform = "qqofficial"

    def __init__(self, core, bot):
        super().__init__(core, bot)
        self.conn = None
        self.access_token = ""
        self.token_expire = 0
        self.last_seq = 0

    @property
    def cfg(self):
        return self.bot.get("cfg", {})

    @property
    def api_base(self):
        return ("https://sandbox.api.sgroup.qq.com" if self.cfg.get("sandbox")
                else "https://api.sgroup.qq.com")

    def start(self):
        self.stop()
        if not (self.cfg.get("appId") or "").strip() or not (self.cfg.get("appSecret") or "").strip():
            self.set_state(False, "未填写 AppID / AppSecret")
            return
        self.want_run = True
        gen = self.generation
        self.set_state(False, "正在连接 QQ 官方 Bot…")
        self._thread(lambda: self._loop(gen), "qq-official")

    def stop(self):
        super().stop()
        if self.conn:
            self.conn.close()
            self.conn = None
        self.access_token = ""

    def _ensure_token(self):
        if self.access_token and time.time() < self.token_expire - 60:
            return
        resp = http_json("POST", "https://bots.qq.com/app/getAppAccessToken", {
            "appId": self.cfg["appId"].strip(),
            "clientSecret": self.cfg["appSecret"].strip()}, timeout=15)
        tok = resp.get("access_token", "")
        if not tok:
            raise IOError("获取 access_token 失败：" + cut(json.dumps(resp, ensure_ascii=False), 160))
        self.access_token = tok
        self.token_expire = time.time() + int(resp.get("expires_in", 7200))
        self.log("QQ官方Bot access_token 已获取")

    def _loop(self, gen):
        backoff = 3
        while self.want_run and gen == self.generation:
            try:
                self._ensure_token()
                gw = http_json("GET", self.api_base + "/gateway", None,
                               {"Authorization": "QQBot " + self.access_token}, 15)
                url = gw.get("url", "")
                if not url:
                    raise IOError("获取网关地址失败")
                self._gateway(gen, url)
                backoff = 3
            except Exception as e:
                if not self.want_run or gen != self.generation:
                    return
                self.set_state(False, "连接失败：" + cut(e, 100))
                self.log("QQ官方Bot 连接失败（中文提示：检查 AppID/AppSecret、IP 白名单、"
                         "开放平台是否开通单聊/群聊能力）：" + cut(e), "ERROR")
            if not self.want_run or gen != self.generation:
                return
            time.sleep(backoff)
            backoff = min(backoff * 2, 60)

    def _gateway(self, gen, url):
        conn = ws_connect(url)
        self.conn = conn
        self.log("QQ官方Bot 网关已连上，等待鉴权")
        hb_stop = threading.Event()
        try:
            while self.want_run and gen == self.generation:
                msg = conn.read_text()
                if msg is None:
                    break
                o = json.loads(msg)
                op = o.get("op", -1)
                if o.get("s") is not None:
                    self.last_seq = o["s"]
                if op == 10:
                    interval = (o.get("d") or {}).get("heartbeat_interval", 41250) / 1000.0
                    conn.send_text(json.dumps({"op": 2, "d": {
                        "token": "QQBot " + self.access_token,
                        "intents": (1 << 25) | (1 << 30),
                        "shard": [0, 1],
                        "properties": {"$os": "windows", "$browser": "skybot",
                                       "$device": "skybot"}}}))
                    def hb():
                        while not hb_stop.wait(max(5, interval)):
                            try:
                                conn.send_text(json.dumps({"op": 1, "d": self.last_seq}))
                            except Exception:
                                return
                    self._thread(hb, "qq-official-hb")
                elif op == 0:
                    t, d = o.get("t", ""), o.get("d") or {}
                    if t == "READY":
                        self.set_state(True, "已连接（群聊 @ 触发，私聊可直接发）")
                        self.log("QQ官方Bot 已连接 READY")
                    elif t == "RESUMED":
                        self.set_state(True, "已连接（会话恢复）")
                    elif t == "GROUP_AT_MESSAGE_CREATE":
                        author = d.get("author") or {}
                        user = author.get("member_openid") or author.get("user_openid", "")
                        content = re.sub(r"^\s*<@!?[^>]+>\s*", "", d.get("content", "")).strip()
                        self.emit(True, d.get("group_openid", ""), user, d.get("id", ""),
                                  content, True)
                    elif t == "C2C_MESSAGE_CREATE":
                        author = d.get("author") or {}
                        self.emit(False, author.get("user_openid", ""),
                                  author.get("user_openid", ""), d.get("id", ""),
                                  (d.get("content") or "").strip(), True)
                elif op == 7:
                    self.log("QQ官方Bot 网关要求重连")
                    break
                elif op == 9:
                    raise IOError("网关鉴权被拒（op9）：可能没开通单聊/群聊能力，"
                                  "或 IP 不在开放平台白名单")
        finally:
            hb_stop.set()
            conn.close()
            if self.conn is conn:
                self.conn = None

    def send_text(self, target, text, reply_to=None):
        try:
            self._ensure_token()
            group = bool((reply_to or {}).get("group"))
            url = self.api_base + ("/v2/groups/" if group else "/v2/users/") + \
                urllib.parse.quote(str(target)) + "/messages"
            body = {"content": text, "msg_type": 0,
                    "msg_seq": int(time.time() * 1000) % 100000}
            msg_id = (reply_to or {}).get("msg_id", "")
            if msg_id:
                body["msg_id"] = msg_id
            http_json("POST", url, body, {
                "Authorization": "QQBot " + self.access_token,
                "X-Union-Appid": self.cfg.get("appId", "")}, 15)
            return True
        except Exception as e:
            self.log("QQ官方Bot 回复失败（中文提示：被动回复有时间窗，或 IP 白名单/权限问题）："
                     + cut(e), "ERROR")
            return False


# ---------------------------------------------------------------- Discord
class DiscordBot(BaseBot):
    platform = "discord"

    def __init__(self, core, bot):
        super().__init__(core, bot)
        self.conn = None
        self.bot_id = ""
        self.bot_name = ""
        self.session_id = ""
        self.resume_url = ""
        self.last_seq = -1
        self.content_intent = True

    @property
    def token(self):
        return (self.bot.get("cfg", {}).get("token") or "").strip()

    def _api(self, method, path, body=None):
        return http_json(method, "https://discord.com/api/v10" + path, body, {
            "Authorization": "Bot " + self.token,
            "User-Agent": "DiscordBot (SkyBot, 0.6.1)"}, 15)

    def invite_url(self):
        if not self.bot_id:
            return ""
        return ("https://discord.com/oauth2/authorize?client_id=%s&scope=bot"
                "&permissions=274877975552" % self.bot_id)

    def start(self):
        self.stop()
        if not self.token:
            self.set_state(False, "未填写 Bot Token")
            return
        self.want_run = True
        gen = self.generation
        self.set_state(False, "正在连接 Discord…")
        self._thread(lambda: self._loop(gen), "discord")

    def stop(self):
        super().stop()
        if self.conn:
            self.conn.close()
            self.conn = None

    def _loop(self, gen):
        backoff = 3
        while self.want_run and gen == self.generation:
            ready = False
            try:
                if not self.bot_id:
                    me = self._api("GET", "/users/@me")
                    self.bot_id = str(me.get("id", ""))
                    self.bot_name = me.get("username", "")
                    if not self.bot_id:
                        raise IOError("Token 无效，拿不到 Bot 身份")
                    self.log("Discord Bot 身份已确认：" + self.bot_name)
                url = self.resume_url if (self.resume_url and self.session_id) \
                    else "wss://gateway.discord.gg/?v=10&encoding=json"
                ready = self._gateway(gen, url)
                backoff = 3
            except Exception as e:
                if not self.want_run or gen != self.generation:
                    return
                self.set_state(False, "连接失败：" + cut(e, 100))
                self.log("Discord 连接失败（中文提示：检查 Bot Token、网络能否连 "
                         "discord.com，国内网络可能要开代理）：" + cut(e), "ERROR")
            if not self.want_run or gen != self.generation:
                return
            if not ready and self.content_intent and not self.session_id:
                self.content_intent = False
                self.set_state(False, "未开 Message Content Intent，降级重连（只处理 @ 和私聊）")
                self.log("Discord：带消息内容意图连接被拒，已降级。想读普通频道消息，"
                         "去开发者后台 Bot 页打开 MESSAGE CONTENT INTENT 后重启", "WARN")
                continue
            time.sleep(backoff)
            backoff = min(backoff * 2, 60)

    def _gateway(self, gen, url):
        conn = ws_connect(url)
        self.conn = conn
        ready = False
        hb_stop = threading.Event()
        try:
            while self.want_run and gen == self.generation:
                msg = conn.read_text()
                if msg is None:
                    break
                o = json.loads(msg)
                op = o.get("op", -1)
                if o.get("s") is not None:
                    self.last_seq = o["s"]
                if op == 10:
                    interval = (o.get("d") or {}).get("heartbeat_interval", 41250) / 1000.0
                    if self.session_id and self.last_seq >= 0:
                        conn.send_text(json.dumps({"op": 6, "d": {
                            "token": self.token, "session_id": self.session_id,
                            "seq": self.last_seq}}))
                    else:
                        intents = (1 << 0) | (1 << 9) | (1 << 12)
                        if self.content_intent:
                            intents |= (1 << 15)
                        conn.send_text(json.dumps({"op": 2, "d": {
                            "token": self.token, "intents": intents,
                            "properties": {"os": "windows", "browser": "skybot",
                                           "device": "skybot"}}}))
                    def hb():
                        while not hb_stop.wait(max(5, interval)):
                            try:
                                conn.send_text(json.dumps(
                                    {"op": 1, "d": self.last_seq if self.last_seq >= 0 else None}))
                            except Exception:
                                return
                    self._thread(hb, "discord-hb")
                elif op == 0:
                    t, d = o.get("t", ""), o.get("d") or {}
                    if t == "READY":
                        ready = True
                        self.session_id = d.get("session_id", "")
                        self.resume_url = d.get("resume_gateway_url", "")
                        user = d.get("user") or {}
                        self.bot_id = str(user.get("id", self.bot_id))
                        self.bot_name = user.get("username", self.bot_name)
                        self.set_state(True, "已连接（%s）%s" % (
                            self.bot_name,
                            "" if self.content_intent else " · 未开消息内容意图，只处理 @ 和私聊"))
                        self.log("Discord 已连接 READY")
                    elif t == "RESUMED":
                        ready = True
                        self.set_state(True, "已连接（会话恢复）")
                    elif t == "MESSAGE_CREATE":
                        self._message(d)
                elif op == 7:
                    break
                elif op == 9:
                    if not o.get("d"):
                        self.session_id = ""
                        self.resume_url = ""
                        self.last_seq = -1
                    break
        finally:
            hb_stop.set()
            conn.close()
            if self.conn is conn:
                self.conn = None
        return ready

    def _message(self, d):
        author = d.get("author") or {}
        if author.get("bot"):
            return
        user_id = str(author.get("id", ""))
        if user_id == self.bot_id:
            return
        content = (d.get("content") or "").strip()
        guild = bool(d.get("guild_id"))
        mentioned = any(str(m.get("id")) == self.bot_id for m in d.get("mentions") or [])
        content = re.sub(r"<@!?%s>" % re.escape(self.bot_id), "", content).strip()
        if not content:
            return
        self.emit(guild, d.get("channel_id", ""), user_id, d.get("id", ""),
                  content, mentioned or not guild)

    def send_text(self, target, text, reply_to=None):
        try:
            rest, first = text or "", True
            while rest:
                chunk, rest = rest[:1900], rest[1900:]
                body = {"content": chunk}
                msg_id = (reply_to or {}).get("msg_id", "")
                if first and msg_id:
                    body["message_reference"] = {"message_id": msg_id}
                first = False
                self._api("POST", "/channels/%s/messages" % target, body)
            return True
        except Exception as e:
            self.log("Discord 回复失败（中文提示：检查 Bot 在该频道有没有发消息权限、"
                     "Token 是否失效）：" + cut(e), "ERROR")
            return False

    def send_image(self, target, data, filename="image.jpg", caption=""):
        try:
            boundary = "skybot" + uuid.uuid4().hex
            body = b""
            body += ("--%s\r\nContent-Disposition: form-data; name=\"payload_json\"\r\n\r\n%s\r\n"
                     % (boundary, json.dumps({"content": caption}))).encode()
            body += ("--%s\r\nContent-Disposition: form-data; name=\"files[0]\"; "
                     "filename=\"%s\"\r\nContent-Type: application/octet-stream\r\n\r\n"
                     % (boundary, filename)).encode() + data
            body += ("\r\n--%s--\r\n" % boundary).encode()
            code, raw = http_req("POST",
                                 "https://discord.com/api/v10/channels/%s/messages" % target,
                                 body, {"Authorization": "Bot " + self.token,
                                        "Content-Type": "multipart/form-data; boundary=" + boundary},
                                 30)
            if code >= 400:
                raise IOError("HTTP %d %s" % (code, raw[:160]))
            return True
        except Exception as e:
            self.log("Discord 发图片失败：" + cut(e), "ERROR")
            return False


# ---------------------------------------------------------------- Telegram
class TelegramBot(BaseBot):
    platform = "telegram"

    def __init__(self, core, bot):
        super().__init__(core, bot)
        self.username = ""
        self.offset = 0

    @property
    def token(self):
        return (self.bot.get("cfg", {}).get("token") or "").strip()

    def _api(self, method, body=None, timeout=20):
        url = "https://api.telegram.org/bot%s/%s" % (self.token, method)
        return http_json("POST" if body is not None else "GET", url, body, timeout=timeout)

    def start(self):
        self.stop()
        if not self.token:
            self.set_state(False, "未填写 Bot Token")
            return
        self.want_run = True
        gen = self.generation
        self.set_state(False, "正在连接 Telegram…")
        self._thread(lambda: self._loop(gen), "telegram")

    def _loop(self, gen):
        backoff = 3
        while self.want_run and gen == self.generation:
            try:
                if not self.username:
                    me = self._api("getMe", timeout=15).get("result") or {}
                    if not me:
                        raise IOError("Token 无效，拿不到 Bot 身份")
                    self.username = me.get("username", "")
                    self.log("Telegram Bot 身份已确认：@" + self.username)
                    self.set_state(True, "已连接（@%s）" % self.username)
                root = self._api("getUpdates", {
                    "timeout": 25, "offset": self.offset,
                    "allowed_updates": ["message"]}, timeout=40)
                backoff = 3
                for up in root.get("result") or []:
                    self.offset = max(self.offset, up.get("update_id", 0) + 1)
                    m = up.get("message")
                    if m:
                        self._message(m)
            except Exception as e:
                if not self.want_run or gen != self.generation:
                    return
                self.set_state(False, "连接失败：" + cut(e, 100))
                self.log("Telegram 连接失败（中文提示：检查 Token、网络能否连 "
                         "api.telegram.org，国内网络可能需要代理）：" + cut(e), "ERROR")
                time.sleep(backoff)
                backoff = min(backoff * 2, 60)

    def _message(self, m):
        frm = m.get("from") or {}
        if frm.get("is_bot"):
            return
        chat = m.get("chat") or {}
        if not chat:
            return
        group = chat.get("type", "private") != "private"
        text = (m.get("text") or m.get("caption") or "").strip()
        mentioned = not group or (self.username and ("@" + self.username) in text)
        text = text.replace("@" + self.username, "").strip()
        if text:
            self.emit(group, chat.get("id", ""), frm.get("id", ""),
                      m.get("message_id", ""), text, mentioned)

    def send_text(self, target, text, reply_to=None):
        try:
            rest = text or ""
            while rest:
                chunk, rest = rest[:3900], rest[3900:]
                self._api("sendMessage", {"chat_id": target, "text": chunk})
            return True
        except Exception as e:
            self.log("Telegram 回复失败：" + cut(e), "ERROR")
            return False

    def send_image(self, target, data, filename="image.jpg", caption=""):
        try:
            boundary = "skybot" + uuid.uuid4().hex
            body = ("--%s\r\nContent-Disposition: form-data; name=\"chat_id\"\r\n\r\n%s\r\n"
                    % (boundary, target)).encode()
            if caption:
                body += ("--%s\r\nContent-Disposition: form-data; name=\"caption\"\r\n\r\n%s\r\n"
                         % (boundary, caption[:1000])).encode("utf-8")
            body += ("--%s\r\nContent-Disposition: form-data; name=\"photo\"; "
                     "filename=\"%s\"\r\nContent-Type: application/octet-stream\r\n\r\n"
                     % (boundary, filename)).encode() + data
            body += ("\r\n--%s--\r\n" % boundary).encode()
            code, raw = http_req("POST",
                                 "https://api.telegram.org/bot%s/sendPhoto" % self.token,
                                 body, {"Content-Type": "multipart/form-data; boundary=" + boundary},
                                 30)
            if code >= 400:
                raise IOError("HTTP %d" % code)
            return True
        except Exception as e:
            self.log("Telegram 发图片失败：" + cut(e), "ERROR")
            return False


# ---------------------------------------------------------------- Matrix
class MatrixBot(BaseBot):
    platform = "matrix"

    def __init__(self, core, bot):
        super().__init__(core, bot)
        self.user_id = ""
        self.since = ""

    @property
    def cfg(self):
        return self.bot.get("cfg", {})

    @property
    def homeserver(self):
        hs = (self.cfg.get("homeserver") or "").strip().rstrip("/")
        if hs and not hs.startswith("http"):
            hs = "https://" + hs
        return hs

    @property
    def token(self):
        return (self.cfg.get("token") or "").strip()

    def _req(self, method, path, body=None, timeout=20):
        return http_json(method, self.homeserver + path, body,
                         {"Authorization": "Bearer " + self.token}, timeout)

    def start(self):
        self.stop()
        if not self.homeserver or not self.token:
            self.set_state(False, "未填写 homeserver 或 access token")
            return
        self.want_run = True
        self.since = ""
        self.user_id = ""
        gen = self.generation
        self.set_state(False, "正在连接 Matrix…")
        self._thread(lambda: self._loop(gen), "matrix")

    def _loop(self, gen):
        backoff, first = 3, True
        while self.want_run and gen == self.generation:
            try:
                if not self.user_id:
                    who = self._req("GET", "/_matrix/client/v3/account/whoami", timeout=15)
                    self.user_id = who.get("user_id", "")
                    if not self.user_id:
                        raise IOError("token 无效，拿不到账号")
                    self.log("Matrix 账号已确认：" + self.user_id)
                    self.set_state(True, "已连接（%s）" % self.user_id)
                path = "/_matrix/client/v3/sync?timeout=25000"
                if self.since:
                    path += "&since=" + urllib.parse.quote(self.since)
                root = self._req("GET", path, timeout=40)
                self.since = root.get("next_batch", self.since)
                backoff = 3
                if first:
                    first = False
                    continue
                rooms = root.get("rooms") or {}
                for room in (rooms.get("invite") or {}):
                    try:
                        self._req("POST", "/_matrix/client/v3/join/" +
                                  urllib.parse.quote(room, safe=""), {}, 15)
                        self.log("Matrix 已自动加入被邀请的房间")
                    except Exception:
                        pass
                for room, rd in (rooms.get("join") or {}).items():
                    for ev in ((rd.get("timeline") or {}).get("events") or []):
                        if ev.get("type") != "m.room.message":
                            continue
                        sender = ev.get("sender", "")
                        if sender == self.user_id:
                            continue
                        content = ev.get("content") or {}
                        body = (content.get("body") or "").strip()
                        if content.get("msgtype") == "m.text" and body:
                            mentioned = self.user_id in body
                            self.emit(True, room, sender, ev.get("event_id", ""),
                                      body.replace(self.user_id, "").strip(),
                                      mentioned)
            except Exception as e:
                if not self.want_run or gen != self.generation:
                    return
                self.set_state(False, "连接失败：" + cut(e, 100))
                self.log("Matrix 连接失败（中文提示：检查 homeserver 地址和 "
                         "access token）：" + cut(e), "ERROR")
                time.sleep(backoff)
                backoff = min(backoff * 2, 60)

    def send_text(self, target, text, reply_to=None):
        try:
            txn = "skybot%d%d" % (int(time.time() * 1000), int.from_bytes(os.urandom(2), "big"))
            self._req("PUT", "/_matrix/client/v3/rooms/%s/send/m.room.message/%s"
                      % (urllib.parse.quote(str(target), safe=""), txn),
                      {"msgtype": "m.text", "body": text})
            return True
        except Exception as e:
            self.log("Matrix 回复失败：" + cut(e), "ERROR")
            return False

    def send_image(self, target, data, filename="image.jpg", caption=""):
        try:
            code, raw = http_req(
                "POST", self.homeserver + "/_matrix/media/v3/upload?filename=" +
                urllib.parse.quote(filename), data,
                {"Authorization": "Bearer " + self.token, "Content-Type": "image/jpeg"}, 30)
            if code >= 400:
                raise IOError("HTTP %d" % code)
            mxc = json.loads(raw.decode("utf-8", "replace")).get("content_uri", "")
            if not mxc:
                raise IOError("上传媒体没返回地址")
            txn = "skybot%d" % int(time.time() * 1000)
            self._req("PUT", "/_matrix/client/v3/rooms/%s/send/m.room.message/%s"
                      % (urllib.parse.quote(str(target), safe=""), txn),
                      {"msgtype": "m.image", "body": caption or filename, "url": mxc,
                       "info": {"mimetype": "image/jpeg", "size": len(data)}})
            return True
        except Exception as e:
            self.log("Matrix 发图片失败：" + cut(e), "ERROR")
            return False


BOT_CLASSES = {
    "wechat": WeixinBot, "qq": OneBotBot, "qqofficial": QqOfficialBot,
    "discord": DiscordBot, "telegram": TelegramBot, "matrix": MatrixBot,
}
