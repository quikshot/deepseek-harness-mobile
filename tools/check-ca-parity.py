#!/usr/bin/env python3
"""Comprova els fitxers values-ca/ contra els de values/ (claus, ordre, marcadors, escapes).

Ús:
  python3 tools/check-ca-parity.py                      # tots els .xml existents a values-ca/
  python3 tools/check-ca-parity.py values-ca/x.xml ...  # fitxers concrets (camins relatius o absoluts)
  python3 tools/check-ca-parity.py --partial "values-ca/.part-1-strings.xml:values/strings.xml"
        # mode parcial: només es comparen les claus presents al fitxer ca
        # (per a meitats d'un mateix fitxer; <arg-ca>:<arg-base> dins de res/)
Codi de sortida 0 si tot és net.
"""
import sys, os, re
from xml.dom import minidom

RES = "app/src/main/res"
MARK = re.compile(r"%(?:\d+\$)?[sd@]")

def parse(path):
    doc = minidom.parse(path)
    out = {}
    order = []
    for tag in ("string", "plurals"):
        for node in doc.getElementsByTagName(tag):
            if tag == "string" and node.getAttribute("translatable") == "false":
                continue
            name = node.getAttribute("name")
            out[name] = node.toxml()
            order.append(name)
    # preserve document order
    doc_order = []
    seen = set()
    for node in doc.documentElement.childNodes:
        if node.nodeType == node.ELEMENT_NODE and node.tagName in ("string", "plurals"):
            n = node.getAttribute("name")
            if n in out and n not in seen:
                seen.add(n)
                doc_order.append(n)
    return out, doc_order

def check(rel_ca, rel_base, partial):
    errors = []
    base_path = os.path.join(RES, rel_base)
    ca_path = os.path.join(RES, rel_ca)
    if not os.path.isfile(ca_path):
        return [f"{rel_ca}: no existeix"]
    base, base_order = parse(base_path)
    ca, ca_order = parse(ca_path)
    missing = [k for k in base_order if k not in ca]
    extra = [k for k in ca if k not in base]
    if missing and not partial:
        errors.append(f"{rel_ca}: claus que falten: {', '.join(missing)}")
    if extra:
        errors.append(f"{rel_ca}: claus inesperades: {', '.join(extra)}")
    common = [k for k in ca_order if k in base]
    base_common = [k for k in base_order if k in ca]
    if common != base_common:
        errors.append(f"{rel_ca}: l'ordre de les claus no coincideix amb l'anglès")
    for k in sorted(set(base) & set(ca)):
        b, c = base[k], ca[k]
        mb = MARK.findall(re.sub(r"<item[^>]*>", " ", b))
        mc = MARK.findall(re.sub(r"<item[^>]*>", " ", c))
        if mb != mc:
            errors.append(f"{rel_ca}/{k}: marcadors diferents o en altre ordre: en={mb} ca={mc}")
        if "<plurals" in b:
            qc = sorted(set(re.findall(r'quantity="(\w+)"', c)))
            if qc != ["one", "other"]:
                errors.append(f"{rel_ca}/{k}: quantities ca={qc} (han de ser one+other)")
    with open(ca_path, encoding="utf-8") as fh:
        raw = fh.read()
    for i, line in enumerate(raw.splitlines(), 1):
        stripped = re.sub(r"<!--.*?-->", "", line)
        unescaped = re.sub(r"\\'", "", stripped)
        if "'" in unescaped:
            errors.append(f"{rel_ca}:{i}: apòstrof no escapat")
        if "—" in unescaped:
            errors.append(f"{rel_ca}:{i}: conté un guió emdash")
    if raw and not raw.endswith("\n"):
        errors.append(f"{rel_ca}: falta el salt de línia final")
    if raw.endswith("\n\n"):
        errors.append(f"{rel_ca}: massa salts de línia finals")
    return errors

def main():
    args = sys.argv[1:]
    partial = False
    if args and args[0] == "--partial":
        partial = True
        args = args[1:]
    if args:
        pairs = []
        for a in args:
            if ":" in a and not re.match(r"^[A-Za-z]:", a):
                ca, base = a.split(":", 1)
            elif "/values/" in a or a.startswith("values/"):
                ca = a.replace("values/", "values-ca/")
                base = a
            elif "/values-ca/" in a or a.startswith("values-ca/"):
                ca = a
                base = a.replace("values-ca/", "values/")
            else:
                ca = base = a
            pairs.append((ca.replace(RES + "/", ""), base.replace(RES + "/", "")))
    else:
        ca_dir = os.path.join(RES, "values-ca")
        names = sorted(os.listdir(ca_dir)) if os.path.isdir(ca_dir) else []
        pairs = [
            (f"values-ca/{r}", f"values/{r}")
            for r in names
            if r.endswith(".xml") and os.path.isfile(os.path.join(RES, "values", r))
        ]
    bad = 0
    for rel_ca, rel_base in pairs:
        errs = check(rel_ca, rel_base, partial)
        for e in errs:
            print(e)
        bad += len(errs)
    print(f"revisats {len(pairs)} fitxers, {bad} errors")
    sys.exit(1 if bad else 0)

if __name__ == "__main__":
    main()
