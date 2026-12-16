// FanDex browser player: keeps the player's own game copies in this browser
// and runs them with the mkxp-z engine (RetroArch + mkxp-z core, via
// Nostalgist.js). Start-up handling is adapted from
// https://github.com/white-axe/mkxp-z-libretro-emscripten (public domain).
import { Nostalgist } from "nostalgist";
import { unzipSync, zipSync } from "fflate";
import fandexRb from "./fandex.rb?raw";
import { bindLabel, bindingConfig, openButtons, startBindings, touchButtons, type Bind, type Fire } from "./buttons";
import { SCAN_VERSION, scanGame, type ScanResult } from "./scan";
import { keyBySdl } from "./keys";
import { FriendlyError, startPacker, type Detected, type Progress, type Source } from "./packclient";
import { fixPackageConfig } from "./fixconfig";

type Screen = "fit" | "stretch" | "wide";
type MyGame = {
  id: string;
  title: string;
  bytes: number;
  added: number;
  played?: number;
  screen: Screen;
  size?: number; // how much of the play area the game fills, in %
  perf: boolean;
  smooth: boolean;
  instantId?: string; // set for games installed with Play instantly
  version?: string;
  binds?: Bind[]; // the game's extra keys on keyboard, controller and screen
  scan?: ScanResult; // keys found in the game's scripts
  cfgv?: number; // settings-file fixes applied to the stored package
  compatFlipped?: boolean; // old-Ruby mode was switched automatically after a start-up crash
  modernForced?: boolean; // old-Ruby mode was switched off because the game is made for this engine
};

// Games hosted by FanDex with their developer's permission (public/instant.json).
type Instant = { id: string; title: string; version: string; url: string; bytes?: number; developer?: string };
let instant: Instant[] = [];

const BUILD = import.meta.env.VITE_BUILD_ID ?? "dev";
const ENGINE = "./engine/";
const PERSIST = "/nostalgist/persistent"; // where the browser's private storage appears inside the engine
const $ = <T extends HTMLElement>(id: string) => document.getElementById(id) as T;
const fmtSize = (b: number) => (b > 1e9 ? (b / 1e9).toFixed(1) + " GB" : Math.max(1, Math.round(b / 1e6)) + " MB");

// ---- Start-up checks -------------------------------------------------------
window.addEventListener("pageshow", (ev) => {
  if (ev.persisted) location.reload();
});
const notice = (html: string, err = false) => {
  const n = $("notice");
  n.hidden = false;
  n.className = "notice" + (err ? " err" : "");
  n.innerHTML = html;
};
const ready = (() => {
  if (!window.isSecureContext) {
    notice("The player only works over a secure (https) connection.", true);
    return false;
  }
  if (!window.crossOriginIsolated) {
    if (!("serviceWorker" in navigator)) {
      notice("This browser can't run the player in private browsing mode. Open FanDex in a normal window.", true);
      return false;
    }
    // coi-serviceworker reloads the page once to switch the needed features on.
    const key = "fandex-coi-reload";
    if (!sessionStorage.getItem(key)) {
      sessionStorage.setItem(key, "1");
      setTimeout(() => location.reload(), 800);
    } else {
      notice("The player couldn't switch on the browser features it needs. Reload the page, or try Chrome, Edge or Firefox.", true);
    }
    return false;
  }
  sessionStorage.removeItem("fandex-coi-reload");
  return true;
})();

// ---- My games list -----------------------------------------------------------
const KEY = "fandex-mygames";
const load = (): MyGame[] => {
  try {
    return JSON.parse(localStorage.getItem(KEY) || "[]");
  } catch {
    return [];
  }
};
const save = (list: MyGame[]) => {
  try {
    localStorage.setItem(KEY, JSON.stringify(list));
  } catch {
    /* storage full or blocked */
  }
};
let games = load();

const opfsDir = async (path: string, create = true) => {
  let d = await navigator.storage.getDirectory();
  for (const part of path.split("/").filter(Boolean)) d = await d.getDirectoryHandle(part, { create });
  return d;
};

// Games whose stored file has gone (removed, or cleared by the browser):
// starting one left a black screen, so they show "Add again" instead.
const missing = new Set<string>();
const checkMissing = async () => {
  let changed = false;
  for (const g of games) {
    const there = await opfsDir("games", false)
      .then((d) => d.getFileHandle(g.id + ".mkxpz"))
      .then(() => true, () => false);
    if (there === missing.has(g.id)) { changed = true; if (there) missing.delete(g.id); else missing.add(g.id); }
  }
  if (changed) render();
};
// Ask the browser to keep FanDex's storage when the device runs low on
// space (Chrome grants it without asking for sites people use).
void navigator.storage?.persist?.().then((ok) => addLog(`storage: kept when space runs low: ${ok}`)).catch(() => undefined);

const render = () => {
  const box = $("games");
  if (!games.length) {
    box.innerHTML = `<div class="empty">No games yet. Download a game from its official page, unzip it if you like, then choose <b>Add game folder</b> or <b>Add .zip or .rar</b>.</div>`;
    return;
  }
  box.innerHTML = "";
  const tpl = $<HTMLTemplateElement>("gameTpl");
  for (const g of [...games].sort((a, b) => (b.played ?? b.added) - (a.played ?? a.added))) {
    const el = tpl.content.firstElementChild!.cloneNode(true) as HTMLElement;
    el.querySelector("h3")!.textContent = g.title;
    // A colour card with the game's initials, the same idea as the catalog.
    let h = 0;
    for (const c of g.title) h = (h * 31 + c.charCodeAt(0)) >>> 0;
    (el.querySelector(".gthumb") as HTMLElement).style.setProperty("--hue", String(h % 360));
    el.querySelector(".gini")!.textContent = g.title.replace(/^(Pokémon|Pokemon|Project)\s*:?\s+/i, "").replace(/[^A-Za-z0-9 ]/g, "").split(" ").filter(Boolean).slice(0, 2).map((w) => w[0]).join("").toUpperCase();
    el.querySelector(".meta")!.textContent = `${fmtSize(g.bytes)} · ${g.played ? "last played " + new Date(g.played).toLocaleDateString() : "not played yet"}`;
    const sel = el.querySelector<HTMLSelectElement>(".screen")!;
    const perf = el.querySelector<HTMLInputElement>(".perf")!;
    const smooth = el.querySelector<HTMLInputElement>(".smooth")!;
    sel.value = g.screen;
    perf.checked = g.perf;
    smooth.checked = g.smooth;
    const upd = () => {
      g.screen = sel.value as Screen;
      g.perf = perf.checked;
      g.smooth = smooth.checked;
      save(games);
    };
    sel.onchange = perf.onchange = smooth.onchange = upd;
    el.querySelector<HTMLButtonElement>(".play")!.onclick = () => play(g);
    el.querySelector<HTMLButtonElement>(".play")!.disabled = !ready;
    if (missing.has(g.id)) {
      el.querySelector(".meta")!.textContent = "Its game file is no longer in this browser. Add the game again; your saves stay.";
      el.querySelector<HTMLButtonElement>(".play")!.textContent = "Add again";
      el.querySelector<HTMLButtonElement>(".play")!.onclick = () =>
        notice(`Add <b>${escapeHtml(g.title)}</b> again with <b>Add game folder</b> or <b>Add .zip or .rar</b>. Your saves are kept.`);
    }
    el.querySelector<HTMLButtonElement>(".saves")!.onclick = () => backupSaves(g);
    el.querySelector<HTMLButtonElement>(".importSaves")!.onclick = () => importSaves(g);
    const kb = el.querySelector<HTMLButtonElement>(".keys")!;
    kb.textContent = g.binds?.length ? `Extra buttons (${g.binds.length})` : "Extra buttons";
    kb.onclick = () => openButtons(g, () => ensureScan(g), () => save(games));
    const latest = instant.find((i) => i.id === g.instantId);
    if (latest && latest.version !== g.version) {
      const up = document.createElement("button");
      up.className = "btn go";
      up.textContent = `Update to ${latest.version}`;
      up.onclick = () => installInstant(latest, g);
      el.querySelector(".acts")!.prepend(up);
      el.querySelector(".meta")!.textContent += ` · version ${g.version} installed, ${latest.version} is out`;
    } else if (g.version) el.querySelector(".meta")!.textContent += ` · version ${g.version}`;
    el.querySelector<HTMLButtonElement>(".remove")!.onclick = () => remove(g, el);
    box.append(el);
  }
};

