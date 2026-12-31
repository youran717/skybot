# -*- coding: utf-8 -*-
"""Linux / Termux 版本地测试：横幅、GB 字段、应用内更新下载（本地假 Release）。

不连外网：起一个本地 HTTP 服务冒充 GitHub Release 接口和下载地址，
通过 SKYBOT_UPDATE_API_URL 环境变量指过去。
"""
import hashlib
import io
import json
import os
import sys
import tarfile
import zipfile
import tempfile
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

ROOT = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(ROOT, "app"))

fails = []


def check(name, cond, extra=""):
    print(("PASS " if cond else "FAIL ") + name
          + (" " + str(extra) if extra and not cond else ""))
    if not cond:
        fails.append(name)


# ---------- 假 Release ----------
buf = io.BytesIO()
with tarfile.open(fileobj=buf, mode="w:gz") as tar:
    for arc, data in (("skybot-linux-9.9.9/README.md",
                       b"skybot linux test package\n" * 200),
                      ("skybot-linux-9.9.9/app/main.py",
                       b"# new version\n"),
                      ("skybot-linux-9.9.9/skybot-data/evil.txt",
                       b"must not overwrite data\n")):
        info = tarfile.TarInfo(arc)
        info.size = len(data)
        tar.addfile(info, io.BytesIO(data))
PKG = buf.getvalue()
PKG_SHA = hashlib.sha256(PKG).hexdigest()
RELEASE = {}
# AstrBot 市场假索引（官方规范字典形态）+ 一个可安装的 AstrBot 插件 zip
_plug_buf = io.BytesIO()
with zipfile.ZipFile(_plug_buf, "w") as _z:
    _z.writestr("astrbot_plugin_demo_market/metadata.yaml",
                "name: astrbot_plugin_demo_market\n"
                "display_name: 市场演示插件\nversion: 1.2.3\n"
                "author: demo\ndesc: 市场安装测试插件\n"
                "repo: https://github.com/demo/astrbot_plugin_demo_market\n")
    _z.writestr("astrbot_plugin_demo_market/main.py",
                "from astrbot.api.star import Star\n"
                "from astrbot.api.event import filter\n\n"
                "class DemoMarket(Star):\n"
                "    @filter.command('demomarket')\n"
                "    async def demomarket(self, event):\n"
                "        yield event.plain_result('ok')\n")
PLUG_ZIP = _plug_buf.getvalue()
ASTRBOT_MARKET = {}


