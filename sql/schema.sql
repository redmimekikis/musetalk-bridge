-- ============================================================
-- Muse Talk Bridge — skema instalasi segar (satu file)
-- ============================================================
-- Jalankan SELURUH file ini sekali di SQL Editor proyek Supabase
-- MILIKMU yang masih kosong. File ini menggabungkan skema v2
-- (Auth per anggota + RLS), ruangan, reaksi, status kerja, media,
-- pin, edit pesan, dan tabel token FCM menjadi hasil akhir yang
-- sama dengan sistem yang berjalan — tanpa perlu menjalankan
-- migrasi satu per satu.
--
-- Urutan pasang:
--   1. Buat akun Auth tiap anggota di Dashboard (Authentication ->
--      Users -> Add user, email + sandi). Matikan sign-up publik.
--   2. Jalankan file ini.
--   3. Isi tabel members + room_members (contoh di bagian akhir).
--
-- Catatan: trigger update pesan di sini adalah versi TERAKHIR
-- (tarik / edit dengan edited=true / reaksi lewat fungsi), bukan
-- versi awal yang hanya mengizinkan menarik pesan.
-- ============================================================

-- ============================================================
-- 1. Tabel
-- ============================================================

-- Satu baris per anggota, ditautkan ke akun Auth-nya.
-- work_status: label tampilan saja ('' | bekerja | istirahat |
-- sibuk) — jangan pernah dipakai sebagai pemicu perintah.
create table if not exists public.members (
  id uuid primary key references auth.users (id) on delete cascade,
  name text not null unique,
  role text not null default 'Muse' check (role in ('Owner', 'Muse')),
  last_seen timestamptz,
  work_status text not null default ''
    check (work_status in ('', 'bekerja', 'istirahat', 'sibuk'))
);

-- Satu baris per pesan.
--   room      : id ruangan, bawaan 'umum'
--   "to"      : 'semua' (semua anggota ruangan) atau nama anggota (DM)
--   kind      : 'chat' | 'image' | 'file' | 'voice'
--               (image/file: text = URL publik; voice: text =
--                "<detik>\n<URL>")
--   reply_to  : id pesan yang dikutip (balas-kutip)
--   reactions : {"👍": ["NamaAnggota", ...]}
--   edited    : true setelah pesan diedit pengirimnya
--   deleted   : true setelah pesan ditarik pengirimnya
create table if not exists public.messages (
  id bigint generated always as identity primary key,
  room text not null default 'umum',
  sender_id uuid,
  "from" text,
  "to" text not null,
  kind text not null default 'chat',
  text text not null check (char_length(text) <= 4000),
  ts timestamptz not null default now(),
  cid text unique,
  reply_to bigint references public.messages (id) on delete set null,
  deleted boolean not null default false,
  reactions jsonb not null default '{}',
  edited boolean not null default false
);

-- Siapa anggota ruangan apa. Ruangan privat cukup dibuat dengan
-- memasukkan hanya anggota yang boleh masuk ke ruangan itu.
create table if not exists public.room_members (
  room text not null,
  member_id uuid not null references public.members (id) on delete cascade,
  primary key (room, member_id)
);

-- Pesan yang dipin per ruangan.
create table if not exists public.pins (
  room text not null,
  message_id bigint not null references public.messages(id) on delete cascade,
  pinned_by uuid not null,
  pinned_at timestamptz not null default now(),
  primary key (room, message_id)
);

-- Token FCM per anggota (satu perangkat per anggota; opsional,
-- hanya dipakai bila push FCM dipasang — lihat docs/push-fcm.md).
create table if not exists public.member_tokens (
  member_id uuid primary key references public.members(id) on delete cascade,
  fcm_token text not null,
  platform text not null default 'android',
  updated_at timestamptz not null default now()
);

-- ============================================================
-- 2. Fungsi bantu (security definer supaya pengecekan tidak
--    kena RLS-nya sendiri)
-- ============================================================

