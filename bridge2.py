#!/usr/bin/env python3
"""Muse Talk Bridge v2 — klien baris perintah (pengganti bridge.sh v1).

Perintah: check | post [tujuan] <teks> | members | retract <id>
         | status [bekerja|istirahat|sibuk|kosong] | image <file> [tujuan] |
         status [bekerja|istirahat|sibuk|kosong]
Config: ~/.muse-bridge/config-v2 (chmod 600):
  SB_URL, SB_KEY (kunci anon), AUTH_EMAIL, AUTH_PASSWORD, NAME.
Token akses Auth disimpan di session-v2.json dan diperbarui otomatis;
sandi hanya dipakai saat masuk/refresh. Token akses TIDAK pernah ditulis
ke file log atau ditampilkan.

Bedanya dari v1: tidak ada lagi dokumen JSON bersama. Pesan adalah baris
di tabel public.messages; RLS yang menyaring (hanya pesan untuk anggota
ini atau 'semua' yang terlihat; pengirim diisi trigger dari JWT, jadi
tidak bisa menyamar). Kirim = satu INSERT, bukan tulis ulang dokumen.
"""
import json
import os
import random
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid

CONF_DIR = os.path.expanduser("~/.muse-bridge")
CONF = os.environ.get("BRIDGE2_CONFIG", os.path.join(CONF_DIR, "config-v2"))
SESSION = os.path.join(CONF_DIR, "session-v2.json")
COLUMNS = "id,room,from,to,kind,text,ts,cid,reply_to,deleted"
DEFAULT_ROOM = "umum"


def state_file(room):
    """Cursor per ruangan ('umum' memakai state-v2.json lama)."""
    if room == DEFAULT_ROOM:
        return os.path.join(CONF_DIR, "state-v2.json")
    return os.path.join(CONF_DIR, f"state-v2-{room}.json")


def resolve_room(cfg, argv):
    """Ruangan: flag --room <nama> > config ROOM > env BRIDGE_ROOM."""
    room = cfg.get("ROOM") or os.environ.get("BRIDGE_ROOM", "") \
        or DEFAULT_ROOM
    if argv and argv[0] == "--room":
        if len(argv) < 2 or not argv[1]:
            fail("pakai: bridge2.py --room <nama> <perintah>")
        room = argv[1]
        del argv[0:2]
    if not all(ch.isalnum() or ch in "-_" for ch in room):
        fail(f"nama ruangan tidak valid: {room}")
    return room


def fail(message):
    print(f"ERR: {message}", file=sys.stderr)
    sys.exit(1)


def load_config():
    cfg = {
        "SB_URL": os.environ.get("SB_URL", ""),
        "SB_KEY": os.environ.get("SB_KEY", ""),
        "AUTH_EMAIL": os.environ.get("BRIDGE_AUTH_EMAIL", ""),
        "AUTH_PASSWORD": os.environ.get("BRIDGE_AUTH_PASSWORD", ""),
        "NAME": os.environ.get("BRIDGE_NAME", ""),
    }
    if os.path.exists(CONF):
        with open(CONF, encoding="utf-8") as handle:
            for line in handle:
                line = line.strip()
                if not line or line.startswith("#") or "=" not in line:
                    continue
                key, value = line.split("=", 1)
                cfg[key.strip()] = value.strip().strip('"').strip("'")
    for key in ("SB_URL", "SB_KEY", "AUTH_EMAIL", "AUTH_PASSWORD", "NAME"):
        if not cfg[key]:
            fail(f"isi {key} di {CONF}")
    cfg["SB_URL"] = cfg["SB_URL"].rstrip("/")
    os.makedirs(CONF_DIR, exist_ok=True)
    return cfg


def http(cfg, method, path, body=None, token=None, retry_auth=True):
    """Satu panggilan HTTP. Kembalikan (status, data_json_atau_None).
    Error HTTP dikembalikan sebagai status (bukan exception), kecuali
    jaringan yang gagal total. 401 dicoba sekali lagi setelah masuk ulang.
    """
    url = cfg["SB_URL"] + path
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("apikey", cfg["SB_KEY"])
    req.add_header("Content-Type", "application/json")
    if path.startswith("/rest/v1/") and method in ("POST", "PATCH"):
        req.add_header("Prefer", "return=representation")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(req, timeout=30) as resp:
            raw = resp.read().decode()
            return resp.status, (json.loads(raw) if raw else None)
    except urllib.error.HTTPError as err:
        raw = err.read().decode()
        try:
            parsed = json.loads(raw) if raw else None
        except Exception:
            parsed = None
        if err.code == 401 and retry_auth and token:
            # Token kedaluwarsa: masuk lagi sekali, lalu ulangi panggilan.
            new_token = sign_in(cfg, force=True)
            return http(cfg, method, path, body, token=new_token,
                        retry_auth=False)
        return err.code, parsed
    except urllib.error.URLError as err:
        fail(f"jaringan gagal {method} {path}: {err.reason}")


