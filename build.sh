#!/bin/bash
# Compile l'APK sans Gradle : ./build.sh <URL du config.json>
set -e
export KS_PASS
: "${KS_PASS:?Indique le mot de passe du keystore : KS_PASS=... ./build.sh}"
cd "$(dirname "$0")"
URL="${1:-https://raw.githubusercontent.com/UTILISATEUR/tv-mamie/main/config.json}"
SDK=${SDK:-/usr/lib/android-sdk/platforms/android-23/android.jar}
B=build; rm -rf $B; mkdir -p $B/gen/com/mamie/tvturk $B/classes $B/dex
cp config.json app/src/main/assets/config.json
cat > $B/gen/com/mamie/tvturk/BuildInfo.java <<J
package com.mamie.tvturk;
public final class BuildInfo { public static final String REMOTE_URL = "$URL"; }
J
aapt package -f -m -J $B/gen -M app/src/main/AndroidManifest.xml -S app/src/main/res -A app/src/main/assets -I $SDK -F $B/res.apk
javac -nowarn -source 8 -target 8 -encoding UTF-8 -bootclasspath $SDK -classpath $SDK -d $B/classes $(find app/src/main/java $B/gen -name '*.java') 2>&1 | grep -v 'warning: \[options\]' || true
dalvik-exchange --dex --min-sdk-version=21 --output=$B/dex/classes.dex $B/classes
cp $B/res.apk $B/unsigned.apk
(cd $B/dex && aapt add ../unsigned.apk classes.dex >/dev/null)
zipalign -f 4 $B/unsigned.apk $B/aligned.apk
[ -f keystore.jks ] || keytool -genkeypair -keystore keystore.jks -storepass "$KS_PASS" -keypass "$KS_PASS" -alias tv -keyalg RSA -keysize 2048 -validity 20000 -dname "CN=Turk TV" >/dev/null 2>&1
apksigner sign --ks keystore.jks --ks-pass env:KS_PASS --ks-key-alias tv --out TurkTV.apk $B/aligned.apk
apksigner verify TurkTV.apk && echo "OK -> TurkTV.apk"
