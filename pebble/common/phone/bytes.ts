/** Little endian bytes in and out, and the text forms of them the phone's hosts lack. */

const VARINT_MORE = 128;

export function utf8(text: string): Uint8Array {
  const out = new Uint8Array(text.length * 3);
  let at = 0;
  for (let i = 0; i < text.length; i++) {
    let c = text.codePointAt(i)!;
    if (c > 0xffff) i++;
    else if (c >= 0xd800 && c < 0xe000) c = 0xfffd;
    if (c < 0x80) out[at++] = c;
    else {
      if (c < 0x800) out[at++] = 0xc0 | c >> 6;
      else {
        if (c < 0x10000) out[at++] = 0xe0 | c >> 12;
        else {
          out[at++] = 0xf0 | c >> 18;
          out[at++] = 0x80 | c >> 12 & 63;
        }
        out[at++] = 0x80 | c >> 6 & 63;
      }
      out[at++] = 0x80 | c & 63;
    }
  }
  return out.slice(0, at);
}

/** Text from UTF-8 this project wrote; a stray byte becomes a replacement character. */
export function fromUtf8(bytes: Uint8Array): string {
  let text = '';
  for (let i = 0; i < bytes.length;) {
    const lead = bytes[i++];
    const more = lead < 0x80 ? 0 : lead >= 0xf0 ? 3 : lead >= 0xe0 ? 2 : lead >= 0xc0 ? 1 : -1;
    if (more < 0 || i + more > bytes.length) { text += '\ufffd'; continue; }
    let c = more ? lead & 0x3f >> more : lead;
    for (const end = i + more; i < end; i++) c = c << 6 | bytes[i] & 63;
    text += c > 0x10ffff ? '\ufffd' : String.fromCodePoint(c);
  }
  return text;
}

/** UTF-8 of at most `limit` bytes, cut between characters. */
function cut(text: string, limit: number): Uint8Array {
  const bytes = utf8(text);
  let end = Math.min(limit, bytes.length);
  while (end > 0 && end < bytes.length && (bytes[end] & 0xc0) === 0x80) end--;
  return bytes.subarray(0, end);
}

export class Reader {
  at = 0;
  private readonly bytes: Uint8Array;
  private readonly view: DataView;

  constructor(bytes: Uint8Array) {
    this.bytes = bytes;
    this.view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  }

  get left(): number { return this.bytes.length - this.at; }

  private step(count: number): number {
    if (count > this.left) throw new RangeError('The data ends too soon');
    this.at += count;
    return this.at - count;
  }

  u8(): number { return this.bytes[this.step(1)]; }
  u16(): number { return this.view.getUint16(this.step(2), true); }
  i16(): number { return this.view.getInt16(this.step(2), true); }
  u32(): number { return this.view.getUint32(this.step(4), true); }
  i32(): number { return this.view.getInt32(this.step(4), true); }
  f64(): number { return this.view.getFloat64(this.step(8), true); }

  /** LEB128, for values below 2^53. */
  varint(): number {
    let byte = this.u8(), value = byte & 127;
    for (let scale = 128; byte >= VARINT_MORE; scale *= 128) {
      byte = this.u8();
      value += (byte & 127) * scale;
    }
    return value;
  }

  zigzag(): number {
    const v = this.varint();
    return v % 2 ? -(v + 1) / 2 : v / 2;
  }

  take(count: number): Uint8Array {
    const from = this.step(count);
    return this.bytes.subarray(from, from + count);
  }

  text(length: number): string { return fromUtf8(this.take(length)); }
  str8(): string { return this.text(this.u8()); }
}

export class Writer {
  private bytes = new Uint8Array(256);
  private view = new DataView(this.bytes.buffer);
  length = 0;

  private step(count: number): number {
    const from = this.length;
    this.length += count;
    if (this.length > this.bytes.length) {
      const wider = new Uint8Array(Math.max(this.length, this.bytes.length * 2));
      wider.set(this.bytes);
      this.bytes = wider;
      this.view = new DataView(wider.buffer);
    }
    return from;
  }

  u8(value: number): this { const at = this.step(1); this.view.setUint8(at, value); return this; }
  u16(value: number): this { const at = this.step(2); this.view.setUint16(at, value, true); return this; }
  i16(value: number): this { const at = this.step(2); this.view.setInt16(at, value, true); return this; }
  u32(value: number): this { const at = this.step(4); this.view.setUint32(at, value, true); return this; }
  i32(value: number): this { const at = this.step(4); this.view.setInt32(at, value, true); return this; }

  varint(value: number): this {
    for (; value >= VARINT_MORE; value = Math.floor(value / 128)) this.u8(value % 128 + VARINT_MORE);
    return this.u8(value);
  }

  zigzag(value: number): this { return this.varint(value < 0 ? -value * 2 - 1 : value * 2); }

  put(bytes: Uint8Array): this { const at = this.step(bytes.length); this.bytes.set(bytes, at); return this; }

  str8(text: string, limit = 255): this {
    const bytes = cut(text, limit);
    return this.u8(bytes.length).put(bytes);
  }

  done(): Uint8Array { return this.bytes.slice(0, this.length); }
}

export function toBase64(bytes: Uint8Array): string {
  let latin1 = '';
  for (let i = 0; i < bytes.length; i += 4096)
    latin1 += String.fromCharCode.apply(null, bytes.subarray(i, i + 4096) as unknown as number[]);
  return btoa(latin1);
}

export function fromBase64(base64: string): Uint8Array {
  const latin1 = atob(base64), bytes = new Uint8Array(latin1.length);
  for (let i = 0; i < bytes.length; i++) bytes[i] = latin1.charCodeAt(i);
  return bytes;
}

const CRC = new Uint32Array(256).map((_, i) => {
  for (let bit = 0; bit < 8; bit++) i = i & 1 ? 0xedb88320 ^ i >>> 1 : i >>> 1;
  return i;
});

/** CRC-32 (IEEE), unsigned. */
export function crc32(bytes: Uint8Array): number {
  let crc = 0xffffffff;
  for (let i = 0; i < bytes.length; i++) crc = CRC[(crc ^ bytes[i]) & 255] ^ crc >>> 8;
  return (crc ^ 0xffffffff) >>> 0;
}
