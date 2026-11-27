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
  ("numbers rounded on export", 'function cell(v) { return isNull(v) ? "" : String(v)', 'function cell(v) { return isNull(v) ? "" : typeof v === "number" ? String(+v.toPrecision(3)) : String(v)', ["basic tab file"]),
  ("one edge dropped from cyjs", "  const edges = net.edges.map((e, i) => {", "  const edges = net.edges.slice(1).map((e, i) => {", ["basic tab file"]),
  ("Enrichr column dropped from nodes", "    nodes.set(id, {\n      name: id, label: t.term,", "    delete t.meta['Odds Ratio']; nodes.set(id, {\n      name: id, label: t.term,", ["basic tab file"]),
  ("gene degree centrality uses wrong denominator", "const dc = deg.map((d, i) => i < nT ? d / nG : d / nT);", "const dc = deg.map((d, i) => i < nT ? d / nG : d / (nT + 1));", ["basic tab file"]),
  ("gene colour ignores the metric", 'node_color: mix("#b9d7f0", "#14548f", s), node_border_width', 'node_color: mix("#b9d7f0", "#14548f", 1 - s), node_border_width', ["basic tab file"]),
  ("betweenness normalised wrongly", "const scale = n > 2 ? 1 / ((n - 1) * (n - 2)) : 0;", "const scale = n > 2 ? 2 / ((n - 1) * (n - 2)) : 0;", ["hubs by betweenness"]),
  ("betweenness misses shortest-path counts", "if (dist[w] === dist[v] + 1) { sigma[w] += sigma[v]; P[w].push(v); }", "if (dist[w] === dist[v] + 1) { sigma[w] = sigma[v]; P[w].push(v); }", ["hubs by betweenness"]),
  ("hub ties excluded", "v !== null && v >= threshold && v > 0", "v !== null && v > threshold && v > 0", ["basic tab file"]),
]
try:
    for name, a, b, cases in MUTS:
        assert orig.count(a) == 1, a
        open(core, "w").write(orig.replace(a, b)); subprocess.run([sys.executable, os.path.join(R.HERE, "..", "src", "build.py")], capture_output=True)
        for line in run(cases): print(f"[{name}] {line}", flush=True)
finally:
    open(core, "w").write(orig); subprocess.run([sys.executable, os.path.join(R.HERE, "..", "src", "build.py")])
