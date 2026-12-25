# files.py DIR: makes from a.mp4 what Apple's tools do not: one that is cut off, one with nonsense, one in fragments.
# files.py DIR serve: serves DIR on a free port, and prints it. /plain/ knows no ranges.
import http.server, os, re, struct, sys
d = sys.argv[1] + "/"

def boxes(b, at=0, end=None):
    end = len(b) if end is None else end
    while at + 8 <= end:
        n, = struct.unpack(">I", b[at:at + 4]); t = b[at + 4:at + 8]
        h = 8
        if n == 1: n, = struct.unpack(">Q", b[at + 8:at + 16]); h = 16
        yield t, at + h, at + n
        at += n
def find(b, path, at=0, end=None):
    for t, i, j in boxes(b, at, end):
        if t == path[0]: return (i, j) if len(path) == 1 else find(b, path[1:], i, j)
def box(t, *parts): p = b"".join(parts); return struct.pack(">I", 8 + len(p)) + t + p
def u(*n): return struct.pack(">%dI" % len(n), *n)

def fragments(b):
    """The video track alone, with one fragment for each key picture."""
    m, me = find(b, [b"moov"])
    for t, i, j in boxes(b, m, me):
        if t == b"trak":
            h = find(b, [b"mdia", b"hdlr"], i, j)
            if b[h[0] + 8:h[0] + 12] == b"vide": trak = (i, j)
    s = find(b, [b"mdia", b"minf", b"stbl"], *trak)
    table = lambda name: b[slice(*find(b, [name], *s))]
    each = lambda t, k: [struct.unpack(">%di" % k, t[8 + 4 * k * i:8 + 4 * k * (i + 1)]) for i in range(struct.unpack(">I", t[4:8])[0])]
    sizes = [x for x, in struct.iter_unpack(">I", table(b"stsz")[12:])]
    durations = [d for n, d in each(table(b"stts"), 2) for _ in range(n)]
    shifts = [d for n, d in each(table(b"ctts"), 2) for _ in range(n)]
    keys = {k - 1 for k, in each(table(b"stss"), 1)}
    chunks = [x for x, in each(table(b"stco"), 1)]; runs = each(table(b"stsc"), 3)
    offsets = []
    for c, at in enumerate(chunks):
        n = [r[1] for r in runs if r[0] <= c + 1][-1]
        for _ in range(n):
            if len(offsets) == len(sizes): break
            offsets.append(at); at += sizes[len(offsets) - 1]
    first = min(shifts[k] for k in keys)
    empty = lambda t, k=1: box(t, u(0, *[0] * k))
    mdia = b""
    for t, i, j in boxes(b, *find(b, [b"mdia"], *trak)):
        if t != b"minf": mdia += box(t, b[i:j]); continue
        minf = b"".join(box(b"stbl", box(b"stsd", table(b"stsd")), empty(b"stts"), empty(b"stsc"), empty(b"stsz", 2), empty(b"stco")) if q == b"stbl" else box(q, b[k:l]) for q, k, l in boxes(b, i, j))
        mdia += box(b"minf", minf)
    tk = b[slice(*find(b, [b"tkhd"], *trak))]; ident = struct.unpack(">I", tk[12:16])[0]
    out = box(b"ftyp", b"iso5", u(0), b"iso5dash") + box(b"moov", box(b"mvhd", b[slice(*find(b, [b"moov", b"mvhd"]))]), box(b"trak", box(b"tkhd", tk), box(b"mdia", mdia)), box(b"mvex", box(b"trex", u(0, ident, 1, 0, 0, 0))))
    starts = sorted(keys) + [len(sizes)]; time = 0
    for q, (f, l) in enumerate(zip(starts, starts[1:])):
        def moof(offset):
            run = b"".join(u(durations[k], sizes[k], 0x2000000 if k in keys else 0x1010000) + struct.pack(">i", shifts[k] - first) for k in range(f, l))
            return box(b"moof", box(b"mfhd", u(0, q + 1)), box(b"traf", box(b"tfhd", u(0x020000, ident)), box(b"tfdt", u(0x1000000, 0, time)), box(b"trun", u(0x1000f01, l - f, offset), run)))
        out += moof(len(moof(0)) + 8) + box(b"mdat", b"".join(b[offsets[k]:offsets[k] + sizes[k]] for k in range(f, l)))
        time += sum(durations[f:l])
    return out

class Handler(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    def log_message(self, *a): pass
    def do_GET(self):
        plain = self.path.startswith("/plain/")
        try: all = open(d + os.path.basename(self.path), "rb").read()
        except OSError: self.send_error(404); return
        wanted = re.match(r"bytes=(\d+)-(\d*)", self.headers.get("Range") or "")
        if wanted and not plain:
            a = int(wanted[1]); z = min(int(wanted[2] or len(all) - 1), len(all) - 1)
            if a >= len(all): self.send_response(416); self.send_header("Content-Length", "0"); self.end_headers(); return
            self.send_response(206); self.send_header("Content-Range", f"bytes {a}-{z}/{len(all)}"); part = all[a:z + 1]
        else: self.send_response(200); part = all
        self.send_header("Content-Type", "video/mp4"); self.send_header("Content-Length", str(len(part))); self.end_headers()
        try: self.wfile.write(part)
        except OSError: pass

if len(sys.argv) > 2:
    server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    print(server.server_port, flush=True)
    server.serve_forever()
a = open(d + "a.mp4", "rb").read()
open(d + "fragments.mp4", "wb").write(fragments(a))
open(d + "cut.mp4", "wb").write(a[:len(a) // 2])
open(d + "nonsense.mp4", "wb").write(b"\0\0\0\x18ftypisom" + bytes(i * 7 & 255 for i in range(5000)))
open(d + "text.mp4", "wb").write(b"This is no video at all.\n" * 100)
