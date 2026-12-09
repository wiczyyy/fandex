// The page's side of the packing worker.
import type { Detected, Progress, Source } from "./packcore";

export type { Detected, Progress, Source };
export class FriendlyError extends Error {}

export const startPacker = () => {
  const w = new Worker(new URL("./packworker.ts", import.meta.url), { type: "module" });
  const call = <T>(msg: unknown, onProgress?: (p: Progress) => void) =>
    new Promise<T>((resolve, reject) => {
      w.onmessage = (ev) => {
        const d = ev.data;
        if (d.type === "progress") onProgress?.(d.p);
        else if (d.type === "error") reject(d.friendly ? new FriendlyError(d.message) : new Error(d.message));
        else resolve(d.type === "detected" ? d.det : d.res);
      };
      w.onerror = (e) => reject(new Error(e.message || "The packing worker stopped."));
      w.postMessage(msg);
    });
  return {
    inspect: (src: Source | { kind: "dir"; handle: FileSystemDirectoryHandle }) => call<Detected | null>({ cmd: "inspect", src }),
    pack: (det: Detected, dest: string, onProgress: (p: Progress) => void) =>
      call<{ title: string | null; hadConfig: boolean }>({ cmd: "pack", det, dest }, onProgress),
    stop: () => w.terminate(),
  };
};
