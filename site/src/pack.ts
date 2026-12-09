// Shared helpers for packing a game into the ".mkxpz" archive the mkxp-z engine
// reads. The packing itself runs in a background worker (packworker.ts, using
// packcore.ts), so big games never freeze the page.
//
// Files are stored uncompressed on purpose: the engine seeks inside the
// archive constantly, and compressed archives cause heavy in-game lag.
export const SCRIPT_PATH = "FanDex/fandex.rb";
// The engine mounts the game archive at /Game.
const SCRIPT_IN_ENGINE = "/Game/" + SCRIPT_PATH;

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
  } else {
    // With no mkxp.json the engine turns on its old-Ruby compatibility mode,
    // which older Essentials games need. Adding a file would switch that off,
    // so keep it on explicitly.
    conf.syntaxTransform = 2;
  }
  const pre = Array.isArray(conf.preloadScript) ? (conf.preloadScript as string[]) : [];
  conf.preloadScript = [SCRIPT_IN_ENGINE, ...pre.filter((p) => p !== SCRIPT_IN_ENGINE)];
  if (conf.pathCache === undefined) conf.pathCache = true;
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
  return best;
};

