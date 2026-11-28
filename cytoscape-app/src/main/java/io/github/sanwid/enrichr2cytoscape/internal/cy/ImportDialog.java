package io.github.sanwid.enrichr2cytoscape.internal.cy;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import javax.swing.UIManager;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

import org.cytoscape.service.util.CyServiceRegistrar;
import org.cytoscape.util.swing.FileChooserFilter;
import org.cytoscape.util.swing.FileUtil;
import org.cytoscape.work.TaskIterator;
import org.cytoscape.work.swing.DialogTaskManager;

import io.github.sanwid.enrichr2cytoscape.internal.core.EnrichrParser;
import io.github.sanwid.enrichr2cytoscape.internal.core.Issue;
import io.github.sanwid.enrichr2cytoscape.internal.core.Loader;
import io.github.sanwid.enrichr2cytoscape.internal.core.Metric;
import io.github.sanwid.enrichr2cytoscape.internal.core.NetworkModel;
import io.github.sanwid.enrichr2cytoscape.internal.core.Selection;

/** Apps → Enrichr to Cytoscape → Import Enrichr results… */
final class ImportDialog extends JDialog {
	private static final double[] PRESETS = { 0.001, 0.01, 0.05, 0.1, 0.25 };
	private static final Color ERR = new Color(0xB0, 0x20, 0x20);

	private final CyServiceRegistrar reg;
	private Loader loader = new Loader();

	private final DefaultListModel<String> fileModel = new DefaultListModel<>();
	private final JPanel libPanel = new JPanel();
	private final Map<String, JCheckBox> libBoxes = new LinkedHashMap<>();
	private final JComboBox<Metric> metric = new JComboBox<>(Metric.values());
	private final JTextField cutoff = new JTextField("0.05", 8);
	private final JLabel cutoffErr = new JLabel(" ");
	private final JPanel presetPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
	private final JSpinner minGenes = new JSpinner(new SpinnerNumberModel(1, 1, 100000, 1));
	private final JSpinner topN = new JSpinner(new SpinnerNumberModel(0, 0, 1000000, 1));
	private final JCheckBox copyGenes = new JCheckBox("Give each term its own copy of its genes (no shared gene nodes)");
	private final JTextField name = new JTextField(30);
	private boolean nameEdited = false, settingName = false;
	private final JTextArea messages = new JTextArea(9, 60);
	private final JLabel status = new JLabel(" ");
	private final JButton create = new JButton("Create network");

	ImportDialog(Window owner, CyServiceRegistrar reg) {
		super(owner, "Import Enrichr results", ModalityType.MODELESS);
		this.reg = reg;
		setDefaultCloseOperation(DISPOSE_ON_CLOSE);
		build();
		refresh();
		pack();
		setMinimumSize(new Dimension(640, getHeight()));
		setLocationRelativeTo(owner);
	}

	/* ---------------- layout ---------------- */