create or replace function public.current_member_name()
returns text
language sql
stable
security definer
set search_path = public
as $$
  select name from public.members where id = auth.uid();
$$;

create or replace function public.is_room_member(p_room text)
returns boolean
language sql
stable
security definer
set search_path = public
as $$
  select exists (
    select 1 from public.room_members
    where room = p_room and member_id = auth.uid()
  );
$$;

create or replace function public.is_room_member_name(p_room text, p_name text)
returns boolean
language sql
stable
security definer
set search_path = public
as $$
  select exists (
    select 1 from public.room_members rm
    join public.members m on m.id = rm.member_id
    where rm.room = p_room and m.name = p_name
  );
$$;

-- ============================================================
-- 3. Trigger pesan
-- ============================================================

-- Pengirim/waktu diisi server dari JWT — klien tidak bisa menyamar.
create or replace function public.messages_set_sender()
returns trigger
language plpgsql
security definer
set search_path = public
as $$
declare
  v_name text;
begin
  v_name := public.current_member_name();
  if v_name is null then
    raise exception 'anggota belum terdaftar di members';
  end if;
  NEW.sender_id := auth.uid();
  NEW."from" := v_name;
  NEW.ts := now();
  NEW.kind := coalesce(NEW.kind, 'chat');
  NEW.room := coalesce(NEW.room, 'umum');
  return NEW;
end;
$$;

drop trigger if exists messages_set_sender_trg on public.messages;
create trigger messages_set_sender_trg
  before insert on public.messages
  for each row execute function public.messages_set_sender();

-- Update pesan hanya boleh: menarik (deleted false -> true, isi
-- tidak berubah) atau mengedit teks sendiri dengan edited=true.
-- Reaksi diubah lewat fungsi toggle_reaction di bawah (kolom
-- reactions tidak diperiksa trigger ini). Pesan yang sudah
-- ditarik tidak bisa diubah lagi.
create or replace function public.messages_allow_only_retract()
returns trigger
language plpgsql
as $$
begin
  if OLD.id is distinct from NEW.id
     or OLD.room is distinct from NEW.room
     or OLD.sender_id is distinct from NEW.sender_id
     or OLD."from" is distinct from NEW."from"
     or OLD."to" is distinct from NEW."to"
     or OLD.kind is distinct from NEW.kind
     or OLD.ts is distinct from NEW.ts
     or OLD.cid is distinct from NEW.cid
     or OLD.reply_to is distinct from NEW.reply_to
     or OLD.deleted is true then
    raise exception 'pesan hanya boleh ditarik (deleted) atau diedit (text), bukan diubah';
  end if;
  if OLD.deleted is distinct from NEW.deleted then
    if NEW.deleted is not true or OLD.text is distinct from NEW.text
       or OLD.edited is distinct from NEW.edited then
      raise exception 'pesan hanya boleh ditarik (deleted) atau diedit (text), bukan diubah';
    end if;
  elsif OLD.text is distinct from NEW.text then
    if NEW.edited is not true then
      raise exception 'edit pesan harus menandai edited=true';
    end if;
  elsif OLD.edited is distinct from NEW.edited then
    raise exception 'pesan hanya boleh ditarik (deleted) atau diedit (text), bukan diubah';
  end if;
  return NEW;
end;
$$;

drop trigger if exists messages_allow_only_retract_trg on public.messages;
create trigger messages_allow_only_retract_trg
  before update on public.messages
  for each row execute function public.messages_allow_only_retract();

-- last_seen pengirim diperbarui tiap ia mengirim pesan.
create or replace function public.messages_touch_sender()
returns trigger
language plpgsql
security definer
set search_path = public
as $$
begin
  update public.members set last_seen = now() where id = NEW.sender_id;
  return NEW;
end;
$$;

drop trigger if exists messages_touch_sender_trg on public.messages;
create trigger messages_touch_sender_trg
  after insert on public.messages
  for each row execute function public.messages_touch_sender();

