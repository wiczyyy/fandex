// Games added before a fix keep the settings file (mkxp.json) that was packed
// with them. This updates that file inside the stored game package in place,
// so the player does not have to add the game again.
//
// The package is an uncompressed zip that FanDex wrote, with mkxp.json as the
// last file. We rewrite that last file and the zip's index after it.

const CRC = (() => {
  const t = new Uint32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    t[n] = c >>> 0;
  }
  return t;
})();
const crc32 = (b: Uint8Array) => {
  let c = 0xffffffff;
  for (let i = 0; i < b.length; i++) c = CRC[(c ^ b[i]) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
};

// Returns true if the package was changed.
export const fixPackageConfig = async (
  handle: FileSystemFileHandle,
  change: (conf: Record<string, unknown>, names: string[]) => boolean,
): Promise<boolean> => {
  const file = await handle.getFile();
  const size = file.size;
  const tailLen = Math.min(size, 65557);
  const tail = new DataView(await file.slice(size - tailLen).arrayBuffer());
  let eocd = -1;
  for (let i = tailLen - 22; i >= 0; i--) if (tail.getUint32(i, true) === 0x06054b50) { eocd = i; break; }
  if (eocd < 0) return false;
  const count = tail.getUint16(eocd + 10, true);
  const cdSize = tail.getUint32(eocd + 12, true);
  const cdOff = tail.getUint32(eocd + 16, true);
  if (count === 0xffff || cdOff === 0xffffffff || cdSize === 0xffffffff) return false; // zip64: leave it
  const cd = new Uint8Array(await file.slice(cdOff, cdOff + cdSize).arrayBuffer());
  const dv = new DataView(cd.buffer);
  const dec = new TextDecoder();
  // Find mkxp.json and the entry stored last.
  let p = 0, target = -1, targetOff = -1, maxOff = -1;
  const names: string[] = [];
  for (let i = 0; i < count; i++) {
    if (dv.getUint32(p, true) !== 0x02014b50) return false;
    const nLen = dv.getUint16(p + 28, true), eLen = dv.getUint16(p + 30, true), cLen = dv.getUint16(p + 32, true);
    const off = dv.getUint32(p + 42, true);
    const name = dec.decode(cd.subarray(p + 46, p + 46 + nLen));
    names.push(name);
    if (off > maxOff) maxOff = off;
    if (name === "mkxp.json") { target = p; targetOff = off; }
    p += 46 + nLen + eLen + cLen;
  }
  if (target < 0 || targetOff !== maxOff) return false;
  if (dv.getUint16(target + 10, true) !== 0) return false; // must be stored, not compressed
  const lh = new DataView(await file.slice(targetOff, targetOff + 30).arrayBuffer());
  if (lh.getUint32(0, true) !== 0x04034b50) return false;
  const lnLen = lh.getUint16(26, true), leLen = lh.getUint16(28, true);
  const dataStart = targetOff + 30 + lnLen + leLen;
  const oldLen = dv.getUint32(target + 20, true);
  let conf: Record<string, unknown>;
  try {
    conf = JSON.parse(await file.slice(dataStart, dataStart + oldLen).text());
  } catch {
    return false;
  }
  if (!change(conf, names)) return false;
  const data = new TextEncoder().encode(JSON.stringify(conf, null, 2));
  const crc = crc32(data);
  const nameBytes = cd.slice(target + 46, target + 46 + dv.getUint16(target + 28, true));
  // New local header: no data descriptor, sizes filled in, no extra field.
  const local = new Uint8Array(30 + nameBytes.length);
  const l = new DataView(local.buffer);
  l.setUint32(0, 0x04034b50, true);
  l.setUint16(4, 20, true);
  l.setUint16(6, dv.getUint16(target + 8, true) & ~0x0008, true);
  l.setUint16(8, 0, true);
  l.setUint32(10, dv.getUint32(target + 12, true), true); // time and date
  l.setUint32(14, crc, true);
  l.setUint32(18, data.length, true);
  l.setUint32(22, data.length, true);
  l.setUint16(26, nameBytes.length, true);
  l.setUint16(28, 0, true);
  local.set(nameBytes, 30);
  // Updated index entry.
  dv.setUint16(target + 8, dv.getUint16(target + 8, true) & ~0x0008, true);
  dv.setUint32(target + 16, crc, true);
  dv.setUint32(target + 20, data.length, true);
  dv.setUint32(target + 24, data.length, true);
  const newCdOff = targetOff + local.length + data.length;
  const end = new Uint8Array(22);
  const e = new DataView(end.buffer);
  e.setUint32(0, 0x06054b50, true);
  e.setUint16(8, count, true);
  e.setUint16(10, count, true);
  e.setUint32(12, cdSize, true);
  e.setUint32(16, newCdOff, true);
  const w = await handle.createWritable({ keepExistingData: true });
  try {
    await w.write({ type: "write", position: targetOff, data: new Blob([local, data, cd, end]) });
    await w.truncate(newCdOff + cdSize + 22);
    await w.close();
  } catch (err) {
    await w.abort();
    throw err;
  }
  return true;
};
