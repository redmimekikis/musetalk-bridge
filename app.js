"use strict";
// Muse Talk Bridge — web v2 (Auth per anggota + tabel messages/messages).
// Data layer baru; UI/rendering mengikuti web v1 (tanpa reaksi emoji dan
// tanpa ganti nama ruangan — keduanya butuh kolom/tabel tambahan).
// Masuk memakai akun Auth (email + sandi). Sesi disimpan supabase-js.
// Pesan dibaca dari tabel public.messages (RLS menyaring: hanya pesan
// untuk anggota ini, untuk semua, atau dari anggota ini). Kirim = satu
// INSERT (pengirim/waktu diisi trigger server). Tarik pesan = UPDATE
// deleted=true (hanya pengirim, hanya false -> true, dijaga trigger).

const STORAGE_KEY = "musetalk-bridge-config-v2";
const DEFAULT_ROOM = "umum";
// Label ruangan: 'umum' tampil sebagai "Muse Talk"; ruangan lain
// (termasuk ruangan privat buatanmu) tampil dengan id-nya apa adanya.
const ROOM_NAMES = {
  "umum": "Muse Talk"
};
const ROOM_SUBTITLES = {
  "umum": "Ruangan utama"
};

const setupSection = document.getElementById("setup");
const chatSection = document.getElementById("chat");
const setupForm = document.getElementById("setup-form");
const sendForm = document.getElementById("send-form");
const emailInput = document.getElementById("email");
const passwordInput = document.getElementById("password");
const urlInput = document.getElementById("url");
const keyInput = document.getElementById("key");
const messageInput = document.getElementById("message");
const recipientSelect = document.getElementById("recipient");
const membersList = document.getElementById("members");
const messagesList = document.getElementById("messages");
const identity = document.getElementById("identity");
const membersTitle = document.getElementById("members-title");
const memberStack = document.getElementById("member-stack");
const chatViewport = document.getElementById("main-content");
const sidebar = document.getElementById("main-sidebar");
const backdrop = document.getElementById("mobile-backdrop");
const topbarMenu = document.getElementById("topbar-menu");
const topbarMore = document.getElementById("topbar-more");
const statusBox = document.getElementById("status");
const errorBox = document.getElementById("error");
const roomList = document.getElementById("room-list");
const searchToggle = document.getElementById("search-toggle");
const searchPanel = document.getElementById("search-panel");
const searchInput = document.getElementById("search-input");
const searchResults = document.getElementById("search-results");
const quoteBar = document.getElementById("quote-bar");
const quoteBarText = document.getElementById("quote-bar-text");
const mentionPopover = document.getElementById("mention-popover");
const notificationButton = document.getElementById("menu-notifications");
const notificationLabel = document.getElementById("notification-label");

const ONLINE_WINDOW_MS = 10 * 60 * 1000;
const NOTIFICATION_KEY = "musetalk-bridge-notifications";

let savedConfig = loadSavedConfig();
let client = null;
let myName = null;
let myId = null;
let myRole = null;
let currentRoom = DEFAULT_ROOM;
let myRooms = [DEFAULT_ROOM];
let refreshTimer = null;
let realtimeChannel = null;
let busy = false;
let currentMembers = [];
let currentMessages = [];
let replyToMessage = null;
let knownMessageKeys = null;
let unreadAfterId = null;
let unreadBoundaryReady = false;
let notificationsEnabled = localStorage.getItem(NOTIFICATION_KEY) === "on";

function loadSavedConfig() {
  try {
    const saved = JSON.parse(localStorage.getItem(STORAGE_KEY) || "null");
    if (saved && saved.url && saved.key) return saved;
  } catch (_) {
    // Abaikan konfigurasi lokal yang rusak.
  }
  return null;
}

let statusTimer = null;
let errorTimer = null;

function setStatus(text, timeout = 3500) {
  clearTimeout(statusTimer);
  statusTimer = null;
  statusBox.querySelector(".toast-message").textContent = text || "";
  statusBox.hidden = !text;
  if (text && timeout > 0) {
    statusTimer = setTimeout(() => {
      statusTimer = null;
      statusBox.querySelector(".toast-message").textContent = "";
      statusBox.hidden = true;
    }, timeout);
  }
}

function setError(text, timeout = 8000) {
  clearTimeout(errorTimer);
  errorTimer = null;
  errorBox.querySelector(".toast-message").textContent = text || "";
  errorBox.hidden = !text;
  if (text && timeout > 0) {
    errorTimer = setTimeout(() => {
      errorTimer = null;
      errorBox.querySelector(".toast-message").textContent = "";
      errorBox.hidden = true;
    }, timeout);
  }
}

statusBox.querySelector(".toast-close").addEventListener("click", () => setStatus(""));
errorBox.querySelector(".toast-close").addEventListener("click", () => setError(""));

const THEME_KEY = "musetalk-bridge-theme";
const sunIcon = '<svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="12" cy="12" r="4"/><path d="M12 2v2M12 20v2M4.93 4.93l1.41 1.41M17.66 17.66l1.41 1.41M2 12h2M20 12h2M6.34 17.66l-1.41 1.41M19.07 4.93l-1.41 1.41"/></svg>';
const moonIcon = '<svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M12 3a6 6 0 0 0 9 9 9 9 0 1 1-9-9Z"/></svg>';
const eyeIcon = '<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M2 12s3-7 10-7 10 7 10 7-3 7-10 7-10-7-10-7Z"/><circle cx="12" cy="12" r="3"/></svg>';
const eyeOffIcon = '<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M9.88 9.88a3 3 0 1 0 4.24 4.24"/><path d="M10.73 5.08A10.43 10.43 0 0 1 12 5c7 0 10 7 10 7a13.16 13.16 0 0 1-1.67 2.68"/><path d="M6.61 6.61A13.526 13.526 0 0 0 2 12s3 7 10 7a9.74 9.74 0 0 0 5.39-1.61"/><line x1="2" x2="22" y1="2" y2="22"/></svg>';

