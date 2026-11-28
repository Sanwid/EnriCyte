package io.github.sanwid.enrichr2cytoscape.internal.cy;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.cytoscape.service.util.CyServiceRegistrar;
import org.cytoscape.work.AbstractTask;
import org.cytoscape.work.AbstractTaskFactory;
import org.cytoscape.work.ObservableTask;
import org.cytoscape.work.TaskIterator;
import org.cytoscape.work.TaskMonitor;
import org.cytoscape.work.Tunable;
import org.cytoscape.work.json.JSONResult;
import org.cytoscape.work.util.ListSingleSelection;

import io.github.sanwid.enrichr2cytoscape.internal.core.Issue;
import io.github.sanwid.enrichr2cytoscape.internal.core.Loader;
import io.github.sanwid.enrichr2cytoscape.internal.core.Metric;
import io.github.sanwid.enrichr2cytoscape.internal.core.NetworkModel;
import io.github.sanwid.enrichr2cytoscape.internal.core.Selection;

/**
 * Command "enricyte import": the same import as the dialog, for scripts (CyREST, Commands panel, py4cytoscape, RCy3).
 * Example: enricyte import file="/path/KEGG_2021_Human_table.txt" cutoff=0.05
 */
public final class ImportCommandTaskFactory extends AbstractTaskFactory {
	private final CyServiceRegistrar reg;

	public ImportCommandTaskFactory(CyServiceRegistrar reg) { this.reg = reg; }

	@Override
	public TaskIterator createTaskIterator() { return new TaskIterator(new ImportCommandTask(reg)); }

	public static final class ImportCommandTask extends AbstractTask implements ObservableTask {
		private final CyServiceRegistrar reg;

		@Tunable(description = "Enrichr table file (.txt, .tsv or .csv)", params = "input=true;fileCategory=table", gravity = 1,
				longDescription = "An Enrichr 'Export entries to table' file, or a gseapy results CSV/TSV.", exampleStringValue = "/path/to/KEGG_2021_Human_table.txt")
		public File file;

		@Tunable(description = "More files (optional, separated by ;)", gravity = 2,
				longDescription = "Further result tables to merge into the same network, as full paths separated by semicolons.", exampleStringValue = "")
		public String moreFiles = "";

		@Tunable(description = "Cutoff column", gravity = 3,
				longDescription = "adjusted = Adjusted P-value (FDR); p = raw P-value.", exampleStringValue = "adjusted")
		public ListSingleSelection<String> metric = new ListSingleSelection<>("adjusted", "p");

		@Tunable(description = "Cutoff (terms at or below are kept)", gravity = 4,
				longDescription = "A term is kept when its value is <= this cutoff (inclusive). Between 0 and 1.", exampleStringValue = "0.05")
		public double cutoff = 0.05;

		@Tunable(description = "Minimum genes per term", gravity = 5, longDescription = "Terms with fewer overlapping genes are left out.", exampleStringValue = "1")
		public int minGenes = 1;

		@Tunable(description = "Keep only the top N terms (0 = all)", gravity = 6, longDescription = "After the cutoff, keep the N best terms. 0 = no limit.", exampleStringValue = "0")
		public int topN = 0;

		@Tunable(description = "Give each term its own copy of its genes", gravity = 7,
				longDescription = "false = one node per gene symbol, shared by all its terms (default).", exampleStringValue = "false")
		public boolean copyGenesPerTerm = false;

		@Tunable(description = "Network name (optional)", gravity = 8, longDescription = "Defaults to the library names and cutoff.", exampleStringValue = "")
		public String networkName = "";

		private BuildNetworkTask build;
		private final List<String> warnings = new ArrayList<>();

		ImportCommandTask(CyServiceRegistrar reg) { this.reg = reg; }

		@Override
		public void run(TaskMonitor tm) throws Exception {
			if (file == null) throw new IllegalArgumentException("No file given.");

			Loader loader = new Loader();
			List<File> files = new ArrayList<>(List.of(file));
			for (String s : moreFiles == null ? new String[0] : moreFiles.split(";")) if (!s.isBlank()) files.add(new File(s.trim()));
			for (File f : files) loader.add(f.toPath());
			StringBuilder errors = new StringBuilder();
			for (Map.Entry<String, List<Issue>> e : loader.issues.entrySet())
				for (Issue i : e.getValue()) {
					if (i.level == Issue.Level.ERROR) errors.append(e.getKey()).append(": ").append(i.message).append('\n');
					else {
						warnings.add(e.getKey() + ": " + i.message);
						tm.showMessage(i.level == Issue.Level.WARN ? TaskMonitor.Level.WARN : TaskMonitor.Level.INFO, e.getKey() + ": " + i.message);
					}
				}
			if (errors.length() > 0) throw new IllegalArgumentException("File refused.\n" + errors);

			Selection.Options o = new Selection.Options();
			o.metric = "p".equals(metric.getSelectedValue()) ? Metric.P : Metric.ADJ_P;
			o.cutoff = cutoff;
			o.minGenes = minGenes;
			o.topN = topN;
			o.copyGenesPerTerm = copyGenesPerTerm;
			String bad = o.validate();
			if (bad != null) throw new IllegalArgumentException(bad);
			Selection sel = Selection.select(loader.terms, o);
			for (String w : Loader.settingWarnings(o, sel)) { warnings.add(w); tm.showMessage(TaskMonitor.Level.WARN, w); }
			if (sel.pass.isEmpty()) throw new IllegalArgumentException("No term passes " + o.metric.label + " <= " + cutoff + ".");

			NetworkModel model = NetworkModel.build(sel.pass, loader.terms, o.metric, o.copyGenesPerTerm);
			tm.showMessage(TaskMonitor.Level.INFO, model.legend());
			String title = networkName == null || networkName.isBlank() ? ImportDialog.defaultName(loader.libraries(), o, sel) : networkName.trim();
			build = new BuildNetworkTask(reg, model, title, Loader.summary(o, sel, loader.libraries()));
			insertTasksAfterCurrentTask(build);
		}

		@Override
		@SuppressWarnings("unchecked")
		public <R> R getResults(Class<? extends R> type) {
			if (build == null) return null;
			if (type == JSONResult.class) {
				JSONResult inner = build.getResults(JSONResult.class);
				if (inner == null) return null;
				StringBuilder w = new StringBuilder("[");
				for (int i = 0; i < warnings.size(); i++) w.append(i > 0 ? "," : "").append(json(warnings.get(i)));
				String in = inner.getJSON();
				String js = in.substring(0, in.lastIndexOf('}')) + ",\"warnings\":" + w + "]}";
				JSONResult r = () -> js;
				return (R) r;
			}
			return build.getResults(type);
		}

		@Override
		public List<Class<?>> getResultClasses() { return List.of(String.class, JSONResult.class, Long.class); }

		private static String json(String s) {
			StringBuilder b = new StringBuilder("\"");
			for (char c : s.toCharArray()) {
				if (c == '"' || c == '\\') b.append('\\').append(c);
				else if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
				else b.append(c);
			}
			return b.append('"').toString();
		}
	}
}
