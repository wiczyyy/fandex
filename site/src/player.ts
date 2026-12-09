// FanDex browser player: keeps the player's own game copies in this browser
// and runs them with the mkxp-z engine (RetroArch + mkxp-z core, via
// Nostalgist.js). Start-up handling is adapted from
// https://github.com/white-axe/mkxp-z-libretro-emscripten (public domain).
import { Nostalgist } from "nostalgist";
import { unzipSync, zipSync } from "fflate";
import { bindingConfig, openButtons, startBindings, touchButtons, type Bind, type Fire } from "./buttons";
import { scanGame, type ScanResult } from "./scan";
import { keyBySdl } from "./keys";
import { inspectFolder, inspectRar, inspectZip, isRar, packFolder, packRar, packZip, type Detected, type PackProgress } from "./pack";

type Screen = "fit" | "stretch" | "wide";
type MyGame = {
  id: string;
  title: string;
  bytes: number;
  added: number;
  played?: number;
  screen: Screen;
  perf: boolean;
  smooth: boolean;
  instantId?: string; // set for games installed with Play instantly
  version?: string;
  binds?: Bind[]; // the game's extra keys on keyboard, controller and screen
  scan?: ScanResult; // keys found in the game's scripts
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
    el.querySelector<HTMLButtonElement>(".saves")!.onclick = () => backupSaves(g);
    el.querySelector<HTMLButtonElement>(".importSaves")!.onclick = () => importSaves(g);
    const kb = el.querySelector<HTMLButtonElement>(".keys")!;
    kb.textContent = g.binds?.length ? `Buttons (${g.binds.length})` : "Buttons";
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
  if (!g.scan) {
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
  const walk = async (d: FileSystemDirectoryHandle, prefix: string) => {
    for await (const [name, h] of d as unknown as AsyncIterable<[string, FileSystemHandle]>) {
      if (h.kind === "file") existing.set(name.toLowerCase(), prefix + name);
      else await walk(h as FileSystemDirectoryHandle, prefix + name + "/");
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
    const target = path.includes("/") ? path : existing.get(base.toLowerCase()) ?? base;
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

const add = async (source: { files: File[] } | { zip: File }, opts: { replace?: MyGame; instant?: Instant } = {}) => {
  $("notice").hidden = true;
  const box = $("packing");
  const bar = $("packBar");
  const text = $("packText");
  box.hidden = false;
  $("packTitle").textContent = "Checking the files";
  bar.style.width = "0%";
  text.textContent = "";
  try {
    const rar = "zip" in source && isRar(source.zip);
    if (rar && source.zip.size > 1.5e9) {
      box.hidden = true;
      notice("This .rar is too big to open in the browser. Extract it on your computer first (right-click, Extract All), then choose <b>Add game folder</b>.", true);
      return;
    }
    if (rar) $("packTitle").textContent = "Opening the .rar file";
    const det: Detected | null = "files" in source ? inspectFolder(source.files) : rar ? await inspectRar(source.zip) : await inspectZip(source.zip);
    if (!det) {
      box.hidden = true;
      notice("That doesn't look like an RPG Maker game. Choose the folder that has <b>Game.exe</b> and <b>Game.ini</b> in it, or a .zip or .rar of that folder.", true);
      return;
    }
    const guess = ("files" in source ? det.root.replace(/\/$/, "").split("/").pop() : source.zip.name.replace(/\.(zip|rar)$/i, "")) || "My game";
    let id = opts.replace?.id ?? slug(opts.instant?.id ?? guess);
    while (!opts.replace && games.some((g) => g.id === id)) id += "-2";
    const est = await navigator.storage.estimate().catch(() => null);
    if (est?.quota && est.usage !== undefined && est.quota - est.usage < det.bytes * 1.1) {
      box.hidden = true;
      notice(`This game needs about ${fmtSize(det.bytes)} and the browser only has ${fmtSize(est.quota - est.usage)} free. Remove a game or free up space on this device.`, true);
      return;
    }
    await navigator.storage.persist?.().catch(() => false);
    $("packTitle").textContent = `Preparing ${guess} for the browser`;
    const dest = await (await opfsDir("games")).getFileHandle(id + ".mkxpz", { create: true });
    const onP = (p: PackProgress) => {
      bar.style.width = (100 * p.done) / Math.max(1, p.total) + "%";
      text.textContent = `${p.done.toLocaleString()} of ${p.total.toLocaleString()} files`;
    };
    const res = "files" in source ? await packFolder(source.files, det, dest, onP) : rar ? await packRar(source.zip, det, dest, onP) : await packZip(source.zip, det, dest, onP);
    const title = opts.instant?.title || res.title || guess;
    if (opts.replace) {
      // An update: same id, so settings and saves carry over.
      Object.assign(opts.replace, { bytes: det.bytes, version: opts.instant?.version });
    } else {
      games.push({ id, title, bytes: det.bytes, added: Date.now(), screen: "fit", perf: false, smooth: false, instantId: opts.instant?.id, version: opts.instant?.version });
    }
    save(games);
    box.hidden = true;
    const added = games.find((x) => x.id === id)!;
    added.scan = undefined;
    const scan = await ensureScan(added).catch(() => undefined);
    const extra = scan?.keys.length ? ` It uses extra keys (${scan.keys.slice(0, 6).map((k) => keyBySdl.get(k.sdl)?.label).join(", ")}${scan.keys.length > 6 ? "…" : ""}). Press <b>Buttons</b> to put them on a controller or the screen.` : "";
    notice((opts.replace ? `<b>${escapeHtml(title)}</b> is updated to ${escapeHtml(opts.instant?.version ?? "the latest version")}. Your saves are kept.` : `<b>${escapeHtml(title)}</b> is ready. Press Play.`) + extra);
    render();
  } catch (e) {
    console.error(e);
    box.hidden = true;
    notice(
      "Something went wrong while preparing the game. " +
        (/createWritable|not a function/i.test(String(e)) ? "This browser can't save large files yet; try Chrome, Edge or Firefox." : "Try again, or try the .zip option."),
      true,
    );
  }
};

const pickFolder = $<HTMLInputElement>("pickFolder");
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
const loadText = (t: string) => ($("loadText").textContent = t);
const cached = async (name: string) => {
  const cache = await caches.open("fandex-engine-" + BUILD).catch(() => null);
  const url = ENGINE + name;
  const hit = await cache?.match(url);
  if (hit) return hit.blob();
  const res = await fetch(url);
  if (!res.ok || !res.body) throw new Error("Could not download " + name);
  const total = Number(res.headers.get("content-length")) || 0;
  const reader = res.body.getReader();
  const parts: Uint8Array[] = [];
  let got = 0;
  for (;;) {
    const { value, done } = await reader.read();
    if (done) break;
    parts.push(value);
    got += value.length;
    loadText(`Downloading the game engine: ${fmtSize(got)}${total ? " of " + fmtSize(total) : ""}`);
  }
  const blob = new Blob(parts as BlobPart[]);
  await cache?.put(url, new Response(blob)).catch(() => undefined);
  // Drop engine files from older builds.
  for (const k of await caches.keys()) if (k.startsWith("fandex-engine-") && k !== "fandex-engine-" + BUILD) caches.delete(k);
  return blob;
};

// The RPG Maker XP run time package lives in the engine's system folder.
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
const play = async (g: MyGame) => {
  g.played = Date.now();
  save(games);
  $("library").hidden = true;
  document.querySelector<HTMLElement>(".bar")!.hidden = true;
  $("stage").hidden = false;
  try {
    loadText("Loading the game engine");
    const [js, wasm] = await Promise.all([cached("mkxp-z_libretro.js"), cached("mkxp-z_libretro.wasm"), ensureRtp()]);
    await opfsDir("saves/" + g.id);
    await opfsDir("states/" + g.id);
    loadText("Starting " + g.title);
    const binds = g.binds ?? [];
    let fireKey: Fire | null = null;
    startBindings(binds, () => fireKey);
    const nostalgist = await Nostalgist.prepare({
      core: { name: "mkxp-z", js, wasm },
      element: $<HTMLCanvasElement>("screen"),
      emscriptenModule: {
        preRun: [
          (module: { ENV: Record<string, string>; arguments?: string[] }) => {
            module.ENV.OPFS_MOUNT = PERSIST; // the browser's private storage
            module.ENV.FANDEX_SCREEN = g.screen; // read by the FanDex compatibility script
            module.arguments = [...(module.arguments ?? []), `${PERSIST}/games/${g.id}.mkxpz`];
          },
        ],
      },
      retroarchConfig: {
        savefile_directory: `${PERSIST}/saves/${g.id}`,
        savestate_directory: `${PERSIST}/states/${g.id}`,
        system_directory: `${PERSIST}/system`,
        // Screen: 22 = the game's own shape, 24 = fill the whole screen.
        aspect_ratio_index: g.screen === "stretch" ? 24 : 22,
        video_smooth: g.smooth,
        video_scale_integer: false,
        input_toggle_fast_forward: "space",
        input_menu_toggle: "f1",
        input_save_state: "f2",
        input_load_state: "f4",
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
    $("sstate").onclick = () => nostalgist.sendCommand("SAVE_STATE");
    $("lstate").onclick = () => nostalgist.sendCommand("LOAD_STATE");
    await nostalgist.start();
    $("loading").hidden = true;
  } catch (e) {
    console.error(e);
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