function applyTheme(theme) {
  const next = theme === "light" ? "light" : "dark";
  document.documentElement.dataset.theme = next;
  localStorage.setItem(THEME_KEY, next);
  document.querySelector('meta[name="theme-color"]').content = next === "light" ? "#606BD8" : "#04050a";
  for (const button of [document.getElementById("setup-theme"), document.getElementById("chat-theme")]) {
    button.innerHTML = next === "dark" ? sunIcon : moonIcon;
    button.setAttribute("aria-label", next === "dark" ? "Ubah ke mode terang" : "Ubah ke mode gelap");
    button.title = next === "dark" ? "Mode Terang" : "Mode Gelap";
  }
}

function toggleTheme() {
  applyTheme(document.documentElement.dataset.theme === "dark" ? "light" : "dark");
}

function initials(name) {
  return String(name || "?").trim().split(/\s+/).slice(0, 2).map((part) => part.charAt(0)).join("").toUpperCase() || "?";
}

function avatar(name, size, extraClass = "", singleInitial = false) {
  const item = document.createElement("span");
  item.className = `avatar-fallback avatar-ring-muse ${extraClass}`.trim();
  item.style.width = `${size}px`;
  item.style.height = `${size}px`;
  item.setAttribute("aria-hidden", "true");
  item.textContent = singleInitial ? initials(name).charAt(0) : initials(name);
  return item;
}

function normalizeUrl(value) {
  const url = new URL(value.trim());
  if (url.protocol !== "https:") {
    throw new Error("Alamat Supabase harus memakai https.");
  }
  return url.origin;
}

function describeError(error) {
  if (!error) return "Terjadi kesalahan yang tidak diketahui.";
  const message = error.message || String(error);
  if (/invalid login credentials/i.test(message)) {
    return "Email atau sandi salah. Periksa lagi akun Auth-mu.";
  }
  if (/42501|permission denied|row-level security/i.test(message)) {
    return "Akses ditolak server (RLS). Akun ini mungkin belum terdaftar sebagai anggota.";
  }
  if (/23505|duplicate key/i.test(message)) {
    return "Pesan ini sudah terkirim (duplikat).";
  }
  if (/failed to fetch|network|tidak terjangkau/i.test(message)) {
    return "Server Supabase tidak terjangkau. Periksa alamat proyek dan koneksi internet.";
  }
  return message;
}

function normalizeMember(row) {
  return {
    name: row.name,
    role: row.role || "Muse",
    lastSeen: row.last_seen || null
  };
}

function normalizeMessage(row) {
  return {
    id: Number(row.id) || 0,
    from: row.from,
    to: row.to,
    kind: row.kind || "chat",
    text: row.text || "",
    ts: row.ts,
    cid: row.cid,
    replyTo: row.reply_to ? Number(row.reply_to) : null,
    // v1.4: reaksi {"👍": ["NamaAnggota"]}; kolom belum ada -> objek kosong.
    reactions: (row.reactions && typeof row.reactions === "object") ? row.reactions : {},
    deleted: Boolean(row.deleted)
  };
}

async function resolveMyMember() {
  const { data: { user }, error } = await client.auth.getUser();
  if (error || !user) throw new Error("Sesi masuk tidak ditemukan. Masuk lagi.");
  myId = user.id;
  const { data, error: memberError } = await client
    .from("members")
    .select("name,role")
    .eq("id", user.id)
    .single();
  if (memberError || !data) {
    throw new Error("Akun ini belum terdaftar sebagai anggota ruangan.");
  }
  myName = data.name;
  myRole = data.role;
}

function roomDisplayName(room) {
  return ROOM_NAMES[room] || room;
}

function roomSubtitle(room) {
  return ROOM_SUBTITLES[room] || "";
}

async function loadRooms() {
  const { data, error } = await client
    .from("room_members")
    .select("room");
  if (error) throw new Error(describeError(error));
  const rooms = [...new Set((data || []).map((row) => row.room))];
  myRooms = rooms.length ? rooms : [DEFAULT_ROOM];
  if (!myRooms.includes(currentRoom)) currentRoom = myRooms[0];
  return myRooms;
}

async function loadMembers() {
  const { data, error } = await client
    .from("room_members")
    .select("members(name,role,last_seen)")
    .eq("room", currentRoom);
  if (error) throw new Error(describeError(error));
  return (data || [])
    .map((row) => row.members)
    .filter(Boolean)
    .map(normalizeMember)
    .sort((a, b) => a.name.localeCompare(b.name, "id-ID"));
}

async function loadMessages() {
  const { data, error } = await client
    .from("messages")
    .select("id,room,from,to,kind,text,ts,cid,reply_to,reactions,deleted")
    .eq("room", currentRoom)
    .order("id", { ascending: false })
    .limit(200);
  if (error) throw new Error(describeError(error));
  return (data || []).reverse().map(normalizeMessage);
}

async function sendMessageRow({ to, text, cid, replyTo }) {
  const { data, error } = await client
    .from("messages")
    .insert([{
      room: currentRoom,
      to,
      text,
      cid,
      reply_to: replyTo || null
    }])
    .select("id");
  if (error) {
    if (error.code === "23505") {
      // cid sudah ada: kiriman sebelumnya (retry) ternyata berhasil.
      const { data: existing } = await client
        .from("messages")
        .select("id")
        .eq("cid", cid)
        .single();
      if (existing) return existing.id;
    }
    throw new Error(describeError(error));
  }
  return data && data[0] ? Number(data[0].id) : null;
}