const remove = async (g: MyGame, el: HTMLElement) => {
  const b = el.querySelector<HTMLButtonElement>(".remove")!;
  if (b.dataset.confirm !== "1") {
    b.dataset.confirm = "1";
    b.textContent = "Tap again to remove (saves are kept)";
    setTimeout(() => {
      b.dataset.confirm = "";
      b.textContent = "Remove";
    }, 4000);
    return;
  }
  try {
    (await opfsDir("games")).removeEntry(g.id + ".mkxpz");
  } catch {
    /* already gone */
  }
  games = games.filter((x) => x.id !== g.id);
  save(games);
  render();
};

// Zip up a game's save folder and download it.
const backupSaves = async (g: MyGame) => {
  const files: Record<string, Uint8Array> = {};
  const walk = async (d: FileSystemDirectoryHandle, prefix: string) => {
    for await (const [name, h] of d as unknown as AsyncIterable<[string, FileSystemHandle]>) {
      if (h.kind === "file") files[prefix + name] = new Uint8Array(await (await (h as FileSystemFileHandle).getFile()).arrayBuffer());
      else await walk(h as FileSystemDirectoryHandle, prefix + name + "/");
    }
  };
  try {
    await walk(await opfsDir("saves/" + g.id, false), "");
  } catch {
    /* no saves yet */
  }
  if (!Object.keys(files).length) {
    notice(`No saves for <b>${escapeHtml(g.title)}</b> yet. Save in the game first.`);
    return;
  }
  const blob = new Blob([zipSync(files) as BlobPart], { type: "application/zip" });
  const a = document.createElement("a");
  a.href = URL.createObjectURL(blob);
  a.download = g.title.replace(/[^\w\- ]+/g, "").trim() + " saves.zip";
  a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 5000);
};

// Look through a game's scripts for extra keys (once; redone after an update).
const ensureScan = async (g: MyGame) => {
  if (g.scan?.v !== SCAN_VERSION) {
    const file = await (await (await opfsDir("games")).getFileHandle(g.id + ".mkxpz")).getFile();
    g.scan = await scanGame(file);
    save(games);
  }
  return g.scan;
};

// Bring saves in from a PC copy of the game, or from a FanDex backup zip.
// Save files are matched by name: if the game already has a file with that name
// somewhere in its save folder, the new one goes in the same place and the old one
// is kept as "<name>.bak". Anything new goes at the top of the save folder.
const SAVE_RE = /\.(rxdata|rvdata2?|sav|dat|ini|txt|json)$/i;
const importSaves = async (g: MyGame) => {
  const input = document.createElement("input");
  input.type = "file";
  input.multiple = true;
  input.accept = ".rxdata,.rvdata,.rvdata2,.sav,.zip";
  const picked = await new Promise<File[]>((res) => {
    input.onchange = () => res([...(input.files ?? [])]);
    input.click();
  });
  if (!picked.length) return;

  // Gather the incoming files as name -> bytes (keeping folders from a zip).
  const incoming: Record<string, Uint8Array> = {};
  for (const f of picked) {
    const bytes = new Uint8Array(await f.arrayBuffer());
    if (/\.zip$/i.test(f.name)) {
      for (const [path, data] of Object.entries(unzipSync(bytes))) {
        if (!path.endsWith("/") && SAVE_RE.test(path) && !/(^|\/)__MACOSX\//.test(path)) incoming[path] = data;
      }
    } else incoming[f.name] = bytes;
  }
  const names = Object.keys(incoming);
  if (!names.length) {
    notice("No save files found. Pick files like <b>Game.rxdata</b>, or a saves backup .zip.", true);
    return;
  }

  // Index what's already there by file name.
  const root = await opfsDir("saves/" + g.id);
  const existing = new Map<string, string>();
  // The engine keeps a game's saves in .../mkxp-z/Saves/<game name>/ once it has run.
  let gameSaveDir = "";
  const walk = async (d: FileSystemDirectoryHandle, prefix: string) => {
    for await (const [name, h] of d as unknown as AsyncIterable<[string, FileSystemHandle]>) {
      if (h.kind === "file") existing.set(name.toLowerCase(), prefix + name);
      else {
        if (/(^|\/)Saves\/$/i.test(prefix) && !gameSaveDir) gameSaveDir = prefix + name + "/";
        await walk(h as FileSystemDirectoryHandle, prefix + name + "/");
      }
    }
  };
  await walk(root, "");

  const writeFile = async (path: string, data: Uint8Array) => {
    const parts = path.split("/").filter(Boolean);
    const file = parts.pop()!;
    let d = root;
    for (const p of parts) d = await d.getDirectoryHandle(p, { create: true });
    const w = await (await d.getFileHandle(file, { create: true })).createWritable();
    await w.write(data as BlobPart);
    await w.close();
  };
  const readFile = async (path: string) => {
    const parts = path.split("/").filter(Boolean);
    const file = parts.pop()!;
    let d = root;
    for (const p of parts) d = await d.getDirectoryHandle(p);
    return new Uint8Array(await (await (await d.getFileHandle(file)).getFile()).arrayBuffer());
  };

  let replaced = 0;
  for (const path of names) {
    const base = path.split("/").pop()!;
    // A FanDex backup keeps its folders; a loose PC file goes where the same name already lives.
    const target = path.includes("/") ? path : existing.get(base.toLowerCase()) ?? gameSaveDir + base;
    const old = existing.get(base.toLowerCase()) === target ? target : null;
    if (old) {
      await writeFile(old + ".bak", await readFile(old));
      replaced++;
    }
    await writeFile(target, incoming[path]);
  }
  notice(
    `Imported ${names.length} save file${names.length > 1 ? "s" : ""} into <b>${escapeHtml(g.title)}</b>.` +
      (replaced ? ` The ${replaced} save${replaced > 1 ? "s" : ""} it replaced ${replaced > 1 ? "were" : "was"} kept as .bak copies.` : ""),
  );
};

const escapeHtml = (s: string) => s.replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c]!);

// ---- Adding a game -----------------------------------------------------------
const slug = (s: string) => s.toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/^-|-$/g, "").slice(0, 40) || "game";

const isRar = (f: File) => /\.rar$/i.test(f.name);
const clock = (ms: number) => {
  const s = Math.max(0, Math.round(ms / 1000));
  return s >= 3600 ? `${Math.floor(s / 3600)}:${String(Math.floor((s % 3600) / 60)).padStart(2, "0")}:${String(s % 60).padStart(2, "0")}` : `${Math.floor(s / 60)}:${String(s % 60).padStart(2, "0")}`;
};
const roughly = (ms: number) => {
  const s = ms / 1000;
  if (s < 10) return "a few seconds left";
  if (s < 60) return `about ${Math.round(s / 5) * 5} seconds left`;
  if (s < 3600) return `about ${Math.round(s / 60)} min left`;
  return `about ${(s / 3600).toFixed(1)} hours left`;
};

let cancelPacking: (() => void) | null = null;
$("packCancel").onclick = () => cancelPacking?.();

