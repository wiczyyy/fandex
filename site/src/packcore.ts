// The packing work itself, separate from where it runs (a Web Worker in the
// browser, Node in tests). Reads a game from a folder, .zip or .rar and writes
// the uncompressed .mkxpz archive the engine reads.
import { Inflate, Zip, ZipPassThrough } from "fflate";
import { buildConfig, findRoot, whatsInside } from "./pack";

export type Source = { kind: "folder"; files: { path: string; file: Blob }[] } | { kind: "zip"; file: Blob } | { kind: "rar"; file: Blob };
export type Detected = { root: string; hasScripts: boolean; title: string | null; files: number; bytes: number };
export type Progress = { doneBytes: number; totalBytes: number; doneFiles: number; totalFiles: number; current: string };

type Entry = { path: string; size: number; open: () => ReadableStream<Uint8Array> };
type Listed = { path: string; size: number };

export class PackError extends Error {}

// ---- .zip: random access through the central directory ---------------------------
// Works whatever order the files are in, with data descriptors and zip64 too.
type ZipEntry = { name: string; method: number; csize: number; usize: number; local: number; flags: number };

const u16 = (d: DataView, o: number) => d.getUint16(o, true);
const u32 = (d: DataView, o: number) => d.getUint32(o, true);
const u64 = (d: DataView, o: number) => Number(d.getBigUint64(o, true));
const utf8 = new TextDecoder("utf-8", { fatal: true });
let sjis: TextDecoder | null = null;
const decodeName = (b: Uint8Array, flags: number) => {
  if (flags & 0x800) return new TextDecoder().decode(b);
  try {
    return utf8.decode(b);
  } catch {
    // Japanese games are often zipped with Shift-JIS names.
    try {
      sjis ??= new TextDecoder("shift_jis");
      return sjis.decode(b);
    } catch {
      return new TextDecoder("latin1").decode(b);
    }
  }
};

export const readZipDirectory = async (file: Blob): Promise<ZipEntry[]> => {
  const tailLen = Math.min(file.size, 65557);
  const tailStart = file.size - tailLen;
  const tail = new DataView(await file.slice(tailStart).arrayBuffer());
  let e = -1;
  for (let i = tailLen - 22; i >= 0; i--) if (u32(tail, i) === 0x06054b50) { e = i; break; }
  if (e < 0) throw new PackError("This .zip looks damaged or isn't finished downloading.");
  let count = u16(tail, e + 10);
  let cdSize = u32(tail, e + 12);
  let cdOff = u32(tail, e + 16);
  if (count === 0xffff || cdSize === 0xffffffff || cdOff === 0xffffffff) {
    // zip64: the locator sits just before the end record.
    const loc = e - 20;
    if (loc >= 0 && u32(tail, loc) === 0x07064b50) {
      const recOff = u64(tail, loc + 8);
      const rec = new DataView(await file.slice(recOff, recOff + 56).arrayBuffer());
      if (u32(rec, 0) === 0x06064b50) {
        count = u64(rec, 32);
        cdSize = u64(rec, 40);
        cdOff = u64(rec, 48);
      }
    }
  }
  const cd = new DataView(await file.slice(cdOff, cdOff + cdSize).arrayBuffer());
  const out: ZipEntry[] = [];
  for (let p = 0, n = 0; n < count && p + 46 <= cd.byteLength; n++) {
    if (u32(cd, p) !== 0x02014b50) break;
    const flags = u16(cd, p + 8);
    const method = u16(cd, p + 10);
    let csize = u32(cd, p + 20);
    let usize = u32(cd, p + 24);
    const nameLen = u16(cd, p + 28);
    const extraLen = u16(cd, p + 30);
    const commentLen = u16(cd, p + 32);
    let local = u32(cd, p + 42);
    const name = decodeName(new Uint8Array(cd.buffer, cd.byteOffset + p + 46, nameLen), flags).replace(/\\/g, "/");
    // zip64 sizes and offset live in extra field 0x0001.
    let x = p + 46 + nameLen;
    const xEnd = x + extraLen;
    while (x + 4 <= xEnd) {
      const id = u16(cd, x);
      const len = u16(cd, x + 2);
      if (id === 1) {
        let q = x + 4;
        if (usize === 0xffffffff) { usize = u64(cd, q); q += 8; }
        if (csize === 0xffffffff) { csize = u64(cd, q); q += 8; }
        if (local === 0xffffffff) { local = u64(cd, q); }
      }
      x += 4 + len;
    }
    out.push({ name, method, csize, usize, local, flags });
    p = xEnd + commentLen;
  }
  return out;
};

