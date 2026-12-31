#!/usr/bin/env bash
# 无 Gradle 的构建脚本：javac + d8 + aapt2 + zipalign + apksigner
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SDK="${ANDROID_HOME:?set ANDROID_HOME}"
BT="$SDK/build-tools/34.0.0"
PLATFORM="$SDK/platforms/android-35/android.jar"
JDK="${JAVA_HOME:?set JAVA_HOME}"
APIJAR="$ROOT/tools/lib/libxposed-api-102.jar"
OUT="$ROOT/build/apk"
export PATH="$JDK/bin:$PATH"

rm -rf "$ROOT/build/classes" "$ROOT/build/dex" "$OUT"
mkdir -p "$ROOT/build/classes" "$ROOT/build/dex" "$OUT"

# 1. javac
"$JDK/bin/javac" -source 17 -target 17 -encoding UTF-8 \
  -classpath "$PLATFORM:$APIJAR" \
  -d "$ROOT/build/classes" \
  "$ROOT"/app/src/main/java/com/helmd/meipiannowm/*.java

# 2. d8 -> classes.dex
find "$ROOT/build/classes" -name '*.class' > "$ROOT/build/classes.list"
"$BT/d8" --release --min-api 26 --lib "$PLATFORM" --output "$ROOT/build/dex" @"$ROOT/build/classes.list"

# 3. aapt2 资源 + 清单
"$BT/aapt2" compile --dir "$ROOT/app/src/main/res" -o "$ROOT/build/res.zip"
"$BT/aapt2" link \
  -I "$PLATFORM" \
  --manifest "$ROOT/app/src/main/AndroidManifest.xml" \
  --min-sdk-version 26 --target-sdk-version 34 \
  -o "$ROOT/build/base.apk" \
  "$ROOT/build/res.zip"

# 4. 打包 dex + META-INF/xposed
cp "$ROOT/build/base.apk" "$OUT/unsigned.apk"
( cd "$OUT" && "$JDK/bin/jar" uf unsigned.apk -C "$ROOT/build/dex" classes.dex
  ( cd "$ROOT/app/src/main/resources" && "$JDK/bin/jar" uf "$OUT/unsigned.apk" META-INF ) )

# 5. zipalign + 签名
"$BT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
KS="$ROOT/tools/debug.keystore"
if [ ! -f "$KS" ]; then
  "$JDK/bin/keytool" -genkeypair -keystore "$KS" -alias nowm -keyalg RSA -keysize 2048 \
    -validity 10000 -storepass android -keypass android \
    -dname "CN=MeipianNoWm, OU=lab, O=helmd, L=lab, S=lab, C=CN"
fi
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
  --out "$OUT/meipian-nowm-1.0.0.apk" "$OUT/aligned.apk"

echo "built: $OUT/meipian-nowm-1.0.0.apk"
