#!/usr/bin/env python3
"""
End-to-end tests for enricyte.html (the EnriCyte web tool).

Each case writes an input file, drives the real GUI in headless Chromium (driver.js),
clicks "Download everything", unzips the result and compares it with an INDEPENDENT
Python re-implementation of the selection rules (the "oracle" below). The oracle shares
no code with the tool.

Run:  python3 run_tests.py            (needs node + playwright + chromium)
"""
import csv, io, json, math, os, random, re, subprocess, sys, tempfile, zipfile, hashlib

HERE = os.path.dirname(os.path.abspath(__file__))
WORK = tempfile.mkdtemp(prefix="e2c_tests_")
NUM = re.compile(r"^[+-]?(\d+(\.\d*)?|\.\d+)([eE][+-]?\d+)?$")
NA = re.compile(r"^(na|nan|n/a|null|none|-|)$", re.I)
HDR = ["Term", "Overlap", "P-value", "Adjusted P-value", "Old P-value", "Old Adjusted P-value", "Odds Ratio", "Combined Score", "Genes"]

# ---------------------------------------------------------------- oracle
SYN = {
    "term": ["term", "termname", "name", "description", "pathway"],
    "lib": ["geneset", "library", "genesetlibrary", "genesets"],
    "p": ["pvalue", "pval", "p"],
    "adjP": ["adjustedpvalue", "adjpvalue", "padj", "padjusted", "qvalue", "fdr", "fdrqval", "adjp", "bhpvalue"],
    "cs": ["combinedscore"],
    "genes": ["genes", "overlappinggenes", "genelist", "overlapgenes"],
}
def n(s): return re.sub(r"[^a-z0-9]", "", s.lower())

def oracle_parse(path):
    raw = open(path, "rb").read()
    if raw[:2] == b"\xff\xfe": text = raw[2:].decode("utf-16-le")
    else:
        try: text = raw.decode("utf-8")
        except UnicodeDecodeError: text = raw.decode("cp1252")
    text = text.lstrip("﻿")
    first = re.split(r"\r\n|\n|\r", text, maxsplit=1)[0]
    if "\t" in first:
        rows = [l.split("\t") for l in re.split(r"\r\n|\n|\r", text) if l.strip()]
        def unq(f):
            if len(f) >= 2 and f[0] == '"' and f[-1] == '"':
                inner = f[1:-1]
                if '"' not in inner.replace('""', ""): return inner.replace('""', '"')
            return f
        rows = [[unq(f) for f in r] for r in rows]
    else:
        delim = ";" if first.count(";") > first.count(",") else ","
        rows = [r for r in csv.reader(io.StringIO(text.replace("\r\n", "\n")), delimiter=delim) if any(x.strip() for x in r)]
    H = [h.strip() for h in rows[0]]
    hn = [n(h) for h in H]
    col = {}
    for k, names in SYN.items():
        col[k] = next((hn.index(x) for x in names if x in hn), -1)
    lib_default = re.sub(r"_table$", "", re.sub(r"\.(txt|tsv|csv)$", "", os.path.basename(path), flags=re.I), flags=re.I)
    out = []
    for r in rows[1:]:
        while len(r) > len(H) and r[-1].strip() == "": r = r[:-1]
        if len(r) != len(H): continue
        term = re.sub(r"[\t\r\n]+", " ", r[col["term"]]).strip()
        if not term: continue
        g = re.sub(r"[\t\r\n]+", " ", r[col["genes"]]).strip()
        sep = ";" if ";" in g else "," if "," in g else "|" if "|" in g else None
        gl = [x.strip() for x in (g.split(sep) if sep else [g]) if x.strip()]
        genes = list(dict.fromkeys(gl))
        if not genes: continue
        def pv(i):
            if i < 0: return float("nan")
            s = r[i].strip()
            if not NUM.match(s): return float("nan")
            v = float(s)
            return v if 0 <= v <= 1 else float("nan")
        meta = {h: r[i].strip() for i, h in enumerate(H) if h}
        lib = r[col["lib"]].strip() if col["lib"] >= 0 and r[col["lib"]].strip() else lib_default
        cs = float(r[col["cs"]]) if col["cs"] >= 0 and NUM.match(r[col["cs"]].strip()) else float("nan")
        out.append(dict(term=term, lib=lib, p=pv(col["p"]), adjP=pv(col["adjP"]), cs=cs, genes=genes, meta=meta))
    # duplicates: identical → keep one; conflicting → drop all copies
    seen, keep, conflict = {}, [], set()
    for t in out:
        k = (t["lib"], t["term"])
        if k not in seen: seen[k] = t; keep.append(t)
        elif seen[k]["meta"] != t["meta"]: conflict.add(k)
    return [t for t in keep if (t["lib"], t["term"]) not in conflict]

