#!/bin/bash
# Crea l'APK senza Android Studio. Serve: apt install aapt apksigner zipalign dalvik-exchange, JDK, e FW=jar del framework Android
# (org.robolectric:android-all 15 da Maven Central) e FWRES=lo stesso jar in versione 10 (aapt2 di Ubuntu non legge le risorse del 15). La firma sta in $KEYDIR: per aggiornare l'app serve sempre la stessa.
set -e
cd "$(dirname "$0")"; FW=${FW:?}; KEYDIR=${KEYDIR:?}; B=${B:-/tmp/labirinto-build}; rm -rf "$B"; mkdir -p "$B/classes"
aapt2 compile --dir res -o "$B/res.zip"
aapt2 link -I "${FWRES:?}" --manifest AndroidManifest.xml -A assets --java "$B/gen" -o "$B/base.apk" "$B/res.zip"
VN=$(grep -o 'versionName="[^"]*"' AndroidManifest.xml | cut -d'"' -f2); VC=$(grep -o 'versionCode="[^"]*"' AndroidManifest.xml | cut -d'"' -f2)
echo "package it.valori.labirinto; final class BuildConfig { static final String VERSION_NAME = \"$VN\"; static final int VERSION_CODE = $VC; }" > "$B/BuildConfig.java"
javac -nowarn --release 8 -cp "$FW" -d "$B/classes" $(find src -name '*.java') "$B/BuildConfig.java" "$B/gen/it/valori/labirinto/R.java"
dalvik-exchange --dex --min-sdk-version=26 --output="$B/classes.dex" "$B/classes"
(cd "$B" && zip -qj base.apk classes.dex)
zipalign -f -p 4 "$B/base.apk" "$B/aligned.apk"
apksigner sign --ks "$KEYDIR/labirinto.p12" --ks-pass "file:$KEYDIR/password.txt" --min-sdk-version 26 --out "$B/labirinto-voltly.apk" "$B/aligned.apk"
echo "$B/labirinto-voltly.apk"
