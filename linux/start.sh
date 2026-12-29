#!/bin/sh
# 在安装目录里直接启动：./start.sh [--no-browser] [--port 7493]
set -e
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
exec "$ROOT/skybot" "$@"
