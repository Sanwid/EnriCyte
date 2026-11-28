package io.github.sanwid.enrichr2cytoscape.internal.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The term–gene (bipartite) network, independent of Cytoscape so it can be unit-tested.
 * Port of buildNetwork() in the web tool's src/core.js.
 *
 * Term nodes: colour = Combined Score (linear, lowest exported term palest), size = gene count.
 * Gene nodes: colour and size = degree centrality on the exported network.
 */
public final class NetworkModel {

	public static final String TERM_PALE = "#f6c9a8", TERM_DARK = "#b8361a", TERM_NONE = "#BDBDBD";
	public static final String GENE_PALE = "#b9d7f0", GENE_DARK = "#14548f";

	public static final class Element {
		public final String name;
		public final Map<String, Object> attrs = new LinkedHashMap<>();
		Element(String name) { this.name = name; }
	}

	public static final class Edge {
		public final String source, target;
		public final Map<String, Object> attrs = new LinkedHashMap<>();
		Edge(String source, String target) { this.source = source; this.target = target; }
	}

	/** An input column carried onto term nodes. */
	public static final class MetaColumn {
		public final String src, out;
		public final Class<?> type;
		MetaColumn(String src, String out, Class<?> type) { this.src = src; this.out = out; this.type = type; }
	}

	public final List<Element> nodes = new ArrayList<>();
	public final List<Edge> edges = new ArrayList<>();
	public final Map<String, Class<?>> nodeColumns = new LinkedHashMap<>();
	public final Map<String, Class<?>> edgeColumns = new LinkedHashMap<>();
	public final List<MetaColumn> metaColumns;
	/** Gene symbol to the names of exported terms that contain it. */
	public final Map<String, List<String>> geneTerms = new LinkedHashMap<>();
	public double csMin = Double.NaN, csMax = Double.NaN;
	public int minDegree, maxDegree;
	public int termCount;

	private NetworkModel(List<MetaColumn> metaColumns) { this.metaColumns = metaColumns; }

	/* ---------------- columns ---------------- */

	private static final Set<String> RESERVED = Set.of("id", "name", "shared name", "shared_name", "selected", "suid", "label", "type", "gene_symbol",
			"library", "adj_p_value", "p_value", "neg_log10_metric", "combined_score", "odds_ratio", "overlap_k", "term_set_size", "gene_ratio",
			"n_genes", "n_terms", "degree", "degree_centrality", "terms", "node_size", "node_color", "label_size", "shape", "source_file",
			"source_line", "interaction", "shared interaction");
	private static final Pattern INT_RE = Pattern.compile("^[+-]?\\d+$");
	private static final Pattern PROB = Pattern.compile("p[-_ .]?val|q[-_ .]?val|fdr", Pattern.CASE_INSENSITIVE);

	static List<MetaColumn> metaColumns(List<Term> terms) {
		List<String> order = new ArrayList<>();
		Set<String> seen = new HashSet<>();
		for (Term t : terms) for (String k : t.meta.keySet()) if (seen.add(k)) order.add(k);
		Set<String> used = new HashSet<>();
		List<MetaColumn> out = new ArrayList<>();
		for (String src : order) {
			List<String> vals = new ArrayList<>();
			for (Term t : terms) {
				String v = t.meta.get(src);
				if (v != null && !EnrichrParser.NA_RE.matcher(v).matches()) vals.add(v);
			}
			boolean numeric = !vals.isEmpty() && vals.stream().allMatch(v -> EnrichrParser.NUM_RE.matcher(v).matches());
			boolean isInt = numeric && vals.stream().allMatch(v -> INT_RE.matcher(v).matches() && Math.abs(Double.parseDouble(v)) < 2147483647d);
			String name = src;
			while (RESERVED.contains(name.toLowerCase(Locale.ROOT)) || used.contains(name.toLowerCase(Locale.ROOT))) name = "Enrichr " + name;
			used.add(name.toLowerCase(Locale.ROOT));
			// P-/q-values are probabilities: always Double, even if every value is a whole number (e.g. Enrichr's all-0 "Old P-value").
			boolean prob = PROB.matcher(src).find();
			Class<?> type = !numeric ? String.class : isInt && !prob ? Integer.class : Double.class;
			out.add(new MetaColumn(src, name, type));
		}
		return out;
	}