def oracle_select(terms, metric="adjP", cut=0.05, min_genes=1, top_n=0):
    c = [t for t in terms if not math.isnan(t[metric]) and t[metric] <= cut and len(t["genes"]) >= min_genes]
    c.sort(key=lambda t: (t[metric], -(t["cs"] if not math.isnan(t["cs"]) else -math.inf), t["lib"], t["term"]))
    return c[:top_n] if top_n else c

# ---------------------------------------------------------------- read tool output
def read_tsv(s):
    lines = s.rstrip("\n").split("\n"); h = lines[0].split("\t")
    return h, [dict(zip(h, l.split("\t"))) for l in lines[1:] if l]

def check_bundle(res, expected, case, merged_terms):
    fails = []
    z = zipfile.ZipFile(res["zip"])
    if z.testzip() is not None: fails.append("zip CRC error")
    names = z.namelist()
    get = lambda suf: z.read(next(x for x in names if x.endswith(suf))).decode("utf-8")
    report = get("_REPORT.txt")
    # checksums in the report match the files
    for nm in names:
        if nm.endswith("_REPORT.txt"): continue
        h = hashlib.sha256(z.read(nm)).hexdigest()
        if f"{nm}  {h}" not in report: fails.append(f"report checksum mismatch for {nm}")
    if "Result: PASSED" not in report: fails.append("report does not say PASSED")
    eh, edges = read_tsv(get("_edges.tsv"))
    nh, nodes = read_tsv(get("_nodes.tsv"))
    cy = json.loads(get(".cyjs"))
    exp_pairs = {(t["term"], t["lib"], g) for t in expected for g in t["genes"]}
    got_pairs = {(e["term"], e["library"], e["gene"]) for e in edges}
    if len(edges) != len(exp_pairs): fails.append(f"edges.tsv rows {len(edges)} != expected {len(exp_pairs)}")
    if got_pairs != exp_pairs: fails.append(f"edge pairs differ: missing {list(exp_pairs - got_pairs)[:3]}, extra {list(got_pairs - exp_pairs)[:3]}")
    cpairs = {(e["data"]["term"], e["data"]["library"], e["data"]["gene"]) for e in cy["elements"]["edges"]}
    if cpairs != exp_pairs: fails.append("cyjs edge pairs differ from expected")
    # endpoints exist, ids unique
    ids = [x["data"]["id"] for x in cy["elements"]["nodes"]]
    if len(ids) != len(set(ids)): fails.append("duplicate node ids in cyjs")
    idset = set(ids)
    if not all(e["data"]["source"] in idset and e["data"]["target"] in idset for e in cy["elements"]["edges"]): fails.append("dangling edge in cyjs")
    if {x["name"] for x in nodes} != idset: fails.append("nodes.tsv names != cyjs ids")
    # term nodes carry every input column with the input value
    term_nodes = [x["data"] for x in cy["elements"]["nodes"] if x["data"]["type"] == "term"]
    if len(term_nodes) != len(expected): fails.append(f"{len(term_nodes)} term nodes, expected {len(expected)}")
    by = {(t["term"], t["lib"]): t for t in expected}
    for d in term_nodes:
        t = by.get((d["label"], d["library"]))
        if not t: fails.append(f"unexpected term node {d['label']}"); continue
        for col, raw in t["meta"].items():
            key = col if col in d or col.lower() not in RESERVED else None
            key = col if col in d else next((k for k in d if k.endswith(" " + col) and k.startswith("Enrichr")), None)
            if raw == "" or NA.match(raw):
                if key is not None and isinstance(d.get(key), (int, float)): fails.append(f"{t['term']}/{col}: NA became number")
                continue
            if key is None: fails.append(f"{t['term']}: column {col} missing on node"); continue
            v = d[key]
            if isinstance(v, (int, float)) and not isinstance(v, bool):
                if not NUM.match(raw) or float(raw) != v: fails.append(f"{t['term']}/{col}: {v!r} != {raw!r}")
            elif v != re.sub(r"[\t\r\n]+", " ", raw): fails.append(f"{t['term']}/{col}: {v!r} != {raw!r}")
    # gene nodes
    gene_nodes = [x["data"] for x in cy["elements"]["nodes"] if x["data"]["type"] == "gene"]
    if case.get("settings", {}).get("geneMode") == "copy":
        if len(gene_nodes) != len(exp_pairs): fails.append("copy mode: gene nodes != edges")
    else:
        exp_genes = {g for t in expected for g in t["genes"]}
        if {d["label"] for d in gene_nodes} != exp_genes or len(gene_nodes) != len(exp_genes): fails.append("shared mode: gene node set differs")
    # degree and degree centrality on the exported network; gene colour darkens with degree centrality
    nT = len(expected); cnt = {}
    for t in expected:
        for g in t["genes"]: cnt[g] = cnt.get(g, 0) + 1
    nG = len(cnt)
    lum = lambda h: sum(int(h[i:i + 2], 16) for i in (1, 3, 5))
    seen_dc = {}
    for d in gene_nodes:
        if d["label"] not in cnt: fails.append(f"unexpected gene node {d['label'][:40]}"); break
        if d.get("degree") != cnt[d["label"]] or abs(d.get("degree_centrality", -1) - cnt[d["label"]] / nT) > 1e-12:
            fails.append(f"gene {d['label']}: degree {d.get('degree')} / centrality {d.get('degree_centrality')} != {cnt[d['label']]} / {cnt[d['label']]}/{nT}"); break
        seen_dc.setdefault(round(d["degree_centrality"], 12), set()).add(d["node_color"].lower())
    if any(len(v) > 1 for v in seen_dc.values()): fails.append("genes with equal degree centrality have different colours")
    order = sorted(seen_dc)
    if any(lum(next(iter(seen_dc[a]))) < lum(next(iter(seen_dc[b]))) for a, b in zip(order, order[1:])): fails.append("gene colour does not darken with degree centrality")
    for d in term_nodes:
        t = by.get((d["label"], d["library"]))
        if t and (d.get("degree") != len(t["genes"]) or abs(d.get("degree_centrality", -1) - len(t["genes"]) / nG) > 1e-12): fails.append(f"term {d['label']}: degree centrality wrong"); break
    # column type consistency in cyjs
    cols = {}
    for x in cy["elements"]["nodes"]:
        for k, v in x["data"].items():
            cols.setdefault(k, set()).add("s" if isinstance(v, str) else "n")
    mixed = [k for k, v in cols.items() if len(v) > 1]
    if mixed: fails.append(f"cyjs columns with mixed types: {mixed}")
    # Double columns are written with a decimal point
    raw_cy = get(".cyjs")
    if re.search(r'"node_size":\s*\d+[,\n}]', raw_cy): fails.append("node_size written as integer")
    if '"shared_name"' in raw_cy.split('"elements"', 1)[1]: fails.append("cyjs elements carry shared_name (duplicates Cytoscape's 'shared name')")
    # table route: Cytoscape types a column from its text, so Double columns must not be all whole numbers
    PROB = re.compile(r"p[-_ .]?val|q[-_ .]?val|fdr", re.I)
    for c in nh:
        if c in ("adj_p_value", "p_value", "combined_score", "odds_ratio", "degree_centrality", "node_size") or PROB.search(c):
            vals = [r[c] for r in nodes if r.get(c, "") != ""]
            if vals and all(re.fullmatch(r"[+-]?\d+", v) for v in vals): fails.append(f"nodes.tsv column {c} would import as Integer"); break
    return fails

