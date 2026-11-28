package io.github.sanwid.enrichr2cytoscape.internal;

import static org.cytoscape.work.ServiceProperties.COMMAND;
import static org.cytoscape.work.ServiceProperties.COMMAND_DESCRIPTION;
import static org.cytoscape.work.ServiceProperties.COMMAND_LONG_DESCRIPTION;
import static org.cytoscape.work.ServiceProperties.COMMAND_NAMESPACE;
import static org.cytoscape.work.ServiceProperties.COMMAND_SUPPORTS_JSON;

import java.util.Properties;

import org.cytoscape.application.swing.CyAction;
import org.cytoscape.service.util.AbstractCyActivator;
import org.cytoscape.service.util.CyServiceRegistrar;
import org.cytoscape.work.TaskFactory;
import org.osgi.framework.BundleContext;

import io.github.sanwid.enrichr2cytoscape.internal.cy.ImportAction;
import io.github.sanwid.enrichr2cytoscape.internal.cy.ImportCommandTaskFactory;

public class CyActivator extends AbstractCyActivator {

	@Override
	public void start(BundleContext bc) {
		CyServiceRegistrar reg = getService(bc, CyServiceRegistrar.class);

		registerService(bc, new ImportAction(reg, "Import Enrichr results…", "Apps.EnriCyte", 1.0f), CyAction.class, new Properties());
		registerService(bc, new ImportAction(reg, "Enrichr results with EnriCyte (term–gene network)…", "File.Import.Network", 10.0f), CyAction.class, new Properties());

		Properties cmd = new Properties();
		cmd.setProperty(COMMAND_NAMESPACE, "enricyte");
		cmd.setProperty(COMMAND, "import");
		cmd.setProperty(COMMAND_DESCRIPTION, "EnriCyte: build a term–gene network from an Enrichr results table");
		cmd.setProperty(COMMAND_LONG_DESCRIPTION,
				"Reads an Enrichr 'Export entries to table' file (or gseapy CSV/TSV), keeps terms whose adjusted P-value (or P-value) "
						+ "is at or below the cutoff, and creates a network of term nodes linked to their genes, with the 'EnriCyte bipartite' style.");
		cmd.setProperty(COMMAND_SUPPORTS_JSON, "true");
		cmd.setProperty("commandExampleJSON", "{\"network\": 101, \"terms\": 42, \"genes\": 310, \"edges\": 520, \"warnings\": []}");
		registerService(bc, new ImportCommandTaskFactory(reg), TaskFactory.class, cmd);
	}
}
