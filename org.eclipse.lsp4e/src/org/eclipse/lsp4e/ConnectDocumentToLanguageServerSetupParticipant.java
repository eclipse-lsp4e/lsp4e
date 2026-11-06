/*******************************************************************************
 * Copyright (c) 2017 Red Hat Inc. and others.
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *  Mickael Istria (Red Hat Inc.) - initial implementation
 *******************************************************************************/
package org.eclipse.lsp4e;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.core.filebuffers.IDocumentSetupParticipant;
import org.eclipse.core.filebuffers.IDocumentSetupParticipantExtension;
import org.eclipse.core.filebuffers.ITextFileBuffer;
import org.eclipse.core.filebuffers.ITextFileBufferManager;
import org.eclipse.core.filebuffers.LocationKind;
import org.eclipse.core.filesystem.EFS;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.Adapters;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jface.dialogs.IPageChangeProvider;
import org.eclipse.jface.dialogs.IPageChangedListener;
import org.eclipse.jface.text.IDocument;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IEditorReference;
import org.eclipse.ui.IPartListener2;
import org.eclipse.ui.IURIEditorInput;
import org.eclipse.ui.IWindowListener;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchPartReference;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.texteditor.IDocumentProvider;
import org.eclipse.ui.texteditor.ITextEditor;

/**
 * Starts and connects all language servers dealing with a document's content type once the document is shown in an
 * editor, so that servers which only contribute diagnostics also receive {@code didOpen}. Documents loaded without an
 * editor (by builders, search, compare or other plug-ins) are only connected to servers declaring
 * {@code connectFileBuffers="true"}.
 */
public class ConnectDocumentToLanguageServerSetupParticipant implements IDocumentSetupParticipant, IDocumentSetupParticipantExtension {

	/**
	 * Used to delay the actual document setup.
	 */
	private static ScheduledExecutorService DELAYED_EXECUTOR = createExecutor();

	private static final Set<CompletableFuture<?>> PENDING_CONNECTIONS = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

	private static final AtomicBoolean EDITOR_TRACKER_INSTALLED = new AtomicBoolean();