const add = async (source: { files: File[] } | { zip: File } | { dir: FileSystemDirectoryHandle }, opts: { replace?: MyGame; instant?: Instant } = {}) => {
  $("notice").hidden = true;
  const box = $("packing");
  const bar = $("packBar");
  const text = $("packText");
  const sub = $("packSub");
  box.hidden = false;
  box.classList.add("busy");
  $("packTitle").textContent = "Checking the files";
  bar.style.width = "0%";
  text.textContent = "";
  sub.textContent = "";
  // Packing runs in a background worker, so the page never freezes.
  const packer = startPacker();
  let cancelled = false;
  let dest: string | null = null;
  const started = Date.now();
  let lastMove = Date.now();
  let lastP: Progress | null = null;
  let speed = 0; // bytes per second, smoothed
  let prevBytes = 0;
  let prevAt = Date.now();
  const show = () => {
    const now = Date.now();
    const parts = [`Time so far ${clock(now - started)}`];
    if (lastP?.current) parts.push(`Working on ${lastP.current}`);
    if (now - lastMove > 20000) parts.push("Still going: big files take a while");
    sub.textContent = parts.join(" · ");
  };
  const timer = setInterval(show, 1000);
  const finish = () => {
    clearInterval(timer);
    cancelPacking = null;
    packer.stop();
    box.classList.remove("busy");
  };
  cancelPacking = async () => {
    cancelled = true;
    finish();
    box.hidden = true;
    if (dest && !opts.replace) await (await opfsDir("games")).removeEntry(dest).catch(() => undefined);
    notice("Stopped. Nothing was added.");
  };
  try {
    const rar = "zip" in source && isRar(source.zip);
    if (rar && source.zip.size > 1.5e9) {
      finish();
      box.hidden = true;
      notice("This .rar is too big to open in the browser. Extract it on your computer first (right-click, Extract All), then choose <b>Add game folder</b>.", true);
      return;
    }
    if (rar) $("packTitle").textContent = "Opening the .rar file (this can take a minute)";
    const src: Source | { kind: "dir"; handle: FileSystemDirectoryHandle } =
      "dir" in source
        ? { kind: "dir", handle: source.dir }
        : "files" in source
        ? { kind: "folder", files: source.files.map((f) => ({ path: f.webkitRelativePath || f.name, file: f })) }
        : { kind: rar ? "rar" : "zip", file: source.zip };
    const det: Detected | null = await packer.inspect(src);
    if (cancelled) return;
    if (!det) {
      finish();
      box.hidden = true;
      notice("That doesn't look like an RPG Maker game. Choose the folder that has <b>Game.exe</b> and <b>Game.ini</b> in it, or a .zip or .rar of that folder.", true);
      return;
    }
    if (det.bytes > 3.9e9) {
      finish();
      box.hidden = true;
      notice("This game is over 4 GB, which the browser player can't hold yet.", true);
      return;
    }
    const guess = ("files" in source || "dir" in source ? det.root.replace(/\/$/, "").split("/").pop() : source.zip.name.replace(/\.(zip|rar)$/i, "")) || "My game";
    let id = opts.replace?.id ?? slug(opts.instant?.id ?? guess);
    while (!opts.replace && games.some((g) => g.id === id)) id += "-2";
    const est = await navigator.storage.estimate().catch(() => null);
    if (est?.quota && est.usage !== undefined && est.quota - est.usage < det.bytes * 1.1) {
      finish();
      box.hidden = true;
      notice(`This game needs about ${fmtSize(det.bytes)} and the browser only has ${fmtSize(est.quota - est.usage)} free. Remove a game or free up space on this device.`, true);
      return;
    }
    await navigator.storage.persist?.().catch(() => false);
    $("packTitle").textContent = `Preparing ${guess} for the browser`;
    dest = id + ".mkxpz";
    const onP = (p: Progress) => {
      const now = Date.now();
      if (p.doneBytes !== lastP?.doneBytes || p.doneFiles !== lastP?.doneFiles) lastMove = now;
      lastP = p;
      if (now - prevAt >= 1000) {
        const inst = ((p.doneBytes - prevBytes) * 1000) / (now - prevAt);
        speed = speed ? speed * 0.7 + inst * 0.3 : inst;
        prevBytes = p.doneBytes;
        prevAt = now;
      }
      const frac = p.totalBytes ? p.doneBytes / p.totalBytes : p.doneFiles / Math.max(1, p.totalFiles);
      bar.style.width = (100 * Math.min(1, frac)).toFixed(1) + "%";
      const bits = [`${Math.floor(100 * frac)}%`, `${fmtSize(p.doneBytes)} of ${fmtSize(p.totalBytes)}`, `${p.doneFiles.toLocaleString()} of ${p.totalFiles.toLocaleString()} files`];
      if (speed > 0 && now - started > 3000) bits.push(`${fmtSize(speed)}/s`, roughly(((p.totalBytes - p.doneBytes) / speed) * 1000));
      text.textContent = bits.join(" · ");
      show();
    };
    const res = await packer.pack(det, dest, onP);
    finish();
    if (cancelled) return;
    const title = opts.instant?.title || res.title || guess;
    if (opts.replace) {
      // An update: same id, so settings and saves carry over.
      Object.assign(opts.replace, { bytes: det.bytes, version: opts.instant?.version });
    } else {
      // Big games stutter less in the browser with Performance mode (the engine skips
      // a frame instead of freezing), so it starts switched on for them.
      games.push({ id, title, bytes: det.bytes, added: Date.now(), screen: "fit", perf: det.bytes > 3.5e8, smooth: false, instantId: opts.instant?.id, version: opts.instant?.version });
    }
    save(games);
    box.hidden = true;
    const added = games.find((x) => x.id === id)!;
    added.scan = undefined;
    const scan = await ensureScan(added).catch(() => undefined);
    const extra = scan?.keys.length ? ` It uses extra keys (${scan.keys.slice(0, 6).map((k) => keyBySdl.get(k.sdl)?.label).join(", ")}${scan.keys.length > 6 ? "…" : ""}). Press <b>Extra buttons</b> to put them on a controller or the screen.` : "";
    const big = det.bytes > 3.5e8 ? `<span class="bigwarn"><b>Big game (${fmtSize(det.bytes)}).</b> Browsers often run out of memory with games this size, so it may run slowly or close by itself. Performance mode is switched on to keep it smoother. It plays best in the <a href="https://github.com/wiczyyy/fandex/releases/latest/download/FanDex.apk">FanDex Android app</a>.</span>` : "";
    notice((opts.replace ? `<b>${escapeHtml(title)}</b> is updated to ${escapeHtml(opts.instant?.version ?? "the latest version")}. Your saves are kept.` : `<b>${escapeHtml(title)}</b> is ready. Press Play.`) + extra + big);
    render();
  } catch (e) {
    finish();
    if (cancelled) return;
    console.error(e);
    box.hidden = true;
    if (dest && !opts.replace) await (await opfsDir("games")).removeEntry(dest).catch(() => undefined);
    if (e instanceof FriendlyError) {
      notice(escapeHtml(e.message), true);
      return;
    }
    if (/quota|no space/i.test(String(e))) {
      notice("This device ran out of space for the browser while adding the game. Free up some space (or remove a game here), then try again.", true);
      return;
    }
    notice(
      "Something went wrong while preparing the game. " +
        (/createWritable|not a function/i.test(String(e)) ? "This browser can't save large files yet; try Chrome, Edge or Firefox." : "Try again, or try the .zip option."),
      true,
    );
  }
};

const pickFolder = $<HTMLInputElement>("pickFolder");
// Chrome and Edge: pick the folder as one handle, so the worker reads the files
// itself (handing over thousands of files one by one stalls the page).
const folderBtn = document.querySelector<HTMLElement>('label[for="pickFolder"]')!;
const dirPicker = (window as unknown as { showDirectoryPicker?: (o?: object) => Promise<FileSystemDirectoryHandle> }).showDirectoryPicker;
if (dirPicker)
  folderBtn.addEventListener("click", async (e) => {
    e.preventDefault();
    try {
      const dir = await dirPicker({ id: "fandex-game", mode: "read" });
      add({ dir });
    } catch {
      /* the player closed the picker */
    }
  });
