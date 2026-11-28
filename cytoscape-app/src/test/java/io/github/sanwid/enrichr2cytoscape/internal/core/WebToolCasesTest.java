package io.github.sanwid.enrichr2cytoscape.internal.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.InputStream;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Runs every end-to-end case of the web tool (tests/run_tests.py) against the Java port.
 * Expected selections come from the web tool's independent Python oracle, via tests/make_fixtures.py.
 */
class WebToolCasesTest {

	private static final java.util.regex.Pattern NUM = EnrichrParser.NUM_RE, NA = EnrichrParser.NA_RE;

	@TestFactory
	Stream<DynamicTest> webToolCases() throws Exception {
		URL url = getClass().getResource("/cases/cases.json");
		assertNotNull(url, "run tests/make_fixtures.py first");
		Path base = Paths.get(url.toURI()).getParent();
		Path real = Paths.get(System.getProperty("e2c.realData", "../tests/real_data"));
		JsonNode cases;
		try (InputStream in = url.openStream()) { cases = new ObjectMapper().readTree(in); }
		List<DynamicTest> tests = new ArrayList<>();
		for (JsonNode c : cases) tests.add(DynamicTest.dynamicTest(c.get("name").asText(), () -> run(c, base, real)));
		return tests.stream();
	}

	private static void run(JsonNode c, Path base, Path real) throws Exception {
		Loader loader = new Loader();
		for (JsonNode f : c.get("files")) {
			String s = f.asText();
			Path p = s.startsWith("real:") ? real.resolve(s.substring(5)) : base.resolve(s);
			assertTrue(Files.exists(p), "missing fixture " + p);
			loader.add(p);
		}
		JsonNode st = c.get("settings");
		Selection.Options o = new Selection.Options();
		if (st.has("metric")) o.metric = "p".equals(st.get("metric").asText()) ? Metric.P : Metric.ADJ_P;
		String cutText = st.has("cut") ? st.get("cut").asText() : "0.05";
		double cut = EnrichrParser.strictNum(cutText);
		o.cutoff = cut;
		if (st.has("minGenes")) o.minGenes = Integer.parseInt(st.get("minGenes").asText());
		if (st.has("topN")) o.topN = Integer.parseInt(st.get("topN").asText());
		o.copyGenesPerTerm = st.has("geneMode") && "copy".equals(st.get("geneMode").asText());

		String invalid = o.validate();
		// The web tool keeps the previous cutoff on bad text; the app refuses to run instead. Either way "0,05" is never read as 0.05 or 5.
		if (cutText.equals("0,05")) {
			assertTrue(Double.isNaN(cut), "'0,05' must not parse as a number");
			assertNotNull(invalid);
			return;
		}

		Selection sel = invalid == null ? Selection.select(loader.terms, o) : null;
		StringBuilder text = new StringBuilder();
		loader.issues.values().forEach(l -> l.forEach(i -> text.append(i.message).append('\n')));
		if (invalid != null) text.append(invalid).append('\n');
		if (sel != null) Loader.settingWarnings(o, sel).forEach(w -> text.append(w).append('\n'));
		for (JsonNode m : c.get("must")) {
			String needle = m.asText();
			if (needle.equals("previous cutoff")) continue;
			assertTrue(text.toString().contains(needle), "expected a message containing '" + needle + "'. Messages:\n" + text);
		}

		if (c.get("expect").asText().equals("no-export")) {
			assertTrue(invalid != null || loader.hasErrors() || sel.pass.isEmpty(), "this input must not produce a network");
			return;
		}
		assertTrue(invalid == null, invalid);
		assertTrue(!loader.terms.isEmpty(), "no terms loaded: " + text);

		// 1. selection identical to the oracle, in the same order
		List<String> got = new ArrayList<>(), exp = new ArrayList<>();
		sel.pass.forEach(t -> got.add(t.lib + " :: " + t.term));
		JsonNode expected = c.get("expected");
		expected.forEach(t -> exp.add(t.get("lib").asText() + " :: " + t.get("term").asText()));
		assertEquals(exp, got, "selected terms differ from the oracle");

		NetworkModel net = NetworkModel.build(sel.pass, loader.terms, o.metric, o.copyGenesPerTerm);
		checkNetwork(net, expected, o.copyGenesPerTerm);
	}

