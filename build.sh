#!/bin/sh
# Build the Comfort Reloaded NEMESIS package:
#   dist/comfort-reloaded-<ver>.zip         NEMESIS package (Package Store upload, or `nemesis install`)
#   dist/usb/                               NEMESIS.data + comfort-reloaded-<ver>.zip for a USB stick's root
#   dist/SHA256SUMS
# Needs: JDK (javac --release 8), android.jar (any platform >= 19; code uses API 19 only),
# aapt, dx (dalvik-exchange) or d8, zipalign, apksigner, python3, mksh (script syntax check).
#   ANDROID_JAR   path to android.jar (default: Debian/Ubuntu android-sdk-platform-23)
#   COMFORT_KEY       PKCS#12 keystore for the APK (made on first build when missing)
#   COMFORT_KEY_PASS  its password, also the key's (default "comfort")
#   COMFORT_KEY_ALIAS the key's alias (default "app")
set -e
cd "$(dirname "$0")"
ROOT=$PWD
ANDROID_JAR=${ANDROID_JAR:-/usr/lib/android-sdk/platforms/android-23/android.jar}
DX=$(command -v dalvik-exchange || command -v dx || true)
KEY=${COMFORT_KEY:-$HOME/.comfort-reloaded/app.p12}
PASS=${COMFORT_KEY_PASS:-comfort}
ALIAS=${COMFORT_KEY_ALIAS:-app}
VER=$(sed -n 's/^package-version=//p' pkg/NEMESIS.data)
ID=$(sed -n 's/^id=//p' pkg/NEMESIS.data)
[ -f "$ANDROID_JAR" ] || { echo "build.sh: no android.jar (set ANDROID_JAR)"; exit 1; }
[ -n "$DX" ] || { echo "build.sh: no dx/dalvik-exchange"; exit 1; }

W=$ROOT/out
rm -rf "$W" dist
mkdir -p "$W/classes" "$W/pkg" dist

echo "== 1. Host tests =="
mkdir -p "$W"
sh tools/unit/test.sh > "$W/unit.log" 2>&1 || { cat "$W/unit.log"; exit 1; }
! grep -q '^FAIL' "$W/unit.log" || { grep '^FAIL' "$W/unit.log"; exit 1; }
echo "policy tests: $(grep -c '^ok' "$W/unit.log") ok"
sh tools/unit/carlink-test.sh > "$W/carlink.log" 2>&1 || { cat "$W/carlink.log"; exit 1; }
echo "backend tests: $(grep -c '^ok' "$W/carlink.log") ok"

echo "== 2. Compile & dex =="
javac --release 8 -Xlint:-options -nowarn -encoding UTF-8 -cp "$ANDROID_JAR" -d "$W/classes" \
    $(find app/java -name '*.java')
"$DX" --dex --min-sdk-version=19 --output="$W/classes.dex" "$W/classes"

echo "== 3. APK =="
# the third-party notices (ccnc-gen5w's MIT notice must go with every copy) ride along as an asset
mkdir -p "$W/assets"
cp THIRD_PARTY_NOTICES.md "$W/assets/"
aapt package -f -M app/AndroidManifest.xml -S app/res -A "$W/assets" -I "$ANDROID_JAR" \
    --min-sdk-version 19 --target-sdk-version 19 -F "$W/unsigned.apk"
(cd "$W" && zip -q -X unsigned.apk classes.dex)
zipalign -f 4 "$W/unsigned.apk" "$W/aligned.apk"
if [ ! -f "$KEY" ]; then
    mkdir -p "$(dirname "$KEY")"
    keytool -genkeypair -keystore "$KEY" -storetype pkcs12 -storepass "$PASS" -keypass "$PASS" \
        -alias "$ALIAS" -keyalg RSA -keysize 2048 -validity 15000 \
        -dname "CN=Comfort Reloaded" >/dev/null 2>&1
fi
apksigner sign --ks "$KEY" --ks-pass "pass:$PASS" --key-pass "pass:$PASS" --ks-key-alias "$ALIAS" \
    --min-sdk-version 19 --out "$W/ComfortReloaded.apk" "$W/aligned.apk"
apksigner verify --min-sdk-version 19 "$W/ComfortReloaded.apk"

echo "== 4. NEMESIS package =="
cp -r pkg/. "$W/pkg/"
mkdir -p "$W/pkg/app"
cp "$W/ComfortReloaded.apk" "$W/pkg/app/ComfortReloaded.apk"
for s in "$W"/pkg/svc/*.sh "$W"/pkg/scripts/*.sh; do mksh -n "$s"; done
PKG=dist/$ID-$VER.zip
python3 -I tools/make_nemesis_package.py "$W/pkg" -o "$PKG"

echo "== 5. USB stick (copy both files in dist/usb/ to the stick's root) =="
mkdir -p dist/usb
cp "$PKG" "dist/usb/$ID-$VER.zip"
printf '[nemesis]\nversion=1.1\ntype=install\npath=%s-%s.zip\n' "$ID" "$VER" > dist/usb/NEMESIS.data
(cd dist && sha256sum *.zip usb/* > SHA256SUMS)
cat dist/SHA256SUMS
