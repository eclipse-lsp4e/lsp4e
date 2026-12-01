/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *  Angelo ZERR (IBM Inc.) - initial implementation
 *******************************************************************************/
package org.eclipse.lsp4e.ui.explorer.detail;

import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.lsp4e.LanguageServerWrapper;
import org.eclipse.lsp4e.LanguageServersRegistry.LanguageServerDefinition;
import org.eclipse.lsp4e.LanguageServiceAccessor;
import org.eclipse.lsp4e.ServerTrace;
import org.eclipse.lsp4e.ui.Messages;
import org.eclipse.lsp4e.ui.explorer.traces.TraceEntry;
import org.eclipse.lsp4e.ui.explorer.traces.TraceManager;
import org.eclipse.lsp4e.ui.explorer.traces.TracesComposite;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CTabFolder;
import org.eclipse.swt.custom.CTabItem;
import org.eclipse.swt.custom.StackLayout;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Link;

/**
 * Detail composite for <b>one language server instance</b>: an "Overview" tab (pid, start
 * command), a "Traces" tab (LSP traces, with folding), a "Logs" tab ({@code window/logMessage})
 * and an "Errors" tab (merged errors from both).
 * <p>
 * The {@code enqueue*} methods are thread-safe and can be called from any thread. Everything
 * else must be called on the UI thread.
 * </p>
 */
public class ServerDetailComposite extends Composite {

	private final LanguageServerWrapper wrapper;
	private final String instanceKey;
	private final CTabFolder tabFolder;
	private final StackLayout tracesStack = new StackLayout();
	private final Composite tracesPage;
	private final TracesComposite traces;
	private final ServerLogsComposite serverLogs;
	private final ServerErrorsComposite errors;
	private Runnable activeTabListener = () -> {
		// no listener
	};

	public ServerDetailComposite(Composite parent, LanguageServerWrapper wrapper, String instanceKey) {
		super(parent, SWT.NONE);
		this.wrapper = wrapper;
		this.instanceKey = instanceKey;
		setLayout(new FillLayout());

		tabFolder = new CTabFolder(this, SWT.BOTTOM | SWT.FLAT);
		addTab(Messages.explorer_tabOverview, new ServerOverviewComposite(tabFolder, wrapper));

		tracesPage = new Composite(tabFolder, SWT.NONE);
		tracesPage.setLayout(tracesStack);
		traces = new TracesComposite(tracesPage, instanceKey);
		if (TraceManager.getInstance().isFoldByDefault(wrapper.serverDefinition.id)) {
			traces.collapseAll();
		}
		Composite enableTracePlaceholder = createEnableTracePlaceholder(tracesPage, wrapper.serverDefinition);
		tracesStack.topControl = isTraceEnabled() ? traces : enableTracePlaceholder;
		bindCount(addTab(Messages.explorer_tabTraces, tracesPage, traces), Messages.explorer_tabTraces, traces);

		serverLogs = new ServerLogsComposite(tabFolder, instanceKey);
		bindCount(addTab(Messages.explorer_tabLogs, serverLogs), Messages.explorer_tabLogs, serverLogs);

		errors = new ServerErrorsComposite(tabFolder, instanceKey);
		if (TraceManager.getInstance().isFoldByDefault(wrapper.serverDefinition.id)) {
			errors.collapseAll();
		}
		bindCount(addTab(Messages.explorer_tabErrors, errors), Messages.explorer_tabErrors, errors);

		tabFolder.setSelection(1);
		tabFolder.addListener(SWT.Selection, e -> {
			showTracesIfEnabled();
			activeTabListener.run();
		});
	}

	private boolean isTraceEnabled() {
		return TraceManager.getInstance().getTraceLevel(wrapper.serverDefinition.id) != ServerTrace.off;
	}

	/** Switches from the placeholder to the real traces view once trace gets enabled (never back). */
	private void showTracesIfEnabled() {
		if (tracesStack.topControl != traces && isTraceEnabled()) {
			tracesStack.topControl = traces;
			tracesPage.layout();
		}
	}

