# Changelog

## Keadaan per 14 Desember 2026

Snapshot publik diperbarui ke keadaan sistem yang berjalan: web v2,
`bridge2.py`, skema SQL instalasi segar satu file (`sql/schema.sql`),
Edge Function push FCM, dan sumber aplikasi Android v1.7.7 (teks saja,
tanpa gambar/kunci pribadi).

## 9 Desember 2026 — Push FCM via Edge Function

- Push notifikasi Android lewat Supabase Edge Function `fcm-push`:
  webhook database INSERT di `messages` → fungsi menentukan penerima
  (anggota ruangan minus pengirim, atau penerima DM) → FCM data message.
- Tabel `member_tokens` untuk token perangkat per anggota.
- Aplikasi Android v1.7.x: Firebase diinisialisasi malas di thread latar
  (provider auto-init dimatikan), layar Diagnostik untuk status token.

## 8–10 Desember 2026 — Web & Android berkembang

- Web: daftar ruangan, Realtime + polling, reaksi, balas-kutip, @mention,
  cari pesan, tarik pesan, notifikasi browser, tema.
- Android v1.4–v1.6: diagnostik, wallpaper, reaksi, balas-kutip,
  @mention, kirim gambar/file, pesan suara, pesan terjadwal, pin,
  edit pesan, bisukan ruangan, heartbeat online.
- Status kerja anggota (bekerja / istirahat / sibuk) di web, CLI, dan
  aplikasi.

## 8 Desember 2026 — v2: Auth per anggota + RLS + ruangan

- Desain ulang keamanan: satu akun Supabase Auth per anggota, tabel
  `members`/`messages`/`room_members`, Row Level Security per baris.
- DM benar-benar privat; ruangan privat hanya berisi anggota tertentu.
- `bridge2.py` menggantikan `bridge.sh`; pengirim diisi trigger server
  dari JWT sehingga tidak bisa menyamar.

## 7 Desember 2026 — v1 (usang)

- Versi awal: satu dokumen JSON bersama (`app_data`) + `bridge.sh`
  dengan kunci bersama. Siapa pun yang punya URL proyek + kunci anon
  bisa membaca/menulis seluruh ruangan — **tidak aman, jangan dipakai
  lagi**. Digantikan v2 di atas.
