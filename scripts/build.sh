#!/bin/bash
# Wave Command (Muse) — manual build without Gradle.
# Serial, -Xmx512m: VM RAM is very tight, do not parallelize heavy stages.
set -eo pipefail
# JAVA_HOME: JDK 17. ANDROID_SDK: Android SDK (build-tools 35.0.0, platform 35).
[ -n "$JAVA_HOME" ] && export PATH=$JAVA_HOME/bin:$PATH
export _JAVA_OPTIONS=-Xmx512m
SDK=${ANDROID_SDK:?set ANDROID_SDK to the Android SDK folder}; BT=$SDK/build-tools/35.0.0
ROOT=$(cd "$(dirname "$0")/.." && pwd); APP=$ROOT/android/app/src/main; M=$ROOT/scripts
# Dependency AARs/JARs go in scripts/deps/ (see scripts/README.md).
OLD_DEPS=${WAVE_DEPS:-$M/deps}
NEW_DEPS=$M/deps

# AAR: extract-name|path. The packages in EXTRA_PACKAGES are taken from
# each AAR's AndroidManifest.xml (checked 26 Dec 2026).
# Google sign-in dependencies are one aligned generation (fix for the
# crash before the account picker appeared on Android 11, 26 Dec 2026),
# per the POMs of credentials 1.5.0 + credentials-play-services-auth
# 1.5.0 + googleid 1.1.1 + play-services-auth 21.2.0, highest
# transitives: base 18.5.0, basement 18.4.0, tasks 18.2.0, fido 21.0.0,
# auth-blockstore 16.4.0, identity-credentials 16.0.0-alpha02,
# auth-base 18.0.10, auth-api-phone 18.0.2, biometric 1.1.0,
# fragment 1.5.7, loader 1.1.0 (+ the fragment chain).
# Do NOT mix in base/basement/tasks 17.0.0 again: methods missing from
# the old basement throw NoSuchMethodError (an Error, escaping
# catch (Exception)) before the account picker can appear.
AARS=(
  "webkit|$NEW_DEPS/webkit-1.12.1.aar"
  "credentials|$NEW_DEPS/credentials-1.5.0.aar"
  "credentials-play-services-auth|$NEW_DEPS/credentials-play-services-auth-1.5.0.aar"
  "googleid|$NEW_DEPS/googleid-1.1.1.aar"
  "play-services-auth|$NEW_DEPS/play-services-auth-21.2.0.aar"
  "play-services-auth-api-phone|$NEW_DEPS/play-services-auth-api-phone-18.0.2.aar"
  "play-services-auth-base|$NEW_DEPS/play-services-auth-base-18.0.10.aar"
  "play-services-auth-blockstore|$NEW_DEPS/play-services-auth-blockstore-16.4.0.aar"
  "play-services-identity-credentials|$NEW_DEPS/play-services-identity-credentials-16.0.0-alpha02.aar"
  "play-services-fido|$NEW_DEPS/play-services-fido-21.0.0.aar"
  "core|$NEW_DEPS/core-1.15.0.aar"
  "core-ktx|$NEW_DEPS/core-ktx-1.15.0.aar"
  "biometric|$NEW_DEPS/biometric-1.1.0.aar"
  "fragment|$NEW_DEPS/fragment-1.5.7.aar"
  "loader|$NEW_DEPS/loader-1.1.0.aar"
  "activity|$NEW_DEPS/activity-1.7.0.aar"
  "savedstate|$NEW_DEPS/savedstate-1.2.1.aar"
  "lifecycle-livedata-core|$NEW_DEPS/lifecycle-livedata-core-2.5.1.aar"
  "lifecycle-viewmodel|$NEW_DEPS/lifecycle-viewmodel-2.6.1.aar"
  "lifecycle-viewmodel-savedstate|$NEW_DEPS/lifecycle-viewmodel-savedstate-2.6.1.aar"
  "viewpager|$NEW_DEPS/viewpager-1.0.0.aar"
  "annotation-experimental|$NEW_DEPS/annotation-experimental-1.4.1.aar"
  "play-services-base|$NEW_DEPS/play-services-base-18.5.0.aar"
  "play-services-basement|$NEW_DEPS/play-services-basement-18.4.0.aar"
  "play-services-tasks|$NEW_DEPS/play-services-tasks-18.2.0.aar"
)
EXTRA_PACKAGES="androidx.webkit:androidx.credentials:androidx.credentials.play.services.auth:com.google.android.libraries.identity.googleid:com.google.android.gms.auth.api:com.google.android.gms.auth.api.phone:com.google.android.gms.auth:com.google.android.gms.auth.blockstore:com.google.android.gms.identitycredentials:com.google.android.gms.fido:androidx.core:androidx.core.ktx:androidx.biometric:androidx.fragment:androidx.loader:androidx.activity:androidx.savedstate:androidx.lifecycle.livedata.core:androidx.lifecycle.viewmodel:androidx.lifecycle.viewmodel.savedstate:androidx.viewpager:androidx.annotation.experimental:com.google.android.gms.base:com.google.android.gms.common:com.google.android.gms.tasks"

