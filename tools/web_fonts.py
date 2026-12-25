import pathlib
import struct
from concurrent.futures import ProcessPoolExecutor

import brotli

ROOT = pathlib.Path(__file__).resolve().parent.parent
FONTS = ROOT / "src/main/resources/fonts"
WEB = ROOT / "src/main/resources/web"
ASSETS = WEB / "assets"
FAMILY = "Luffia Sans"
WEIGHTS = {"bold": ("PretendardJP-Bold.otf", 700), "regular": ("PretendardJP-Regular.otf", 400)}
REGULAR_PARTS = ("hangul-rare", "hangul", "base", "page")
KNOWN_TAGS = {"cmap": 0, "head": 1, "hhea": 2, "hmtx": 3, "maxp": 4, "name": 5, "OS/2": 6, "post": 7, "CFF ": 13}
ENDCHAR = b"\x0e"
RETURN = b"\x0b"


def tables(data):
    count = struct.unpack(">H", data[4:6])[0]
    found = {}
    for i in range(count):
        tag, _, offset, length = struct.unpack(">4sIII", data[12 + i * 16:28 + i * 16])
        found[tag.decode()] = data[offset:offset + length]
    return found


def read_index(data, start):
    count = struct.unpack(">H", data[start:start + 2])[0]
    if count == 0:
        return [], start + 2
    size = data[start + 2]
    offsets = [int.from_bytes(data[start + 3 + i * size:start + 3 + (i + 1) * size], "big") for i in range(count + 1)]
    base = start + 2 + (count + 1) * size
    return [data[base + offsets[i]:base + offsets[i + 1]] for i in range(count)], base + offsets[-1]


def write_index(items, room):
    offsets = [1]
    for item in items:
        offsets.append(offsets[-1] + len(item))
    body = struct.pack(">HB", len(items), 4) + b"".join(o.to_bytes(4, "big") for o in offsets) + b"".join(items)
    if len(body) > room:
        raise ValueError("subset index does not fit")
    return body + bytes(room - len(body))


def read_dict(data):
    values, stack, i = {}, [], 0
    while i < len(data):
        code = data[i]
        if code <= 21:
            key = code
            i += 1
            if code == 12:
                key = (12, data[i])
                i += 1
            values[key], stack = stack, []
        elif code == 28:
            stack.append(struct.unpack(">h", data[i + 1:i + 3])[0])
            i += 3
        elif code == 29:
            stack.append(struct.unpack(">i", data[i + 1:i + 5])[0])
            i += 5
        elif code == 30:
            i += 1
            while data[i] & 15 != 15 and data[i] >> 4 != 15:
                i += 1
            i += 1
            stack.append(None)
        elif code <= 246:
            stack.append(code - 139)
            i += 1
        elif code <= 250:
            stack.append((code - 247) * 256 + data[i + 1] + 108)
            i += 2
        else:
            stack.append(-(code - 251) * 256 - data[i + 1] - 108)
            i += 2
    return values


def trace(charstring, subrs, bias, used, state):
    i = 0
    stack = state["stack"]
    while i < len(charstring):
        code = charstring[i]
        i += 1
        if code >= 32 or code == 28:
            if code == 28:
                stack.append(struct.unpack(">h", charstring[i:i + 2])[0])
                i += 2
            elif code <= 246:
                stack.append(code - 139)
            elif code <= 250:
                stack.append((code - 247) * 256 + charstring[i] + 108)
                i += 1
            elif code <= 254:
                stack.append(-(code - 251) * 256 - charstring[i] - 108)
                i += 1
            else:
                stack.append(0)
                i += 4
            continue
        if code == 10:
            number = stack.pop() + bias
            used.add(number)
            if trace(subrs[number], subrs, bias, used, state):
                return True
            continue
        if code == 11:
            return False
        if code == 14:
            return True
        if code in (1, 3, 18, 23):
            state["hints"] += len(stack) // 2
        elif code in (19, 20):
            state["hints"] += len(stack) // 2
            i += (state["hints"] + 7) // 8
        elif code == 12:
            i += 1
        stack.clear()
    return False


