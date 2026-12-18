// Writes dist/catalog.json: the website's game list, for the FanDex app's
// Browse tab. The list lives in index.html, so read it from there.
import { readFileSync, writeFileSync, mkdirSync } from "node:fs";
import vm from "node:vm";

const html = readFileSync(new URL("../index.html", import.meta.url), "utf8");
const lines = html.split("\n");
const at = (re, from = 0) => { for (let i = from; i < lines.length; i++) if (re.test(lines[i])) return i; throw new Error("not found: " + re); };

const start = at(/^const S=/);
const stop = at(/^const WEBG=/);
const tested = lines[at(/^const TESTED=/)];
const artStart = at(/^const ART=\{/);
let artEnd = artStart;
while (lines[artEnd] !== "};") artEnd++;

const code = lines.slice(start, stop).join("\n") + "\n" + tested + "\n" + lines.slice(artStart, artEnd + 1).join("\n") +
  "\nresult = {GAMES, TESTED, ART};";
const ctx = { result: null };
vm.runInNewContext(code, ctx);
const { GAMES, TESTED, ART } = ctx.result;

const site = "https://playfandex.com/";
// Backup addresses of this list, for the app to remember (see Catalog.kt).
const MIRRORS = ["https://wiczy.codeberg.page/fandex/catalog.json"];
const url = (id, f) => (/^https?:/.test(f) ? f : `${site}art/${id}/${f}`);
const games = GAMES.filter((g) => g.engine !== "Web").map((g) => ({
  id: g.id, name: g.name, by: g.by, engine: g.engine, status: g.status, ver: g.ver,
  upd: g.upd || null, rel: g.rel || null, plat: g.plat, feat: g.feat, blurb: g.blurb,
  link: g.link, src: g.src, region: g.region || null,
  dl: g.dl || [],
  patch: g.patch || [],
  launcher: g.launcher || null,
  // A game that was tested and works plays in FanDex whatever its engine is listed as (Pokémon Z, GS Vitro...).
  plays: /Essentials/.test(g.engine || "") || (TESTED[g.id] && TESTED[g.id][0] === "works") || false,
  tested: TESTED[g.id] ? { result: TESTED[g.id][0], note: TESTED[g.id][1] } : null,
  cover: ART[g.id]?.cover ? url(g.id, ART[g.id].cover) : null,
  shots: (ART[g.id]?.shots || []).slice(0, 4).map((f) => url(g.id, f)),
}));
mkdirSync(new URL("../dist/", import.meta.url), { recursive: true });
writeFileSync(new URL("../dist/catalog.json", import.meta.url), JSON.stringify({ version: 1, made: new Date().toISOString(), mirrors: MIRRORS, games }));
console.log(`catalog.json: ${games.length} games`);