	static Object metaValue(String raw, Class<?> type) {
		if (raw == null) return null;
		if (type == String.class) return raw.isEmpty() || EnrichrParser.STR_NA_RE.matcher(raw).matches() ? null : raw;
		if (EnrichrParser.NA_RE.matcher(raw).matches()) return null;
		double d = EnrichrParser.strictNum(raw);
		if (Double.isNaN(d)) return null;
		return type == Integer.class ? (Object) (int) d : (Object) d;
	}

	/* ---------------- helpers ---------------- */

	static String mix(String a, String b, double s) {
		StringBuilder sb = new StringBuilder("#");
		for (int i = 1; i <= 5; i += 2) {
			int va = Integer.parseInt(a.substring(i, i + 2), 16), vb = Integer.parseInt(b.substring(i, i + 2), 16);
			sb.append(String.format("%02x", Math.round(va + (vb - va) * s)));
		}
		return sb.toString();
	}

	private static final Pattern OVERLAP = Pattern.compile("^\\s*(\\d+)\\s*/\\s*(\\d+)\\s*$");

	private static Double fin(double v) { return Double.isFinite(v) ? v : null; }

	private static double round1(double v) { return Math.round(v * 10) / 10.0; }

	/* ---------------- build ---------------- */

	/**
	 * @param pass     terms that passed the selection, in order
	 * @param allTerms every loaded term (decides the meta column types, so they do not change with the cutoff)
	 */
	public static NetworkModel build(List<Term> pass, List<Term> allTerms, Metric metric, boolean copyGenesPerTerm) {
		NetworkModel net = new NetworkModel(metaColumns(allTerms));
		net.termCount = pass.size();
		declareColumns(net);

		for (Term t : pass) for (String g : t.genes) net.geneTerms.computeIfAbsent(g, k -> new ArrayList<>()).add(t.term);
		double cMin = Double.POSITIVE_INFINITY, cMax = Double.NEGATIVE_INFINITY;
		int maxN = 1;
		for (Term t : pass) {
			if (Double.isFinite(t.combinedScore)) { cMin = Math.min(cMin, t.combinedScore); cMax = Math.max(cMax, t.combinedScore); }
			maxN = Math.max(maxN, t.n());
		}
		if (cMin <= cMax) { net.csMin = cMin; net.csMax = cMax; }
		int nTerms = pass.size(), nGenes = net.geneTerms.size();
		int minDeg = Integer.MAX_VALUE, maxDeg = 0;
		for (List<String> v : net.geneTerms.values()) { minDeg = Math.min(minDeg, v.size()); maxDeg = Math.max(maxDeg, v.size()); }
		net.minDegree = nGenes == 0 ? 0 : minDeg;
		net.maxDegree = maxDeg;

		Map<String, Integer> nameCount = new HashMap<>();
		for (Term t : pass) nameCount.merge(t.term, 1, Integer::sum);
		Set<String> taken = new HashSet<>();
		if (!copyGenesPerTerm) taken.addAll(net.geneTerms.keySet());
		Map<Term, String> termId = new java.util.IdentityHashMap<>();
		Map<String, Element> nodes = new LinkedHashMap<>();

		for (Term t : pass) {
			String id = nameCount.get(t.term) > 1 ? t.term + " [" + t.lib + "]" : t.term;
			while (taken.contains(id)) id += " (term)";
			taken.add(id);
			termId.put(t, id);
			Double s = !Double.isFinite(t.combinedScore) ? null : cMax > cMin ? (t.combinedScore - cMin) / (cMax - cMin) : 1.0;
			Element e = new Element(id);
			Map<String, Object> a = e.attrs;
			a.put("label", t.term);
			a.put("type", "term");
			a.put("library", t.lib);
			a.put("adj_p_value", fin(t.adjP));
			a.put("p_value", fin(t.p));
			a.put("neg_log10_metric", -Math.log10(Math.max(t.metric(metric), 1e-300)));
			a.put("combined_score", fin(t.combinedScore));
			a.put("odds_ratio", fin(t.oddsRatio));
			Matcher m = OVERLAP.matcher(t.overlap == null ? "" : t.overlap);
			if (m.matches()) {
				int k = Integer.parseInt(m.group(1)), n = Integer.parseInt(m.group(2));
				a.put("overlap_k", k);
				a.put("term_set_size", n);
				a.put("gene_ratio", n != 0 ? (double) k / n : null);
			}
			a.put("n_genes", t.n());
			a.put("degree", t.n());
			a.put("degree_centrality", (double) t.n() / nGenes);
			a.put("source_file", t.file);
			a.put("source_line", t.line);
			a.put("node_size", round1(35 + 45 * Math.sqrt((double) t.n() / maxN)));
			a.put("node_color", s == null ? TERM_NONE : mix(TERM_PALE, TERM_DARK, s));
			a.put("label_size", 14);
			for (MetaColumn c : net.metaColumns) a.put(c.out, metaValue(t.meta.get(c.src), c.type));
			nodes.put(id, e);
		}

		for (Term t : pass) {
			String tid = termId.get(t);
			for (String g : t.genes) {
				String gid = g;
				if (copyGenesPerTerm) {
					gid = g + " @ " + tid;
					while (taken.contains(gid)) gid += " (gene)";
					taken.add(gid);
				}
				int deg = net.geneTerms.get(g).size();
				if (!nodes.containsKey(gid)) {
					double s = maxDeg > minDeg ? (double) (deg - minDeg) / (maxDeg - minDeg) : 0.5;
					Element e = new Element(gid);
					Map<String, Object> a = e.attrs;
					a.put("label", g);
					a.put("type", "gene");
					a.put("gene_symbol", g);
					a.put("n_terms", deg);
					a.put("degree", deg);
					a.put("degree_centrality", (double) deg / nTerms);
					a.put("terms", String.join("; ", net.geneTerms.get(g)));
					a.put("node_size", round1(18 + (copyGenesPerTerm ? 0 : 22 * Math.sqrt(s))));
					a.put("node_color", mix(GENE_PALE, GENE_DARK, s));
					a.put("label_size", 10);
					nodes.put(gid, e);
				}
				Edge ed = new Edge(tid, gid);
				ed.attrs.put("interaction", "contains");
				ed.attrs.put("term", t.term);
				ed.attrs.put("gene", g);
				ed.attrs.put("library", t.lib);
				ed.attrs.put("adj_p_value", fin(t.adjP));
				ed.attrs.put("p_value", fin(t.p));
				ed.attrs.put("combined_score", fin(t.combinedScore));
				ed.attrs.put("odds_ratio", fin(t.oddsRatio));
				net.edges.add(ed);
			}
		}
		net.nodes.addAll(nodes.values());
		return net;
	}

