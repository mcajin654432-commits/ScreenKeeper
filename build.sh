#!/usr/bin/env bash
# 不依赖 Gradle 的直编脚本：aapt2 -> javac -> d8 -> zipalign -> apksigner
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_SDK:-/root/xfer/sdk}"
BT="$SDK/build-tools/35.0.0"
PLATFORM="$SDK/platforms/android-36/android.jar"
# 本机是 aarch64，x86_64 版 aapt2 需要 qemu 转译；debian 自带 aapt2 读不了 android-36 的资源表
mkdir -p /tmp/aapt2x && cp -f "$BT/aapt2" /tmp/aapt2x/aapt2 && chmod +x /tmp/aapt2x/aapt2
A2="qemu-x86_64-static -L /usr/x86_64-linux-gnu /tmp/aapt2x/aapt2"
# zipalign 同样是 x86_64，用系统自带的 aarch64 版
ZIPALIGN=/usr/lib/android-sdk/build-tools/debian/zipalign
OUT="$ROOT/build"
APP="$ROOT/app"
LIBS="$ROOT/libs/jars"

rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex" "$OUT/res"

echo "==> 1/6 编译资源"
$A2 compile --dir "$APP/res" -o "$OUT/res/res.zip"

echo "==> 2/6 链接资源 + 生成 R.java"
$A2 link \
  -o "$OUT/base.apk" \
  -I "$PLATFORM" \
  --manifest "$APP/AndroidManifest.xml" \
  --java "$OUT/gen" \
  --min-sdk-version 26 \
  --target-sdk-version 34 \
  --version-code 16 --version-name 2.3 \
  -A "$APP/assets" \
  "$OUT/res/res.zip"

echo "==> 3/6 javac"
find "$APP/src" "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
javac -encoding UTF-8 -source 11 -target 11 -nowarn \
  -classpath "$PLATFORM:$LIBS/shizuku-api.jar:$LIBS/shizuku-aidl.jar:$LIBS/shizuku-provider.jar:$LIBS/shizuku-shared.jar" \
  -d "$OUT/classes" \
  @"$OUT/sources.txt"

echo "==> 4/6 d8"
find "$OUT/classes" -name '*.class' > "$OUT/classes.txt"
"$BT/d8" --release --min-api 26 --lib "$PLATFORM" \
  --output "$OUT/dex" \
  $(cat "$OUT/classes.txt") \
  "$LIBS/shizuku-api.jar" "$LIBS/shizuku-aidl.jar" \
  "$LIBS/shizuku-provider.jar" "$LIBS/shizuku-shared.jar"

echo "==> 5/6 打包 dex 进 apk"
python3 - "$OUT/base.apk" "$OUT/dex/classes.dex" "$OUT/unsigned.apk" <<'PY'
import sys, zipfile, shutil
base, dex, dst = sys.argv[1], sys.argv[2], sys.argv[3]
shutil.copyfile(base, dst)
with zipfile.ZipFile(dst, 'a', zipfile.ZIP_DEFLATED) as z:
    z.write(dex, 'classes.dex')
print("dex injected:", dex)
PY

echo "==> 6/6 对齐 + 签名"
KS="$ROOT/keystore.jks"
if [ ! -f "$KS" ]; then
  keytool -genkeypair -v -keystore "$KS" -alias yg -keyalg RSA -keysize 2048 \
    -validity 36500 -storepass ygpass -keypass ygpass \
    -dname "CN=YG ScreenKeeper, OU=YG, O=YG, L=CN, ST=CN, C=CN" >/dev/null 2>&1
fi

"$ZIPALIGN" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:ygpass --key-pass pass:ygpass \
  --ks-key-alias yg --v1-signing-enabled true --v2-signing-enabled true \
  --out "$OUT/ScreenKeeper.apk" "$OUT/aligned.apk"
"$BT/apksigner" verify --print-certs "$OUT/ScreenKeeper.apk" | head -4

ls -la "$OUT/ScreenKeeper.apk"
echo "DONE -> $OUT/ScreenKeeper.apk"
