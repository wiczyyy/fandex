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

async function ensureButton(env) {
  const ch = env.SIGNUP_BUTTON_CHANNEL;
  const recent = await discord(env, `/channels/${ch}/messages?limit=100`);
  const pins = await discord(env, `/channels/${ch}/pins`).catch(() => []);
  const mine = [...recent, ...pins].some((m) =>
    m.author?.id === env.DISCORD_APP_ID &&
    JSON.stringify(m.components || []).includes('"signup"'));
  if (mine) return "already there";
  await discord(env, `/channels/${ch}/messages`, "POST", {
    content: "🧪 **Sign up to test FanDex**\nTap the button, tell me your phone and which games you'd like to try. It takes 30 seconds, and only Wiczy sees your answers.",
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

async function announce(env) {
  const latest = await gh(env, "releases/latest");
  const tag = latest.tag_name; // e.g. app-0.1.188
  const version = tag.replace(/^app-/, "");
  const recent = await discord(env, `/channels/${env.ANNOUNCE_CHANNEL}/messages?limit=50`);
  const last = recent.find((m) => m.author?.id === env.DISCORD_APP_ID && /FanDex app \d/.test(m.content));
  const lastVersion = last && (last.content.match(/FanDex app (\d+\.\d+\.\d+)/) || [])[1];
  if (lastVersion === version) return "no new version";

  let changes = [];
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
    if (request.method === "GET" && url.pathname === "/stats") return json(await counts(env));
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
      return json({
        type: 4,
        data: {
          flags: 64,
          content: "Thanks, you're signed up! 🎉 I'll pick testers by Friday. If you're picked you'll get the Tester role and a private testers channel. In the meantime you can look around https://playfandex.com and report any bugs you find.",
        },
      });
    }
    return json({ type: 4, data: { flags: 64, content: "Sorry, I didn't understand that." } });
  },

  async scheduled(event, env, ctx) {
    ctx.waitUntil((async () => {
      try { console.log("button:", await ensureButton(env)); } catch (e) { console.log(e); }
      try { console.log("announce:", await announce(env)); } catch (e) { console.log(e); }
    })());
  },
};
