#!/usr/bin/env bash
# Serendipity · 构建脚本(不依赖 Gradle / Android Studio,只需要 JDK + Android SDK)
# 用法:./build.sh          -> 输出 build/Serendipity-1.0.apk
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_HOME:-$HOME/.local/asdk}"
BT="$SDK/build-tools/34.0.0"
PLATFORM="$SDK/platforms/android-34/android.jar"
export JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/jdk-11}"
JAVAC="$JAVA_HOME/bin/javac"
KEYTOOL="$JAVA_HOME/bin/keytool"

if [ ! -f "$PLATFORM" ]; then
  echo "找不到 Android SDK: $SDK" >&2
  exit 1
fi

OUT="$ROOT/build"
rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex"

echo "==> 1/6 编译资源"
"$BT/aapt2" compile --dir "$ROOT/app/res" -o "$OUT/res.zip"

echo "==> 2/6 链接资源 + 生成 R.java"
"$BT/aapt2" link \
  -o "$OUT/base.apk" \
  -I "$PLATFORM" \
  --manifest "$ROOT/app/AndroidManifest.xml" \
  -R "$OUT/res.zip" \
  --java "$OUT/gen" \
  --min-sdk-version 24 \
  --target-sdk-version 34 \
  --version-code 100 \
  --version-name 1.0 \
  --auto-add-overlay

echo "==> 3/6 编译 Java"
find "$ROOT/app/java" "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
"$JAVAC" -encoding UTF-8 -source 8 -target 8 -nowarn \
  -bootclasspath "$PLATFORM" \
  -d "$OUT/classes" @"$OUT/sources.txt"

echo "==> 4/6 转 dex"
find "$OUT/classes" -name '*.class' > "$OUT/classes.txt"
"$BT/d8" --lib "$PLATFORM" --min-api 24 --release \
  --output "$OUT/dex" @"$OUT/classes.txt"

echo "==> 5/6 打包"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
(cd "$OUT/dex" && zip -q "$OUT/unsigned.apk" classes.dex)
"$BT/zipalign" -p -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

echo "==> 6/6 签名"
# 签名密钥不进仓库(.gitignore 里排掉了)。
# 自己构建时会自动生成一个"仅本地调试用"的密钥:
#   想换成自己的正式签名,设置环境变量 SERENDIPITY_KS / SERENDIPITY_KS_PASS / SERENDIPITY_KS_ALIAS
KS="${SERENDIPITY_KS:-$ROOT/keystore/debug.keystore}"
# 这个默认口令只配"本地调试密钥"用。keystore 本身被 .gitignore 排除,
# 单有口令没用;想换正式签名请设置 SERENDIPITY_KS / SERENDIPITY_KS_PASS。
# 注意:一旦换了密钥,已安装的旧版本就无法覆盖升级(签名不一致),只能卸载重装。
KS_PASS="${SERENDIPITY_KS_PASS:-qingtu}"
KS_ALIAS="${SERENDIPITY_KS_ALIAS:-serendipity}"
if [ ! -f "$KS" ]; then
  mkdir -p "$(dirname "$KS")"
  echo "==> 生成仅本地调试用的签名密钥: $KS"
  "$KEYTOOL" -genkeypair -v -keystore "$KS" -alias "$KS_ALIAS" \
    -keyalg RSA -keysize 2048 -validity 10950 \
    -storepass "$KS_PASS" -keypass "$KS_PASS" \
    -dname "CN=Serendipity, OU=Dev, O=Serendipity, L=Tokyo, S=Tokyo, C=JP" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$KS" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
  --out "$OUT/Serendipity-1.0.apk" "$OUT/aligned.apk"
"$BT/apksigner" verify --print-certs "$OUT/Serendipity-1.0.apk" | head -3

rm -f "$OUT/unsigned.apk" "$OUT/aligned.apk" "$OUT/base.apk" "$OUT/res.zip" "$OUT/classes.txt" "$OUT/sources.txt"
rm -rf "$OUT/dex" "$OUT/classes" "$OUT/gen" "$OUT/gen"

echo
echo "完成: $OUT/Serendipity-1.0.apk  ($(du -h "$OUT/Serendipity-1.0.apk" | cut -f1))"
