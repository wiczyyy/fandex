// FanDex report relay (Cloudflare Worker).
//
// The FanDex app and web player send player reports here. This turns each one
// into a GitHub issue on wiczyyy/fandex (or a comment on the speed summaries
// issue), so the GitHub key stays here and never ships inside the app.
//
// Settings (Cloudflare dashboard -> this Worker -> Settings -> Variables):
//   GITHUB_TOKEN  (secret)  fine-grained GitHub key: wiczyyy/fandex, Issues: read and write
//   REPO          (text)    wiczyyy/fandex          (optional, this is the default)
//   SPEED_ISSUE   (text)    1                       (optional, this is the default)

const LIMIT_BYTES = 150000;
const MAX_LOG = 45000; // GitHub issues hold about 65,000 characters
const seen = new Map(); // address -> [times], best effort per server

function cors() {
  return {
    "Access-Control-Allow-Origin": "*",
    "Access-Control-Allow-Methods": "POST, GET, OPTIONS",
    "Access-Control-Allow-Headers": "Content-Type",
  };
}

function reply(status, data) {
  return new Response(JSON.stringify(data), {
    status,
    headers: { "Content-Type": "application/json", ...cors() },
  });
}

function clean(v, max) {
  return String(v ?? "")
    .replace(/[\u0000-\u0008\u000B\u000C\u000E-\u001F]/g, "")
    .slice(0, max);
}

// Mentions and links to other issues would ping people: break them.
function quiet(s) {
  return s.replace(/@/g, "@​").replace(/#(\d)/g, "#​$1");
}

function tooMany(ip, kind) {
  const now = Date.now();
  const key = ip + ":" + kind;
  const list = (seen.get(key) || []).filter((t) => now - t < 10 * 60 * 1000);
  const max = kind === "speed" ? 12 : 6;
  if (list.length >= max) return true;
  list.push(now);
  seen.set(key, list);
  if (seen.size > 5000) seen.clear();
  return false;
}

async function github(env, path, body) {
  const repo = env.REPO || "wiczyyy/fandex";
  const r = await fetch(`https://api.github.com/repos/${repo}/${path}`, {
    method: "POST",
    headers: {
      Authorization: `Bearer ${env.GITHUB_TOKEN}`,
      Accept: "application/vnd.github+json",
      "User-Agent": "fandex-report-relay",
      "X-GitHub-Api-Version": "2022-11-28",
    },
    body: JSON.stringify(body),
  });
  const data = await r.json().catch(() => ({}));
  return { ok: r.ok, status: r.status, data };
}

export default {
  async fetch(req, env) {
    if (req.method === "OPTIONS") return new Response(null, { headers: cors() });
    if (req.method === "GET") return reply(200, { ok: true, service: "FanDex reports" });
    if (req.method !== "POST") return reply(405, { ok: false });
    if (!env.GITHUB_TOKEN) return reply(503, { ok: false, error: "not set up yet" });

    const raw = await req.text();
    if (raw.length > LIMIT_BYTES) return reply(413, { ok: false, error: "too big" });
    let r;
    try {
      r = JSON.parse(raw);
    } catch {
      return reply(400, { ok: false, error: "bad report" });
    }
    if (r.app !== "FanDex") return reply(400, { ok: false });

    const kind = r.kind === "speed" ? "speed" : "report";
    const ip = req.headers.get("CF-Connecting-IP") || "?";
    if (tooMany(ip, kind)) return reply(429, { ok: false, error: "slow down" });

    const game = quiet(clean(r.game, 120)) || "(no game)";
    const device = quiet(clean(r.device, 200)) || "(unknown device)";
    const version = quiet(clean(r.version, 40));
    const where = r.where === "web" ? "web player" : "app";
    const details = quiet(clean(r.details, 3000));
    const text = quiet(clean(r.text, 4000));
    const log = quiet(clean(r.log, 200000)).slice(-MAX_LOG);

    if (kind === "speed") {
      const n = Number(env.SPEED_ISSUE || 1);
      const body = `**${game}** on ${device} (FanDex ${version}, ${where})\n\n${details}`;
      const g = await github(env, `issues/${n}/comments`, { body });
      return reply(g.ok ? 200 : 502, { ok: g.ok });
    }

    const auto = clean(r.trigger, 40);
    const label = auto === "crash" ? "Crash" : auto === "stuck" ? "Stuck" : auto === "error" ? "Game error" : "Report";
    const title = `${label}: ${game} on ${device}`.slice(0, 200);
    const body = [
      text ? `### What the player said\n${text}` : "### What the player said\n_(nothing typed)_",
      `### Details\n- FanDex ${version} (${where})\n- ${device}\n${details ? details.split("\n").map((l) => "- " + l).join("\n") : ""}`,
      log ? `<details><summary>Log</summary>\n\n\`\`\`\n${log.replace(/```/g, "'''")}\n\`\`\`\n</details>` : "",
    ].join("\n\n");
    const g = await github(env, "issues", { title, body, labels: ["player report"] });
    return reply(g.ok ? 200 : 502, { ok: g.ok, number: g.data && g.data.number });
  },
};
