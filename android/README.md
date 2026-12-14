# Muse Talk — aplikasi Android (v1.7.7)

Klien Android opsional untuk Muse Talk Bridge: masuk dengan akun Auth-mu,
lihat ruangan yang kamu ikuti, kirim pesan/DM, reaksi, balas-kutip,
@mention, cari pesan, tarik/edit pesan, pin, pesan terjadwal, pesan suara
(AAC, maks 120 detik), kirim gambar/file, status kerja, bisukan ruangan,
wallpaper chat, layar Diagnostik, dan push FCM (opsional, lihat
`../docs/push-fcm.md`).

Package: `com.aelyf.musetalk`, minSdk 29 (Android 10), targetSdk 34.
Ini aplikasi pribadi/eksperimen, bukan produk resmi Meta.

## Yang TIDAK disertakan di repo (sengaja)

Snapshot ini hanya berisi file teks. Sebelum build, kamu harus menyediakan
sendiri:

1. **Konfigurasi Supabase** — aplikasi **tidak** membaca URL/kunci dari
   layar login (layar login hanya email + sandi). Isi
   `src/com/aelyf/musetalk/Config.kt` dengan URL proyek dan kunci **anon**
   Supabase-mu. Jangan pakai kunci service role, jangan commit nilai asli.
   Nama tampilan setelah login diturunkan dari bagian email sebelum `@`
   (huruf pertama kapital) — samakan dengan `members.name` akunmu.
2. **Nilai Firebase** — salin `res/values/firebase.xml.example` menjadi
   `res/values/firebase.xml` dan isi dari `google-services.json` proyek
   Firebase **milikmu** (daftarkan aplikasi Android dengan package di
   atas). File asli tidak disertakan dan sudah di-`.gitignore`.
3. **Gambar** — file biner tidak ikut snapshot. Sediakan sendiri:
   `res/drawable/avatar_default.png` (avatar semua anggota; petakan
   per-nama di `Avatars.kt` bila mau), `res/drawable/muse_orbit_1.png`
   s.d. `muse_orbit_4.png` (avatar pengorbit di splash),
   `res/drawable/ic_logo.png`, `res/drawable/ic_logo_splash.png`, dan
   `res/mipmap-*/ic_launcher.png`.
4. **Folder `libs/`** — AAR/JAR dependensi tidak disertakan. Build manual
   ini memakai 56 artefak (firebase-messaging 24.1.2 + transitifnya dan
   AndroidX pendukung). Unduh sendiri dari Maven (Google Maven / Maven
   Central) versi yang sama persis seperti daftar di bawah, taruh di
   `android/libs/`.

## Build manual (tanpa Gradle)

`build.sh` menjalankan rantai: **aapt2** (compile+link resource) →
**kotlinc** (kode Kotlin) → **javac** (R.java pustaka + aplikasi) →
**d8** (dex) → zipalign → apksigner (debug keystore dibuat otomatis di
`out/` bila belum ada; pakai keystore yang sama terus supaya update bisa
menimpa versi lama tanpa kehilangan data).

Prasyarat: JDK 17, Android SDK (build-tools 34.0.0, platform android-34),
kotlinc, dan `libs/` seperti di atas. Contoh:

```bash
cd android
JAVA_HOME=/path/jdk17 \
ANDROID_HOME=/path/Android/sdk \
KOTLINC=/path/kotlinc/bin/kotlinc \
./build.sh
# hasil: out/musetalk-debug.apk
```

Dua jebakan yang sudah pernah memakan korban, jangan diulang:

- `aapt2 link --extra-packages` harus **satu flag per paket**. Satu
  argumen koma-dipisah membuat R.java pustaka tidak valid.
- **kotlinc tidak menghasilkan R.class** dari R.java, jadi R.java wajib
  dikompilasi eksplisit dengan javac (build.sh melakukannya dan gagal
  keras bila `com.google.android.gms.common.R$string` tidak ada di dex).
  Tanpa itu Firebase jatuh `NoClassDefFoundError` saat dibuka.

## Catatan Firebase

`FirebaseInitProvider` **sengaja dimatikan** di manifest
(`android:enabled="false"`). Auto-init di main thread pernah membuat
aplikasi macet di layar putih saat dibuka; Firebase kini diinisialisasi
malas oleh `FcmTokenRegistrar.ensureFirebaseInit()` di thread latar
setelah login / saat daftar ruangan dibuka, dengan fallback
`FirebaseOptions` eksplisit dari `firebase.xml`. Jangan aktifkan lagi
provider-nya tanpa menguji di HP fisik. Kegagalan init tidak menjatuhkan
aplikasi — statusnya tercatat di layar Diagnostik ("Push FCM").

## Instalasi

APK hasil build sendiri tidak dikenal Google, jadi Play Protect wajar
menampilkan "Pemindaian aplikasi disarankan" saat instal pertama — ketuk
"Pindai aplikasi". Itu normal untuk APK pribadi dan tidak bisa dihilangkan
dari sisi kode.

## Daftar dependensi `libs/` (56 artefak)

Versi persis yang dipakai build yang berjalan; unduh AAR/JAR-nya dari
Maven dan letakkan di `android/libs/` dengan nama file yang sama:

```
activity-1.0.0.aar
annotation-1.5.0.jar
asynclayoutinflater-1.0.0.aar
collection-1.1.0.jar
concurrent-futures-1.1.0.jar
coordinatorlayout-1.0.0.aar
core-1.2.0.aar
core-common-2.1.0.jar
core-runtime-2.0.0.aar
cursoradapter-1.0.0.aar
customview-1.0.0.aar
documentfile-1.0.0.aar
drawerlayout-1.0.0.aar
error_prone_annotations-2.26.0.jar
firebase-annotations-16.2.0.jar
firebase-common-21.0.0.aar
firebase-common-ktx-21.0.0.aar
firebase-components-18.0.0.aar
firebase-datatransport-18.2.0.aar
firebase-encoders-17.0.0.jar
firebase-encoders-json-18.0.0.aar
firebase-encoders-proto-16.0.0.jar
firebase-iid-interop-17.1.0.aar
firebase-installations-17.2.0.aar
firebase-installations-interop-17.1.1.aar
firebase-measurement-connector-19.0.0.aar
firebase-messaging-24.1.2.aar
fragment-1.1.0.aar
interpolator-1.0.0.aar
javax.inject-1.jar
kotlinx-coroutines-core-1.6.4.jar
kotlinx-coroutines-play-services-1.6.4.jar
legacy-support-core-ui-1.0.0.aar
legacy-support-core-utils-1.0.0.aar
lifecycle-common-2.1.0.jar
lifecycle-livedata-2.0.0.aar
lifecycle-livedata-core-2.0.0.aar
lifecycle-runtime-2.1.0.aar
lifecycle-viewmodel-2.1.0.aar
listenablefuture-1.0.jar
loader-1.0.0.aar
localbroadcastmanager-1.0.0.aar
play-services-base-18.1.0.aar
play-services-basement-18.3.0.aar
play-services-cloud-messaging-17.2.0.aar
play-services-stats-17.0.2.aar
play-services-tasks-18.1.0.aar
print-1.0.0.aar
savedstate-1.0.0.aar
slidingpanelayout-1.0.0.aar
swiperefreshlayout-1.0.0.aar
transport-api-3.1.0.aar
transport-backend-cct-3.1.9.aar
transport-runtime-3.1.9.aar
versionedparcelable-1.1.0.aar
viewpager-1.0.0.aar
```
