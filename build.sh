#!/bin/bash
# Sky Bot 构建脚本（不依赖任何本机私有文件）
#
# 需要：JDK 11+、Android SDK（build-tools + platforms/android-30）
# 环境变量：
#   JAVA_HOME            JDK 路径（不填则用 PATH 里的 java）
#   ANDROID_SDK          Android SDK 路径（或 ANDROID_HOME）
#   BUILD_TOOLS_VERSION  build-tools 版本，默认自动选最新
#   OUT_APK              输出 APK 路径，默认 ./youranbot-v2.apk
#   YOURANBOT_KEYSTORE   签名 keystore 路径（不填则生成 debug 签名，仅供测试，
#                        与正式版签名不同，不能覆盖安装正式版）
#   YOURANBOT_KEY_ALIAS  keystore 别名，默认 youranbot
#   YOURANBOT_KEYSTORE_PASS / YOURANBOT_KEY_PASS  密码（不填则交互询问/用 debug）
set -euo pipefail
cd "$(dirname "$0")"
APP="$PWD"
OUT="${OUT_APK:-$APP/youranbot-v2.apk}"
SDK_JAR="${OUT_SDK_JAR:-$APP/youranbot-plugin-sdk.jar}"

if [ -n "${JAVA_HOME:-}" ]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
SDK="${ANDROID_SDK:-${ANDROID_HOME:-}}"
if [ -z "$SDK" ]; then echo "请设置 ANDROID_SDK 指向 Android SDK 目录" >&2; exit 1; fi
if [ -n "${BUILD_TOOLS_VERSION:-}" ]; then
  BT="$SDK/build-tools/$BUILD_TOOLS_VERSION"
else
  BT="$(ls -d "$SDK"/build-tools/*/ | sort -V | tail -1)"
  BT="${BT%/}"
fi
ANDROID_JAR="$SDK/platforms/android-30/android.jar"
[ -f "$ANDROID_JAR" ] || ANDROID_JAR="$(ls "$SDK"/platforms/*/android.jar | sort -V | tail -1)"
echo "build-tools: $BT"
echo "android.jar: $ANDROID_JAR"

rm -rf build && mkdir -p build/classes build/dex
"$BT/aapt" package -f -M AndroidManifest.xml -S res -A assets -I "$ANDROID_JAR" -F build/base.apk
find src -name '*.java' > build/sources.txt
javac -encoding UTF-8 -source 8 -target 8 -classpath "$ANDROID_JAR" \
  -d build/classes @build/sources.txt
"$BT/d8" --lib "$ANDROID_JAR" --min-api 26 --output build/dex \
  $(find build/classes -name '*.class')
cp build/base.apk build/unsigned.apk
(cd build/dex && zip -q ../unsigned.apk classes.dex)
# 内嵌 CPython 3.14（arm64）：启动器 + libpython + ssl/sqlite 依赖库
# extractNativeLibs=true，安装时解压到 nativeLibraryDir，启动器从那里执行
if [ -d lib ]; then zip -q -r build/unsigned.apk lib; fi
"$BT/zipalign" -f -p 4 build/unsigned.apk build/aligned.apk

if [ -n "${YOURANBOT_KEYSTORE:-}" ]; then
  KS="$YOURANBOT_KEYSTORE"
  ALIAS="${YOURANBOT_KEY_ALIAS:-youranbot}"
  KS_PASS="${YOURANBOT_KEYSTORE_PASS:-}"
  KEY_PASS="${YOURANBOT_KEY_PASS:-$KS_PASS}"
  if [ -z "$KS_PASS" ]; then echo "请设置 YOURANBOT_KEYSTORE_PASS" >&2; exit 1; fi
else
  echo "未设置 YOURANBOT_KEYSTORE，使用 debug 签名（不能覆盖正式版）"
  KS="$APP/build/debug.keystore"
  ALIAS="androiddebugkey"
  KS_PASS="android"; KEY_PASS="android"
  keytool -genkeypair -keystore "$KS" -alias "$ALIAS" -keyalg RSA -keysize 2048 \
    -validity 10000 -storepass "$KS_PASS" -keypass "$KEY_PASS" \
    -dname "CN=YouranBot Debug" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$KS" --ks-key-alias "$ALIAS" \
  --ks-pass "pass:$KS_PASS" --key-pass "pass:$KEY_PASS" \
  --out "$OUT" build/aligned.apk
"$BT/apksigner" verify --print-certs "$OUT" | head -3
"$BT/aapt" dump badging "$OUT" | grep -E "package:|application:|launchable"
unzip -l "$OUT"
ls -lh "$OUT"

# 插件已改 Python（plugin.json + main.py），不再产出 Java SDK jar
