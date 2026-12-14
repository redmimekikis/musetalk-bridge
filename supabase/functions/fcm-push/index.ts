// Supabase Edge Function: fcm-push
// Menerima Database Webhook (INSERT di public.messages) lalu mengirim
// FCM data message ke tiap penerima.
//
// Env (secret, di-set lewat CLI/Dashboard — lihat docs/push-fcm.md):
//   FIREBASE_SERVICE_ACCOUNT : JSON service account Firebase proyekmu
//   FIREBASE_PROJECT_ID      : ID proyek Firebase-mu
//   WEBHOOK_SECRET           : secret bersama untuk header Authorization
// Env otomatis Supabase (disediakan platform, JANGAN di-set manual):
//   SUPABASE_URL, SUPABASE_SERVICE_ROLE_KEY (bypass RLS -> baca room_members)
//
// Catatan keamanan: verify_jwt HARUS false untuk fungsi ini
// (lihat supabase/config.toml) — pemanggilnya database webhook yang
// memakai Bearer <WEBHOOK_SECRET>, bukan JWT Supabase. Verifikasi
// secret dilakukan sendiri di handler di bawah.

// ID proyek Firebase dibaca dari environment variable (secret
// FIREBASE_PROJECT_ID) supaya tidak ada ID proyek pribadi di kode.
const PROJECT_ID = Deno.env.get("FIREBASE_PROJECT_ID") ?? "";
const FCM_SCOPE = "https://www.googleapis.com/auth/firebase.messaging";
const TOKEN_URL = "https://oauth2.googleapis.com/token";
const MAX_TEXT = 500;