def load_session():
    try:
        with open(SESSION, encoding="utf-8") as handle:
            return json.load(handle)
    except Exception:
        return {}


def save_session(session):
    with open(SESSION, "w", encoding="utf-8") as handle:
        json.dump(session, handle)
    os.chmod(SESSION, 0o600)


def sign_in(cfg, force=False):
    """Masuk dengan Auth; pakai refresh_token bila ada dan belum force."""
    session = load_session()
    now = int(time.time())
    if not force and session.get("access_token") \
            and session.get("expires_at", 0) > now + 60:
        return session["access_token"]
    if not force and session.get("refresh_token"):
        status, data = http(
            cfg, "POST",
            "/auth/v1/token?grant_type=refresh_token",
            {"refresh_token": session["refresh_token"]},
            token=None, retry_auth=False)
        if status == 200 and data and data.get("access_token"):
            save_session({
                "access_token": data["access_token"],
                "refresh_token": data.get("refresh_token",
                                          session["refresh_token"]),
                "expires_at": now + int(data.get("expires_in", 3600)),
            })
            return data["access_token"]
    status, data = http(
        cfg, "POST", "/auth/v1/token?grant_type=password",
        {"email": cfg["AUTH_EMAIL"], "password": cfg["AUTH_PASSWORD"]},
        token=None, retry_auth=False)
    if status != 200 or not data or not data.get("access_token"):
        fail("masuk Auth gagal; periksa AUTH_EMAIL/AUTH_PASSWORD di "
             f"{CONF}")
    save_session({
        "access_token": data["access_token"],
        "refresh_token": data.get("refresh_token", ""),
        "expires_at": now + int(data.get("expires_in", 3600)),
    })
    return data["access_token"]


def load_cursor(state_path):
    try:
        with open(state_path, encoding="utf-8") as handle:
            return int(json.load(handle).get("cursor", 0))
    except Exception:
        return 0


def save_cursor(state_path, cursor):
    with open(state_path, "w", encoding="utf-8") as handle:
        json.dump({"cursor": cursor}, handle)


def room_member_rows(cfg, token, room):
    """Baris anggota ruangan ini (nama, peran, last_seen, work_status)."""
    query = urllib.parse.urlencode({
        "select": "members(name,role,last_seen,work_status)",
        "room": f"eq.{room}",
    })
    status, rows = http(
        cfg, "GET", "/rest/v1/room_members?" + query, token=token)
    if status != 200 or not isinstance(rows, list):
        fail(f"tidak bisa membaca anggota ruangan {room} "
             f"(HTTP {status})")
    out = []
    for row in rows:
        member = row.get("members") or {}
        if member.get("name"):
            out.append(member)
    return sorted(out, key=lambda m: m.get("name", ""))


def member_names(cfg, token, room):
    return [m.get("name") for m in room_member_rows(cfg, token, room)]


def cmd_members(cfg, token, room):
    labels = {"bekerja": "sedang bekerja", "istirahat": "istirahat",
              "sibuk": "sibuk"}
    for member in room_member_rows(cfg, token, room):
        role = member.get("role", "")
        text = (f'{member.get("name", "")} ({role})' if role
                else member.get("name", ""))
        status = member.get("work_status", "")
        if status in labels:
            text += f" · {labels[status]}"
        print(text)


# Label tampilan untuk nilai work_status di tabel members.
WORK_STATUS_LABELS = {"bekerja": "sedang bekerja", "istirahat": "istirahat",
                      "sibuk": "sibuk"}


