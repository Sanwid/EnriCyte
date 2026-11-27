/* Enrichr → Cytoscape core logic. Pure functions, no DOM. Runs in the browser and in Node (for tests). */
(function (root) {
"use strict";
const VERSION = "1.3.0";

/* ================= byte-level checks & decoding ================= */
function sniffBinary(bytes) {
  const b = bytes;
  const startsWith = arr => arr.every((v, i) => b[i] === v);
  if (startsWith([0x50, 0x4B, 0x03, 0x04])) return "a ZIP/Excel (.xlsx) file. In Excel use File → Save As → Text (Tab delimited), or download the table .txt from Enrichr";
  if (startsWith([0xD0, 0xCF, 0x11, 0xE0])) return "an old Excel (.xls) file. Save it as Text (Tab delimited) first";
  if (startsWith([0x1F, 0x8B])) return "a gzip-compressed file. Decompress it first";
  if (startsWith([0x25, 0x50, 0x44, 0x46])) return "a PDF";
  let zeros = 0; const n = Math.min(b.length, 4096);
  for (let i = 0; i < n; i++) if (b[i] === 0) zeros++;
  const utf16 = (b[0] === 0xFF && b[1] === 0xFE) || (b[0] === 0xFE && b[1] === 0xFF);
  if (!utf16 && zeros > 0) return "a binary file, not a text table";
  return null;
}
function decodeBytes(bytes) {
  const issues = [];
  if (bytes[0] === 0xFF && bytes[1] === 0xFE) { issues.push(info("encoding", "File is UTF-16 (Excel \"Unicode Text\"); decoded as UTF-16LE.")); return { text: new TextDecoder("utf-16le").decode(bytes.subarray(2)), issues }; }
  if (bytes[0] === 0xFE && bytes[1] === 0xFF) { issues.push(info("encoding", "File is UTF-16BE; decoded accordingly.")); return { text: new TextDecoder("utf-16be").decode(bytes.subarray(2)), issues }; }
  try { return { text: new TextDecoder("utf-8", { fatal: true }).decode(bytes), issues }; }
  catch (e) {
    issues.push(warn("encoding", "File is not valid UTF-8; decoded as Windows-1252 (Latin-1). Check that special characters in term names look right."));
    return { text: new TextDecoder("windows-1252").decode(bytes), issues };
  }
}

/* ================= issues ================= */
const mk = level => (code, msg, items) => ({ level, code, msg, items: items || [] });
const err = mk("error"), warn = mk("warn"), info = mk("info");

/* ================= table parsing ================= */
function detectDelimiter(headerLine) {
  if (headerLine.includes("\t")) return "\t";
  const count = ch => { let n = 0, q = false; for (const c of headerLine) { if (c === '"') q = !q; else if (!q && c === ch) n++; } return n; };
  const c = count(","), s = count(";");
  if (c === 0 && s === 0) return null;
  return s > c ? ";" : ",";
}
// TSV: Enrichr writes unquoted fields. A field is unquoted only if it is fully wrapped in quotes.
function unquoteTsvField(f) {
  if (f.length >= 2 && f[0] === '"' && f[f.length - 1] === '"') {
    const inner = f.slice(1, -1);
    if (!/(^|[^"])"([^"]|$)/.test(inner.replace(/""/g, ""))) return inner.replace(/""/g, '"');
  }
  return f;
}
function parseTable(text) {
  text = text.replace(/^﻿/, "");
  const firstNL = text.search(/\r\n|\n|\r/);
  const headerLine = firstNL < 0 ? text : text.slice(0, firstNL);
  const delim = detectDelimiter(headerLine);
  if (!delim) return { error: "Could not find a tab, comma or semicolon separating the columns in the first line." };
  const rows = []; // {fields, line}
  if (delim === "\t") {
    const lines = text.split(/\r\n|\n|\r/);
    lines.forEach((l, i) => { if (l.trim() !== "") rows.push({ fields: l.split("\t").map(unquoteTsvField), line: i + 1 }); });
  } else {
    let row = [], f = "", q = false, line = 1, rowLine = 1, wasQuoted = false;
    for (let i = 0; i < text.length; i++) {
      const c = text[i];
      if (q) {
        if (c === '"') { if (text[i + 1] === '"') { f += '"'; i++; } else q = false; }
        else { if (c === "\n") line++; f += c; }
      } else if (c === '"' && f === "" && !wasQuoted) { q = true; wasQuoted = true; }
      else if (c === delim) { row.push(f); f = ""; wasQuoted = false; }
      else if (c === "\n" || c === "\r") {
        if (c === "\r" && text[i + 1] === "\n") i++;
        row.push(f); f = ""; wasQuoted = false;
        if (row.some(x => x.trim() !== "")) rows.push({ fields: row, line: rowLine });
        row = []; line++; rowLine = line;
      } else f += c;
    }
    if (q) return { error: `Unclosed quote starting near line ${rowLine}. The file is malformed.` };
    row.push(f); if (row.some(x => x.trim() !== "")) rows.push({ fields: row, line: rowLine });
  }
  return { rows, delim };
}

/* ================= numbers ================= */
const NUM_RE = /^[+-]?(\d+(\.\d*)?|\.\d+)([eE][+-]?\d+)?$/;
const NA_RE = /^(na|nan|n\/a|null|none|-|)$/i;
const STR_NA_RE = /^(na|nan|n\/a|null|none)$/i; // in text columns these mean "missing" and are written as empty
function strictNum(s) { s = String(s == null ? "" : s).trim(); return NUM_RE.test(s) ? Number(s) : NaN; }

/* ================= Enrichr parsing ================= */
const norm = s => String(s).toLowerCase().replace(/[^a-z0-9]/g, "");
const COLS = {
  term: ["term", "termname", "name", "description", "pathway"],
  lib: ["geneset", "library", "genesetlibrary", "genesets"],
  overlap: ["overlap"],
  p: ["pvalue", "pval", "p"],
  adjP: ["adjustedpvalue", "adjpvalue", "padj", "padjusted", "qvalue", "fdr", "fdrqval", "adjp", "bhpvalue"],
  or: ["oddsratio"],
  cs: ["combinedscore"],
  genes: ["genes", "overlappinggenes", "genelist", "overlapgenes"],
};
const MONTHS = "jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec";
const EXCEL_DATE = [new RegExp(`^\\d{1,2}-(${MONTHS})$`, "i"), new RegExp(`^(${MONTHS})-\\d{1,2}$`, "i"),
  /^\d{1,2}\/\d{1,2}\/\d{2,4}$/, /^\d{4}-\d{2}-\d{2}$/, /^\d+(\.\d+)?E\+\d+$/i, /^\d{5}$/];

function parseEnrichr(bytesOrText, fileName) {
  const issues = [];
  let text;
  if (typeof bytesOrText === "string") text = bytesOrText;
  else {
    if (!bytesOrText.length) return { ok: false, issues: [err("empty", "The file is empty.")] };
    const bin = sniffBinary(bytesOrText);
    if (bin) return { ok: false, issues: [err("binary", `This looks like ${bin}.`)] };
    const d = decodeBytes(bytesOrText); text = d.text; issues.push(...d.issues);
  }
  if (!text.trim()) return { ok: false, issues: [err("empty", "The file is empty.")] };
  if (/^\s*<(!doctype|html|\?xml)/i.test(text)) return { ok: false, issues: [err("html", "This is an HTML/XML page, not an Enrichr table. Use the Enrichr 'Export entries to table' download.")] };

  const t = parseTable(text);
  if (t.error) return { ok: false, issues: [err("parse", t.error)] };
  if (t.rows.length < 2) return { ok: false, issues: [err("norows", "The file has a header but no data rows.")] };
  const H = t.rows[0].fields.map(h => h.trim());
  // duplicate / empty headers
  const seen = new Map();
  H.forEach((h, i) => { const k = h.toLowerCase(); if (!h) return; if (seen.has(k)) seen.get(k).push(i); else seen.set(k, [i]); });
  const dups = [...seen.entries()].filter(([, v]) => v.length > 1).map(([k]) => k);
  if (dups.length) return { ok: false, issues: [err("dupheader", `Duplicate column names: ${dups.join(", ")}. Each column must have a unique name.`)] };
  const emptyHeaders = H.map((h, i) => h ? -1 : i).filter(i => i >= 0);

  const hn = H.map(norm);
  const map = {};
  for (const [k, names] of Object.entries(COLS)) {
    let idx = -1; for (const n of names) { idx = hn.indexOf(n); if (idx >= 0) break; }
    map[k] = idx;
  }
  const missing = [];
  if (map.term < 0) missing.push("Term");
  if (map.genes < 0) missing.push("Genes");
  if (map.p < 0 && map.adjP < 0) missing.push("P-value or Adjusted P-value");
  if (missing.length) return { ok: false, issues: [err("columns", `Required column(s) not found: ${missing.join(", ")}. Columns in this file: ${H.join(" | ")}`)] };
  if (map.adjP < 0) issues.push(warn("noadj", "No adjusted P-value (FDR) column. Only the raw P-value can be used as a cutoff, which does not correct for multiple testing."));
  if (emptyHeaders.length) issues.push(warn("emptyheader", `${emptyHeaders.length} column(s) have no header name and were ignored.`));

  const libDefault = String(fileName || "input").replace(/\.(txt|tsv|csv)$/i, "").replace(/_table$/i, "");
  const out = [], bad = { fields: [], noTerm: [], noGenes: [], pBad: [], adjBad: [], adjLtP: [], dupGenes: [], overlapMismatch: [], badOverlap: [] };
  for (let r = 1; r < t.rows.length; r++) {
    const { fields, line } = t.rows[r];
    let F = fields;
    while (F.length > H.length && F[F.length - 1].trim() === "") F = F.slice(0, -1);
    if (F.length !== H.length) { bad.fields.push(`line ${line}: ${F.length} fields, header has ${H.length}`); continue; }
    const term = F[map.term].replace(/[\t\r\n]+/g, " ").trim();
    if (!term) { bad.noTerm.push(`line ${line}`); continue; }
    const gRaw = F[map.genes].replace(/[\t\r\n]+/g, " ").trim();
    const sep = gRaw.includes(";") ? ";" : gRaw.includes(",") ? "," : gRaw.includes("|") ? "|" : null;
    const gList = (sep ? gRaw.split(sep) : [gRaw]).map(g => g.trim()).filter(g => g !== "");
    const genes = [...new Set(gList)];
    if (genes.length !== gList.length) bad.dupGenes.push(`${term} (line ${line})`);
    if (!genes.length) { bad.noGenes.push(`${term} (line ${line})`); continue; }
    const pRaw = map.p >= 0 ? F[map.p].trim() : "", adjRaw = map.adjP >= 0 ? F[map.adjP].trim() : "";
    let p = map.p >= 0 ? strictNum(pRaw) : NaN, adjP = map.adjP >= 0 ? strictNum(adjRaw) : NaN;
    if (map.p >= 0 && !(p >= 0 && p <= 1)) { bad.pBad.push(`${term} (line ${line}): "${pRaw}"`); p = NaN; }
    if (map.adjP >= 0 && !(adjP >= 0 && adjP <= 1)) { bad.adjBad.push(`${term} (line ${line}): "${adjRaw}"`); adjP = NaN; }
    if (isFinite(p) && isFinite(adjP) && adjP < p * (1 - 1e-9)) bad.adjLtP.push(`${term}: P=${pRaw}, adj=${adjRaw}`);
    const overlap = map.overlap >= 0 ? F[map.overlap].trim() : "";
    if (map.overlap >= 0) {
      const m = /^(\d+)\s*\/\s*(\d+)$/.exec(overlap);
      if (!m) bad.badOverlap.push(`${term}: "${overlap}"`);
      else if (+m[1] !== genes.length) bad.overlapMismatch.push(`${term}: Overlap says ${m[1]}, Genes lists ${genes.length}`);
    }
    const meta = {}; H.forEach((h, i) => { if (h) meta[h] = F[i].trim(); });
    out.push({
      term, lib: map.lib >= 0 && F[map.lib].trim() ? F[map.lib].trim() : libDefault,
      overlap, p, adjP, or: map.or >= 0 ? strictNum(F[map.or]) : NaN, cs: map.cs >= 0 ? strictNum(F[map.cs]) : NaN,
      genes, n: genes.length, meta, line, file: fileName,
    });
  }
  const B = bad;
  if (B.fields.length) issues.push(warn("fields", `${B.fields.length} row(s) have the wrong number of columns and were SKIPPED.`, B.fields));
  if (B.noTerm.length) issues.push(warn("noterm", `${B.noTerm.length} row(s) have an empty Term and were SKIPPED.`, B.noTerm));
  if (B.noGenes.length) issues.push(warn("nogenes", `${B.noGenes.length} term(s) have an empty Genes field and were SKIPPED.`, B.noGenes));
  if (B.pBad.length) issues.push(warn("pbad", `${B.pBad.length} term(s) have a P-value that is missing, not a number, or outside 0–1. They can never pass a P-value cutoff. (A comma decimal like "0,05" counts as invalid.)`, B.pBad));
  if (B.adjBad.length) issues.push(warn("adjbad", `${B.adjBad.length} term(s) have an adjusted P-value that is missing, not a number, or outside 0–1. They can never pass an FDR cutoff.`, B.adjBad));
  if (B.adjLtP.length) issues.push(warn("adjltp", `${B.adjLtP.length} term(s) have adjusted P < raw P, which Benjamini–Hochberg cannot produce. Columns may be swapped or the file edited.`, B.adjLtP));
  if (B.dupGenes.length) issues.push(warn("dupgenes", `${B.dupGenes.length} term(s) list the same gene twice; duplicates were collapsed.`, B.dupGenes));
  if (B.badOverlap.length) issues.push(warn("badoverlap", `${B.badOverlap.length} term(s) have an Overlap value not in the form k/N.`, B.badOverlap));
  if (B.overlapMismatch.length) issues.push(warn("overlapmismatch", `${B.overlapMismatch.length} term(s): the Overlap count does not match the number of genes listed. The gene list was used.`, B.overlapMismatch));
  if (!out.length) return { ok: false, issues: issues.concat([err("novalid", "No valid rows remain after validation.")]) };

  // duplicate terms within this file
  const byKey = new Map(), dupSame = [], dupConflict = [];
  for (const row of out) {
    const k = row.lib + "\u0000" + row.term;
    if (!byKey.has(k)) { byKey.set(k, row); continue; }
    const a = byKey.get(k);
    if (JSON.stringify(a.meta) === JSON.stringify(row.meta)) { row.dropped = true; dupSame.push(row.term); }
    else { a.conflict = true; row.conflict = true; dupConflict.push(`${row.term} (lines ${a.line} and ${row.line})`); }
  }
  let rows = out.filter(r => !r.dropped);
  if (dupSame.length) issues.push(info("dupsame", `${dupSame.length} exact duplicate row(s) removed.`, dupSame));
  if (dupConflict.length) { rows = rows.filter(r => !r.conflict); issues.push(warn("dupconflict", `${dupConflict.length} term(s) appear more than once with DIFFERENT values. All copies were SKIPPED because it is unclear which is right.`, dupConflict)); }

  geneSymbolChecks(rows, issues);
  return { ok: true, rows, header: H, mapping: Object.fromEntries(Object.entries(map).map(([k, i]) => [k, i >= 0 ? H[i] : null])), delimiter: t.delim, issues };
}
function geneSymbolChecks(rows, issues) {
  const all = new Set(rows.flatMap(r => r.genes));
  const mangled = [...all].filter(g => EXCEL_DATE.some(re => re.test(g)));
  if (mangled.length) issues.push(warn("excel", `${mangled.length} gene name(s) look like Excel turned them into dates or numbers (e.g. SEPT2 → "2-Sep", MARCH1 → "1-Mar"). They are kept as written; fix the source file if they are wrong.`, mangled));
  const byLower = new Map();
  all.forEach(g => { const k = g.toUpperCase(); if (!byLower.has(k)) byLower.set(k, new Set()); byLower.get(k).add(g); });
  const caseDup = [...byLower.values()].filter(s => s.size > 1).map(s => [...s].join(" / "));
  if (caseDup.length) issues.push(warn("case", `${caseDup.length} gene(s) appear with different capitalisation and will be SEPARATE nodes (e.g. ${caseDup[0]}). Check for mixed human/mouse libraries.`, caseDup));
  const ws = [...all].filter(g => /\s/.test(g));
  if (ws.length) issues.push(warn("ws", `${ws.length} gene name(s) contain spaces.`, ws));
}

/* ================= merging several files ================= */
function mergeLoaded(existing, incoming, fileName) {
  const have = new Map(existing.map(t => [t.lib + "\u0000" + t.term, t]));
  const added = [], skippedSame = [], conflicts = [];
  for (const t of incoming) {
    const k = t.lib + "\u0000" + t.term;
    if (!have.has(k)) { added.push(t); have.set(k, t); continue; }
    if (JSON.stringify(have.get(k).meta) === JSON.stringify(t.meta)) skippedSame.push(t.term);
    else conflicts.push(`${t.term} [${t.lib}]`);
  }
  const issues = [];
  if (skippedSame.length) issues.push(info("mergesame", `${skippedSame.length} term(s) were already loaded from another file with identical values and were not added twice.`, skippedSame));
  if (conflicts.length) issues.push(warn("mergeconflict", `${conflicts.length} term(s) were already loaded from another file with DIFFERENT values. The first file's version was kept. If both files are the same library from different analyses, rename one file so they get separate library names.`, conflicts));
  return { added, issues };
}

/* ================= selection (filtering) ================= */
// Operator: a term passes when metric <= cutoff (inclusive).
function metricOf(t, metric) { return metric === "p" ? t.p : t.adjP; }
function compareTerms(metric) {
  return (a, b) => {
    const x = metricOf(a, metric), y = metricOf(b, metric);
    if (x !== y) return x - y;
    const ca = isFinite(a.cs) ? a.cs : -Infinity, cb = isFinite(b.cs) ? b.cs : -Infinity;
    if (ca !== cb) return cb - ca;
    return a.lib < b.lib ? -1 : a.lib > b.lib ? 1 : a.term < b.term ? -1 : a.term > b.term ? 1 : 0;
  };
}
function select(terms, o) {
  // o: {metric, cutoff, minGenes, topN, libs:Set, excluded:Set(keys)}
  const reasons = new Map(); const cand = [];
  for (const t of terms) {
    const k = keyOf(t), v = metricOf(t, o.metric);
    if (!o.libs.has(t.lib)) reasons.set(k, "library not selected");
    else if (o.excluded.has(k)) reasons.set(k, "excluded by hand");
    else if (!isFinite(v)) reasons.set(k, "cutoff value missing/invalid");
    else if (!(v <= o.cutoff)) reasons.set(k, "above cutoff");
    else if (t.n < o.minGenes) reasons.set(k, `fewer than ${o.minGenes} genes`);
    else cand.push(t);
  }
  cand.sort(compareTerms(o.metric));
  let pass = cand, tie = null;
  if (o.topN > 0 && cand.length > o.topN) {
    pass = cand.slice(0, o.topN);
    const last = metricOf(pass[pass.length - 1], o.metric), next = metricOf(cand[o.topN], o.metric);
    if (last === next) tie = `The top-${o.topN} limit splits terms with identical ${o.metric === "p" ? "P" : "adjusted P"} (${last}). Which of the tied terms are kept depends on Combined Score, then name.`;
    cand.slice(o.topN).forEach(t => reasons.set(keyOf(t), `outside top ${o.topN}`));
  }
  return { pass, reasons, tie };
}
const keyOf = t => t.lib + "::" + t.term;

/* ================= meta columns ================= */
const RESERVED = new Set(["id", "name", "shared_name", "selected", "suid", "label", "type", "gene_symbol", "library", "adj_p_value", "p_value",
  "neg_log10_metric", "combined_score", "odds_ratio", "overlap_k", "term_set_size", "gene_ratio", "n_genes", "n_terms", "degree", "degree_centrality", "betweenness", "is_hub", "node_border_width", "terms",
  "node_size", "node_color", "label_size", "shape", "source_file", "source_line"]);
function metaColumns(terms) {
  const order = [], seen = new Set();
  terms.forEach(t => Object.keys(t.meta).forEach(k => { if (!seen.has(k)) { seen.add(k); order.push(k); } }));
  const used = new Set();
  return order.map(src => {
    const vals = terms.map(t => t.meta[src]).filter(v => v !== undefined && !NA_RE.test(v));
    const numeric = vals.length > 0 && vals.every(v => NUM_RE.test(v));
    const isInt = numeric && vals.every(v => /^[+-]?\d+$/.test(v) && Math.abs(+v) < 2147483647);
    let out = src; while (RESERVED.has(out.toLowerCase()) || used.has(out.toLowerCase())) out = "Enrichr " + out;
    used.add(out.toLowerCase());
    return { src, out, kind: !numeric ? "string" : isInt ? "int" : "float" };
  });
}
function metaValue(raw, kind) {
  if (raw === undefined) return null;
  if (kind === "string") return raw === "" || STR_NA_RE.test(raw) ? null : raw;
  if (NA_RE.test(raw)) return null;
  return strictNum(raw);
}

/* ================= network ================= */
function overlapParts(o) {
  const m = /^\s*(\d+)\s*\/\s*(\d+)\s*$/.exec(o || "");
  if (!m) return { overlap_k: null, term_set_size: null, gene_ratio: null };
  return { overlap_k: +m[1], term_set_size: +m[2], gene_ratio: +m[2] ? +m[1] / +m[2] : null };
}
function mix(a, b, s) {
  const pa = [1, 3, 5].map(i => parseInt(a.substr(i, 2), 16)), pb = [1, 3, 5].map(i => parseInt(b.substr(i, 2), 16));
  return "#" + pa.map((v, i) => Math.round(v + (pb[i] - v) * s).toString(16).padStart(2, "0")).join("");
}
/* ================= centrality ================= */
// Computed on the exported term–gene network at gene-SYMBOL level (one node per gene, one per term),
// unweighted and undirected. In per-term-copy mode every copy of a gene gets its symbol's values.
const BTW_LIMIT = 3e8; // nodes × edges above which exact betweenness is skipped (would freeze the browser)
const GENE_METRICS = { degree_centrality: "Degree centrality", betweenness: "Betweenness centrality" };
let centralityCache = { sig: null, value: null };
function centrality(pass) {
  const sig = pass.map(keyOf).join("\u0001");
  if (centralityCache.sig === sig) return centralityCache.value;
  const termIdx = new Map(), geneIdx = new Map(), names = [];
  pass.forEach(t => { termIdx.set(keyOf(t), names.length); names.push(null); });
  pass.forEach(t => t.genes.forEach(g => { if (!geneIdx.has(g)) { geneIdx.set(g, names.length); names.push(g); } }));
  const n = names.length, nT = pass.length, nG = geneIdx.size;
  const adj = Array.from({ length: n }, () => []);
  let m = 0;
  pass.forEach(t => { const a = termIdx.get(keyOf(t)); t.genes.forEach(g => { const b = geneIdx.get(g); adj[a].push(b); adj[b].push(a); m++; }); });
  const deg = adj.map(a => a.length);
  const dc = deg.map((d, i) => i < nT ? d / nG : d / nT); // bipartite normalisation
  let btw = null, btwSkipped = null;
  if (n * m <= BTW_LIMIT) {
    // Brandes (2001), unweighted. Normalised like networkx (undirected): raw / ((n-1)(n-2)).
    const CB = new Float64Array(n), sigma = new Float64Array(n), dist = new Int32Array(n), delta = new Float64Array(n);
    const S = new Int32Array(n), Q = new Int32Array(n);
    const P = Array.from({ length: n }, () => []);
    for (let s = 0; s < n; s++) {
      let top = 0, qh = 0, qt = 0;
      for (let i = 0; i < n; i++) { P[i].length = 0; sigma[i] = 0; dist[i] = -1; delta[i] = 0; }
      sigma[s] = 1; dist[s] = 0; Q[qt++] = s;
      while (qh < qt) { const v = Q[qh++]; S[top++] = v;
        for (const w of adj[v]) {
          if (dist[w] < 0) { dist[w] = dist[v] + 1; Q[qt++] = w; }
          if (dist[w] === dist[v] + 1) { sigma[w] += sigma[v]; P[w].push(v); } } }
      while (top > 0) { const w = S[--top];
        for (const v of P[w]) delta[v] += sigma[v] / sigma[w] * (1 + delta[w]);
        if (w !== s) CB[w] += delta[w]; }
    }
    const scale = n > 2 ? 1 / ((n - 1) * (n - 2)) : 0;
    btw = Array.from(CB, x => x * scale);
  } else btwSkipped = `network too large for exact betweenness (${n} nodes × ${m} edges); tighten the cutoff`;
  const pick = i => ({ degree: deg[i], degree_centrality: dc[i], betweenness: btw ? btw[i] : null });
  const value = { term: new Map([...termIdx].map(([k, i]) => [k, pick(i)])), gene: new Map([...geneIdx].map(([g, i]) => [g, pick(i)])),
    nNodes: n, nEdges: m, btwSkipped };
  centralityCache = { sig, value };
  return value;
}
// Hub genes: the top `pct` % of genes by the chosen metric (k = ceil(pct/100 × genes), at least 1).
// Every gene tied with the k-th value is included; genes whose value is 0 are never hubs.
function hubRule(geneVals, pct) {
  const vals = [...geneVals.values()].filter(v => v !== null && isFinite(v)).sort((a, b) => b - a);
  if (!vals.length) return { threshold: null, k: 0, hubs: new Set() };
  const k = Math.max(1, Math.ceil(pct / 100 * vals.length));
  const threshold = vals[k - 1];
  const hubs = new Set([...geneVals].filter(([, v]) => v !== null && v >= threshold && v > 0).map(([g]) => g));
  return { threshold, k, hubs };
}

function buildNetwork(pass, allTerms, o) {
  // o: {metric, geneMode:'shared'|'copy', geneMetric:'degree_centrality'|'betweenness', hubPct}
  const mcols = metaColumns(allTerms);
  const nodes = new Map(), edges = [];
  const geneTerms = new Map();
  pass.forEach(t => t.genes.forEach(g => { if (!geneTerms.has(g)) geneTerms.set(g, []); geneTerms.get(g).push(t.term); }));
  const cen = centrality(pass);
  let geneMetric = o.geneMetric || "degree_centrality";
  const notes = [];
  if (geneMetric === "betweenness" && cen.btwSkipped) { notes.push(`Betweenness not computed: ${cen.btwSkipped}. Gene colour and hubs use degree centrality instead.`); geneMetric = "degree_centrality"; }
  const hubPct = o.hubPct > 0 && o.hubPct <= 100 ? o.hubPct : 10;
  const geneVals = new Map([...cen.gene].map(([g, c]) => [g, c[geneMetric]]));
  const hub = hubRule(geneVals, hubPct);
  let gMin = Infinity, gMax = -Infinity; geneVals.forEach(v => { if (v !== null) { gMin = Math.min(gMin, v); gMax = Math.max(gMax, v); } });
  const sig = pass.map(t => -Math.log10(Math.max(metricOf(t, o.metric), 1e-300)));
  // Term colour = Combined Score, linear on the actual value, from the lowest (pale) to the highest (dark red) exported term.
  const csVal = pass.map(t => isFinite(t.cs) ? t.cs : NaN);
  const fin = csVal.filter(isFinite);
  const cMin = fin.reduce((a, b) => Math.min(a, b), Infinity), cMax = fin.reduce((a, b) => Math.max(a, b), -Infinity);
  const maxN = pass.reduce((a, t) => Math.max(a, t.n), 1);
  const nameCount = {}; pass.forEach(t => { nameCount[t.term] = (nameCount[t.term] || 0) + 1; });
  const taken = new Set(o.geneMode === "shared" ? geneTerms.keys() : []);
  const termId = new Map();
  pass.forEach((t, i) => {
    let id = nameCount[t.term] > 1 ? `${t.term} [${t.lib}]` : t.term;
    while (taken.has(id)) id += " (term)";
    taken.add(id); termId.set(keyOf(t), id);
    const s = !isFinite(csVal[i]) ? null : cMax > cMin ? (csVal[i] - cMin) / (cMax - cMin) : 1;
    const c = cen.term.get(keyOf(t));
    nodes.set(id, {
      name: id, label: t.term, type: "term", library: t.lib,
      adj_p_value: isFinite(t.adjP) ? t.adjP : null, p_value: isFinite(t.p) ? t.p : null, neg_log10_metric: sig[i],
      combined_score: isFinite(t.cs) ? t.cs : null, odds_ratio: isFinite(t.or) ? t.or : null,
      ...overlapParts(t.overlap), n_genes: t.n, degree: c.degree, degree_centrality: c.degree_centrality, betweenness: c.betweenness,
      source_file: t.file, source_line: t.line,
      node_size: Math.round((35 + 45 * Math.sqrt(t.n / maxN)) * 10) / 10,
      node_color: s === null ? "#BDBDBD" : mix("#f6c9a8", "#b8361a", s), node_border_width: 0, label_size: 14, shape: "ROUND_RECTANGLE",
      ...Object.fromEntries(mcols.map(c => [c.out, metaValue(t.meta[c.src], c.kind)])),
    });
  });
  pass.forEach(t => {
    const tid = termId.get(keyOf(t));
    t.genes.forEach(g => {
      let gid = g;
      if (o.geneMode === "copy") { gid = `${g} @ ${tid}`; while (taken.has(gid)) gid += " (gene)"; taken.add(gid); }
      if (!nodes.has(gid)) {
        const c = cen.gene.get(g), v = geneVals.get(g);
        const s = v === null ? 0 : gMax > gMin ? (v - gMin) / (gMax - gMin) : 0.5; // linear in the chosen metric's actual value
        const isHub = hub.hubs.has(g);
        nodes.set(gid, {
          name: gid, label: g, type: "gene", gene_symbol: g,
          n_terms: geneTerms.get(g).length, degree: c.degree, degree_centrality: c.degree_centrality, betweenness: c.betweenness,
          is_hub: isHub, terms: geneTerms.get(g).join("; "),
          node_size: Math.round((18 + (o.geneMode === "shared" ? 22 * Math.sqrt(s) : 0)) * 10) / 10,
          node_color: mix("#b9d7f0", "#14548f", s), node_border_width: isHub ? 4 : 0, label_size: 10, shape: "ELLIPSE",
        });
      }
      edges.push({ source: tid, target: gid, interaction: "contains", term: t.term, gene: g, library: t.lib,
        adj_p_value: isFinite(t.adjP) ? t.adjP : null, p_value: isFinite(t.p) ? t.p : null,
        combined_score: isFinite(t.cs) ? t.cs : null, odds_ratio: isFinite(t.or) ? t.or : null });
    });
  });
  const hubList = [...hub.hubs].map(g => ({ gene: g, ...cen.gene.get(g), n_terms: geneTerms.get(g).length, terms: geneTerms.get(g).join("; ") }))
    .sort((a, b) => (b[geneMetric] - a[geneMetric]) || (a.gene < b.gene ? -1 : 1));
  return { nodes: [...nodes.values()], edges, mcols, termId, geneTerms, centrality: cen,
    geneMetric, hubPct, hub, hubList, geneRange: [gMin, gMax], notes };
}

/* ================= exports ================= */
const EDGE_COLS = ["source", "target", "interaction", "term", "gene", "library", "adj_p_value", "p_value", "combined_score", "odds_ratio"];
const NODE_BASE = ["name", "label", "type", "gene_symbol", "library", "adj_p_value", "p_value", "neg_log10_metric", "combined_score", "odds_ratio",
  "overlap_k", "term_set_size", "gene_ratio", "n_genes", "n_terms", "degree", "degree_centrality", "betweenness", "is_hub", "terms", "source_file", "source_line", "node_size", "node_color", "node_border_width", "label_size", "shape"];
const BASE_FLOAT = ["adj_p_value", "p_value", "neg_log10_metric", "combined_score", "odds_ratio", "gene_ratio", "node_size", "degree_centrality", "betweenness", "node_border_width"];
const nodeCols = net => NODE_BASE.concat(net.mcols.map(c => c.out));
const isNull = v => v === null || v === undefined || (typeof v === "number" && !isFinite(v));
function cell(v) { return isNull(v) ? "" : String(v).replace(/[\t\r\n]+/g, " "); }
function toTSV(cols, rows) { return cols.join("\t") + "\n" + rows.map(r => cols.map(c => cell(r[c])).join("\t")).join("\n") + "\n"; }
function edgesTSV(net) { return toTSV(EDGE_COLS, net.edges); }
function nodesTSV(net) { return toTSV(nodeCols(net), net.nodes); }
const HUB_COLS = ["gene", "n_terms", "degree", "degree_centrality", "betweenness", "terms"];
function hubsTSV(net) { return toTSV(HUB_COLS, net.hubList); }
function filteredTermsTSV(pass, header) {
  const cols = header.includes("Library") ? header : header.concat(["Library"]);
  return toTSV(cols, pass.map(t => ({ ...t.meta, Library: t.meta.Library !== undefined ? t.meta.Library : t.lib })));
}
function cyjs(net, positions, netAttrs) {
  const cols = nodeCols(net);
  const floats = new Set(BASE_FLOAT.concat(net.mcols.filter(c => c.kind === "float").map(c => c.out)));
  const nodes = net.nodes.map(n => {
    const d = { id: n.name, shared_name: n.name };
    cols.forEach(c => { if (!isNull(n[c])) d[c] = n[c]; });
    const el = { data: d };
    const p = positions && positions.get(n.name);
    if (p) el.position = { x: Math.round(p.x * 20) / 10, y: Math.round(p.y * 20) / 10 };
    return el;
  });
  const edges = net.edges.map((e, i) => {
    const d = { id: "e" + i, name: `${e.source} (contains) ${e.target}`, shared_name: `${e.source} (contains) ${e.target}` };
    EDGE_COLS.forEach(c => { if (!isNull(e[c])) d[c] = e[c]; });
    return { data: d };
  });
  const doc = { format_version: "1.0", generated_by: "enrichr_to_cytoscape " + VERSION, target_cytoscapejs_version: "~2.1",
    data: netAttrs, elements: { nodes, edges } };
  // Cytoscape types a column from its values: write Double columns with a decimal point so 18 and 18.5 share one type.
  return JSON.stringify(doc, (k, v) => (floats.has(k) || k === "x" || k === "y") && typeof v === "number" && Number.isInteger(v) ? "__F__" + v : v)
    .replace(/"__F__(-?\d+)"/g, "$1.0");
}
const STYLE_XML = `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<vizmap documentVersion="3.0" id="VizMap-enrichr">
  <visualStyle name="Enrichr bipartite">
    <network>
      <visualProperty name="NETWORK_BACKGROUND_PAINT" default="#FFFFFF"/>
    </network>
    <node>
      <dependency name="nodeSizeLocked" value="true"/>
      <dependency name="nodeCustomGraphicsSizeSync" value="true"/>
      <visualProperty name="NODE_FILL_COLOR" default="#CCCCCC">
        <passthroughMapping attributeName="node_color" attributeType="string"/>
      </visualProperty>
      <visualProperty name="NODE_SIZE" default="25.0">
        <passthroughMapping attributeName="node_size" attributeType="float"/>
      </visualProperty>
      <visualProperty name="NODE_SHAPE" default="ELLIPSE">
        <discreteMapping attributeName="type" attributeType="string">
          <discreteMappingEntry attributeValue="term" value="ROUND_RECTANGLE"/>
          <discreteMappingEntry attributeValue="gene" value="ELLIPSE"/>
        </discreteMapping>
      </visualProperty>
      <visualProperty name="NODE_LABEL" default="">
        <passthroughMapping attributeName="label" attributeType="string"/>
      </visualProperty>
      <visualProperty name="NODE_LABEL_FONT_SIZE" default="10">
        <passthroughMapping attributeName="label_size" attributeType="integer"/>
      </visualProperty>
      <visualProperty name="NODE_LABEL_COLOR" default="#1D2330"/>
      <visualProperty name="NODE_BORDER_WIDTH" default="0.0">
        <passthroughMapping attributeName="node_border_width" attributeType="float"/>
      </visualProperty>
      <visualProperty name="NODE_BORDER_PAINT" default="#1D2330"/>
      <visualProperty name="NODE_TRANSPARENCY" default="255"/>
      <visualProperty name="NODE_LABEL_POSITION" default="S,N,c,0.00,3.00"/>
    </node>
    <edge>
      <visualProperty name="EDGE_STROKE_UNSELECTED_PAINT" default="#B4BCC8"/>
      <visualProperty name="EDGE_UNSELECTED_PAINT" default="#B4BCC8"/>
      <visualProperty name="EDGE_WIDTH" default="1.5"/>
      <visualProperty name="EDGE_TRANSPARENCY" default="200"/>
      <visualProperty name="EDGE_TARGET_ARROW_SHAPE" default="NONE"/>
    </edge>
  </visualStyle>
</vizmap>
`;

/* ================= verification: re-read every export and compare with the selection ================= */
function verify(ctx) {
  // ctx: {terms, sel, opts, net, files:{edges, nodes, cyjs, terms}}
  const fails = [], checks = [];
  const ok = (name, cond, detail) => { checks.push(name); if (!cond) fails.push(name + (detail ? ": " + detail : "")); };
  const { terms, sel, opts, net, files } = ctx;
  // 1. selection rule
  const passKeys = new Set(sel.pass.map(keyOf));
  const badPass = sel.pass.filter(t => !(metricOf(t, opts.metric) <= opts.cutoff) || t.n < opts.minGenes || !opts.libs.has(t.lib) || opts.excluded.has(keyOf(t)));
  ok("every exported term meets the cutoff and filters", !badPass.length, badPass.map(t => t.term).slice(0, 5).join(", "));
  const missed = terms.filter(t => !passKeys.has(keyOf(t)) && opts.libs.has(t.lib) && !opts.excluded.has(keyOf(t)) &&
    metricOf(t, opts.metric) <= opts.cutoff && t.n >= opts.minGenes && !(sel.reasons.get(keyOf(t)) || "").startsWith("outside top"));
  ok("no qualifying term was left out", !missed.length, missed.map(t => t.term).slice(0, 5).join(", "));
  ok("every loaded term is either exported or has a recorded reason", terms.every(t => passKeys.has(keyOf(t)) !== sel.reasons.has(keyOf(t))));
  // expected pairs
  const expected = new Map(); // termId -> Set(genes)
  sel.pass.forEach(t => expected.set(net.termId.get(keyOf(t)), new Set(t.genes)));
  const expPairs = new Set(); expected.forEach((gs, tid) => gs.forEach(g => expPairs.add(tid + "\u0000" + g)));
  // 2. edges.tsv
  const eRows = readTSV(files.edges);
  ok("edges.tsv header", eRows.header.join("\t") === EDGE_COLS.join("\t"));
  const ePairs = new Set(eRows.rows.map(r => r.source + "\u0000" + r.gene));
  ok("edges.tsv has one row per term–gene pair", eRows.rows.length === expPairs.size && ePairs.size === expPairs.size, `${eRows.rows.length} rows, expected ${expPairs.size}`);
  ok("edges.tsv term–gene pairs match the input exactly", [...expPairs].every(p => ePairs.has(p)));
  const termByKey = new Map(sel.pass.map(t => [net.termId.get(keyOf(t)), t]));
  const eValBad = eRows.rows.filter(r => { const t = termByKey.get(r.source); return !t || !numEq(r.adj_p_value, t.adjP) || !numEq(r.p_value, t.p) || !numEq(r.combined_score, t.cs); });
  ok("edges.tsv P / adjusted P / combined score equal the input", !eValBad.length, eValBad.slice(0, 3).map(r => r.source).join(", "));
  // 3. nodes.tsv
  const nRows = readTSV(files.nodes);
  const nameSet = new Set(nRows.rows.map(r => r.name));
  ok("nodes.tsv names are unique", nameSet.size === nRows.rows.length);
  ok("every edge endpoint exists in nodes.tsv", eRows.rows.every(r => nameSet.has(r.source) && nameSet.has(r.target)));
  const nTerms = nRows.rows.filter(r => r.type === "term");
  ok("nodes.tsv has exactly the passing terms", nTerms.length === sel.pass.length && nTerms.every(r => termByKey.has(r.name)));
  const metaBad = [];
  nTerms.forEach(r => { const t = termByKey.get(r.name); if (!t) return;
    net.mcols.forEach(c => { const raw = t.meta[c.src]; if (!metaEq(r[c.out], raw, c.kind)) metaBad.push(`${t.term} / ${c.src}: "${r[c.out]}" vs "${raw}"`); }); });
  ok("nodes.tsv: every Enrichr column equals the input value", !metaBad.length, metaBad.slice(0, 3).join("; "));
  // 4. cyjs
  let cy = null; try { cy = JSON.parse(files.cyjs); } catch (e) { }
  ok("network.cyjs is valid JSON", !!cy);
  if (cy) {
    const cn = cy.elements.nodes.map(n => n.data), ce = cy.elements.edges.map(e => e.data);
    ok("network.cyjs node and edge counts match", cn.length === nRows.rows.length && ce.length === eRows.rows.length);
    const idSet = new Set(cn.map(d => d.id));
    ok("network.cyjs ids are unique and every edge connects existing nodes", idSet.size === cn.length && ce.every(e => idSet.has(e.source) && idSet.has(e.target)));
    const cPairs = new Set(ce.map(e => e.source + "\u0000" + e.gene));
    ok("network.cyjs term–gene pairs match the input exactly", cPairs.size === expPairs.size && [...expPairs].every(p => cPairs.has(p)));
    const cyBad = [];
    cn.filter(d => d.type === "term").forEach(d => { const t = termByKey.get(d.id); if (!t) { cyBad.push(d.id); return; }
      net.mcols.forEach(c => { const v = d[c.out]; if (!metaEq(v === undefined ? "" : String(v), t.meta[c.src], c.kind)) cyBad.push(`${t.term} / ${c.src}`); }); });
    ok("network.cyjs: every Enrichr column equals the input value", !cyBad.length, cyBad.slice(0, 3).join("; "));
    const typeBad = [];
    net.mcols.forEach(c => { const vals = cn.filter(d => d.type === "term" && d[c.out] !== undefined).map(d => d[c.out]);
      if (c.kind === "string" && vals.some(v => typeof v !== "string")) typeBad.push(c.src);
      if (c.kind !== "string" && vals.some(v => typeof v !== "number")) typeBad.push(c.src); });
    ok("network.cyjs column types are consistent", !typeBad.length, typeBad.join(", "));
  }
  // 5. filtered terms
  const fRows = readTSV(files.terms);
  ok("filtered_terms.tsv has one row per passing term", fRows.rows.length === sel.pass.length);
  // 6. centrality & hubs
  const hRows = readTSV(files.hubs);
  const hubGenes = new Set(nRows.rows.filter(r => r.type === "gene" && r.is_hub === "true").map(r => r.gene_symbol));
  ok("hub_genes.tsv lists exactly the genes flagged is_hub", hRows.rows.length === hubGenes.size && hRows.rows.every(r => hubGenes.has(r.gene)));
  const cnt = new Map(); sel.pass.forEach(t => t.genes.forEach(g => cnt.set(g, (cnt.get(g) || 0) + 1)));
  const dcBad = nRows.rows.filter(r => r.type === "gene" && Number(r.degree_centrality) !== cnt.get(r.gene_symbol) / sel.pass.length);
  ok("gene degree centrality = terms containing the gene / exported terms", !dcBad.length, dcBad.slice(0, 3).map(r => r.name).join(", "));
  return { ok: !fails.length, checks, fails };
}
function readTSV(s) {
  const lines = s.replace(/\n$/, "").split("\n");
  const header = lines[0].split("\t");
  return { header, rows: lines.slice(1).filter(l => l !== "").map(l => { const f = l.split("\t"); const o = {}; header.forEach((h, i) => o[h] = f[i] === undefined ? "" : f[i]); return o; }) };
}
function numEq(s, v) { if (!isFinite(v)) return s === "" || s === undefined; return Number(s) === v; }
function metaEq(exported, raw, kind) {
  raw = raw === undefined ? "" : raw;
  const cleanRaw = raw.replace(/[\t\r\n]+/g, " ");
  if (kind === "string") return (exported || "") === (STR_NA_RE.test(cleanRaw) ? "" : cleanRaw);
  if (NA_RE.test(raw)) return exported === "" || exported === undefined;
  return Number(exported) === strictNum(raw);
}

/* ================= SHA-256 & ZIP (no dependencies) ================= */
const utf8 = s => new TextEncoder().encode(s);
function sha256(data) {
  const bytes = typeof data === "string" ? utf8(data) : data;
  const K = new Uint32Array([0x428a2f98,0x71374491,0xb5c0fbcf,0xe9b5dba5,0x3956c25b,0x59f111f1,0x923f82a4,0xab1c5ed5,0xd807aa98,0x12835b01,0x243185be,0x550c7dc3,0x72be5d74,0x80deb1fe,0x9bdc06a7,0xc19bf174,0xe49b69c1,0xefbe4786,0x0fc19dc6,0x240ca1cc,0x2de92c6f,0x4a7484aa,0x5cb0a9dc,0x76f988da,0x983e5152,0xa831c66d,0xb00327c8,0xbf597fc7,0xc6e00bf3,0xd5a79147,0x06ca6351,0x14292967,0x27b70a85,0x2e1b2138,0x4d2c6dfc,0x53380d13,0x650a7354,0x766a0abb,0x81c2c92e,0x92722c85,0xa2bfe8a1,0xa81a664b,0xc24b8b70,0xc76c51a3,0xd192e819,0xd6990624,0xf40e3585,0x106aa070,0x19a4c116,0x1e376c08,0x2748774c,0x34b0bcb5,0x391c0cb3,0x4ed8aa4a,0x5b9cca4f,0x682e6ff3,0x748f82ee,0x78a5636f,0x84c87814,0x8cc70208,0x90befffa,0xa4506ceb,0xbef9a3f7,0xc67178f2]);
  const H = new Uint32Array([0x6a09e667,0xbb67ae85,0x3c6ef372,0xa54ff53a,0x510e527f,0x9b05688c,0x1f83d9ab,0x5be0cd19]);
  const l = bytes.length, nBlocks = ((l + 9 + 63) >> 6);
  const buf = new Uint8Array(nBlocks * 64); buf.set(bytes); buf[l] = 0x80;
  const dv = new DataView(buf.buffer); dv.setUint32(buf.length - 4, (l * 8) >>> 0); dv.setUint32(buf.length - 8, Math.floor(l / 0x20000000));
  const W = new Uint32Array(64);
  for (let b = 0; b < nBlocks; b++) {
    for (let i = 0; i < 16; i++) W[i] = dv.getUint32(b * 64 + i * 4);
    for (let i = 16; i < 64; i++) { const a = W[i-15], c = W[i-2];
      const s0 = ((a>>>7)|(a<<25)) ^ ((a>>>18)|(a<<14)) ^ (a>>>3), s1 = ((c>>>17)|(c<<15)) ^ ((c>>>19)|(c<<13)) ^ (c>>>10);
      W[i] = (W[i-16] + s0 + W[i-7] + s1) >>> 0; }
    let [a, bb, c, d, e, f, g, h] = H;
    for (let i = 0; i < 64; i++) {
      const S1 = ((e>>>6)|(e<<26)) ^ ((e>>>11)|(e<<21)) ^ ((e>>>25)|(e<<7)), ch = (e & f) ^ (~e & g);
      const t1 = (h + S1 + ch + K[i] + W[i]) >>> 0;
      const S0 = ((a>>>2)|(a<<30)) ^ ((a>>>13)|(a<<19)) ^ ((a>>>22)|(a<<10)), mj = (a & bb) ^ (a & c) ^ (bb & c);
      const t2 = (S0 + mj) >>> 0;
      h = g; g = f; f = e; e = (d + t1) >>> 0; d = c; c = bb; bb = a; a = (t1 + t2) >>> 0;
    }
    H[0]+=a; H[1]+=bb; H[2]+=c; H[3]+=d; H[4]+=e; H[5]+=f; H[6]+=g; H[7]+=h;
  }
  return [...H].map(x => x.toString(16).padStart(8, "0")).join("");
}
const CRC_T = (() => { const t = new Uint32Array(256); for (let n = 0; n < 256; n++) { let c = n; for (let k = 0; k < 8; k++) c = c & 1 ? 0xEDB88320 ^ (c >>> 1) : c >>> 1; t[n] = c >>> 0; } return t; })();
function crc32(b) { let c = 0xFFFFFFFF; for (let i = 0; i < b.length; i++) c = CRC_T[(c ^ b[i]) & 0xFF] ^ (c >>> 8); return (c ^ 0xFFFFFFFF) >>> 0; }
function zip(files, date) { // files: [{name, data:string|Uint8Array}] → Uint8Array (stored, no compression)
  date = date || new Date();
  const dosT = (date.getHours() << 11) | (date.getMinutes() << 5) | (date.getSeconds() >> 1);
  const dosD = ((date.getFullYear() - 1980) << 9) | ((date.getMonth() + 1) << 5) | date.getDate();
  const parts = [], central = []; let off = 0;
  for (const f of files) {
    const name = utf8(f.name), data = typeof f.data === "string" ? utf8(f.data) : f.data, crc = crc32(data);
    const lh = new DataView(new ArrayBuffer(30));
    [[0,0x04034b50,4],[4,20,2],[6,0x0800,2],[8,0,2],[10,dosT,2],[12,dosD,2],[14,crc,4],[18,data.length,4],[22,data.length,4],[26,name.length,2],[28,0,2]]
      .forEach(([o, v, s]) => s === 4 ? lh.setUint32(o, v, true) : lh.setUint16(o, v, true));
    parts.push(new Uint8Array(lh.buffer), name, data);
    const ch = new DataView(new ArrayBuffer(46));
    [[0,0x02014b50,4],[4,20,2],[6,20,2],[8,0x0800,2],[10,0,2],[12,dosT,2],[14,dosD,2],[16,crc,4],[20,data.length,4],[24,data.length,4],[28,name.length,2],[30,0,2],[32,0,2],[34,0,2],[36,0,2],[38,0,4],[42,off,4]]
      .forEach(([o, v, s]) => s === 4 ? ch.setUint32(o, v, true) : ch.setUint16(o, v, true));
    central.push(new Uint8Array(ch.buffer), name);
    off += 30 + name.length + data.length;
  }
  const cdSize = central.reduce((s, p) => s + p.length, 0);
  const end = new DataView(new ArrayBuffer(22));
  [[0,0x06054b50,4],[4,0,2],[6,0,2],[8,files.length,2],[10,files.length,2],[12,cdSize,4],[16,off,4],[20,0,2]]
    .forEach(([o, v, s]) => s === 4 ? end.setUint32(o, v, true) : end.setUint16(o, v, true));
  const all = parts.concat(central, [new Uint8Array(end.buffer)]);
  const out = new Uint8Array(all.reduce((s, p) => s + p.length, 0)); let p = 0;
  all.forEach(a => { out.set(a, p); p += a.length; });
  return out;
}

/* ================= full export bundle ================= */
function buildExport(state) {
  // state: {terms, opts, inputs:[{name,size,sha256,rows}], fileIssues:[{file,issues}], positions:Map, netName, now:Date}
  const { terms, opts } = state;
  const sel = select(terms, opts);
  if (!sel.pass.length) return { ok: false, error: "No terms pass the current filters; nothing to export." };
  const net = buildNetwork(sel.pass, terms, opts);
  const metricName = opts.metric === "p" ? "P-value" : "Adjusted P-value";
  const netAttrs = { name: state.netName, shared_name: state.netName, tool: "enrichr_to_cytoscape " + VERSION,
    cutoff_column: metricName, cutoff_rule: `${metricName} <= ${opts.cutoffText}`, cutoff: opts.cutoff,
    min_genes: opts.minGenes, top_n: opts.topN, gene_nodes: opts.geneMode,
    libraries: [...opts.libs].join("; "), input_files: state.inputs.map(i => `${i.name} (sha256 ${i.sha256})`).join("; "),
    n_terms: sel.pass.length, n_genes: net.nodes.filter(n => n.type === "gene").length, n_edges: net.edges.length,
    gene_colour_metric: net.geneMetric, hub_rule: `top ${net.hubPct}% by ${net.geneMetric} (ties included, value > 0)`, n_hub_genes: net.hubList.length,
    created: state.now.toISOString() };
  const files = { edges: edgesTSV(net), nodes: nodesTSV(net), cyjs: cyjs(net, state.positions, netAttrs), terms: filteredTermsTSV(sel.pass, unionHeader(terms)), hubs: hubsTSV(net) };
  const v = verify({ terms, sel, opts, net, files });
  const base = (state.netName || "enrichr_network").replace(/[^\w.-]+/g, "_");
  const names = { cyjs: `${base}.cyjs`, edges: `${base}_edges.tsv`, nodes: `${base}_nodes.tsv`, terms: `${base}_filtered_terms.tsv`, hubs: `${base}_hub_genes.tsv`, style: "enrichr_bipartite_style.xml" };
  const out = { cyjs: files.cyjs, edges: files.edges, nodes: files.nodes, terms: files.terms, hubs: files.hubs, style: STYLE_XML };
  const hashes = Object.fromEntries(Object.entries(out).map(([k, s]) => [k, sha256(s)]));
  const report = makeReport(state, sel, net, v, names, hashes, metricName);
  return { ok: v.ok, verification: v, sel, net, files: out, names, report, reportName: `${base}_REPORT.txt` };
}
function colourRange(pass) {
  const v = pass.map(t => t.cs).filter(isFinite);
  if (!v.length) return "no Combined Score values";
  const lo = v.reduce((a, b) => Math.min(a, b)), hi = v.reduce((a, b) => Math.max(a, b));
  return `palest (#f6c9a8) = ${lo}, darkest (#b8361a) = ${hi}`;
}
function unionHeader(terms) { const s = []; terms.forEach(t => Object.keys(t.meta).forEach(k => { if (!s.includes(k)) s.push(k); })); return s; }
function makeReport(state, sel, net, v, names, hashes, metricName) {
  const { terms, opts } = state;
  const L = [];
  L.push(`Enrichr → Cytoscape export report`, `Tool version: ${VERSION}`, `Created: ${state.now.toISOString()}`, ``);
  L.push(`INPUT FILES`);
  state.inputs.forEach(i => L.push(`  ${i.name}  ${i.size} bytes  ${i.rows} valid terms  sha256 ${i.sha256}`));
  L.push(``, `SELECTION RULE`, `  Cutoff column: ${metricName}`, `  A term is kept when ${metricName} <= ${opts.cutoffText} (inclusive)`,
    `  Minimum genes per term: ${opts.minGenes}`, `  Top-N limit: ${opts.topN || "none"}`, `  Libraries: ${[...opts.libs].join(", ")}`,
    `  Gene nodes: ${opts.geneMode === "shared" ? "shared (one node per gene symbol)" : "one copy per term"}`,
    `  Sort order: ${metricName} ascending, then Combined Score descending, then library and term name`,
    `  Term colour: actual Combined Score, linear scale: ${colourRange(sel.pass)}. Terms without a Combined Score are grey.`,
    `  Term size: number of overlapping genes.`,
    `  Gene colour: ${GENE_METRICS[net.geneMetric]}, linear on the actual value: palest (#b9d7f0) = ${net.geneRange[0]}, darkest (#14548f) = ${net.geneRange[1]}.`);
  if (sel.tie) L.push(`  NOTE: ${sel.tie}`);
  const libs = new Set(sel.pass.map(t => t.lib));
  if (libs.size > 1 && opts.metric === "adjP") L.push(`  NOTE: Enrichr adjusts P-values within each library. With ${libs.size} libraries the FDR is controlled per library, not across the combined set.`);
  L.push(``, `RESULT`, `  Terms loaded: ${terms.length}`, `  Terms exported: ${sel.pass.length}`,
    `  Gene nodes: ${net.nodes.filter(n => n.type === "gene").length}`, `  Unique gene symbols: ${net.geneTerms.size}`, `  Edges: ${net.edges.length}`);
  L.push(``, `CENTRALITY (computed on the exported network)`,
    `  Graph: the exported term–gene network at gene-symbol level, unweighted and undirected: ${net.centrality.nNodes} nodes, ${net.centrality.nEdges} edges.`,
    `  Because it is computed after filtering, every value changes when the cutoff, filters or libraries change.`,
    `  degree: number of neighbours (gene: exported terms containing it; term: its genes).`,
    `  degree_centrality: bipartite-normalised degree = degree / size of the opposite node set (gene: / ${sel.pass.length} exported terms; term: / ${net.geneTerms.size} unique genes).`,
    `  betweenness: exact shortest-path betweenness (Brandes 2001) over all term and gene nodes, normalised as networkx does for undirected graphs: raw / ((n-1)(n-2)), n = ${net.centrality.nNodes}.`
      + (net.centrality.btwSkipped ? ` NOT COMPUTED: ${net.centrality.btwSkipped}.` : ``),
    `  In per-term-copy mode each gene copy carries its gene symbol's values.`,
    `  Hub genes: top ${net.hubPct}% of ${net.geneTerms.size} genes by ${GENE_METRICS[net.geneMetric]} (k = ${net.hub.k}); every gene tied with the k-th value (${net.hub.threshold}) is included; genes with value 0 are never hubs.`,
    `  ${net.hubList.length} hub gene(s), flagged is_hub = true and drawn with a dark border:`);
  net.hubList.forEach(h => L.push(`    ${h.gene}\tterms=${h.n_terms}\tdegree_centrality=${h.degree_centrality}\tbetweenness=${h.betweenness === null ? "n/a" : h.betweenness}`));
  net.notes.forEach(n => L.push(`  NOTE: ${n}`));
  L.push(`  CAVEATS: these are hubs of an enrichment network (genes shared by many enriched terms), not protein-interaction hubs.`,
    `  Redundant, overlapping terms (common in GO) inflate the degree and betweenness of the genes they share; consider a top-N limit or a single library.`);
  const byReason = {}; sel.reasons.forEach((r, k) => { (byReason[r] = byReason[r] || []).push(k); });
  L.push(``, `TERMS NOT EXPORTED (by reason)`);
  Object.entries(byReason).forEach(([r, ks]) => { L.push(`  ${r}: ${ks.length}`); if (r !== "above cutoff" && r !== "library not selected") ks.slice(0, 200).forEach(k => L.push(`    - ${k}`)); });
  if (!Object.keys(byReason).length) L.push(`  none`);
  L.push(``, `ENRICHR COLUMNS CARRIED ONTO TERM NODES`);
  net.mcols.forEach(c => L.push(`  ${c.src}${c.out !== c.src ? ` (as "${c.out}")` : ""}: ${c.kind}`));
  L.push(``, `INPUT WARNINGS`);
  let nw = 0;
  state.fileIssues.forEach(fi => fi.issues.forEach(i => { nw++; L.push(`  [${i.level}] ${fi.file}: ${i.msg}`); i.items.slice(0, 50).forEach(x => L.push(`      ${x}`)); if (i.items.length > 50) L.push(`      … ${i.items.length - 50} more`); }));
  if (!nw) L.push(`  none`);
  L.push(``, `VERIFICATION (exports re-read and compared with the input)`, `  Result: ${v.ok ? "PASSED" : "FAILED"}`);
  v.checks.forEach(c => L.push(`  ${v.fails.some(f => f.startsWith(c)) ? "FAIL" : "ok  "} ${c}`));
  v.fails.forEach(f => L.push(`  ! ${f}`));
  L.push(``, `OUTPUT FILES (sha256)`);
  Object.entries(names).forEach(([k, n]) => L.push(`  ${n}  ${hashes[k]}`));
  L.push(``, `HOW TO OPEN IN CYTOSCAPE`, `  File > Import > Network from File > ${names.cyjs}`, `  File > Import > Styles from File > ${names.style}, then choose style "Enrichr bipartite".`,
    `  Note: Cytoscape reads every number in a .cyjs file as Double (decimal), including whole-number columns such as Rank.`,
    `  If you need Integer column types, use the table route: import ${names.edges} as a network (new network collection), then ${names.nodes} as node table columns keyed on "name".`, ``);
  return L.join("\n");
}

const API = { VERSION, colourRange, centrality, hubRule, GENE_METRICS, parseEnrichr, parseTable, strictNum, mergeLoaded, select, metricOf, keyOf, metaColumns, buildNetwork,
  edgesTSV, nodesTSV, cyjs, filteredTermsTSV, verify, sha256, crc32, zip, buildExport, STYLE_XML, readTSV, compareTerms };
if (typeof module !== "undefined" && module.exports) module.exports = API; else root.E2C = API;
})(typeof window !== "undefined" ? window : globalThis);