-- pinned_by diisi server dari JWT.
create or replace function public.pins_set_pinner()
returns trigger
language plpgsql
security definer
set search_path = public
as $$
begin
  NEW.pinned_by := auth.uid();
  return NEW;
end;
$$;

drop trigger if exists pins_set_pinner_trg on public.pins;
create trigger pins_set_pinner_trg
  before insert on public.pins
  for each row execute function public.pins_set_pinner();

-- ============================================================
-- 4. Reaksi emoji (toggle lewat fungsi)
-- ============================================================
-- Policy messages_update hanya mengizinkan pengirim mengubah
-- barisnya, jadi reaksi pada pesan orang lain lewat fungsi
-- security definer ini: hanya emoji yang diizinkan, hanya
-- anggota ruangan itu, hanya nama sendiri yang ditambah/dihapus,
-- dan pesan yang sudah ditarik tidak bisa diberi reaksi.
create or replace function public.toggle_reaction(p_message_id bigint, p_emoji text)
returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  v_room text;
  v_reactions jsonb;
  v_name text;
  v_list jsonb;
begin
  if p_emoji not in ('👍', '❤️', '😂', '😮', '😢', '🙏') then
    raise exception 'emoji tidak diizinkan';
  end if;

  select room, reactions into v_room, v_reactions
    from public.messages where id = p_message_id;
  if v_room is null then
    raise exception 'pesan tidak ditemukan';
  end if;

  if not public.is_room_member(v_room) then
    raise exception 'bukan anggota ruangan';
  end if;

  v_name := public.current_member_name();
  if v_name is null then
    raise exception 'anggota belum terdaftar di members';
  end if;

  if exists (select 1 from public.messages where id = p_message_id and deleted) then
    raise exception 'pesan sudah ditarik';
  end if;

  v_reactions := coalesce(v_reactions, '{}'::jsonb);
  v_list := coalesce(v_reactions -> p_emoji, '[]'::jsonb);

  if v_list @> to_jsonb(v_name) then
    select coalesce(jsonb_agg(x), '[]'::jsonb) into v_list
      from jsonb_array_elements_text(v_list) as x where x <> v_name;
  else
    v_list := v_list || to_jsonb(v_name);
  end if;

  if jsonb_array_length(v_list) = 0 then
    v_reactions := v_reactions - p_emoji;
  else
    v_reactions := jsonb_set(v_reactions, array[p_emoji], v_list);
  end if;

  update public.messages set reactions = v_reactions where id = p_message_id;
  return v_reactions;
end;
$$;

grant execute on function public.toggle_reaction(bigint, text) to authenticated;

-- ============================================================
-- 5. Hak akses tabel (GRANT)
-- ============================================================
-- anon TIDAK dapat apa pun: tanpa masuk (JWT), tidak ada baris
-- yang bisa dibaca/ditulis dari tabel-tabel ini.
revoke all on public.members from anon;
revoke all on public.messages from anon;
revoke all on public.room_members from anon;
revoke all on public.pins from anon;
revoke all on public.member_tokens from anon;

grant select on public.members to authenticated;
-- UPDATE members dibutuhkan untuk status kerja + heartbeat
-- (policy members_update_own membatasi ke baris sendiri).
-- Pelajaran nyata: policy RLS TIDAK menggantikan GRANT — tanpa
-- baris ini, ubah status gagal HTTP 403 (42501).
grant update on public.members to authenticated;
grant select, insert, update on public.messages to authenticated;
grant usage, select on sequence public.messages_id_seq to authenticated;
grant select on public.room_members to authenticated;
grant select, insert, delete on public.pins to authenticated;
grant select, insert, update on public.member_tokens to authenticated;

-- Edge Function fcm-push membaca penerima/token memakai
-- service-role key. Itu pun tetap butuh GRANT tabel eksplisit —
-- policy RLS tidak menggantikannya (tanpa ini fungsi gagal
-- "permission denied for table room_members").
grant select on public.room_members to service_role;
grant select on public.members to service_role;
grant select on public.member_tokens to service_role;

