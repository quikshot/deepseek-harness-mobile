#!/usr/bin/env python3
"""
Quantitative overlap between the mobile app's English strings and the
DeepSeek Harness web GUI's English dictionaries (+ Catalan coverage).

Usage: python3 tools/overlap-analysis.py
"""
import json
import os
import re
import sys
import xml.etree.ElementTree as ET
from difflib import SequenceMatcher

MOBILE = "/home/quikshot/projectes/deepseek-harness-mobile"
DSH = "/home/quikshot/projectes/dsh-no-telemetry/dsh-0.2.2-rc.5"

# --------------------------------------------------------------------------
# normalization
# --------------------------------------------------------------------------

ANDROID_PLACEHOLDER = re.compile(
    r"%(?:\d+\$)?[a-zA-Z]")          # %s, %1$s, %d, %2$d ...
DSH_PLACEHOLDER = re.compile(r"\{\s*\w+\s*\}")       # {count}, {name}
HTML_ENTITY = re.compile(r"&\w+;|&#\d+;")
WS = re.compile(r"\s+")


def unescape_android(t: str) -> str:
    """Undo Android XML/resource escaping."""
    t = t.replace("\\n", " ").replace("\\t", " ").replace("\\r", " ")
    t = t.replace("\\'", "'").replace('\\"', '"').replace("\\\\", "\\")
    t = html_unescape(t)
    return t


def html_unescape(t: str) -> str:
    for ent, ch in (("&amp;", "&"), ("&lt;", "<"), ("&gt;", ">"),
                    ("&quot;", '"'), ("&apos;", "'"), ("&#10;", " ")):
        t = t.replace(ent, ch)
    return t


def normalize(t: str) -> str:
    """Fold placeholders and whitespace so wording can be compared."""
    t = unescape_android(t)
    t = DSH_PLACEHOLDER.sub("§", t)
    t = ANDROID_PLACEHOLDER.sub("§", t)
    t = WS.sub(" ", t).strip()
    # punctuation-insensitive-ish: strip trailing period and quotes only
    t = t.strip("\"'“”«»")
    return t


# --------------------------------------------------------------------------
# (a) mobile English strings
# --------------------------------------------------------------------------

def parse_android_res_dir(path: str, glob_files):
    """Return {key: text} for <string>/<plurals><item> entries."""
    out = {}
    plurals = {}
    for f in sorted(glob_files):
        try:
            root = ET.parse(f).getroot()
        except ET.ParseError as e:
            print(f"  !! parse error {f}: {e}", file=sys.stderr)
            continue
        for el in root:
            tag = el.tag
            name = el.get("name")
            if not name:
                continue
            if tag == "string":
                out[name] = "".join(el.itertext())
            elif tag == "plurals":
                items = {}
                for it in el.findall("item"):
                    items[it.get("quantity")] = "".join(it.itertext())
                plurals[name] = items
                # also register the individual forms for text matching
                for q, v in items.items():
                    out[f"{name}[{q}]"] = v
    return out, plurals


def mobile_strings():
    res = os.path.join(MOBILE, "app/src/main/res/values")
    files = [os.path.join(res, n) for n in os.listdir(res)
             if n.startswith("strings") and n.endswith(".xml")]
    app_strings, app_plurals = parse_android_res_dir(res, files)

    shared_dir = os.path.join(
        MOBILE, "sharedUi/src/commonMain/composeResources/values")
    sfiles = [os.path.join(shared_dir, n) for n in os.listdir(shared_dir)
              if n.startswith("strings") and n.endswith(".xml")]
    shared_strings, shared_plurals = parse_android_res_dir(shared_dir, sfiles)

    return app_strings, app_plurals, shared_strings, shared_plurals


# --------------------------------------------------------------------------
# (b) DSH web dictionaries
# --------------------------------------------------------------------------

LOCALE_NAME = re.compile(r"^[a-z]{2}(?:[-_][A-Za-z]{2,4})?$")