const zipStream = (file: Blob, z: ZipEntry): ReadableStream<Uint8Array> => {
  if (z.flags & 1) throw new PackError("This .zip has a password. Extract it on your computer first, then choose Add game folder.");
  if (z.method !== 0 && z.method !== 8)
    throw new PackError("This .zip uses a packing method the browser can't open. Extract it on your computer first, then choose Add game folder.");
  let started = false;
  let inner: ReadableStreamDefaultReader<Uint8Array>;
  return new ReadableStream<Uint8Array>({
    async pull(c) {
      if (!started) {
        started = true;
        const lh = new DataView(await file.slice(z.local, z.local + 30).arrayBuffer());
        const start = z.local + 30 + u16(lh, 26) + u16(lh, 28);
        const raw = file.slice(start, start + z.csize).stream() as ReadableStream<Uint8Array>;
        inner = (z.method === 0 ? raw : inflateRaw(raw)).getReader();
      }
      const { value, done } = await inner.read();
      if (done) c.close();
      else c.enqueue(value);
    },
  });
};

// The browser's own decompressor when it has one (fast, native); fflate otherwise.
const inflateRaw = (raw: ReadableStream<Uint8Array>): ReadableStream<Uint8Array> => {
  if (typeof DecompressionStream !== "undefined") {
    try {
      return raw.pipeThrough(new DecompressionStream("deflate-raw") as unknown as ReadableWritablePair<Uint8Array, Uint8Array>);
    } catch {
      /* fall through */
    }
  }
  const reader = raw.getReader();
  return new ReadableStream<Uint8Array>({
    async start(c) {
      const inf = new Inflate((chunk, final) => {
        c.enqueue(chunk);
        if (final) c.close();
      });
      for (;;) {
        const { value, done } = await reader.read();
        if (done) { inf.push(new Uint8Array(0), true); break; }
        inf.push(value);
      }
    },
  });
};

// ---- .rar: unpacked with the unrar library, whole file in memory -----------------
type RarExtractor = Awaited<ReturnType<typeof import("node-unrar-js").createExtractorFromData>>;
let rarCache: { file: Blob; ex: RarExtractor } | null = null;
const openRar = async (file: Blob, wasmBinary: () => Promise<ArrayBuffer>) => {
  if (rarCache?.file === file) return rarCache.ex;
  const { createExtractorFromData } = await import("node-unrar-js");
  const ex = await createExtractorFromData({ data: await file.arrayBuffer(), wasmBinary: await wasmBinary() });
  rarCache = { file, ex };
  return ex;
};

// ---- Inspecting ---------------------------------------------------------------------
const detect = (list: Listed[]): Detected | null => {
  const root = findRoot(list.map((l) => l.path));
  if (root === null) throw new PackError("That doesn't look like an RPG Maker game. " + whatsInside(list.map((l) => l.path)));
  const inRoot = list.filter((l) => l.path.startsWith(root) && !l.path.endsWith("/"));
  return {
    root,
    hasScripts: list.some((l) => /data\/scripts\.(rxdata|rvdata2?)$/i.test(l.path)),
    title: null,
    files: inRoot.length,
    bytes: inRoot.reduce((s, l) => s + l.size, 0),
  };
};

export const inspect = async (src: Source, rarWasm: () => Promise<ArrayBuffer>): Promise<Detected | null> => {
  if (src.kind === "folder") return detect(src.files.map((f) => ({ path: f.path, size: f.file.size })));
  if (src.kind === "zip") return detect((await readZipDirectory(src.file)).map((z) => ({ path: z.name, size: z.usize })));
  const ex = await openRar(src.file, rarWasm);
  return detect([...ex.getFileList().fileHeaders].filter((h) => !h.flags.directory).map((h) => ({ path: h.name.replace(/\\/g, "/"), size: h.unpSize })));
};