pickFolder.onchange = () => {
  if (pickFolder.files?.length) add({ files: [...pickFolder.files] });
  pickFolder.value = "";
};
const pickZip = $<HTMLInputElement>("pickZip");
pickZip.onchange = () => {
  if (pickZip.files?.[0]) add({ zip: pickZip.files[0] });
  pickZip.value = "";
};
// "Add from Downloads": opens the file picker straight in the Downloads
// folder (Chrome and Edge on computers), so a game you just downloaded is one
// click away. A .zip is added as is; picking a folder adds the whole folder.
type PickerWindow = Window & {
  showOpenFilePicker?: (o: object) => Promise<FileSystemFileHandle[]>;
};
const pw = window as PickerWindow;
const fromDl = $<HTMLButtonElement>("fromDownloads");
if (pw.showOpenFilePicker) {
  fromDl.hidden = false;
  fromDl.onclick = async () => {
    try {
      const [h] = await pw.showOpenFilePicker!({
        startIn: "downloads",
        id: "fandex-downloads",
        types: [{ description: "Game download (.zip or .rar)", accept: { "application/zip": [".zip"], "application/vnd.rar": [".rar"] } }],
      });
      if (h) add({ zip: await h.getFile() });
    } catch {
      /* picker closed */
    }
  };
}

if (!("webkitdirectory" in document.createElement("input"))) document.querySelector<HTMLElement>('label[for="pickFolder"]')!.hidden = true;

