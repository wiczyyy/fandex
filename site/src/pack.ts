// Packs a game the player chose (a folder or a .zip) into the uncompressed
// ".mkxpz" archive the mkxp-z engine reads, written straight into the
// browser's private storage (OPFS). Nothing leaves the player's device.
//
// Files are stored uncompressed on purpose: the engine seeks inside the
// archive constantly, and compressed archives cause heavy in-game lag.
import { Unzip, UnzipInflate, Zip, ZipPassThrough } from "fflate";
import fandexRb from "./fandex.rb?raw";
import { createExtractorFromData } from "node-unrar-js";
import unrarWasmUrl from "node-unrar-js/dist/js/unrar.wasm?url";

export type PackProgress = { done: number; total: number; label: string };

type Entry = { path: string; size: number; open: () => ReadableStream<Uint8Array> };

const enc = new TextEncoder();
const SCRIPT_PATH = "FanDex/fandex.rb";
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

const streamOf = (data: Uint8Array) =>
  new ReadableStream<Uint8Array>({
    start(c) {
      c.enqueue(data);
      c.close();
    },
  });

// Work out the folder inside the selection that holds the game
// (the one with Game.ini or Data/Scripts.rxdata).
const findRoot = (paths: string[]) => {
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

export type Detected = { root: string; hasScripts: boolean; title: string | null; files: number; bytes: number };

export const inspectFolder = (files: File[]): Detected | null => {
  const paths = files.map((f) => f.webkitRelativePath || f.name);
  const root = findRoot(paths);
  if (root === null) return null;
  const inRoot = files.filter((_, i) => paths[i].startsWith(root));
  return {
    root,
    hasScripts: paths.some((p) => /data\/scripts\.(rxdata|rvdata2?)$/i.test(p)),
    title: null,
    files: inRoot.length,
    bytes: inRoot.reduce((s, f) => s + f.size, 0),
  };
};

// List the paths inside a zip without unpacking it.
const listZip = async (file: File) => {
  const names: { name: string; size: number }[] = [];
  const un = new Unzip((f) => names.push({ name: f.name, size: f.originalSize ?? 0 }));
  const reader = file.stream().getReader();
  for (;;) {
    const { value, done } = await reader.read();
    if (done) {
      un.push(new Uint8Array(0), true);
      break;
    }
    un.push(value);
  }
  return names;
};

export const inspectZip = async (file: File): Promise<Detected | null> => {
  const names = (await listZip(file)).filter((n) => !n.name.endsWith("/"));
  const root = findRoot(names.map((n) => n.name));
  if (root === null) return null;
  const inRoot = names.filter((n) => n.name.startsWith(root));
  return {
    root,
    hasScripts: names.some((n) => /data\/scripts\.(rxdata|rvdata2?)$/i.test(n.name)),
    title: null,
    files: inRoot.length,
    bytes: inRoot.reduce((s, n) => s + n.size, 0),
  };
};

const readTitle = async (text: string | null) => {
  if (!text) return null;
  const m = /^\s*Title\s*=\s*(.+?)\s*$/im.exec(text);
  return m ? m[1] : null;
};

// Write the archive. `entries` streams each source file; the config and the
// FanDex script are added at the end.
const writeArchive = async (
  dest: FileSystemFileHandle,
  entries: AsyncIterable<Entry>,
  total: number,
  onProgress: (p: PackProgress) => void,
) => {
  const out = await dest.createWritable();
  const zip = new Zip();
  let chain = Promise.resolve();
  let failed: unknown = null;
  let finished!: () => void;
  const allWritten = new Promise<void>((r) => (finished = r));
  zip.ondata = (err, chunk, final) => {
    if (err) failed = err;
    chain = chain.then(() => out.write(chunk as Uint8Array<ArrayBuffer>));
    if (final) chain.then(() => finished());
  };
  let done = 0;
  let mkxpJson: string | null = null;
  let gameIni: string | null = null;
  const dec = new TextDecoder();
  for await (const e of entries) {
    const low = e.path.toLowerCase();
    const keepText = low === "mkxp.json" || low === "game.ini";
    if (low === "mkxp.json") {
      mkxpJson = await new Response(e.open()).text();
      done++;
      continue;
    }
    const z = new ZipPassThrough(e.path);
    zip.add(z);
    const r = e.open().getReader();
    const textParts: Uint8Array[] = [];
    for (;;) {
      const { value, done: end } = await r.read();
      if (end) break;
      if (keepText) textParts.push(value);
      z.push(value);
      await chain;
      if (failed) throw failed;
    }
    z.push(new Uint8Array(0), true);
    if (low === "game.ini") gameIni = dec.decode(await new Blob(textParts as BlobPart[]).arrayBuffer());
    done++;
    if (done % 10 === 0 || done === total) onProgress({ done, total, label: e.path });
  }
  for (const [path, data] of [
    ["mkxp.json", enc.encode(buildConfig(mkxpJson))],
    [SCRIPT_PATH, enc.encode(fandexRb)],
  ] as const) {
    const z = new ZipPassThrough(path);
    zip.add(z);
    z.push(data, true);
  }
  zip.end();
  await allWritten;
  await chain;
  await out.close();
  if (failed) throw failed;
  return { title: await readTitle(gameIni), hadConfig: mkxpJson !== null };
};

export const packFolder = async (
  files: File[],
  det: Detected,
  dest: FileSystemFileHandle,
  onProgress: (p: PackProgress) => void,
) => {
  const list = files.filter((f) => (f.webkitRelativePath || f.name).startsWith(det.root));
  async function* gen(): AsyncIterable<Entry> {
    for (const f of list) {
      const path = (f.webkitRelativePath || f.name).slice(det.root.length);
      if (path) yield { path, size: f.size, open: () => f.stream() };
    }
  }
  return writeArchive(dest, gen(), list.length, onProgress);
};

export const packZip = async (
  file: File,
  det: Detected,
  dest: FileSystemFileHandle,
  onProgress: (p: PackProgress) => void,
) => {
  // Unpack the source zip file by file and feed each into the new archive.
  async function* gen(): AsyncIterable<Entry> {
    const queue: { name: string; chunks: Uint8Array[]; ended: boolean; wake?: () => void }[] = [];
    let inputDone = false;
    let notify = null as (() => void) | null;
    const un = new Unzip((f) => {
      if (f.name.endsWith("/") || !f.name.startsWith(det.root)) return;
      const item: (typeof queue)[number] = { name: f.name.slice(det.root.length), chunks: [], ended: false };
      queue.push(item);
      f.ondata = (err, data, final) => {
        if (err) throw err;
        item.chunks.push(data);
        if (final) item.ended = true;
        item.wake?.();
      };
      f.start();
      notify?.();
    });
    un.register(UnzipInflate);
    const reader = file.stream().getReader();
    // Pump the whole input; entries are buffered one at a time below.
    const pump = (async () => {
      for (;;) {
        const { value, done } = await reader.read();
        if (done) {
          un.push(new Uint8Array(0), true);
          break;
        }
        un.push(value);
        // Hold the input while too much is buffered.
        while (queue.reduce((s, q) => s + q.chunks.length, 0) > 64) await new Promise((r) => setTimeout(r, 5));
      }
      inputDone = true;
      notify?.();
    })();
    for (;;) {
      while (queue.length === 0 && !inputDone) await new Promise<void>((r) => (notify = r));
      const item = queue.shift();
      if (!item) break;
      yield {
        path: item.name,
        size: 0,
        open: () =>
          new ReadableStream<Uint8Array>({
            async pull(c) {
              while (item.chunks.length === 0 && !item.ended) await new Promise<void>((r) => (item.wake = r));
              const next = item.chunks.shift();
              if (next) c.enqueue(next);
              else c.close();
            },
          }),
      };
    }
    await pump;
  }
  return writeArchive(dest, gen(), det.files, onProgress);
};

// ---- .rar support ---------------------------------------------------------------
// Many fan games are shared as .rar. The whole .rar is read into memory, then
// each file is unpacked one at a time straight into the new archive.
const openRar = async (file: File) => {
  const wasmBinary = await (await fetch(unrarWasmUrl)).arrayBuffer();
  const data = await file.arrayBuffer();
  return createExtractorFromData({ data, wasmBinary });
};
const rarName = (n: string) => n.replace(/\\/g, "/");

export const isRar = (file: File) => /\.rar$/i.test(file.name);

export const inspectRar = async (file: File): Promise<Detected | null> => {
  const ex = await openRar(file);
  const heads = [...ex.getFileList().fileHeaders].filter((h) => !h.flags.directory);
  const names = heads.map((h) => rarName(h.name));
  const root = findRoot(names);
  if (root === null) return null;
  const inRoot = heads.filter((h) => rarName(h.name).startsWith(root));
  return {
    root,
    hasScripts: names.some((n) => /data\/scripts\.(rxdata|rvdata2?)$/i.test(n)),
    title: null,
    files: inRoot.length,
    bytes: inRoot.reduce((t, h) => t + h.unpSize, 0),
  };
};

export const packRar = async (
  file: File,
  det: Detected,
  dest: FileSystemFileHandle,
  onProgress: (p: PackProgress) => void,
) => {
  const ex = await openRar(file);
  async function* gen(): AsyncIterable<Entry> {
    const { files } = ex.extract();
    for (const f of files) {
      const name = rarName(f.fileHeader.name);
      if (f.fileHeader.flags.directory || !name.startsWith(det.root) || !f.extraction) continue;
      const data = f.extraction;
      yield { path: name.slice(det.root.length), size: data.length, open: () => streamOf(data) };
    }
  }
  return writeArchive(dest, gen(), det.files, onProgress);
};

export { streamOf };
