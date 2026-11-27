# Plant a bug in core.js, rebuild, run selected cases, expect failures, restore.
import run_tests as R, subprocess, json, os, sys, shutil
core = os.path.join(R.HERE, "..", "src", "core.js"); orig = open(core).read()
def run(names):
    out = []
    for c in [x for x in R.CASES if any(n in x["name"] for n in names)]:
        cj = os.path.join(R.WORK, "m.json"); op = os.path.join(R.WORK, "m")
        if os.path.exists(op + ".json"): os.remove(op + ".json")
        json.dump({"files": c["files"], "settings": c["settings"], "out": op}, open(cj, "w"))
        subprocess.run(["node", os.path.join(R.HERE, "driver.js"), cj], capture_output=True)
        res = json.load(open(op + ".json"))
        terms = []
        for fp in c["files"]: terms += R.oracle_parse(fp)
        s = c["settings"]; exp = R.oracle_select(terms, s.get("metric", "adjP"), float(s.get("cut", "0.05")), s.get("minGenes", 1), s.get("topN", 0))
        if not res.get("zip"): out.append(f"{c['name']}: CAUGHT by in-tool verification (download blocked)")
        else:
            f = R.check_bundle(res, exp, c, terms)
            out.append(f"{c['name']}: " + (f"CAUGHT by test oracle: {f[0]}" if f else "NOT caught"))
    return out
MUTS = [
  ("cutoff uses < instead of <=", 'else if (!(v <= o.cutoff)) reasons.set(k, "above cutoff");', 'else if (!(v < o.cutoff)) reasons.set(k, "above cutoff");', ["boundary"]),
  ("selection silently drops one passing term", "  cand.sort(compareTerms(o.metric));", "  cand.sort(compareTerms(o.metric)); if (cand.length > 2) cand.pop();", ["basic tab file"]),
  ("gene list split only on commas", 'const sep = gRaw.includes(";") ? ";" : gRaw.includes(",") ? "," : gRaw.includes("|") ? "|" : null;', 'const sep = ",";', ["basic tab file"]),
  ("numbers rounded on export", '  return String(v).replace(/[\\t\\r\\n]+/g, " ");\n}', '  return typeof v === "number" ? String(+v.toPrecision(3)) : String(v).replace(/[\\t\\r\\n]+/g, " ");\n}', ["basic tab file"]),
  ("whole-number Double columns written as integers in nodes.tsv", 'return v.toFixed(1);', 'return String(v);', ["REAL Enrichr export: KEGG_2021_Human"]),
  ("one edge dropped from cyjs", "  const edges = net.edges.map((e, i) => {", "  const edges = net.edges.slice(1).map((e, i) => {", ["basic tab file"]),
  ("Enrichr column dropped from nodes", "    nodes.set(id, {\n      name: id, label: t.term,", "    delete t.meta['Odds Ratio']; nodes.set(id, {\n      name: id, label: t.term,", ["basic tab file"]),
  ("gene degree centrality uses wrong denominator", "degree_centrality: deg / nTermsOut,", "degree_centrality: deg / (nTermsOut + 1),", ["basic tab file"]),
  ("gene colour ignores degree", 'node_color: mix("#b9d7f0", "#14548f", s), label_size: 10', 'node_color: mix("#b9d7f0", "#14548f", 1 - s), label_size: 10', ["basic tab file"]),
  ("term degree centrality uses wrong denominator", "degree_centrality: t.n / nGenesOut,", "degree_centrality: t.n / (nGenesOut + 1),", ["basic tab file"]),
]
try:
    for name, a, b, cases in MUTS:
        assert orig.count(a) == 1, a
        open(core, "w").write(orig.replace(a, b)); subprocess.run([sys.executable, os.path.join(R.HERE, "..", "src", "build.py")], capture_output=True)
        for line in run(cases): print(f"[{name}] {line}", flush=True)
finally:
    open(core, "w").write(orig); subprocess.run([sys.executable, os.path.join(R.HERE, "..", "src", "build.py")])