// ---- Engine files (cached per build) ----------------------------------------
// ---- Start-up log: shown on screen if a game is slow to start -------------------
const log: string[] = [];
// When a game quits itself (its own Quit option), RetroArch would show its menu.
// Go back to My games instead; saves are already written to storage.
let playing = false;
let gameErr = "";
let crashAsked = false;
const QUIT_RE = /Unloading (game|core)|Content ran for a total of/i;
// The game's real shape, reported by the compatibility script ("[FanDex] size 684x384").
let lastEngineError = "";
let startMode: "compat" | "plain" | "" = "";
let madeForEngine = false;
let firstFrame = false;
let heardFromGame = false; // FanDex's game script has started (it logs "[FanDex] ...")
let heardFromEngine = false; // the engine has printed anything after opening the game's storage
let slowShown = false;
const addLog = (line: string) => {
  if (/=== Build|\[libretro |\[mkxp-z/.test(line)) heardFromEngine = true;
  if (line.includes("[FanDex]")) {
    heardFromGame = true;
    if (slowShown) { slowShown = false; $("loading").hidden = true; }
  }
  const m = /\[FanDex\] size (\d+)x(\d+)/.exec(line);
  if (m && +m[2] > 0) {
    setTimeout(() => { try { fitScreen(); } catch { /* not playing */ } }, 0);
  }
  if (playing && QUIT_RE.test(line)) {
    playing = false;
    if (gameErr && firstFrame) {
      const err = gameErr;
      setTimeout(() => openReport(`${current?.title ?? "The game"} ran into an error and closed: ${err}`, "error", () => (location.href = "./play.html")), 300);
    } else setTimeout(() => (location.href = "./play.html"), 300);
  }
  if (/\[mkxp-z exception\]/.test(line) && !gameErr) gameErr = line.replace(/^.*\[mkxp-z exception\]\s*/, "").slice(0, 300);
  if (/Sandbox (trap|error)|RuntimeError: (memory access out of bounds|unreachable)/i.test(line) && !crashAsked && firstFrame) {
    crashAsked = true;
    setTimeout(() => openReport(`${current?.title ?? "The game"} crashed.`, "crash"), 300);
  }
  // The engine rebuilds its display when the game changes shape; fit and centre
  // the picture again once it has.
  if (/SET_SYSTEM_AV_INFO|\[Display\] Found display driver|Set video size/.test(line)) {
    for (const ms of [50, 300, 1000]) setTimeout(() => { try { fitScreen(); } catch { /* not playing */ } }, ms);
  }
  // Old-Ruby compatibility: if a game stops while its scripts are still loading,
  // the mode is probably wrong for it. Switch it once and restart.
  if (/Syntax transform: Compatibility mode/.test(line)) startMode = "compat";
  else if (/Syntax transform:/.test(line)) startMode = "plain";
  if (/designed for mkxp-z version/.test(line)) {
    madeForEngine = true;
    // A game made for this engine needs modern Ruby: if it was started in
    // old-Ruby mode, switch that off once and restart straight away (Pokemon
    // Miragea's Traveler stopped while loading its scripts otherwise).
    if (startMode === "compat" && current && !current.modernForced) {
      const g = current;
      g.modernForced = true;
      g.compatFlipped = true;
      save(games);
      sessionStorage.setItem("fandex-autoplay", g.id);
      void (async () => {
        try {
          const fh = await (await opfsDir("games")).getFileHandle(g.id + ".mkxpz");
          const ok = await fixPackageConfig(fh, (c) => { if (c.syntaxTransform === 0) return false; c.syntaxTransform = 0; return true; });
          addLog(`settings: game made for this engine; old-Ruby compatibility off, restarting (${ok ? "saved" : "not saved"})`);
          if (ok) setTimeout(() => (location.href = "./play.html"), 600);
          else sessionStorage.removeItem("fandex-autoplay");
        } catch (e) {
          addLog("settings: could not switch old-Ruby mode (" + String(e) + ")");
        }
      })();
    }
  }
  if (/\[FanDex\] size /.test(line)) firstFrame = true;
  if (/Game threw an exception; terminating/.test(line) && !firstFrame && startMode && current && !current.compatFlipped) {
    const g = current;
    const want = startMode === "compat" ? 0 : 2;
    g.compatFlipped = true;
    save(games);
    // Set before the fix finishes: the page may reload as soon as the game quits.
    sessionStorage.setItem("fandex-autoplay", g.id);
    void (async () => {
      try {
        const fh = await (await opfsDir("games")).getFileHandle(g.id + ".mkxpz");
        const ok = await fixPackageConfig(fh, (c) => { if (c.syntaxTransform === want) return false; c.syntaxTransform = want; return true; });
        addLog(`settings: start-up stopped${madeForEngine ? " (game made for this engine)" : ""}; old-Ruby compatibility ${want ? "on" : "off"}, restarting (${ok ? "saved" : "not saved"})`);
        if (ok) setTimeout(() => (location.href = "./play.html"), 600);
        else sessionStorage.removeItem("fandex-autoplay");
      } catch (e) {
        addLog("settings: could not switch old-Ruby mode (" + String(e) + ")");
      }
    })();
  }
  if (/\[libretro ERROR\]/.test(line)) lastEngineError = line.replace(/^.*\] /, "");
  if (/Failed to load content/.test(line)) {
    setTimeout(() => {
      try {
        loadText("The game couldn't start: " + (lastEngineError || "the engine couldn't open it") + ". Tap the ? button and copy the details for Claude.");
        $("loading").hidden = false;
        $("loading").querySelector(".spin")?.remove();
      } catch { /* page changed */ }
    }, 0);
  }
  log.push(`[${((performance.now() - pageStart) / 1000).toFixed(1)}s] ${line}`);
  if (log.length > 400) log.splice(0, log.length - 400);
  if (!$("logBox").hidden) $("logText").textContent = log.slice(-60).join("\n");
};
const pageStart = performance.now();
for (const level of ["error", "warn"] as const) {
  const orig = console[level].bind(console);
  console[level] = (...a: unknown[]) => {
    addLog(level + ": " + a.map(String).join(" "));
    orig(...a);
  };
}
addEventListener("error", (e) => addLog("error: " + (e.message || String(e.error))));
addEventListener("unhandledrejection", (e) => addLog("error: " + String(e.reason)));

let stepAt = 0;
const loadText = (t: string) => {
  $("loadText").textContent = t;
  stepAt = performance.now();
  addLog("step: " + t);
};
setInterval(() => {
  if ($("stage").hidden || $("loading").hidden) return;
  const secs = (performance.now() - stepAt) / 1000;
  if (secs > 20) {
    $("loadSlow").hidden = false;
    $("loadSlow").textContent = `Still on this step after ${Math.floor(secs)} seconds. Some games take a minute or more to load, especially the first time. That is normal.`;
    $("loadDetails").hidden = !$("logBox").hidden;
  }
}, 1000);
$("loadDetails").onclick = () => {
  $("logBox").hidden = false;
  $("loadDetails").hidden = true;
  $("logText").textContent = log.slice(-60).join("\n");
};
// In-game details panel, so problems after start-up (like a black screen) can be seen.
let logTimer = 0;
$("showLog").onclick = () => {
  $("playLog").hidden = false;
  const fill = () => {
    $("playLogText").textContent = log.slice(-80).join("\n") + `\n\n[${((performance.now() - pageStart) / 1000).toFixed(0)}s now]`;
    $("playLogText").scrollTop = $("playLogText").scrollHeight;
  };
  fill();
  clearInterval(logTimer);
  logTimer = window.setInterval(fill, 1000);
};
$("closeLog").onclick = () => {
  $("playLog").hidden = true;
  clearInterval(logTimer);
};
$("copyLog2").onclick = () => $("copyLog").click();
$("copyLog").onclick = async () => {
  const text = [`FanDex ${navigator.userAgent}`, `isolated=${crossOriginIsolated} threads=${typeof SharedArrayBuffer !== "undefined"}`, ...log].join("\n");
  await navigator.clipboard.writeText(text).catch(() => undefined);
  $("copyLog").textContent = "Copied";
};
// Player reports: sent to the FanDex report relay, which files them as GitHub
// issues for the developer. Its address is kept in report-endpoint.txt.
let reportTrigger = "menu";
let afterReport: (() => void) | null = null;
const reportText = () =>
  [`FanDex web player ${BUILD}`, navigator.userAgent, `isolated=${crossOriginIsolated} threads=${typeof SharedArrayBuffer !== "undefined"}`, ...log].join("\n");
const openReport = (intro: string | null, trigger = "menu", then: (() => void) | null = null) => {
  reportTrigger = trigger;
  afterReport = then;
  $("reportTitle").textContent = intro ? "Send this to the developer?" : "Send a report";
  $("reportIntro").textContent = intro ?? "";
  $("reportIntro").hidden = !intro;
  $("reportState").textContent = "";
  ($("reportSend") as HTMLButtonElement).disabled = false;
  const d = $("reportDlg") as HTMLDialogElement;
  if (!d.open) d.showModal();
};
($("reportDlg") as HTMLDialogElement).addEventListener("close", () => {
  const t = afterReport;
  afterReport = null;
  t?.();
});
$("reportBtn").onclick = () => openReport(null);
$("reportBtn2").onclick = () => openReport(null);
$("reportSend").onclick = async () => {
  const btn = $("reportSend") as HTMLButtonElement;
  btn.disabled = true;
  $("reportState").textContent = "Sending…";
  const mem = (navigator as Navigator & { deviceMemory?: number }).deviceMemory;
  const details = [
    `Browser: ${navigator.userAgent}`,
    `Processor cores: ${navigator.hardwareConcurrency || "?"}${mem ? `, memory about ${mem} GB` : ""}`,
    `Screen: ${screen.width}x${screen.height}`,
  ].join("\n");
  const uaData = (navigator as Navigator & { userAgentData?: { platform?: string; mobile?: boolean } }).userAgentData;
  const device = uaData?.platform ? `${uaData.platform}${uaData.mobile ? " (phone)" : ""}` : (navigator.platform || "Browser");
  let ok = false;
  try {
    const url = (await (await fetch("./report-endpoint.txt", { cache: "no-store" })).text()).trim().split("\n").find((l) => l.startsWith("https://"));
    if (url) {
      const r = await fetch(url, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          app: "FanDex", kind: "report", where: "web", version: String(BUILD), device,
          game: current?.title ?? "(no game)", text: ($("reportText") as HTMLTextAreaElement).value.trim(),
          details, log: ($("reportLog") as HTMLInputElement).checked ? reportText() : "", trigger: reportTrigger,
        }),
      });
      ok = r.ok;
    }
  } catch { ok = false; }
  if (ok) {
    $("reportState").textContent = "Sent. Thank you!";
    ($("reportText") as HTMLTextAreaElement).value = "";
    setTimeout(() => ($("reportDlg") as HTMLDialogElement).close(), 1200);
  } else {
    btn.disabled = false;
    await navigator.clipboard.writeText(reportText()).catch(() => undefined);
    $("reportState").textContent = "Couldn't send. The details were copied instead, so you can paste them somewhere.";
  }
};
const cached = async (name: string) => {
  // Engine threads are started from this file, and Chrome won't start a thread from
  // a script that isn't labelled as JavaScript, so keep the right type on it.
  const type = name.endsWith(".js") ? "text/javascript" : name.endsWith(".wasm") ? "application/wasm" : "application/octet-stream";
  const cache = await caches.open("fandex-engine-2-" + BUILD).catch(() => null);
  const url = ENGINE + name;
  const hit = await cache?.match(url);
  if (hit) return new Blob([await hit.arrayBuffer()], { type });
  const res = await fetch(url);
  if (!res.ok || !res.body) throw new Error("Could not download " + name);
  // A compressed download reports its compressed size, so only trust plain ones.
  const total = res.headers.get("content-encoding") ? 0 : Number(res.headers.get("content-length")) || 0;
  const reader = res.body.getReader();
  const parts: Uint8Array[] = [];
  let got = 0;
  for (;;) {
    const { value, done } = await reader.read();
    if (done) break;
    parts.push(value);
    got += value.length;
    $("loadText").textContent = `Downloading the game engine: ${fmtSize(got)}${total && total >= got ? " of " + fmtSize(total) : ""}`;
  }
  addLog(`downloaded ${name}: ${fmtSize(got)}`);
  const blob = new Blob(parts as BlobPart[], { type });
  await cache?.put(url, new Response(blob, { headers: { "content-type": type } })).catch(() => undefined);
  // Drop engine files from older builds.
  for (const k of await caches.keys()) if (k.startsWith("fandex-engine-") && k !== "fandex-engine-2-" + BUILD) caches.delete(k);
  return blob;
};


// The RPG Maker XP run time package lives in the engine's system folder.
// The compatibility script goes into the engine's Preload folder at every launch,
// with this game's screen mode filled in (game scripts run sandboxed and can't
// see anything else the page sets).
const preloadOption = (file: string) => "mkxp-z_preload-" + [...new TextEncoder().encode(file)].map((b) => b.toString(16).padStart(2, "0")).join("");
const writePreload = async (screen: Screen) => {
  const dir = await opfsDir("system/mkxp-z/Scripts/Preload");
  const w = await (await dir.getFileHandle("fandex.rb", { create: true })).createWritable();
  await w.write(fandexRb.replace("%FANDEX_SCREEN%", screen));
  await w.close();
};

const ensureRtp = async () => {
  const dir = await opfsDir("system/mkxp-z/RTP");
  const blob = await cached("Standard.mkxpz");
  try {
    if ((await (await dir.getFileHandle("Standard.mkxpz")).getFile()).size === blob.size) return;
  } catch {
    /* not there yet */
  }
  const w = await (await dir.getFileHandle("Standard.mkxpz", { create: true })).createWritable();
  await w.write(blob);
  await w.close();
};

