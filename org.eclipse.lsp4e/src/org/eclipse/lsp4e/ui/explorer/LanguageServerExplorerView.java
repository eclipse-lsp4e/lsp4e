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
package org.eclipse.lsp4e.ui.explorer;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import org.eclipse.jface.action.Action;
import org.eclipse.jface.action.IMenuManager;
import org.eclipse.jface.action.IToolBarManager;
import org.eclipse.jface.action.MenuManager;
import org.eclipse.jface.action.Separator;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.TreeViewer;
import org.eclipse.lsp4e.LanguageServerState;
import org.eclipse.lsp4e.LanguageServerWrapper;
import org.eclipse.lsp4e.LanguageServersRegistry.LanguageServerDefinition;
import org.eclipse.lsp4e.ui.Messages;
import org.eclipse.lsp4e.ui.explorer.detail.IDetailTab;
import org.eclipse.lsp4e.ui.explorer.detail.ServerDefinitionDetailComposite;
import org.eclipse.lsp4e.ui.explorer.detail.ServerDetailComposite;
import org.eclipse.lsp4e.ui.explorer.traces.TraceEntry;
import org.eclipse.lsp4e.ui.explorer.traces.TraceManager;
import org.eclipse.lsp4e.ui.explorer.traces.TraceManager.ITraceListener;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.custom.StackLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Label;
import org.eclipse.ui.IActionBars;
import org.eclipse.ui.ISharedImages;
import org.eclipse.ui.IWorkbenchActionConstants;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.actions.ActionFactory;
import org.eclipse.ui.part.ViewPart;

/**
 * Language Server Explorer view: language servers and their instances on the left, details
 * (traces with folding, logs) of the selected <b>instance</b> on the right.
 * <p>
 * One {@link ServerDetailComposite} is created lazily per instance and kept (PageBook pattern),
 * so each instance keeps its own scroll position, folds and find text.
 * </p>
 */
public class LanguageServerExplorerView extends ViewPart {

	public static final String ID = "org.eclipse.lsp4e.ui.languageServersView"; //$NON-NLS-1$

	/** Command id of Edit > Find/Replace (what Ctrl+F is bound to). */
	private static final String FIND_REPLACE_COMMAND_ID = "org.eclipse.ui.edit.findReplace"; //$NON-NLS-1$

	/** Keyed by instance key; read from LSP threads (trace routing), written on the UI thread. */
	private final Map<String, ServerDetailComposite> details = new ConcurrentHashMap<>();

	/** Keyed by server definition; created lazily, like {@link #details}. */
	private final Map<LanguageServerDefinition, ServerDefinitionDetailComposite> definitionDetails = new ConcurrentHashMap<>();

	private ServerTreeComposite serverTree;
	private Composite detailArea;
	private StackLayout detailLayout;
	private Label emptyLabel;
	private ServerDetailComposite currentDetail;

	private Action findAction;
	private Action scrollToEndAction;
	private Action clearAction;
	private Action pushFoldAction;

	/**
	 * Called on LSP threads: only routes to the (thread-safe) enqueue methods.
	 */
	private final ITraceListener traceListener = new ITraceListener() {
		@Override
		public void traceAdded(String instanceKey, TraceEntry entry) {
			ServerDetailComposite detail = details.get(instanceKey);
			if (detail != null) {
				detail.enqueueTrace(entry);
			}
		}

		@Override
		public void processLogAdded(String instanceKey, TraceEntry entry) {
			ServerDetailComposite detail = details.get(instanceKey);
			if (detail != null) {
				detail.enqueueLog(entry);
			}
		}

		@Override
		public void errorAdded(String instanceKey, TraceEntry entry) {
			ServerDetailComposite detail = details.get(instanceKey);
			if (detail != null) {
				detail.enqueueError(entry);
			}
		}

		@Override
		public void tracesCleared(String instanceKey) {
			ServerDetailComposite detail = details.get(instanceKey);
			if (detail != null) {
				detail.enqueueTracesCleared();
			}
		}

		@Override
		public void processLogsCleared(String instanceKey) {
			ServerDetailComposite detail = details.get(instanceKey);
			if (detail != null) {
				detail.enqueueLogsCleared();
			}
		}

		@Override
		public void errorsCleared(String instanceKey) {
			ServerDetailComposite detail = details.get(instanceKey);
			if (detail != null) {
				detail.enqueueErrorsCleared();
			}
		}
	};

