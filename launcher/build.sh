#!/bin/bash
# Builds build/launcher.apk with the Android SDK tools directly (no Gradle).
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}"
export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home}"
export PATH="$JAVA_HOME/bin:$SDK/build-tools/35.0.0:$PATH"
JAR="$SDK/platforms/android-30/android.jar"
DATA=../prototype/data
[ -f "$DATA/shows.js" ] || { echo "No show data yet. Run: node scripts/fetch-shows.mjs"; exit 1; }
rm -rf build/out && mkdir -p build/out/classes build/out/assets
# Show data, pictures and logos come from the fetch script
node -e 'const fs=require("fs");const w={};new Function("window",fs.readFileSync(process.argv[1],"utf8"))(w);fs.writeFileSync(process.argv[2],JSON.stringify(w.SHOW_DATA))' "$DATA/shows.js" build/out/assets/shows.json
[ -f "$DATA/details.js" ] && node -e 'const fs=require("fs");const w={};new Function("window",fs.readFileSync(process.argv[1],"utf8"))(w);fs.writeFileSync(process.argv[2],JSON.stringify(w.SHOW_DETAILS))' "$DATA/details.js" build/out/assets/details.json
# Live search needs the TMDB key inside the app so don't share the finished file. NO_KEY=1 leaves it out.
[ -n "${NO_KEY:-}" ] || node -e 'process.loadEnvFile("../.env");require("fs").writeFileSync(process.argv[1],process.env.TMDB_TOKEN||"",{mode:0o600})' build/out/assets/tmdb.key
cp -R "$DATA/img" "$DATA/icon" build/out/assets/
[ -d "$DATA/logo" ] && cp -R "$DATA/logo" build/out/assets/
# Your own channel pictures (launcher/logo) replace the fetched ones. None come with the project
mkdir -p build/out/assets/logo && for f in logo/*.png; do [ -f "$f" ] && cp "$f" build/out/assets/logo/; done || true
[ -d "$DATA/daytime" ] && cp "$DATA"/daytime/*.jpg build/out/assets/img/
# Your own show pictures (launcher/show), named by title, win over any other
for f in show/*.jpg; do [ -f "$f" ] && cp "$f" "build/out/assets/img/own-${f##*/}"; done || true
cp -R ../prototype/sound build/out/assets/
cp ../scripts/services.json build/out/assets/
[ -f "$DATA/popular.json" ] && cp "$DATA/popular.json" build/out/assets/
[ -f "$DATA/screensavers.json" ] && cp "$DATA/screensavers.json" build/out/assets/
cp icons-LICENSE.txt build/out/assets/
[ -f "$DATA/tmdb.svg" ] || { echo "The TMDB logo is missing, and TMDB's terms ask apps to show it. Run node scripts/fetch-shows.mjs again."; exit 1; }
sed 's/<svg /<svg width="1094" height="142" /' "$DATA/tmdb.svg" > build/out/tmdb.svg
# sips comes with macOS. Elsewhere this needs rsvg-convert
if command -v sips >/dev/null; then sips -s format png build/out/tmdb.svg --out build/out/assets/tmdb.png >/dev/null; else rsvg-convert build/out/tmdb.svg -o build/out/assets/tmdb.png; fi
CODE=$(date +%s); CODE=$((CODE / 60))
aapt2 compile --dir res -o build/out/res.zip
aapt2 link -o build/out/base.apk -I "$JAR" --manifest AndroidManifest.xml -A build/out/assets --java build/out/gen \
  --version-code "$CODE" --version-name "0.2" build/out/res.zip
javac -nowarn -Xlint:-options -source 8 -target 8 -bootclasspath "$JAR:$SDK/build-tools/35.0.0/core-lambda-stubs.jar" -d build/out/classes $(find src build/out/gen -name '*.java')
d8 --release --min-api 25 --lib "$JAR" --output build/out $(find build/out/classes -name '*.class')
(cd build/out && zip -qj base.apk classes.dex)
zipalign -f 4 build/out/base.apk build/out/aligned.apk
# Updates must be signed with the same key, so this file is kept. Without it the launcher has to be uninstalled first.
[ -f signing/debug.keystore ] || { mkdir -p signing; keytool -genkeypair -keystore signing/debug.keystore -storepass android -keypass android -alias debug \
  -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug" 2>/dev/null; }
apksigner sign --ks signing/debug.keystore --ks-pass pass:android --out build/launcher.apk build/out/aligned.apk
echo "Built launcher/build/launcher.apk ($(du -h build/launcher.apk | cut -f1 | tr -d ' '))"
