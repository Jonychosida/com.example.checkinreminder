#!/bin/bash
set -e
export JAVA_HOME=$HOME/jdk-17.0.21.1+2
export PATH=$JAVA_HOME/bin:$PATH
PROJ="$(cd "$(dirname "$0")" && pwd)"
SDK=$HOME/android-sdk
BT=$SDK/build-tools/34.0.0
ANDROID_JAR=$SDK/platforms/android-34/android.jar
cd "$PROJ"

# 1. 编译 Xposed 最小 stub（仅供 javac 用，不打包进 dex）
rm -rf build/stub-classes build/classes build/dex
mkdir -p build/stub-classes build/classes build/dex
javac -encoding UTF-8 -source 8 -target 8 -nowarn -d build/stub-classes $(find stub -name "*.java")

# 2. 编译 App 源码
javac -encoding UTF-8 -source 8 -target 8 -nowarn -bootclasspath "$ANDROID_JAR" \
  -cp "build/stub-classes:$ANDROID_JAR" \
  -d build/classes $(find app/src/main/java -name "*.java")
echo "javac OK"

# 3. d8 转 dex（只转 App 类，不含 stub）：先打成 jar 再转
jar --create --file build/classes.jar -C build/classes .
jar --create --file build/stub.jar -C build/stub-classes .
"$BT/d8" --release --lib "$ANDROID_JAR" --lib build/stub.jar --output build/dex build/classes.jar
ls -lh build/dex/
echo "d8 OK"

# 4. aapt2 link 生成带 manifest + resources.arsc 的 APK
rm -f build/unsigned.apk build/aligned.apk build/res.zip
if [ -d app/src/main/res ]; then
  "$BT/aapt2" compile --dir app/src/main/res -o build/res.zip
  "$BT/aapt2" link -o build/unsigned.apk --manifest app/src/main/AndroidManifest.xml \
    -I "$ANDROID_JAR" --auto-add-overlay -R build/res.zip
else
  "$BT/aapt2" link -o build/unsigned.apk --manifest app/src/main/AndroidManifest.xml \
    -I "$ANDROID_JAR" --auto-add-overlay
fi
echo "aapt2 OK"

# 5. 加入 classes.dex 和 assets/xposed_init
cd build/dex && zip -q ../unsigned.apk classes.dex && cd "$PROJ"
cd app/src/main && zip -q "$PROJ/build/unsigned.apk" assets/xposed_init && cd "$PROJ"
unzip -l build/unsigned.apk

# 6. zipalign + 签名（自签名 debug key）
"$BT/zipalign" -f 4 build/unsigned.apk build/aligned.apk
if [ ! -f debug.keystore ]; then
  keytool -genkeypair -keystore debug.keystore -alias debug -keyalg RSA -keysize 2048 \
    -validity 10000 -storepass android -keypass android \
    -dname "CN=Debug, OU=Debug, O=Debug, L=Debug, ST=Debug, C=CN" -noprompt
fi
"$BT/apksigner" sign --ks debug.keystore --ks-pass pass:android --key-pass pass:android \
  --out app-debug.apk build/aligned.apk
echo "sign OK"
ls -lh app-debug.apk
"$BT/apksigner" verify -v app-debug.apk
"$BT/aapt2" dump badging app-debug.apk | head -20
