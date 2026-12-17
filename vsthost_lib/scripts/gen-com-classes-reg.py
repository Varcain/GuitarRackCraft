#!/usr/bin/env python3
"""
Generate src/main/res/raw/com_classes.reg (seeded by WineSetup.seedComRegistrations
into the prefixes installers and managers run in).

Our prefixes never run wine.inf (its RegisterDlls phase hangs under FEX), so
the COM classes wine's builtin DLLs would register are missing and e.g. an
installer's CoCreateInstance(CLSID_ShellLink) fails ("class not registered").
Every wine builtin carries its own registration script as WINE_REGISTRY
resources (widl output from *_classes.idl / typelib idl, plus the DLL's .rgs);
wineboot applies them to a desktop prefix. This script runs those same
scripts, taken from the packed PE files (both architectures), and writes the
result in wine's system.reg format:

  aarch64 script -> HKCR = Software\\Classes
  i386 script    -> CLSID and Interface go to Software\\Classes\\Wow6432Node
                    (the 32-bit view); ProgIDs, TypeLib and Component
                    Categories are shared with the 64-bit view, as in a
                    desktop prefix.

Kept: CLSID, Interface, TypeLib and Component Categories keys, and every
top-level HKCR key with a CLSID subkey (ProgIDs, plus the few file-type keys
such as msxml's xmlfile), whole, including any shell verbs under them.
Dropped: file extension keys (.js, .url, ...), file types without a CLSID
(VBSFile, JSFile), protocol handlers and HKLM keys. Nothing maps an extension
or protocol to the kept keys, so ShellExecute behaviour does not change.

The last entry is a sentinel value carrying a hash of everything above it;
the seeder treats a prefix as seeded only when that exact line is present, so
an interrupted append, or regenerated data, is appended again.

Usage: gen-com-classes-reg.py [--repo-root vsthost_lib] [--out file]
Run after pack-wine-fex.py when the wine build changes.
"""

import argparse
import hashlib
import re
import struct
import sys
from pathlib import Path

# Module -> CLSIDs to keep (None = all its classes, typelibs and interfaces).
MODULES = {
    "shell32.dll": None,        # ShellLink (shortcuts), Shell.Application, folders, FileOperation
    "explorerframe.dll": None,  # TaskbarList
    # Not comdlg32 (FileOpenDialog / FileSaveDialog): registering them makes
    # the IFileDialog path live in plugins, where wine's item dialog can't reach
    # Android storage. Installers fall back to the old-style dialogs.
    "vbscript.dll": None,       # MSI / script custom actions
    "jscript.dll": None,
    "scrrun.dll": None,         # Scripting.FileSystemObject / Dictionary
    "msxml.dll": None,          # Microsoft.XMLDOM / Microsoft.XMLHTTP
    "msxml3.dll": None,         # Msxml2.* 3.0
    "msxml6.dll": None,         # Msxml2.* 6.0
    "wbemprox.dll": None,       # WbemLocator
    "wbemdisp.dll": None,       # WbemScripting.SWbemLocator, winmgmts: monikers
    "wmiutils.dll": None,       # WbemDefPath (used by wbemdisp)
    "msi.dll": None,            # WindowsInstaller.Installer + the Session typelib
    "winhttp.dll": None,        # WinHttp.WinHttpRequest.5.1
    "hnetcfg.dll": None,        # HNetCfg.FwPolicy2 etc. (firewall custom actions)
    "msado15.dll": None,        # ADODB.Stream (script downloads / file I/O), Connection, ...
    "stdole2.tlb": None,        # OLE Automation typelib (script engines' IDispatch typeinfo)
    "stdole32.tlb": None,
    # InternetShortcut only: ieframe's other classes need mshtml/gecko, and its
    # http/https/.url handlers would point ShellExecute at a missing iexplore.exe.
    "ieframe.dll": {"{FBF23B40-E3F0-101B-8488-00AA003E56F8}"},
}

# Fixed key timestamp so the output is reproducible.
TIMESTAMP = 1797465600
# Sentinel written last; its value is a hash of the data (see seedComRegistrations).
SENTINEL_KEY = "Software\\\\Wine\\\\VstHost"
SENTINEL_VALUE = "ComClasses"
# HKCR keys that have a separate 32-bit view (wine.inf [Wow64]); the rest is shared.
VIEW_TOP = {"clsid", "interface"}


