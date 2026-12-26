#!/bin/bash
# Wave Command (Muse) — manual build without Gradle.
# Serial, -Xmx512m: VM RAM is very tight, do not parallelize heavy stages.
set -eo pipefail
# JAVA_HOME: JDK 17. ANDROID_SDK: Android SDK (build-tools 35.0.0, platform 35).
[ -n "$JAVA_HOME" ] && export PATH=$JAVA_HOME/bin:$PATH
export _JAVA_OPTIONS=-Xmx512m
SDK=${ANDROID_SDK:?set ANDROID_SDK to the Android SDK folder}; BT=$SDK/build-tools/35.0.0
ROOT=$(cd "$(dirname "$0")/.." && pwd); APP=$ROOT/app/src/main; M=$ROOT/manual
# Dependency AARs/JARs go in manual/deps/ (see manual/README.md).
OLD_DEPS=${WAVE_DEPS:-$M/deps}
NEW_DEPS=$M/deps

# AAR: extract-name|path. The packages in EXTRA_PACKAGES are taken from
# each AAR's AndroidManifest.xml (checked 26 Dec 2026):
#   webkit=androidx.webkit, credentials=androidx.credentials,
#   credentials-play-services-auth=androidx.credentials.play.services.auth,
#   googleid=com.google.android.libraries.identity.googleid,
#   play-services-auth=com.google.android.gms.auth.api,
#   play-services-auth-api-phone=com.google.android.gms.auth.api.phone,
#   core=androidx.core, play-services-base=com.google.android.gms.base,
#   play-services-basement=com.google.android.gms.common,
#   play-services-tasks=com.google.android.gms.tasks
AARS=(
  "webkit|$OLD_DEPS/webkit-1.12.1.aar"
  "credentials|$NEW_DEPS/credentials-1.5.0.aar"
  "credentials-play-services-auth|$NEW_DEPS/credentials-play-services-auth-1.5.0.aar"
  "googleid|$NEW_DEPS/googleid-1.1.1.aar"
  "play-services-auth|$NEW_DEPS/play-services-auth-21.2.0.aar"
  "play-services-auth-api-phone|$NEW_DEPS/play-services-auth-api-phone-18.0.2.aar"
  "core|$OLD_DEPS/core-1.15.0.aar"
  "play-services-base|$OLD_DEPS/play-services-base-17.0.0.aar"
  "play-services-basement|$OLD_DEPS/play-services-basement-17.0.0.aar"
  "play-services-tasks|$OLD_DEPS/play-services-tasks-17.0.0.aar"
)
EXTRA_PACKAGES="androidx.webkit:androidx.credentials:androidx.credentials.play.services.auth:com.google.android.libraries.identity.googleid:com.google.android.gms.auth.api:com.google.android.gms.auth.api.phone:androidx.core:com.google.android.gms.base:com.google.android.gms.common:com.google.android.gms.tasks"

# Supporting JARs (compile + runtime), all from the old deps.
JARS=(
  "$OLD_DEPS/kotlin-stdlib-2.0.21.jar"
  "$OLD_DEPS/kotlinx-coroutines-android-1.6.4.jar"
  "$OLD_DEPS/kotlinx-coroutines-core-jvm-1.6.4.jar"
  "$OLD_DEPS/annotation-jvm-1.8.1.jar"
  "$OLD_DEPS/listenablefuture-1.0.jar"
  "$OLD_DEPS/concurrent-futures-1.0.0.jar"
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
