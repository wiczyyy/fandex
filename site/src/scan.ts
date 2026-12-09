// Finds the keyboard keys a game's own scripts listen for, so the player can offer
// them on controllers and phones. Reads Data/Scripts.rxdata (and Essentials'
// Data/PluginScripts.rxdata) out of the packed game, decodes Ruby's Marshal format,
// unpacks each script and looks for key checks.
import { unzlibSync } from "fflate";
import { keyBySym, RGSS_F, sdlFromVk } from "./keys";

export const SCAN_VERSION = 2;
export type ScanResult = {
  v?: number;
  keys: { sdl: number; where: string[] }[]; // keys the game reads, with the scripts that read them
  controlsMenu: boolean; // the game has its own controls / key settings screen
  scripts: number;
};

// ---- Reading files out of an uncompressed zip without loading all of it ----------
const u16 = (d: DataView, o: number) => d.getUint16(o, true);
const u32 = (d: DataView, o: number) => d.getUint32(o, true);

export const readStored = async (file: Blob, match: RegExp) => {
  const out = new Map<string, Uint8Array>();
  const tailLen = Math.min(file.size, 65557);
  const tail = new DataView(await file.slice(file.size - tailLen).arrayBuffer());
  let eocd = -1;
  for (let i = tailLen - 22; i >= 0; i--) if (u32(tail, i) === 0x06054b50) { eocd = i; break; }
  if (eocd < 0) return out;
  const count = u16(tail, eocd + 10);
  const cdSize = u32(tail, eocd + 12);
  const cdOff = u32(tail, eocd + 16);
  const cd = new DataView(await file.slice(cdOff, cdOff + cdSize).arrayBuffer());
  const dec = new TextDecoder();
  for (let p = 0, n = 0; n < count && p + 46 <= cd.byteLength; n++) {
    if (u32(cd, p) !== 0x02014b50) break;
    const method = u16(cd, p + 10);
    const csize = u32(cd, p + 20);
    const nameLen = u16(cd, p + 28);
    const extraLen = u16(cd, p + 30);
    const commentLen = u16(cd, p + 32);
    const local = u32(cd, p + 42);
    const name = dec.decode(new Uint8Array(cd.buffer, cd.byteOffset + p + 46, nameLen));
    p += 46 + nameLen + extraLen + commentLen;
    if (method !== 0 || !match.test(name)) continue;
    const lh = new DataView(await file.slice(local, local + 30).arrayBuffer());
    const start = local + 30 + u16(lh, 26) + u16(lh, 28);
    out.set(name, new Uint8Array(await file.slice(start, start + csize).arrayBuffer()));
  }
  return out;
};

// ---- A small Ruby Marshal reader (enough for RPG Maker script files) ------------
type RVal = null | boolean | number | string | Uint8Array | RVal[] | { [k: string]: RVal };

export const unmarshal = (b: Uint8Array): RVal => {
  if (b[0] !== 4 || b[1] !== 8) throw new Error("not Marshal 4.8");
  let p = 2;
  const symbols: string[] = [];
  const objects: RVal[] = [];
  const dec = new TextDecoder("latin1");
  const int = (): number => {
    const c = (b[p++] << 24) >> 24;
    if (c === 0) return 0;
    if (c >= 5) return c - 5;
    if (c <= -5) return c + 5;
    let n = 0;
    if (c > 0) {
      for (let i = 0; i < c; i++) n |= b[p++] << (8 * i);
      return n >>> 0;
    }
    for (let i = 0; i < -c; i++) n |= b[p++] << (8 * i);
    return n - 2 ** (8 * -c);
  };
  const bytes = () => {
    const n = int();
    const s = b.subarray(p, p + n);
    p += n;
    return s;
  };
  const sym = (): string => {
    const t = String.fromCharCode(b[p++]);
    if (t === ":") {
      const s = dec.decode(bytes());
      symbols.push(s);
      return s;
    }
    if (t === ";") return symbols[int()];
    throw new Error("expected symbol, got " + t);
  };
  const val = (): RVal => {
    const t = String.fromCharCode(b[p++]);
    switch (t) {
      case "0": return null;
      case "T": return true;
      case "F": return false;
      case "i": return int();
      case ":": p--; return sym();
      case ";": p--; return sym();
      case "@": return objects[int()];
      case '"': { const s = bytes(); objects.push(s); return s; }
      case "f": { const s = dec.decode(bytes()); objects.push(s); return parseFloat(s); }
      case "l": { p++; const n = int(); p += n * 2; objects.push(0); return 0; }
      case "I": { const v = val(); const n = int(); for (let i = 0; i < n; i++) { sym(); val(); } return v; }
      case "[": {
        const a: RVal[] = [];
        objects.push(a);
        const n = int();
        for (let i = 0; i < n; i++) a.push(val());
        return a;
      }
      case "{": case "}": {
        const h: { [k: string]: RVal } = {};
        objects.push(h);
        const n = int();
        for (let i = 0; i < n; i++) { const k = val(); h[String(k)] = val(); }
        if (t === "}") val();
        return h;
      }
      case "o": {
        const o: { [k: string]: RVal } = {};
        objects.push(o);
        sym();
        const n = int();
        for (let i = 0; i < n; i++) { const k = sym(); o[k] = val(); }
        return o;
      }
      case "u": { sym(); const s = bytes(); objects.push(s); return s; }
      case "U": { sym(); const v = val(); objects.push(v); return v; }
      case "e": case "C": sym(); return val();
      case "c": case "m": { const s = bytes(); objects.push(s); return s; }
      case "/": { const s = bytes(); p++; objects.push(s); return s; }
      case "S": {
        const o: { [k: string]: RVal } = {};
        objects.push(o);
        sym();
        const n = int();
        for (let i = 0; i < n; i++) { const k = sym(); o[k] = val(); }
        return o;
      }
      default: throw new Error(`unsupported Marshal type ${t} at ${p - 1}`);
    }
  };
  return val();
};