def pe_resources(data: bytes):
    """Yield (type, name, bytes) for every resource of a PE image."""
    pe = struct.unpack_from("<I", data, 0x3C)[0]
    nsec = struct.unpack_from("<H", data, pe + 6)[0]
    optsz = struct.unpack_from("<H", data, pe + 20)[0]
    opt = pe + 24
    ddir = opt + (96 if struct.unpack_from("<H", data, opt)[0] == 0x10B else 112)
    res_rva = struct.unpack_from("<I", data, ddir + 16)[0]
    secs = [struct.unpack_from("<IIII", data, opt + optsz + i * 40 + 8) for i in range(nsec)]

    def off(rva):
        for vsize, va, rsize, raw in secs:
            if va <= rva < va + max(vsize, rsize):
                return rva - va + raw
        raise ValueError(f"rva {rva:#x} outside sections")

    base = off(res_rva)

    def name(o):
        n = struct.unpack_from("<H", data, base + o)[0]
        return data[base + o + 2:base + o + 2 + 2 * n].decode("utf-16-le")

    def walk(o, path):
        named, ids = struct.unpack_from("<HH", data, base + o + 12)
        for i in range(named + ids):
            nm, tgt = struct.unpack_from("<II", data, base + o + 16 + 8 * i)
            key = name(nm & 0x7FFFFFFF) if nm & 0x80000000 else nm
            if tgt & 0x80000000:
                yield from walk(tgt & 0x7FFFFFFF, path + [key])
            else:
                rva, size = struct.unpack_from("<II", data, base + tgt)
                yield path[0], path[1], data[off(rva):off(rva) + size]

    yield from walk(0, [])


def rgs_tokens(text):
    """Tokens as wine's registrar (dlls/atl/registrar.c get_word) splits them."""
    i, out = 0, []
    while True:
        while i < len(text) and text[i].isspace():
            i += 1
        if i == len(text):
            return out
        if text[i] in "}=":
            out.append(text[i])
            i += 1
        elif text[i] == "'":
            word = ""
            while True:
                j = text.index("'", i + 1)
                word += text[i + 1:j]
                if text[j + 1:j + 2] != "'":
                    break
                word += "'"
                i = j + 1
            out.append(("str", word))
            i = j + 1
        else:
            j = i
            while j < len(text) and not text[j].isspace():
                j += 1
            out.append(text[i:j])
            i = j


def run_rgs(text, module):
    """Apply one registration script; returns [(key path list, value name|None, data|None)]."""
    # The two replacements wine's fake-dll registration defines (setupapi/fakedll.c).
    text = text.replace("%MODULE%", module).replace("%SystemRoot%", "C:\\windows")
    if "%" in text.replace("%%", ""):
        raise ValueError("unsupported %replacement% in script")
    text = text.replace("%%", "%")
    toks = [t[1] if isinstance(t, tuple) else t for t in rgs_tokens(text)]
    pos = 0
    out = []

    def take():
        nonlocal pos
        pos += 1
        return toks[pos - 1]

    def value():
        kind = take()
        if kind != "s":
            raise ValueError(f"unsupported value type {kind!r}")
        return take()

    def block(path):
        if take() != "{":
            raise ValueError(f"expected {{ after {path}")
        while toks[pos] != "}":
            word = take()
            if word == "Delete":
                raise ValueError(f"Delete in {path}")
            if word in ("NoRemove", "ForceRemove"):
                word = take()
            if word == "val":
                vname = take()
                if take() != "=":
                    raise ValueError("expected =")
                out.append((path, vname, value()))
                continue
            key = path + [word]
            out.append((key, None, None))
            if toks[pos] == "=":
                take()
                out.append((key, "@", value()))
            if pos < len(toks) and toks[pos] == "{":
                block(key)
        take()

    while pos < len(toks):
        block([take()])
    return out


def keep_entry(path, progid_clsids, wanted):
    """COM registration only, optionally restricted to the CLSIDs in `wanted`."""
    if path[0] != "HKCR" or len(path) < 2:
        return False
    top = path[1].lower()
    if top == "clsid":
        return len(path) < 3 or wanted is None or path[2].upper() in wanted
    if top in ("interface", "typelib", "component categories"):
        return wanted is None
    clsid = progid_clsids.get(top)
    return clsid is not None and (wanted is None or clsid.upper() in wanted)


def module_entries(path: Path, arch: str, wanted):
    module = "C:\\windows\\system32\\" + path.name
    entries = []
    for rtype, _, data in pe_resources(path.read_bytes()):
        if rtype == "WINE_REGISTRY":
            entries += run_rgs(data.decode("latin-1"), module)
    # ProgID = an HKCR key whose CLSID subkey names a class.
    progid_clsids = {p[1].lower(): v for p, n, v in entries
                     if p[0] == "HKCR" and len(p) == 3 and p[2].lower() == "clsid" and n == "@"}
    if not entries:
        raise SystemExit(f"{path}: no WINE_REGISTRY entries")
    kept, dropped = [], set()
    for p, n, v in entries:
        if not keep_entry(p, progid_clsids, wanted):
            dropped.add("\\".join(p[:2]))
            continue
        view = ["Wow6432Node"] if arch == "i386" and p[1].lower() in VIEW_TOP else []
        kept.append((["Software", "Classes"] + view + p[1:], n, v))
    if not kept:
        raise SystemExit(f"{path}: nothing registered")
    found = {p[2].upper() for p, _, _ in entries if len(p) > 2 and p[1].lower() == "clsid"}
    if wanted and wanted - found:
        raise SystemExit(f"{path}: no registration for {', '.join(sorted(wanted - found))}")
    return kept, dropped


