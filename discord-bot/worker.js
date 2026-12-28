// FanDex Discord bot (Cloudflare Worker).
//
// What it does:
//   1. Tester sign-ups: a "Sign up to test" button in #become-a-tester opens a
//      short form. Answers are posted in a private sign-ups channel.
//   2. App updates: once a day, if a new FanDex app version came out, it posts
//      the version, the download link and what changed in #announcements.
//
// Settings (Cloudflare dashboard -> this Worker -> Settings -> Variables):
//   DISCORD_BOT_TOKEN   (secret)  the bot's token from the Discord developer page
//   DISCORD_PUBLIC_KEY  (text)    "Public Key" from the Discord developer page
//   DISCORD_APP_ID      (text)    "Application ID" from the Discord developer page
//   SIGNUP_BUTTON_CHANNEL (text)  channel id of #become-a-tester
//   SIGNUP_LIST_CHANNEL   (text)  channel id of the private sign-ups channel
//   ANNOUNCE_CHANNEL      (text)  channel id of #announcements
//   REPO                  (text)  wiczyyy/fandex (optional, this is the default)
//
// Trigger (Settings -> Triggers -> Cron): once a day, e.g. 17 0 * * *
// Opening https://<worker address>/setup posts the sign-up button now
// (it never posts it twice). /stats gives the member and sign-up counts.

const API = "https://discord.com/api/v10";
const APK = "https://github.com/wiczyyy/fandex/releases/latest/download/FanDex.apk";