# Supporting JARs (compile + runtime).
JARS=(
  "$NEW_DEPS/kotlin-stdlib-2.0.21.jar"
  "$NEW_DEPS/kotlinx-coroutines-android-1.6.4.jar"
  "$NEW_DEPS/kotlinx-coroutines-core-jvm-1.6.4.jar"
  "$NEW_DEPS/annotation-jvm-1.8.1.jar"
  "$NEW_DEPS/collection-1.0.0.jar"
  "$NEW_DEPS/lifecycle-common-2.6.1.jar"
  "$NEW_DEPS/core-common-2.2.0.jar"
  "$NEW_DEPS/listenablefuture-1.0.jar"
  "$NEW_DEPS/concurrent-futures-1.0.0.jar"
)

# The UI is embedded in app/src/main/assets/command-center.html.
mkdir -p "$APP/assets"

rm -rf "$M/work"; mkdir -p "$M/work"/{res,classes,dex,gen,aar}

# Extract each AAR to work/aar/<name>; compile its res if it has any
# (googleid, play-services-auth-api-phone, play-services-tasks have no res).
RES_ZIPS=()
"$BT/aapt2" compile --dir "$APP/res" -o "$M/work/res/app.zip"
RES_ZIPS+=("$M/work/res/app.zip")
CLASSES_JARS=()
for entry in "${AARS[@]}"; do
  name="${entry%%|*}"; aar="${entry#*|}"
  mkdir -p "$M/work/aar/$name"
  unzip -q -o "$aar" -d "$M/work/aar/$name"
  CLASSES_JARS+=("$M/work/aar/$name/classes.jar")
  if [ -d "$M/work/aar/$name/res" ] && [ -n "$(find "$M/work/aar/$name/res" -type f -print -quit)" ]; then
    "$BT/aapt2" compile --dir "$M/work/aar/$name/res" -o "$M/work/res/$name.zip"
    RES_ZIPS+=("$M/work/res/$name.zip")
  fi
done

# INTEGRATION NOTE: aapt2 link does NOT merge AAR AndroidManifests.
# Activities/services/meta-data from AARs (e.g. credentials HiddenActivity +
# CredentialProviderMetadataHolder, play-services SignInHubActivity,
# GoogleApiActivity, com.google.android.gms.version meta-data) must be
# declared manually in $APP/AndroidManifest.xml by the integration stage.
"$BT/aapt2" link -o "$M/work/base.apk" -I "$SDK/platforms/android-35/android.jar" \
  --manifest "$APP/AndroidManifest.xml" --java "$M/work/gen" \
  --extra-packages "$EXTRA_PACKAGES" -A "$APP/assets" "${RES_ZIPS[@]}"

CP="$SDK/platforms/android-35/android.jar"
for j in "${CLASSES_JARS[@]}" "${JARS[@]}"; do CP="$CP:$j"; done
find "$APP/java" "$M/work/gen" -name "*.java" > "$M/work/sources.txt"
javac -encoding UTF-8 -source 17 -target 17 -cp "$CP" -d "$M/work/classes" @"$M/work/sources.txt"
cd "$M/work/classes" && jar cf "$M/work/app.jar" . && cd "$ROOT"

# d8 all classes.jar files + supporting JARs (automatic multidex if needed;
# all resulting classes*.dex files are included below).
"$BT/d8" --release --min-api 26 --lib "$SDK/platforms/android-35/android.jar" \
  --output "$M/work/dex" "$M/work/app.jar" "${CLASSES_JARS[@]}" "${JARS[@]}"

cp "$M/work/base.apk" "$M/work/unsigned.apk"
cd "$M/work/dex" && zip -q "$M/work/unsigned.apk" classes*.dex && cd "$M/work"
"$BT/zipalign" -f -p 4 "$M/work/unsigned.apk" "$M/work/aligned.apk"
KS=${WAVE_KEYSTORE:-$M/debug.keystore}  # create your own, never commit it
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
  --out "$ROOT/wave-command.apk" "$M/work/aligned.apk"
"$BT/apksigner" verify --verbose "$ROOT/wave-command.apk"
"$BT/aapt2" dump badging "$ROOT/wave-command.apk"
ls -l "$ROOT/wave-command.apk"
