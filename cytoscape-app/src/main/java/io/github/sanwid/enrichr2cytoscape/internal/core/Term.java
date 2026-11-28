package io.github.sanwid.enrichr2cytoscape.internal.core;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One enriched term (row) of an Enrichr table. Missing numbers are NaN. */
public final class Term {
	public final String term;
	public final String lib;
	public final String overlap;
	public final double p;
	public final double adjP;
	public final double oddsRatio;
	public final double combinedScore;
	public final List<String> genes;
	/** Every input column, original header to trimmed raw text, in file order. */
	public final Map<String, String> meta;
	public final int line;
	public final String file;

	Term(String term, String lib, String overlap, double p, double adjP, double oddsRatio, double combinedScore,
			List<String> genes, LinkedHashMap<String, String> meta, int line, String file) {
		this.term = term;
		this.lib = lib;
		this.overlap = overlap;
		this.p = p;
		this.adjP = adjP;
		this.oddsRatio = oddsRatio;
		this.combinedScore = combinedScore;
		this.genes = List.copyOf(genes);
		this.meta = java.util.Collections.unmodifiableMap(meta);
		this.line = line;
		this.file = file;
	}

	public int n() { return genes.size(); }

	public String key() { return lib + "::" + term; }

	double metric(Metric m) { return m == Metric.P ? p : adjP; }
}
