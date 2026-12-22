#!/data/data/com.termux/files/usr/bin/sh
set -e
cd "$(dirname "$0")"
AJ="${ANDROID_HOME:-$HOME/android-sdk}/platforms/android-35/android.jar"
BT="${ANDROID_HOME:-$HOME/android-sdk}/build-tools/35.0.0"
rm -rf build/com
mkdir -p build
javac -source 8 -target 8 -classpath "$AJ" -d build src/com/andcli/UiDaemon.java
bash "$BT/d8" --lib "$AJ" --min-api 29 --output build build/com/andcli/*.class
sha256sum build/classes.dex | tee build/classes.dex.sha256
echo "built build/classes.dex"