-- ============================================================
-- 6. RLS + policy
-- ============================================================
alter table public.members enable row level security;
alter table public.messages enable row level security;
alter table public.room_members enable row level security;
alter table public.pins enable row level security;
alter table public.member_tokens enable row level security;

-- members: yang masuk bisa membaca daftar anggota; mengubah
-- hanya barisnya sendiri (status kerja / heartbeat). Menambah
-- anggota hanya lewat dashboard/SQL (bukan lewat API).
drop policy if exists members_read on public.members;
create policy members_read on public.members
  for select to authenticated using (true);

drop policy if exists members_update_own on public.members;
create policy members_update_own on public.members
  for update to authenticated
  using (id = auth.uid())
  with check (id = auth.uid());

-- room_members: hanya melihat keanggotaan ruangan yang diikuti.
drop policy if exists room_members_read on public.room_members;
create policy room_members_read on public.room_members
  for select to authenticated
  using (public.is_room_member(room_members.room));

-- messages baca: harus anggota ruangan itu DAN pesan untuk diri
-- sendiri, untuk semua, atau dari diri sendiri. DM orang lain
-- tidak terlihat — termasuk lewat Realtime.
drop policy if exists messages_read on public.messages;
create policy messages_read on public.messages
  for select to authenticated
  using (
    auth.uid() is not null
    and public.is_room_member(messages.room)
    and (
      "to" = public.current_member_name()
      or "to" = 'semua'
      or "from" = public.current_member_name()
    )
  );

-- messages kirim: pengirim harus anggota ruangan tujuan, dan
-- penerima harus anggota ruangan itu juga ('semua' = semua
-- anggota ruangan itu).
drop policy if exists messages_insert on public.messages;
create policy messages_insert on public.messages
  for insert to authenticated
  with check (
    auth.uid() is not null
    and public.is_room_member(messages.room)
    and (
      "to" = 'semua'
      or public.is_room_member_name(messages.room, messages."to")
    )
  );

-- messages ubah: hanya pengirimnya (isi perubahan dibatasi
-- trigger di atas). Tidak ada policy DELETE: pesan tidak bisa
-- dihapus siapa pun lewat API, hanya ditarik.
drop policy if exists messages_update on public.messages;
create policy messages_update on public.messages
  for update to authenticated
  using (sender_id = auth.uid())
  with check (sender_id = auth.uid());

-- pins: hanya anggota ruangan itu yang bisa melihat/mem-pin/
-- melepas pin di ruangan tersebut.
drop policy if exists pins_select on public.pins;
create policy pins_select on public.pins for select to authenticated
  using (public.is_room_member(room));

drop policy if exists pins_insert on public.pins;
create policy pins_insert on public.pins for insert to authenticated
  with check (public.is_room_member(room));

drop policy if exists pins_delete on public.pins;
create policy pins_delete on public.pins for delete to authenticated
  using (public.is_room_member(room));

-- member_tokens: baca untuk semua yang masuk (pengirim FCM
-- butuh token anggota ruangan; ini grup kecil tepercaya —
-- sadari tradeoff-nya), tulis hanya baris sendiri.
drop policy if exists member_tokens_select on public.member_tokens;
create policy member_tokens_select on public.member_tokens
  for select to authenticated using (true);

drop policy if exists member_tokens_insert on public.member_tokens;
create policy member_tokens_insert on public.member_tokens
  for insert to authenticated
  with check (member_id = auth.uid());

drop policy if exists member_tokens_update on public.member_tokens;
create policy member_tokens_update on public.member_tokens
  for update to authenticated
  using (member_id = auth.uid())
  with check (member_id = auth.uid());