RESERVED = set()

# ---------------------------------------------------------------- fixtures
random.seed(7)
POOL = [f"GENE{i}" for i in range(1, 400)] + ["TP53", "MDM2", "CDKN1A", "BAX", "BCL2", "MYC", "EGFR", "KRAS", "AKT1", "PTEN"]

def row(term, genes, p, adj, size=200, cs=None, extra=()):
    try: pf = float(str(p).replace(",", "."))
    except ValueError: pf = 0.5
    cs = cs if cs is not None else round(10 * -math.log(max(pf, 1e-300)), 4)
    return [term, f"{len(genes)}/{size}", f"{p}", f"{adj}", "0", "0", "5.5", f"{cs}", ";".join(genes), *extra]

def write(name, header, rows, sep="\t", nl="\n", bom=False, enc="utf-8"):
    path = os.path.join(WORK, name)
    if sep == "\t": text = nl.join(sep.join(map(str, r)) for r in [header] + rows) + nl
    else:
        buf = io.StringIO(); w = csv.writer(buf, delimiter=sep, lineterminator=nl); w.writerow(header); w.writerows(rows); text = buf.getvalue()
    data = (("﻿" if bom else "") + text).encode(enc) if enc != "utf-16" else b"\xff\xfe" + text.encode("utf-16-le")
    open(path, "wb").write(data); return path