def find_blocks(text: str):
    """Yield (locale, block_body) for every top-level `export const <loc>... = {`.

    Also handles object-literal locales nested as `  en: { ... },` (rare).
    """
    for m in re.finditer(
            r"(?m)^export const (?P<loc>[a-zA-Z][a-zA-Z0-9_]*)\s*"
            r"(?::[^=]*)?=\s*\{", text):
        loc = m.group("loc")
        if not LOCALE_NAME.match(loc):
            continue
        start = m.end() - 1  # at '{'
        depth = 0
        i = start
        n = len(text)
        in_str = None
        esc = False
        while i < n:
            c = text[i]
            if in_str:
                if esc:
                    esc = False
                elif c == "\\":
                    esc = True
                elif c == in_str:
                    in_str = None
            else:
                if c in ("'", '"', "`"):
                    in_str = c
                elif c == "{":
                    depth += 1
                elif c == "}":
                    depth -= 1
                    if depth == 0:
                        break
            i += 1
        yield loc, text[start + 1:i]


def parse_entries(body: str):
    """Extract {key: value} from an object body of single/multi-line string literals."""
    out = {}
    i = 0
    n = len(body)
    while i < n:
        # find a key
        while i < n and body[i] in " \t\r\n,":
            i += 1
        if i >= n:
            break
        if body[i] == "/" and i + 1 < n and body[i + 1] == "/":
            j = body.find("\n", i)
            i = n if j < 0 else j + 1
            continue
        m = re.match(r"'([^']*)'|\"([^\"]*)\"|([A-Za-z_$][\w$]*)", body[i:])
        if not m:
            i += 1
            continue
        key = m.group(1) or m.group(2) or m.group(3)
        i += m.end()
        # expect ':'
        while i < n and body[i] in " \t\r\n":
            i += 1
        if i >= n or body[i] != ":":
            continue
        i += 1
        while i < n and body[i] in " \t\r\n":
            i += 1
        # read the value: possibly a concatenation of string literals
        parts = []
        ok = True
        while i < n:
            if body[i] in "'\"`":
                quote = body[i]
                j = i + 1
                while j < n:
                    if body[j] == "\\":
                        j += 2
                        continue
                    if body[j] == quote:
                        break
                    j += 1
                raw = body[i + 1:j]
                parts.append(dequote(raw))
                i = j + 1
            elif body[i] == "$" or body[i].isalpha() or body[i] in "_{(":
                # identifier / expression: skip to top-level , or }
                depth = 0
                j = i
                while j < n:
                    c = body[j]
                    if c in "({[":
                        depth += 1
                    elif c in ")}]":
                        depth -= 1
                    elif c == "," and depth == 0:
                        break
                    elif c == "\n" and depth == 0 and j > i:
                        # could be a multi-line concatenation; peek next non-ws
                        k = j
                        while k < n and body[k] in " \t\r\n":
                            k += 1
                        if k < n and body[k] == "+":
                            j = k
                        else:
                            break
                    j += 1
                expr = body[i:j].strip()
                if not parts:
                    parts.append(("CONST", expr))
                i = j
            else:
                ok = False
                break
            # continuation with '+'
            k = i
            while k < n and body[k] in " \t\r\n":
                k += 1
            if k < n and body[k] == "+":
                i = k + 1
                while i < n and body[i] in " \t\r\n":
                    i += 1
                continue
            break
        if ok and parts:
            if len(parts) == 1 and isinstance(parts[0], tuple):
                out.setdefault(key, ("CONST", parts[0][1]))
            else:
                out.setdefault(key, "".join(
                    p if isinstance(p, str) else "" for p in parts))
    return out


ESCAPES = {"n": " ", "t": " ", "r": " ", "\\": "\\", "'": "'", '"': '"',
           "`": "`", "$": "$"}


def dequote(raw: str) -> str:
    out = []
    i = 0
    while i < len(raw):
        c = raw[i]
        if c == "\\" and i + 1 < len(raw):
            nx = raw[i + 1]
            if nx == "u":
                try:
                    out.append(chr(int(raw[i + 2:i + 6], 16)))
                    i += 6
                    continue
                except ValueError:
                    pass
            out.append(ESCAPES.get(nx, nx))
            i += 2
            continue
        out.append(c)
        i += 1
    return "".join(out)