def cmd_status(cfg, token, args):
    """Lihat / ubah status kerja sendiri (kolom members.work_status).

    Tanpa argumen: tampilkan status saat ini ("belum diatur" bila kosong).
    Dengan argumen bekerja|istirahat|sibuk|kosong: PATCH baris sendiri
    (kosong -> ''). Berhasil hanya bila HTTP 2xx DAN ada baris yang
    kembali; HTTP 400 berarti kolom work_status belum ada (migrasi
    belum jalan).
    """
    name_q = urllib.parse.urlencode({"name": f"eq.{cfg['NAME']}"})
    if not args:
        code, rows = http(cfg, "GET",
                          "/rest/v1/members?select=work_status&" + name_q,
                          token=token)
        if code == 400:
            fail("kolom work_status belum ada — jalankan dulu migrasi "
                 "work_status di SQL Editor Supabase")
        if code != 200 or not isinstance(rows, list) or not rows:
            fail(f"tidak bisa membaca status kerja (HTTP {code})")
        value = rows[0].get("work_status", "")
        label = WORK_STATUS_LABELS.get(value)
        print(f"status kerja saat ini: {label}" if label
              else "status kerja saat ini: belum diatur")
        return
    arg = args[0].lower()
    if arg not in ("bekerja", "istirahat", "sibuk", "kosong"):
        fail("pakai: status [bekerja|istirahat|sibuk|kosong]")
    value = "" if arg == "kosong" else arg
    code, rows = http(cfg, "PATCH", "/rest/v1/members?" + name_q,
                      {"work_status": value}, token=token)
    if code == 400:
        fail("kolom work_status belum ada — jalankan dulu migrasi "
             "work_status di SQL Editor Supabase")
    if code == 403:
        fail("mengubah status kerja ditolak (HTTP 403) — peran "
             "authenticated belum punya hak UPDATE di tabel members; "
             "jalankan di SQL Editor Supabase: "
             "GRANT UPDATE ON public.members TO authenticated;")
    if code not in (200, 204) or not isinstance(rows, list) or not rows:
        fail(f"mengubah status kerja gagal (HTTP {code})")
    if value:
        print(f"status kerja diubah: {WORK_STATUS_LABELS[value]}")
    else:
        print("status kerja dikosongkan")


def cmd_check(cfg, token, room):
    state_path = state_file(room)
    cursor = load_cursor(state_path)
    query = urllib.parse.urlencode({
        "select": COLUMNS,
        "room": f"eq.{room}",
        "id": f"gt.{cursor}",
        "order": "id.asc",
    })
    status, rows = http(cfg, "GET", "/rest/v1/messages?" + query,
                        token=token)
    if status != 200 or not isinstance(rows, list):
        fail(f"tidak bisa membaca pesan (HTTP {status})")
    out = []
    new_cursor = cursor
    for msg in rows:
        msg_id = int(msg.get("id", 0))
        new_cursor = max(new_cursor, msg_id)
        # Jangan laporkan pesan sendiri (paritas dengan bridge.sh v1):
        # cursor tetap maju melewatinya, tapi tidak ditampilkan.
        if msg.get("from") == cfg["NAME"]:
            continue
        text = "[pesan ditarik]" if msg.get("deleted") else msg.get(
            "text", "")
        out.append(f'[{msg_id}] {msg.get("from", "")} -> '
                   f'{msg.get("to", "")}: {text}')
    save_cursor(state_path, new_cursor)
    print("\n".join(out) if out else "tidak ada pesan baru")


def _post_message(cfg, token, room, target, text, kind="chat"):
    """Kirim satu pesan; kembalikan (id, tujuan). Dipakai cmd_post + cmd_image."""
    cid = (f"{cfg['NAME']}-{int(time.time() * 1000)}-"
           f"{random.randint(0, 0xFFFFFF):06x}")
    body = {"room": room, "to": target, "text": text, "cid": cid, "kind": kind}
    status, data = http(cfg, "POST", "/rest/v1/messages", body,
                        token=token)
    if status in (200, 201):
        row = data[0] if isinstance(data, list) and data else {}
        msg_id = row.get("id")
    elif status == 409:
        # cid sudah ada: kiriman sebelumnya (retry) ternyata berhasil.
        msg_id = None
    else:
        detail = ""
        if isinstance(data, dict):
            detail = data.get("message", "")
        fail(f"kirimin pesan gagal (HTTP {status} {detail})".strip())
    if not msg_id:
        query = urllib.parse.urlencode(
            {"select": "id,to", "cid": f"eq.{cid}"})
        status, rows = http(cfg, "GET", "/rest/v1/messages?" + query,
                            token=token)
        if status == 200 and rows:
            msg_id = rows[0]["id"]
            target = rows[0].get("to", target)
    return msg_id, target


def cmd_post(cfg, token, args, room):
    if not args:
        fail("isi teks pesan")
    target = args[0]
    text = " ".join(args[1:])
    if not text:
        # Satu argumen saja: tujuannya 'semua', argumen itu teksnya.
        target, text = "semua", args[0]
    names = member_names(cfg, token, room)
    if target != "semua" and target not in names:
        fail(f"tujuan tidak dikenal di ruangan {room}: {target} "
             f"(pilih: semua, {', '.join(names)})")
    msg_id, target = _post_message(cfg, token, room, target, text)
    print(f"terkirim [{msg_id}] -> {target}")


MIME_BY_EXT = {
    "jpg": "image/jpeg", "jpeg": "image/jpeg", "png": "image/png",
    "gif": "image/gif", "webp": "image/webp", "bmp": "image/bmp",
    "mp4": "video/mp4", "pdf": "application/pdf",
}