	@Override
	public void createPartControl(Composite parent) {
		SashForm sashForm = new SashForm(parent, SWT.HORIZONTAL);

		// Left side: tree of servers and instances
		serverTree = new ServerTreeComposite(sashForm);

		// Right side: detail area (PageBook pattern)
		detailArea = new Composite(sashForm, SWT.NONE);
		detailLayout = new StackLayout();
		detailArea.setLayout(detailLayout);

		emptyLabel = new Label(detailArea, SWT.CENTER);
		emptyLabel.setText(Messages.explorer_emptySelection);
		detailLayout.topControl = emptyLabel;

		sashForm.setWeights(new int[] { 30, 70 });

		createToolbarActions();
		createContextMenu();
		updateActionStates();

		TraceManager.getInstance().addTraceListener(traceListener);
		serverTree.addSelectionChangedListener(event -> showSelection((IStructuredSelection) event.getSelection()));
		getSite().setSelectionProvider(serverTree.getTreeViewer());
		// The tree auto-selects its first instance while it is being created, i.e. before we
		// listen: show that selection now instead of waiting for the user to click it
		showSelection(serverTree.getSelection());
	}

	// ---- master / detail ------------------------------------------------

	private void showSelection(IStructuredSelection selection) {
		Object element = selection.getFirstElement();
		if (element instanceof LanguageServerWrapper wrapper) {
			showDetailFor(wrapper);
		} else if (element instanceof LanguageServerDefinition definition) {
			showDefinitionDetailFor(definition);
		} else {
			showEmptyPage();
		}
	}

	private void showDetailFor(LanguageServerWrapper wrapper) {
		String instanceKey = TraceManager.instanceKey(wrapper);
		ServerDetailComposite detail = details.get(instanceKey);
		if (detail == null) {
			ServerDetailComposite created = new ServerDetailComposite(detailArea, wrapper, instanceKey);
			created.setActiveTabListener(() -> {
				if (currentDetail == created) {
					updateActionStates();
				}
			});
			// Register first so that live entries are queued from now on, then load the history:
			// sequence numbers drop the entries present in both.
			details.put(instanceKey, created);
			created.loadHistory();
			detail = created;
		}
		detail.showTracesIfEnabled();
		currentDetail = detail;
		detailLayout.topControl = detail;
		detailArea.layout();
		updateActionStates();
	}

	private void showDefinitionDetailFor(LanguageServerDefinition definition) {
		ServerDefinitionDetailComposite detail = definitionDetails.computeIfAbsent(definition,
				d -> new ServerDefinitionDetailComposite(detailArea, d));
		detail.refreshTraceLevel();
		currentDetail = null;
		detailLayout.topControl = detail;
		detailArea.layout();
		updateActionStates();
	}

	private void showEmptyPage() {
		currentDetail = null;
		detailLayout.topControl = emptyLabel;
		detailArea.layout();
		updateActionStates();
	}

	/**
	 * To be called when an instance no longer exists (removed from the registry): disposes its
	 * detail and forgets its traces. Not wired automatically.
	 */
	public void removeInstance(LanguageServerWrapper wrapper) {
		String instanceKey = TraceManager.instanceKey(wrapper);
		ServerDetailComposite detail = details.remove(instanceKey);
		if (detail != null) {
			if (detail == currentDetail) {
				showEmptyPage();
			}
			detail.dispose();
		}
		TraceManager.getInstance().removeInstance(instanceKey);
	}

	/** @return the viewer of the language server/instance tree (left side) */
	public TreeViewer getTreeViewer() {
		return serverTree.getTreeViewer();
	}

	// ---- actions --------------------------------------------------------

	private static ImageDescriptor image(String sharedImageId) {
		return PlatformUI.getWorkbench().getSharedImages().getImageDescriptor(sharedImageId);
	}

	private static Action action(String text, String toolTip, String imageId, Runnable body) {
		Action action = new Action(text) {
			@Override
			public void run() {
				body.run();
			}
		};
		action.setToolTipText(toolTip);
		action.setImageDescriptor(image(imageId));
		return action;
	}

	/** Runs {@code body} on the tab the user is looking at (if any). */
	private void withActiveTab(Consumer<IDetailTab> body) {
		IDetailTab tab = currentDetail != null ? currentDetail.getActiveTab() : null;
		if (tab != null) {
			body.accept(tab);
		}
	}