	private static void declareColumns(NetworkModel net) {
		Map<String, Class<?>> n = net.nodeColumns;
		for (String c : new String[] { "label", "type", "gene_symbol", "library" }) n.put(c, String.class);
		for (String c : new String[] { "adj_p_value", "p_value", "neg_log10_metric", "combined_score", "odds_ratio" }) n.put(c, Double.class);
		n.put("overlap_k", Integer.class);
		n.put("term_set_size", Integer.class);
		n.put("gene_ratio", Double.class);
		n.put("n_genes", Integer.class);
		n.put("n_terms", Integer.class);
		n.put("degree", Integer.class);
		n.put("degree_centrality", Double.class);
		n.put("terms", String.class);
		n.put("source_file", String.class);
		n.put("source_line", Integer.class);
		n.put("node_size", Double.class);
		n.put("node_color", String.class);
		n.put("label_size", Integer.class);
		for (MetaColumn c : net.metaColumns) n.put(c.out, c.type);
		Map<String, Class<?>> e = net.edgeColumns;
		for (String c : new String[] { "term", "gene", "library" }) e.put(c, String.class);
		for (String c : new String[] { "adj_p_value", "p_value", "combined_score", "odds_ratio" }) e.put(c, Double.class);
	}

	/** Human-readable legend for the colour scales, with the exact values at both ends. */
	public String legend() {
		String cs = Double.isNaN(csMin) ? "no Combined Score values"
				: "palest (" + TERM_PALE + ") = " + csMin + ", darkest (" + TERM_DARK + ") = " + csMax;
		String gs = geneTerms.isEmpty() ? "no genes"
				: "palest (" + GENE_PALE + ") = " + minDegree + "/" + termCount + " = " + ((double) minDegree / termCount)
						+ ", darkest (" + GENE_DARK + ") = " + maxDegree + "/" + termCount + " = " + ((double) maxDegree / termCount);
		return "Term colour (Combined Score, linear): " + cs + ". Terms without a Combined Score are grey.\n"
				+ "Gene colour (degree centrality, linear): " + gs + ".";
	}
}