def dsh_locales_ts():
    """{namespace_path: {locale: {key: text}}} from src/client/locales.ts."""
    result = {}
    for dirpath, dirnames, filenames in os.walk(os.path.join(DSH, "packages")):
        if "node_modules" in dirpath or "/lib/" in dirpath + "/":
            continue
        dirnames[:] = [d for d in dirnames if d != "node_modules" and d != "lib"]
        for fn in filenames:
            if fn not in ("locales.ts",):
                continue
            p = os.path.join(dirpath, fn)
            rel = os.path.relpath(p, DSH)
            if "/lib/" in rel:
                continue
            text = open(p, encoding="utf-8").read()
            # NS constant, for readable keys
            mns = re.search(r"export const NS = ['\"]([^'\"]+)['\"]", text)
            ns = mns.group(1) if mns else rel.split("/")[2]
            locales = {}
            consts = {}
            for lc, body in find_blocks(text):
                entries = parse_entries(body)
                locales[lc] = entries
            # resolve CONST values from top-level `const NAME = '...'`
            for m in re.finditer(r"(?m)^(?:export )?const ([A-Z][A-Z0-9_]*) = "
                                 r"('(?:[^'\\]|\\.)*'|\"(?:[^\"\\]|\\.)*\")", text):
                consts[m.group(1)] = dequote(m.group(2)[1:-1])
            for lc, entries in locales.items():
                resolved = {}
                for k, v in entries.items():
                    if isinstance(v, tuple):
                        resolved[k] = consts.get(v[1], "")
                    else:
                        resolved[k] = v
                locales[lc] = resolved
            if locales:
                result[rel] = {"ns": ns, "locales": locales}
    return result


def dsh_metadata_json():
    """{dir: {locale: {key: text}}} from packages/**/locale/**.json"""
    result = {}
    for dirpath, dirnames, filenames in os.walk(os.path.join(DSH, "packages")):
        if "node_modules" in dirpath:
            continue
        dirnames[:] = [d for d in dirnames if d != "node_modules" and d != "lib"]
        if os.path.basename(dirpath) != "locale":
            continue
        locales = {}
        for fn in filenames:
            if not fn.endswith(".json"):
                continue
            lc = fn[:-5]
            if not LOCALE_NAME.match(lc):
                continue
            try:
                data = json.load(open(os.path.join(dirpath, fn), encoding="utf-8"))
            except Exception:
                continue
            flat = {}

            def walk(v, key=""):
                if isinstance(v, str):
                    if v.strip():
                        flat[key] = v
                elif isinstance(v, dict):
                    for k, c in v.items():
                        walk(c, f"{key}.{k}" if key else k)
                elif isinstance(v, list):
                    for idx, c in enumerate(v):
                        walk(c, f"{key}.{idx}")
            walk(data)
            locales[lc] = flat
        if locales:
            result[os.path.relpath(dirpath, DSH)] = locales
    return result


# --------------------------------------------------------------------------
# main
# --------------------------------------------------------------------------

def shingles(s, n=4):
    s = s.lower()
    if len(s) <= n:
        return {s} if s else set()
    return {s[i:i + n] for i in range(len(s) - n + 1)}


def build_index(corpus):
    idx = {}
    for k in corpus:
        for sh in shingles(k):
            idx.setdefault(sh, []).append(k)
    return idx