	/**
	 * White page shown instead of the traces view while tracing is off for this server definition
	 * (the default): a centered link turns it on, for every currently running instance.
	 */
	private Composite createEnableTracePlaceholder(Composite parent, LanguageServerDefinition definition) {
		Composite placeholder = new Composite(parent, SWT.NONE);
		placeholder.setBackground(placeholder.getDisplay().getSystemColor(SWT.COLOR_WHITE));
		GridLayoutFactory.fillDefaults().applyTo(placeholder);

		Link link = new Link(placeholder, SWT.NONE);
		link.setBackground(placeholder.getBackground());
		link.setText("<a>" + Messages.explorer_enableTrace + "</a>"); //$NON-NLS-1$ //$NON-NLS-2$
		GridDataFactory.fillDefaults().grab(true, true).align(SWT.CENTER, SWT.CENTER).applyTo(link);
		link.addListener(SWT.Selection, e -> enableTrace(definition));

		return placeholder;
	}

	private void enableTrace(LanguageServerDefinition definition) {
		TraceManager.getInstance().setTraceLevel(definition.id, ServerTrace.verbose);
		if (TraceManager.getInstance().isFoldByDefault(definition.id)) {
			traces.collapseAll();
		}
		for (LanguageServerWrapper w : LanguageServiceAccessor.getStartedWrappers(null, false)) {
			if (w.serverDefinition.equals(definition)) {
				w.setTrace(ServerTrace.verbose);
			}
		}
		tracesStack.topControl = traces;
		tracesPage.layout();
	}

	/**
	 * @param control the tab's control
	 */
	private CTabItem addTab(String title, Composite control) {
		return addTab(title, control, control instanceof IDetailTab detailTab ? detailTab : null);
	}

	/**
	 * @param control   the tab's control
	 * @param detailTab only a non-{@code null} one contributes to the toolbar actions (see
	 *                  {@link #getActiveTab()}); it does not have to be {@code control} itself
	 *                  (e.g. the Traces tab's control also hosts the "enable trace" placeholder)
	 */
	private CTabItem addTab(String title, Composite control, IDetailTab detailTab) {
		CTabItem item = new CTabItem(tabFolder, SWT.NONE);
		item.setText(title);
		item.setControl(control);
		if (detailTab != null) {
			item.setData(detailTab);
		}
		return item;
	}

	/**
	 * Keeps a tab's label in sync with its entry count ({@code "Traces (42)"}), updated live as
	 * entries are added or the tab is cleared (see {@link AbstractEntryTab#setCountListener}).
	 */
	private static void bindCount(CTabItem item, String baseLabel, AbstractEntryTab tab) {
		tab.setCountListener(count -> {
			if (!item.isDisposed()) {
				item.setText(baseLabel + " (" + count + ")"); //$NON-NLS-1$ //$NON-NLS-2$
			}
		});
	}

	/**
	 * Loads the history of both tabs. Call it <b>after</b> registering this composite to
	 * receive live entries (see {@link AbstractEntryTab#loadHistory()}).
	 */
	public void loadHistory() {
		traces.loadHistory();
		serverLogs.loadHistory();
		errors.loadHistory();
	}

	public void enqueueTrace(TraceEntry entry) {
		traces.enqueue(entry);
	}

	public void enqueueLog(TraceEntry entry) {
		serverLogs.enqueue(entry);
	}

	public void enqueueError(TraceEntry entry) {
		errors.enqueue(entry);
	}

	public void enqueueTracesCleared() {
		traces.enqueueClear();
	}

	public void enqueueLogsCleared() {
		serverLogs.enqueueClear();
	}

	public void enqueueErrorsCleared() {
		errors.enqueueClear();
	}

	/**
	 * @return the tab the user is looking at, or {@code null}
	 */
	public IDetailTab getActiveTab() {
		CTabItem selection = tabFolder.getSelection();
		return selection == null ? null : (IDetailTab) selection.getData();
	}

	/**
	 * Sets the callback run when the active tab changes.
	 */
	public void setActiveTabListener(Runnable listener) {
		this.activeTabListener = listener;
	}

	public LanguageServerWrapper getWrapper() {
		return wrapper;
	}

	public String getInstanceKey() {
		return instanceKey;
	}
}