class FakeGitHub(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def do_GET(self):
        if self.path == "/releases/latest":
            body = json.dumps(RELEASE).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        elif self.path == "/astrbot-market.json":
            body = json.dumps(ASTRBOT_MARKET).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        elif self.path == "/astrbot_plugin_demo_market.zip":
            self.send_response(200)
            self.send_header("Content-Length", str(len(PLUG_ZIP)))
            self.end_headers()
            self.wfile.write(PLUG_ZIP)
        elif self.path == "/skybot-linux-9.9.9.tar.gz":
            self.send_response(200)
            self.send_header("Content-Length", str(len(PKG)))
            self.end_headers()
            self.wfile.write(PKG)
        else:
            self.send_response(404)
            self.end_headers()


server = ThreadingHTTPServer(("127.0.0.1", 0), FakeGitHub)
port = server.server_address[1]
RELEASE.update({
    "tag_name": "v9.9.9",
    "html_url": "http://127.0.0.1:%d/releases/v9.9.9" % port,
    "assets": [
        {"name": "skybot-windows-9.9.9.exe", "size": 123,
         "browser_download_url": "http://127.0.0.1:%d/win.exe" % port},
        {"name": "skybot-linux-9.9.9.tar.gz", "size": len(PKG),
         "digest": "sha256:" + PKG_SHA,
         "browser_download_url":
             "http://127.0.0.1:%d/skybot-linux-9.9.9.tar.gz" % port},
    ],
})
ASTRBOT_MARKET.update({
    "$meta": {"schema_version": 1, "name": "AstrBot Official Plugin Market"},
    "demo/astrbot_plugin_demo_market": {
        "author": "demo", "name": "astrbot_plugin_demo_market",
        "display_name": "市场演示插件", "version": "1.2.3",
        "repo": "https://github.com/demo/astrbot_plugin_demo_market",
        "desc": "市场安装测试插件", "stars": 42,
        "download_url":
            "http://127.0.0.1:%d/astrbot_plugin_demo_market.zip" % port},
    "someone/astrbot_plugin_other": {
        "author": "someone", "name": "astrbot_plugin_other",
        "display_name": "另一个插件", "version": "0.1.0",
        "repo": "https://github.com/someone/astrbot_plugin_other",
        "desc": "只有仓库地址", "stars": 7},
})
os.environ["SKYBOT_ASTRBOT_MARKET_URL"] = \
    "http://127.0.0.1:%d/astrbot-market.json" % port
os.environ["SKYBOT_UPDATE_API_URL"] = \
    "http://127.0.0.1:%d/releases/latest" % port
os.environ["SKYBOT_UPDATE_NO_RESTART"] = "1"
INSTALL_DIR = tempfile.mkdtemp(prefix="skybot-install-test-")
os.environ["SKYBOT_INSTALL_DIR"] = INSTALL_DIR
threading.Thread(target=server.serve_forever, daemon=True).start()

import main as sky_main  # noqa: E402
from api import (Api, friendly_update_error, parse_astrbot_market,
                 parse_releases_atom, pick_linux_asset)  # noqa: E402
from main import Core  # noqa: E402

# ---------- 横幅 ----------
check("横幅云朵字符画非空", len(sky_main.CLOUD_ASCII) >= 20)
check("横幅 SKYBOT 大字", len(sky_main.WORD_ASCII) == 5
      and "____" in sky_main.WORD_ASCII[0])
banner_text = "\n".join(sky_main.CLOUD_ASCII + sky_main.WORD_ASCII)
check("横幅无中文", not any("一" <= c <= "鿿" for c in banner_text))
check("版本 1.0.0", sky_main.VERSION == "1.0.0")
check("默认端口 7493", sky_main.DEFAULT_PORT == 7493)

# ---------- GB 字段 ----------
data_dir = tempfile.mkdtemp(prefix="skybot-linux-test-")
core = Core(data_dir)
state = core.public_state()
st = state["stats"]
for key in ("dataSizeGB", "logSizeGB", "memoryTotalGB", "memoryUsedGB",
            "memoryFreeGB", "diskTotalGB", "diskUsedGB", "diskFreeGB"):
    check("stats 有 %s 且一位小数" % key,
          key in st and round(st[key], 1) == st[key], st.get(key))
check("内存总量 > 0", st["memoryTotalGB"] > 0, st["memoryTotalGB"])
check("存储总量 > 0", st["diskTotalGB"] > 0, st["diskTotalGB"])
check("旧 MB 字段保留", "dataSizeMB" in st and "logSizeMB" in st)

# ---------- 应用内更新 ----------
_atom = parse_releases_atom(
    '<?xml version="1.0"?><feed xmlns="http://www.w3.org/2005/Atom">'
    '<entry><title>SkyBOT 9.9.9</title><link rel="alternate" '
    'href="https://github.com/youran717/skybot/releases/tag/v9.9.9"/>'
    '<updated>2026-12-30T00:00:00Z</updated></entry></feed>')
check("atom 解析最新标签", _atom["tag_name"] == "v9.9.9", _atom)
_atom_asset = pick_linux_asset(_atom)
check("atom 无附件按标签拼 Linux 包地址",
      _atom_asset["name"] == "skybot-linux-9.9.9.tar.gz"
      and _atom_asset["url"].endswith(
          "/releases/download/v9.9.9/skybot-linux-9.9.9.tar.gz"),
      _atom_asset)
check("限流报错只中文无英文原文",
      friendly_update_error(Exception(
          'HTTP 403 {"message":"API rate limit exceeded"}'))
      == "检查更新失败，网络繁忙，稍后再试。")
asset = pick_linux_asset(RELEASE)
check("挑中 Linux 包", asset and asset["name"] == "skybot-linux-9.9.9.tar.gz")
check("读到 digest sha256", asset and asset["sha256"] == PKG_SHA)

api = Api(core, "<html></html>")


class FakeHandler:
    client_address = ("127.0.0.1", 12345)
    headers = {"X-Skybot": "1"}


# Linux AstrBot 式登录（1.0.0 起只有 Linux/Termux 网页要登录）：固定 skybot + 初始密码，长会话
_token = api.login("skybot", core.initial_password)
check("初始密码登录", bool(_token))
check("错用户名拒绝", api.login("admin", core.initial_password) is None)
FakeHandler.headers = {"X-Skybot": "1",
                       "Cookie": "skybot_session=" + _token}


handler = FakeHandler()
code, resp = api.handle(handler, "GET", "/api/settings/check-update", {}, {})
check("check-update 有新版", code == 200 and resp.get("hasUpdate") is True, resp)
check("check-update 带 Linux 包信息",
      bool(resp.get("asset")) and resp["asset"]["sizeMB"] > 0, resp)

code, resp = api.handle(handler, "POST", "/api/settings/download-update",
                        {}, {})
check("download-update 已启动", code == 200 and resp.get("started"), resp)
status = {}
for _ in range(100):
    code, resp = api.handle(handler, "GET", "/api/settings/update-status",
                            {}, {})
    status = resp["update"]
    if status["status"] in ("done", "error"):
        break
    time.sleep(0.1)
check("下载完成", status.get("status") == "done", status)
check("进度 100%", status.get("percent") == 100, status)
check("sha256 校验通过", status.get("verified") is True
      and status.get("sha256") == PKG_SHA, status)
dest = os.path.join(data_dir, "updates", "skybot-linux-9.9.9.tar.gz")
check("包下到数据目录 updates/", os.path.isfile(dest)
      and open(dest, "rb").read() == PKG, dest)
check("下载后直接安装到安装目录",
      open(os.path.join(INSTALL_DIR, "app", "main.py")).read()
      == "# new version\n")
check("安装不动 skybot-data",
      not os.path.exists(os.path.join(INSTALL_DIR, "skybot-data",
                                      "evil.txt")))
check("完成提示含直接安装",
      "直接安装" in status.get("message", ""), status.get("message"))

# ---------- 插件市场双切换 ----------
parsed = parse_astrbot_market(ASTRBOT_MARKET)
check("AstrBot 市场解析 2 条（跳过 $meta）", len(parsed) == 2, parsed)
check("AstrBot 市场按星标降序", parsed[0]["stars"] == 42, parsed)
check("AstrBot 市场字段齐全",
      parsed[0]["displayName"] == "市场演示插件"
      and parsed[0]["author"] == "demo"
      and parsed[0]["description"] == "市场安装测试插件"
      and parsed[0]["format"] == "astrbot", parsed[0])
code, resp = api.handle(handler, "GET", "/api/plugins/market",
                        {"source": ["astrbot"]}, {})
check("market?source=astrbot 返回列表",
      code == 200 and resp.get("source") == "astrbot"
      and resp.get("total") == 2, resp)
code, resp = api.handle(handler, "GET", "/api/plugins/market",
                        {"source": ["astrbot"], "q": ["演示"]}, {})
check("AstrBot 市场搜索过滤", resp.get("total") == 1, resp)
code, resp = api.handle(handler, "POST", "/api/plugins/install-link",
                        {}, {"repo": parsed[0]["downloadUrl"]})
check("AstrBot 市场点安装走导入逻辑",
      code == 200 and bool(resp.get("name")), resp)
check("市场插件已装进插件目录",
      any("demo_market" in pid for pid in core.plugin_meta),
      list(core.plugin_meta))

server.shutdown()
print()
if fails:
    print("FAILED:", fails)
    sys.exit(1)
print("ALL PASS")
