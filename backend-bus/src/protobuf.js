// Just enough of protobuf's wire format to read GTFS-Realtime without a
// schema compiler (as backend-eu/src/protobuf.js). No dependencies.

const td = new TextDecoder();

/** The fields of one message: [{ field, wire, value }], in order. `value`
 * is a number (varint) or a Uint8Array (length-delimited, fixed32, fixed64). */
export function fields(buf) {
  const out = [];
  let i = 0;
  const varint = () => {
    let v = 0;
    let mul = 1;
    for (;;) {
      if (i >= buf.length) throw new Error("protobuf: truncated varint");
      const b = buf[i++];
      v += (b & 0x7f) * mul;
      if (b < 0x80) return v;
      mul *= 128;
    }
  };
  while (i < buf.length) {
    const key = varint();
    const field = Math.floor(key / 8);
    const wire = key & 7;
    let value;
    if (wire === 0) value = varint();
    else if (wire === 1) (value = buf.subarray(i, i + 8)), (i += 8);
    else if (wire === 2) {
      const n = varint();
      if (i + n > buf.length) throw new Error("protobuf: truncated field");
      value = buf.subarray(i, i + n);
      i += n;
    } else if (wire === 5) (value = buf.subarray(i, i + 4)), (i += 4);
    else throw new Error(`protobuf: wire type ${wire}`);
    out.push({ field, wire, value });
  }
  return out;
}

/** A float (fixed32) field's value. */
export const float = (v) => new DataView(v.buffer, v.byteOffset, 4).getFloat32(0, true);

export const text = (v) => td.decode(v);