	private static void checkNetwork(NetworkModel net, JsonNode expected, boolean copy) {
		// 2. edges: one per (term, library, gene) pair, endpoints exist, names unique
		Set<String> expPairs = new HashSet<>();
		Map<String, Integer> cnt = new HashMap<>();
		for (JsonNode t : expected)
			for (JsonNode g : t.get("genes")) {
				expPairs.add(t.get("term").asText() + "\u0000" + t.get("lib").asText() + "\u0000" + g.asText());
				cnt.merge(g.asText(), 1, Integer::sum);
			}
		Set<String> gotPairs = new HashSet<>();
		for (NetworkModel.Edge e : net.edges) gotPairs.add(e.attrs.get("term") + "\u0000" + e.attrs.get("library") + "\u0000" + e.attrs.get("gene"));
		assertEquals(expPairs.size(), net.edges.size(), "edge count");
		assertEquals(expPairs, gotPairs, "edge pairs");
		Map<String, NetworkModel.Element> byName = new HashMap<>();
		for (NetworkModel.Element n : net.nodes) assertTrue(byName.put(n.name, n) == null, "duplicate node name " + n.name);
		for (NetworkModel.Edge e : net.edges) assertTrue(byName.containsKey(e.source) && byName.containsKey(e.target), "dangling edge");

		// 3. every attribute has the declared column type
		for (NetworkModel.Element n : net.nodes)
			n.attrs.forEach((k, v) -> {
				Class<?> type = net.nodeColumns.get(k);
				assertNotNull(type, "undeclared node column " + k);
				assertTrue(v == null || type.isInstance(v), k + " = " + v + " is not " + type.getSimpleName());
			});

		// 4. term nodes carry every input column with the input value; NA becomes empty
		List<NetworkModel.Element> termNodes = new ArrayList<>(), geneNodes = new ArrayList<>();
		for (NetworkModel.Element n : net.nodes) ("term".equals(n.attrs.get("type")) ? termNodes : geneNodes).add(n);
		assertEquals(expected.size(), termNodes.size(), "term node count");
		Map<String, JsonNode> by = new HashMap<>();
		expected.forEach(t -> by.put(t.get("term").asText() + "\u0000" + t.get("lib").asText(), t));
		Map<String, String> outName = new HashMap<>();
		net.metaColumns.forEach(mc -> outName.put(mc.src, mc.out));
		int nGenes = cnt.size(), nTerms = expected.size();
		for (NetworkModel.Element d : termNodes) {
			JsonNode t = by.get(d.attrs.get("label") + "\u0000" + d.attrs.get("library"));
			assertNotNull(t, "unexpected term node " + d.name);
			for (Iterator<Map.Entry<String, JsonNode>> it = t.get("meta").fields(); it.hasNext();) {
				Map.Entry<String, JsonNode> m = it.next();
				String raw = m.getValue().asText();
				Object v = d.attrs.get(outName.get(m.getKey()));
				if (raw.isEmpty() || NA.matcher(raw).matches()) {
					assertTrue(!(v instanceof Number), t.get("term").asText() + "/" + m.getKey() + ": NA became a number");
					continue;
				}
				assertNotNull(v, t.get("term").asText() + ": column " + m.getKey() + " missing on node");
				if (v instanceof Number) {
					assertTrue(NUM.matcher(raw).matches() && Double.parseDouble(raw) == ((Number) v).doubleValue(), m.getKey() + ": " + v + " != " + raw);
				} else assertEquals(raw.replaceAll("[\\t\\r\\n]+", " "), v, m.getKey());
			}
			int n = t.get("genes").size();
			assertEquals(n, d.attrs.get("degree"), "term degree");
			assertEquals((double) n / nGenes, (Double) d.attrs.get("degree_centrality"), 1e-12, "term degree centrality");
		}

		// 5. gene nodes: shared = one per symbol; copy = one per edge. Degree centrality = terms containing it / exported terms.
		if (copy) assertEquals(expPairs.size(), geneNodes.size(), "copy mode: gene nodes != edges");
		else {
			Set<String> labels = new HashSet<>();
			geneNodes.forEach(g -> labels.add((String) g.attrs.get("label")));
			assertEquals(cnt.keySet(), labels, "gene node set");
			assertEquals(cnt.size(), geneNodes.size());
		}
		TreeMap<Double, Set<String>> colourByDc = new TreeMap<>();
		for (NetworkModel.Element g : geneNodes) {
			String sym = (String) g.attrs.get("label");
			assertEquals(cnt.get(sym), g.attrs.get("degree"), "gene degree " + sym);
			assertEquals((double) cnt.get(sym) / nTerms, (Double) g.attrs.get("degree_centrality"), 1e-12, "gene centrality " + sym);
			colourByDc.computeIfAbsent((Double) g.attrs.get("degree_centrality"), k -> new LinkedHashSet<>()).add((String) g.attrs.get("node_color"));
		}
		colourByDc.values().forEach(s -> assertEquals(1, s.size(), "genes with equal degree centrality have different colours"));
		assertMonotoneDarker(colourByDc, "gene colour must darken with degree centrality");

		// 6. term colour = Combined Score, linear: equal score -> equal colour, higher score -> darker, no score -> grey
		TreeMap<Double, Set<String>> colourByCs = new TreeMap<>();
		for (NetworkModel.Element d : termNodes) {
			Double cs = (Double) d.attrs.get("combined_score");
			if (cs == null) assertEquals(NetworkModel.TERM_NONE, d.attrs.get("node_color"));
			else colourByCs.computeIfAbsent(cs, k -> new LinkedHashSet<>()).add((String) d.attrs.get("node_color"));
		}
		assertMonotoneDarker(colourByCs, "term colour must darken with Combined Score");
		if (colourByCs.size() > 1) {
			assertEquals(NetworkModel.TERM_PALE, colourByCs.firstEntry().getValue().iterator().next());
			assertEquals(NetworkModel.TERM_DARK, colourByCs.lastEntry().getValue().iterator().next());
		}
	}

	private static int lum(String hex) {
		return Integer.parseInt(hex.substring(1, 3), 16) + Integer.parseInt(hex.substring(3, 5), 16) + Integer.parseInt(hex.substring(5, 7), 16);
	}

	private static void assertMonotoneDarker(TreeMap<Double, Set<String>> m, String msg) {
		int prev = Integer.MAX_VALUE;
		for (Set<String> s : m.values()) {
			for (String col : s) {
				int l = lum(col);
				if (l > prev) fail(msg);
				prev = Math.min(prev, l);
			}
		}
	}
}
