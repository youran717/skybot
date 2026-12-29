#!/bin/sh
# SkyBOT Linux / Termux 安装脚本（版本 0.5.7）。
#
# 两种用法：
# 1) 已经解压好安装包，在解压目录里运行：  ./install.sh
# 2) 还没下载，一条命令装（自动下载最新 Linux 包再装）：
#      curl -fsSL https://raw.githubusercontent.com/youran717/skybot/main/linux/install.sh | sh
#    也可以用环境变量指定包地址：SKYBOT_TARBALL_URL=<tar.gz 地址> sh install.sh
#
# 装到哪里：默认 ~/skybot（可用 SKYBOT_HOME 改），数据在 ~/skybot/skybot-data，
# 更新覆盖程序文件不动 skybot-data。装完生成 skybot 启动命令：
# Termux 放 $PREFIX/bin，Linux 放 ~/.local/bin。
set -eu

VERSION="0.5.7"
DEST="${SKYBOT_HOME:-$HOME/skybot}"
IS_TERMUX=0
case "${PREFIX:-}" in
  *com.termux*) IS_TERMUX=1 ;;
esac
if command -v termux-info >/dev/null 2>&1; then IS_TERMUX=1; fi

# ---------- 找源码目录（解压目录里跑 / 管道里跑自动下载） ----------
SRC=""
case "$0" in
  */install.sh|install.sh)
    CAND=$(CDPATH= cd -- "$(dirname -- "$0")" 2>/dev/null && pwd || echo "")
    if [ -n "$CAND" ] && [ -f "$CAND/app/main.py" ]; then SRC="$CAND"; fi
    ;;
esac
if [ -z "$SRC" ]; then
  URL="${SKYBOT_TARBALL_URL:-https://github.com/youran717/skybot/releases/download/v$VERSION/skybot-linux-$VERSION.tar.gz}"
  TMP=$(mktemp -d)
  trap 'rm -rf "$TMP"' EXIT INT TERM
  echo "正在下载 SkyBOT Linux 包：$URL"
  if command -v curl >/dev/null 2>&1; then
    curl -fL "$URL" -o "$TMP/skybot.tar.gz"
  elif command -v wget >/dev/null 2>&1; then
    wget -O "$TMP/skybot.tar.gz" "$URL"
  else
    echo "没有 curl 也没有 wget，下不了安装包。" >&2
    echo "Termux 先运行：pkg install curl" >&2
    echo "Debian/Ubuntu 先运行：sudo apt install curl" >&2
    exit 1
  fi
  mkdir -p "$TMP/unpack"
  tar -xzf "$TMP/skybot.tar.gz" -C "$TMP/unpack" --strip-components=1
  SRC="$TMP/unpack"
fi

# ---------- 检查 / 安装 Python ----------
if ! command -v python3 >/dev/null 2>&1 && ! command -v python >/dev/null 2>&1; then
  if [ "$IS_TERMUX" = 1 ]; then
    echo "没找到 Python，正在用 pkg 安装…"
    pkg install -y python
  else
    echo "没找到 Python 3，请先装好再运行本脚本：" >&2
    echo "  Debian/Ubuntu: sudo apt install python3 python3-pip" >&2
    echo "  Fedora:        sudo dnf install python3 python3-pip" >&2
    echo "  Arch:          sudo pacman -S python python-pip" >&2
    exit 1
  fi
fi
PY=$(command -v python3 || command -v python)
if ! "$PY" -m pip --version >/dev/null 2>&1; then
  if [ "$IS_TERMUX" = 1 ]; then
    echo "pip 不可用，正在安装 python-pip…（装不上也不影响 SkyBOT 本体，只是插件依赖装不了）"
    pkg install -y python-pip || "$PY" -m ensurepip --upgrade || true
  else
    echo "提醒：pip 不可用，插件依赖会装不了。Debian/Ubuntu 可运行：sudo apt install python3-pip"
  fi
fi

# ---------- 复制程序文件（不动已有 skybot-data） ----------
mkdir -p "$DEST"
if [ "$SRC" != "$DEST" ]; then
  cp -R "$SRC/app" "$DEST/"
  for f in skybot start.sh install.sh README.md skybot.service; do
    if [ -f "$SRC/$f" ]; then cp "$SRC/$f" "$DEST/$f"; fi
  done
  if [ -d "$SRC/examples" ]; then cp -R "$SRC/examples" "$DEST/"; fi
fi
chmod +x "$DEST/skybot" "$DEST/start.sh" "$DEST/install.sh" 2>/dev/null || true
mkdir -p "$DEST/skybot-data"

# ---------- 生成 skybot 启动命令 ----------
if [ "$IS_TERMUX" = 1 ] && [ -n "${PREFIX:-}" ]; then
  BIN_DIR="$PREFIX/bin"
else
  BIN_DIR="$HOME/.local/bin"
fi
mkdir -p "$BIN_DIR"
ln -sf "$DEST/skybot" "$BIN_DIR/skybot"

echo ""
echo "SkyBOT $VERSION 安装完成。"
echo "  程序目录：$DEST"
echo "  数据目录：$DEST/skybot-data（更新覆盖程序时不会动它）"
echo "  启动命令：skybot"
case ":$PATH:" in
  *":$BIN_DIR:"*) ;;
  *)
    echo "  注意：$BIN_DIR 不在 PATH 里，先运行这一句再用 skybot 命令："
    echo "    export PATH=\"$BIN_DIR:\$PATH\""
    echo "  或者直接运行：$DEST/start.sh"
    ;;
esac
echo ""
echo "启动：  skybot"
echo "然后浏览器打开终端里打印的地址（默认 http://127.0.0.1:7493）。"
echo "停止：在运行 SkyBOT 的终端按 Ctrl+C。"
