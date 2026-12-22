#!/bin/bash
# Build manual do ParadaCerta (sem Gradle): aapt2 + javac + d8 + zipalign + apksigner
set -e
BASE="$(cd "$(dirname "$0")/.." && pwd)"
export JAVA_HOME="$BASE/tools/jdk-17.0.21.1+2"
export PATH="$JAVA_HOME/bin:$PATH"
SDK="$BASE/tools/android-sdk"
BT="$SDK/build-tools/34.0.0"
ANDROID_JAR="$SDK/platforms/android-34/android.jar"
SRC="$BASE/app/src/main"
OUT="$BASE/app/build"
rm -rf "$OUT" && mkdir -p "$OUT/res" "$OUT/gen" "$OUT/classes" "$OUT/dex"

echo "== aapt2 compile =="
"$BT/aapt2" compile --dir "$SRC/res" -o "$OUT/res/res.zip"

echo "== aapt2 link =="
"$BT/aapt2" link -o "$OUT/unsigned.apk" -I "$ANDROID_JAR" \
  --manifest "$SRC/AndroidManifest.xml" \
  --java "$OUT/gen" \
  --min-sdk-version 26 --target-sdk-version 34 \
  --version-code 10 --version-name 0.10 \
  "$OUT/res/res.zip"

echo "== javac =="
find "$SRC/java" "$OUT/gen" -name "*.java" > "$OUT/sources.txt"
javac -encoding UTF-8 -source 17 -target 17 -cp "$ANDROID_JAR" -d "$OUT/classes" @"$OUT/sources.txt"

echo "== d8 =="
"$BT/d8" --lib "$ANDROID_JAR" --min-api 26 --output "$OUT/dex" \
  $(find "$OUT/classes" -name "*.class")

echo "== empacotar classes.dex =="
cd "$OUT/dex" && zip -q "$OUT/unsigned.apk" classes.dex

echo "== zipalign =="
"$BT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

echo "== chave debug + apksigner =="
if [ ! -f "$BASE/tools/debug.keystore" ]; then
  keytool -genkeypair -keystore "$BASE/tools/debug.keystore" -storepass android \
    -alias androiddebugkey -keypass android -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=ParadaCerta,C=BR" >/dev/null 2>&1
fi
mkdir -p "$BASE/files"
"$BT/apksigner" sign --ks "$BASE/tools/debug.keystore" --ks-pass pass:android \
  --ks-key-alias androiddebugkey --key-pass pass:android \
  --out "$BASE/files/ParadaCerta-v0.10-debug.apk" "$OUT/aligned.apk"

echo "== verificar =="
"$BT/apksigner" verify --verbose "$BASE/files/ParadaCerta-v0.10-debug.apk" | head -4
"$BT/aapt2" dump badging "$BASE/files/ParadaCerta-v0.10-debug.apk" | head -5
ls -lh "$BASE/files/ParadaCerta-v0.10-debug.apk"