def subset_cff(cff, keep):
    _, after = read_index(cff, cff[2])
    top, after = read_index(cff, after)
    top = read_dict(top[0])
    glyph_at = top[17][0]
    glyphs, glyph_end = read_index(cff, glyph_at)
    font_dicts, _ = read_index(cff, top[(12, 36)][0])
    size, private_at = read_dict(font_dicts[0])[18]
    subr_at = private_at + read_dict(cff[private_at:private_at + size])[19][0]
    subrs, subr_end = read_index(cff, subr_at)
    bias = 107 if len(subrs) < 1240 else 1131 if len(subrs) < 33900 else 32768
    used = set()
    for glyph in keep:
        trace(glyphs[glyph], subrs, bias, used, {"stack": [], "hints": 0})
    out = bytearray(cff)
    out[glyph_at:glyph_end] = write_index([g if i in keep else ENDCHAR for i, g in enumerate(glyphs)], glyph_end - glyph_at)
    out[subr_at:subr_end] = write_index([s if i in used else RETURN for i, s in enumerate(subrs)], subr_end - subr_at)
    return bytes(out)


def read_cmap(cmap):
    for i in range(struct.unpack(">H", cmap[2:4])[0]):
        _, _, offset = struct.unpack(">HHI", cmap[4 + i * 8:12 + i * 8])
        if struct.unpack(">H", cmap[offset:offset + 2])[0] != 12:
            continue
        mapping = {}
        for g in range(struct.unpack(">I", cmap[offset + 12:offset + 16])[0]):
            first, last, glyph = struct.unpack(">III", cmap[offset + 16 + g * 12:offset + 28 + g * 12])
            for code in range(first, last + 1):
                mapping[code] = glyph + code - first
        return mapping
    raise ValueError("no format 12 cmap")


def write_cmap(mapping):
    groups = []
    for code in sorted(mapping):
        glyph = mapping[code]
        if groups and code == groups[-1][1] + 1 and glyph == groups[-1][2] + code - groups[-1][0]:
            groups[-1][1] = code
        else:
            groups.append([code, code, glyph])
    small = [g for g in groups if g[1] < 0xFFFF] + [[0xFFFF, 0xFFFF, 0]]
    count = len(small)
    power = 1
    while power * 2 <= count:
        power *= 2
    search = power * 2
    parts = [struct.pack(">HHHH", count * 2, search, power.bit_length() - 1, count * 2 - search),
             b"".join(struct.pack(">H", g[1]) for g in small), bytes(2),
             b"".join(struct.pack(">H", g[0]) for g in small),
             b"".join(struct.pack(">H", (g[2] - g[0]) & 0xFFFF if g[0] != 0xFFFF else 1) for g in small), bytes(count * 2)]
    four = b"".join(parts)
    four = struct.pack(">HHH", 4, len(four) + 6, 0) + four
    twelve = struct.pack(">HHIII", 12, 0, 16 + len(groups) * 12, 0, len(groups)) + b"".join(struct.pack(">III", *g) for g in groups)
    return struct.pack(">HHHHIHHI", 0, 2, 3, 1, 20, 3, 10, 20 + len(four)) + four + twelve


def subset_metrics(hmtx, count, keep):
    out = bytearray(hmtx)
    for glyph in range(count):
        if glyph not in keep:
            out[glyph * 4:glyph * 4 + 4] = bytes(4)
    return bytes(out)


def write_name(style):
    records = {0: "Copyright (c) 2021, Kil Hyung-jin (https://github.com/orioncactus/pretendard). Modified subset.",
               1: FAMILY, 2: style, 4: f"{FAMILY} {style}", 6: f"LuffiaSans-{style}",
               13: "This Font Software is licensed under the SIL Open Font License, Version 1.1.",
               14: "https://scripts.sil.org/OFL"}
    entries, strings = [], b""
    for number, text in records.items():
        encoded = text.encode("utf-16-be")
        entries.append(struct.pack(">HHHHHH", 3, 1, 0x409, number, len(encoded), len(strings)))
        strings += encoded
    return struct.pack(">HHH", 0, len(entries), 6 + len(entries) * 12) + b"".join(entries) + strings


def base128(value):
    parts = [value & 127]
    while value > 127:
        value >>= 7
        parts.append(value & 127 | 128)
    return bytes(reversed(parts))


