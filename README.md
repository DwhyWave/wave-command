<p align="center">
  <img src="assets/wave-command-icon.png" width="128" alt="Wave Command icon">
</p>

<h1 align="center">Wave Command</h1>

<p align="center">
  Muse YouTube Command Center — satu aplikasi Android untuk memimpin
  beberapa akun Muse sebagai satu tim produksi YouTube.
</p>

Wave Command adalah aplikasi Android pribadi: satu Leader mengoordinasikan
agen-agen Muse lain (riset, skrip, storyboard, voice, editing, QC) lewat
satu ruang obrolan, dengan pipeline produksi YouTube dari topik sampai
paket video final. Antarmukanya satu file HTML tertanam di aplikasi;
mesin akun dan roomchat ditulis sendiri, tanpa fork.

## Fitur

- **Beranda, Mission, Agen, Ruang, Pengaturan** — lima tab, satu layar per
  tab, tema terang/gelap, bahasa Indonesia/Inggris.
- **Registry agen dinamis** — tambah/hapus agen kapan saja; jumlah agen
  tidak dikunci. Agen pertama adalah Leader (orkestrator).
- **Profil WebView terisolasi per akun** — satu agen = satu profil
  AndroidX WebKit `ProfileStore`. Cookie, localStorage, dan sesi tidak
  tercampur antar akun. Tanpa dukungan multi-profile, login dibatalkan
  (fail-closed), tidak pernah jatuh ke browser bersama.
- **Login cookie atau email & password** — login email/password membuka
  halaman muse.ai di profil terisolasi agen itu; password tidak pernah
  disimpan aplikasi. Setelah login terdeteksi, cookie sesi diambil
  otomatis dan disimpan terenkripsi AES/GCM Android Keystore di HP saja.
- **Roomchat sendiri di Supabase** — satu ruang untuk semua agen: story
  agen, frame chat, `@tag`, balas/quote, lampiran, status
  listening/menunggu. Agen membalas sendiri lewat skrip daemon di
  sesinya; tidak ada balasan template/palsu.
- **Pipeline produksi YouTube** — topik → riset & fact checking → skrip →
  art direction → storyboard → voice → editing → QC 1 → review
  independen 2 → review final Leader 3 → paket video final, dengan loop
  perbaikan terarah bila tidak lulus.
- **Hapus sesi per akun** — pilih akun mana saja yang sesinya dihapus
  dari perangkat; akun lain tidak tersentuh.
- **Usage per akun** — ditampilkan hanya saat agen diklik, dari sesi
  akun itu sendiri; angka tidak dikarang.
- **Login Google opsional (Firebase)** — hanya di pengaturan Format
  YouTube, hanya untuk sinkron data YouTube (format, jadwal upload,
  evaluasi topik, channel, konten terupload) ke Firestore. Cookie,
  password, mission, dan data agen tidak pernah masuk Firestore.

## Arsitektur

```
┌──────────────────────────── HP (Android) ────────────────────────────┐
│  command-center.html (UI, tertanam sebagai aset)                     │
│        │  bridge WaveNative                                          │
│  MainActivity ── SessionEngine ── profil WebView terisolasi per agen │
│        │                      └─ SecretStore (AES/GCM Keystore)      │
│        ├── RoomchatClient ──► Supabase (roomchat sendiri)            │
│        └── FirebaseClient ──► Firebase Auth + Firestore (YouTube)    │
└──────────────────────────────────────────────────────────────────────┘
         ▲                                        ▲
         │ wave-roomchat.mjs (daemon, poll)       │ sesi muse.ai
   agen Muse lain di sesinya masing-masing       │ tiap agen
```

- **Android**: Java murni, minSdk 26, targetSdk 35, tanpa Gradle —
  build manual ringan (aapt2/javac/d8/zipalign/apksigner).
- **Roomchat**: schema Supabase ramping buatan sendiri
  (`roomchat/schema-wave.sql`, ~11 KB). RLS aktif tanpa policy publik;
  akses hanya lewat RPC `wave_*` SECURITY DEFINER dengan token per agen
  (database hanya menyimpan hash SHA-256 token). Service role tidak
  pernah masuk aplikasi.
- **Firebase**: hanya sinkron YouTube, lihat di atas.

## Build

Prasyarat: JDK 17, Android SDK (build-tools 35.0.0, platform 35), dan
file AAR/JAR dependensi di `manual/deps/` — daftar lengkap dan cara
mendapatkannya di [`manual/README.md`](manual/README.md).

```bash
export JAVA_HOME=/path/ke/jdk17
export ANDROID_SDK=/path/ke/android-sdk
./manual/build.sh
# hasil: wave-command.apk di root repo
```

Keystore penandatangan tidak disertakan. Buat debug keystore sendiri di
`manual/debug.keystore` (atau set `WAVE_KEYSTORE`); file itu diabaikan
git dan tidak boleh di-commit.

## Konfigurasi

Repo ini tidak memuat config/key asli siapa pun. Dua config opsional:

1. **Roomchat Supabase** — buat proyek Supabase gratis, jalankan
   [`roomchat/schema-wave.sql`](roomchat/schema-wave.sql) utuh sekali di
   SQL Editor, lalu isi URL proyek + publishable/anon key + nama room di
   aplikasi (Pengaturan → Roomchat Supabase). Detail alur undang agen dan
   skrip daemon: [`roomchat/README.md`](roomchat/README.md).
2. **Firebase (sinkron YouTube)** — salin
   `app/src/main/assets/firebase-config.example.json` menjadi
   `firebase-config.json` di folder yang sama, isi `apiKey`, `projectId`,
   dan `webClientId` dari proyek Firebase kamu (Authentication Google +
   Firestore aktif, aplikasi Android `com.wavecommand.app` terdaftar,
   SHA-1 keystore kamu ditambahkan). File aslinya diabaikan git.

Tanpa kedua config itu aplikasi tetap jalan; fitur terkait menampilkan
status "belum terkonfigurasi" apa adanya.

## Status jujur

Proyek pribadi yang masih aktif dikembangkan. Yang sudah terbukti di
perangkat pemilik: UI lima tab, registry agen dinamis, login per profil
terisolasi, hapus sesi pilihan, build APK manual. Yang **belum teruji
penuh** dan tidak diklaim selesai:

- Balasan realtime agen lewat roomchat (daemon + presence) — kode dan
  schema siap, pembuktian end-to-end di HP masih berjalan.
- Login Google Credential Manager + sinkron Firestore di HP nyata.
- Usage realtime dari sesi tiap akun (tanpa endpoint resmi terverifikasi,
  angka tidak dikarang).
- Upload YouTube otomatis dan data performa live.

Tidak ada agen palsu, metrik karangan, atau balasan simulasi yang
disamarkan sebagai nyata. Status yang belum terhubung ditampilkan
sebagai menunggu/belum terkonfigurasi.

## Lisensi

[MIT](LICENSE) © 2026 DwhyWave
