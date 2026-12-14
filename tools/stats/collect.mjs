// Gathers FanDex numbers for the hub: website visits (Cloudflare Web
// Analytics) and app downloads (GitHub releases). Prints JSON.
const ACCOUNT = "846aaf3aff6c275258cba015537299bb";
const SITE_TAG = "027912bc00614a8582499dcf8bed2459";
const REPO = "wiczyyy/fandex";
const out = { updated: new Date().toISOString(), web: null, app: null, discord: null, errors: [] };

async function cf(query, variables) {
  const r = await fetch("https://api.cloudflare.com/client/v4/graphql", {
    method: "POST",
    headers: { Authorization: `Bearer ${process.env.CLOUDFLARE_API_TOKEN}`, "Content-Type": "application/json" },
    body: JSON.stringify({ query, variables }),
  });
  const j = await r.json();
  if (j.errors?.length) throw new Error(j.errors.map((e) => e.message).join("; "));
  return j.data.viewer.accounts[0];
}

const F = "filter: {siteTag: $tag, datetime_geq: $since, datetime_leq: $until, bot: 0}";
const block = (name, dims, limit, order = "count_DESC") =>
  `${name}: rumPageloadEventsAdaptiveGroups(limit: ${limit}, orderBy: [${order}], ${F}) { count sum { visits } ${dims ? `dimensions { ${dims} }` : ""} }`;

async function web() {
  const now = new Date();
  const ago = (h) => new Date(now - h * 3600e3).toISOString();
  const q = (blocks) => `query($acct: String!, $tag: String!, $since: Time!, $until: Time!) { viewer { accounts(filter: {accountTag: $acct}) { ${blocks} } } }`;
  const vars = (h) => ({ acct: ACCOUNT, tag: SITE_TAG, since: ago(h), until: now.toISOString() });
  const day = await cf(q(block("total", "", 1)), vars(24));
  const week = await cf(q([
    block("total", "", 1),
    block("pages", "requestPath", 10),
    block("from", "refererHost", 10),
    block("countries", "countryName", 10),
    block("devices", "deviceType", 5),
    block("daily", "date", 8, "date_ASC"),
  ].join(" ")), vars(24 * 7));
  const daily = week;
  const sum = (g) => ({ views: g?.[0]?.count || 0, visits: g?.[0]?.sum?.visits || 0 });
  const list = (g, key) => (g || []).map((x) => ({ name: x.dimensions[key] || "(direct)", views: x.count, visits: x.sum.visits }));
  return {
    last24h: sum(day.total),
    last7d: sum(week.total),
    topPages: list(week.pages, "requestPath"),
    cameFrom: list(week.from, "refererHost"),
    countries: list(week.countries, "countryName"),
    devices: list(week.devices, "deviceType"),
    daily: (daily.daily || []).map((x) => ({ date: x.dimensions.date, views: x.count, visits: x.sum.visits })),
  };
}

async function app() {
  const rels = [];
  for (let page = 1; page <= 10; page++) {
    const r = await fetch(`https://api.github.com/repos/${REPO}/releases?per_page=100&page=${page}`, {
      headers: { Authorization: `Bearer ${process.env.GH_TOKEN}`, "User-Agent": "fandex-stats" },
    });
    const batch = await r.json();
    if (!Array.isArray(batch)) throw new Error("GitHub said: " + JSON.stringify(batch).slice(0, 200));
    if (!batch.length) break;
    rels.push(...batch);
  }
  const per = rels.map((r) => ({
    version: r.tag_name.replace(/^app-/, ""),
    date: r.published_at,
    downloads: r.assets.reduce((a, b) => a + b.download_count, 0),
  }));
  const since = (h) => per.filter((r) => Date.now() - new Date(r.date) < h * 3600e3).reduce((a, b) => a + b.downloads, 0);
  return {
    totalDownloads: per.reduce((a, b) => a + b.downloads, 0),
    latest: per[0] || null,
    downloadsOfVersionsFromLast7d: since(24 * 7),
    recent: per.slice(0, 10),
  };
}

try { out.discord = await (await fetch("https://fandex-bot.novacandywicz.workers.dev/stats")).json(); } catch (e) { out.errors.push("discord: " + e.message); }
try { out.app = await app(); } catch (e) { out.errors.push("app: " + e.message); }
if (process.env.CLOUDFLARE_API_TOKEN) {
  try { out.web = await web(); } catch (e) { out.errors.push("web: " + e.message); }
} else out.errors.push("web: CLOUDFLARE_API_TOKEN secret is missing");
console.log(JSON.stringify(out, null, 2));
