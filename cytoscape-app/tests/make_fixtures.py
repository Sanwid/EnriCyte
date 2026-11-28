#!/usr/bin/env python3
"""
Generates the Java test fixtures from the web tool's end-to-end test cases (../../tests/run_tests.py).

Each case's input files are copied to src/test/resources/cases/NN/, and the INDEPENDENT Python oracle
(oracle_parse / oracle_select in run_tests.py, which shares no code with either tool) writes the expected
selection to src/test/resources/cases/cases.json. Real Enrichr exports in tests/real_data are referenced, not copied.

Run from anywhere:  python3 cytoscape-app/tests/make_fixtures.py
"""
import json, math, os, shutil, sys

HERE = os.path.dirname(os.path.abspath(__file__))
WEB_TESTS = os.path.normpath(os.path.join(HERE, "..", "..", "tests"))
OUT = os.path.normpath(os.path.join(HERE, "..", "src", "test", "resources", "cases"))
sys.path.insert(0, WEB_TESTS)
import run_tests as rt  # building the module writes the synthetic fixtures and fills rt.CASES; it does not run the GUI

MAX_COPY = 1_000_000  # bytes; larger synthetic fixtures (the 6000-term file) are left out of the repo
REAL = os.path.join(WEB_TESTS, "real_data")

def nan_none(x): return None if isinstance(x, float) and math.isnan(x) else x

if os.path.isdir(OUT): shutil.rmtree(OUT)
os.makedirs(OUT)
cases, skipped = [], []
for i, c in enumerate(rt.CASES):
    files = []
    if any(not p.startswith(REAL) and os.path.getsize(p) > MAX_COPY for p in c["files"]):
        skipped.append(c["name"]); continue
    d = os.path.join(OUT, f"{i:02d}")
    for j, p in enumerate(c["files"]):
        if p.startswith(REAL): files.append("real:" + os.path.basename(p))
        else:  # one sub-folder per file: two inputs of a case may share a file name (and the name sets the library)
            os.makedirs(os.path.join(d, str(j)), exist_ok=True)
            shutil.copyfile(p, os.path.join(d, str(j), os.path.basename(p)))
            files.append(f"{i:02d}/{j}/" + os.path.basename(p))
    terms, seen = [], set()
    for fp in (c["files"] if c["expect"] == "export" else []):
        for t in rt.oracle_parse(fp):
            k = (t["lib"], t["term"])
            if k in seen: continue
            seen.add(k); terms.append(t)
    s = c["settings"]
    cut = float(s["cut"]) if s.get("cut") and rt.NUM.match(s["cut"]) else 0.05
    exp = rt.oracle_select(terms, s.get("metric", "adjP"), cut, s.get("minGenes", 1), s.get("topN", 0))
    cases.append(dict(
        name=c["name"], files=files, settings={k: str(v) for k, v in s.items()}, expect=c["expect"], must=list(c["must"]),
        expected=[dict(lib=t["lib"], term=t["term"], genes=t["genes"], meta=t["meta"], cs=nan_none(t["cs"])) for t in exp]
        if c["expect"] == "export" else None))
json.dump(cases, open(os.path.join(OUT, "cases.json"), "w"), ensure_ascii=False, separators=(",", ":"))
print(f"{len(cases)} cases written to {OUT}; skipped (too large to commit): {skipped}")