def write_woff2(font):
    tags = sorted(font)
    directory = b"".join(bytes([KNOWN_TAGS[t]]) + base128(len(font[t])) for t in tags)
    packed = brotli.compress(b"".join(font[t] for t in tags), mode=brotli.MODE_FONT, quality=11)
    total = 12 + len(tags) * 16 + sum((len(font[t]) + 3) // 4 * 4 for t in tags)
    length = 48 + len(directory) + len(packed)
    padding = -length % 4
    header = struct.pack(">4s4sIHHIIHHIIIII", b"wOF2", b"OTTO", length + padding, len(tags), 0, total, len(packed), 1, 0, 0, 0, 0, 0, 0)
    return header + directory + packed + bytes(padding)


def build(source, style, characters):
    font = tables(source)
    mapping = {c: g for c, g in read_cmap(font["cmap"]).items() if c in characters}
    keep = set(mapping.values()) | {0}
    metrics = struct.unpack(">H", font["hhea"][34:36])[0]
    head = bytearray(font["head"])
    head[16:18] = struct.pack(">H", struct.unpack(">H", head[16:18])[0] | 0x0800)
    subset = {"CFF ": subset_cff(font["CFF "], keep), "cmap": write_cmap(mapping), "head": bytes(head),
              "hmtx": subset_metrics(font["hmtx"], metrics, keep), "name": write_name(style)}
    for tag in ("OS/2", "hhea", "maxp", "post"):
        subset[tag] = font[tag]
    return write_woff2(subset), sorted(mapping)


def decodable(encoding, leads):
    found = set()
    for lead in leads:
        for trail in range(0x40, 0xFF):
            try:
                found.add(ord(bytes([lead, trail]).decode(encoding)))
            except (UnicodeDecodeError, TypeError):
                pass
    return found


def ranges(codes):
    groups = []
    for code in codes:
        if groups and code == groups[-1][1] + 1:
            groups[-1][1] = code
        else:
            groups.append([code, code])
    return ",".join(f"U+{a:X}" if a == b else f"U+{a:X}-{b:X}" for a, b in groups)


def page_text():
    text = "".join(p.read_text(encoding="utf-8") for p in sorted(WEB.rglob("*")) if p.suffix in (".html", ".js"))
    return {ord(c) for c in text if ord(c) >= 0x20}


def chunks(available):
    hangul = {c for c in available if 0xAC00 <= c <= 0xD7A3}
    kanji = {c for c in available if 0x3400 <= c <= 0x9FFF or 0xF900 <= c <= 0xFAFF or c >= 0x20000}
    common_hangul = decodable("euc_kr", range(0xB0, 0xC9)) & hangul
    common_kanji = decodable("shift_jis", range(0x88, 0x99)) & kanji
    return {"hangul-rare": (hangul - common_hangul, "U+AC00-D7A3"), "hangul": (common_hangul, None),
            "kanji-rare": (kanji - common_kanji, "U+3400-9FFF,U+F900-FAFF,U+20000-3FFFF"), "kanji": (common_kanji, None),
            "base": (available - hangul - kanji, None)}


def render(job):
    file, style, characters = job
    return build((FONTS / file).read_bytes(), style, characters)


def main():
    jobs, targets = [], []
    for name, (file, weight) in WEIGHTS.items():
        available = set(read_cmap(tables((FONTS / file).read_bytes())["cmap"]))
        parts = {**chunks(available), "page": (page_text() & available, None)}
        for part, (characters, declared) in parts.items():
            if name == "regular" and part not in REGULAR_PARTS:
                continue
            jobs.append((file, name.capitalize(), characters))
            targets.append((f"font-{name}-{part}.woff2", "Luffia Page" if part == "page" else FAMILY, weight, declared))
    for old in ASSETS.glob("font-*.woff2"):
        old.unlink()
    css = []
    with ProcessPoolExecutor() as pool:
        for (target, family, weight, declared), (data, codes) in zip(targets, pool.map(render, jobs)):
            (ASSETS / target).write_bytes(data)
            css.append(f'@font-face{{font-family:"{family}";font-weight:{weight};font-display:swap;'
                       f'src:url("{target}") format("woff2");unicode-range:{declared or ranges(codes)}}}')
            print(f"{target}: {len(codes)} characters, {len(data) / 1024:.0f} KB")
    (ASSETS / "fonts.css").write_text("\n".join(css) + "\n", encoding="utf-8", newline="\n")


if __name__ == "__main__":
    main()
