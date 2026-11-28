package io.github.sanwid.enrichr2cytoscape.internal.core;

import java.util.Collections;
import java.util.List;

/** A message about an input file: an error stops the import, a warning or info is shown to the user. */
public final class Issue {
	public enum Level { ERROR, WARN, INFO }

	public final Level level;
	public final String code;
	public final String message;
	public final List<String> items;

	public Issue(Level level, String code, String message, List<String> items) {
		this.level = level;
		this.code = code;
		this.message = message;
		this.items = items == null ? Collections.emptyList() : List.copyOf(items);
	}

	static Issue error(String code, String msg) { return new Issue(Level.ERROR, code, msg, null); }
	static Issue warn(String code, String msg, List<String> items) { return new Issue(Level.WARN, code, msg, items); }
	static Issue warn(String code, String msg) { return warn(code, msg, null); }
	static Issue info(String code, String msg, List<String> items) { return new Issue(Level.INFO, code, msg, items); }
	static Issue info(String code, String msg) { return info(code, msg, null); }

	@Override
	public String toString() {
		return "[" + level.name().toLowerCase() + "] " + message;
	}
}
