package io.github.sanwid.enrichr2cytoscape.internal.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Loads one or more files, merges them, and collects every message per file. */
public final class Loader {

	public final List<Term> terms = new ArrayList<>();
	/** File name to its messages. A file whose list holds an ERROR contributed no terms. */
	public final Map<String, List<Issue>> issues = new LinkedHashMap<>();
	private final Set<String> hashes = new HashSet<>();

	public boolean hasErrors() {
		return issues.values().stream().flatMap(List::stream).anyMatch(i -> i.level == Issue.Level.ERROR);
	}

	/** Adds a file. Returns false if the file was refused (unreadable, not a table, duplicate). */
	public boolean add(Path path) {
		String name = path.getFileName().toString();
		byte[] bytes;
		try {
			bytes = Files.readAllBytes(path);
		} catch (IOException e) {
			put(name, Issue.error("io", "Could not read the file: " + e.getMessage()));
			return false;
		}
		return add(bytes, name);
	}

	public boolean add(byte[] bytes, String name) {
		if (!hashes.add(sha256(bytes))) {
			put(name, Issue.info("samefile", "This file is identical to one already loaded and was skipped."));
			return false;
		}
		EnrichrParser.Result r = EnrichrParser.parse(bytes, name);
		List<Issue> list = new ArrayList<>(r.issues);
		boolean ok = r.ok;
		if (ok) {
			EnrichrParser.Merge m = EnrichrParser.merge(terms, r.rows);
			terms.addAll(m.added);
			list.addAll(m.issues);
		}
		issues.computeIfAbsent(name, k -> new ArrayList<>()).addAll(list);
		return ok;
	}

	private void put(String name, Issue i) { issues.computeIfAbsent(name, k -> new ArrayList<>()).add(i); }

	public Set<String> libraries() {
		Set<String> s = new LinkedHashSet<>();
		for (Term t : terms) s.add(t.lib);
		return s;
	}

	/** True when at least one loaded term has an adjusted P-value. */
	public boolean hasAdjustedP() {
		return terms.stream().anyMatch(t -> Double.isFinite(t.adjP));
	}

	/** Warnings that depend on the chosen settings rather than on the files. */
	public static List<String> settingWarnings(Selection.Options o, Selection sel) {
		List<String> w = new ArrayList<>();
		if (o.metric == Metric.ADJ_P && o.cutoff > 0.25)
			w.add("An FDR cutoff of " + o.cutoff + " is unusually permissive" + (o.cutoff >= 1 ? " (it keeps every term)" : "") + ". Common choices are 0.05 or 0.1.");
		if (o.metric == Metric.P) w.add("The raw P-value is not corrected for multiple testing. Prefer the adjusted P-value (FDR) where you have it.");
		Set<String> libs = new LinkedHashSet<>();
		for (Term t : sel.pass) libs.add(t.lib);
		if (libs.size() > 1 && o.metric == Metric.ADJ_P)
			w.add("Terms come from several libraries. Enrichr adjusts P-values within each library, so the FDR is controlled per library, not across the merged set.");
		Set<String> species = new LinkedHashSet<>();
		for (String l : libs) { String s = EnrichrParser.speciesOf(l); if (s != null) species.add(s); }
		if (species.size() > 1)
			w.add("The selected libraries look like they come from different species (" + String.join(", ", species) + "). Enrichr writes gene symbols in upper case, so the same symbol from both species becomes ONE gene node.");
		if (sel.tie != null) w.add(sel.tie);
		if (sel.pass.isEmpty()) w.add("No term passes these settings. Raise the cutoff or lower the minimum genes.");
		return w;
	}

	/** One-line record of the settings, stored on the network so the result can be reproduced. */
	public static String summary(Selection.Options o, Selection sel, Set<String> libs) {
		return "Enrichr to Cytoscape: kept terms with " + o.metric.label + " <= " + o.cutoff + " (inclusive)"
				+ ", min genes " + o.minGenes + ", top-N " + (o.topN > 0 ? o.topN : "none")
				+ ", libraries " + String.join(", ", libs)
				+ ", gene nodes " + (o.copyGenesPerTerm ? "one copy per term" : "shared") + ". Terms kept: " + sel.pass.size() + ".";
	}

	static String sha256(byte[] b) {
		try {
			byte[] d = MessageDigest.getInstance("SHA-256").digest(b);
			StringBuilder sb = new StringBuilder();
			for (byte x : d) sb.append(String.format("%02x", x));
			return sb.toString();
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}
}
