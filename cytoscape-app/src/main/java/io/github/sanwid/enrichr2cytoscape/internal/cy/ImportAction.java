package io.github.sanwid.enrichr2cytoscape.internal.cy;

import java.awt.event.ActionEvent;

import javax.swing.SwingUtilities;

import org.cytoscape.application.swing.AbstractCyAction;
import org.cytoscape.application.swing.CySwingApplication;
import org.cytoscape.service.util.CyServiceRegistrar;

/** Menu item that opens the import dialog. */
public final class ImportAction extends AbstractCyAction {
	private static final long serialVersionUID = 1L;
	private final CyServiceRegistrar reg;

	public ImportAction(CyServiceRegistrar reg, String title, String menu, float gravity) {
		super(title);
		this.reg = reg;
		setPreferredMenu(menu);
		setMenuGravity(gravity);
	}

	@Override
	public void actionPerformed(ActionEvent e) {
		SwingUtilities.invokeLater(() -> new ImportDialog(reg.getService(CySwingApplication.class).getJFrame(), reg).setVisible(true));
	}
}