// Pull every script out of a decoded script file as [name, code].
// RPG Maker: [[id, name, zlib(code)], ...]. Essentials plugins nest the same
// [name, zlib(code)] pairs deeper, so walk the whole structure.
const utf8 = new TextDecoder();
export const scriptsOf = (data: RVal) => {
  const out: [string, string][] = [];
  const walk = (v: RVal) => {
    if (!Array.isArray(v)) return;
    const zi = v.findIndex((x) => x instanceof Uint8Array && x[0] === 0x78);
    if (zi > 0) {
      try {
        const code = utf8.decode(unzlibSync(v[zi] as Uint8Array));
        const nameV = v[zi - 1];
        out.push([nameV instanceof Uint8Array ? utf8.decode(nameV) : String(nameV ?? ""), code]);
        return;
      } catch {
        /* not a script after all */
      }
    }
    for (const x of v) walk(x);
  };
  walk(data);
  return out;
};

// ---- Finding key checks ---------------------------------------------------------
const num = (s: string) => (s.startsWith("0x") || s.startsWith("0X") ? parseInt(s, 16) : parseInt(s, 10));

const STOCK_SCRIPT = /debug|editor|text ?entry|messages|anim|map ?connection|compiler|^input$|main script|switches and variables|scene ?elements|controls ?buttons|^ui[ _]|^\[\[/i;
// Keys that already reach the game from a controller (the engine links them to its
// standard buttons), basic typing keys, and Essentials' own screenshot/debug keys.
// prettier-ignore
const NOT_EXTRA = new Set([
  4, 7, 20, 22, 26, 27, 29, // A D Q S W X Z
  40, 41, 44, 79, 80, 81, 82, // Enter Esc Space and arrows
  224, 225, 226, 228, 229, 230, // Ctrl Shift Alt
  42, 43, 73, 74, 75, 76, 77, 78, // Backspace Tab Insert Home PageUp Delete End PageDown
  65, 66, 69, // F8 screenshot, F9 debug, F12 reset
]);

export const findKeys = (scripts: [string, string][]): ScanResult => {
  const found = new Map<number, Set<string>>();
  const note = (sdl: number, where: string) => {
    if (!sdl) return;
    if (!found.has(sdl)) found.set(sdl, new Set());
    found.get(sdl)!.add(where || "a script");
  };
  let controlsMenu = false;
  for (const [name, code] of scripts) {
    // Essentials' own editors, debug tools, text entry and message code aren't game features.
    if (STOCK_SCRIPT.test(name)) continue;
    if (/set the controls|controls? ?(screen|config|menu)|keybind|key ?config/i.test(name + "\n" + code.slice(0, 4000))) controlsMenu = true;
    const lines = code.split("\n").filter((l) => !/^\s*#/.test(l)).join("\n");
    // mkxp-z: Input.triggerex?(:Q), Input.pressex?(0x51) ...
    for (const m of lines.matchAll(/Input\.(?:trigger|press|repeat|release)ex\?\s*\(?\s*(:[A-Za-z_0-9]+|0[xX][0-9a-fA-F]+|\d+)/g)) {
      const a = m[1];
      note(a.startsWith(":") ? keyBySym.get(a.slice(1).toUpperCase())?.sdl ?? 0 : sdlFromVk(num(a)), name);
    }
    // Win32: GetAsyncKeyState.call(0x51)
    for (const m of lines.matchAll(/(?:GetAsyncKeyState|GetKeyState)\w*\.call\(\s*(0[xX][0-9a-fA-F]+|\d+)\s*\)/g)) note(sdlFromVk(num(m[1])), name);
    // RGSS's F5–F9 buttons
    for (const m of lines.matchAll(/Input::(F[5-9])\b/g)) note(RGSS_F[m[1]], name);
  }
  for (const k of NOT_EXTRA) found.delete(k);
  return {
    v: SCAN_VERSION,
    keys: [...found].map(([sdl, w]) => ({ sdl, where: [...w].slice(0, 3) })).sort((a, b) => a.sdl - b.sdl),
    controlsMenu,
    scripts: scripts.length,
  };
};

export const scanGame = async (archive: Blob): Promise<ScanResult> => {
  const files = await readStored(archive, /(^|\/)data\/(plugin)?scripts\.rxdata$/i);
  const scripts: [string, string][] = [];
  for (const [, bytes] of files) {
    try {
      scripts.push(...scriptsOf(unmarshal(bytes)));
    } catch (e) {
      console.warn("FanDex: couldn't read scripts", e);
    }
  }
  return findKeys(scripts);
};