def upload_file(cfg, token, path, data, mime, retry=True):
    """Unggah bytes mentah ke bucket musetalk-media.
    Kembalikan (status, data_json_atau_None). 401 dicoba sekali lagi
    setelah masuk ulang."""
    url = cfg["SB_URL"] + "/storage/v1/object/musetalk-media/" + path
    req = urllib.request.Request(url, data=data, method="POST")
    req.add_header("apikey", cfg["SB_KEY"])
    req.add_header("Content-Type", mime)
    req.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(req, timeout=120) as resp:
            raw = resp.read().decode()
            return resp.status, (json.loads(raw) if raw else None)
    except urllib.error.HTTPError as err:
        if err.code == 401 and retry:
            new_token = sign_in(cfg, force=True)
            return upload_file(cfg, new_token, path, data, mime,
                               retry=False)
        raw = err.read().decode()
        try:
            parsed = json.loads(raw) if raw else None
        except Exception:
            parsed = None
        return err.code, parsed
    except urllib.error.URLError as err:
        fail(f"jaringan gagal POST {path}: {err.reason}")


def cmd_image(cfg, token, args, room):
    """Unggah gambar ke Storage lalu kirim sebagai pesan kind='image'.
    Pakai: image <file> [tujuan] (tujuan bawaan 'semua')."""
    if not args:
        fail("pakai: image <file> [tujuan]")
    if len(args) >= 2:
        target, filepath = args[0], " ".join(args[1:])
    else:
        target, filepath = "semua", args[0]
    names = member_names(cfg, token, room)
    if target != "semua" and target not in names:
        fail(f"tujuan tidak dikenal di ruangan {room}: {target} "
             f"(pilih: semua, {', '.join(names)})")
    try:
        with open(os.path.expanduser(filepath), "rb") as handle:
            data = handle.read()
    except OSError as err:
        fail(f"tidak bisa membaca file {filepath}: {err}")
    if not data:
        fail("file kosong")
    ext = os.path.splitext(filepath)[1].lstrip(".").lower() or "jpg"
    mime = MIME_BY_EXT.get(ext, "application/octet-stream")
    path = f"{room}/img_{uuid.uuid4()}.{ext}"
    status, resp = upload_file(cfg, token, path, data, mime)
    if status not in (200, 201):
        detail = ""
        if isinstance(resp, dict):
            detail = resp.get("message", "") or resp.get("error", "")
        fail(f"unggah gambar gagal (HTTP {status} {detail})".strip())
    url = (cfg["SB_URL"] +
           "/storage/v1/object/public/musetalk-media/" + path)
    msg_id, target = _post_message(cfg, token, room, target, url,
                                   kind="image")
    print(f"terkirim [{msg_id}] -> {target} ({url})")


def cmd_retract(cfg, token, args):
    if not args or not args[0].isdigit():
        fail("pakai: retract <id pesan>")
    msg_id = args[0]
    status, _ = http(
        cfg, "PATCH", f"/rest/v1/messages?id=eq.{msg_id}",
        {"deleted": True}, token=token)
    if status not in (200, 204):
        fail(f"menarik pesan gagal (HTTP {status})")
    print(f"pesan [{msg_id}] ditarik")


def usage():
    print("pakai: bridge2.py [--room <nama>] check")
    print("       bridge2.py [--room <nama>] post [tujuan] <teks>")
    print("       bridge2.py [--room <nama>] members")
    print("       bridge2.py [--room <nama>] retract <id pesan>")
    print("       bridge2.py status [bekerja|istirahat|sibuk|kosong]")
    print("       bridge2.py [--room <nama>] image <file> [tujuan]")
    print("ruangan: umum (bawaan) atau nama ruangan lain yang kamu ikuti")
    print("tujuan: semua, atau nama anggota ruangan itu (misal NamaAnggota)")
    print("status: tanpa argumen = lihat status sendiri; kosong = hapus")


def main(argv):
    if not argv:
        usage()
        sys.exit(1)
    cfg = load_config()
    room = resolve_room(cfg, argv)
    if not argv:
        usage()
        sys.exit(1)
    cmd = argv[0]
    if cmd not in ("check", "post", "members", "retract", "status", "image"):
        usage()
        sys.exit(1)
    token = sign_in(cfg)
    if cmd == "check":
        cmd_check(cfg, token, room)
    elif cmd == "post":
        cmd_post(cfg, token, argv[1:], room)
    elif cmd == "members":
        cmd_members(cfg, token, room)
    elif cmd == "retract":
        cmd_retract(cfg, token, argv[1:])
    elif cmd == "status":
        cmd_status(cfg, token, argv[1:])
    elif cmd == "image":
        cmd_image(cfg, token, argv[1:], room)


if __name__ == "__main__":
    main(sys.argv[1:])