	private void createToolbarActions() {
		IActionBars actionBars = getViewSite().getActionBars();
		IToolBarManager toolBar = actionBars.getToolBarManager();

		findAction = action(Messages.explorer_findReplace, Messages.explorer_findReplaceTooltip,
				ISharedImages.IMG_OBJ_ELEMENT, () -> withActiveTab(IDetailTab::openFind));
		findAction.setActionDefinitionId(FIND_REPLACE_COMMAND_ID);
		// Ctrl+F: global handler id is ActionFactory.FIND's, the action carries the command id
		actionBars.setGlobalActionHandler(ActionFactory.FIND.getId(), findAction);

		scrollToEndAction = action(Messages.explorer_scrollToEnd, Messages.explorer_scrollToEndTooltip,
				ISharedImages.IMG_ELCL_SYNCED, () -> withActiveTab(IDetailTab::scrollToEnd));
		clearAction = action(Messages.explorer_clear, Messages.explorer_clearTooltip, ISharedImages.IMG_ELCL_REMOVE,
				() -> withActiveTab(IDetailTab::clearHistory));
		pushFoldAction = new Action(Messages.explorer_pushFold, Action.AS_CHECK_BOX) {
			@Override
			public void run() {
				withActiveTab(tab -> {
					if (tab.isAllCollapsed()) {
						tab.expandAll();
						setChecked(false);
					} else {
						tab.collapseAll();
						setChecked(true);
					}
				});
			}
		};
		pushFoldAction.setToolTipText(Messages.explorer_pushFoldTooltip);
		pushFoldAction.setImageDescriptor(image(ISharedImages.IMG_ELCL_COLLAPSEALL));

		toolBar.add(findAction);
		toolBar.add(new Separator());
		toolBar.add(scrollToEndAction);
		toolBar.add(clearAction);
		toolBar.add(new Separator());
		toolBar.add(pushFoldAction);
		actionBars.updateActionBars();
	}

	/** Enables the actions according to the active tab (e.g. no folding on the Logs tab). */
	private void updateActionStates() {
		IDetailTab tab = currentDetail != null ? currentDetail.getActiveTab() : null;
		boolean hasTab = tab != null;
		findAction.setEnabled(hasTab);
		scrollToEndAction.setEnabled(hasTab);
		clearAction.setEnabled(hasTab);
		if (tab != null) {
			boolean folding = tab.supportsFolding();
			pushFoldAction.setEnabled(folding);
			if (folding) {
				pushFoldAction.setChecked(tab.isAllCollapsed());
			}
		} else {
			pushFoldAction.setEnabled(false);
		}
	}

	private void createContextMenu() {
		MenuManager menuMgr = new MenuManager("#PopupMenu"); //$NON-NLS-1$
		menuMgr.setRemoveAllWhenShown(true);
		menuMgr.addMenuListener(this::fillContextMenu);
		serverTree.getTreeViewer().getControl()
				.setMenu(menuMgr.createContextMenu(serverTree.getTreeViewer().getControl()));
		getSite().registerContextMenu(menuMgr, serverTree.getTreeViewer());
	}

	private void fillContextMenu(IMenuManager manager) {
		Object element = serverTree.getSelection().getFirstElement();
		if (element instanceof LanguageServerWrapper wrapper) {
			LanguageServerState state = wrapper.getState();
			if (state == LanguageServerState.RUNNING || state == LanguageServerState.STARTING) {
				manager.add(new Action(Messages.explorer_stopServer) {
					@Override
					public void run() {
						wrapper.stop();
					}
				});
			} else if (state == LanguageServerState.STOPPED || state == LanguageServerState.FAILED) {
				manager.add(new Action(Messages.explorer_startServer) {
					@Override
					public void run() {
						wrapper.start();
					}
				});
			}
			manager.add(new Action(Messages.explorer_restartServer) {
				@Override
				public void run() {
					wrapper.restart();
				}
			});
			manager.add(new Separator());
			manager.add(new Action(Messages.explorer_clearTraces) {
				@Override
				public void run() {
					TraceManager.getInstance().clearTraces(TraceManager.instanceKey(wrapper));
				}
			});
			manager.add(new Action(Messages.explorer_clearLogs) {
				@Override
				public void run() {
					TraceManager.getInstance().clearProcessLogs(TraceManager.instanceKey(wrapper));
				}
			});
			manager.add(new Action(Messages.explorer_clearErrors) {
				@Override
				public void run() {
					TraceManager.getInstance().clearErrors(TraceManager.instanceKey(wrapper));
				}
			});
		}
		manager.add(new Separator(IWorkbenchActionConstants.MB_ADDITIONS));
	}

	@Override
	public void setFocus() {
		serverTree.getTreeViewer().getControl().setFocus();
	}

	@Override
	public void dispose() {
		TraceManager.getInstance().removeTraceListener(traceListener);
		details.clear();
		definitionDetails.clear();
		if (serverTree != null) {
			serverTree.dispose();
		}
		super.dispose();
	}
}
