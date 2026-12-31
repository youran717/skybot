# -*- coding: utf-8 -*-
"""打包 SkyBOT Windows 免安装 exe：启动器(PE) + 尾部 stored zip payload。"""
import io
import os
import shutil
import subprocess
import sys
import zipfile

ROOT = os.path.dirname(os.path.abspath(__file__))
APP = os.path.join(ROOT, "app")
VENDOR = os.path.join(ROOT, "vendor")
ZIG = os.path.expanduser("~/workspace/toolchain/zig-x86_64-linux-0.14.1/zig")
OUT = os.path.expanduser("~/workspace/your_files/skybot-windows-1.0.0-setup-fix4.exe")
VERSION = "1.0.0"


def build_ui():
    tpl = open(os.path.join(ROOT, "ui_template.html"), encoding="utf-8").read()
    css = open(os.path.join(ROOT, "preview.css"), encoding="utf-8").read()
    # 去掉预览的演示二维码样式（正式版用真二维码）
    css = css.replace('content:"演示二维码"', 'content:""')
    js = open(os.path.join(ROOT, "ui.js"), encoding="utf-8").read()
    html = tpl.replace("{{CSS}}", css).replace("{{JS}}", js)
    with open(os.path.join(APP, "ui.html"), "w", encoding="utf-8") as f:
        f.write(html)
    print("ui.html", len(html))


def build_payload():
    shutil.copy(os.path.join(VENDOR, "qrcodegen.py"), os.path.join(APP, "qrcodegen.py"))
    pip_wheel = next(f for f in os.listdir(VENDOR) if f.startswith("pip-"))
    shutil.copy(os.path.join(VENDOR, pip_wheel), os.path.join(APP, "pip.whl"))
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_STORED) as z:
        embed = zipfile.ZipFile(os.path.join(
            VENDOR, "python-3.12.8-embed-amd64.zip"))
        for name in embed.namelist():
            if name == "python.cat":
                continue
            data = embed.read(name)
            if name == "python312._pth":
                data = (b"python312.zip\r\n.\r\n..\\app\r\n..\\pipboot\r\n"
                        b"..\\pylibs\r\n#import site\r\n")
            z.writestr("runtime/" + name, data)
        for name in ("main.py", "api.py", "astrbot_io.py", "astrbot_compat.py",
                     "platforms.py", "pluginapi.py",
                     "qrcodegen.py", "ui.html", "pip.whl", "logo.png"):
            z.write(os.path.join(APP, name), "app/" + name)
        z.write(os.path.join(ROOT, "launcher", "webview2", "WebView2Loader.dll"), "WebView2Loader.dll")
        z.comment = b"SKYBOT_PAYLOAD_V1 " + VERSION.encode()
    payload = buf.getvalue()
    print("payload", len(payload))
    return payload


def build_icon():
    try:
        from PIL import Image
        logo = os.path.expanduser("~/workspace/skybot-repo/logo.png")
        img = Image.open(logo).convert("RGBA")
        ico = os.path.join(ROOT, "launcher", "skybot.ico")
        img.save(ico, sizes=[(16, 16), (32, 32), (48, 48), (256, 256)])
        rc = os.path.join(ROOT, "launcher", "skybot.rc")
        with open(rc, "w") as f:
            f.write('1 ICON "skybot.ico"\n')
        res = os.path.join(ROOT, "launcher", "skybot.res")
        r = subprocess.run([ZIG, "rc", "/fo", res, rc],
                           capture_output=True, text=True, cwd=os.path.join(ROOT, "launcher"))
        print("zig rc", r.returncode, r.stderr[-300:])
        return res if r.returncode == 0 and os.path.exists(res) else None
    except Exception as e:
        print("icon failed", e)
        return None


def main():
    build_ui()
    payload = build_payload()
    res = build_icon()
    launcher = os.path.join(ROOT, "launcher", "launcher.c")
    exe_tmp = os.path.join(ROOT, "launcher", "skybot-launcher.exe")
    cmd = [ZIG, "cc", "-target", "x86_64-windows-gnu", "-O2",
           "-Wl,--subsystem,windows",
           "-o", exe_tmp, launcher, "-luser32", "-lole32", "-lws2_32", "-lgdi32",
           "-lshell32", "-lcomctl32", "-ladvapi32", "-luuid"]
    if res:
        cmd.append(res)
    r = subprocess.run(cmd, capture_output=True, text=True)
    print("zig cc windows", r.returncode, r.stderr[-2000:])
    if r.returncode != 0:
        sys.exit(1)
    with open(exe_tmp, "rb") as f:
        exe = f.read()
    with open(OUT, "wb") as f:
        f.write(exe)
        f.write(payload)
    print("OUT", OUT, len(exe) + len(payload))
    # Linux 版启动器（测解压逻辑用）
    linux_bin = os.path.join(ROOT, "launcher", "skybot-launcher-linux")
    r = subprocess.run([ZIG, "cc", "-O2", "-o", linux_bin, launcher],
                       capture_output=True, text=True)
    print("zig cc linux", r.returncode, r.stderr[-500:])
    if r.returncode == 0:
        with open(linux_bin, "rb") as f:
            data = f.read()
        test_bin = os.path.join(ROOT, "launcher", "skybot-test-linux")
        with open(test_bin, "wb") as f:
            f.write(data)
            f.write(payload)
        os.chmod(test_bin, 0o755)
        print("test bin", test_bin)


if __name__ == "__main__":
    main()
