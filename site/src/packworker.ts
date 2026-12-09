// Background worker that packs a game into the browser's private storage.
// Runs off the page's main thread, so the page stays responsive however big the game is.
import { inspect, pack, PackError, type Detected, type Source } from "./packcore";
import fandexRb from "./fandex.rb?raw";
import unrarWasmUrl from "node-unrar-js/dist/js/unrar.wasm?url";

type DirSource = { kind: "dir"; handle: FileSystemDirectoryHandle };
type Msg = { cmd: "inspect"; src: Source | DirSource } | { cmd: "pack"; det: Detected; dest: string };

// The fast file writer workers get (not in TypeScript's page typings).
type SyncHandle = { write(b: Uint8Array, o: { at: number }): number; truncate(n: number): void; flush(): void; close(): void };

const rarWasm = async () => (await fetch(unrarWasmUrl)).arrayBuffer();
const reply = (m: unknown) => (self as unknown as Worker).postMessage(m);

// A folder chosen with the folder picker arrives as one handle; read its files here.
const walk = async (dir: FileSystemDirectoryHandle) => {
  const out: { path: string; file: Blob }[] = [];
  const go = async (d: FileSystemDirectoryHandle, prefix: string) => {
    for await (const [name, h] of d as unknown as AsyncIterable<[string, FileSystemHandle]>) {
      if (h.kind === "file") out.push({ path: prefix + name, file: await (h as FileSystemFileHandle).getFile() });
      else await go(h as FileSystemDirectoryHandle, prefix + name + "/");
    }
  };
  await go(dir, dir.name + "/");
  return out;
};

// The game is sent once (for inspect) and kept here for packing; copying a
// list of thousands of files between threads twice would stall the page.
let src: Source | null = null;

self.onmessage = async (ev: MessageEvent<Msg>) => {
  const m = ev.data;
  try {
    if (m.cmd === "inspect") {
      src = m.src.kind === "dir" ? { kind: "folder", files: await walk(m.src.handle) } : m.src;
      reply({ type: "detected", det: await inspect(src, rarWasm) });
      return;
    }
    if (!src) throw new Error("nothing to pack");
    const dir = await (await navigator.storage.getDirectory()).getDirectoryHandle("games", { create: true });
    const fh = await dir.getFileHandle(m.dest, { create: true });
    // Fast synchronous writes where the browser has them; a normal writer otherwise.
    const sync = await (fh as FileSystemFileHandle & { createSyncAccessHandle?: () => Promise<SyncHandle> }).createSyncAccessHandle?.().catch(() => null);
    let res;
    if (sync) {
      sync.truncate(0);
      let at = 0;
      try {
        res = await pack(src, m.det, (c) => { at += sync.write(c, { at }); }, (p) => reply({ type: "progress", p }), rarWasm, fandexRb);
        sync.flush();
      } finally {
        sync.close();
      }
    } else {
      const w = await fh.createWritable();
      try {
        res = await pack(src, m.det, (c) => w.write(c as Uint8Array<ArrayBuffer>), (p) => reply({ type: "progress", p }), rarWasm, fandexRb);
      } finally {
        await w.close();
      }
    }
    reply({ type: "done", res });
  } catch (e) {
    reply({ type: "error", message: e instanceof PackError ? e.message : String(e), friendly: e instanceof PackError });
  }
};
