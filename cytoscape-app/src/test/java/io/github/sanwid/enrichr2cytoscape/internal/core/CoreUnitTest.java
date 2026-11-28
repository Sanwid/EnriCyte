package io.github.sanwid.enrichr2cytoscape.internal.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

/** Targeted checks that the shared web-tool cases cannot observe on their own. */
class CoreUnitTest {
	private static final String HDR = "Term\tOverlap\tP-value\tAdjusted P-value\tOld P-value\tOld Adjusted P-value\tOdds Ratio\tCombined Score\tGenes\tRank\n";

	private static EnrichrParser.Result parse(String body) {
		return EnrichrParser.parse((HDR + body).getBytes(StandardCharsets.UTF_8), "KEGG_2021_Human_table.txt");
	}

	private static Issue issue(EnrichrParser.Result r, String code) {
		return r.issues.stream().filter(i -> i.code.equals(code)).findFirst().orElse(null);
	}

	@Test
	void adjustedPAboveOneIsFlaggedAndNeverPasses() {
		EnrichrParser.Result r = parse("A\t1/10\t0.01\t1.5\t0\t0\t2\t9\tTP53\t1\nB\t1/10\t0.01\t0.02\t0\t0\t2\t9\tMDM2\t2\n");
		assertTrue(r.ok);
		Issue i = issue(r, "adjbad");
		assertTrue(i != null && i.items.size() == 1 && i.items.get(0).contains("\"1.5\""));
		Selection.Options o = new Selection.Options();
		o.cutoff = 1;
		assertEquals(List.of("B"), Selection.select(r.rows, o).pass.stream().map(t -> t.term).collect(Collectors.toList()));
	}

	@Test
	void columnTypes() {
		EnrichrParser.Result r = parse("A\t1/10\t0.01\t0.02\t0\t0\t2.5\t9\tTP53\t1\nB\t2/10\t0.01\t0.02\t0\t0\tNA\t9.5\tMDM2;BAX\t2\n");
		Map<String, Class<?>> types = NetworkModel.metaColumns(r.rows).stream().collect(Collectors.toMap(c -> c.src, c -> c.type));
		assertEquals(Double.class, types.get("Old P-value"), "all-zero P-value column must stay Double");
		assertEquals(Integer.class, types.get("Rank"));
		assertEquals(Double.class, types.get("Odds Ratio"), "NA does not make a numeric column text");
		assertEquals(String.class, types.get("Genes"));
		NetworkModel net = NetworkModel.build(r.rows, r.rows, Metric.ADJ_P, false);
		NetworkModel.Element b = net.nodes.stream().filter(n -> n.name.equals("B")).findFirst().get();
		assertNull(b.attrs.get("Odds Ratio"), "NA is written as empty");
		assertNull(b.attrs.get("odds_ratio"));
		assertEquals(2, b.attrs.get("overlap_k"));
		assertEquals(0.2, (Double) b.attrs.get("gene_ratio"), 1e-12);
	}

	@Test
	void reservedNamesArePrefixed() {
		String hdr = "Term\tP-value\tAdjusted P-value\tGenes\tdegree\tname\n";
		EnrichrParser.Result r = EnrichrParser.parse((hdr + "A\t0.01\t0.02\tTP53\t7\tx\n").getBytes(StandardCharsets.UTF_8), "x.txt");
		List<String> out = NetworkModel.metaColumns(r.rows).stream().map(c -> c.out).collect(Collectors.toList());
		assertTrue(out.contains("Enrichr degree") && out.contains("Enrichr name") && !out.contains("degree"), out.toString());
	}

	@Test
	void unreadableFilesAreRefused() {
		assertFalse(EnrichrParser.parse(new byte[] { 0x50, 0x4B, 0x03, 0x04, 1, 2, 3 }, "a.xlsx").ok);
		assertFalse(EnrichrParser.parse(new byte[] { (byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, 0 }, "a.xls").ok);
		assertFalse(EnrichrParser.parse(new byte[] { 0x1F, (byte) 0x8B, 8, 0 }, "a.gz").ok);
		assertFalse(EnrichrParser.parse("%PDF-1.4".getBytes(StandardCharsets.US_ASCII), "a.pdf").ok);
		assertFalse(EnrichrParser.parse(new byte[0], "a.txt").ok);
		Loader l = new Loader();
		byte[] ok = (HDR + "A\t1/10\t0.01\t0.02\t0\t0\t2\t9\tTP53\t1\n").getBytes(StandardCharsets.UTF_8);
		assertTrue(l.add(ok, "a.txt"));
		assertFalse(l.add(ok, "copy_of_a.txt"), "an identical file is skipped");
		assertEquals(1, l.terms.size());
	}

	@Test
	void excelDamagedGeneNamesAreFlagged() {
		EnrichrParser.Result r = parse("A\t5/10\t0.01\t0.02\t0\t0\t2\t9\t1-Sep;MARCH1;Mar-2;TP53;1.00E+05\t1\n");
		Issue i = issue(r, "excel");
		assertTrue(i != null && i.items.containsAll(List.of("1-Sep", "Mar-2", "1.00E+05")) && !i.items.contains("MARCH1") && !i.items.contains("TP53"));
	}

	@Test
	void sixThousandTermsAreFast() {
		Random rnd = new Random(7);
		StringBuilder sb = new StringBuilder(HDR);
		for (int i = 0; i < 6000; i++) {
			int k = 3 + rnd.nextInt(118);
			StringBuilder g = new StringBuilder();
			for (int j = 0; j < k; j++) g.append(j > 0 ? ";" : "").append("BIG").append(rnd.nextInt(20000));
			double p = Math.pow(10, -rnd.nextDouble() * 8);
			sb.append("GO term ").append(i).append('\t').append(k).append("/500\t").append(p).append('\t').append(Math.min(1, p * 6000 / (i + 1)))
					.append("\t0\t0\t2\t").append(-Math.log(p) * 3).append('\t').append(g).append('\t').append(i).append('\n');
		}
		long t0 = System.nanoTime();
		EnrichrParser.Result r = parse(sb.substring(HDR.length()));
		Selection.Options o = new Selection.Options();
		o.cutoff = 0.01;
		Selection sel = Selection.select(r.rows, o);
		NetworkModel net = NetworkModel.build(sel.pass, r.rows, o.metric, false);
		long ms = (System.nanoTime() - t0) / 1_000_000;
		assertEquals(6000, r.rows.size());
		assertEquals(sel.pass.stream().mapToInt(Term::n).sum(), net.edges.size());
		assertTrue(ms < 5000, "took " + ms + " ms");
	}
}