def basic_rows(k=40, lib_prefix=""):
    rs = []
    for i in range(k):
        g = random.sample(POOL, random.randint(1, 25)); p = 10 ** -random.uniform(0, 12)
        rs.append(row(f"{lib_prefix}Term {i} pathway", g, f"{p:.6g}", f"{min(1, p * k / (i + 1)):.6g}"))
    return rs

CASES = []
def case(name, files, settings=None, expect="export", must_contain=(), expect_terms=None, merged=None):
    CASES.append(dict(name=name, files=files, settings=settings or {}, expect=expect, must=must_contain, expect_terms=expect_terms))

f = write("basic_KEGG_table.txt", HDR, basic_rows()); case("basic tab file", [f])
case("basic, P-value metric, cutoff 1e-4", [f], {"metric": "p", "cut": "1e-4"})
case("basic, min 5 genes, top 10", [f], {"minGenes": 5, "topN": 10})
case("basic, per-term gene copies", [f], {"geneMode": "copy", "cut": "0.25"})
case("invalid 'minimum genes' blocks export", [f], {"minGenes": "0"}, expect="no-export", must_contain=["Minimum genes must be a whole number"])
case("cutoff text invalid ('0,05') keeps previous cutoff", [f], {"cut": "0,05"}, expect="export", must_contain=["previous cutoff"])

bnd = [row("Exactly 0.05", ["A1", "A2"], "0.001", "0.05"), row("Sci 5e-2", ["A3"], "0.001", "5e-2"),
       row("Just above", ["A4"], "0.001", "0.0500000001"), row("Just below", ["A5"], "0.001", "0.049999999"),
       row("One", ["A6"], "0.9", "1"), row("Zero", ["A7"], "0", "0")]
f = write("boundary.txt", HDR, bnd); case("FDR boundary is inclusive (<=)", [f], {"cut": "0.05"}, expect_terms={"Exactly 0.05", "Sci 5e-2", "Just below", "Zero"})

f = write("crlf_bom.txt", HDR, basic_rows(15), nl="\r\n", bom=True); case("Windows line endings + BOM", [f])
# Simulated Excel "Save as Text (Tab delimited)": CRLF, Windows-1252, gene names turned into dates, P-values in E notation,
# a term containing a comma wrapped in quotes.
xl = basic_rows(12)
for r_ in xl: r_[2] = f"{float(r_[2]):.2E}"; r_[3] = f"{float(r_[3]):.2E}"
xl[0][8] = "1-Sep;2-Mar;TP53"; xl[1][0] = '"Signalling, café pathway"'
f = write("excel_roundtrip.txt", HDR, xl, nl="\r\n", enc="cp1252"); case("simulated Excel round-trip (CRLF, cp1252, dates, E-notation, quotes)", [f], {"cut": "1"}, must_contain=["Excel turned them into dates", "not valid UTF-8"])
f = write("mac_cr.txt", HDR, basic_rows(10), nl="\r"); case("old Mac CR line endings", [f])
f = write("utf16_excel.txt", HDR, basic_rows(10), enc="utf-16"); case("UTF-16 (Excel Unicode Text)", [f], must_contain=["UTF-16"])
lat = basic_rows(5); lat[0][0] = "Régulation café"
f = write("latin1.txt", HDR, lat, enc="cp1252"); case("Windows-1252 encoded file", [f], {"cut": "1"}, must_contain=["not valid UTF-8"])