async function retractMessageRow(id) {
  const { error } = await client
    .from("messages")
    .update({ deleted: true })
    .eq("id", id);
  if (error) throw new Error(describeError(error));
}

// v1.4: toggle reaksi lewat fungsi toggle_reaction (migrasi v1.4).
// Melempar bila fungsi belum ada — pemanggil menampilkan pesan yang jelas.
const REACTION_EMOJIS = ["👍", "❤️", "😂", "😮", "😢", "🙏"];

async function toggleReactionRow(id, emoji) {
  const { data, error } = await client.rpc("toggle_reaction", {
    p_message_id: Number(id),
    p_emoji: emoji
  });
  if (error) throw new Error(describeError(error));
  return data || {};
}

function formatTime(value) {
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return "";
  return date.toLocaleTimeString("id-ID", { hour: "2-digit", minute: "2-digit" }).replace(":", ".");
}

function messageKey(message) {
  return message.cid || `id-${message.id}`;
}

function lastReadStorageKey() {
  return `musetalk-bridge-last-read:${savedConfig ? savedConfig.url : ""}:${myName || ""}`;
}

function prepareUnreadBoundary(messages) {
  if (unreadBoundaryReady || !myName) return;
  unreadBoundaryReady = true;
  const maxId = messages.reduce((max, message) => Math.max(max, Number(message.id) || 0), 0);
  const saved = Number(localStorage.getItem(lastReadStorageKey()));
  unreadAfterId = Number.isFinite(saved) && saved > 0 && saved < maxId ? saved : null;
  localStorage.setItem(lastReadStorageKey(), String(maxId));
}

function rememberRead(messages) {
  if (!myName || !unreadBoundaryReady) return;
  const maxId = messages.reduce((max, message) => Math.max(max, Number(message.id) || 0), 0);
  if (maxId > 0) localStorage.setItem(lastReadStorageKey(), String(maxId));
}

function notifyNewMessages(messages) {
  const keys = new Set(messages.map(messageKey));
  if (knownMessageKeys === null) {
    knownMessageKeys = keys;
    return;
  }
  const fresh = messages.filter((message) =>
    !knownMessageKeys.has(messageKey(message)) &&
    myName && message.from !== myName && !message.deleted
  );
  knownMessageKeys = keys;
  if (!fresh.length || !notificationsEnabled || !("Notification" in window)) return;
  if (Notification.permission !== "granted") return;
  if (!document.hidden && document.hasFocus()) return;
  const message = fresh[fresh.length - 1];
  const notification = new Notification(`${message.from || "Anggota"} di ${roomDisplayName(currentRoom)}`, {
    body: String(message.text || "").slice(0, 160),
    tag: `musetalk-bridge-${messageKey(message)}`
  });
  notification.onclick = () => {
    window.focus();
    notification.close();
  };
}

function presenceLabel(member) {
  const seen = Date.parse(member.lastSeen || "");
  const isSelf = Boolean(myName && member.name === myName);
  if (isSelf && !document.hidden) return { online: true, text: "online · kamu" };
  if (!Number.isFinite(seen)) return { online: false, text: isSelf ? "kamu" : "terakhir terlihat tidak diketahui" };
  const age = Date.now() - seen;
  if (age >= 0 && age <= ONLINE_WINDOW_MS) {
    return { online: true, text: isSelf ? "online · kamu" : "online" };
  }
  const minutes = Math.max(1, Math.floor(age / 60000));
  let when;
  if (minutes < 60) when = `${minutes} mnt lalu`;
  else if (minutes < 1440) when = `${Math.floor(minutes / 60)} jam lalu`;
  else when = new Date(seen).toLocaleDateString("id-ID", { day: "numeric", month: "short" });
  return { online: false, text: `terakhir terlihat ${when}` };
}

function appendMentionText(container, text) {
  const names = [...currentMembers.map((member) => member.name), "Semua"]
    .filter(Boolean)
    .sort((a, b) => b.length - a.length);
  let rest = String(text || "");
  while (rest) {
    let best = null;
    for (const name of names) {
      const token = `@${name}`;
      const index = rest.toLocaleLowerCase("id-ID").indexOf(token.toLocaleLowerCase("id-ID"));
      if (index >= 0 && (!best || index < best.index || (index === best.index && token.length > best.token.length))) {
        best = { index, token };
      }
    }
    if (!best) {
      container.append(document.createTextNode(rest));
      break;
    }
    if (best.index > 0) container.append(document.createTextNode(rest.slice(0, best.index)));
    const mention = document.createElement("span");
    mention.className = "mention";
    mention.textContent = rest.slice(best.index, best.index + best.token.length);
    container.append(mention);
    rest = rest.slice(best.index + best.token.length);
  }
}

function iconSvg(path) {
  return `<svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">${path}</svg>`;
}