const streamOf = (data: Uint8Array) =>
  new ReadableStream<Uint8Array>({
    start(c) {
      c.enqueue(data);
      c.close();
    },
  });

async function* entriesOf(src: Source, det: Detected, rarWasm: () => Promise<ArrayBuffer>): AsyncIterable<Entry> {
  if (src.kind === "folder") {
    for (const { path: p, file: f } of src.files) {
      if (p.startsWith(det.root) && p.length > det.root.length) yield { path: p.slice(det.root.length), size: f.size, open: () => f.stream() as ReadableStream<Uint8Array> };
    }
  } else if (src.kind === "zip") {
    for (const z of await readZipDirectory(src.file)) {
      if (z.name.endsWith("/") || !z.name.startsWith(det.root)) continue;
      yield { path: z.name.slice(det.root.length), size: z.usize, open: () => zipStream(src.file, z) };
    }
  } else {
    const ex = await openRar(src.file, rarWasm);
    for (const f of ex.extract().files) {
      const name = f.fileHeader.name.replace(/\\/g, "/");
      if (f.fileHeader.flags.directory || !name.startsWith(det.root) || !f.extraction) continue;
      const data = f.extraction;
      yield { path: name.slice(det.root.length), size: data.length, open: () => streamOf(data) };
    }
    rarCache = null;
  }
}

// ---- Writing ------------------------------------------------------------------------
const enc = new TextEncoder();

export const pack = async (
  src: Source,
  det: Detected,
  write: (chunk: Uint8Array) => void | Promise<void>,
  onProgress: (p: Progress) => void,
  rarWasm: () => Promise<ArrayBuffer>,
) => {
  const zip = new Zip();
  const pending: Uint8Array[] = [];
  let failed: unknown = null;
  zip.ondata = (err, chunk) => {
    if (err) failed = err;
    else pending.push(chunk);
  };
  const flush = async () => {
    while (pending.length) await write(pending.shift()!);
    if (failed) throw failed;
  };

  const prog: Progress = { doneBytes: 0, totalBytes: det.bytes, doneFiles: 0, totalFiles: det.files, current: "" };
  let last = 0;
  const tick = (force = false) => {
    const now = Date.now();
    if (force || now - last > 150) {
      last = now;
      onProgress({ ...prog });
    }
  };

  let mkxpJson: string | null = null;
  let gameIni: string | null = null;
  const dec = new TextDecoder();
  for await (const e of entriesOf(src, det, rarWasm)) {
    const low = e.path.toLowerCase();
    prog.current = e.path;
    tick(true);
    if (low === "mkxp.json") {
      mkxpJson = await new Response(e.open()).text();
      prog.doneFiles++;
      prog.doneBytes += e.size;
      continue;
    }
    const z = new ZipPassThrough(e.path);
    zip.add(z);
    const keep = low === "game.ini" ? ([] as Uint8Array[]) : null;
    const r = e.open().getReader();
    for (;;) {
      const { value, done } = await r.read();
      if (done) break;
      keep?.push(value);
      z.push(value);
      prog.doneBytes += value.length;
      await flush();
      tick();
    }
    z.push(new Uint8Array(0), true);
    await flush();
    if (keep) gameIni = dec.decode(await new Blob(keep as BlobPart[]).arrayBuffer());
    prog.doneFiles++;
  }
  for (const [path, data] of [
    ["mkxp.json", enc.encode(buildConfig(mkxpJson))],
  ] as const) {
    const z = new ZipPassThrough(path);
    zip.add(z);
    z.push(data, true);
  }
  zip.end();
  await flush();
  prog.current = "";
  tick(true);
  const title = gameIni ? (/^\s*Title\s*=\s*(.+?)\s*$/im.exec(gameIni)?.[1] ?? null) : null;
  return { title, hadConfig: mkxpJson !== null };
};
