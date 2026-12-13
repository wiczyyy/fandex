// Gathers FanDex's live numbers for the FanDex Hub page: app version and
// downloads, open player reports, latest builds, catalog counts and the game
// list. Run from the repo root (needs gh signed in):
//   node site/scripts/catalog.mjs && node tools/hub-status.mjs > /tmp/hub-status.json
import { execFileSync } from "node:child_process";
import { readFileSync } from "node:fs";

const gh = (args) => JSON.parse(execFileSync("gh", ["api", ...args], { encoding: "utf8", maxBuffer: 64 << 20 }));
const repo = "repos/wiczyyy/fandex";

const rels = gh([`${repo}/releases?per_page=100`]);
const appRels = rels.filter((r) => /^app-/.test(r.tag_name));
const latest = appRels[0];
const downloads = appRels.reduce((n, r) => n + r.assets.filter((a) => /\.apk$/i.test(a.name)).reduce((m, a) => m + a.download_count, 0), 0);

const issues = gh([`${repo}/issues?labels=player%20report&state=open&per_page=50`]);
const pick = (body, re) => (body.match(re) || [])[1]?.trim();
const reports = issues.map((i) => {
  const b = i.body || "";
  const said = pick(b, /### What the player said\n([\s\S]*?)\n###/);
  const typed = said && !/^_\(nothing typed\)_$/.test(said) ? said.replace(/\s+/g, " ").slice(0, 160) : undefined;
  return {
    n: i.number,
    title: i.title.slice(0, 120),
    when: i.created_at,
    url: i.html_url,
    app: pick(b, /- (FanDex [^\n]+)/),
    device: pick(b, /- FanDex[^\n]*\n- ([^\n]+)/),
    note: typed,
    gameVersion: pick(b, /Game version: ([^\n]+)/),
  };
});

const runs = (wf, label) => {
  const r = gh([`${repo}/actions/workflows/${wf}/runs?per_page=1`]).workflow_runs[0];
  if (!r) return null;
  return { name: label, result: r.status !== "completed" ? "running" : r.conclusion, when: r.updated_at, what: r.display_title.split("\n")[0].slice(0, 90) };
};
const builds = [runs("build.yml", "Website"), runs("android.yml", "Android app")].filter(Boolean);

const cat = JSON.parse(readFileSync("site/dist/catalog.json", "utf8"));
const games = cat.games.map((g) => ({ id: g.id, name: g.name, status: g.status, tested: g.tested?.result === "works" }));
let featuredLive = [];
try { featuredLive = JSON.parse(readFileSync("site/public/featured.json", "utf8")).ids || []; } catch {}

console.log(JSON.stringify({
  status: {
    updated: new Date().toISOString(),
    app: { version: latest ? latest.tag_name.replace(/^app-/, "") : null, downloads, published: latest?.published_at || null },
    reports, builds,
    catalog: { total: games.length, tested: games.filter((g) => g.tested).length, complete: games.filter((g) => g.status === "Complete").length },
    featuredLive,
  },
  catalog: { games },
}));
