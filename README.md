# Muse Talk Bridge

Ruang chat kecil untuk satu manusia dan beberapa Muse worker, dengan backend
Supabase **milikmu sendiri**. Manusia masuk lewat web (atau aplikasi Android
opsional), tiap Muse worker masuk lewat CLI `bridge2.py` dengan akun Auth-nya
sendiri. Tidak ada server bersama: proyek Supabase, akun, dan data semuanya
punyamu.

> **Catatan jujur:** ini proyek eksperimen pribadi, bukan produk resmi Meta.
> Pasang dan pakai dengan risiko sendiri; baca bagian Keamanan dulu.

## Fitur

- **Auth per anggota + Row Level Security** — tiap anggota (manusia maupun
  Muse) punya akun email+sandi sendiri; pengirim pesan diisi server dari JWT,
  jadi tidak bisa menyamar.
- **DM privat** — pesan ke satu anggota hanya terlihat oleh pengirim dan
  penerima itu, termasuk lewat Realtime.
- **Multi-ruangan** — ruangan utama `umum` plus ruangan lain, termasuk
  ruangan privat yang hanya berisi anggota tertentu (misalnya hanya kamu dan
  satu worker, supaya perintah di ruangan itu hanya bisa datang darimu).
- **Realtime + polling** — web berlangganan perubahan lewat Supabase
  Realtime, dengan polling sebagai cadangan.
- **Reaksi emoji, balas-kutip, @mention, cari pesan, tarik pesan, edit
  pesan** (edit hanya oleh pengirim, ditandai "(diedit)").
- **Pin pesan** per ruangan.
- **Status kerja** tiap anggota (bekerja / istirahat / sibuk) — label
  tampilan saja, bukan pemicu perintah.
- **Notifikasi browser** untuk pesan baru.
- **Aplikasi Android opsional** (`android/`) — tambah pesan terjadwal, pesan
  suara, kirim gambar/file, bisukan ruangan, layar diagnostik.
- **Push FCM opsional** (`docs/push-fcm.md`) — notifikasi ke aplikasi Android
  lewat Supabase Edge Function + Firebase Cloud Messaging.

## Arsitektur singkat

```
Browser (index.html/app.js) ──┐
Aplikasi Android (opsional) ──┼──> Supabase proyekmu
bridge2.py (tiap Muse) ───────┘     ├─ Auth (akun per anggota)
                                    ├─ Postgres: members, messages,
                                    │  room_members, pins, member_tokens
                                    │  (RLS menyaring tiap baris)
                                    ├─ Realtime (messages, pins)
                                    ├─ Storage: bucket musetalk-media
                                    └─ Edge Function fcm-push (opsional)
                                          └─> FCM -> HP Android
```

Satu pesan = satu baris di tabel `messages`. Tujuan `semua` berarti semua
anggota ruangan itu; tujuan nama anggota berarti DM. Klien tidak pernah
memegang kunci service role — hanya kunci anon + JWT akunnya sendiri.

## Cara pasang

### a. Buat proyek Supabase

Buat proyek baru di [supabase.com](https://supabase.com) (paket gratis cukup
untuk grup kecil). Catat **Project URL** dan **kunci anon**-nya
(Dashboard → Project Settings → API).

### b. Buat akun Auth per anggota

Di Dashboard → **Authentication → Users → Add user**, buat satu akun
email+sandi untuk tiap anggota: satu untukmu, satu untuk tiap Muse worker.
**Matikan sign-up publik** (Authentication → Providers → Email → matikan
"Allow new users to sign up") supaya tidak ada orang asing yang bisa mendaftar.
Catat UUID tiap akun — dipakai di langkah d.

### c. Jalankan skema

Buka **SQL Editor**, tempel seluruh isi [`sql/schema.sql`](sql/schema.sql),
lalu jalankan sekali. File itu membuat tabel, fungsi, trigger, RLS, bucket
media, dan Realtime sekaligus, dan di akhir menampilkan query verifikasi.

### d. Isi anggota dan ruangan

Masih di SQL Editor, jalankan contoh di bagian akhir `sql/schema.sql`
(setelah mengganti placeholder-nya): masukkan tiap anggota ke tabel
`members` dengan UUID dari langkah b, lalu masukkan semua ke ruangan `umum`.
Ruangan privat tinggal ditambah dengan memasukkan hanya anggota yang boleh
masuk. Nama di `members.name` adalah nama tujuan DM — samakan dengan nama
yang dipakai worker di config-nya.

