"""Turns ART's assembly, which is written for Linux's object files, into what macOS's assembler takes.

The assembler itself writes out all macros first, so that every name stands there in full. After that it is a matter of names."""
import re, subprocess


def expand(source, to, includes, defines):
    """Preprocesses for the Mac and lets clang's assembler for Linux expand the macros."""
    pre = str(to) + ".pre.s"
    run = subprocess.run(["clang", "-E", *(["-DUSE_HEAP_POISONING"] if "mterp" in source.name else []), "-x", "assembler-with-cpp", "-arch", "arm64", *defines, *includes, str(source), "-o", pre], capture_output=True, text=True)
    if run.returncode:
        return run.stderr
    out = str(to) + ".elf.s"
    run = subprocess.run(["clang", "-cc1as", "-triple", "aarch64-linux-gnu", "-target-cpu", "apple-m1", "-filetype", "asm", pre, "-o", out], capture_output=True, text=True)
    if run.returncode:
        return run.stderr
    open(to, "w").write(translate(open(out).read()))


LABEL = re.compile(r"^([A-Za-z_][\w.$]*):")
MARKER = re.compile(r"eor\s+w(\d+), w\1, w\1, ror #(28|29)$")
SHORT = re.compile(r"^\s*(b\.\w+|b[a-z]{2}|cbz|cbnz|tbz|tbnz|adr)\s")   # reach only the same file on macOS
NOT_NAMES = re.compile(r"^(?:[wxvdsqbhr]\d+|[wx]zr|w?sp|lsl|lsr|asr|ror|[us]xt[wxbh]|ish|ishst|ishld|sy|v\d+\..*|fpcr|fpsr|tpidr\w*|eq|ne|cs|hs|cc|lo|mi|pl|vs|vc|hi|ls|ge|lt|gt|le|al)$")


def shorten(lines):
    """An instruction of the fast interpreter has 64 bytes. Where the reference's base made it longer, the rest goes to the end."""
    out, rest, start, counted = [], [], None, 0
    for l in lines:
        s = l.strip()
        code = not s.endswith(":") and not s.startswith(".")
        if re.match(r"_nterp\d_op_\w+:$", s):
            start, counted = len(out), 0
        elif start is not None and re.match(r"\.org\s+" + out[start].strip()[:-1] + r"\+64\b", s):
            if counted > 16:
                at = [i for i in range(start, len(out)) if not out[i].strip().endswith(":") and not out[i].strip().startswith(".")][15]
                rest += [f"Lrest_{len(rest)}:"] + out[at:]
                out[at:] = ["\tb\t" + rest[-(len(out) - at) - 1][:-1]]
            start = None
        elif s == "_EndExecuteNterpImpl:":
            out += rest           # still inside what counts as the interpreter
        counted += code
        out.append(l)
    return out


def place(lines):
    """Writes ".org LABEL+N" as the number of bytes that it comes to: clang spoils its list of names over .org."""
    at, labels, out = 0, {}, []
    for l in lines:
        s = l.strip()
        word = s.split()[0]
        if s.endswith(":"):
            labels[s[:-1]] = at
        elif word == ".p2align":
            n = 1 << int(re.split(r"[\s,]+", s)[1], 0)
            at = (at + n - 1) // n * n
        elif word == ".org":
            label, more = re.match(r"\.org\s+(\S+?)\+(\d+)", s).groups()
            gap = labels[label] + int(more) - at
            if gap < 0:
                raise ValueError(f"{label} is {-gap} bytes too long")
            at += gap
            l = f"\t.space\t{gap}"
        elif word in (".long", ".quad", ".short", ".byte"):
            at += {".long": 4, ".quad": 8, ".short": 2, ".byte": 1}[word] * (s.count(",") + 1)
        elif not word.startswith("."):
            at += 4
        elif word not in (".text", ".globl", ".private_extern", ".arch_extension"):
            raise ValueError(f"what is {s}?")
        out.append(l)
    return out


def translate(text):
    text = re.sub(r"/\*.*?\*/", " ", text, flags=re.S)
    lines = [re.sub(r"\s*//.*", "", l) for l in text.split("\n")]
    here = {m.group(1) for l in lines if (m := LABEL.match(l))}
    out, islands, aliases = [], {}, {}

    def name(m, short):
        n = m.group(0)
        if n.startswith(".L"):
            return "L" + n[2:]
        if NOT_NAMES.match(n) or n.startswith("."):
            return n
        if short:
            if n in here:
                return "Lhere_" + n
            islands[n] = f"Lisland_{n}"
            return islands[n]
        return "_" + n

    refs = 0
    for l in lines:
        s = l.strip()
        if not s:
            continue
        if m := MARKER.match(s):  # see patch.py: a reference was loaded, make an address of it
            if m.group(2) == "28":
                out.append(f"\torr\tx{m.group(1)}, x{m.group(1)}, #0x7000000000")
                continue
            refs += 1
            out += [f"\tcbz\tw{m.group(1)}, Lref_{refs}", f"\torr\tx{m.group(1)}, x{m.group(1)}, #0x7000000000", f"Lref_{refs}:"]
            continue
        if m := re.match(r"(\w+)\s*=\s*(\w+)$", s):  # a second name, for a label that follows
            aliases[m.group(2)] = m.group(1)
            continue
        if m := LABEL.match(l):
            if m.group(1) in aliases:
                out.append(f"_{aliases[m.group(1)]}:")
            out += [f"_{m.group(1)}:", f"Lhere_{m.group(1)}:"]
            continue
        if s.startswith(".L"):
            out.append("L" + s[2:])
            continue
        word = s.split()[0]
        if word.startswith(".cfi") or word in (".type", ".size", ".file", ".loc", ".ident", ".arch", ".addrsig", ".extern", ".weak"):
            continue
        if word == ".hidden":
            out.append(f"\t.private_extern _{s.split()[1]}")
        elif word in (".globl", ".global"):
            out.append(f"\t.globl _{s.split()[1]}")
        elif word in (".text",) or word == ".section":
            out.append("\t.text" if ".rodata" not in s else "\t.section __TEXT,__const")
        elif word.startswith("."):
            if word in (".word", ".xword", ".long", ".quad", ".hword", ".short", ".byte", ".org"):
                s = {".word": ".long", ".xword": ".quad", ".hword": ".short"}.get(word, word) + re.sub(r"\.?[A-Za-z_][\w.$]*", lambda m: name(m, False), s[len(word):])
            out.append("\t" + s)
        else:
            op, _, rest = s.partition("\t") if "\t" in s else s.partition(" ")
            short = bool(SHORT.match(s + " "))
            if op == "mrs":
                pass
            elif op == "adrp":
                rest = re.sub(r"(,\s*)([A-Za-z_]\w*)", r"\1_\2@PAGE", rest)
            elif ":lo12:" in rest:
                rest = re.sub(r":lo12:([A-Za-z_]\w*)", r"_\1@PAGEOFF", rest)
            elif op == "movi" or op.startswith("f") or op.startswith("cnt"):
                pass
            else:
                rest = re.sub(r"(?<![\w#.])\.?[A-Za-z_][\w.$]*", lambda m: name(m, short), rest)
            out.append(f"\t{op}\t{rest}")
    out.append("\t.text")
    for n, i in islands.items():
        out += [f"{i}:", f"\tb\t_{n}"]
    return "\n".join(place(shorten(out)) if ".org" in text else out) + "\n"
