# -*- coding: utf-8 -*-
"""打包 SkyBOT Linux / Termux 版：拼 ui.html + 打 tar.gz。

产物：~/workspace/your_files/skybot-linux-1.0.0.tar.gz
包内顶层目录 skybot-linux-1.0.0/，含 install.sh、skybot 启动脚本、
start.sh、skybot.service、README.md、app/、examples/。
"""
import hashlib
import os
import tarfile

ROOT = os.path.dirname(os.path.abspath(__file__))
APP = os.path.join(ROOT, "app")
VERSION = "1.0.0"
TOP = "skybot-linux-" + VERSION
OUT = os.path.expanduser("~/workspace/your_files/%s-test.tar.gz" % TOP)
EXEC_FILES = {"install.sh", "skybot", "start.sh"}


def build_ui():
    tpl = open(os.path.join(ROOT, "ui_template.html"), encoding="utf-8").read()
    css = open(os.path.join(ROOT, "preview.css"), encoding="utf-8").read()
    css = css.replace('content:"演示二维码"', 'content:""')
    js = open(os.path.join(ROOT, "ui.js"), encoding="utf-8").read()
    html = tpl.replace("{{CSS}}", css).replace("{{JS}}", js)
    with open(os.path.join(APP, "ui.html"), "w", encoding="utf-8") as f:
        f.write(html)
    print("ui.html", len(html))


def collect():
    files = []
    for name in ("install.sh", "skybot", "start.sh", "skybot.service",
                 "README.md"):
        files.append((os.path.join(ROOT, name), name))
    for name in ("main.py", "api.py", "astrbot_io.py", "astrbot_compat.py",
                 "platforms.py", "pluginapi.py", "qrcodegen.py", "ui.html"):
        files.append((os.path.join(APP, name), "app/" + name))
    ex = os.path.join(ROOT, "examples")
    for root, dirs, names in os.walk(ex):
        dirs[:] = [d for d in dirs if d != "__pycache__"]
        for name in sorted(names):
            path = os.path.join(root, name)
            files.append((path, os.path.relpath(path, ROOT)))
    return files


def main():
    build_ui()
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with tarfile.open(OUT, "w:gz") as tar:
        for path, rel in collect():
            info = tar.gettarinfo(path, TOP + "/" + rel)
            info.mode = 0o755 if os.path.basename(rel) in EXEC_FILES else 0o644
            info.uid = info.gid = 0
            info.uname = info.gname = ""
            with open(path, "rb") as f:
                tar.addfile(info, f)
    data = open(OUT, "rb").read()
    print("OUT", OUT, len(data))
    print("sha256", hashlib.sha256(data).hexdigest())


if __name__ == "__main__":
    main()
