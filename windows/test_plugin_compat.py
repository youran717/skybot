# -*- coding: utf-8 -*-
"""本地自动化测试：AstrBot 插件导入/指令/面板/schema/路径穿越 + SkyBOT 旧格式不破坏。"""
import io
import json
import os
import shutil
import sys
import tempfile
import types
import zipfile

ROOT = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(ROOT, "app"))
import platforms  # noqa: E402
from api import Api  # noqa: E402
from main import Core  # noqa: E402

fails = []


def check(name, cond, extra=""):
    print(("PASS " if cond else "FAIL ") + name
          + (" " + str(extra) if extra and not cond else ""))
    if not cond:
        fails.append(name)


class FakeHandler:
    client_address = ("127.0.0.1", 12345)
    headers = {"X-Skybot": "1"}


def zip_dir(src, arc_prefix):
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as z:
        for root, dirs, files in os.walk(src):
            dirs[:] = [d for d in dirs if d != "__pycache__"]
            for f in files:
                p = os.path.join(root, f)
                z.write(p, arc_prefix + "/" + os.path.relpath(p, src))
    return buf.getvalue()


def zip_files(files):
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as z:
        for name, content in files.items():
            z.writestr(name, content)
    return buf.getvalue()


data_dir = tempfile.mkdtemp(prefix="skybot-test-")
try:
    core = Core(data_dir)
    api = Api(core, "<html></html>")
    handler = FakeHandler()
    bot = core.config["bots"][0]
    rt = types.SimpleNamespace(id=bot["id"], name=bot["name"], bot=bot,
                               connected=True,
                               send_text=lambda *a, **k: True)

    def simulate(text, group=False):
        collector = []
        core._handle(rt, {"platform": bot["platform"], "group": group,
                          "chat_id": "g1" if group else "u1",
                          "user_id": "u1", "user_name": "测试用户",
                          "msg_id": "1", "text": text, "mentioned": True,
                          "kind": "text", "extra": {}},
                     reply_collector=collector)
        return collector

    # 1. SkyBOT 旧格式不破坏（内置 hello）
    replies = simulate("/hello")
    check("SkyBOT hello 指令", any("Python 插件" in r for r in replies), replies)
    state = core.public_state()
    hello = next(p for p in state["plugins"] if p["id"] == "hello")
    check("无 pages 的插件不显示面板入口", hello["hasPages"] is False, hello)
    check("无 schema 的插件无配置入口", hello["hasSchema"] is False, hello)

    # 2. 导入示例 AstrBot zip（一层目录）
    example = os.path.join(ROOT, "examples", "astrbot_plugin_skybot_demo")
    result = api._install_plugin_zip(
        zip_dir(example, "astrbot_plugin_skybot_demo"))
    check("示例 AstrBot 插件导入", result["ok"] and result["format"] == "astrbot",
          result)
    check("示例带面板+schema", result["hasPages"] and result["hasSchema"], result)
    pid = result["id"]

    # 3. AstrBot 指令（async generator yield + config + 参数）
    replies = simulate("/skybotdemo")
    check("AstrBot 指令回复", any("你好，测试用户" in r for r in replies), replies)
    replies = simulate("/skybotdemo 3")
    check("AstrBot 指令 int 参数", any(r.count("演示") >= 3 for r in replies),
          replies)
    replies = simulate("/demoecho 你好世界")
    check("AstrBot 指令 str 参数", any("你说的是：你好世界" in r for r in replies),
          replies)

    # 4. schema 读取/保存/校验，保存后运行时 self.config 同步
    code, data = api.handle(handler, "GET", "/api/plugins/config",
                            {"id": [pid]}, {})
    check("读 schema+config", code == 200 and "greeting" in data["schema"]
          and data["config"]["greeting"] == "你好", data)
    code, data = api.handle(handler, "POST", "/api/plugins/config", {},
                            {"id": pid, "config": {"greeting": "哈喽",
                                                   "repeat": "2",
                                                   "mode": "fun",
                                                   "tags": ["a", "b"],
                                                   "advanced": {"ratio": "0.5"}}})
    check("保存 schema 配置并转换类型",
          code == 200 and data["config"]["repeat"] == 2
          and data["config"]["advanced"]["ratio"] == 0.5, data)
    replies = simulate("/skybotdemo")
    check("保存后指令用新配置", any("哈喽，测试用户" in r for r in replies),
          replies)
    code, data = api.handle(handler, "POST", "/api/plugins/config", {},
                            {"id": pid, "config": {"mode": "不存在的模式"}})
    check("options 非法值被拒", code == 400, (code, data))

    # 5. pages 面板：入口、bridge 注入、路径穿越拦截
    state = core.public_state()
    demo = next(p for p in state["plugins"] if p["id"] == pid)
    check("有 pages 显示面板入口", demo["hasPages"] is True
          and demo["pages"][0]["name"] == "dashboard", demo)
    code, payload = api.handle(
        handler, "GET", "/plugin-pages/%s/dashboard/" % pid, {}, {})[:2]
    html = payload[1].decode("utf-8") if isinstance(payload, tuple) else ""
    check("面板页可打开且注入 bridge",
          code == 200 and "SkyBotPluginPage" in html
          and "AstrBotPluginPage" in html and "getConfig" in html, code)
    for evil in ("/plugin-pages/%s/dashboard/../../config.json" % pid,
                 "/plugin-pages/%s/dashboard/%%2e%%2e%%2f%%2e%%2e%%2fconfig.json" % pid,
                 "/plugin-pages/%s/nope/" % pid,
                 "/plugin-pages/hello/dashboard/"):
        code, _ = api.handle(handler, "GET", evil, {}, {})[:2]
        check("路径穿越/无面板拦截 " + evil, code == 404, code)

    # 6. requirements.txt 依赖提示/pip 装（mock pip，不真装）
    pip_calls = []
    core.pip_run = lambda args, timeout=300: (pip_calls.append(args), (0, ""))[1]
    dep_zip = zip_files({
        "metadata.yaml": "name: astrbot_plugin_dep\ndesc: 依赖测试\nversion: 0.1\n",
        "main.py": (
            "from astrbot.api.star import Star\n"
            "from astrbot.api.event import filter\n"
            "class Main(Star):\n"
            "    @filter.command_group('grp')\n"
            "    def grp(self):\n        pass\n"
            "    @grp.command('sub')\n"
            "    async def sub(self, event):\n"
            "        yield event.plain_result('子指令通了')\n"),
        "requirements.txt": "# 注释\ndemo-pkg==1.0\n",
    })
    result = api._install_plugin_zip(dep_zip)
    check("requirements 触发 pip 装",
          bool(pip_calls) and "demo-pkg==1.0" in pip_calls[0]
          and "依赖已安装" in result["note"], (pip_calls, result))
    replies = simulate("/grp sub")
    check("command_group 子指令", any("子指令通了" in r for r in replies), replies)

    # 7. 填链接导入：直接 zip 链接 + GitHub 仓库源码兜底（mock 网络）
    example_zip = zip_dir(example, "astrbot_plugin_skybot_demo")
    orig_req, orig_json = platforms.http_req, platforms.http_json
    try:
        platforms.http_req = lambda m, u, **k: (200, example_zip)
        result = api._install_plugin_link("https://example.com/demo.zip")
        check("zip 链接导入", result["ok"] and result["id"] == pid, result)

        def no_release(*a, **k):
            raise IOError("HTTP 404")
        platforms.http_json = no_release
        result = api._install_plugin_link(
            "https://github.com/someone/astrbot_plugin_skybot_demo")
        check("GitHub 仓库链接导入（源码 zip 兜底）",
              result["ok"] and result["format"] == "astrbot", result)

        # 8. 插件市场双切换：SkyBOT 市场只显示 skybot-plugin topic
        api._market_cache = {}
        platforms.http_json = lambda *a, **k: {"items": [
            {"name": "skybot-plugin-a", "description": "A",
             "owner": {"login": "me"}, "html_url": "https://github.com/me/a",
             "topics": ["skybot-plugin"], "stargazers_count": 3},
            {"name": "astrbot_plugin_b", "description": "B",
             "owner": {"login": "other"}, "html_url": "https://github.com/o/b",
             "topics": ["astrbot"], "stargazers_count": 9}]}
        code, data = api.handle(handler, "GET", "/api/plugins/market",
                                {"source": ["skybot"]}, {})
        check("SkyBOT 市场只显示 skybot-plugin topic",
              code == 200 and data["source"] == "skybot"
              and len(data["items"]) == 1 and data["total"] == 1
              and data["items"][0]["name"] == "skybot-plugin-a"
              and data["items"][0]["format"] == "skybot", data)

        # 9. AstrBot 市场：官方索引字典形态解析 + 搜索 + 星标排序
        api._market_cache = {}
        platforms.http_json = lambda *a, **k: {
            "$meta": {"name": "AstrBot Official Plugin Market"},
            "me/astrbot_plugin_low": {
                "author": "me", "name": "astrbot_plugin_low",
                "display_name": "低星插件", "desc": "简介一", "version": "1.0",
                "repo": "https://github.com/me/astrbot_plugin_low",
                "download_url": "https://example.com/low.zip", "stars": 2},
            "you/astrbot_plugin_high": {
                "author": "you", "name": "astrbot_plugin_high",
                "display_name": "高星插件", "desc": "简介二", "version": "2.0",
                "repo": "https://github.com/you/astrbot_plugin_high",
                "download_url": "https://example.com/high.zip", "stars": 99}}
        code, data = api.handle(handler, "GET", "/api/plugins/market",
                                {"source": ["astrbot"]}, {})
        check("AstrBot 市场解析/星标排序/字段齐全",
              code == 200 and data["total"] == 2
              and data["items"][0]["displayName"] == "高星插件"
              and data["items"][0]["author"] == "you"
              and data["items"][0]["stars"] == 99
              and data["items"][0]["format"] == "astrbot"
              and data["items"][0]["downloadUrl"].endswith(".zip"), data)
        code, data = api.handle(handler, "GET", "/api/plugins/market",
                                {"source": ["astrbot"], "q": ["低星"]}, {})
        check("AstrBot 市场搜索过滤",
              code == 200 and data["total"] == 1
              and data["items"][0]["name"] == "astrbot_plugin_low", data)

        # 10. 应用内更新：挑 Windows exe 资产 + digest 解析；GB 状态字段
        from api import parse_astrbot_market, pick_windows_asset
        asset = pick_windows_asset({"assets": [
            {"name": "skybot-0.5.1.apk", "size": 10,
             "browser_download_url": "https://example.com/a.apk"},
            {"name": "skybot-windows-0.5.1.exe", "size": 2048,
             "digest": "sha256:" + "a" * 64,
             "browser_download_url": "https://example.com/w.exe"},
            {"name": "skybot-linux-0.5.1.tar.gz", "size": 30,
             "browser_download_url": "https://example.com/l.tgz"}]})
        check("更新资产只挑 windows exe 且解析 sha256",
              asset["name"] == "skybot-windows-0.5.1.exe"
              and asset["sha256"] == "a" * 64 and asset["sizeMB"] > 0, asset)
        check("AstrBot 索引列表形态也兼容",
              len(parse_astrbot_market([{"name": "astrbot_plugin_x",
                                          "repo": "https://github.com/a/x",
                                          "stars": 1}])) == 1)
        st = core.public_state()["stats"]
        check("系统状态 GB 一位小数字段齐全",
              all(k in st for k in ("dataSizeGB", "logSizeGB", "memoryTotalGB",
                                    "memoryUsedGB", "diskTotalGB",
                                    "diskUsedGB"))
              and st["diskTotalGB"] > 0, st)
    finally:
        platforms.http_req, platforms.http_json = orig_req, orig_json
finally:
    shutil.rmtree(data_dir, ignore_errors=True)

print()
if fails:
    print("FAILED:", fails)
    sys.exit(1)
print("ALL PASS")