def seeded_values(path: Path):
    """{lowercased key line: set of lowercased value names} of a seeded .reg file."""
    keys, cur = {}, None
    for line in path.read_text(encoding="latin-1").splitlines():
        m = re.match(r"\[(.*)\](?: \d+)?$", line)
        if m:
            cur = keys.setdefault(m.group(1).lower(), set())
        elif cur is not None and (m := re.match(r'(@|"(?:[^"\\]|\\.)*")=', line)):
            cur.add(m.group(1).lower())
    return keys


def escape(s, specials):
    if any(ord(c) < 32 or ord(c) > 127 for c in s):
        raise ValueError(f"non-ASCII registry text {s!r}")
    return "".join("\\" + c if c == "\\" or c in specials else c for c in s)


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--repo-root", type=Path, default=Path(__file__).resolve().parent.parent)
    ap.add_argument("--out", type=Path, help="output file (default src/main/res/raw/com_classes.reg)")
    args = ap.parse_args()
    pe_dir = args.repo_root / "src/main/assets/wine/lib/wine"
    raw_dir = args.repo_root / "src/main/res/raw"
    out = args.out or raw_dir / "com_classes.reg"

    keys = {}  # lowercased path -> (path, {lowercased value name: (name, data, source)})
    overrides = set()
    for name, wanted in MODULES.items():
        for arch in ("aarch64", "i386"):
            f = pe_dir / f"{arch}-windows" / name
            if not f.exists():
                sys.exit(f"{f} is not packed; drop it from MODULES or ship it")
            kept, dropped = module_entries(f, arch, wanted)
            if arch == "aarch64" and dropped:
                print(f"{name}: dropped {', '.join(sorted(dropped))}", file=sys.stderr)
            for path, vname, data in kept:
                ident = "\\".join(path).lower()
                _, values = keys.setdefault(ident, (path, {}))
                if vname is None:
                    continue
                # Later scripts override earlier ones, as when wine applies them in
                # turn (wineboot registers modules alphabetically, so msxml6's
                # typelib wins the interfaces msxml/msxml3 share with it).
                old = values.get(vname.lower())
                if old and old[1] != data and old[2] != name:
                    overrides.add(f"{old[2]} -> {name}")
                values[vname.lower()] = (vname, data, name)

    for o in sorted(overrides):
        print(f"values overridden: {o}", file=sys.stderr)

    # Values ole_marshalers.reg already seeds (mostly the same interface keys)
    # are left to it: it is appended first and carries the proxy-stubs the
    # iLok install was verified with.
    seeded = seeded_values(raw_dir / "ole_marshalers.reg")
    lines = [";; Generated by scripts/gen-com-classes-reg.py from wine's own registration",
             ";; scripts (WINE_REGISTRY resources). Do not edit by hand.", ""]
    skipped = 0
    for path, values in keys.values():
        key = "\\\\".join(escape(p, "[]") for p in path)
        have = seeded.get(key.lower())
        if have is not None:
            label_of = {v: "@" if v == "@" else '"' + escape(v, '"').lower() + '"' for v in values}
            skipped += sum(label_of[v] in have for v in values)
            values = {v: d for v, d in values.items() if label_of[v] not in have}
            if not values:
                continue
        # Bare container keys (e.g. HKCR\CLSID) are created with their subkeys.
        if not values and any(k.startswith("\\".join(path).lower() + "\\") for k in keys):
            continue
        lines.append(f"[{key}] {TIMESTAMP}")
        for vname, data, _ in values.values():
            label = "@" if vname == "@" else '"' + escape(vname, '"') + '"'
            lines.append(label + '="' + escape(data, '"') + '"')
        lines.append("")
    print(f"{skipped} values left to ole_marshalers.reg", file=sys.stderr)
    digest = hashlib.sha256("\n".join(lines).encode()).hexdigest()[:16]
    lines += [f"[{SENTINEL_KEY}] {TIMESTAMP}", f'"{SENTINEL_VALUE}"="{digest}"', ""]
    out.write_text("\n".join(lines))
    print(f"wrote {out} ({sum(line.startswith('[') for line in lines)} keys, sentinel {digest})")


if __name__ == "__main__":
    main()