	private static ScheduledExecutorService createExecutor() {
		return Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("LS-Document-Delayed-Setup").factory()); //$NON-NLS-1$
	}

	@Override
	public void setup(IDocument document) {
		ITextFileBuffer buffer = ITextFileBufferManager.DEFAULT.getTextFileBuffer(document);
		if (buffer == null || buffer.getLocation() == null) {
			return;
		}
		setup(document, buffer.getLocation(), LocationKind.IFILE);
	}

	@Override
	public void setup(final IDocument document, IPath location, LocationKind locationKind) {
		installEditorTracker();
		// Delay to ensure the document is initialized and can be resolved by LSPEclipseUtils.toUri
		schedule(() -> {
			// e.g. the source page of a form editor that is created after the editor was opened
			if (EditorTracker.INSTANCE.isShown(LSPEclipseUtils.toUri(document))) {
				PENDING_CONNECTIONS.add(
						LanguageServers.forDocument(document).collectAll(ls -> CompletableFuture.completedFuture(null)));
				return;
			}
			final List<CompletableFuture<?>> connections = new ArrayList<>();
			for (LanguageServerWrapper wrapper : LanguageServiceAccessor.getLSWrappers(document,
					definition -> definition.connectFileBuffers)) {
				final CompletableFuture<?> connection = wrapper.connectDocument(document);
				if (connection != null) {
					connections.add(connection);
				}
			}
			if (!connections.isEmpty()) {
				PENDING_CONNECTIONS.add(CompletableFuture.allOf(connections.toArray(CompletableFuture[]::new)));
			}
		});
	}

	// same delay as for file buffers, so that editors opened and closed right away do not start servers
	private static void connectToAllServers(IDocument document) {
		schedule(() -> PENDING_CONNECTIONS.add(
				LanguageServers.forDocument(document).collectAll(ls -> CompletableFuture.completedFuture(null))));
	}

	private static void schedule(Runnable task) {
		try {
			DELAYED_EXECUTOR.schedule(task, 1, TimeUnit.SECONDS);
		} catch (RejectedExecutionException e) {
			// executor is being replaced by waitForAll()
		}
	}

	private static void installEditorTracker() {
		if (EDITOR_TRACKER_INSTALLED.get() || !PlatformUI.isWorkbenchRunning()) {
			return;
		}
		final IWorkbench workbench = PlatformUI.getWorkbench();
		workbench.getDisplay().asyncExec(() -> {
			if (workbench.isClosing() || !EDITOR_TRACKER_INSTALLED.compareAndSet(false, true)) {
				return;
			}
			workbench.addWindowListener(EditorTracker.INSTANCE);
			for (IWorkbenchWindow window : workbench.getWorkbenchWindows()) {
				EditorTracker.INSTANCE.windowOpened(window);
			}
		});
	}

	/**
	 * Connects the documents of text editors to their language servers when the editors are opened or get a new
	 * input.
	 */
	private static final class EditorTracker implements IWindowListener, IPartListener2 {

		static final EditorTracker INSTANCE = new EditorTracker();

		@Override
		public void windowOpened(IWorkbenchWindow window) {
			window.getPartService().addPartListener(this);
			for (IWorkbenchPage page : window.getPages()) {
				for (IEditorReference reference : page.getEditorReferences()) {
					connect(reference);
				}
			}
		}

		@Override
		public void windowClosed(IWorkbenchWindow window) {
			window.getPartService().removePartListener(this);
		}

		@Override
		public void windowActivated(IWorkbenchWindow window) {
		}

		@Override
		public void windowDeactivated(IWorkbenchWindow window) {
		}

		@Override
		public void partOpened(IWorkbenchPartReference partRef) {
			connect(partRef);
		}

		// lazily restored editors are only instantiated once they become visible
		@Override
		public void partVisible(IWorkbenchPartReference partRef) {
			connect(partRef);
		}

		@Override
		public void partInputChanged(IWorkbenchPartReference partRef) {
			connect(partRef);
		}

		@Override
		public void partClosed(IWorkbenchPartReference partRef) {
			shownInputs.remove(partRef);
			if (partRef instanceof IEditorReference reference
					&& reference.getEditor(false) instanceof IPageChangeProvider provider
					&& pageProviders.remove(provider)) {
				provider.removePageChangedListener(pageListener);
			}
		}

		// pages of multi-page editors can show other files than the editor input, e.g. plugin.xml in the PDE manifest editor
		private final Set<IPageChangeProvider> pageProviders = Collections.newSetFromMap(new WeakHashMap<>());
		private final IPageChangedListener pageListener = event -> connectPage(event.getSelectedPage());

		private void connectPage(@Nullable Object page) {
			final ITextEditor editor = page instanceof ITextEditor textEditor ? textEditor
					: page == null ? null : Adapters.adapt(page, ITextEditor.class);
			if (editor == null) {
				return;
			}
			final IEditorInput input = editor.getEditorInput();
			final IDocumentProvider provider = editor.getDocumentProvider();
			final IDocument document = input == null || provider == null ? null : provider.getDocument(input);
			if (document != null && connectedDocuments.add(document)) {
				connectToAllServers(document);
			}
		}

		// inputs of the open editors, read off the UI thread when a file buffer is created
		private final Map<IWorkbenchPartReference, URI> shownInputs = new ConcurrentHashMap<>();

		boolean isShown(@Nullable URI uri) {
			return uri != null && shownInputs.containsValue(uri);
		}

		// a closed and reopened file gets a new document instance, so identity is enough to skip repeated events
		private final Set<IDocument> connectedDocuments = Collections.newSetFromMap(new WeakHashMap<>());

		private void connect(IWorkbenchPartReference partRef) {
			if (!(partRef instanceof IEditorReference)) {
				return;
			}
			final IEditorPart part = ((IEditorReference) partRef).getEditor(false);
			if (part == null) {
				return;
			}
			final IEditorInput input = part.getEditorInput();
			final URI inputUri = input == null ? null : LSPEclipseUtils.toUri(input);
			if (inputUri != null) {
				shownInputs.put(partRef, inputUri);
			} else {
				shownInputs.remove(partRef);
			}
			final IDocument document = getDocument(part);
			if (document != null && connectedDocuments.add(document)) {
				connectToAllServers(document);
			}
			if (part instanceof IPageChangeProvider provider) {
				if (pageProviders.add(provider)) {
					provider.addPageChangedListener(pageListener);
				}
				connectPage(provider.getSelectedPage());
			}
		}

		private static @Nullable IDocument getDocument(IEditorPart part) {
			final ITextEditor editor = part instanceof ITextEditor textEditor ? textEditor
					: part.getAdapter(ITextEditor.class);
			if (editor != null) {
				final IEditorInput input = editor.getEditorInput();
				final IDocumentProvider provider = editor.getDocumentProvider();
				if (input != null && provider != null) {
					return provider.getDocument(input);
				}
			}
			// multi-page editors such as the PDE or m2e form editors show the file buffer without adapting to ITextEditor
			final IEditorInput input = part.getEditorInput();
			ITextFileBuffer buffer = null;
			final IFile file = Adapters.adapt(input, IFile.class);
			if (file != null) {
				buffer = ITextFileBufferManager.DEFAULT.getTextFileBuffer(file.getFullPath(), LocationKind.IFILE);
			} else if (input instanceof IURIEditorInput uriInput && uriInput.getURI() != null) {
				try {
					buffer = ITextFileBufferManager.DEFAULT
							.getFileStoreTextFileBuffer(EFS.getStore(uriInput.getURI()));
				} catch (CoreException e) {
					return null;
				}
			}
			return buffer == null ? null : buffer.getDocument();
		}
	}

	/**
	 * Testing hook to ensure teardown doesn't remove documents while the LSP has in-flight async
	 * jobs trying to attach to them
	 */
	public static void waitForAll() {
		// Don't accept any more document setups
		DELAYED_EXECUTOR.shutdownNow();
		try {
			DELAYED_EXECUTOR.awaitTermination(1, TimeUnit.SECONDS);
		} catch (InterruptedException e) {
			LanguageServerPlugin.logError("Failed to await termination of delayed document setup", e); //$NON-NLS-1$
		}

		// Now we can wait for the pending connection to finish.
		PENDING_CONNECTIONS.forEach(future -> {
			try {
				future.get(1, TimeUnit.SECONDS);
			} catch (InterruptedException | ExecutionException | TimeoutException e) {
				LanguageServerPlugin.logError("Interrupted trying to cancel document setup", e); //$NON-NLS-1$ ;
			}
		});

		// Create new executor for next setup.
		DELAYED_EXECUTOR = createExecutor();
	}

}
