package io.github.sanwid.enrichr2cytoscape.internal.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Applies the cutoff and filters. A term passes when its metric is &lt;= cutoff (inclusive). */
public final class Selection {

	public static final class Options {
		public Metric metric = Metric.ADJ_P;
		public double cutoff = 0.05;
		public int minGenes = 1;
		/** 0 = no limit. */
		public int topN = 0;
		/** Libraries to include; null = all. */
		public Set<String> libs = null;
		public boolean copyGenesPerTerm = false;

		/** Null when the settings are usable, else the reason they are not. */
		public String validate() {
			if (!(cutoff > 0 && cutoff <= 1)) return "Cutoff must be a number above 0 and at most 1, e.g. 0.05 or 1e-3 (use a dot as the decimal mark).";
			if (minGenes < 1) return "Minimum genes must be a whole number of 1 or more.";
			if (topN < 0) return "Top-N must be a whole number (0 = no limit).";
			return null;
		}
	}

	public final List<Term> pass;
	/** Term key to the reason it was left out. */
	public final Map<String, String> reasons;
	/** Set when the top-N limit cuts through tied values. */
	public final String tie;

	private Selection(List<Term> pass, Map<String, String> reasons, String tie) {
		this.pass = pass;
		this.reasons = reasons;
		this.tie = tie;
	}

	static Comparator<Term> order(Metric m) {
		return (a, b) -> {
			double x = a.metric(m), y = b.metric(m);
			if (x != y) return Double.compare(x, y);
			double ca = Double.isFinite(a.combinedScore) ? a.combinedScore : Double.NEGATIVE_INFINITY;
			double cb = Double.isFinite(b.combinedScore) ? b.combinedScore : Double.NEGATIVE_INFINITY;
			if (ca != cb) return Double.compare(cb, ca);
			int c = a.lib.compareTo(b.lib);
			return c != 0 ? c : a.term.compareTo(b.term);
		};
	}

	public static Selection select(List<Term> terms, Options o) {
		Map<String, String> reasons = new LinkedHashMap<>();
		List<Term> cand = new ArrayList<>();
		for (Term t : terms) {
			double v = t.metric(o.metric);
			if (o.libs != null && !o.libs.contains(t.lib)) reasons.put(t.key(), "library not selected");
			else if (!Double.isFinite(v)) reasons.put(t.key(), "cutoff value missing/invalid");
			else if (!(v <= o.cutoff)) reasons.put(t.key(), "above cutoff");
			else if (t.n() < o.minGenes) reasons.put(t.key(), "fewer than " + o.minGenes + " genes");
			else cand.add(t);
		}
		cand.sort(order(o.metric));
		List<Term> pass = cand;
		String tie = null;
		if (o.topN > 0 && cand.size() > o.topN) {
			pass = new ArrayList<>(cand.subList(0, o.topN));
			double last = pass.get(pass.size() - 1).metric(o.metric), next = cand.get(o.topN).metric(o.metric);
			if (last == next)
				tie = "The top-" + o.topN + " limit splits terms with identical " + (o.metric == Metric.P ? "P" : "adjusted P")
						+ " (" + last + "). Which of the tied terms are kept depends on Combined Score, then name.";
			for (Term t : cand.subList(o.topN, cand.size())) reasons.put(t.key(), "outside top " + o.topN);
		}
		return new Selection(pass, reasons, tie);
	}
}