// ---- On-screen controls --------------------------------------------------------
type Press = (button: string, down: boolean) => void;
const setupTouch = (press: Press) => {
  const touch = matchMedia("(pointer: coarse)").matches || navigator.maxTouchPoints > 0;
  if (!touch) return;
  $("pad").hidden = false;
  // D-pad: slide your thumb between directions, diagonals included.
  const dpad = $("dpad");
  const held = new Set<string>();
  const mark = (dirs: string[]) => {
    for (const d of ["up", "down", "left", "right"]) {
      const on = dirs.includes(d);
      if (on !== held.has(d)) {
        press(d, on);
        on ? held.add(d) : held.delete(d);
      }
      dpad.querySelector("." + d[0])!.classList.toggle("on", on);
    }
  };
  const fromPoint = (e: PointerEvent) => {
    const r = dpad.getBoundingClientRect();
    const x = e.clientX - (r.left + r.width / 2);
    const y = e.clientY - (r.top + r.height / 2);
    if (Math.hypot(x, y) < r.width * 0.12) return [];
    const a = (Math.atan2(y, x) * 180) / Math.PI; // -180..180, 0 = right
    const dirs: string[] = [];
    if (a > -67.5 && a < 67.5) dirs.push("right");
    if (a > 112.5 || a < -112.5) dirs.push("left");
    if (a > 22.5 && a < 157.5) dirs.push("down");
    if (a < -22.5 && a > -157.5) dirs.push("up");
    return dirs;
  };
  dpad.addEventListener("pointerdown", (e) => {
    dpad.setPointerCapture(e.pointerId);
    mark(fromPoint(e));
  });
  dpad.addEventListener("pointermove", (e) => {
    if (dpad.hasPointerCapture(e.pointerId)) mark(fromPoint(e));
  });
  for (const ev of ["pointerup", "pointercancel"]) dpad.addEventListener(ev, () => mark([]));
  for (const b of document.querySelectorAll<HTMLButtonElement>(".fb")) {
    const btn = b.dataset.b!;
    b.addEventListener("pointerdown", (e) => {
      e.preventDefault();
      b.setPointerCapture(e.pointerId);
      b.classList.add("on");
      press(btn, true);
      navigator.vibrate?.(8);
    });
    for (const ev of ["pointerup", "pointercancel"])
      b.addEventListener(ev, () => {
        b.classList.remove("on");
        press(btn, false);
      });
  }
  document.addEventListener("contextmenu", (e) => e.preventDefault());
};

// ---- Playing -----------------------------------------------------------------
// ---- Screen shape while playing --------------------------------------------------
let current: MyGame | null = null;
let engine: { resize: (s: { width: number; height: number }) => void } | null = null;
const fitScreen = () => {
  if (!current || $("stage").hidden) return;
  // The canvas fills the play area (CSS). The engine measures it itself, sets
  // its drawing size to match and centres the game in its own shape, so FanDex
  // doesn't size the canvas (doing both made them fight and the picture drifted).
  const cv = (engine as unknown as { getCanvas?: () => HTMLCanvasElement } | null)?.getCanvas?.() ?? document.querySelector<HTMLCanvasElement>(".stage canvas");
  if (!cv) return;
  cv.style.removeProperty("width");
  cv.style.removeProperty("height");
  $("stage").style.setProperty("--gsize", `${current.size ?? 100}%`);
  markScreenMenu();
};
const markScreenMenu = () => {
  document.querySelectorAll<HTMLButtonElement>("#screenMenu [data-mode]").forEach((b) => b.setAttribute("aria-checked", String(b.dataset.mode === current?.screen)));
  document.querySelectorAll<HTMLButtonElement>("#screenMenu [data-size]").forEach((b) => b.setAttribute("aria-checked", String(Number(b.dataset.size) === (current?.size ?? 100))));
};
for (const b of document.querySelectorAll<HTMLButtonElement>("#screenMenu [data-size]"))
  b.onclick = () => {
    if (!current) return;
    current.size = Number(b.dataset.size);
    save(games);
    fitScreen();
    // The engine measures the canvas on resize, so tell it the size changed.
    setTimeout(() => dispatchEvent(new Event("resize")), 30);
  };
$("smClose").onclick = () => { $("screenMenu").hidden = true; };
$("keysBtn").onclick = () => {
  const m = $("keysMenu");
  m.hidden = !m.hidden;
  $("screenMenu").hidden = true;
  const binds = current?.binds ?? [];
  const rows = $("keysExtraRows");
  rows.innerHTML = binds.map((b) => `<div><span class="kk"><kbd>${escapeHtml(b.kb ? b.kb.replace(/^(Key|Digit)/, "") : keyBySdl.get(b.sdl)?.label ?? "?")}</kbd></span>${escapeHtml(bindLabel(b))}</div>`).join("");
  $("keysExtra").hidden = binds.length === 0;
};
$("keysClose").onclick = () => { $("keysMenu").hidden = true; };
addEventListener("resize", () => fitScreen());
// Keys only reach the game while its canvas has focus, so clicking the black
// bars (or anywhere in the play area that isn't a FanDex button) keeps it focused.
const focusGame = () => {
  const cv = (engine as unknown as { getCanvas?: () => HTMLCanvasElement } | null)?.getCanvas?.() ?? document.querySelector<HTMLCanvasElement>(".stage canvas");
  if (!cv) return;
  if (!cv.hasAttribute("tabindex")) cv.tabIndex = 0;
  cv.focus({ preventScroll: true });
};
$("stage").addEventListener("pointerdown", (e) => {
  const t = e.target as HTMLElement;
  if (t.closest("button, select, input, .smenu, .playlog, .pad")) return;
  e.preventDefault();
  focusGame();
});
$("stage").addEventListener("pointerup", (e) => {
  if (!(e.target as HTMLElement).closest("button, select, input, .smenu, .playlog, .pad")) setTimeout(focusGame, 0);
});
// After using a FanDex button or menu, hand the keys back to the game.
document.addEventListener("click", (e) => {
  const t = e.target as HTMLElement;
  if (!$("stage").hidden && t.closest(".hud button, .smenu button, #closeLog")) setTimeout(focusGame, 0);
});
document.addEventListener("fullscreenchange", () => setTimeout(fitScreen, 50));
$("screenBtn").onclick = () => {
  $("screenMenu").hidden = !$("screenMenu").hidden;
  $("keysMenu").hidden = true;
  markScreenMenu();
};
for (const b of document.querySelectorAll<HTMLButtonElement>("#screenMenu [data-mode]"))
  b.onclick = () => {
    if (!current) return;
    const mode = b.dataset.mode as Screen;
    // Widescreen changes the game itself, and stretch/shape is set when the engine starts.
    const needsRestart = mode !== current.screen;
    current.screen = mode;
    save(games);
    $("screenMenu").hidden = true;
    if (needsRestart) {
      // Widescreen changes the game itself, so restart it in the new mode.
      sessionStorage.setItem("fandex-autoplay", current.id);
      location.href = "./play.html";
      return;
    }
    fitScreen();
  };

