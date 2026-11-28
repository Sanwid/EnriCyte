package io.github.sanwid.enrichr2cytoscape.internal.cy;

import java.awt.Color;

import org.cytoscape.model.CyNode;
import org.cytoscape.service.util.CyServiceRegistrar;
import org.cytoscape.view.model.VisualLexicon;
import org.cytoscape.view.model.VisualProperty;
import org.cytoscape.view.presentation.RenderingEngineManager;
import org.cytoscape.view.presentation.property.ArrowShapeVisualProperty;
import org.cytoscape.view.presentation.property.BasicVisualLexicon;
import org.cytoscape.view.presentation.property.NodeShapeVisualProperty;
import org.cytoscape.view.vizmap.VisualMappingFunctionFactory;
import org.cytoscape.view.vizmap.VisualMappingManager;
import org.cytoscape.view.vizmap.VisualPropertyDependency;
import org.cytoscape.view.vizmap.VisualStyle;
import org.cytoscape.view.vizmap.VisualStyleFactory;
import org.cytoscape.view.vizmap.mappings.DiscreteMapping;

/**
 * The "EnriCyte bipartite" style: colours and sizes come from the node_color / node_size columns the app computes,
 * shapes from the node type (term = rounded rectangle, gene = circle). Same as the web tool's style XML.
 */
final class StyleBuilder {
	static final String TITLE = "EnriCyte bipartite";

	private StyleBuilder() {}

	static VisualStyle getOrCreate(CyServiceRegistrar reg) {
		VisualMappingManager vmm = reg.getService(VisualMappingManager.class);
		VisualStyle style = null;
		for (VisualStyle s : vmm.getAllVisualStyles()) if (TITLE.equals(s.getTitle())) { style = s; break; }
		boolean isNew = style == null;
		if (isNew) style = reg.getService(VisualStyleFactory.class).createVisualStyle(TITLE);
		configure(style, reg);
		if (isNew) vmm.addVisualStyle(style);
		return style;
	}

	@SuppressWarnings({ "unchecked", "rawtypes" })
	private static void configure(VisualStyle style, CyServiceRegistrar reg) {
		VisualMappingFunctionFactory pass = reg.getService(VisualMappingFunctionFactory.class, "(mapping.type=passthrough)");
		VisualMappingFunctionFactory disc = reg.getService(VisualMappingFunctionFactory.class, "(mapping.type=discrete)");

		style.setDefaultValue(BasicVisualLexicon.NETWORK_BACKGROUND_PAINT, Color.WHITE);
		style.setDefaultValue(BasicVisualLexicon.NODE_FILL_COLOR, new Color(0xCC, 0xCC, 0xCC));
		style.setDefaultValue(BasicVisualLexicon.NODE_SIZE, 25.0);
		style.setDefaultValue(BasicVisualLexicon.NODE_SHAPE, NodeShapeVisualProperty.ELLIPSE);
		style.setDefaultValue(BasicVisualLexicon.NODE_LABEL_COLOR, new Color(0x1D, 0x23, 0x30));
		style.setDefaultValue(BasicVisualLexicon.NODE_BORDER_WIDTH, 0.0);
		style.setDefaultValue(BasicVisualLexicon.NODE_TRANSPARENCY, 255);
		style.setDefaultValue(BasicVisualLexicon.NODE_LABEL_FONT_SIZE, 10);
		style.setDefaultValue(BasicVisualLexicon.EDGE_STROKE_UNSELECTED_PAINT, new Color(0xB4, 0xBC, 0xC8));
		style.setDefaultValue(BasicVisualLexicon.EDGE_UNSELECTED_PAINT, new Color(0xB4, 0xBC, 0xC8));
		style.setDefaultValue(BasicVisualLexicon.EDGE_WIDTH, 1.5);
		style.setDefaultValue(BasicVisualLexicon.EDGE_TRANSPARENCY, 200);
		style.setDefaultValue(BasicVisualLexicon.EDGE_TARGET_ARROW_SHAPE, ArrowShapeVisualProperty.NONE);

		style.addVisualMappingFunction(pass.createVisualMappingFunction("node_color", String.class, BasicVisualLexicon.NODE_FILL_COLOR));
		style.addVisualMappingFunction(pass.createVisualMappingFunction("node_size", Double.class, BasicVisualLexicon.NODE_SIZE));
		style.addVisualMappingFunction(pass.createVisualMappingFunction("label", String.class, BasicVisualLexicon.NODE_LABEL));
		style.addVisualMappingFunction(pass.createVisualMappingFunction("label_size", Integer.class, BasicVisualLexicon.NODE_LABEL_FONT_SIZE));
		DiscreteMapping shape = (DiscreteMapping) disc.createVisualMappingFunction("type", String.class, BasicVisualLexicon.NODE_SHAPE);
		shape.putMapValue("term", NodeShapeVisualProperty.ROUND_RECTANGLE);
		shape.putMapValue("gene", NodeShapeVisualProperty.ELLIPSE);
		style.addVisualMappingFunction(shape);

		for (VisualPropertyDependency<?> d : style.getAllVisualPropertyDependencies())
			if ("nodeSizeLocked".equals(d.getIdString())) d.setDependency(true);

		// Label below the node. This property lives in the renderer's lexicon, not the basic one.
		try {
			VisualLexicon lex = reg.getService(RenderingEngineManager.class).getDefaultVisualLexicon();
			VisualProperty vp = lex.lookup(CyNode.class, "NODE_LABEL_POSITION");
			if (vp != null) style.setDefaultValue(vp, vp.parseSerializableString("S,N,c,0.00,3.00"));
		} catch (RuntimeException ignored) {
			// cosmetic only
		}
	}
}