function messageActions(message, own) {
  const actions = document.createElement("div");
  actions.className = "turn-actions";
  const left = document.createElement("div");
  left.className = "turn-actions-left";
  const right = document.createElement("div");
  right.className = "turn-actions-right";
  const reply = document.createElement("button");
  reply.type = "button";
  reply.className = `reply-btn${replyToMessage && messageKey(replyToMessage) === messageKey(message) ? " active" : ""}`;
  reply.innerHTML = `${iconSvg('<polyline points="9 17 4 12 9 7"/><path d="M20 18v-2a4 4 0 0 0-4-4H4"/>')}<span>Balas</span>`;
  reply.addEventListener("click", () => setReplyTo(message));
  // v1.4: tombol Reaksi + popover emoji (CSS .react-btn/.emoji-pop sudah ada).
  const reactWrap = document.createElement("div");
  reactWrap.className = "react-wrap";
  const react = document.createElement("button");
  react.type = "button";
  react.className = "react-btn";
  react.innerHTML = `${iconSvg('<path d="M7 10v12"/><path d="M15 5.88 14 10h5.83a2 2 0 0 1 1.92 2.56l-2.33 8A2 2 0 0 1 17.5 22H4a2 2 0 0 1-2-2v-8a2 2 0 0 1 2-2h2.76a2 2 0 0 0 1.79-1.11L12 2a3.13 3.13 0 0 1 3 3.88Z"/>')}<span>Reaksi</span>`;
  react.addEventListener("click", (event) => {
    event.stopPropagation();
    const existing = reactWrap.querySelector(".emoji-pop");
    if (existing) { existing.remove(); return; }
    const pop = document.createElement("div");
    pop.className = "emoji-pop";
    for (const emoji of REACTION_EMOJIS) {
      const btn = document.createElement("button");
      btn.type = "button";
      btn.className = "emoji-pop-btn";
      btn.textContent = emoji;
      btn.addEventListener("click", async () => {
        pop.remove();
        await toggleReaction(message, emoji);
      });
      pop.append(btn);
    }
    reactWrap.append(pop);
  });
  reactWrap.append(react);
  left.append(reactWrap);
  const copy = document.createElement("button");
  copy.type = "button";
  copy.className = "reply-btn";
  copy.innerHTML = `${iconSvg('<rect width="14" height="14" x="8" y="8" rx="2"/><path d="M4 16c-1.1 0-2-.9-2-2V4c0-1.1.9-2 2-2h10c1.1 0 2 .9 2 2"/>')}<span>Salin</span>`;
  copy.addEventListener("click", () => copyMessage(message));
  right.append(reply, copy);
  if (own) {
    const retract = document.createElement("button");
    retract.type = "button";
    retract.className = "reply-btn";
    retract.innerHTML = `${iconSvg('<polyline points="3 6 5 6 21 6"/><path d="M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6m3 0V4a2 2 0 0 1 2-2h4a2 2 0 0 1 2 2v2"/>')}<span>Tarik</span>`;
    retract.addEventListener("click", () => retractMessage(message));
    right.append(retract);
  }
  actions.append(left, right);
  return actions;
}

// Pilihan penerima DM: Semua + anggota lain (bukan diri sendiri).
// Pilihan yang tersimpan dipertahankan selama anggotanya masih ada.
function syncRecipientOptions() {
  if (!recipientSelect || !myName) return;
  const previous = recipientSelect.value || "semua";
  const others = currentMembers
    .map((member) => member.name)
    .filter((name) => name && name !== myName);
  recipientSelect.replaceChildren();
  const allOption = document.createElement("option");
  allOption.value = "semua";
  allOption.textContent = "Semua";
  recipientSelect.append(allOption);
  for (const name of others) {
    const option = document.createElement("option");
    option.value = name;
    option.textContent = name;
    recipientSelect.append(option);
  }
  recipientSelect.value = others.includes(previous) ? previous : "semua";
  updateMessagePlaceholder();
}

function updateMessagePlaceholder() {
  const target = recipientSelect ? recipientSelect.value : "semua";
  messageInput.placeholder = target && target !== "semua"
    ? `Tulis pesan ke ${target}...`
    : `Tulis pesan ke ${roomDisplayName(currentRoom)}...`;
}