def best_match(text, corpus, index):
    sh = shingles(text)
    if not sh:
        return None, 0.0
    counts = {}
    for s in sh:
        for dn in index.get(s, ()):
            counts[dn] = counts.get(dn, 0) + 1
    need = max(1, int(0.5 * min(len(sh), max(1, len(text) // 4))))
    best, best_r = None, 0.0
    for dn, c in counts.items():
        if c < need:
            continue
        sm = SequenceMatcher(None, text, dn)
        if sm.real_quick_ratio() <= best_r or sm.quick_ratio() <= best_r:
            continue
        r = sm.ratio()
        if r > best_r:
            best_r, best = r, dn
    return best, best_r


def norm_map(pairs):
    """[(key, text)] -> {normalized_text: (key, raw_text)}"""
    out = {}
    for k, v in pairs:
        n = normalize(v)
        if n:
            out.setdefault(n, (k, v.strip()))
    return out


def report_overlap(label, mobile_items, corpus, corpus_ca):
    index = build_index(corpus)
    exact, near = [], []
    for mk, mv in mobile_items:
        n = normalize(mv)
        if not n:
            continue
        if n in corpus:
            dk, dv = corpus[n]
            exact.append((mk, mv.strip(), dk, dv, corpus_ca.get(n)))
            continue
        bk, br = best_match(n, corpus, index)
        if bk and br > 0.8:
            dk, dv = corpus[bk]
            near.append((mk, mv.strip(), dk, dv, corpus_ca.get(bk), br))
    near.sort(key=lambda x: -x[5])
    tot = len(mobile_items)
    eca = sum(1 for e in exact if e[4])
    nca = sum(1 for e in near if e[4])
    print(f"\n  [{label}]  comparats {tot}")
    print(f"    Exactes (normalitzant espais/placeholder): "
          f"{len(exact):4d}  ({100.0*len(exact)/max(1,tot):.2f}%)")
    print(f"      - amb catala ja escrit                : "
          f"{eca:4d}  ({100.0*eca/max(1,len(exact)):.1f}%)")
    print(f"    Semblants (0.80 < ratio difflib <= 1.0) : "
          f"{len(near):4d}  ({100.0*len(near)/max(1,tot):.2f}%)")
    print(f"      - amb catala ja escrit                : "
          f"{nca:4d}  ({100.0*nca/max(1,len(near)):.1f}%)")
    # stricter: only strings long enough to be real sentences
    long_e = [e for e in exact if len(e[1]) >= 16]
    long_n = [e for e in near if len(e[1]) >= 16]
    print(f"    (filtre cadenes >= 16 caracters: exactes "
          f"{len(long_e)}, semblants {len(long_n)})")
    return exact, near


def main():
    print("=" * 78)
    print("(a) MOBILE ENGLISH STRINGS  (values/ = default = English)")
    print("=" * 78)
    app_s, app_p, shared_s, shared_p = mobile_strings()
    app_plain = {k: v for k, v in app_s.items() if "[" not in k}
    shared_plain = {k: v for k, v in shared_s.items() if "[" not in k}
    print(f"app/src/main/res/values/strings*.xml   : "
          f"{len(app_plain)} <string> + {len(app_p)} <plurals> "
          f"({len(app_s)-len(app_plain)} formes)")
    print(f"sharedUi/.../values/strings.xml        : "
          f"{len(shared_plain)} <string> + {len(shared_p)} <plurals> "
          f"({len(shared_s)-len(shared_plain)} formes)")
    all_mobile = dict(app_s)
    overlap_keys = sorted(k for k in shared_s if k in app_s)
    same_text = [k for k in overlap_keys
                 if normalize(app_s[k]) == normalize(shared_s[k])]
    all_mobile.update(shared_s)
    print(f"TOTAL claus mobil (union deduplicada)  : {len(all_mobile)}")
    print(f"  nomes app    : {len([k for k in app_s if k not in shared_s])}")
    print(f"  nomes sharedUi: {len([k for k in shared_s if k not in app_s])}")
    print(f"  a banda i banda: {len(overlap_keys)} "
          f"(mateix text: {len(same_text)})")
    diffs = [(k, app_s[k], shared_s[k]) for k in overlap_keys
             if normalize(app_s[k]) != normalize(shared_s[k])]
    if diffs:
        print("  claus compartides amb text DISTINT:")
        for k, a, b in diffs[:10]:
            print(f"    {k}: app={a.strip()[:48]!r} sharedUi={b.strip()[:48]!r}")

    locales_of_app = sorted(d for d in os.listdir(
        os.path.join(MOBILE, "app/src/main/res")) if d.startswith("values"))
    print(f"  carpetes de locale al mou: {' '.join(locales_of_app)}")

    print()
    print("=" * 78)
    print("(b) DSH WEB DICTIONARIES")
    print("=" * 78)
    ts = dsh_locales_ts()
    meta = dsh_metadata_json()
    per_locale = {}
    for rel, ent in ts.items():
        for lc, d in ent["locales"].items():
            per_locale[lc] = per_locale.get(lc, 0) + len(d)
    print(f"src/client/locales.ts analitzats : {len(ts)}")
    print("  claus per idioma al GUI web (locales.ts):")
    for lc in sorted(per_locale, key=lambda x: -per_locale[x]):
        print(f"    {lc:5s} {per_locale[lc]}")
    mlocale = {}
    for rel, d in meta.items():
        for lc, e in d.items():
            mlocale[lc] = mlocale.get(lc, 0) + len(e)
    print(f"directoris locale/**/*.json      : {len(meta)} (metadades "
          f"plugins/bundles)")
    print("  claus per idioma al metadades:")
    for lc in sorted(mlocale, key=lambda x: -mlocale[x]):
        print(f"    {lc:5s} {mlocale[lc]}")

    # corpora -------------------------------------------------------------
    ui_en, ui_ca = {}, {}
    for rel, ent in ts.items():
        ns = ent["ns"]
        en = ent["locales"].get("en", {})
        ca = ent["locales"].get("ca", {})
        pairs = [(f"{ns}.{k}", v) for k, v in en.items()]
        for n, (k, v) in norm_map(pairs).items():
            ui_en.setdefault(n, (k, v))
        for k, v in en.items():
            n = normalize(v)
            if n and n not in ui_ca:
                t = ca.get(k, "")
                ui_ca[n] = t.strip() or None

    md_en, md_ca = {}, {}
    for rel, d in meta.items():
        en = d.get("en", {})
        ca = d.get("ca", {})
        pairs = [(f"{rel}/{k}", v) for k, v in en.items()]
        for n, (k, v) in norm_map(pairs).items():
            md_en.setdefault(n, (k, v))
        for k, v in en.items():
            n = normalize(v)
            if n and n not in md_ca:
                t = ca.get(k, "")
                md_ca[n] = t.strip() or None

    combined_en = dict(md_en)
    combined_en.update(ui_en)
    combined_ca = dict(md_ca)
    combined_ca.update(ui_ca)

    print()
    print(f"  textos anglesos DISTINTS normalitzats:")
    print(f"    diccionaris GUI web : {len(ui_en)}")
    print(f"    metadades plugins   : {len(md_en)}")
    print(f"    total corpus DSH    : {len(combined_en)}")

    mobile_items = [(k, v) for k, v in all_mobile.items()
                    if "[" not in k or k.endswith("[other]")]
    print(f"\n  textos mobils a comparar: {len(mobile_items)}")

    print()
    print("=" * 78)
    print("(c) COINCIDENCIES  movil EN  vs  DSH EN")
    print("=" * 78)
    e1, n1 = report_overlap("diccionaris GUI web (locales.ts)",
                            mobile_items, ui_en, ui_ca)
    e2, n2 = report_overlap("metadades plugins (locale/*.json)",
                            mobile_items, md_en, md_ca)
    e3, n3 = report_overlap("CORPUS COMPLET DSH",
                            mobile_items, combined_en, combined_ca)

    print("\n  --- exemples de coincidencia EXACTA (corpus complet) ---")
    for mk, mv, dk, dv, cat in e3[:30]:
        print(f"    {mk}  ->  {dk}")
        print(f"       EN mob : {mv[:88]}")
        print(f"       EN dsh : {dv[:88]}")
        print(f"       CA dsh : {(cat or '(CAP)')[:88]}")
    print("\n  --- exemples de coincidencia SEMBLANT (mes bones 25) ---")
    for mk, mv, dk, dv, cat, r in n3[:25]:
        print(f"    {mk}  ->  {dk}  ratio={r:.3f}")
        print(f"       EN mob : {mv[:88]}")
        print(f"       EN dsh : {dv[:88]}")
        print(f"       CA dsh : {(cat or '(CAP)')[:88]}")

    print()
    print("=" * 78)
    print("(d) CATALA: quanta feina estalvia realment el `ca` del DSH")
    print("=" * 78)
    hit_keys = {e[0] for e in e3} | {e[0] for e in n3}
    hit_ca = {e[0] for e in e3 if e[4]} | {e[0] for e in n3 if e[4]}
    tot = len(mobile_items)
    print(f"  textos del mou                         : {tot}")
    print(f"  reutilitzables del DSH (exactes+sembl.) : {len(hit_keys)} "
          f"({100.0*len(hit_keys)/max(1,tot):.1f}%)")
    print(f"  ...que ja tenen catala escrit al DSH    : {len(hit_ca)} "
          f"({100.0*len(hit_ca)/max(1,tot):.2f}% del total del mou)")
    print(f"  a traduir ex novo                      : {tot-len(hit_ca)} "
          f"({100.0*(tot-len(hit_ca))/max(1,tot):.1f}%)")
    by_src = {"app": [0, 0, 0], "sharedUi": [0, 0, 0]}
    for k in app_plain:
        t = "app"
        by_src[t][2] += 1
        if k in hit_keys:
            by_src[t][0] += 1
        if k in hit_ca:
            by_src[t][1] += 1
    for k in shared_plain:
        by_src["sharedUi"][2] += 1
        if k in hit_keys:
            by_src["sharedUi"][0] += 1
        if k in hit_ca:
            by_src["sharedUi"][1] += 1
    for nm, (h, c, t) in by_src.items():
        print(f"  {nm:9s} reusable {h}/{t} = {100.0*h/max(1,t):.1f}%   "
              f"amb CA {c}/{t} = {100.0*c/max(1,t):.1f}%")

    print()
    print("=" * 78)
    print("(e) COBERTURA PRPIA DEL `ca` DEL DSH")
    print("=" * 78)
    en_t = ca_t = 0
    files_ca = 0
    for rel, ent in ts.items():
        en = ent["locales"].get("en", {})
        ca = ent["locales"].get("ca", {})
        if not en:
            continue
        hit = sum(1 for k in en
                  if str(ca.get(k, "")).strip()
                  and normalize(ca[k]) != normalize(en[k]))
        en_t += len(en)
        ca_t += hit
        if hit:
            files_ca += 1
    print(f"  fitxers locales.ts amb bloc `en`  : "
          f"{sum(1 for e in ts.values() if e['locales'].get('en'))}")
    print(f"  fitxers amb `ca` traduït          : {files_ca}")
    print(f"  claus GUI amb catala diferent de l'angles: {ca_t}/{en_t} "
          f"= {100.0*ca_t/max(1,en_t):.1f}%")
    me = mc = 0
    for rel, d in meta.items():
        en = d.get("en", {})
        ca = d.get("ca", {})
        me += len(en)
        mc += sum(1 for k in en
                  if str(ca.get(k, "")).strip()
                  and normalize(ca[k]) != normalize(en[k]))
    print(f"  claus metadades `en` amb catala   : {mc}/{me} "
          f"= {100.0*mc/max(1,me):.1f}%")

    out = {
        "counts": {
            "app_strings": len(app_plain), "app_plurals": len(app_p),
            "shared_strings": len(shared_plain),
            "shared_plurals": len(shared_p),
            "mobile_total_keys": len(all_mobile),
            "mobile_compared": len(mobile_items),
            "dsh_ui_files": len(ts), "dsh_meta_dirs": len(meta),
            "dsh_ui_en": len(ui_en), "dsh_md_en": len(md_en),
            "exact_ui": len(e1), "near_ui": len(n1),
            "exact_md": len(e2), "near_md": len(n2),
            "exact_all": len(e3), "near_all": len(n3),
            "reusable": len(hit_keys), "reusable_ca": len(hit_ca),
            "dsh_ui_ca_total": f"{ca_t}/{en_t}",
            "dsh_md_ca_total": f"{mc}/{me}",
        },
        "exact": [[mk, mv, dk, dv, cat or ""] for mk, mv, dk, dv, cat in e3],
        "near": [[mk, mv, dk, dv, cat or "", round(r, 4)]
                 for mk, mv, dk, dv, cat, r in n3],
        "shared_key_text_diffs": [[k, a.strip(), b.strip()]
                                  for k, a, b in diffs],
    }
    with open(os.path.join(MOBILE, "tools/overlap-result.json"), "w",
              encoding="utf-8") as fh:
        json.dump(out, fh, ensure_ascii=False, indent=1)
    print("\n  JSON detallat -> tools/overlap-result.json")


if __name__ == "__main__":
    main()
