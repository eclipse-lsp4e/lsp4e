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

import java.util.ArrayList;
import java.util.List;

import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jface.viewers.ISelectionChangedListener;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.ITreeContentProvider;
import org.eclipse.jface.viewers.LabelProvider;
import org.eclipse.jface.viewers.StructuredSelection;
import org.eclipse.jface.viewers.TreeViewer;
import org.eclipse.lsp4e.LanguageServerState;
import org.eclipse.lsp4e.LanguageServerStateListener;
import org.eclipse.lsp4e.LanguageServerWrapper;
import org.eclipse.lsp4e.LanguageServersRegistry;
import org.eclipse.lsp4e.LanguageServersRegistry.LanguageServerDefinition;
import org.eclipse.lsp4e.LanguageServiceAccessor;
import org.eclipse.lsp4e.ui.LSPImages;
import org.eclipse.lsp4e.ui.Messages;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.ISharedImages;

/**
 * Tree composite showing language server definitions and their instances.
 * <p>
 * Instances are made known to the tree either at creation (servers already running) or when the
 * global state listener announces them. An instance that appears while no instance is
 * selected (e.g. the view was opened with no running server) is <b>selected automatically</b>, so
 * that its details are displayed.
 * </p>
 */
public class ServerTreeComposite {

	private final TreeViewer treeViewer;
	private final AnimatedImageHelper animationHelper;
	private final LanguageServerContentProvider contentProvider;
	private boolean disposed;

	private final LanguageServerStateListener stateListener = (wrapper, oldState, newState) -> wrapperChangedAsync(wrapper);

	public ServerTreeComposite(Composite parent) {
		treeViewer = new TreeViewer(parent, SWT.MULTI | SWT.H_SCROLL | SWT.V_SCROLL | SWT.BORDER);
		contentProvider = new LanguageServerContentProvider();
		treeViewer.setContentProvider(contentProvider);
		animationHelper = new AnimatedImageHelper(treeViewer);
		treeViewer.setLabelProvider(new LanguageServerLabelProvider(animationHelper));

		// Register global state listener to get notified of all server state changes
		// (events are handled later, on the UI thread, so they cannot interleave with this constructor)
		LanguageServerWrapper.addStateListener(stateListener);

		// Capture servers that started before this composite was created, before the first
		// expansion triggered by setInput (so that getChildren already sees them)
		contentProvider.discoverNewWrappers();

		treeViewer.setInput(LanguageServersRegistry.getInstance());
		treeViewer.setAutoExpandLevel(TreeViewer.ALL_LEVELS);
		treeViewer.expandAll();

		selectFirstServer();
	}

	/**
	 * Selects the first server instance (in tree order), or the first definition if no instance
	 * exists yet.
	 */
	private void selectFirstServer() {
		Object[] definitions = contentProvider.getElements(LanguageServersRegistry.getInstance());
		for (Object definition : definitions) {
			Object[] instances = contentProvider.getChildren(definition);
			if (instances.length > 0) {
				treeViewer.setSelection(new StructuredSelection(instances[0]), true);
				return;
			}
		}
		if (definitions.length > 0) {
			treeViewer.setSelection(new StructuredSelection(definitions[0]), true);
		}
	}

	public TreeViewer getTreeViewer() {
		return treeViewer;
	}

	public void addSelectionChangedListener(ISelectionChangedListener listener) {
		treeViewer.addSelectionChangedListener(listener);
	}

	public IStructuredSelection getSelection() {
		return (IStructuredSelection) treeViewer.getSelection();
	}

	/**
	 * @return the project name of the instance, or {@link Messages#explorer_global} when it has
	 *         none (e.g. a single-file or workspace-less instance)
	 */
	public static String instanceLabel(LanguageServerWrapper wrapper) {
		return wrapper.initialProject != null ? wrapper.initialProject.getName() : Messages.explorer_global;
	}

	/** @return a display label for {@code state}, e.g. "Running" for {@link LanguageServerState#RUNNING} */
	public static String stateLabel(LanguageServerState state) {
		String name = state.name();
		return name.charAt(0) + name.substring(1).toLowerCase();
	}

	// ---- discovery and refresh -------------------------------------------

	/**
	 * Makes the wrapper known to the tree, refreshes its definition node and, if it is a new
	 * instance and no instance is selected, selects it. Callable from any thread.
	 */
	private void wrapperChangedAsync(LanguageServerWrapper wrapper) {
		Display.getDefault().asyncExec(() -> {
			if (disposed || treeViewer.getControl().isDisposed()) {
				return;
			}
			boolean isNew = contentProvider.addWrapper(wrapper);
			treeViewer.refresh(wrapper.serverDefinition);
			treeViewer.setExpandedState(wrapper.serverDefinition, true);
			// Never steal the selection from an instance the user is looking at
			if (isNew && !(getSelection().getFirstElement() instanceof LanguageServerWrapper)) {
				treeViewer.setSelection(new StructuredSelection(wrapper), true);
			}
		});
	}