	private void build() {
		JPanel p = new JPanel(new GridBagLayout());
		p.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
		GridBagConstraints c = new GridBagConstraints();
		c.insets = new Insets(3, 3, 3, 3);
		c.anchor = GridBagConstraints.NORTHWEST;
		c.fill = GridBagConstraints.HORIZONTAL;
		int y = 0;

		JList<String> files = new JList<>(fileModel);
		files.setVisibleRowCount(3);
		JButton add = new JButton("Add files…");
		add.addActionListener(e -> addFiles());
		JButton clear = new JButton("Clear");
		clear.addActionListener(e -> { loader = new Loader(); fileModel.clear(); rebuildLibs(); refresh(); });
		JPanel fileButtons = new JPanel();
		fileButtons.setLayout(new BoxLayout(fileButtons, BoxLayout.Y_AXIS));
		fileButtons.add(add);
		fileButtons.add(Box.createVerticalStrut(4));
		fileButtons.add(clear);
		JPanel filesRow = new JPanel(new BorderLayout(6, 0));
		filesRow.add(new JScrollPane(files), BorderLayout.CENTER);
		filesRow.add(fileButtons, BorderLayout.EAST);
		y = row(p, c, y, "Enrichr tables:", filesRow);
		y = row(p, c, y, "", hint("Enrichr: Table view → 'Export entries to table'. gseapy CSV/TSV also works. Don't re-save in Excel."));

		libPanel.setLayout(new BoxLayout(libPanel, BoxLayout.Y_AXIS));
		JScrollPane libScroll = new JScrollPane(libPanel);
		libScroll.setPreferredSize(new Dimension(400, 70));
		y = row(p, c, y, "Libraries:", libScroll);

		metric.addActionListener(e -> refresh());
		y = row(p, c, y, "Cutoff column:", metric);
		JPanel cut = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
		cut.add(cutoff);
		cut.add(Box.createHorizontalStrut(8));
		cut.add(new JLabel("terms at or below are kept"));
		y = row(p, c, y, "Cutoff:", cut);
		cutoffErr.setForeground(ERR);
		y = row(p, c, y, "", cutoffErr);
		y = row(p, c, y, "Terms passing:", presetPanel);
		y = row(p, c, y, "Minimum genes per term:", left(minGenes));
		y = row(p, c, y, "Keep top N terms (0 = all):", left(topN));
		y = row(p, c, y, "", copyGenes);
		y = row(p, c, y, "Network name:", name);

		messages.setEditable(false);
		messages.setLineWrap(true);
		messages.setWrapStyleWord(true);
		messages.setFont(UIManager.getFont("Label.font").deriveFont(Font.PLAIN, 11f));
		c.gridx = 0; c.gridy = y++; c.gridwidth = 2; c.weightx = 1; c.weighty = 1; c.fill = GridBagConstraints.BOTH;
		JScrollPane ms = new JScrollPane(messages);
		ms.setBorder(BorderFactory.createTitledBorder("Checks and warnings"));
		p.add(ms, c);
		c.gridwidth = 1; c.weighty = 0; c.fill = GridBagConstraints.HORIZONTAL;

		DocumentListener dl = new DocumentListener() {
			public void insertUpdate(DocumentEvent e) { refresh(); }
			public void removeUpdate(DocumentEvent e) { refresh(); }
			public void changedUpdate(DocumentEvent e) { refresh(); }
		};
		cutoff.getDocument().addDocumentListener(dl);
		minGenes.addChangeListener(e -> refresh());
		topN.addChangeListener(e -> refresh());
		copyGenes.addActionListener(e -> refresh());
		name.getDocument().addDocumentListener(new DocumentListener() {
			public void insertUpdate(DocumentEvent e) { if (!settingName) nameEdited = true; }
			public void removeUpdate(DocumentEvent e) { if (!settingName) nameEdited = !name.getText().isEmpty(); }
			public void changedUpdate(DocumentEvent e) {}
		});

		JButton cancel = new JButton("Cancel");
		cancel.addActionListener(e -> dispose());
		create.addActionListener(e -> createNetwork());
		JPanel buttons = new JPanel(new BorderLayout());
		buttons.setBorder(BorderFactory.createEmptyBorder(0, 12, 12, 12));
		buttons.add(status, BorderLayout.CENTER);
		JPanel bb = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
		bb.add(cancel);
		bb.add(create);
		buttons.add(bb, BorderLayout.EAST);

		getContentPane().setLayout(new BorderLayout());
		getContentPane().add(p, BorderLayout.CENTER);
		getContentPane().add(buttons, BorderLayout.SOUTH);
		getRootPane().setDefaultButton(create);
	}

	private static int row(JPanel p, GridBagConstraints c, int y, String label, JComponent comp) {
		c.gridx = 0; c.gridy = y; c.weightx = 0;
		p.add(new JLabel(label), c);
		c.gridx = 1; c.weightx = 1;
		p.add(comp, c);
		return y + 1;
	}

	private static JComponent left(JComponent comp) {
		JPanel w = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
		w.add(comp);
		return w;
	}

	private static JLabel hint(String s) {
		JLabel l = new JLabel(s);
		l.setFont(l.getFont().deriveFont(Font.ITALIC, 11f));
		return l;
	}

	/* ---------------- actions ---------------- */

	private void addFiles() {
		FileUtil fu = reg.getService(FileUtil.class);
		File[] chosen = fu.getFiles(this, "Choose Enrichr result tables", FileUtil.LOAD,
				List.of(new FileChooserFilter("Enrichr / gseapy tables (.txt, .tsv, .csv)", new String[] { "txt", "tsv", "csv" })));
		if (chosen == null) return;
		for (File f : chosen) {
			loader.add(f.toPath());
			fileModel.addElement(f.getName());
		}
		rebuildLibs();
		if (!loader.hasAdjustedP() && !loader.terms.isEmpty()) metric.setSelectedItem(Metric.P);
		refresh();
	}

	private void rebuildLibs() {
		Map<String, Boolean> prev = new LinkedHashMap<>();
		libBoxes.forEach((k, v) -> prev.put(k, v.isSelected()));
		libBoxes.clear();
		libPanel.removeAll();
		Map<String, Integer> counts = new LinkedHashMap<>();
		loader.terms.forEach(t -> counts.merge(t.lib, 1, Integer::sum));
		for (Map.Entry<String, Integer> e : counts.entrySet()) {
			JCheckBox b = new JCheckBox(e.getKey() + "  (" + e.getValue() + " terms)", prev.getOrDefault(e.getKey(), true));
			b.addActionListener(ev -> refresh());
			libBoxes.put(e.getKey(), b);
			libPanel.add(b);
		}
		libPanel.revalidate();
		libPanel.repaint();
	}