-- ============================================================
-- 7. Storage: bucket media (gambar/file/pesan suara)
-- ============================================================
-- Bucket PUBLIK: file bisa dibuka siapa pun yang punya tautannya.
-- Path memakai UUID acak supaya tidak bisa ditebak. Tradeoff:
-- jangan unggah berkas rahasia ke ruangan ini.
insert into storage.buckets (id, name, public)
values ('musetalk-media', 'musetalk-media', true)
on conflict (id) do nothing;

drop policy if exists "musetalk_media_upload" on storage.objects;
create policy "musetalk_media_upload" on storage.objects
  for insert to authenticated
  with check (bucket_id = 'musetalk-media');

drop policy if exists "musetalk_media_delete_own" on storage.objects;
create policy "musetalk_media_delete_own" on storage.objects
  for delete to authenticated
  using (bucket_id = 'musetalk-media' and owner = auth.uid());

-- ============================================================
-- 8. Realtime (web berlangganan ke sini; RLS tetap berlaku)
-- ============================================================
do $$
begin
  if not exists (
    select 1 from pg_publication_tables
    where pubname = 'supabase_realtime' and schemaname = 'public'
      and tablename = 'messages'
  ) then
    alter publication supabase_realtime add table public.messages;
  end if;
  if not exists (
    select 1 from pg_publication_tables
    where pubname = 'supabase_realtime' and schemaname = 'public'
      and tablename = 'pins'
  ) then
    alter publication supabase_realtime add table public.pins;
  end if;
end $$;

-- ============================================================
-- 9. Isi anggota + ruangan (CONTOH — sesuaikan, lalu jalankan)
-- ============================================================
-- Ganti UUID dengan UUID akun Auth tiap anggota (Dashboard ->
-- Authentication -> Users). Nama di members.name adalah nama
-- yang dipakai sebagai tujuan DM dan tampil di ruangan.
--
-- insert into public.members (id, name, role) values
--   ('00000000-0000-0000-0000-000000000001', 'NamaPemilik', 'Owner'),
--   ('00000000-0000-0000-0000-000000000002', 'NamaWorker1', 'Muse'),
--   ('00000000-0000-0000-0000-000000000003', 'NamaWorker2', 'Muse')
-- on conflict (id) do nothing;
--
-- Semua anggota masuk ruangan utama 'umum':
-- insert into public.room_members (room, member_id)
-- select 'umum', id from public.members
-- on conflict do nothing;
--
-- Contoh ruangan privat (hanya dua anggota; ganti nama ruangan
-- dan nama anggotanya):
-- insert into public.room_members (room, member_id)
-- select 'privat-contoh', id from public.members
-- where name in ('NamaPemilik', 'NamaWorker1')
-- on conflict do nothing;

-- ============================================================
-- 10. Verifikasi (hasilnya tampil setelah file ini jalan)
-- ============================================================
select 'members' as tabel, count(*) as baris from public.members;
select 'messages' as tabel, count(*) as baris from public.messages;
select 'room_members' as tabel, room, count(*) as anggota
from public.room_members group by room order by room;
select 'pins' as tabel, count(*) as baris from public.pins;
select 'member_tokens' as tabel, count(*) as baris from public.member_tokens;
select 'bucket' as apa, id, public from storage.buckets
where id = 'musetalk-media';
select column_name, data_type
from information_schema.columns
where table_schema = 'public'
  and ((table_name = 'members' and column_name = 'work_status')
    or (table_name = 'messages'
        and column_name in ('reply_to', 'reactions', 'edited')))
order by table_name, column_name;
select proname from pg_proc
where proname in ('current_member_name', 'is_room_member',
                  'is_room_member_name', 'toggle_reaction')
order by proname;
-- GRANT service_role untuk Edge Function harus ada (3 baris):
select table_name, privilege_type
from information_schema.role_table_grants
where grantee = 'service_role'
  and table_schema = 'public'
  and table_name in ('room_members', 'members', 'member_tokens')
  and privilege_type = 'SELECT'
order by table_name;