const play = async (g: MyGame) => {
  const there = await opfsDir("games", false).then((d) => d.getFileHandle(g.id + ".mkxpz")).then(() => true, () => false);
  if (!there) {
    missing.add(g.id);
    render();
    notice(`<b>${escapeHtml(g.title)}</b>'s game file is no longer in this browser. Add it again with <b>Add game folder</b> or <b>Add .zip or .rar</b>; your saves are kept.`, true);
    return;
  }
  current = g;
  g.played = Date.now();
  save(games);
  $("library").hidden = true;
  document.querySelector<HTMLElement>(".bar")!.hidden = true;
  $("stage").hidden = false;
  try {
    loadText("Loading the game engine");
    const [js, wasm] = await Promise.all([cached("mkxp-z_libretro.js"), cached("mkxp-z_libretro.wasm"), ensureRtp(), writePreload(g.screen)]);
    await opfsDir("saves/" + g.id);
    await opfsDir("states/" + g.id);
    // Old-Ruby compatibility suits old games (they ship RPG Maker's own RGSS
    // runtime) and breaks modern ones made for this engine (they ship its Ruby).
    // Decide from the game's own files.
    if ((g.cfgv ?? 0) < 2) {
      try {
        const fh = await (await opfsDir("games")).getFileHandle(g.id + ".mkxpz");
        let verdict = "no change needed";
        const changed = await fixPackageConfig(fh, (c, names) => {
          const base = names.map((n) => n.split("/").pop()!.toLowerCase());
          const oldGame = base.some((n) => /^rgss\d.*\.dll$/.test(n));
          const modern = !oldGame && base.some((n) => /ruby\d+.*\.dll$/.test(n));
          const want = modern ? 0 : 2;
          if (c.syntaxTransform === want) return false;
          // Only override FanDex's own default (2) or a missing value; a value a
          // developer chose is kept.
          if (c.syntaxTransform !== undefined && c.syntaxTransform !== 2) return false;
          if (!modern && !oldGame && c.syntaxTransform !== undefined) return false;
          c.syntaxTransform = want;
          verdict = modern ? "modern game, old-Ruby compatibility off" : "old game, old-Ruby compatibility on";
          return true;
        });
        addLog("settings: " + (changed ? verdict : "no change needed"));
      } catch (e) {
        addLog("settings: could not update (" + String(e) + ")");
      }
      g.cfgv = 2;
      save(games);
    }
    // "Sync to refresh rate" paces a game to the monitor, which the browser
    // can't tell the engine: games with it on (Decay, Unchained) ran with no
    // speed limit after New Game, at 2000+ frames a second, on a black screen.
    // Games keep their own speed (usually 60 or 40) instead.
    if ((g.cfgv ?? 0) < 3) {
      try {
        const fh = await (await opfsDir("games")).getFileHandle(g.id + ".mkxpz");
        const changed = await fixPackageConfig(fh, (c) => {
          if (c.syncToRefreshrate !== true) return false;
          c.syncToRefreshrate = false;
          return true;
        });
        addLog("settings: " + (changed ? "sync to refresh rate off (the game keeps its own speed)" : "refresh rate: no change needed"));
      } catch (e) {
        addLog("settings: could not update (" + String(e) + ")");
      }
      g.cfgv = 3;
      save(games);
    }
    // Check the game's stored package is really there before starting the engine.
    let stored = -1;
    try {
      stored = (await (await (await opfsDir("games")).getFileHandle(g.id + ".mkxpz")).getFile()).size;
    } catch (e) {
      addLog("package: missing (" + String(e) + ")");
    }
    if (stored <= 0) {
      loadText("This game's files are no longer saved in this browser (browser storage may have been cleared). Remove it from My games and add it again; your saves are kept separately.");
      $("loading").querySelector(".spin")?.remove();
      return;
    }
    addLog(`package: ${fmtSize(stored)} stored`);
    addLog(`game ${g.id} ${fmtSize(g.bytes)} screen=${g.screen} isolated=${crossOriginIsolated}`);
    // The engine needs the browser's isolated mode (for threads). The helper script
    // turns it on with one reload; if it still isn't on, say so instead of hanging.
    if (!crossOriginIsolated) {
      if (sessionStorage.getItem("fandex-coi-retry") !== "1") {
        sessionStorage.setItem("fandex-coi-retry", "1");
        location.reload();
        return;
      }
      loadText("This browser didn't switch on the mode games need. Close this tab and open FanDex again. Private or incognito windows don't work.");
      $("loading").querySelector(".spin")?.remove();
      return;
    }
    sessionStorage.removeItem("fandex-coi-retry");
    loadText("Starting " + g.title);
    const binds = g.binds ?? [];
    let fireKey: Fire | null = null;
    startBindings(binds, () => fireKey);
    const nostalgist = await Nostalgist.prepare({
      core: { name: "mkxp-z", js, wasm },
      element: $<HTMLCanvasElement>("screen"),
      emscriptenModule: {
        // The engine's "fullscreen" mode is what makes it use the whole canvas and
        // centre the game; in window mode it forces its own fixed size. Run it in
        // that mode, and tell it the page handles real fullscreen itself.
        fullscreenEnter: () => undefined,
        fullscreenExit: () => undefined,
        print: (t: string) => addLog(t),
        printErr: (t: string) => addLog(t),
        preRun: [
          (module: { ENV: Record<string, string>; arguments?: string[] }) => {
            addLog("engine: setting up");
            module.ENV.OPFS_MOUNT = PERSIST; // the browser's private storage
            module.arguments = [...(module.arguments ?? []), `${PERSIST}/games/${g.id}.mkxpz`];
          },
        ],
      },
      // Keep the engine's own messages for the start-up log.
      retroarchConfig: {
        log_verbosity: true,
        frontend_log_level: 1,
        libretro_log_level: 1,
        savefile_directory: `${PERSIST}/saves/${g.id}`,
        savestate_directory: `${PERSIST}/states/${g.id}`,
        system_directory: `${PERSIST}/system`,
        // Screen: 22 = the game's own shape (centred, follows the game when it
        // changes size), 24 = fill the whole screen.
        aspect_ratio_index: g.screen === "stretch" ? 24 : 22,
        video_fullscreen: true,
        video_smooth: g.smooth,
        video_scale_integer: false,
        input_toggle_fast_forward: "tilde", // the ` key, which games rarely use
        // RetroArch's own menu is never useful here, so keep it closed.
        input_menu_toggle: "nul",
        input_menu_toggle_gamepad_combo: 0,
        input_save_state: "nul", // S button on screen; F-keys belong to the game
        input_load_state: "nul", // L button on screen
        input_player1_a: "c",
        input_player1_b: "x",
        input_player1_x: "z",
        input_player1_y: "a",
        input_player1_l3: "s",
        input_player1_r3: "d",
        input_player1_l: "q",
        input_player1_r: "w",
        input_player1_start: "enter",
        input_player1_select: "rshift",
        input_autodetect_enable: true,
        // Shift and Ctrl reach the game's A-run and Ctrl buttons like on PC.
        input_player1_r2: "shift",
        input_player1_l2: "ctrl",
        // F5–F9 are RGSS buttons of their own; route them through player 2's pad
        // (see the core options below) so keys, controllers and screens can press them.
        input_player2_b: "f5",
        input_player2_y: "f6",
        input_player2_select: "f7",
        input_player2_start: "f8",
        input_player2_a: "f9",
        // Turn off RetroArch shortcuts that would steal keys games use.
        input_reset: "nul",
        input_pause_toggle: "nul",
        input_exit_emulator: "nul",
        input_frame_advance: "nul",
        input_hold_fast_forward: "nul",
        input_slowmotion: "nul",
        input_hold_slowmotion: "nul",
        input_rewind: "nul",
        input_state_slot_increase: "nul",
        input_state_slot_decrease: "nul",
        input_screenshot: "nul",
        input_audio_mute: "nul",
        input_grab_mouse_toggle: "nul",
        input_toggle_fullscreen: "nul",
        input_shader_next: "nul",
        input_shader_prev: "nul",
        input_movie_record_toggle: "nul",
        input_netplay_game_watch: "nul",
        input_cheat_index_plus: "nul",
        input_cheat_index_minus: "nul",
        input_cheat_toggle: "nul",
        input_volume_up: "nul",
        input_volume_down: "nul",
        input_game_focus_toggle: "nul",
        input_ai_service: "nul",
        input_osk_toggle: "nul",
        input_fps_toggle: "nul",
        input_send_debug_info: "nul",
        input_disk_eject_toggle: "nul",
        input_disk_next: "nul",
        input_disk_prev: "nul",
      },
      retroarchCoreConfig: {
        "mkxp-z_saveStateSize": "256",
        "mkxp-z_frameSkip": g.perf ? "enabled" : "disabled",
        "mkxp-z_threadedAudio": "enabled",
        // Scripts in the engine's Preload folder only run when switched on by name
        // (mkxp-z_preload- + the file name in hex). This turns on fandex.rb.
        [preloadOption("fandex.rb")]: "enabled",
        // Input::F5–F9 (RGSS button codes 25–29) <- player 2 pad buttons b, y, select, start, a.
        "mkxp-z_button-25": "joypad-0-1",
        "mkxp-z_button-26": "joypad-1-1",
        "mkxp-z_button-27": "joypad-2-1",
        "mkxp-z_button-28": "joypad-3-1",
        "mkxp-z_button-29": "joypad-8-1",
        ...bindingConfig(binds),
      },
    } as Parameters<typeof Nostalgist.prepare>[0]);
    const press: Press = (button, down) => (down ? nostalgist.pressDown({ button }) : nostalgist.pressUp({ button }));
    // Press a key for the game, the same way Nostalgist presses its own buttons.
    fireKey = (code, down) => {
      const { JSEvents } = nostalgist.getEmscripten();
      for (const h of JSEvents.eventHandlers as { eventTypeString: string; eventListenerFunc: (e: unknown) => void }[])
        if (h.eventTypeString === (down ? "keydown" : "keyup"))
          try {
            h.eventListenerFunc({ code, key: "", target: nostalgist.getCanvas() });
          } catch {
            /* ignore */
          }
    };
    setupTouch(press);
    touchButtons(binds, $("extra"), () => fireKey);
    $("ffwd").onclick = () => {
      nostalgist.sendCommand("FAST_FORWARD");
      const b = $("ffwd");
      b.setAttribute("aria-pressed", String(b.getAttribute("aria-pressed") !== "true"));
    };
    addLog("engine: prepared");
    // Browsers pause a tab's drawing while it isn't shown, and an engine that
    // starts in a hidden tab can stay on a black screen. A long download is
    // often left running in the background, so wait until the tab is shown.
    if (document.hidden) {
      addLog("engine: waiting for this tab to be shown");
      loadText(`${g.title} is ready. It starts as soon as this tab is on screen.`);
      await new Promise<void>((ok) => {
        const seen = () => { if (!document.hidden) { document.removeEventListener("visibilitychange", seen); ok(); } };
        document.addEventListener("visibilitychange", seen);
      });
    }
    loadText("Opening " + g.title);
    await nostalgist.start();
    addLog(`engine: started (tab ${document.visibilityState})`);
    // Big games sometimes stall right after the engine opens their storage,
    // before the engine prints anything (reports #38 and #46, and a later Infinity report); starting
    // again in a fresh page gets past it. Do that once, by itself.
    setTimeout(() => {
      if (heardFromEngine || heardFromGame) return;
      const key = "fandex-restarted-" + g.id;
      if (sessionStorage.getItem(key)) { addLog("watch: engine silent after 25 s (already restarted once)"); return; }
      sessionStorage.setItem(key, "1");
      sessionStorage.setItem("fandex-autoplay", g.id);
      addLog("watch: engine silent after 25 s; starting again");
      loadText(`Starting ${g.title} again…`);
      $("loading").hidden = false;
      setTimeout(() => (location.href = "./play.html"), 400);
    }, 25_000);
    // Some big games never get as far as their scripts in the browser (reports
    // #38, #46: nothing after the engine opened the game). Say so instead of
    // leaving a silent black screen.
    setTimeout(() => {
      if (heardFromGame) return;
      addLog("watch: no word from the game's scripts after 90 s");
      // Over the black screen, where the player is looking (goes away by
      // itself if the game does get going).
      slowShown = true;
      $("loading").hidden = false;
      loadText(
        `${g.title} is taking a long time to open in the browser. Very big games may not open here yet; ` +
          `they play in the FanDex Android app. You can keep waiting, or send a report from the menu so we can look into it.`,
      );
    }, 90_000);
    playing = true;
    engine = nostalgist as unknown as typeof engine;
    focusGame();
    try {
      fitScreen();
    } catch (e) {
      addLog("screen size: " + String(e));
    }
    setTimeout(() => { try { fitScreen(); } catch { /* ignore */ } }, 500);
    $("loading").hidden = true;
  } catch (e) {
    console.error(e);
    $("loadDetails").hidden = false;
    $("loading").querySelector<HTMLElement>(".spin")?.setAttribute("hidden", "");
    loadText("The game couldn't start. Press ✕ to go back, and check that this browser is Chrome, Edge or Firefox.");
  }
};