function render() {
  const members = currentMembers;
  const messages = currentMessages;
  const display = roomDisplayName(currentRoom);
  renderRoomList();
  messageInput.placeholder = `Tulis pesan ke ${display}...`;
  messagesList.setAttribute("aria-label", `Pesan ${display}`);

  membersTitle.textContent = `Anggota (${members.length})`;
  syncRecipientOptions();
  membersList.replaceChildren();
  for (const member of members) {
    const presence = presenceLabel(member);
    const item = document.createElement("li");
    item.className = "member-item";
    const avatarWrap = document.createElement("span");
    avatarWrap.className = "member-avatar-wrap";
    avatarWrap.append(avatar(member.name, 28));
    const dot = document.createElement("span");
    dot.className = `presence-dot${presence.online ? " online" : ""}`;
    dot.setAttribute("aria-hidden", "true");
    avatarWrap.append(dot);
    const info = document.createElement("div");
    info.className = "member-info";
    const nameLine = document.createElement("div");
    nameLine.className = "member-name-line";
    nameLine.textContent = member.name;
    const stateLine = document.createElement("div");
    stateLine.className = "member-state-line";
    stateLine.textContent = presence.text;
    info.append(nameLine, stateLine);
    item.append(avatarWrap, info);
    membersList.append(item);
  }
  if (members.length === 0) {
    const item = document.createElement("li");
    item.className = "member-empty";
    item.textContent = "Belum ada anggota.";
    membersList.append(item);
  }

  memberStack.replaceChildren();
  members.forEach((member, index) => {
    memberStack.append(avatar(member.name, 24, index >= 3 ? "stack-hide-xs" : "", true));
  });
  const count = document.createElement("span");
  count.className = "stack-count";
  count.textContent = String(members.length);
  memberStack.append(count);
  memberStack.title = `${members.length} anggota di ${roomDisplayName(currentRoom)}`;

  prepareUnreadBoundary(messages);
  notifyNewMessages(messages);

  const nearBottom =
    chatViewport.scrollHeight - chatViewport.scrollTop - chatViewport.clientHeight < 140;
  const previousScrollTop = chatViewport.scrollTop;
  messagesList.replaceChildren();
  const byId = new Map(messages.map((message) => [Number(message.id), message]));
  let unreadDividerShown = false;

  for (const message of messages) {
    if (!unreadDividerShown && unreadAfterId !== null && Number(message.id) > unreadAfterId) {
      const divider = document.createElement("div");
      divider.className = "unread-divider";
      divider.setAttribute("role", "separator");
      divider.setAttribute("aria-label", "Pesan baru sejak terakhir dibuka");
      const label = document.createElement("span");
      label.textContent = "Pesan baru";
      divider.append(label);
      messagesList.append(divider);
      unreadDividerShown = true;
    }

    const own = Boolean(myName && message.from === myName);
    const article = document.createElement("article");
    article.className = `ai-turn${own ? " is-owner" : ""}`;
    article.dataset.messageKey = messageKey(message);
    article.dataset.messageId = String(message.id || "");

    const bubble = document.createElement("div");
    bubble.className = own ? "owner-bubble" : "muse-bubble";
    const meta = document.createElement("div");
    meta.className = "turn-meta";
    const sender = document.createElement("span");
    sender.className = "turn-author";
    sender.textContent = message.from || "Tanpa nama";
    meta.append(sender);
    if (message.to && message.to !== "semua") {
      const recipient = document.createElement("span");
      recipient.className = "turn-recipient";
      recipient.textContent = `→ ${message.to}`;
      meta.append(recipient);
    }
    if (message.ts) {
      const time = document.createElement("span");
      time.className = "turn-time";
      time.textContent = formatTime(message.ts);
      meta.append(time);
    }
    bubble.append(meta);

    const quoted = message.replyTo ? byId.get(Number(message.replyTo)) : null;
    if (quoted) {
      const quote = document.createElement("div");
      quote.className = "quote-box";
      const author = document.createElement("strong");
      author.textContent = `${quoted.from || "Tanpa nama"}:`;
      const quotedText = quoted.deleted
        ? "Pesan ini telah ditarik"
        : String(quoted.text || "").slice(0, 95) + (String(quoted.text || "").length > 95 ? "..." : "");
      quote.append(author, document.createTextNode(` ${quotedText}`));
      bubble.append(quote);
    }

    const text = document.createElement("p");
    text.className = message.deleted ? "msg-deleted" : "msg-text";
    if (message.deleted) text.textContent = "Pesan ini telah ditarik";
    else appendMentionText(text, message.text || "");
    bubble.append(text);
    if (!message.deleted) {
      const chips = reactionChips(message);
      if (chips) bubble.append(chips);
      bubble.append(messageActions(message, own));
    }

    if (own) {
      article.append(bubble);
    } else {
      const turn = document.createElement("div");
      turn.className = "muse-turn";
      turn.append(avatar(message.from, 28), bubble);
      article.append(turn);
    }
    messagesList.append(article);
  }

  if (messages.length === 0) {
    const empty = document.createElement("div");
    empty.className = "empty-state";
    const text = document.createElement("p");
    text.textContent = `Belum ada percakapan di ruang ${roomDisplayName(currentRoom)}.`;
    empty.append(text);
    messagesList.append(empty);
  }
  if (nearBottom) chatViewport.scrollTop = chatViewport.scrollHeight;
  else chatViewport.scrollTop = previousScrollTop;
  rememberRead(messages);
  renderSearchResults();
}

function setReplyTo(message) {
  replyToMessage = message;
  const text = String(message.text || "").replace(/\s+/g, " ").slice(0, 120);
  quoteBarText.textContent = `Membalas ${message.from || "anggota"}: ${text}`;
  quoteBar.hidden = false;
  messageInput.focus();
  render();
}

function clearReply() {
  replyToMessage = null;
  quoteBar.hidden = true;
  quoteBarText.textContent = "";
}

async function copyMessage(message) {
  try {
    await navigator.clipboard.writeText(String(message.text || ""));
    setStatus("Pesan disalin.");
  } catch (_) {
    const area = document.createElement("textarea");
    area.value = String(message.text || "");
    area.style.position = "fixed";
    area.style.opacity = "0";
    document.body.append(area);
    area.select();
    const copied = document.execCommand("copy");
    area.remove();
    if (copied) setStatus("Pesan disalin.");
    else setError("Browser menolak menyalin pesan.");
  }
}

async function retractMessage(message) {
  if (!myName || busy) return;
  if (!window.confirm("Tarik pesan ini? Pesan akan tampil sebagai telah ditarik.")) return;
  busy = true;
  setError("");
  try {
    await retractMessageRow(Number(message.id));
    await refresh(false);
    setStatus("Pesan ditarik.");
  } catch (error) {
    setError(error.message);
  } finally {
    busy = false;
  }
}

// v1.4: toggle reaksi (pola sama seperti retractMessage: RPC lalu refresh;
// realtime UPDATE juga memicu refresh bila tersedia).
async function toggleReaction(message, emoji) {
  if (!myName || busy) return;
  busy = true;
  setError("");
  try {
    await toggleReactionRow(Number(message.id), emoji);
    await refresh(false);
  } catch (error) {
    setError(error.message);
  } finally {
    busy = false;
  }
}

// v1.4: chip reaksi di bawah teks pesan ("👍 2", title = nama pemberi).
// Klik chip = toggle emoji itu. Pesan yang ditarik tidak menampilkan reaksi.
function reactionChips(message) {
  const reactions = message.reactions || {};
  const entries = Object.entries(reactions)
    .filter(([, names]) => Array.isArray(names) && names.length > 0);
  if (entries.length === 0) return null;
  const row = document.createElement("div");
  row.className = "reaction-row";
  for (const [emoji, names] of entries) {
    const chip = document.createElement("button");
    chip.type = "button";
    chip.className = `reaction-chip${names.includes(myName) ? " mine" : ""}`;
    chip.textContent = `${emoji} ${names.length}`;
    chip.title = names.join(", ");
    chip.addEventListener("click", () => toggleReaction(message, emoji));
    row.append(chip);
  }
  return row;
}

