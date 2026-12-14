// Gathers FanDex numbers for the hub: website visits (Cloudflare Web
// Analytics) and app downloads (GitHub releases). Prints JSON.
const ACCOUNT = "846aaf3aff6c275258cba015537299bb";
const SITE_TAG = "027912bc00614a8582499dcf8bed2459";
const REPO = "wiczyyy/fandex";
const out = { updated: new Date().toISOString(), web: null, detail: null, app: null, discord: null, errors: [] };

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

// Detailed counts sent by the website to the FanDex bot (states, cities,
// games played, browsers). Visits from the owner's own devices are skipped
// by the website itself (playfandex.com/?me=1).
async function sql(q) {
  const r = await fetch(`https://api.cloudflare.com/client/v4/accounts/${ACCOUNT}/analytics_engine/sql`, {
    method: "POST",
    headers: { Authorization: `Bearer ${process.env.CLOUDFLARE_API_TOKEN}` },
    body: q,
  });
  const t = await r.text();
  if (!r.ok) throw new Error(`SQL ${r.status}: ${t.slice(0, 200)}`);
  return JSON.parse(t).data || [];
}

async function detail() {
  const W = "FROM fandex_hits WHERE timestamp > NOW() - INTERVAL '7' DAY";
  const top = async (col, extra = "", limit = 15) =>
    (await sql(`SELECT ${col} AS name, SUM(_sample_interval) AS views ${W} ${extra} GROUP BY name ORDER BY views DESC LIMIT ${limit}`))
      .map((x) => ({ name: x.name, views: Number(x.views) }));
  const total = await sql(`SELECT SUM(_sample_interval) AS views ${W}`);
  return {
    views7d: Number(total[0]?.views || 0),
    regions: (await sql(`SELECT blob4 AS country, blob5 AS region, SUM(_sample_interval) AS views ${W} AND blob5 != '' GROUP BY country, region ORDER BY views DESC LIMIT 15`))
      .map((x) => ({ name: x.region, country: x.country, views: Number(x.views) })),
    cities: (await sql(`SELECT blob4 AS country, blob5 AS region, blob6 AS city, SUM(_sample_interval) AS views ${W} AND blob6 != '' GROUP BY country, region, city ORDER BY views DESC LIMIT 15`))
      .map((x) => ({ name: x.city, region: x.region, country: x.country, views: Number(x.views) })),
    games: await top("blob2", "AND blob2 != ''"),
    browsers: await top("blob8", "", 8),
    systems: await top("blob9", "", 8),
    cameFrom: await top("blob3", "AND blob3 != '' AND blob3 NOT LIKE '%playfandex.com'", 10),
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
  try { out.detail = await detail(); } catch (e) { out.errors.push("detail: " + e.message); }
} else out.errors.push("web: CLOUDFLARE_API_TOKEN secret is missing");
console.log(JSON.stringify(out, null, 2));
