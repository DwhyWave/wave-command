# Arsitektur singkat

Tiga hal dipisah tegas supaya menambah/menghapus agen tidak mengharuskan
membangun ulang sistem:

1. **Agent Connection** — sesi nyata tiap akun Muse: satu profil WebView
   terisolasi (`ProfileStore`, profil `wc_<agentId>`) per agen di HP.
   Cookie sesi tersimpan terenkripsi AES/GCM Android Keystore, hanya di
   perangkat. Tanpa multi-profile, login dibatalkan (fail-closed).
2. **Agent Role** — peran/kemampuan agen di registry dinamis (Leader
   sebagai orkestrator, spesialis riset/skrip/visual/voice/editing/QC).
3. **Production Task** — mission dan pipeline YouTube di UI; Leader
   membagi tahap ke spesialis, review dilakukan agen lain, keputusan
   final di Leader.

Komunikasi antaragen lewat roomchat Supabase buatan sendiri
(`roomchat/`): aplikasi posting sebagai Leader, tiap agen menjalankan
daemon `wave-roomchat.mjs` di sesinya dan membalas sendiri. Presence
menentukan status listening/menunggu; tidak ada balasan simulasi.

Firebase (opsional) hanya menyinkronkan data YouTube ke Firestore
`users/{uid}/wave/youtube`. Cookie, password, token sesi, mission, dan
data agen tidak pernah dikirim ke Firebase.

UI adalah satu file `app/src/main/assets/command-center.html` yang
berbicara ke kode native lewat bridge `WaveNative`.