function extractMentions(text) {
  const lower = ` ${String(text || "").toLocaleLowerCase("id-ID")} `;
  return [...currentMembers.map((member) => member.name), "Semua"]
    .filter((name, index, names) => name && names.indexOf(name) === index)
    .filter((name) => lower.includes(`@${name.toLocaleLowerCase("id-ID")}`));
}

function updateMentionPopover() {
  const value = messageInput.value;
  const match = value.match(/(^|\s)@([\p{L}0-9_ ]{0,30})$/u);
  if (!match || !myName) {
    mentionPopover.hidden = true;
    mentionPopover.replaceChildren();
    return;
  }
  const query = match[2].trim().toLocaleLowerCase("id-ID");
  const candidates = [...currentMembers.map((member) => member.name), "Semua"]
    .filter((name, index, names) => name && name !== myName && names.indexOf(name) === index)
    .filter((name) => !query || name.toLocaleLowerCase("id-ID").startsWith(query))
    .slice(0, 6);
  mentionPopover.replaceChildren();
  if (!candidates.length) {
    mentionPopover.hidden = true;
    return;
  }
  for (const name of candidates) {
    const button = document.createElement("button");
    button.type = "button";
    button.className = "mention-option";
    button.setAttribute("role", "option");
    button.append(avatar(name, 24, "", true));
    const label = document.createElement("span");
    label.textContent = `@${name}`;
    button.append(label);
    button.addEventListener("mousedown", (event) => event.preventDefault());
    button.addEventListener("click", () => {
      const prefixLength = value.length - match[2].length;
      messageInput.value = `${value.slice(0, prefixLength)}${name} `;
      mentionPopover.hidden = true;
      messageInput.focus();
    });
    mentionPopover.append(button);
  }
  mentionPopover.hidden = false;
}

function renderSearchResults() {
  if (searchPanel.hidden) return;
  const query = searchInput.value.trim().toLocaleLowerCase("id-ID");
  searchResults.replaceChildren();
  if (!query) {
    searchResults.hidden = true;
    return;
  }
  const matches = currentMessages
    .filter((message) => !message.deleted && (
      String(message.text || "").toLocaleLowerCase("id-ID").includes(query) ||
      String(message.from || "").toLocaleLowerCase("id-ID").includes(query)
    ))
    .slice(-30)
    .reverse();
  if (!matches.length) {
    const empty = document.createElement("div");
    empty.className = "search-result-empty";
    empty.textContent = "Tidak ada pesan yang cocok.";
    searchResults.append(empty);
  } else {
    for (const message of matches) {
      const button = document.createElement("button");
      button.type = "button";
      button.className = "search-result-item";
      const meta = document.createElement("span");
      meta.className = "search-result-meta";
      meta.textContent = `${message.from || "Tanpa nama"} · ${formatTime(message.ts)}`;
      const text = document.createElement("span");
      text.className = "search-result-text";
      text.textContent = String(message.text || "").slice(0, 180);
      button.append(meta, text);
      button.addEventListener("click", () => jumpToMessage(message));
      searchResults.append(button);
    }
  }
  searchResults.hidden = false;
}

function jumpToMessage(message) {
  const target = messagesList.querySelector(`[data-message-key="${CSS.escape(messageKey(message))}"]`);
  if (!target) return;
  target.scrollIntoView({ behavior: "smooth", block: "center" });
  target.classList.add("msg-flash");
  setTimeout(() => target.classList.remove("msg-flash"), 1800);
}

function updateNotificationButton() {
  const supported = "Notification" in window;
  const active = Boolean(supported && notificationsEnabled && Notification.permission === "granted");
  notificationButton.setAttribute("aria-pressed", String(active));
  notificationLabel.textContent = !supported
    ? "Notifikasi Tidak Didukung"
    : active
      ? "Matikan Notifikasi"
      : "Aktifkan Notifikasi";
}

async function toggleNotifications() {
  if (!("Notification" in window)) {
    setError("Browser ini tidak mendukung notifikasi.");
    return;
  }
  if (notificationsEnabled && Notification.permission === "granted") {
    notificationsEnabled = false;
    localStorage.setItem(NOTIFICATION_KEY, "off");
    updateNotificationButton();
    setStatus("Notifikasi browser dimatikan.");
    return;
  }
  const permission = await Notification.requestPermission();
  if (permission !== "granted") {
    notificationsEnabled = false;
    localStorage.setItem(NOTIFICATION_KEY, "off");
    updateNotificationButton();
    setError("Izin notifikasi tidak diberikan browser.");
    return;
  }
  notificationsEnabled = true;
  localStorage.setItem(NOTIFICATION_KEY, "on");
  updateNotificationButton();
  setStatus("Notifikasi browser aktif saat tab terbuka.");
}

// Realtime: dengarkan perubahan tabel messages lewat websocket Supabase
// (RLS berlaku — DM orang lain dan ruangan yang bukan milikmu tidak
// sampai ke browser ini). Polling 12 detik tetap jalan sebagai cadangan.
function startRealtime() {
  stopRealtime();
  if (!client || typeof supabase === "undefined") return;
  try {
    realtimeChannel = client
      .channel(`muse-talk-v2-${currentRoom}`)
      .on("postgres_changes", { event: "*", schema: "public", table: "messages", filter: `room=eq.${currentRoom}` }, () => refresh(false))
      .subscribe((status) => {
        if (status === "SUBSCRIBED") setStatus("Realtime aktif — pesan masuk instan.");
      });
  } catch (_) {
    // Realtime gagal: polling tetap jalan sebagai cadangan.
  }
}

