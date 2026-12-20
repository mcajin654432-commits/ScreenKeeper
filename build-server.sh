#!/usr/bin/env bash
# 编译 app_process 端的小 jar（dex 打包进主 APK 的 assets）
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_SDK:-/root/xfer/sdk}"
BT="$SDK/build-tools/35.0.0"
PLATFORM="$SDK/platforms/android-36/android.jar"
SRC="$ROOT/server/src"
OUT="$ROOT/build/server"

rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/dex"

echo "==> javac (server)"
find "$SRC" -name '*.java' > "$OUT/sources.txt"
javac -encoding UTF-8 -source 11 -target 11 -nowarn \
  -classpath "$PLATFORM" \
  -d "$OUT/classes" \
  @"$OUT/sources.txt"

echo "==> d8 (server)"
find "$OUT/classes" -name '*.class' > "$OUT/classes.txt"
"$BT/d8" --release --min-api 26 --lib "$PLATFORM" \
  --output "$OUT/dex" \
  $(cat "$OUT/classes.txt")

# 打成 jar（zip + classes.dex），与 scrcpy-server 完全一致的加载方式
mkdir -p "$ROOT/app/assets"
python3 - "$OUT/dex/classes.dex" "$ROOT/app/assets/keeper-server.jar" <<'PY'
import sys, zipfile
dex, jar = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(jar, 'w', zipfile.ZIP_DEFLATED) as z:
    z.write(dex, 'classes.dex')
print("jar:", jar)
PY
ls -la "$ROOT/app/assets/keeper-server.jar"
echo "DONE -> app/assets/keeper-server.jar"
