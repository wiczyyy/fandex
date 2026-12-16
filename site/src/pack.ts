// Shared helpers for packing a game into the ".mkxpz" archive the mkxp-z engine
// reads. The packing itself runs in a background worker (packworker.ts, using
// packcore.ts), so big games never freeze the page.
//
// Files are stored uncompressed on purpose: the engine seeks inside the
// archive constantly, and compressed archives cause heavy in-game lag.
// The FanDex compatibility script isn't packed into games: the player writes the
// current version into the engine's own Preload folder at every launch.

// Remove // and /* */ comments from mkxp.json (mkxp-z allows them) without
// touching text inside strings.
export const stripJsonComments = (src: string) => {
  let out = "";
  let inStr = false;
  for (let i = 0; i < src.length; i++) {
    const c = src[i];
    const n = src[i + 1];
    if (inStr) {
      out += c;
      if (c === "\\") {
        out += n ?? "";
        i++;
      } else if (c === '"') inStr = false;
    } else if (c === '"') {
      inStr = true;
      out += c;
    } else if (c === "/" && n === "/") {
      while (i < src.length && src[i] !== "\n") i++;
      out += "\n";
    } else if (c === "/" && n === "*") {
      i += 2;
      while (i < src.length && !(src[i] === "*" && src[i + 1] === "/")) i++;
      i++;
    } else out += c;
  }
  return out.replace(/,(\s*[}\]])/g, "$1");
};

// Build the mkxp.json FanDex puts in the archive. A game's own settings are
// kept; FanDex adds its compatibility script ahead of the game's own preload
// scripts.
export const buildConfig = (original: string | null) => {
  let conf: Record<string, unknown> = {};
  if (original !== null) {
    try {
      conf = JSON.parse(stripJsonComments(original));
    } catch {
      conf = {};
    }
  }
  // The engine only turns its old-Ruby compatibility mode on by itself when a
  // game has no mkxp.json. Older games need it (for example "when 0:" in GS
  // Vitro), so switch it on unless the game's own file chose a setting.
  if (conf.syntaxTransform === undefined) conf.syntaxTransform = 2;
  if (conf.pathCache === undefined) conf.pathCache = true;
  // The browser can't tell the engine the monitor's refresh rate, so a game
  // set to follow it ran with no speed limit (see player.ts).
  if (conf.syncToRefreshrate === true) conf.syncToRefreshrate = false;
  return JSON.stringify(conf, null, 2);
};

// Work out the folder inside the selection that holds the game
// (the one with Game.ini or Data/Scripts.rxdata).
export const findRoot = (paths: string[]) => {
  let best: string | null = null;
  for (const p of paths) {
    const low = p.toLowerCase();
    let root: string | null = null;
    if (/(^|\/)game\.ini$/.test(low)) root = p.slice(0, low.lastIndexOf("game.ini"));
    else if (/(^|\/)data\/scripts\.(rxdata|rvdata2?)$/.test(low)) root = p.slice(0, low.lastIndexOf("data/"));
    if (root !== null && (best === null || root.length < best.length)) best = root;
  }
  if (best !== null) return best;
  // No Game.ini: a folder with an .exe next to a Data folder of game data.
  const dataDirs = new Set<string>();
  for (const p of paths) {
    const low = p.toLowerCase();
    const m = /^(.*?)data\/[^/]+\.(rxdata|rvdata2?)$/.exec(low);
    if (m) dataDirs.add(p.slice(0, m[1].length));
  }
  for (const p of paths) {
    const low = p.toLowerCase();
    if (!low.endsWith(".exe")) continue;
    const dir = p.slice(0, low.lastIndexOf("/") + 1);
    if (dataDirs.has(dir) && (best === null || dir.length < best.length)) best = dir;
  }
  return best;
};

// When no game is found: a short, plain description of what the selection holds.
export const whatsInside = (paths: string[]) => {
  const files = paths.filter((p) => !p.endsWith("/"));
  const inner = files.find((p) => /\.(zip|rar|7z)$/i.test(p));
  if (inner) return `It holds another archive (${inner.split("/").pop()}). Extract that one first, then add the game from it.`;
  if (files.some((p) => /\.rgss(ad|2a|3a)$/i.test(p))) return "Its game data is locked inside a Game.rgssad archive, which the browser player can't open yet.";
  const exes = files.filter((p) => /\.exe$/i.test(p)).map((p) => p.split("/").pop());
  if (files.length && exes.length && files.length <= 5) return `It only holds ${exes.join(", ")}: that looks like an installer or launcher, not the game itself. Run it on a computer, then add the folder it makes.`;
  const top = [...new Set(files.map((p) => p.split("/")[0]))].slice(0, 6);
  return files.length ? `Found ${files.length} files (${top.join(", ")}${top.length >= 6 ? ", …" : ""}) but no Game.ini or Data folder.` : "It looks empty.";
};