	/** Current settings, or null with the reason shown when a field is invalid. */
	private Selection.Options options() {
		Selection.Options o = new Selection.Options();
		o.metric = (Metric) metric.getSelectedItem();
		double v = EnrichrParser.strictNum(cutoff.getText());
		if (!(v > 0 && v <= 1)) {
			cutoff.setForeground(ERR);
			cutoffErr.setText("Enter a number above 0 and at most 1, e.g. 0.05 or 1e-3 (use a dot as the decimal mark).");
			return null;
		}
		cutoff.setForeground(UIManager.getColor("TextField.foreground"));
		cutoffErr.setText(" ");
		o.cutoff = v;
		o.minGenes = (Integer) minGenes.getValue();
		o.topN = (Integer) topN.getValue();
		o.copyGenesPerTerm = copyGenes.isSelected();
		Set<String> libs = new LinkedHashSet<>();
		libBoxes.forEach((k, b) -> { if (b.isSelected()) libs.add(k); });
		o.libs = libs;
		return o;
	}

	private void refresh() {
		StringBuilder msg = new StringBuilder();
		for (Map.Entry<String, List<Issue>> e : loader.issues.entrySet())
			for (Issue i : e.getValue()) {
				msg.append(i.level == Issue.Level.ERROR ? "REFUSED  " : i.level == Issue.Level.WARN ? "Warning  " : "Note     ")
						.append(e.getKey()).append(": ").append(i.message).append('\n');
				int shown = 0;
				for (String it : i.items) { if (shown++ == 8) { msg.append("      … ").append(i.items.size() - 8).append(" more\n"); break; } msg.append("      ").append(it).append('\n'); }
			}

		Selection.Options o = options();
		presetPanel.removeAll();
		if (o == null || loader.terms.isEmpty()) {
			create.setEnabled(false);
			status.setForeground(o == null ? ERR : UIManager.getColor("Label.foreground"));
			status.setText(o == null ? "Fix the cutoff to continue." : "Add an Enrichr results table to begin.");
			presetPanel.add(new JLabel("—"));
		} else {
			for (double pv : PRESETS) {
				Selection.Options q = copy(o);
				q.cutoff = pv;
				int n = Selection.select(loader.terms, q).pass.size();
				JButton b = new JButton("≤ " + pv + ": " + n);
				b.setMargin(new Insets(1, 4, 1, 4));
				b.setFont(b.getFont().deriveFont(11f));
				b.setToolTipText("Use cutoff " + pv);
				b.addActionListener(e -> cutoff.setText(String.valueOf(pv)));
				presetPanel.add(b);
			}
			Selection sel = Selection.select(loader.terms, o);
			for (String w : Loader.settingWarnings(o, sel)) msg.append("Warning  ").append(w).append('\n');
			if (sel.pass.isEmpty()) {
				create.setEnabled(false);
				status.setForeground(ERR);
				status.setText("No term passes these settings.");
			} else {
				Set<String> genes = new LinkedHashSet<>();
				int edges = 0;
				for (var t : sel.pass) { genes.addAll(t.genes); edges += t.n(); }
				create.setEnabled(true);
				status.setForeground(UIManager.getColor("Label.foreground"));
				status.setText(sel.pass.size() + " terms, " + (o.copyGenesPerTerm ? edges : genes.size()) + " gene nodes, " + edges + " edges.");
			}
			if (!nameEdited) {
				settingName = true;
				name.setText(defaultName(o.libs, o, sel));
				settingName = false;
			}
		}
		presetPanel.revalidate();
		presetPanel.repaint();
		messages.setText(msg.length() == 0 ? "No problems found." : msg.toString());
		messages.setCaretPosition(0);
	}

	private static Selection.Options copy(Selection.Options o) {
		Selection.Options q = new Selection.Options();
		q.metric = o.metric; q.cutoff = o.cutoff; q.minGenes = o.minGenes; q.topN = o.topN; q.libs = o.libs; q.copyGenesPerTerm = o.copyGenesPerTerm;
		return q;
	}

	static String defaultName(Set<String> libs, Selection.Options o, Selection sel) {
		List<String> l = new ArrayList<>(libs);
		String base = l.isEmpty() ? "Enrichr" : l.size() <= 2 ? String.join(" + ", l) : l.get(0) + " + " + (l.size() - 1) + " more";
		return base + " " + (o.metric == Metric.P ? "P" : "FDR") + "<=" + o.cutoff + " (" + sel.pass.size() + " terms)";
	}

	private void createNetwork() {
		Selection.Options o = options();
		if (o == null) return;
		Selection sel = Selection.select(loader.terms, o);
		if (sel.pass.isEmpty()) return;
		NetworkModel model = NetworkModel.build(sel.pass, loader.terms, o.metric, o.copyGenesPerTerm);
		String title = name.getText().isBlank() ? defaultName(o.libs, o, sel) : name.getText().trim();
		reg.getService(DialogTaskManager.class).execute(new TaskIterator(
				new BuildNetworkTask(reg, model, title, Loader.summary(o, sel, o.libs) + " " + model.legend().replace('\n', ' '))));
		dispose();
	}
}