$("exit").onclick = () => {
  // Saves are written straight to storage, so a reload is a clean exit.
  location.href = "./play.html";
};
$("full").onclick = async () => {
  try {
    if (document.fullscreenElement) await document.exitFullscreen();
    else {
      await $("stage").requestFullscreen();
      await (screen.orientation as ScreenOrientation & { lock?: (o: string) => Promise<void> }).lock?.("landscape").catch(() => undefined);
    }
  } catch {
    /* fullscreen not allowed here */
  }
};

// ---- Play instantly ------------------------------------------------------------
const installInstant = async (it: Instant, replace?: MyGame) => {
  const box = $("packing");
  box.hidden = false;
  $("packTitle").textContent = `Downloading ${it.title}`;
  try {
    const res = await fetch(new URL(it.url, location.href));
    if (!res.ok || !res.body) throw new Error("download failed");
    const total = Number(res.headers.get("content-length")) || it.bytes || 0;
    const reader = res.body.getReader();
    const parts: Uint8Array[] = [];
    let got = 0;
    for (;;) {
      const { value, done } = await reader.read();
      if (done) break;
      parts.push(value);
      got += value.length;
      $("packBar").style.width = total ? (100 * got) / total + "%" : "50%";
      $("packText").textContent = fmtSize(got) + (total ? " of " + fmtSize(total) : "");
    }
    const file = new File(parts as BlobPart[], it.id + ".zip", { type: "application/zip" });
    await add({ zip: file }, { instant: it, replace });
  } catch (e) {
    console.error(e);
    box.hidden = true;
    notice(`Couldn't download ${escapeHtml(it.title)}. Check your connection and try again.`, true);
  }
};

const loadInstant = async () => {
  try {
    instant = (await (await fetch("./instant.json", { cache: "no-cache" })).json()).games ?? [];
  } catch {
    instant = [];
  }
  render();
  void checkMissing();
  const want = new URLSearchParams(location.search).get("get");
  const it = instant.find((i) => i.id === want);
  if (!it || !ready) return;
  history.replaceState(null, "", "./play.html");
  const have = games.find((g) => g.instantId === it.id);
  if (have) {
    if (have.version !== it.version) notice(`An update for <b>${escapeHtml(it.title)}</b> is ready. Press <b>Update to ${escapeHtml(it.version)}</b>.`);
    else notice(`<b>${escapeHtml(it.title)}</b> is already in My games. Press Play.`);
    return;
  }
  notice(`Getting <b>${escapeHtml(it.title)}</b>${it.bytes ? ` (${fmtSize(it.bytes)})` : ""}, shared on FanDex with ${escapeHtml(it.developer ?? "its developer")}'s permission.`);
  installInstant(it);
};

render();
loadInstant();
// Restart straight into a game after switching widescreen on or off.
{
  const auto = sessionStorage.getItem("fandex-autoplay");
  sessionStorage.removeItem("fandex-autoplay");
  const g = auto ? games.find((x) => x.id === auto) : undefined;
  if (g) play(g);
}