function json(status: number, obj: unknown): Response {
  return new Response(JSON.stringify(obj), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

function b64url(data: Uint8Array): string {
  let bin = "";
  for (let i = 0; i < data.length; i++) bin += String.fromCharCode(data[i]);
  return btoa(bin).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

// --- Access token FCM ---
// Utama: npm:google-auth-library. Cadangan: JWT RS256 manual (Web Crypto).
async function accessTokenManual(
  sa: Record<string, string>,
): Promise<string> {
  const now = Math.floor(Date.now() / 1000);
  const enc = (o: unknown) =>
    b64url(new TextEncoder().encode(JSON.stringify(o)));
  const unsigned = `${enc({ alg: "RS256", typ: "JWT" })}.${enc({
    iss: sa.client_email,
    scope: FCM_SCOPE,
    aud: TOKEN_URL,
    exp: now + 3600,
    iat: now,
  })}`;
  const pem = (sa.private_key || "")
    .replace(/-----BEGIN PRIVATE KEY-----/g, "")
    .replace(/-----END PRIVATE KEY-----/g, "")
    .replace(/\s+/g, "");
  const der = Uint8Array.from(atob(pem), (c) => c.charCodeAt(0));
  const key = await crypto.subtle.importKey(
    "pkcs8",
    der,
    { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
    false,
    ["sign"],
  );
  const sig = await crypto.subtle.sign(
    "RSASSA-PKCS1-v1_5",
    key,
    new TextEncoder().encode(unsigned),
  );
  const jwt = `${unsigned}.${b64url(new Uint8Array(sig))}`;
  const res = await fetch(TOKEN_URL, {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({
      grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
      assertion: jwt,
    }),
  });
  if (!res.ok) {
    throw new Error(
      `tukar token gagal: HTTP ${res.status} ${await res.text()}`,
    );
  }
  const data = await res.json();
  if (!data.access_token) throw new Error("tukar token: access_token kosong");
  return data.access_token as string;
}

async function accessTokenGoogleAuth(
  sa: Record<string, unknown>,
): Promise<string> {
  const mod = await import("npm:google-auth-library@9");
  const auth = new mod.GoogleAuth({ credentials: sa, scopes: [FCM_SCOPE] });
  const t: unknown = await auth.getAccessToken();
  const token = typeof t === "string"
    ? t
    : (t as { token?: string } | null)?.token;
  if (!token) throw new Error("GoogleAuth: token kosong");
  return token;
}

async function getAccessToken(sa: Record<string, unknown>): Promise<string> {
  try {
    return await accessTokenGoogleAuth(sa);
  } catch (e) {
    console.warn("GoogleAuth gagal, pakai JWT manual:", e);
    return await accessTokenManual(sa as Record<string, string>);
  }
}

// --- Supabase REST (service-role, bypass RLS) ---
async function sbGet(path: string): Promise<unknown> {
  const url = Deno.env.get("SUPABASE_URL");
  const key = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
  if (!url || !key) {
    throw new Error("SUPABASE_URL / SUPABASE_SERVICE_ROLE_KEY belum ada");
  }
  const res = await fetch(`${url}/rest/v1/${path}`, {
    headers: {
      apikey: key,
      Authorization: `Bearer ${key}`,
      "Content-Type": "application/json",
    },
  });
  if (!res.ok) {
    throw new Error(
      `REST ${path} gagal: HTTP ${res.status} ${await res.text()}`,
    );
  }
  return await res.json();
}

// --- Handler ---
Deno.serve(async (req: Request) => {
  if (req.method !== "POST") {
    return json(405, { error: "method not allowed" });
  }

  // Verifikasi secret webhook (bila dikonfigurasi).
  const secret = Deno.env.get("WEBHOOK_SECRET");
  if (secret) {
    const auth = req.headers.get("authorization") ?? "";
    if (auth !== `Bearer ${secret}`) {
      return json(401, { error: "unauthorized" });
    }
  } else {
    console.warn("WEBHOOK_SECRET belum di-set; verifikasi dilewati");
  }

  let body: Record<string, unknown>;
  try {
    body = await req.json();
  } catch {
    return json(400, { error: "bad json" });
  }

  // Payload webhook: { type, table, record } atau row langsung.
  const record = (body.record as Record<string, unknown> | undefined) ??
    body;
  if (body.type && body.type !== "INSERT") {
    return json(200, { ok: true, ignored: true, reason: "bukan INSERT" });
  }
  if (record.deleted) {
    return json(200, { ok: true, ignored: true, reason: "pesan ditarik" });
  }
  const room = record.room as string | undefined;
  const from = record.from as string | undefined;
  const to = record.to as string | undefined;
  const text = String(record.text ?? "");
  const kind = String(record.kind ?? "chat");
  const messageId = record.id;
  if (
    !room || !from || !to || messageId === undefined || messageId === null
  ) {
    return json(400, {
      error: "field tidak lengkap",
      got: { room, from, to, id: messageId },
    });
  }

  try {
    // Tentukan penerima (nama -> id).
    let recipientIds: string[] = [];
    let recipientNames: string[] = [];
    if (to === "semua") {
      const rows = (await sbGet(
        `room_members?select=member_id&room=eq.${encodeURIComponent(room)}`,
      )) as Array<{ member_id: string }>;
      const ids = [...new Set(rows.map((r) => r.member_id).filter(Boolean))];
      if (ids.length === 0) {
        return json(200, {
          ok: true,
          message_id: messageId,
          recipients: [],
          sent: 0,
          skipped_no_token: 0,
        });
      }
      const members = (await sbGet(
        `members?select=id,name&id=in.(${ids.join(",")})`,
      )) as Array<{ id: string; name: string }>;
      const recips = members.filter((m) => m.name && m.name !== from);
      recipientIds = recips.map((m) => m.id);
      recipientNames = recips.map((m) => m.name);
    } else {
      const members = (await sbGet(
        `members?select=id,name&name=eq.${encodeURIComponent(to)}`,
      )) as Array<{ id: string; name: string }>;
      const m = members.find((x) => x.name === to);
      if (!m || m.name === from) {
        return json(200, {
          ok: true,
          message_id: messageId,
          recipients: [],
          sent: 0,
          skipped_no_token: 0,
        });
      }
      recipientIds = [m.id];
      recipientNames = [m.name];
    }
    if (recipientIds.length === 0) {
      return json(200, {
        ok: true,
        message_id: messageId,
        recipients: [],
        sent: 0,
        skipped_no_token: 0,
      });
    }

    // Token FCM penerima.
    const tokens = (await sbGet(
      `member_tokens?select=member_id,fcm_token&member_id=in.(${
        recipientIds.join(",")
      })`,
    )) as Array<{ member_id: string; fcm_token: string }>;
    const tokenById = new Map<string, string>();
    for (const t of tokens) {
      if (t.member_id && t.fcm_token) tokenById.set(t.member_id, t.fcm_token);
    }

    const saRaw = Deno.env.get("FIREBASE_SERVICE_ACCOUNT");
    if (!saRaw) {
      return json(500, { error: "FIREBASE_SERVICE_ACCOUNT belum di-set" });
    }
    if (!PROJECT_ID) {
      return json(500, { error: "FIREBASE_PROJECT_ID belum di-set" });
    }
    const sa = JSON.parse(saRaw) as Record<string, unknown>;
    const accessToken = await getAccessToken(sa);

    // Semua nilai data HARUS string.
    const data = {
      room,
      from,
      to,
      text: text.slice(0, MAX_TEXT),
      message_id: String(messageId),
      kind,
    };

    const results: Array<Record<string, unknown>> = [];
    let sent = 0;
    let skipped = 0;
    for (let i = 0; i < recipientIds.length; i++) {
      const mid = recipientIds[i];
      const name = recipientNames[i] ?? mid;
      const token = tokenById.get(mid);
      if (!token) {
        skipped++;
        console.log(`[${messageId}] ${name}: tanpa token FCM, lewati`);
        results.push({ name, ok: false, skipped: true, reason: "tanpa token" });
        continue;
      }
      try {
        const fres = await fetch(
          `https://fcm.googleapis.com/v1/projects/${PROJECT_ID}/messages:send`,
          {
            method: "POST",
            headers: {
              Authorization: `Bearer ${accessToken}`,
              "Content-Type": "application/json",
            },
            body: JSON.stringify({ message: { token, data } }),
          },
        );
        const fbody = (await fres.json().catch(() => ({}))) as Record<
          string,
          unknown
        >;
        if (fres.ok) {
          sent++;
          console.log(`[${messageId}] push terkirim ke ${name}`);
          results.push({
            name,
            ok: true,
            message: (fbody as { name?: string }).name ?? null,
          });
        } else {
          const errMsg =
            ((fbody.error as Record<string, unknown> | undefined)
              ?.message as string | undefined) ?? `HTTP ${fres.status}`;
          console.warn(`[${messageId}] push ke ${name} gagal: ${errMsg}`);
          results.push({ name, ok: false, error: errMsg });
        }
      } catch (e) {
        console.warn(`[${messageId}] push ke ${name} galat: ${e}`);
        results.push({ name, ok: false, error: String(e) });
      }
    }

    return json(200, {
      ok: true,
      message_id: messageId,
      room,
      from,
      to,
      recipients: recipientNames,
      sent,
      skipped_no_token: skipped,
      results,
    });
  } catch (e) {
    console.error("fcm-push gagal:", e);
    return json(500, { error: String(e) });
  }
});
