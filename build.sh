#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

rm -rf classes out
mkdir -p classes out/dex out/apk

echo "== deps =="
mkdir -p lib
[ -f lib/android.jar ] || curl -sSLo lib/android.jar https://raw.githubusercontent.com/Sable/android-platforms/master/android-34/android.jar
[ -f lib/api.jar ] || curl -sSLo lib/api.jar https://repo1.maven.org/maven2/de/robv/android/xposed/api/82/api-82.jar
[ -f lib/r8.jar ] || curl -sSLo lib/r8.jar https://storage.googleapis.com/r8-releases/raw/main/r8.jar
if [ ! -x lib/aapt2 ]; then
  curl -sSLo aapt2.jar "https://dl.google.com/dl/android/maven2/com/android/tools/build/aapt2/8.5.2-11315950/aapt2-8.5.2-11315950-linux.jar"
  mkdir -p aapt2x && (cd aapt2x && unzip -oq ../aapt2.jar)
  cp aapt2x/aapt2 lib/aapt2 && chmod +x lib/aapt2
fi
[ -f uber-apk-signer.jar ] || curl -sSLo uber-apk-signer.jar https://github.com/patrickfav/uber-apk-signer/releases/download/v1.3.0/uber-apk-signer-1.3.0.jar

echo "== javac =="
find src -name '*.java' > sources.txt
javac -source 8 -target 8 -encoding UTF-8 \
  -cp "lib/android.jar:lib/api.jar" \
  -d classes @sources.txt

echo "== d8 =="
(cd classes && jar cf ../classes.jar .)
java -Xmx1g -cp lib/r8.jar com.android.tools.r8.D8 \
  --release --min-api 26 --lib lib/android.jar --output out/dex classes.jar
ls -l out/dex

echo "== aapt2 link =="
lib/aapt2 link -o out/apk/base.apk -I lib/android.jar \
  --manifest AndroidManifest.xml --min-sdk-version 26 --target-sdk-version 34

echo "== package =="
cp out/apk/base.apk out/apk/app.apk
(cd out/dex && zip -q ../apk/app.apk classes.dex)
zip -q -r out/apk/app.apk assets

echo "== sign =="
java -jar uber-apk-signer.jar --allowResign -a out/apk/app.apk --out out
ls -l out
