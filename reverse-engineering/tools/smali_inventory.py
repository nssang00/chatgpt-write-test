#!/usr/bin/env python3
"""Build a structural inventory of decoded Smali; never export method bodies."""
import argparse
import collections
import json
import pathlib
import re

CLASS = re.compile(r"^\.class\s+.*?(L[^;]+;)\s*$", re.M)
SUPER = re.compile(r"^\.(?:super|implements)\s+(L[^;]+;)", re.M)
METHOD = re.compile(r"^\.method\s+(.+)$", re.M)
INVOKE = re.compile(r"^\s*invoke-\S+\s+\{[^}]*\},\s*(L[^;]+;)->([^\s]+)", re.M)
FIELD = re.compile(r"^\.field\s+(.+)$", re.M)

def scan(root):
    classes = {}
    for p in sorted(root.rglob("*.smali")):
        s = p.read_text(encoding="utf-8", errors="replace")
        m = CLASS.search(s)
        if not m:
            continue
        name = m.group(1)
        if name in classes:
            raise ValueError("duplicate class: " + name)
        calls = collections.Counter((owner, member) for owner, member in INVOKE.findall(s))
        classes[name] = {
            "path": str(p.relative_to(root)),
            "parents": SUPER.findall(s),
            "methods": METHOD.findall(s),
            "fields": FIELD.findall(s),
            "calls": [{"owner": a, "member": b, "count": n} for (a,b),n in sorted(calls.items())],
        }
    return classes

def summarize(classes, seeds, depth):
    frontier = set(seeds)
    visited = set()
    for _ in range(depth + 1):
        current = (frontier & classes.keys()) - visited
        visited.update(current)
        frontier = {d for c in current for d in classes[c]["parents"] + [x["owner"] for x in classes[c]["calls"]]}
    return {
        "class_count": len(classes),
        "method_count": sum(len(c["methods"]) for c in classes.values()),
        "seeds": sorted(seeds),
        "unresolved_seeds": sorted(set(seeds)-classes.keys()),
        "depth": depth,
        "reachable_class_count": len(visited),
        "classes": {k: classes[k] for k in sorted(visited)},
    }

def main():
    p = argparse.ArgumentParser()
    p.add_argument("decoded", type=pathlib.Path)
    p.add_argument("--seed", action="append", required=True)
    p.add_argument("--depth", type=int, default=1, choices=range(0,6))
    p.add_argument("--out", type=pathlib.Path, required=True)
    a = p.parse_args()
    classes = scan(a.decoded)
    if not classes:
        p.error("No Smali classes found")
    report = summarize(classes, a.seed, a.depth)
    a.out.parent.mkdir(parents=True, exist_ok=True)
    a.out.write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print("classes:", report["class_count"], "reachable:", report["reachable_class_count"])
    return bool(report["unresolved_seeds"])

if __name__ == "__main__":
    raise SystemExit(main())
