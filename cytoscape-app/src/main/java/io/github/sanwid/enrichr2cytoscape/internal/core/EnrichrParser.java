package io.github.sanwid.enrichr2cytoscape.internal.core;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads an Enrichr "Export entries to table" file, or gseapy output (CSV/TSV), and validates it.
 * Port of parseEnrichr() in the web tool's src/core.js; the rules and messages are the same.
 */
public final class EnrichrParser {

	private EnrichrParser() {}

	/** Result of reading one file. When {@code ok} is false, {@code issues} holds at least one ERROR. */
	public static final class Result {
		public final boolean ok;
		public final List<Term> rows;
		public final List<String> header;
		public final char delimiter;
		public final List<Issue> issues;

		Result(boolean ok, List<Term> rows, List<String> header, char delimiter, List<Issue> issues) {
			this.ok = ok;
			this.rows = rows;
			this.header = header;
			this.delimiter = delimiter;
			this.issues = issues;
		}

		static Result fail(List<Issue> issues) { return new Result(false, List.of(), List.of(), '\0', issues); }
		static Result fail(Issue i) { return fail(new ArrayList<>(List.of(i))); }
	}

	static final Pattern NUM_RE = Pattern.compile("^[+-]?(\\d+(\\.\\d*)?|\\.\\d+)([eE][+-]?\\d+)?$");
	static final Pattern NA_RE = Pattern.compile("^(na|nan|n/a|null|none|-|)$", Pattern.CASE_INSENSITIVE);
	static final Pattern STR_NA_RE = Pattern.compile("^(na|nan|n/a|null|none)$", Pattern.CASE_INSENSITIVE);
	private static final Pattern WS_RUN = Pattern.compile("[\\t\\r\\n]+");
	private static final Pattern OVERLAP = Pattern.compile("^(\\d+)\\s*/\\s*(\\d+)$");
	private static final String MONTHS = "jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec";
	private static final List<Pattern> EXCEL_DATE = List.of(
			Pattern.compile("^\\d{1,2}-(" + MONTHS + ")$", Pattern.CASE_INSENSITIVE),
			Pattern.compile("^(" + MONTHS + ")-\\d{1,2}$", Pattern.CASE_INSENSITIVE),
			Pattern.compile("^\\d{1,2}/\\d{1,2}/\\d{2,4}$"),
			Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$"),
			Pattern.compile("^\\d+(\\.\\d+)?E\\+\\d+$", Pattern.CASE_INSENSITIVE),
			Pattern.compile("^\\d{5}$"));

	private static final Map<String, List<String>> COLS = new LinkedHashMap<>();
	static {
		COLS.put("term", List.of("term", "termname", "name", "description", "pathway"));
		COLS.put("lib", List.of("geneset", "library", "genesetlibrary", "genesets"));
		COLS.put("overlap", List.of("overlap"));
		COLS.put("p", List.of("pvalue", "pval", "p"));
		COLS.put("adjP", List.of("adjustedpvalue", "adjpvalue", "padj", "padjusted", "qvalue", "fdr", "fdrqval", "adjp", "bhpvalue"));
		COLS.put("or", List.of("oddsratio"));
		COLS.put("cs", List.of("combinedscore"));
		COLS.put("genes", List.of("genes", "overlappinggenes", "genelist", "overlapgenes"));
	}

	/** Strict number: only plain decimal or scientific notation. "0,05", "1e", " " are NaN. */
	public static double strictNum(String s) {
		if (s == null) return Double.NaN;
		s = s.trim();
		return NUM_RE.matcher(s).matches() ? Double.parseDouble(s) : Double.NaN;
	}

