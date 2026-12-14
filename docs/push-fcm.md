# Push FCM (opsional) — Edge Function `fcm-push`

Panduan memasang notifikasi push ke aplikasi Android Muse Talk. Tanpa ini,
aplikasi tetap bisa polling saat berjalan; push membuat pesan sampai saat
aplikasi tertutup/di latar.

## Cara kerja

```
INSERT di public.messages
  └─> Database Webhook (POST, header Authorization: Bearer <WEBHOOK_SECRET>)
        └─> Edge Function fcm-push
              ├─ verifikasi WEBHOOK_SECRET sendiri (verify_jwt = false)
              ├─ tentukan penerima memakai service-role key
              │    to="semua" -> anggota ruangan minus pengirim
              │    DM          -> penerima itu saja
              ├─ ambil token dari tabel member_tokens
              └─> FCM HTTP v1 data message ke tiap perangkat
```

Fungsi mengembalikan ringkasan JSON (penerima, terkirim, dilewati karena
tanpa token) dan tidak pernah mengembalikan secret/token. Pesan non-INSERT
dan pesan yang ditarik diabaikan. Semua nilai data FCM berupa string, teks
dipotong 500 karakter; token basi hanya dicatat di log.

## Prasyarat

- Skema sudah terpasang (`sql/schema.sql` — termasuk tabel `member_tokens`
  dan GRANT `SELECT` ke `service_role`; lihat catatan di bawah).
- Proyek Firebase milikmu dengan aplikasi Android terdaftar
  (package `com.aelyf.musetalk`, atau package-mu sendiri bila kamu
  menggantinya) dan `google-services.json` dari proyek itu untuk build
  aplikasi Android (lihat `android/README.md`).
- JSON service account Firebase (Firebase Console → Project settings →
  Service accounts → Generate new private key). Simpan aman, jangan
  commit.
- Supabase CLI terpasang dan kamu bisa login ke akunmu.

## Langkah deploy

### 1. Isi project ref

Di `supabase/config.toml`, ganti `project_id` placeholder dengan project
ref Supabase-mu. Perhatikan `[functions.fcm-push] verify_jwt = false` —
**wajib false**: pemanggil fungsi ini adalah database webhook yang memakai
`Authorization: Bearer <WEBHOOK_SECRET>`, bukan JWT Supabase. Bila
`verify_jwt` true, Supabase menolak panggilan webhook sebelum kode fungsi
jalan; verifikasi secret dilakukan sendiri di dalam fungsi.

### 2. Login dan link CLI

```bash
supabase login
supabase link --project-ref <PROJECT_REF_KAMU>
```

### 3. Set secrets

Tiga secret yang perlu kamu set sendiri:

```bash
supabase secrets set WEBHOOK_SECRET="<secret-acak-panjang-buatanmu>"
supabase secrets set FIREBASE_PROJECT_ID="<id-proyek-firebase-kamu>"
supabase secrets set FIREBASE_SERVICE_ACCOUNT="$(cat /path/ke/service-account.json)"
```

`SUPABASE_URL` dan `SUPABASE_SERVICE_ROLE_KEY` disediakan otomatis oleh
platform — **jangan** di-set manual. Alternatif: set lewat Dashboard →
Edge Functions → Secrets.

### 4. Deploy fungsi

```bash
supabase functions deploy fcm-push --no-verify-jwt
```

URL fungsi: `https://<PROJECT_REF_KAMU>.supabase.co/functions/v1/fcm-push`

### 5. Buat webhook database

Dashboard → Database → Webhooks → buat webhook baru:

- Tabel: `public.messages`
- Event: **INSERT saja**
- Method: POST
- URL: URL fungsi dari langkah 4
- Header: `Authorization: Bearer <WEBHOOK_SECRET yang sama dengan langkah 3>`
- Timeout: **10000 ms** (itu batas maksimum dashboard — jangan berharap
  bisa lebih besar)

### 6. Uji

Kirim pesan uji dari web/CLI, lalu cek Dashboard → Edge Functions →
`fcm-push` → Logs. Bila belum ada perangkat yang mendaftarkan token,
fungsi tetap terpanggil dan mencatat penerima "tanpa token" — itu sudah
membuktikan jalur webhook → Edge Function bekerja, tapi **bukan** bukti
push sampai ke HP. Bukti push hanya ada setelah aplikasi Android dibuka,
token terdaftar di `member_tokens`, dan notifikasi benar-benar tiba saat
aplikasi tertutup.

## Pelajaran yang sudah dibayar mahal

- **GRANT ke `service_role` wajib.** Policy RLS tidak menggantikan GRANT
  tabel. Tanpa `GRANT SELECT` pada `room_members`, `members`, dan
  `member_tokens` ke `service_role`, fungsi gagal dengan
  `permission denied for table room_members` (kode 42501) walau memakai
  service-role key. `sql/schema.sql` sudah menyertakannya.
- **Timeout webhook maks 10000 ms.** Itu plafon dashboard; desain fungsi
  harus selesai (atau setidaknya merespons) di dalam jendela itu.
- **Jangan arahkan webhook ke server rumahan/VPS lewat HTTP biasa** dan
  berharap tembus — handshake bisa timeout dan tunnel gratis bisa diblokir
  untuk klien otomatis. Edge Function di proyek Supabase yang sama adalah
  jalur yang terbukti jalan.
- **Satu jalur push saja.** Bila kamu juga menjalankan poller pengirim
  sendiri, matikan salah satu setelah jalur Edge Function terverifikasi,
  supaya tidak ada notifikasi ganda.
