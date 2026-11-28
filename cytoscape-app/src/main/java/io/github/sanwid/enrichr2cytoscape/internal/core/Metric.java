package io.github.sanwid.enrichr2cytoscape.internal.core;

/** Which column the cutoff is applied to. */
public enum Metric {
	ADJ_P("Adjusted P-value (FDR)"),
	P("P-value");

	public final String label;

	Metric(String label) { this.label = label; }

	@Override
	public String toString() { return label; }
}