function json(data, status = 200) {
  return new Response(JSON.stringify(data), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

function hex(s) {
  const out = new Uint8Array(s.length / 2);
  for (let i = 0; i < out.length; i++) out[i] = parseInt(s.substr(i * 2, 2), 16);
  return out;
}

async function verified(request, env, body) {
  const sig = request.headers.get("X-Signature-Ed25519");
  const time = request.headers.get("X-Signature-Timestamp");
  if (!sig || !time || !env.DISCORD_PUBLIC_KEY) return false;
  const data = new TextEncoder().encode(time + body);
  for (const algo of [{ name: "Ed25519" }, { name: "NODE-ED25519", namedCurve: "NODE-ED25519" }]) {
    try {
      const key = await crypto.subtle.importKey("raw", hex(env.DISCORD_PUBLIC_KEY), algo, false, ["verify"]);
      return await crypto.subtle.verify(algo.name === "Ed25519" ? "Ed25519" : algo, key, hex(sig), data);
    } catch (e) {
      // try the older name
    }
  }
  return false;
}

async function discord(env, path, method = "GET", body) {
  const r = await fetch(API + path, {
    method,
    headers: {
      Authorization: `Bot ${env.DISCORD_BOT_TOKEN}`,
      "Content-Type": "application/json",
      "User-Agent": "FanDexBot (https://playfandex.com, 1)",
    },
    body: body ? JSON.stringify(body) : undefined,
  });
  if (!r.ok) throw new Error(`Discord ${method} ${path}: ${r.status} ${await r.text()}`);
  return r.status === 204 ? null : r.json();
}

function clean(v, max) {
  return String(v ?? "").replace(/[\u0000-\u001F]/g, " ").trim().slice(0, max) || "-";
}

// ---------- tester sign-ups ----------

const signupForm = {
  type: 9,
  data: {
    custom_id: "signup_form",
    title: "Sign up to test FanDex",
    components: [
      { type: 1, components: [{ type: 4, custom_id: "device", style: 1, label: "Phone or device model", placeholder: "e.g. Samsung Galaxy A15, AYN Thor, or PC", required: true, max_length: 100 }] },
      { type: 1, components: [{ type: 4, custom_id: "android", style: 1, label: "Android version", placeholder: "e.g. Android 14 (leave empty for PC)", required: false, max_length: 40 }] },
      { type: 1, components: [{ type: 4, custom_id: "games", style: 2, label: "Fan games you'd like to try", placeholder: "e.g. Reborn, Unbound, anything", required: false, max_length: 400 }] },
    ],
  },
};

function answers(interaction) {
  const out = {};
  for (const row of interaction.data.components || [])
    for (const c of row.components || []) out[c.custom_id] = c.value;
  return out;
}

async function saveSignup(env, interaction) {
  const user = interaction.member?.user || interaction.user || {};
  const a = answers(interaction);
  await discord(env, `/channels/${env.SIGNUP_LIST_CHANNEL}/messages`, "POST", {
    content: `New sign-up from <@${user.id}>`,
    allowed_mentions: { parse: [] },
    embeds: [{
      color: 0xe0324d,
      author: { name: clean(user.global_name || user.username, 80) },
      fields: [
        { name: "Device", value: clean(a.device, 100), inline: true },
        { name: "Android", value: clean(a.android, 40), inline: true },
        { name: "Wants to try", value: clean(a.games, 400) },
      ],
      footer: { text: `User id ${user.id}` },
      timestamp: new Date().toISOString(),
    }],
  });
}

const BUTTON_TEXT = `🧪 **Help test FanDex**\n1. Download the app: ${APK}\n2. Play any fan game for a bit\n3. If something's off, tap **Send report** in the game menu\n\nTap the button below and you get the **Tester** role and the testers chat right away. Any phone, tablet, handheld or PC helps!`;

// Gives the Tester role (found by its name). Returns true if it worked.
async function giveTesterRole(env, guildId, userId) {
  if (!guildId || !userId) return false;
  const roles = await discord(env, `/guilds/${guildId}/roles`);
  const role = roles.find((r) => String(r.name).toLowerCase() === "tester");
  if (!role) return false;
  await discord(env, `/guilds/${guildId}/members/${userId}/roles/${role.id}`, "PUT");
  return true;
}

// A welcome message in the private testers channel that tags the new tester and
// says exactly what is needed from them. Never stops the sign-up if it fails.
function welcomeText(userId) {
  return `Welcome, <@${userId}>! 🎉 You're a FanDex tester now. Here's what I need from you:\n\n` +
    `**1. Get the app.** ${APK}\nWhen a new version comes out, install it over the old one. Your games and saves stay.\n\n` +
    `**2. Play fan games and tell me which ones work.** Try as many as you can. For each one I want to know: does it start, and how does it run (smooth, laggy, or crashing)? You can download games inside the app (MediaFire links, zip and RAR files all work).\n\n` +
    `**3. Send a report when something's off.** Game menu, then **Send report**. It's one tap and no typing needed. If you can, add a line here about what you were doing.\n\n` +
    `**4. Try the extras.** The companion screen (Battle tab, live map, wild Pokémon, your party), Tools: Save now, Autosave and Game keys, and Widescreen (beta; tell me the game if it looks stretched or cut off).\n\n` +
    `**5. Update often.** I push new versions quickly, sometimes several a day, and each one fixes things testers report.\n\n` +
    `Questions? Ask right here. Thank you for helping! 💜`;
}

async function postWelcome(env, guildId, userId) {
  if (!guildId || !userId) return;
  const chans = await discord(env, `/guilds/${guildId}/channels`);
  const ch = chans.find((c) => c.type === 0 && String(c.name).toLowerCase() === "testers");
  if (!ch) return;
  await discord(env, `/channels/${ch.id}/messages`, "POST", {
    content: welcomeText(userId),
    allowed_mentions: { users: [userId] },
  });
}

async function ensureButton(env) {
  const ch = env.SIGNUP_BUTTON_CHANNEL;
  const recent = await discord(env, `/channels/${ch}/messages?limit=100`);
  const pins = await discord(env, `/channels/${ch}/pins`).catch(() => []);
  const mine = [...recent, ...pins].find((m) =>
    m.author?.id === env.DISCORD_APP_ID &&
    JSON.stringify(m.components || []).includes('"signup"'));
  if (mine) {
    if (mine.content === BUTTON_TEXT) return "already there";
    await discord(env, `/channels/${ch}/messages/${mine.id}`, "PATCH", { content: BUTTON_TEXT });
    return "updated";
  }
  await discord(env, `/channels/${ch}/messages`, "POST", {
    content: BUTTON_TEXT,
    components: [{ type: 1, components: [{ type: 2, style: 1, custom_id: "signup", label: "Sign up to test", emoji: { name: "🧪" } }] }],
  });
  return "posted";
}

// ---------- app updates ----------

async function gh(env, path) {
  const repo = env.REPO || "wiczyyy/fandex";
  const r = await fetch(`https://api.github.com/repos/${repo}/${path}`, {
    headers: { Accept: "application/vnd.github+json", "User-Agent": "FanDexBot" },
  });
  if (!r.ok) throw new Error(`GitHub ${path}: ${r.status}`);
  return r.json();
}

// The newest app version. GitHub's API turns away requests without a key when
// many come from the same place (a likely reason the daily posts stopped), so
// this reads the normal "latest release" web address instead, with the API as a fallback.
async function latestTag(env) {
  const repo = env.REPO || "wiczyyy/fandex";
  try {
    const r = await fetch(`https://github.com/${repo}/releases/latest`, { redirect: "manual", headers: { "User-Agent": "FanDexBot" } });
    const m = (r.headers.get("location") || "").match(/\/tag\/(app-[\w.\-]+)/);
    if (m) return m[1];
  } catch (e) { /* use the API below */ }
  return (await gh(env, "releases/latest")).tag_name;
}

async function announce(env, dry) {
  const tag = await latestTag(env); // e.g. app-0.1.188
  const version = tag.replace(/^app-/, "");
  const recent = await discord(env, `/channels/${env.ANNOUNCE_CHANNEL}/messages?limit=50`);
  const last = recent.find((m) => m.author?.id === env.DISCORD_APP_ID && /FanDex app \d/.test(m.content));
  const lastVersion = last && (last.content.match(/FanDex app (\d+\.\d+\.\d+)/) || [])[1];
  if (lastVersion === version) return "no new version";
  if (dry) return `would post ${version} (last posted ${lastVersion || "none"})`;

  let changes = [];
  // Plain-language notes written by hand (discord-bot/whats-new.txt). They are used when
  // the first line is "# <this version>"; otherwise the commit titles below are used.
  let notes = null;
  try {
    const repo = env.REPO || "wiczyyy/fandex";
    const rr = await fetch(`https://raw.githubusercontent.com/${repo}/main/discord-bot/whats-new.txt?t=${Date.now()}`, { headers: { "User-Agent": "FanDexBot" } });
    if (!rr.ok) throw new Error("notes " + rr.status);
    const text = await rr.text();
    const lines = text.split("\n").map((l) => l.trim());
    if (lines[0] === "# " + version) {
      // Only this version's notes: the file keeps the older ones below, each under its own "# ".
      const next = lines.findIndex((l, i) => i > 0 && /^# /.test(l));
      notes = lines.slice(1, next < 0 ? undefined : next).filter(Boolean);
    }
  } catch (e) { notes = null; }
  if (notes) {
    await discord(env, `/channels/${env.ANNOUNCE_CHANNEL}/messages`, "POST", {
      content: `📱 **FanDex app ${version} is out!**\n\n**What's new and where to find it**\n${notes.map((l) => clean(l, 300)).join("\n")}\n\nDownload: ${APK}\nAlready installed? Install the new file over the old one, your games and saves stay.`,
      allowed_mentions: { parse: [] },
      flags: 4,
    });
    return "posted " + version + " (notes)";
  }
  if (lastVersion) {
    try {
      const cmp = await gh(env, `compare/app-${lastVersion}...${tag}`);
      changes = (cmp.commits || [])
        .map((c) => c.commit.message.split("\n")[0])
        .filter((s) => !/^(merge|bump|ci|chore|wip)\b/i.test(s))
        .reverse()
        .slice(0, 8);
    } catch (e) {
      changes = [];
    }
  }
  const list = changes.length ? "\n\n**What's new**\n" + changes.map((s) => "• " + clean(s, 160)).join("\n") : "";
  await discord(env, `/channels/${env.ANNOUNCE_CHANNEL}/messages`, "POST", {
    content: `📱 **FanDex app ${version} is out!**${list}\n\nDownload: ${APK}\nAlready installed? Install the new file over the old one, your games and saves stay.`,
    allowed_mentions: { parse: [] },
    flags: 4, // no big link preview
  });
  return "posted " + version;
}

// New games: discord-bot/new-games.txt lists games added to the catalog, one per
// line: id | Name | Made by | short description. Each one not yet posted in
// #new-games (the bot writes "-# id: <id>" under its post) is posted, up to 5 a run.
async function newGames(env, dry) {
  if (!env.NEWGAMES_CHANNEL) return "no channel set";
  const repo = env.REPO || "wiczyyy/fandex";
  const rr = await fetch(`https://raw.githubusercontent.com/${repo}/main/discord-bot/new-games.txt?t=${Date.now()}`, { headers: { "User-Agent": "FanDexBot" } });
  if (!rr.ok) return "list " + rr.status;
  const rows = (await rr.text()).split("\n").map((l) => l.trim()).filter((l) => l && !l.startsWith("#"))
    .map((l) => l.split("|").map((x) => x.trim())).filter((p) => p.length >= 4);
  const recent = await discord(env, `/channels/${env.NEWGAMES_CHANNEL}/messages?limit=100`);
  const posted = new Set();
  for (const m of recent) if (m.author?.id === env.DISCORD_APP_ID) { const x = (m.content || "").match(/-# id: ([\w.\-]+)/); if (x) posted.add(x[1]); }
  const todo = rows.filter((p) => !posted.has(p[0])).slice(0, 5);
  if (dry) return `would post ${todo.map((p) => p[0]).join(", ") || "nothing"}`;
  for (const p of todo) {
    await discord(env, `/channels/${env.NEWGAMES_CHANNEL}/messages`, "POST", {
      content: `🎮 **${clean(p[1], 100)}** is now in FanDex!\nBy ${clean(p[2], 80)}. ${clean(p[3], 300)}\n\nFind it at https://playfandex.com or in the app's game list.\n-# id: ${p[0]}`,
      allowed_mentions: { parse: [] },
      flags: 4,
    });
  }
  return "posted " + (todo.map((p) => p[0]).join(", ") || "nothing");
}

// ---------- numbers for the FanDex Hub ----------

async function counts(env) {
  const out = { members: null, signups: null };
  try {
    const ch = await discord(env, `/channels/${env.SIGNUP_LIST_CHANNEL}`);
    const guild = await discord(env, `/guilds/${ch.guild_id}?with_counts=true`);
    out.members = guild.approximate_member_count ?? null;
  } catch (e) { /* leave empty */ }
  try {
    let n = 0, before = "";
    for (let page = 0; page < 10; page++) {
      const msgs = await discord(env, `/channels/${env.SIGNUP_LIST_CHANNEL}/messages?limit=100${before}`);
      n += msgs.filter((m) => m.author?.id === env.DISCORD_APP_ID && !/TEST by Claude/.test(JSON.stringify(m.embeds || []))).length;
      if (msgs.length < 100) break;
      before = `&before=${msgs[msgs.length - 1].id}`;
    }
    out.signups = n;
  } catch (e) { /* leave empty */ }
  return out;
}

// ---------- visit counting (states, cities, games played) ----------
// The website sends one tiny message per page view. Only rough place (from
// Cloudflare, never the address), page, game, where they came from and the
// kind of device is kept. Counts are read back by tools/stats/collect.mjs.

function hit(request, env) {
  if (!env.HITS) return;
  const ua = request.headers.get("User-Agent") || "";
  if (/bot|crawl|spider|preview|headless/i.test(ua)) return;
  const u = new URL(request.url);
  const cf = request.cf || {};
  const cut = (v, n) => String(v || "").slice(0, n);
  const device = /iPad|Tablet/i.test(ua) ? "tablet" : /Mobi|Android|iPhone/i.test(ua) ? "mobile" : "desktop";
  const browser = /Edg\//.test(ua) ? "Edge" : /OPR\/|Opera/.test(ua) ? "Opera" : /SamsungBrowser/.test(ua) ? "Samsung Internet" : /Firefox\//.test(ua) ? "Firefox" : /Chrome\//.test(ua) ? "Chrome" : /Safari\//.test(ua) ? "Safari" : "Other";
  const os = /Android/.test(ua) ? "Android" : /iPhone|iPad|iOS/.test(ua) ? "iPhone/iPad" : /Windows/.test(ua) ? "Windows" : /Mac OS/.test(ua) ? "Mac" : /CrOS/.test(ua) ? "ChromeOS" : /Linux/.test(ua) ? "Linux" : "Other";
  env.HITS.writeDataPoint({
    blobs: [cut(u.searchParams.get("p"), 60), cut(u.searchParams.get("g"), 60), cut(u.searchParams.get("r"), 80),
      cut(cf.country, 4), cut(cf.region, 60), cut(cf.city, 60), device, browser, os],
    doubles: [1],
    indexes: [cut(u.searchParams.get("p"), 32) || "/"],
  });
}

// ---------- entry points ----------

export default {
  async fetch(request, env, ctx) {
    const url = new URL(request.url);
    if (request.method === "GET" && url.pathname === "/setup") {
      try {
        return json({ signupButton: await ensureButton(env) });
      } catch (e) {
        return json({ error: String(e.message || e) }, 500);
      }
    }
    // Read-only check of the daily version post: says what it would do, posts nothing.
    if (request.method === "GET" && url.pathname === "/newgames-check") {
      try { return json({ result: await newGames(env, true) }); } catch (e) { return json({ error: String(e.message || e) }, 500); }
    }
    if (request.method === "GET" && url.pathname === "/announce-check") {
      try { return json({ result: await announce(env, true) }); } catch (e) { return json({ error: String(e.message || e) }, 500); }
    }
    if (request.method === "GET" && url.pathname === "/stats") return json(await counts(env));
    if (url.pathname === "/saves" || url.pathname.startsWith("/saves/")) {
      try { return await savesRoute(request, env, url); }
      catch (e) { return new Response("Saves error: " + (e && e.message), { status: 500, headers: { "Access-Control-Allow-Origin": "*" } }); }
    }
    if (url.pathname === "/hit") {
      try { hit(request, env); } catch (e) { /* never break the website */ }
      return new Response(null, { status: 204, headers: { "Access-Control-Allow-Origin": "*" } });
    }
    if (request.method !== "POST") return new Response("FanDex bot is running.");

    const body = await request.text();
    if (!(await verified(request, env, body))) return new Response("Bad signature", { status: 401 });
    const i = JSON.parse(body);

    if (i.type === 1) return json({ type: 1 }); // Discord checking the address
    if (i.type === 3 && i.data?.custom_id === "signup") return json(signupForm);
    if (i.type === 5 && i.data?.custom_id === "signup_form") {
      ctx.waitUntil(saveSignup(env, i).catch((e) => console.log("signup save failed", e)));
      const user = i.member?.user || i.user || {};
      let gotRole = false;
      try { gotRole = await giveTesterRole(env, i.guild_id, user.id); } catch (e) { console.log("tester role failed", e); }
      if (gotRole) ctx.waitUntil(postWelcome(env, i.guild_id, user.id).catch((e) => console.log("welcome post failed", e)));
      return json({
        type: 4,
        data: {
          flags: 64,
          content: (gotRole
            ? "You're in! 🎉 You now have the Tester role, so the private testers channel is open to you. "
            : "Thanks, you're signed up! 🎉 I'll add your Tester role soon. ") +
            `Next step: download the app at ${APK}, play any fan game for a bit, and tap **Send report** in the game menu if anything is off. You can also try https://playfandex.com in your browser.`,
        },
      });
    }
    return json({ type: 4, data: { flags: 64, content: "Sorry, I didn't understand that." } });
  },

  async scheduled(event, env, ctx) {
    ctx.waitUntil((async () => {
      try { console.log("button:", await ensureButton(env)); } catch (e) { console.log(e); }
      try { console.log("announce:", await announce(env)); } catch (e) { console.log(e); }
      try { console.log("newgames:", await newGames(env)); } catch (e) { console.log(e); }
    })());
  },
};


// ---- Moving saves between devices ----------------------------------------
// The app uploads a game's saves as one zip and gets a 6-digit code; the other
// device downloads it with that code. Each upload lives in its own small
// Durable Object, which deletes itself 24 hours later.
const SAVES_MAX = 24 * 1024 * 1024;      // 24 MB is far above any save folder
const SAVES_TTL = 24 * 60 * 60 * 1000;
const CHUNK = 1024 * 1024;               // stored in 1 MB pieces

async function savesRoute(request, env, url) {
  const cors = { "Access-Control-Allow-Origin": "*" };
  if (!env.SAVES) return new Response("Not set up", { status: 503, headers: cors });
  if (request.method === "POST" && url.pathname === "/saves") {
    const len = Number(request.headers.get("content-length") || 0);
    if (len > SAVES_MAX) return new Response("Too big", { status: 413, headers: cors });
    const body = await request.arrayBuffer();
    if (body.byteLength === 0 || body.byteLength > SAVES_MAX) return new Response("Empty or too big", { status: 413, headers: cors });
    const game = (request.headers.get("x-game") || "").slice(0, 80);
    for (let tries = 0; tries < 8; tries++) {
      const code = String(crypto.getRandomValues(new Uint32Array(1))[0] % 1000000).padStart(6, "0");
      const stub = env.SAVES.get(env.SAVES.idFromName(code));
      const r = await stub.fetch("https://saves/put", { method: "POST", body, headers: { "x-game": game } });
      if (r.status === 200) return new Response(JSON.stringify({ code, expires: Date.now() + SAVES_TTL }), { headers: { ...cors, "content-type": "application/json" } });
    }
    return new Response("Busy, try again", { status: 503, headers: cors });
  }
  const m = url.pathname.match(/^\/saves\/(\d{6})$/);
  if (request.method === "GET" && m) {
    const stub = env.SAVES.get(env.SAVES.idFromName(m[1]));
    const r = await stub.fetch("https://saves/get");
    return new Response(r.body, { status: r.status, headers: { ...cors, "content-type": "application/zip", "x-game": r.headers.get("x-game") || "" } });
  }
  return new Response("Not found", { status: 404, headers: cors });
}

export class SaveDrop {
  constructor(state) { this.state = state; }
  async fetch(request) {
    const url = new URL(request.url);
    const st = this.state.storage;
    if (url.pathname === "/put") {
      const used = await st.get("parts");
      if (used) return new Response("Taken", { status: 409 });
      const buf = new Uint8Array(await request.arrayBuffer());
      const parts = Math.ceil(buf.byteLength / CHUNK);
      for (let i = 0; i < parts; i++) await st.put("p" + i, buf.slice(i * CHUNK, (i + 1) * CHUNK));
      await st.put("parts", parts);
      await st.put("game", request.headers.get("x-game") || "");
      await st.setAlarm(Date.now() + SAVES_TTL);
      return new Response("ok");
    }
    if (url.pathname === "/get") {
      const parts = await st.get("parts");
      if (!parts) return new Response("No saves with that code (it may have expired)", { status: 404 });
      const pieces = [];
      let total = 0;
      for (let i = 0; i < parts; i++) { const p = await st.get("p" + i); pieces.push(p); total += p.byteLength; }
      const out = new Uint8Array(total);
      let at = 0;
      for (const p of pieces) { out.set(p, at); at += p.byteLength; }
      return new Response(out, { headers: { "x-game": (await st.get("game")) || "" } });
    }
    return new Response("?", { status: 404 });
  }
  async alarm() { await this.state.storage.deleteAll(); }
}