	static String norm(String s) { return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", ""); }

	/* ---------------- bytes ---------------- */

	static String sniffBinary(byte[] b) {
		if (startsWith(b, 0x50, 0x4B, 0x03, 0x04)) return "a ZIP/Excel (.xlsx) file. In Excel use File → Save As → Text (Tab delimited), or download the table .txt from Enrichr";
		if (startsWith(b, 0xD0, 0xCF, 0x11, 0xE0)) return "an old Excel (.xls) file. Save it as Text (Tab delimited) first";
		if (startsWith(b, 0x1F, 0x8B)) return "a gzip-compressed file. Decompress it first";
		if (startsWith(b, 0x25, 0x50, 0x44, 0x46)) return "a PDF";
		boolean utf16 = startsWith(b, 0xFF, 0xFE) || startsWith(b, 0xFE, 0xFF);
		int n = Math.min(b.length, 4096);
		if (!utf16) for (int i = 0; i < n; i++) if (b[i] == 0) return "a binary file, not a text table";
		return null;
	}

	private static boolean startsWith(byte[] b, int... sig) {
		if (b.length < sig.length) return false;
		for (int i = 0; i < sig.length; i++) if ((b[i] & 0xFF) != sig[i]) return false;
		return true;
	}

	static String decode(byte[] b, List<Issue> issues) {
		if (startsWith(b, 0xFF, 0xFE)) {
			issues.add(Issue.info("encoding", "File is UTF-16 (Excel \"Unicode Text\"); decoded as UTF-16LE."));
			return new String(b, 2, b.length - 2, StandardCharsets.UTF_16LE);
		}
		if (startsWith(b, 0xFE, 0xFF)) {
			issues.add(Issue.info("encoding", "File is UTF-16BE; decoded accordingly."));
			return new String(b, 2, b.length - 2, StandardCharsets.UTF_16BE);
		}
		try {
			CharBuffer cb = StandardCharsets.UTF_8.newDecoder()
					.onMalformedInput(CodingErrorAction.REPORT)
					.onUnmappableCharacter(CodingErrorAction.REPORT)
					.decode(ByteBuffer.wrap(b));
			return cb.toString();
		} catch (CharacterCodingException e) {
			issues.add(Issue.warn("encoding", "File is not valid UTF-8; decoded as Windows-1252 (Latin-1). Check that special characters in term names look right."));
			return new String(b, Charset.forName("windows-1252"));
		}
	}

	/* ---------------- table ---------------- */

	static final class Row {
		final List<String> fields;
		final int line;
		Row(List<String> fields, int line) { this.fields = fields; this.line = line; }
	}

	static final class Table {
		final List<Row> rows;
		final char delim;
		final String error;
		Table(List<Row> rows, char delim, String error) { this.rows = rows; this.delim = delim; this.error = error; }
	}

	static char detectDelimiter(String headerLine) {
		if (headerLine.indexOf('\t') >= 0) return '\t';
		int c = 0, s = 0;
		boolean q = false;
		for (int i = 0; i < headerLine.length(); i++) {
			char ch = headerLine.charAt(i);
			if (ch == '"') q = !q;
			else if (!q && ch == ',') c++;
			else if (!q && ch == ';') s++;
		}
		if (c == 0 && s == 0) return '\0';
		return s > c ? ';' : ',';
	}

	/** TSV: Enrichr writes unquoted fields. A field is unquoted only if it is fully wrapped in quotes. */
	static String unquoteTsvField(String f) {
		if (f.length() >= 2 && f.charAt(0) == '"' && f.charAt(f.length() - 1) == '"') {
			String inner = f.substring(1, f.length() - 1);
			if (!inner.replace("\"\"", "").contains("\"")) return inner.replace("\"\"", "\"");
		}
		return f;
	}

	private static final Pattern NEWLINE = Pattern.compile("\\r\\n|\\n|\\r");

	static Table parseTable(String text) {
		if (text.startsWith("﻿")) text = text.substring(1);
		Matcher m = NEWLINE.matcher(text);
		String headerLine = m.find() ? text.substring(0, m.start()) : text;
		char delim = detectDelimiter(headerLine);
		if (delim == '\0') return new Table(null, '\0', "Could not find a tab, comma or semicolon separating the columns in the first line.");
		List<Row> rows = new ArrayList<>();
		if (delim == '\t') {
			String[] lines = NEWLINE.split(text, -1);
			for (int i = 0; i < lines.length; i++) {
				String l = lines[i];
				if (l.trim().isEmpty()) continue;
				String[] parts = l.split("\t", -1);
				List<String> f = new ArrayList<>(parts.length);
				for (String p : parts) f.add(unquoteTsvField(p));
				rows.add(new Row(f, i + 1));
			}
		} else {
			List<String> row = new ArrayList<>();
			StringBuilder f = new StringBuilder();
			boolean q = false, wasQuoted = false;
			int line = 1, rowLine = 1;
			for (int i = 0; i < text.length(); i++) {
				char c = text.charAt(i);
				if (q) {
					if (c == '"') {
						if (i + 1 < text.length() && text.charAt(i + 1) == '"') { f.append('"'); i++; }
						else q = false;
					} else {
						if (c == '\n') line++;
						f.append(c);
					}
				} else if (c == '"' && f.length() == 0 && !wasQuoted) {
					q = true; wasQuoted = true;
				} else if (c == delim) {
					row.add(f.toString()); f.setLength(0); wasQuoted = false;
				} else if (c == '\n' || c == '\r') {
					if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
					row.add(f.toString()); f.setLength(0); wasQuoted = false;
					if (row.stream().anyMatch(x -> !x.trim().isEmpty())) rows.add(new Row(row, rowLine));
					row = new ArrayList<>();
					line++; rowLine = line;
				} else f.append(c);
			}
			if (q) return new Table(null, delim, "Unclosed quote starting near line " + rowLine + ". The file is malformed.");
			row.add(f.toString());
			if (row.stream().anyMatch(x -> !x.trim().isEmpty())) rows.add(new Row(row, rowLine));
		}
		return new Table(rows, delim, null);
	}

	/* ---------------- Enrichr ---------------- */

	public static Result parse(byte[] bytes, String fileName) {
		List<Issue> issues = new ArrayList<>();
		if (bytes.length == 0) return Result.fail(Issue.error("empty", "The file is empty."));
		String bin = sniffBinary(bytes);
		if (bin != null) return Result.fail(Issue.error("binary", "This looks like " + bin + "."));
		String text = decode(bytes, issues);
		return parseText(text, fileName, issues);
	}

	public static Result parse(String text, String fileName) {
		return parseText(text, fileName, new ArrayList<>());
	}

	private static final Pattern HTML = Pattern.compile("^\\s*<(!doctype|html|\\?xml)", Pattern.CASE_INSENSITIVE);

	private static Result parseText(String text, String fileName, List<Issue> issues) {
		if (text.trim().isEmpty()) return Result.fail(Issue.error("empty", "The file is empty."));
		if (HTML.matcher(text).find())
			return Result.fail(Issue.error("html", "This is an HTML/XML page, not an Enrichr table. Use the Enrichr 'Export entries to table' download."));

		Table t = parseTable(text);
		if (t.error != null) return Result.fail(Issue.error("parse", t.error));
		if (t.rows.size() < 2) return Result.fail(Issue.error("norows", "The file has a header but no data rows."));

		List<String> H = new ArrayList<>();
		for (String h : t.rows.get(0).fields) H.add(h.trim());
		Map<String, Integer> seen = new LinkedHashMap<>();
		List<String> dups = new ArrayList<>();
		for (String h : H) {
			if (h.isEmpty()) continue;
			String k = h.toLowerCase(Locale.ROOT);
			int c = seen.merge(k, 1, Integer::sum);
			if (c == 2) dups.add(k);
		}
		if (!dups.isEmpty())
			return Result.fail(Issue.error("dupheader", "Duplicate column names: " + String.join(", ", dups) + ". Each column must have a unique name."));
		int emptyHeaders = 0;
		for (String h : H) if (h.isEmpty()) emptyHeaders++;

		List<String> hn = new ArrayList<>();
		for (String h : H) hn.add(norm(h));
		Map<String, Integer> map = new HashMap<>();
		for (Map.Entry<String, List<String>> e : COLS.entrySet()) {
			int idx = -1;
			for (String n : e.getValue()) { idx = hn.indexOf(n); if (idx >= 0) break; }
			map.put(e.getKey(), idx);
		}
		int iTerm = map.get("term"), iLib = map.get("lib"), iOverlap = map.get("overlap"), iP = map.get("p"),
				iAdj = map.get("adjP"), iOr = map.get("or"), iCs = map.get("cs"), iGenes = map.get("genes");
		List<String> missing = new ArrayList<>();
		if (iTerm < 0) missing.add("Term");
		if (iGenes < 0) missing.add("Genes");
		if (iP < 0 && iAdj < 0) missing.add("P-value or Adjusted P-value");
		if (!missing.isEmpty())
			return Result.fail(Issue.error("columns", "Required column(s) not found: " + String.join(", ", missing)
					+ ". Columns in this file: " + String.join(" | ", H)));
		if (iAdj < 0) issues.add(Issue.warn("noadj", "No adjusted P-value (FDR) column. Only the raw P-value can be used as a cutoff, which does not correct for multiple testing."));
		StringBuilder used = new StringBuilder("Columns used: Term = \"" + H.get(iTerm) + "\", Genes = \"" + H.get(iGenes) + "\"");
		if (iP >= 0) used.append(", P-value = \"").append(H.get(iP)).append('"');
		if (iAdj >= 0) used.append(", Adjusted P-value = \"").append(H.get(iAdj)).append('"');
		if (iCs >= 0) used.append(", Combined Score = \"").append(H.get(iCs)).append('"');
		if (iLib >= 0) used.append(", Library = \"").append(H.get(iLib)).append('"');
		issues.add(Issue.info("mapping", used.append('.').toString()));
		if (emptyHeaders > 0) issues.add(Issue.warn("emptyheader", emptyHeaders + " column(s) have no header name and were ignored."));

		String libDefault = (fileName == null ? "input" : fileName)
				.replaceAll("(?i)\\.(txt|tsv|csv)$", "").replaceAll("(?i)_table$", "");

		List<Term> out = new ArrayList<>();
		List<String> bFields = new ArrayList<>(), bNoTerm = new ArrayList<>(), bNoGenes = new ArrayList<>(), bP = new ArrayList<>(),
				bAdj = new ArrayList<>(), bAdjLtP = new ArrayList<>(), bDupGenes = new ArrayList<>(), bOvMis = new ArrayList<>(), bBadOv = new ArrayList<>();
		for (int r = 1; r < t.rows.size(); r++) {
			Row row = t.rows.get(r);
			List<String> F = row.fields;
			int line = row.line;
			int len = F.size();
			while (len > H.size() && F.get(len - 1).trim().isEmpty()) len--;
			F = F.subList(0, len);
			if (F.size() != H.size()) { bFields.add("line " + line + ": " + F.size() + " fields, header has " + H.size()); continue; }
			String term = WS_RUN.matcher(F.get(iTerm)).replaceAll(" ").trim();
			if (term.isEmpty()) { bNoTerm.add("line " + line); continue; }
			String gRaw = WS_RUN.matcher(F.get(iGenes)).replaceAll(" ").trim();
			String sep = gRaw.contains(";") ? ";" : gRaw.contains(",") ? "," : gRaw.contains("|") ? "|" : null;
			List<String> gList = new ArrayList<>();
			for (String g : sep == null ? new String[] { gRaw } : gRaw.split(Pattern.quote(sep), -1)) {
				g = g.trim();
				if (!g.isEmpty()) gList.add(g);
			}
			List<String> genes = new ArrayList<>(new LinkedHashSet<>(gList));
			if (genes.size() != gList.size()) bDupGenes.add(term + " (line " + line + ")");
			if (genes.isEmpty()) { bNoGenes.add(term + " (line " + line + ")"); continue; }
			String pRaw = iP >= 0 ? F.get(iP).trim() : "", adjRaw = iAdj >= 0 ? F.get(iAdj).trim() : "";
			double p = iP >= 0 ? strictNum(pRaw) : Double.NaN, adjP = iAdj >= 0 ? strictNum(adjRaw) : Double.NaN;
			if (iP >= 0 && !(p >= 0 && p <= 1)) { bP.add(term + " (line " + line + "): \"" + pRaw + "\""); p = Double.NaN; }
			if (iAdj >= 0 && !(adjP >= 0 && adjP <= 1)) { bAdj.add(term + " (line " + line + "): \"" + adjRaw + "\""); adjP = Double.NaN; }
			if (Double.isFinite(p) && Double.isFinite(adjP) && adjP < p * (1 - 1e-9)) bAdjLtP.add(term + ": P=" + pRaw + ", adj=" + adjRaw);
			String overlap = iOverlap >= 0 ? F.get(iOverlap).trim() : "";
			if (iOverlap >= 0) {
				Matcher om = OVERLAP.matcher(overlap);
				if (!om.matches()) bBadOv.add(term + ": \"" + overlap + "\"");
				else if (Integer.parseInt(om.group(1)) != genes.size())
					bOvMis.add(term + ": Overlap says " + om.group(1) + ", Genes lists " + genes.size());
			}
			LinkedHashMap<String, String> meta = new LinkedHashMap<>();
			for (int i = 0; i < H.size(); i++) if (!H.get(i).isEmpty()) meta.put(H.get(i), F.get(i).trim());
			String lib = iLib >= 0 && !F.get(iLib).trim().isEmpty() ? F.get(iLib).trim() : libDefault;
			out.add(new Term(term, lib, overlap, p, adjP, iOr >= 0 ? strictNum(F.get(iOr)) : Double.NaN,
					iCs >= 0 ? strictNum(F.get(iCs)) : Double.NaN, genes, meta, line, fileName));
		}
		addIf(issues, bFields, "fields", bFields.size() + " row(s) have the wrong number of columns and were SKIPPED.");
		addIf(issues, bNoTerm, "noterm", bNoTerm.size() + " row(s) have an empty Term and were SKIPPED.");
		addIf(issues, bNoGenes, "nogenes", bNoGenes.size() + " term(s) have an empty Genes field and were SKIPPED.");
		addIf(issues, bP, "pbad", bP.size() + " term(s) have a P-value that is missing, not a number, or outside 0–1. They can never pass a P-value cutoff. (A comma decimal like \"0,05\" counts as invalid.)");
		addIf(issues, bAdj, "adjbad", bAdj.size() + " term(s) have an adjusted P-value that is missing, not a number, or outside 0–1. They can never pass an FDR cutoff.");
		addIf(issues, bAdjLtP, "adjltp", bAdjLtP.size() + " term(s) have adjusted P < raw P, which Benjamini–Hochberg cannot produce. Columns may be swapped or the file edited.");
		addIf(issues, bDupGenes, "dupgenes", bDupGenes.size() + " term(s) list the same gene twice; duplicates were collapsed.");
		addIf(issues, bBadOv, "badoverlap", bBadOv.size() + " term(s) have an Overlap value not in the form k/N.");
		addIf(issues, bOvMis, "overlapmismatch", bOvMis.size() + " term(s): the Overlap count does not match the number of genes listed. The gene list was used.");
		if (out.isEmpty()) {
			issues.add(Issue.error("novalid", "No valid rows remain after validation."));
			return Result.fail(issues);
		}

		// duplicate terms within this file: identical rows -> keep one; conflicting rows -> drop every copy
		Map<String, Term> byKey = new HashMap<>();
		Set<Term> dropped = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
		Set<Term> conflict = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
		List<String> dupSame = new ArrayList<>(), dupConflict = new ArrayList<>();
		for (Term row : out) {
			String k = row.lib + "\u0000" + row.term;
			Term a = byKey.putIfAbsent(k, row);
			if (a == null) continue;
			if (a.meta.equals(row.meta)) { dropped.add(row); dupSame.add(row.term); }
			else { conflict.add(a); conflict.add(row); dupConflict.add(row.term + " (lines " + a.line + " and " + row.line + ")"); }
		}
		List<Term> rows = new ArrayList<>();
		for (Term row : out) if (!dropped.contains(row)) rows.add(row);
		if (!dupSame.isEmpty()) issues.add(Issue.info("dupsame", dupSame.size() + " exact duplicate row(s) removed.", dupSame));
		if (!dupConflict.isEmpty()) {
			rows.removeIf(conflict::contains);
			issues.add(Issue.warn("dupconflict", dupConflict.size() + " term(s) appear more than once with DIFFERENT values. All copies were SKIPPED because it is unclear which is right.", dupConflict));
		}
		if (rows.isEmpty()) {
			issues.add(Issue.error("novalid", "No valid rows remain after validation."));
			return Result.fail(issues);
		}
		geneSymbolChecks(rows, issues);
		return new Result(true, rows, List.copyOf(H), t.delim, issues);
	}

	private static void addIf(List<Issue> issues, List<String> items, String code, String msg) {
		if (!items.isEmpty()) issues.add(Issue.warn(code, msg, items));
	}

	static void geneSymbolChecks(List<Term> rows, List<Issue> issues) {
		Set<String> all = new LinkedHashSet<>();
		for (Term r : rows) all.addAll(r.genes);
		List<String> mangled = new ArrayList<>();
		for (String g : all) if (EXCEL_DATE.stream().anyMatch(re -> re.matcher(g).matches())) mangled.add(g);
		if (!mangled.isEmpty())
			issues.add(Issue.warn("excel", mangled.size() + " gene name(s) look like Excel turned them into dates or numbers (e.g. SEPT2 → \"2-Sep\", MARCH1 → \"1-Mar\"). They are kept as written; fix the source file if they are wrong.", mangled));
		Map<String, Set<String>> byUpper = new LinkedHashMap<>();
		for (String g : all) byUpper.computeIfAbsent(g.toUpperCase(Locale.ROOT), k -> new LinkedHashSet<>()).add(g);
		List<String> caseDup = new ArrayList<>();
		for (Set<String> s : byUpper.values()) if (s.size() > 1) caseDup.add(String.join(" / ", s));
		if (!caseDup.isEmpty())
			issues.add(Issue.warn("case", caseDup.size() + " gene(s) appear with different capitalisation and will be SEPARATE nodes (e.g. " + caseDup.get(0) + "). Check for mixed human/mouse libraries.", caseDup));
		List<String> ws = new ArrayList<>();
		for (String g : all) if (g.matches(".*\\s.*")) ws.add(g);
		if (!ws.isEmpty()) issues.add(Issue.warn("ws", ws.size() + " gene name(s) contain spaces.", ws));
	}

	/* ---------------- several files ---------------- */

	/** Result of adding one file's terms to those already loaded. */
	public static final class Merge {
		public final List<Term> added;
		public final List<Issue> issues;
		Merge(List<Term> added, List<Issue> issues) { this.added = added; this.issues = issues; }
	}

	public static Merge merge(List<Term> existing, List<Term> incoming) {
		Map<String, Term> have = new HashMap<>();
		for (Term t : existing) have.put(t.lib + "\u0000" + t.term, t);
		List<Term> added = new ArrayList<>();
		List<String> same = new ArrayList<>(), conflicts = new ArrayList<>();
		for (Term t : incoming) {
			String k = t.lib + "\u0000" + t.term;
			Term h = have.get(k);
			if (h == null) { added.add(t); have.put(k, t); continue; }
			if (h.meta.equals(t.meta)) same.add(t.term);
			else conflicts.add(t.term + " [" + t.lib + "]");
		}
		List<Issue> issues = new ArrayList<>();
		if (!same.isEmpty()) issues.add(Issue.info("mergesame", same.size() + " term(s) were already loaded from another file with identical values and were not added twice.", same));
		if (!conflicts.isEmpty()) issues.add(Issue.warn("mergeconflict", conflicts.size() + " term(s) were already loaded from another file with DIFFERENT values. The first file's version was kept. If both files are the same library from different analyses, rename one file so they get separate library names.", conflicts));
		return new Merge(added, issues);
	}

	/** Species guessed from a library name, or null. Used to warn when human and mouse libraries are mixed. */
	public static String speciesOf(String lib) {
		if (Pattern.compile("human|hsa|homo", Pattern.CASE_INSENSITIVE).matcher(lib).find()) return "human";
		if (Pattern.compile("mouse|mmu|mus_", Pattern.CASE_INSENSITIVE).matcher(lib).find()) return "mouse";
		if (Pattern.compile("rat\\b|rno|rattus", Pattern.CASE_INSENSITIVE).matcher(lib).find()) return "rat";
		return null;
	}
}