async function switchRoom(room) {
  if (!myRooms.includes(room) || room === currentRoom) return;
  currentRoom = room;
  knownMessageKeys = null;
  unreadAfterId = null;
  unreadBoundaryReady = false;
  clearReply();
  closeDrawer();
  await refresh(false);
  startRealtime();
}

function renderRoomList() {
  if (!roomList) return;
  roomList.replaceChildren();
  for (const room of myRooms) {
    const button = document.createElement("button");
    button.type = "button";
    button.className = `nav-row${room === currentRoom ? " active" : ""}`;
    if (room === currentRoom) button.setAttribute("aria-current", "page");
    const lead = document.createElement("span");
    lead.className = "nav-row-lead";
    const icon = document.createElement("span");
    icon.setAttribute("aria-hidden", "true");
    icon.textContent = room === DEFAULT_ROOM ? "💬" : "🔒";
    const name = document.createElement("span");
    name.textContent = roomDisplayName(room);
    lead.append(icon, name);
    button.append(lead);
    const sub = roomSubtitle(room);
    if (sub) {
      const subEl = document.createElement("span");
      subEl.className = "nav-row-sub";
      subEl.textContent = sub;
      button.append(subEl);
    }
    button.addEventListener("click", () => switchRoom(room));
    roomList.append(button);
  }
}

function stopRealtime() {
  if (realtimeChannel) {
    try { client.removeChannel(realtimeChannel); } catch (_) {}
    realtimeChannel = null;
  }
}

async function refresh(showStatus) {
  if (!client || !myName || busy) return;
  busy = true;
  try {
    setError("");
    await loadRooms();
    const [members, messages] = await Promise.all([loadMembers(), loadMessages()]);
    currentMembers = members;
    currentMessages = messages;
    render();
    if (showStatus) setStatus("Pesan sudah dimuat ulang.");
  } catch (error) {
    setError(error.message);
  } finally {
    busy = false;
  }
}

function showChat() {
  setupSection.hidden = true;
  chatSection.hidden = false;
  identity.textContent = `Masuk sebagai ${myName} (${myRole || "Muse"})`;
  if (refreshTimer) clearInterval(refreshTimer);
  refreshTimer = setInterval(() => refresh(false), 12000);
  startRealtime();
}

function showSetup() {
  chatSection.hidden = true;
  setupSection.hidden = false;
  if (refreshTimer) clearInterval(refreshTimer);
  stopRealtime();
  if (savedConfig) {
    urlInput.value = savedConfig.url;
    keyInput.value = savedConfig.key;
  }
  if (emailInput && savedConfig && savedConfig.email) emailInput.value = savedConfig.email;
}

async function signOutAndShowSetup() {
  closeDrawer();
  topbarMenu.hidden = true;
  topbarMore.setAttribute("aria-expanded", "false");
  setError("");
  setStatus("");
  if (client) {
    try { await client.auth.signOut(); } catch (_) {}
  }
  client = null;
  myName = null;
  myId = null;
  myRole = null;
  currentMembers = [];
  currentMessages = [];
  knownMessageKeys = null;
  unreadAfterId = null;
  unreadBoundaryReady = false;
  clearReply();
  showSetup();
}

setupForm.addEventListener("submit", async (event) => {
  event.preventDefault();
  if (busy) return;
  busy = true;
  setError("");
  setStatus("Masuk ke ruangan...", 0);

  try {
    if (typeof supabase === "undefined") {
      throw new Error("Pustaka Supabase tidak termuat. Periksa koneksi internet lalu muat ulang halaman.");
    }
    const url = normalizeUrl(urlInput.value);
    const key = keyInput.value.trim();
    const email = emailInput.value.trim();
    const password = passwordInput.value;
    if (!email || !password || !key) throw new Error("Alamat, kunci anon, email, dan sandi wajib diisi.");
    client = supabase.createClient(url, key);
    const { error } = await client.auth.signInWithPassword({ email, password });
    if (error) throw new Error(describeError(error));
    savedConfig = { url, key, email };
    localStorage.setItem(STORAGE_KEY, JSON.stringify(savedConfig));
    knownMessageKeys = null;
    unreadAfterId = null;
    unreadBoundaryReady = false;
    clearReply();
    await resolveMyMember();
    await refresh(false);
    showChat();
    setStatus(`Terhubung ke ${roomDisplayName(currentRoom)} sebagai ${myName}.`);
  } catch (error) {
    setStatus("");
    setError(error.message);
    client = null;
  } finally {
    busy = false;
  }
});

sendForm.addEventListener("submit", async (event) => {
  event.preventDefault();
  if (!client || !myName || busy) return;
  const text = messageInput.value.trim();
  if (!text) return;

  busy = true;
  setError("");
  setStatus("Mengirim pesan...", 0);
  const random = Math.floor(Math.random() * 0xffffff).toString(16).padStart(6, "0");
  const cid = `${myName}-${Date.now()}-${random}`;
  const to = recipientSelect ? (recipientSelect.value || "semua") : "semua";
  const replyTo = replyToMessage && Number(replyToMessage.id) ? Number(replyToMessage.id) : null;

  try {
    let sentId = null;
    let lastError = null;
    for (let attempt = 1; attempt <= 3; attempt += 1) {
      try {
        sentId = await sendMessageRow({ to, text, cid, replyTo });
        lastError = null;
        break;
      } catch (error) {
        lastError = error;
        if (attempt < 3) await new Promise((resolve) => setTimeout(resolve, 500 * attempt));
      }
    }
    if (lastError) throw lastError;
    await refresh(false);
    messageInput.value = "";
    mentionPopover.hidden = true;
    clearReply();
    chatViewport.scrollTop = chatViewport.scrollHeight;
    setStatus(sentId ? "Pesan terkirim." : "Pesan terkirim.");
  } catch (error) {
    setStatus("");
    setError(error.message);
  } finally {
    busy = false;
  }
});

