# Manual build (without Gradle)

`build.sh` builds the APK with aapt2 → javac → d8 → zipalign →
apksigner. Serial and memory-light (`-Xmx512m`).

## Prerequisites

- JDK 17 (`JAVA_HOME`)
- Android SDK with build-tools 35.0.0 and platform android-35
  (`ANDROID_SDK`)
- Dependency files in `manual/deps/` (this folder is ignored by git;
  download them from Google Maven / Maven Central at the versions
  below):

  AAR: `webkit-1.12.1.aar`, `credentials-1.5.0.aar`,
  `credentials-play-services-auth-1.5.0.aar`, `googleid-1.1.1.aar`,
  `play-services-auth-21.2.0.aar`, `play-services-auth-api-phone-18.0.2.aar`,
  `core-1.15.0.aar`, `play-services-base-17.0.0.aar`,
  `play-services-basement-17.0.0.aar`, `play-services-tasks-17.0.0.aar`

  JAR: `kotlin-stdlib-2.0.21.jar`, `kotlinx-coroutines-android-1.6.4.jar`,
  `kotlinx-coroutines-core-jvm-1.6.4.jar`, `annotation-jvm-1.8.1.jar`,
  `listenablefuture-1.0.jar`, `concurrent-futures-1.0.0.jar`

  A different deps folder can be pointed to with `WAVE_DEPS`.
- Your own debug keystore at `manual/debug.keystore` (or
  `WAVE_KEYSTORE`), for example:

  ```bash
  keytool -genkeypair -keystore manual/debug.keystore -storepass android \
    -keypass android -alias androiddebugkey -keyalg RSA -keysize 2048 \
    -validity 10000 -dname "CN=Android Debug,O=Android,C=US"
  ```

  The keystore must not be committed (it is already ignored by
  `.gitignore`).

## Run

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_SDK=/path/to/android-sdk
./manual/build.sh
```

Output: `wave-command.apk` in the repository root (ignored by git),
complete with signature verification and badging at the end of the
script.