gs = ["Gene_set", "Term", "Overlap", "P-value", "Adjusted P-value", "Old P-value", "Old Adjusted P-value", "Odds Ratio", "Combined Score", "Genes"]
q = [["GO_Biological_Process_2023", 'Regulation of "X", and Y (GO:0001)', "3/50", "1e-5", "2e-4", "0", "0", "3.2", "40.1", "TP53;MDM2;BAX"],
     ["GO_Biological_Process_2023", "Plain term (GO:0002)", "2/40", "1e-3", "0.01", "0", "0", "2", "10", "MYC;EGFR"],
     ["KEGG_2021_Human", "Plain term (GO:0002)", "2/40", "1e-3", "0.02", "0", "0", "2", "10", "MYC;KRAS"]]
f = write("gseapy.csv", gs, q, sep=","); case("gseapy CSV, quotes and commas in names, same term in 2 libraries", [f])

f = write("decimal_comma.csv", HDR, [row("T1", ["A"], "0,001", "0,01"), row("T2", ["B"], "0,002", "0,02")], sep=";")
case("European decimal commas are rejected, not misread", [f], expect="no-export", must_contain=["not a number", "comma decimal"])

na = basic_rows(8); na[0][3] = "NA"; na[1][3] = ""; na[2][3] = "nan"; na[3][2] = "-"; na[4][3] = "1.5"
f = write("na_values.txt", HDR, na); case("NA / empty / out-of-range p-values never pass", [f], {"cut": "1"}, must_contain=["adjusted P-value that is missing"])

ex = [row("Excel", ["1-Sep", "2-Mar", "MARCH1", "TP53", "44805", "1.00E+05"], "1e-6", "1e-5")]
f = write("excel_genes.txt", HDR, ex); case("Excel-mangled gene names are flagged", [f], must_contain=["Excel turned them into dates"])

d = basic_rows(6); d.append(list(d[0])); dd = list(d[1]); dd[3] = "0.0001234"; d.append(dd)
f = write("dups.txt", HDR, d); case("duplicate rows: identical removed, conflicting dropped", [f], {"cut": "1"}, must_contain=["DIFFERENT values", "exact duplicate"])

om = [row("Mismatch", ["TP53", "MDM2"], "1e-5", "1e-4"), ["DupGenes", "3/100", "1e-5", "1e-4", "0", "0", "2", "9", "TP53;TP53;BAX"]]
om[0][1] = "5/100"
f = write("overlap.txt", HDR, om); case("Overlap mismatch and repeated genes are flagged", [f], must_contain=["does not match", "same gene twice"])

f = write("term_is_gene.txt", HDR, [row("TP53", ["TP53", "MDM2"], "1e-6", "1e-5"), row("MDM2", ["TP53", "BAX"], "1e-6", "1e-5")])
case("term names identical to gene symbols stay separate nodes", [f])

f1 = write("KEGG_A.txt", HDR, basic_rows(10)); f2 = write("GO_B.txt", HDR, basic_rows(10))
case("two libraries with identical term names", [f1, f2], {"cut": "0.5"}, must_contain=["several libraries"])
c1 = write("same_lib.txt", HDR, [row("Shared term", ["A"], "1e-5", "1e-4")]); os.makedirs(os.path.join(WORK, "other"), exist_ok=True)
c2 = os.path.join(WORK, "other", "same_lib.txt"); open(c2, "w").write("\t".join(HDR) + "\n" + "\t".join(row("Shared term", ["B"], "1e-5", "1e-3")) + "\n")
case("same library loaded twice with different values", [c1, c2], must_contain=["DIFFERENT values"])