function closeDrawer() {
  sidebar.classList.remove("open");
  backdrop.classList.remove("open");
  document.getElementById("mobile-menu").setAttribute("aria-expanded", "false");
}

function openSettings() {
  signOutAndShowSetup();
}

if (recipientSelect) recipientSelect.addEventListener("change", updateMessagePlaceholder);

document.getElementById("refresh").addEventListener("click", () => refresh(true));
document.getElementById("settings").addEventListener("click", openSettings);
document.getElementById("setup-theme").addEventListener("click", toggleTheme);
document.getElementById("chat-theme").addEventListener("click", toggleTheme);
document.getElementById("toggle-key").innerHTML = eyeIcon;
document.getElementById("toggle-key").addEventListener("click", (event) => {
  const show = keyInput.type === "password";
  keyInput.type = show ? "text" : "password";
  event.currentTarget.innerHTML = show ? eyeOffIcon : eyeIcon;
  event.currentTarget.setAttribute("aria-label", show ? "Sembunyikan kunci anon" : "Lihat kunci anon");
  event.currentTarget.setAttribute("aria-pressed", String(show));
});
const togglePassword = document.getElementById("toggle-password");
if (togglePassword) {
  togglePassword.innerHTML = eyeIcon;
  togglePassword.addEventListener("click", (event) => {
    const show = passwordInput.type === "password";
    passwordInput.type = show ? "text" : "password";
    event.currentTarget.innerHTML = show ? eyeOffIcon : eyeIcon;
    event.currentTarget.setAttribute("aria-label", show ? "Sembunyikan sandi" : "Lihat sandi");
    event.currentTarget.setAttribute("aria-pressed", String(show));
  });
}
document.getElementById("mobile-menu").addEventListener("click", (event) => {
  sidebar.classList.add("open");
  backdrop.classList.add("open");
  event.currentTarget.setAttribute("aria-expanded", "true");
});
document.getElementById("mobile-close").addEventListener("click", closeDrawer);
backdrop.addEventListener("click", closeDrawer);
topbarMore.addEventListener("click", () => {
  topbarMenu.hidden = !topbarMenu.hidden;
  topbarMore.setAttribute("aria-expanded", String(!topbarMenu.hidden));
});
document.getElementById("menu-refresh").addEventListener("click", () => {
  topbarMenu.hidden = true;
  topbarMore.setAttribute("aria-expanded", "false");
  refresh(true);
});
document.getElementById("menu-settings").addEventListener("click", openSettings);
document.addEventListener("pointerdown", (event) => {
  if (!topbarMenu.hidden && !event.target.closest(".topbar-more-wrap")) {
    topbarMenu.hidden = true;
    topbarMore.setAttribute("aria-expanded", "false");
  }
});
document.addEventListener("keydown", (event) => {
  if (event.key === "Escape") {
    closeDrawer();
    topbarMenu.hidden = true;
    topbarMore.setAttribute("aria-expanded", "false");
    searchPanel.hidden = true;
    searchToggle.setAttribute("aria-expanded", "false");
    mentionPopover.hidden = true;
  }
});

searchToggle.addEventListener("click", () => {
  searchPanel.hidden = !searchPanel.hidden;
  searchToggle.setAttribute("aria-expanded", String(!searchPanel.hidden));
  if (!searchPanel.hidden) {
    renderSearchResults();
    searchInput.focus();
  }
});
searchInput.addEventListener("input", renderSearchResults);
document.getElementById("search-clear").addEventListener("click", () => {
  searchInput.value = "";
  searchPanel.hidden = true;
  searchResults.hidden = true;
  searchToggle.setAttribute("aria-expanded", "false");
  searchToggle.focus();
});
document.getElementById("quote-cancel").addEventListener("click", () => {
  clearReply();
  render();
  messageInput.focus();
});
messageInput.addEventListener("input", updateMentionPopover);
messageInput.addEventListener("blur", () => {
  setTimeout(() => { mentionPopover.hidden = true; }, 120);
});
notificationButton.addEventListener("click", async () => {
  topbarMenu.hidden = true;
  topbarMore.setAttribute("aria-expanded", "false");
  await toggleNotifications();
});
document.addEventListener("visibilitychange", () => {
  if (!document.hidden && client && myName && currentMessages.length) {
    render();
  }
});

updateNotificationButton();
applyTheme(localStorage.getItem(THEME_KEY) || "dark");

// Pulihkan sesi: kalau ada konfigurasi tersimpan dan sesi Auth masih
// hidup, langsung masuk ruangan; kalau tidak, tampilkan form masuk.
(async function init() {
  if (!savedConfig) {
    showSetup();
    return;
  }
  try {
    if (typeof supabase === "undefined") {
      showSetup();
      return;
    }
    client = supabase.createClient(savedConfig.url, savedConfig.key);
    const { data: { session } } = await client.auth.getSession();
    if (!session) {
      showSetup();
      return;
    }
    await resolveMyMember();
    await refresh(false);
    showChat();
  } catch (error) {
    setError(error.message);
    showSetup();
  }
})();
