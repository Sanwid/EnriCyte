package io.github.sanwid.enrichr2cytoscape.internal.cy;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.cytoscape.application.CyApplicationManager;
import org.cytoscape.model.CyEdge;
import org.cytoscape.model.CyNetwork;
import org.cytoscape.model.CyNetworkFactory;
import org.cytoscape.model.CyNetworkManager;
import org.cytoscape.model.CyNode;
import org.cytoscape.model.CyRow;
import org.cytoscape.model.CyTable;
import org.cytoscape.service.util.CyServiceRegistrar;
import org.cytoscape.session.CyNetworkNaming;
import org.cytoscape.view.layout.CyLayoutAlgorithm;
import org.cytoscape.view.layout.CyLayoutAlgorithmManager;
import org.cytoscape.view.model.CyNetworkView;
import org.cytoscape.view.model.CyNetworkViewFactory;
import org.cytoscape.view.model.CyNetworkViewManager;
import org.cytoscape.view.vizmap.VisualMappingManager;
import org.cytoscape.view.vizmap.VisualStyle;
import org.cytoscape.work.AbstractTask;
import org.cytoscape.work.ObservableTask;
import org.cytoscape.work.TaskIterator;
import org.cytoscape.work.TaskMonitor;
import org.cytoscape.work.json.JSONResult;

import io.github.sanwid.enrichr2cytoscape.internal.core.NetworkModel;

/** Turns a {@link NetworkModel} into a Cytoscape network with a view, the Enrichr style and a force-directed layout. */
public final class BuildNetworkTask extends AbstractTask implements ObservableTask {

	private final CyServiceRegistrar reg;
	private final NetworkModel model;
	private final String title;
	private final String summary;
	private CyNetwork network;

	public BuildNetworkTask(CyServiceRegistrar reg, NetworkModel model, String title, String summary) {
		this.reg = reg;
		this.model = model;
		this.title = title;
		this.summary = summary;
	}

	@Override
	public void run(TaskMonitor tm) {
		tm.setTitle("Enrichr to Cytoscape");
		tm.setStatusMessage("Creating network…");
		network = reg.getService(CyNetworkFactory.class).createNetwork();
		String name = reg.getService(CyNetworkNaming.class).getSuggestedNetworkTitle(title);
		network.getRow(network).set(CyNetwork.NAME, name);
		CyTable netTable = network.getDefaultNetworkTable();
		if (netTable.getColumn("enrichr_settings") == null) netTable.createColumn("enrichr_settings", String.class, false);
		network.getRow(network).set("enrichr_settings", summary);

		CyTable nt = network.getDefaultNodeTable(), et = network.getDefaultEdgeTable();
		for (Map.Entry<String, Class<?>> c : model.nodeColumns.entrySet()) ensureColumn(nt, c.getKey(), c.getValue());
		for (Map.Entry<String, Class<?>> c : model.edgeColumns.entrySet()) ensureColumn(et, c.getKey(), c.getValue());

		Map<String, CyNode> byName = new HashMap<>();
		for (NetworkModel.Element e : model.nodes) {
			if (cancelled) return;
			CyNode node = network.addNode();
			byName.put(e.name, node);
			CyRow row = network.getRow(node);
			row.set(CyNetwork.NAME, e.name);
			setAll(row, e.attrs, model.nodeColumns);
		}
		for (NetworkModel.Edge e : model.edges) {
			if (cancelled) return;
			CyEdge edge = network.addEdge(byName.get(e.source), byName.get(e.target), false);
			CyRow row = network.getRow(edge);
			row.set(CyNetwork.NAME, e.source + " (contains) " + e.target);
			row.set(CyEdge.INTERACTION, "contains");
			setAll(row, e.attrs, model.edgeColumns);
		}
		reg.getService(CyNetworkManager.class).addNetwork(network);

		tm.setStatusMessage("Creating view and style…");
		CyNetworkView view = reg.getService(CyNetworkViewFactory.class).createNetworkView(network);
		reg.getService(CyNetworkViewManager.class).addNetworkView(view);
		VisualStyle style = StyleBuilder.getOrCreate(reg);
		VisualMappingManager vmm = reg.getService(VisualMappingManager.class);
		vmm.setVisualStyle(style, view);
		style.apply(view);
		CyApplicationManager am = reg.getService(CyApplicationManager.class);
		am.setCurrentNetwork(network);
		am.setCurrentNetworkView(view);

		CyLayoutAlgorithmManager lm = reg.getService(CyLayoutAlgorithmManager.class);
		CyLayoutAlgorithm layout = lm.getLayout("force-directed");
		if (layout == null) layout = lm.getDefaultLayout();
		TaskIterator after = layout.createTaskIterator(view, layout.getDefaultLayoutContext(), CyLayoutAlgorithm.ALL_NODE_VIEWS, null);
		after.append(new AbstractTask() {
			@Override
			public void run(TaskMonitor m) {
				view.fitContent();
				view.updateView();
			}
		});
		insertTasksAfterCurrentTask(after);
	}

	private static void ensureColumn(CyTable t, String name, Class<?> type) {
		if (t.getColumn(name) == null) t.createColumn(name, type, false);
	}

	/** Writes values; a value whose type does not match an existing column of the same name is written as text or skipped. */
	private static void setAll(CyRow row, Map<String, Object> attrs, Map<String, Class<?>> types) {
		CyTable t = row.getTable();
		for (Map.Entry<String, Object> a : attrs.entrySet()) {
			Object v = a.getValue();
			if (v == null || "interaction".equals(a.getKey())) continue;
			Class<?> have = t.getColumn(a.getKey()).getType();
			if (have.isInstance(v)) row.set(a.getKey(), v);
			else if (have == String.class) row.set(a.getKey(), String.valueOf(v));
			else if (have == Double.class && v instanceof Number) row.set(a.getKey(), ((Number) v).doubleValue());
		}
	}

	@Override
	@SuppressWarnings("unchecked")
	public <R> R getResults(Class<? extends R> type) {
		if (network == null) return null;
		long terms = model.nodes.stream().filter(n -> "term".equals(n.attrs.get("type"))).count();
		long genes = model.nodes.size() - terms;
		if (type == Long.class) return (R) network.getSUID();
		if (type == CyNetwork.class) return (R) network;
		if (type == JSONResult.class) {
			String json = "{\"network\":" + network.getSUID() + ",\"terms\":" + terms + ",\"genes\":" + genes + ",\"edges\":" + model.edges.size() + "}";
			JSONResult r = () -> json;
			return (R) r;
		}
		if (type == String.class)
			return (R) ("Created network " + network.getRow(network).get(CyNetwork.NAME, String.class) + " (SUID " + network.getSUID() + "): "
					+ terms + " terms, " + genes + " genes, " + model.edges.size() + " edges.");
		return null;
	}

	@Override
	public List<Class<?>> getResultClasses() {
		return List.of(String.class, JSONResult.class, Long.class, CyNetwork.class);
	}
}