tie = [row(f"Tie {i}", [f"G{i}"], "1e-5", "0.001", cs=10) for i in range(5)]
f = write("tie.txt", HDR, tie); case("top-N cut through a tie is reported", [f], {"topN": 3}, must_contain=["splits terms with identical"])

f = write("mouse.txt", HDR, [row("M1", ["Trp53", "Mdm2"], "1e-5", "1e-4"), row("M2", ["TRP53", "Bax"], "1e-5", "1e-4")])
case("mixed-case gene symbols are flagged, kept separate", [f], must_contain=["different capitalisation"])

rg = basic_rows(6); rg[2] = rg[2][:5]
f = write("ragged.txt", HDR, rg); case("rows with missing fields are skipped and reported", [f], {"cut": "1"}, must_contain=["wrong number of columns"])

ren = ["Term", "Overlap", "P-value", "Adj. P-value", "Combined Score", "Overlapping genes"]
f = write("renamed.txt", ren, [["T1", "2/10", "1e-4", "1e-3", "20", "A;B"], ["T2", "1/10", "0.2", "0.5", "1", "C"]]); case("renamed column headers are recognised", [f], must_contain=["Adj. P-value"])

f = write("raw_only.txt", ["Term", "P-value", "Genes"], [["T1", "1e-4", "A;B"], ["T2", "0.2", "C"]]); case("file without adjusted P", [f], {"metric": "p"}, must_contain=["No adjusted P-value"])

f = write("no_genes.txt", ["Term", "P-value", "Adjusted P-value"], [["T1", "1e-4", "1e-3"]]); case("missing Genes column is an error", [f], expect="no-export", must_contain=["Required column(s) not found: Genes"])
p = os.path.join(WORK, "fake.xlsx"); open(p, "wb").write(b"PK\x03\x04" + os.urandom(200)); case("xlsx file is rejected", [p], expect="no-export", must_contain=["Excel (.xlsx)"])
p = os.path.join(WORK, "empty.txt"); open(p, "wb").write(b""); case("empty file is rejected", [p], expect="no-export", must_contain=["empty"])
p = os.path.join(WORK, "header_only.txt"); open(p, "w").write("\t".join(HDR) + "\n"); case("header-only file is rejected", [p], expect="no-export", must_contain=["no data rows"])
p = os.path.join(WORK, "page.txt"); open(p, "w").write("<!DOCTYPE html><html><body>Error</body></html>"); case("HTML error page is rejected", [p], expect="no-export", must_contain=["HTML"])
p = os.path.join(WORK, "dupcol.txt"); open(p, "w").write("Term\tGenes\tP-value\tP-value\nA\tB\t0.1\t0.1\n"); case("duplicate column names are rejected", [p], expect="no-export", must_contain=["Duplicate column names"])

# ---- genuine Enrichr API exports (tests/real_data, fetched 2026-11-27 for a 99-gene p53/apoptosis/inflammation list) ----
RD = os.path.join(HERE, "real_data")
if os.path.isdir(RD):
    R_ = lambda n: os.path.join(RD, n)
    for lib in ["KEGG_2021_Human", "GO_Biological_Process_2023", "Reactome_2022", "MSigDB_Hallmark_2020"]:
        case(f"REAL Enrichr export: {lib}", [R_(f"{lib}_table.txt")])
    case("REAL: four human libraries merged, FDR 0.01", [R_(f"{l}_table.txt") for l in ["KEGG_2021_Human", "GO_Biological_Process_2023", "Reactome_2022", "MSigDB_Hallmark_2020"]], {"cut": "0.01"}, must_contain=["several libraries"])
    case("REAL: GO BP, top 50, min 5 genes, per-term copies", [R_("GO_Biological_Process_2023_table.txt")], {"topN": 50, "minGenes": 5, "geneMode": "copy"})
    case("REAL: raw P-value cutoff 1e-10 on Reactome", [R_("Reactome_2022_table.txt")], {"metric": "p", "cut": "1e-10"})
    case("REAL: gseapy reports.txt (Gene_set column)", [R_("gseapy_Enrichr.human.enrichr.reports.txt")])
    case("REAL: gseapy results CSV", [R_("gseapy_results.csv")])
    case("REAL: gseapy results TSV", [R_("gseapy_results.tsv")])
    case("REAL: gseapy CSV + reports with differently formatted numbers", [R_("gseapy_results.csv"), R_("gseapy_Enrichr.human.enrichr.reports.txt")], must_contain=["DIFFERENT values"])
    case("REAL: mouse KEGG 2019", [R_("mouse_KEGG_2019_Mouse_table.txt")])
    case("REAL: human + mouse libraries mixed is flagged", [R_("KEGG_2021_Human_table.txt"), R_("mouse_KEGG_2019_Mouse_table.txt")], must_contain=["different species"])

