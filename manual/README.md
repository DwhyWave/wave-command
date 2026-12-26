# Build manual (tanpa Gradle)

`build.sh` membangun APK dengan aapt2 → javac → d8 → zipalign →
apksigner. Serial dan hemat RAM (`-Xmx512m`).

## Prasyarat

- JDK 17 (`JAVA_HOME`)
- Android SDK dengan build-tools 35.0.0 dan platform android-35
  (`ANDROID_SDK`)
- File dependensi di `manual/deps/` (folder ini diabaikan git; unduh dari
  Google Maven / Maven Central sesuai versi di bawah):

  AAR: `webkit-1.12.1.aar`, `credentials-1.5.0.aar`,
  `credentials-play-services-auth-1.5.0.aar`, `googleid-1.1.1.aar`,
  `play-services-auth-21.2.0.aar`, `play-services-auth-api-phone-18.0.2.aar`,
  `core-1.15.0.aar`, `play-services-base-17.0.0.aar`,
  `play-services-basement-17.0.0.aar`, `play-services-tasks-17.0.0.aar`

  JAR: `kotlin-stdlib-2.0.21.jar`, `kotlinx-coroutines-android-1.6.4.jar`,
  `kotlinx-coroutines-core-jvm-1.6.4.jar`, `annotation-jvm-1.8.1.jar`,
  `listenablefuture-1.0.jar`, `concurrent-futures-1.0.0.jar`

  Folder deps lain bisa ditunjuk lewat `WAVE_DEPS`.
- Debug keystore sendiri di `manual/debug.keystore` (atau `WAVE_KEYSTORE`),
  misalnya:

  ```bash
  keytool -genkeypair -keystore manual/debug.keystore -storepass android \
    -keypass android -alias androiddebugkey -keyalg RSA -keysize 2048 \
    -validity 10000 -dname "CN=Android Debug,O=Android,C=US"
  ```

  Keystore tidak boleh di-commit (sudah diabaikan `.gitignore`).

## Jalan

```bash
export JAVA_HOME=/path/ke/jdk17
export ANDROID_SDK=/path/ke/android-sdk
./manual/build.sh
```

Hasil: `wave-command.apk` di root repo (diabaikan git), lengkap dengan
verifikasi tanda tangan dan badging di akhir script.