	/**
	 * Disposes resources.
	 */
	public void dispose() {
		disposed = true;
		// Unregister global state listener
		LanguageServerWrapper.removeStateListener(stateListener);
		if (animationHelper != null) {
			animationHelper.dispose();
		}
	}

	/**
	 * Content provider for the language server tree.
	 */
	private static class LanguageServerContentProvider implements ITreeContentProvider {

		// Keep track of all wrappers we've seen, even if stopped (UI thread only)
		private final List<LanguageServerWrapper> knownWrappers = new ArrayList<>();

		/**
		 * Adds the started wrappers not seen yet to {@code knownWrappers}.
		 * Note: the state listener is registered globally via
		 * {@link LanguageServerWrapper#addStateListener(LanguageServerStateListener)}.
		 *
		 * @return the newly discovered wrappers
		 */
		List<LanguageServerWrapper> discoverNewWrappers() {
			List<LanguageServerWrapper> discovered = new ArrayList<>();
			for (LanguageServerWrapper wrapper : LanguageServiceAccessor.getStartedWrappers(null, false)) {
				if (addWrapper(wrapper)) {
					discovered.add(wrapper);
				}
			}
			return discovered;
		}

		/**
		 * Adds a wrapper (UI thread only).
		 *
		 * @return {@code true} if it was not known yet
		 */
		boolean addWrapper(LanguageServerWrapper wrapper) {
			if (knownWrappers.contains(wrapper)) {
				return false;
			}
			knownWrappers.add(wrapper);
			return true;
		}

		@Override
		public Object[] getElements(Object inputElement) {
			if (inputElement instanceof LanguageServersRegistry) {
				// Get all unique server definitions from content type mappings, sorted by label
				return LanguageServersRegistry.getInstance().getContentTypeToLSPExtensions().stream()
						.map(mapping -> mapping.getValue()).distinct()
						.sorted((d1, d2) -> d1.label.compareToIgnoreCase(d2.label))
						.toArray(LanguageServerDefinition[]::new);
			}
			return new Object[0];
		}

		/**
		 * Pure: no discovery here (see {@link #discoverNewWrappers()} and {@link #addWrapper}).
		 */
		@Override
		public Object[] getChildren(Object parentElement) {
			if (parentElement instanceof LanguageServerDefinition definition) {
				return knownWrappers.stream().filter(w -> w.serverDefinition.equals(definition)).toArray();
			}
			return new Object[0];
		}

		@Override
		public Object getParent(Object element) {
			if (element instanceof LanguageServerWrapper wrapper) {
				return wrapper.serverDefinition;
			}
			return null;
		}

		@Override
		public boolean hasChildren(Object element) {
			// Always true for definitions, to show expand/collapse arrows
			return element instanceof LanguageServerDefinition;
		}
	}

	/**
	 * Label provider for the language server tree.
	 */
	private static class LanguageServerLabelProvider extends LabelProvider {

		private final AnimatedImageHelper animationHelper;

		public LanguageServerLabelProvider(AnimatedImageHelper animationHelper) {
			this.animationHelper = animationHelper;
		}

		@Override
		public String getText(Object element) {
			if (element instanceof LanguageServerDefinition definition) {
				return definition.label;
			} else if (element instanceof LanguageServerWrapper wrapper) {
				LanguageServerState state = wrapper.getState();

				StringBuilder text = new StringBuilder();

				// Project name
				text.append(instanceLabel(wrapper));

				// Status
				text.append(" [").append(stateLabel(state)).append("]"); //$NON-NLS-1$ //$NON-NLS-2$

				// PID if available
				ProcessHandle processHandle = wrapper.getProcessHandle();
				if (processHandle != null) {
					text.append(" - PID: ").append(processHandle.pid()); //$NON-NLS-1$
				}

				return text.toString();
			}
			return super.getText(element);
		}

		@Override
		public @Nullable Image getImage(Object element) {
			if (element instanceof LanguageServerDefinition) {
				return LSPImages.getImage(LSPImages.IMG_LANGUAGE_SERVER);
			} else if (element instanceof LanguageServerWrapper wrapper) {
				LanguageServerState state = wrapper.getState();

				// Register/unregister for animation based on state
				if (state == LanguageServerState.STARTING || state == LanguageServerState.STOPPING) {
					animationHelper.addAnimatedElement(element);
				} else {
					animationHelper.removeAnimatedElement(element);
				}

				switch (state) {
				case STARTING:
					Image baseImage = LSPImages.getImage(LSPImages.IMG_SERVER_STARTING);
					return animationHelper.getAnimatedImage(baseImage);
				case RUNNING:
					return LSPImages.getImage(LSPImages.IMG_SERVER_RUNNING);
				case STOPPING:
					Image stoppingImage = LSPImages.getImage(LSPImages.IMG_SERVER_STOPPING);
					return animationHelper.getAnimatedImage(stoppingImage);
				case FAILED:
					return LSPImages.getSharedImage(ISharedImages.IMG_OBJS_ERROR_TSK);
				case STOPPED:
					return LSPImages.getImage(LSPImages.IMG_SERVER_STOPPED);
				}
			}
			return null;
		}
	}
}
