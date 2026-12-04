import { inflateRawSync } from 'node:zlib';

const maximumBytes = 512 * 1024 * 1024;
const crcTable = Uint32Array.from({ length: 256 }, (_, value) => {
  let crc = value;
  for (let bit = 0; bit < 8; bit++) crc = (crc & 1) ? (crc >>> 1) ^ 0xedb88320 : crc >>> 1;
  return crc >>> 0;
});

function crc32(bytes: Buffer): number {
  let crc = 0xffffffff;
  for (const byte of bytes) crc = (crc >>> 8) ^ crcTable[(crc ^ byte) & 0xff]!;
  return (crc ^ 0xffffffff) >>> 0;
}

export function safePath(path: string): string {
  const unsafe = path.split('/').some(segment =>
    !segment || segment === '.' || segment === '..' || /[<>:"\\|?*\u0000-\u001f\u007f]/.test(segment) ||
    /[ .]$/.test(segment) || /^(con|prn|aux|nul|com[1-9]|lpt[1-9])(?:\.|$)/i.test(segment));
  if (unsafe) throw new Error('工作区路径无效 · ' + path);
  return path;
}

export async function readArchive(response: Response): Promise<Map<string, Buffer>> {
  if (!response.body || Number(response.headers.get('Content-Length')) > maximumBytes) {
    throw new Error('ZIP 下载为空或超过 512 MiB。');
  }
  const reader = response.body.getReader();
  const chunks: Uint8Array[] = [];
  let size = 0;
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      size += value.byteLength;
      if (size > maximumBytes) {
        await reader.cancel();
        throw new Error('ZIP 下载超过 512 MiB。');
      }
      chunks.push(value);
    }
  } finally {
    reader.releaseLock();
  }
  return unzip(Buffer.concat(chunks, size));
}

export function unzip(archive: Buffer): Map<string, Buffer> {
  const directory = readDirectory(archive);
  let position = directory.offset;
  let totalSize = 0;
  const entries = new Map<string, Buffer>();
  const names = new Set<string>();
  const decoder = new TextDecoder('utf-8', { fatal: true });
  for (let index = 0; index < directory.count; index++) {
    if (position + 46 > directory.end || archive.readUInt32LE(position) !== 0x02014b50) throw invalidZip();
    const flags = archive.readUInt16LE(position + 8);
    const method = archive.readUInt16LE(position + 10);
    const crc = archive.readUInt32LE(position + 16);
    const nameLength = archive.readUInt16LE(position + 28);
    const extraLength = archive.readUInt16LE(position + 30);
    const nameStart = position + 46;
    const extraStart = nameStart + nameLength;
    const end = extraStart + extraLength + archive.readUInt16LE(position + 32);
    if (end > directory.end || archive.readUInt16LE(position + 34) !== 0 || (flags & 1)) throw invalidZip();
    const filename = decoder.decode(archive.subarray(nameStart, extraStart));
    const [size, compressed, offset] = entrySizes(archive.subarray(extraStart, extraStart + extraLength), [
      archive.readUInt32LE(position + 24), archive.readUInt32LE(position + 20), archive.readUInt32LE(position + 42),
    ]);
    position = end;
    if (filename.endsWith('/')) {
      safePath(filename.slice(0, -1));
      continue;
    }
    safePath(filename);
    const folded = filename.toLowerCase();
    if (names.has(folded)) throw new Error('ZIP 包含重复路径 · ' + filename);
    names.add(folded);
    totalSize += size;
    if (totalSize > maximumBytes) throw new Error('ZIP 解压内容超过 512 MiB。');
    if (offset + 30 > directory.offset || archive.readUInt32LE(offset) !== 0x04034b50) throw invalidZip();
    const start = offset + 30 + archive.readUInt16LE(offset + 26) + archive.readUInt16LE(offset + 28);
    if (start + compressed > directory.offset || method !== archive.readUInt16LE(offset + 8)) throw invalidZip();
    const data = archive.subarray(start, start + compressed);
    if (method !== 0 && method !== 8) throw new Error('ZIP 使用了不支持的压缩方式。');
    const payload = method === 0 ? data : inflateRawSync(data, { maxOutputLength: Math.max(1, size) });
    if (payload.length !== size || crc32(payload) !== crc) throw new Error('ZIP 附件校验失败 · ' + filename);
    entries.set(filename, payload);
  }
  return entries;
}

function readDirectory(bytes: Buffer): { count: number; offset: number; end: number } {
  for (let end = bytes.length - 22; end >= Math.max(0, bytes.length - 65_557); end--) {
    if (bytes.readUInt32LE(end) !== 0x06054b50 || end + 22 + bytes.readUInt16LE(end + 20) !== bytes.length) continue;
    if (bytes.readUInt16LE(end + 4) !== 0 || bytes.readUInt16LE(end + 6) !== 0) throw invalidZip();
    let count = bytes.readUInt16LE(end + 10);
    let size = bytes.readUInt32LE(end + 12);
    let offset = bytes.readUInt32LE(end + 16);
    if (count === 0xffff || size === 0xffffffff || offset === 0xffffffff) {
      const locator = end - 20;
      if (locator < 0 || bytes.readUInt32LE(locator) !== 0x07064b50 ||
          bytes.readUInt32LE(locator + 4) !== 0 || bytes.readUInt32LE(locator + 16) !== 1) throw invalidZip();
      const tail = safe64(bytes, locator + 8);
      if (tail + 56 > locator || bytes.readUInt32LE(tail) !== 0x06064b50) throw invalidZip();
      count = safe64(bytes, tail + 32);
      size = safe64(bytes, tail + 40);
      offset = safe64(bytes, tail + 48);
    }
    if (offset + size > end || count > size / 46) throw invalidZip();
    return { count, offset, end: offset + size };
  }
  throw invalidZip();
}

function entrySizes(extra: Buffer, fields: [number, number, number]): [number, number, number] {
  if (!fields.includes(0xffffffff)) return fields;
  for (let start = 0; start + 4 <= extra.length;) {
    const type = extra.readUInt16LE(start);
    const end = start + 4 + extra.readUInt16LE(start + 2);
    if (end > extra.length) throw invalidZip();
    if (type === 1) {
      let valueOffset = start + 4;
      return fields.map(value => {
        if (value !== 0xffffffff) return value;
        if (valueOffset + 8 > end) throw invalidZip();
        const binary = safe64(extra, valueOffset);
        valueOffset += 8;
        return binary;
      }) as [number, number, number];
    }
    start = end;
  }
  throw invalidZip();
}

function safe64(bytes: Buffer, offset: number): number {
  const value = bytes.readBigUInt64LE(offset);
  if (value > BigInt(Number.MAX_SAFE_INTEGER)) throw invalidZip();
  return Number(value);
}

function invalidZip(): Error {
  return new Error('ZIP 目录格式无效。');
}