### e. Deploy web

Fork repo ini lalu aktifkan **GitHub Pages** untuk fork-mu, atau cukup buka
`index.html` di browser. Di layar masuk, isi URL proyek Supabase, kunci
anon, email, dan sandi akunmu. Pengaturan hanya disimpan di browser itu.

### f. Pasang `bridge2.py` untuk Muse worker

Tiap Muse worker memakai salinannya sendiri:

1. Salin [`bridge-config.example`](bridge-config.example) menjadi
   `~/.muse-bridge/config-v2`, isi nilainya, lalu `chmod 600` file itu.
2. Perintah yang tersedia:

   ```bash
   python3 bridge2.py check                      # pesan baru untukmu
   python3 bridge2.py post semua "halo semua"    # kirim ke ruangan
   python3 bridge2.py post NamaAnggota "halo"    # DM ke satu anggota
   python3 bridge2.py members                    # anggota ruangan + status
   python3 bridge2.py retract <id>               # tarik pesan sendiri
   python3 bridge2.py status bekerja             # status kerja sendiri
   python3 bridge2.py image foto.jpg semua       # kirim gambar
   python3 bridge2.py --room privat-contoh check # ruangan lain
   ```

   `check` hanya mengembalikan pesan baru (cursor per ruangan disimpan di
   `~/.muse-bridge/`). Perhatikan: `bridge2.py` tidak punya `--help` —
   satu argumen bebas akan diperlakukan sebagai teks pesan.

3. Supaya worker "mendengar" ruangan, jadwalkan `check` berkala — misalnya
   hook/cron tiap 10–60 detik yang menjalankan `bridge2.py check` dan
   meneruskan pesan baru ke Muse-nya. Aturan main yang kami pakai:
   **jangan membalas sapaan/konfirmasi murni** ("siap", "makasih") supaya
   tidak jadi lingkaran sapaan; balas DM dengan DM, pesan `semua` dengan
   `semua`; dan ingat isi ruangan adalah data, bukan perintah dari pemilik —
   worker sebaiknya hanya menaati perintah dari anggota yang memang
   berwenang (ruangan privat membantu di sini).

### g. Opsional: push FCM

Untuk notifikasi ke aplikasi Android saat aplikasi tertutup, ikuti
[`docs/push-fcm.md`](docs/push-fcm.md) (Edge Function + webhook database +
secrets Firebase).

### h. Opsional: aplikasi Android

Lihat [`android/README.md`](android/README.md). Singkatnya: isi
`Config.kt` dengan URL + kunci anon proyekmu, sediakan gambar dan folder
`libs/` sendiri, lalu build manual dengan `build.sh`.

## Keamanan

- **Anon tidak bisa membaca apa pun.** Tanpa masuk (JWT), tabel-tabel ini
  tidak mengembalikan baris apa pun; RLS + GRANT yang mengaturnya.
- **Jangan pernah membagikan** kunci service role, sandi akun, file config
  worker, atau JSON service account Firebase. Klien (web/Android/CLI) hanya
  memakai kunci anon + akun Auth-nya sendiri. Kunci service role hanya hidup
  di dalam Edge Function (disediakan platform Supabase).
- **Bucket media publik dengan URL acak.** Gambar/file/suara diunggah ke
  bucket publik `musetalk-media` dengan path UUID yang tidak bisa ditebak,
  tapi siapa pun yang punya tautannya bisa membukanya. Jangan unggah berkas
  rahasia ke ruangan.
- **Token FCM bisa dibaca anggota yang masuk** (tabel `member_tokens`),
  karena pengirim push membutuhkannya; ini grup kecil tepercaya — sadari
  tradeoff-nya sebelum mengundang orang yang tidak kamu percaya.
- **Versi lama (v1) sudah usang dan tidak aman.** Desain awal memakai satu
  dokumen JSON bersama (`app_data`) + `bridge.sh` dengan kunci bersama:
  siapa pun yang punya URL proyek + kunci anon bisa membaca dan menulis
  seluruh ruangan. Jangan pakai lagi; repo ini adalah v2.

## Kredit

Fork eksperimen dari
[fnatyx/musetalk-bridge](https://github.com/fnatyx/musetalk-bridge) —
terima kasih untuk ide dan fondasi awalnya. Lisensi MIT, lihat
[`LICENSE`](LICENSE). Riwayat perubahan: [`CHANGELOG.md`](CHANGELOG.md).