big = []
gp = [f"BIG{i}" for i in range(20000)]
for i in range(6000):
    p_ = 10 ** -random.uniform(0, 8)
    big.append(row(f"GO term {i} (GO:{i:07d})", random.sample(gp, random.randint(3, 120)), f"{p_:.6g}", f"{min(1, p_ * 6000 / (i + 1)):.6g}"))
f = write("big_GO.txt", HDR, big); case("large file: 6000 terms (GO-sized)", [f], {"cut": "0.01"})

# ---------------------------------------------------------------- run
def main():
    passed = failed = 0
    lines = []
    for i, c in enumerate(CASES):
        cj = os.path.join(WORK, f"case{i}.json"); outp = os.path.join(WORK, f"out{i}")
        json.dump({"files": c["files"], "settings": c["settings"], "out": outp}, open(cj, "w"))
        r = subprocess.run(["node", os.path.join(HERE, "driver.js"), cj], capture_output=True, text=True, timeout=600)
        fails = []
        if r.returncode != 0: fails.append("driver crashed: " + r.stderr[-500:])
        else:
            res = json.load(open(outp + ".json"))
            if res["errs"]: fails.append(f"JS errors: {res['errs'][:2]}")
            text = res["load"] + "\n" + res["filter"] + "\n" + (res.get("verify") or "")
            if c["settings"].get("cut") == "0,05":
                if not res["cutInvalid"]: fails.append("invalid cutoff text not flagged")
            for m in c["must"]:
                if m not in text and not (m == "previous cutoff" and res["cutInvalid"]): fails.append(f"expected message containing {m!r}")
            # oracle
            terms, seen = [], set()
            for fp in (c["files"] if c["expect"] == "export" else []):
                for t in oracle_parse(fp):
                    k = (t["lib"], t["term"])
                    if k in seen: continue
                    seen.add(k); terms.append(t)
            s = c["settings"]
            cut = float(s["cut"]) if s.get("cut") and NUM.match(s["cut"]) else 0.05
            exp = oracle_select(terms, s.get("metric", "adjP"), cut, s.get("minGenes", 1), s.get("topN", 0))
            if c["expect"] == "no-export":
                if not res["exportDisabled"]: fails.append("export should be disabled")
            else:
                if res["exportDisabled"]: fails.append("export unexpectedly disabled")
                elif "Verified" not in (res.get("verify") or ""): fails.append("in-tool verification did not pass: " + (res.get("verify") or "")[:300])
                else:
                    if res["nTerms"] != len(exp): fails.append(f"GUI shows {res['nTerms']} terms, oracle expects {len(exp)}")
                    fails += check_bundle(res, exp, c, terms)
                    if c["expect_terms"] is not None and {t["term"] for t in exp} != c["expect_terms"]:
                        fails.append(f"oracle boundary set {sorted(t['term'] for t in exp)}")
            timing = f" (load {res['loadMs']} ms, export {res.get('exportMs', '-')} ms)" if "big" in c["name"] or "large" in c["name"] else ""
            c["timing"] = timing
        status = "PASS" if not fails else "FAIL"
        passed += not fails; failed += bool(fails)
        lines.append(f"{status}  {c['name']}{c.get('timing', '')}")
        lines += [f"      - {x}" for x in fails]
        print(lines[-1 - len(fails)], *[f"\n      - {x}" for x in fails], flush=True)
    summary = f"\n{passed} passed, {failed} failed, {len(CASES)} cases"
    print(summary)
    open(os.path.join(HERE, "last_results.txt"), "w").write("\n".join(lines) + summary + "\n")
    sys.exit(1 if failed else 0)

if __name__ == "__main__":
    main()
