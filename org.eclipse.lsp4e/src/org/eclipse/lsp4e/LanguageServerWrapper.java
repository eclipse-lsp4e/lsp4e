/*******************************************************************************
 * Copyright (c) 2016, 2023 Red Hat Inc. and others.
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *  Mickael Istria (Red Hat Inc.) - initial implementation
 *  Miro Spoenemann (TypeFox) - extracted LanguageClientImpl
 *  Jan Koehnlein (TypeFox) - bug 521744
 *  Martin Lippert (Pivotal, Inc.) - bug 531030, 527902, 534637
 *  Kris De Volder (Pivotal, Inc.) - dynamic command registration
 *  Tamas Miklossy (itemis) - bug 571162
 *  Rubén Porras Campo (Avaloq Evolution AG) - documentAboutToBeSaved implementation
 *  Sebastian Thomschke (Vegard IT GmbH) - textDocument/completion, workspace/didChangeWatchedFiles support; bug fixes
 *******************************************************************************/
package org.eclipse.lsp4e;

import static org.eclipse.lsp4e.internal.NullSafetyHelper.castNonNull;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Set;
import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;

import org.eclipse.core.filebuffers.FileBuffers;
import org.eclipse.core.filebuffers.IFileBuffer;
import org.eclipse.core.filebuffers.IFileBufferListener;
import org.eclipse.core.filebuffers.ITextFileBufferManager;
import org.eclipse.core.filebuffers.LocationKind;
import org.eclipse.core.filesystem.URIUtil;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceChangeEvent;
import org.eclipse.core.resources.IResourceChangeListener;
import org.eclipse.core.resources.IResourceDelta;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.resources.WorkspaceJob;
import org.eclipse.core.runtime.Adapters;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IProduct;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Path;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.SubMonitor;
import org.eclipse.core.runtime.content.IContentType;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.jface.text.IDocument;
import org.eclipse.lsp4e.LanguageServersRegistry.LanguageServerDefinition;
import org.eclipse.lsp4e.client.DefaultLanguageClient;
import org.eclipse.lsp4e.internal.ArrayUtil;
import org.eclipse.lsp4e.internal.AsyncOutputStream;
import org.eclipse.lsp4e.internal.CancellationUtil;
import org.eclipse.lsp4e.internal.DynamicRegistrationManager;
import org.eclipse.lsp4e.internal.FileBufferListenerAdapter;
import org.eclipse.lsp4e.internal.SupportedFeatures;
import org.eclipse.lsp4e.internal.files.FileSystemWatcherManager;
import org.eclipse.lsp4e.logging.LoggingStreamConnectionProviderProxy;
import org.eclipse.lsp4e.logging.LoggingUtils;
import org.eclipse.lsp4e.logging.LoggingWriter;
import org.eclipse.lsp4e.server.ProcessStreamConnectionProvider;
import org.eclipse.lsp4e.server.StreamConnectionProvider;
import org.eclipse.lsp4e.ui.Messages;
import org.eclipse.lsp4e.ui.explorer.traces.TraceManager;
import org.eclipse.lsp4j.ClientCapabilities;
import org.eclipse.lsp4j.ClientInfo;
import org.eclipse.lsp4j.DidChangeWatchedFilesParams;
import org.eclipse.lsp4j.DidChangeWorkspaceFoldersParams;
import org.eclipse.lsp4j.DidSaveTextDocumentParams;
import org.eclipse.lsp4j.FileChangeType;
import org.eclipse.lsp4j.FileEvent;
import org.eclipse.lsp4j.InitializeParams;
import org.eclipse.lsp4j.InitializeResult;
import org.eclipse.lsp4j.InitializedParams;
import org.eclipse.lsp4j.RegistrationParams;
import org.eclipse.lsp4j.ServerCapabilities;
import org.eclipse.lsp4j.ServerInfo;
import org.eclipse.lsp4j.SetTraceParams;
import org.eclipse.lsp4j.TextDocumentSyncKind;
import org.eclipse.lsp4j.TextDocumentSyncOptions;
import org.eclipse.lsp4j.UnregistrationParams;
import org.eclipse.lsp4j.WatchKind;
import org.eclipse.lsp4j.WindowClientCapabilities;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.eclipse.lsp4j.WorkspaceFoldersChangeEvent;
import org.eclipse.lsp4j.jsonrpc.Launcher;
import org.eclipse.lsp4j.jsonrpc.MessageConsumer;
import org.eclipse.lsp4j.jsonrpc.RemoteEndpoint;
import org.eclipse.lsp4j.jsonrpc.json.StreamMessageConsumer;
import org.eclipse.lsp4j.jsonrpc.messages.Message;
import org.eclipse.lsp4j.services.LanguageClient;
import org.eclipse.lsp4j.services.LanguageServer;
import org.eclipse.osgi.util.NLS;
import org.eclipse.swt.widgets.Display;

import com.google.common.base.Functions;
import com.google.common.util.concurrent.ThreadFactoryBuilder;

public class LanguageServerWrapper {

	private final IFileBufferListener fileBufferListener = new LSFileBufferListener();

	private final class LSFileBufferListener extends FileBufferListenerAdapter {

		@Override
		public void bufferDisposed(IFileBuffer buffer) {
			final var uri = LSPEclipseUtils.toUri(buffer);
			if (uri != null) {
				disconnect(uri);
			}
		}

		@Override
		public void stateChanging(IFileBuffer buffer) {
			if (buffer.isDirty()) {
				DocumentContentSynchronizer documentListener = connectedDocuments.get(LSPEclipseUtils.toUri(buffer));
				if (documentListener != null) {
					documentListener.documentAboutToBeSaved();
				}
			}
		}

		@Override
		public void dirtyStateChanged(IFileBuffer buffer, boolean isDirty) {
			if (isDirty) {
				return;
			}
			DocumentContentSynchronizer documentListener = connectedDocuments.get(LSPEclipseUtils.toUri(buffer));
			if (documentListener != null) {
				documentListener.documentSaved(buffer);
			}
		}

		@Override
		public void underlyingFileMoved(IFileBuffer buffer, IPath newPath) {
			URI oldUri = LSPEclipseUtils.toUri(buffer);
			if (oldUri == null) {
				return;
			}
			DocumentContentSynchronizer documentListener = connectedDocuments.get(oldUri);
			if (documentListener == null) {
				return;
			}
			LSPEclipseUtils.disconnectFromFileBuffer(buffer.getLocation());
			/*
			 * This below is not working (will leak file buffer), because the client that connected the document
			 * via old URI can't always know that the file has moved and so it may try to use old URI.
			 * Better is to let the client act on bufferDisposed() event above and manually connect to the document if needed.
			 *
			IFile newFile = ResourcesPlugin.getWorkspace().getRoot().getFile(newPath);
			URI newUri = LSPEclipseUtils.toUri(newFile);
			if (newUri == null) {
				return;
			}
			if (!connectedDocuments.containsKey(newUri)) {
				try {
					bufferManager.connect(newPath, LocationKind.IFILE, new NullProgressMonitor());
					connectedDocuments.put(newUri, documentListener);
				} catch (CoreException e) {
					LanguageServerPlugin.logError(e);
				}
			}
			*/
		}

		@Override
		public void underlyingFileDeleted(IFileBuffer buffer) {
			URI oldUri = LSPEclipseUtils.toUri(buffer);
			if (oldUri == null) {
				return;
			}
			if (!isConnectedTo(oldUri)) {
				return;
			}
			// We need full path from buffer because file is deleted and disconnectTextFileBuffer(URI) will not work
			LSPEclipseUtils.disconnectFromFileBuffer(buffer.getLocation());
			disconnect(oldUri);
		}
	}

	private class LanguageServerContext {
		final AtomicBoolean cancelled = new AtomicBoolean(false);

		volatile @Nullable Future<?> launcherFuture;
		@Nullable StreamConnectionProvider lspStreamProvider;
		@Nullable LanguageServer languageServer;
		@Nullable PrintWriter traceWriter;
		@Nullable AsyncOutputStream outputStream;

		/** Whether this connection is still listening to the server, without the lock of the wrapper. */
		boolean isListening() {
			final var future = launcherFuture;
			return future != null && !future.isDone();
		}

		synchronized void close() {
			final var server = languageServer;
			// once the connection stopped listening, as after a crash, nothing could read the answer to shutdown
			if (server != null && isListening()) {
				CompletableFuture<Object> shutdown = server.shutdown();
				try {
					shutdown.get(5, TimeUnit.SECONDS);
				} catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
				} catch (TimeoutException ex) {
					LanguageServerPlugin.logWarning("The server did not stop after 5 seconds"); //$NON-NLS-1$
				} catch (Exception ex) {
					LanguageServerPlugin.logError(ex.getClass().getSimpleName() + " occurred during shutdown of " //$NON-NLS-1$
							+ languageServer, ex);
				}
			}

			if (launcherFuture != null) {
				launcherFuture.cancel(true);
			}

			if (languageServer != null) {
				languageServer.exit();
			}

			final var stream = outputStream;
			if (stream != null) {
				// exit is only queued: let it be written before the server is stopped, but do not wait long for a
				// server that does not read its input
				try {
					stream.awaitWritten(1, TimeUnit.SECONDS);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
				stream.close();
			}

			if (lspStreamProvider != null) {
				lspStreamProvider.stop();
			}

			if (traceWriter != null) {
				traceWriter.close();
			}

			if (stopping && stoppingContext == this) {
				stopping = false;
				publishState();
			}
		}
	}

	public final LanguageServerDefinition serverDefinition;
	public final @Nullable IProject initialProject;
	protected Map<URI, DocumentContentSynchronizer> connectedDocuments;
	protected final @Nullable IPath initialPath;
	protected final InitializeParams initParams = new InitializeParams();

	private @Nullable CompletableFuture<@Nullable Void> initializeFuture;

	private static final CopyOnWriteArrayList<LanguageServerStateListener> STATE_LISTENERS = new CopyOnWriteArrayList<>();
	/** The state last notified to the {@link #STATE_LISTENERS}, guarded by {@code this}. */
	private LanguageServerState publishedState = LanguageServerState.STOPPED;
	/**
	 * Set while a stop (requested explicitly via {@link #stop()} or after the idle timeout armed by
	 * {@link #startStopTimerTask()}) is in progress, until {@link LanguageServerContext#close()} completes; read and
	 * written from several threads, so {@code volatile}.
	 */
	private volatile boolean stopping;
	/**
	 * The context whose {@link LanguageServerContext#close()} is allowed to clear {@link #stopping} and publish the
	 * resulting state; set by {@link #stop()} so that a slow, superseded close() from an earlier stop() cannot
	 * overwrite the state of a later stop().
	 */
	private volatile @Nullable LanguageServerContext stoppingContext;
	/** Delivers the state notifications one after the other, guarded by {@code this}. */
	private CompletableFuture<@Nullable Void> stateNotifications = CompletableFuture.completedFuture(null);
	private volatile @Nullable InitializeResult initializeResult;
	private volatile @Nullable ServerInfo serverInfo;

	private final AtomicReference<@Nullable IProgressMonitor> initializeFutureMonitorRef = new AtomicReference<>();
	private final int initializeFutureNumberOfStages = 7;
	private @Nullable DefaultLanguageClient languageClient;
	private final Timer timer = new Timer("Stop Language Server Task Processor"); //$NON-NLS-1$
	private @Nullable TimerTask stopTimerTask;

	private final ExecutorService dispatcher;
	private final ExecutorService listener;
	private final ExecutorService cleaner;
	private final ExecutorService errorProcessor;
	/** The name of the thread writing to the server, see {@link AsyncOutputStream}. */
	private final String writerThreadName;

	private LanguageServerContext context = new LanguageServerContext();

	private boolean initiallySupportsWorkspaceFolders = false;
	private final IResourceChangeListener workspaceFolderUpdater = new WorkspaceFolderListener();
	private final ProjectRelocationListener projectRelocationListener = new ProjectRelocationListener();

	/** Set when a startup attempt begins, reset to -1 by each new one; see {@link #getStartupDurationMillis()}. */
	private volatile long startRequestedAtMillis = -1;
	/** Set when a startup attempt completes; see {@link #getStartupDurationMillis()}. */
	private volatile long startedAtMillis = -1;

	/**
	 * Tracks the static and dynamically registered server capabilities; owns the
	 * {@link FileSystemWatcherManager}.
	 */
	private final DynamicRegistrationManager registrationManager;
	private final WatchedFilesListener watchedFilesListener = new WatchedFilesListener();

	private static final int LANGUAGE_ID_CACHE_SIZE = 100;

	/**
	 * Caches the language id computed for not-yet-connected documents by {@link #getLanguageId(URI)}
	 * (for connected documents the id sent in {@code didOpen} is used directly). The language id of a
	 * URI is stable, so this cache survives dynamic (un)registrations; it is bounded because
	 * capability queries can pass arbitrarily many URIs over a server's lifetime.
	 */
	private final Map<URI, String> languageIdsByUri = Collections
			.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
				private static final long serialVersionUID = 1L;

				@Override
				protected boolean removeEldestEntry(final Map.@Nullable Entry<URI, String> eldest) {
					return size() > LANGUAGE_ID_CACHE_SIZE;
				}
			});

	/* Backwards compatible constructor */
	public LanguageServerWrapper(IProject project, LanguageServerDefinition serverDefinition) {
		this(project, serverDefinition, null);
	}

	public LanguageServerWrapper(LanguageServerDefinition serverDefinition, @Nullable IPath initialPath) {
		this(null, serverDefinition, initialPath);
	}

	/** Unified private constructor to set sensible defaults in all cases */
	private LanguageServerWrapper(@Nullable IProject project, LanguageServerDefinition serverDefinition,
			@Nullable IPath initialPath) {
		this.initialProject = project;
		this.initialPath = initialPath;
		this.serverDefinition = serverDefinition;
		this.connectedDocuments = new HashMap<>();
		String projectName = (project != null && !serverDefinition.isSingleton) ? ("@" + project.getName()) : "";  //$NON-NLS-1$//$NON-NLS-2$
		final var formatPrefix = "LS-" + serverDefinition.id + projectName; //$NON-NLS-1$
		this.writerThreadName = formatPrefix + "#writer"; //$NON-NLS-1$
		final var dispatcherThreadNameFormat = formatPrefix + "#dispatcher"; //$NON-NLS-1$
		this.dispatcher = Executors
				.newSingleThreadExecutor(new ThreadFactoryBuilder().setNameFormat(dispatcherThreadNameFormat).build());

		// Executor service passed through to the LSP4j layer when we attempt to start the LS. It will be used
		// to create a listener that sits on the input stream and processes inbound messages (responses, or server-initiated
		// requests).
		final var listenerThreadNameFormat = formatPrefix + "#listener-%d"; //$NON-NLS-1$
		this.listener = Executors
				.newCachedThreadPool(new ThreadFactoryBuilder().setNameFormat(listenerThreadNameFormat).build());

		// Executor service to run a thread waiting for the LS launcher to terminate.
		final var livenessThreadNameFormat = formatPrefix + "#cleaner"; //$NON-NLS-1$
		this.cleaner = Executors
				.newSingleThreadExecutor(new ThreadFactoryBuilder().setNameFormat(livenessThreadNameFormat).build());

		// Executor service to run a thread processing the LS error stream.
		final var errorsThreadNameFormat = formatPrefix + "#errorProcessor"; //$NON-NLS-1$
		this.errorProcessor = Executors
				.newSingleThreadExecutor(new ThreadFactoryBuilder().setNameFormat(errorsThreadNameFormat).build());

		this.registrationManager = new DynamicRegistrationManager(new FileSystemWatcherManager(initialProject),
				this::getLanguageId, this::capabilitiesChanged);
		// Read preference to determine whether to enable the workspace resource fallback for this server.
		this.resourceFallbackEnabled = isNonBufferedFileListenerEnabled();
	}

	void stopDispatcher() {
		this.dispatcher.shutdownNow();

		// Only really needed for testing - the listener (an instance of ConcurrentMessageProcessor) should exit
		// as soon as the input stream from the LS is closed, and a cached thread pool will recycle idle
		// threads after a 60 second timeout - or immediately in response to JVM shutdown.
		// If we don't do this then a full test run will generate a lot of threads because we create new
		// instances of this class for each test
		this.listener.shutdownNow();

		// Again only needed for testing as the cleaner should exit when the launcher terminates.
		this.cleaner.shutdown();

		// Similarly, the error stream should also close when the input/output streams close.
		this.errorProcessor.shutdownNow();

		// Make sure the timer thread shuts down.
		this.timer.cancel();
	}

	/**
	 * @return the workspace folder to be announced to the language server
	 */
	private List<WorkspaceFolder> getRelevantWorkspaceFolders() {
		final var languageClient = this.languageClient;
		List<WorkspaceFolder> folders = null;
		if (languageClient != null) {
			try {
				folders = languageClient.workspaceFolders().get(5, TimeUnit.SECONDS);
			} catch (final ExecutionException | TimeoutException ex) {
				LanguageServerPlugin.logError(ex);
			} catch (final InterruptedException ex) {
				LanguageServerPlugin.logError(ex);
				Thread.currentThread().interrupt();
			}
		}
		if (folders == null) {
			folders = LSPEclipseUtils.getWorkspaceFolders();
		}
		return folders;
	}

	/**
	 * Starts a language server and triggers initialization. If language server has been started
	 * before, does nothing.
	 * If the initialization throws an exception (e.g. because the binary for the LS could not be found),
	 * call {@link #restart()} to force another startup attempt (e.g. because the exception could be handled programmatically).
	 * Use {@link #startupFailed()} to check if an exception has occurred.
	 */
	public synchronized void start() {
		start(false);
	}

	/**
	 * Restarts a language server. If language server is not started, calling this
	 * method is the same as calling {@link #start()}.
	 *
	 * @since 0.18
	 */
	public synchronized void restart() {
		start(true);
	}

	/**
	 * Starts a language server and triggers initialization. If language server is
	 * started and active and restart is not forced, does nothing.
	 * If language server is inactive or restart is forced, restart it.
	 *
	 * @param forceRestart
	 *            whether to restart the language server, even it is not inactive.
	 */
	private synchronized void start(boolean forceRestart) {
		final var filesToReconnect = new HashMap<URI, IDocument>();
		// a launch that is not done yet is stopped too, or it would go on with the same context as the new
		// one, and its failure would shut that down
		if (this.context.languageServer != null || (forceRestart && isLaunching())) {
			if ((isActive() || isLaunching()) && !forceRestart) {
				return;
			} else {
				for (Entry<URI, DocumentContentSynchronizer> entry : this.connectedDocuments.entrySet()) {
					final IDocument document = entry.getValue().getDocument();
					// the project of the document may have been relocated since it was connected
					final URI currentUri = LSPEclipseUtils.toUri(document);
					filesToReconnect.put(currentUri != null ? currentUri : entry.getKey(), document);
				}
				stop();
			}
		}
		if (this.initializeFuture == null || forceRestart) {
			// a restart overrides a stop still in progress on the previous context: let its close() complete
			// without reporting STOPPED once it does
			stopping = false;
			TraceManager.getInstance().resetTracingConsumer(this);
			startRequestedAtMillis = System.currentTimeMillis();
			startedAtMillis = -1;
			final URI rootURI = getRootURI();
			final Job job = createInitializeLanguageServerJob();
			final LanguageServerContext workingContext = context;

			final CompletableFuture<@Nullable Void> currentInitializeFuture = this.initializeFuture = CompletableFuture.supplyAsync(() -> {
				synchronized (workingContext) {
					markInitializationProgress(workingContext);
					final StreamConnectionProvider lspStreamProvider;
					if (LoggingUtils.shouldLog(serverDefinition.id)) {
						lspStreamProvider = workingContext.lspStreamProvider = new LoggingStreamConnectionProviderProxy(
								serverDefinition.createConnectionProvider(), serverDefinition.id);
					} else {
						lspStreamProvider = workingContext.lspStreamProvider = serverDefinition
								.createConnectionProvider();
					}
					initParams.setInitializationOptions(lspStreamProvider.getInitializationOptions(rootURI));
					try {
						lspStreamProvider.start();
					} catch (IOException e) {
						throw new UncheckedIOException(e);
					}
				}
				return null;
			}).thenRun(() -> {
				synchronized (workingContext) {
					markInitializationProgress(workingContext);
					final var languageClient = this.languageClient = serverDefinition.createLanguageClient();

					initParams.setProcessId((int) ProcessHandle.current().pid());

					if (rootURI != null) {
						initParams.setRootUri(rootURI.toString());
						initParams.setRootPath(rootURI.getPath());
					}

					final AtomicInteger wrappedCount = new AtomicInteger();
					UnaryOperator<MessageConsumer> wrapper = consumer -> {
						// Launcher.Builder wraps the outgoing stream before constructing RemoteEndpoint,
						// then wraps RemoteEndpoint for incoming messages.
						final boolean sending = consumer instanceof StreamMessageConsumer
								|| (!(consumer instanceof RemoteEndpoint) && wrappedCount.getAndIncrement() == 0);
						return message -> {
							logMessage(message, sending);
							consumer.consume(message);
							final var lspStreamProvider = workingContext.lspStreamProvider;
							final var languageServer = workingContext.languageServer;
							// not isActive(): its lock would be taken while sending, e.g. under the lock of the
							// connected documents in connect(), while stop() takes the lock of the registrations
							// under it, and capability queries the lock of the connected documents under that one
							if (lspStreamProvider != null && workingContext.isListening() && languageServer != null) {
								lspStreamProvider.handleMessage(message, languageServer, rootURI);
							}
						};
					};
					initParams.setWorkspaceFolders(getRelevantWorkspaceFolders());
					final var lspStreamProvider = castNonNull(workingContext.lspStreamProvider);

					if (LoggingUtils.shouldLog(serverDefinition.id)) {
						workingContext.traceWriter = new PrintWriter(new LoggingWriter(serverDefinition.id));
					}

					// writes do not wait for the server to read them, see AsyncOutputStream
					final OutputStream providerOutputStream = lspStreamProvider.getOutputStream();
					if (providerOutputStream == null) {
						throw new IllegalStateException("The connection to the language server " //$NON-NLS-1$
								+ serverDefinition.label + " has no output stream"); //$NON-NLS-1$
					}
					final var outputStream = workingContext.outputStream = new AsyncOutputStream(
							providerOutputStream, writerThreadName);
					Launcher<LanguageServer> launcher = serverDefinition.createLauncherBuilder() //
							.setLocalService(languageClient)//
							.setRemoteInterface(serverDefinition.getServerInterface())//
							.setInput(lspStreamProvider.getInputStream())//
							.setOutput(outputStream)//
							.setExecutorService(listener)//
							.wrapMessages(wrapper)//
							.traceMessages(workingContext.traceWriter)
							.create();
					final var languageServer = workingContext.languageServer = launcher.getRemoteProxy();
					languageClient.connect(languageServer, this);
					workingContext.launcherFuture = launcher.startListening();
				}
			}).thenCompose(unused -> {
				markInitializationProgress(workingContext);
				final var initFuture = initServer(rootURI);
				CompletableFuture.runAsync(() -> {
					Exception launchException = null;
					try {
						// wait for the launcher to terminate
						castNonNull(workingContext.launcherFuture).get();
					} catch (InterruptedException e) {
						LanguageServerPlugin.logError(e);
						Thread.currentThread().interrupt();
					} catch (ExecutionException | CancellationException e) {
						launchException = e;
					}
					// If the response to the init-request has not been sent by the server, then the init-future will never complete,
					// so we force it to complete exceptionally here.
					if (!initFuture.isDone()) {
						workingContext.languageServer = null;
						initFuture.completeExceptionally(new ExecutionException(
								"Unexpected language server termination: " + getFullErrorStream(), launchException)); //$NON-NLS-1$
					}
					// a server that terminates after it was initialized has failed too
					publishState();
				}, cleaner);
				return initFuture;
			}).thenAccept(res -> {
				synchronized (workingContext) {
					markInitializationProgress(workingContext);
					initializeResult = res;
					registrationManager.registerInitializationCapabilities(res.getCapabilities());
					serverInfo = res.getServerInfo();
					this.initiallySupportsWorkspaceFolders = supportsWorkspaceFolders(res.getCapabilities());
				}
			}).thenRun(() -> {
				synchronized (workingContext) {
					markInitializationProgress(workingContext);
					castNonNull(workingContext.languageServer).initialized(new InitializedParams());
					startedAtMillis = System.currentTimeMillis();
				}
			}).thenRun(() -> {
				synchronized (workingContext) {
					markInitializationProgress(workingContext);
					FileBuffers.getTextFileBufferManager().addFileBufferListener(fileBufferListener);
					projectRelocationListener.install();
					// Register a workspace-level fallback listener to catch resource events for
					// files not backed by buffers, if enabled for this server
					if (resourceFallbackEnabled) {
						ResourcesPlugin.getWorkspace().addResourceChangeListener(resourceFallbackListener,
								IResourceChangeEvent.POST_CHANGE | IResourceChangeEvent.PRE_DELETE
										| IResourceChangeEvent.PRE_CLOSE);
					}
				}
			}).exceptionally(e -> {
				shutdown(workingContext);
				final Throwable cause = e.getCause();
				if (cause instanceof CancellationException c) {
					throw c;
				} else {
					LanguageServerPlugin.logError(e);
					// Create a RuntimeException with just the root cause message to avoid nested exception display
					throw new RuntimeException(getRootCauseMessage(e),e);
				}
			});
			// registered on the final future, the stages above may run before initializeFuture is assigned or after stop()
			currentInitializeFuture.thenRunAsync(() -> {
				watchProjects();
				for (Entry<URI, IDocument> fileToReconnect : filesToReconnect.entrySet()) {
					connect(fileToReconnect.getKey(), fileToReconnect.getValue());
				}
			});
			currentInitializeFuture.thenRunAsync(() -> {
				processErrorStream(castNonNull(workingContext.lspStreamProvider), l -> LanguageServerPlugin.getDefault().getLog().error(l), e -> {throw new UncheckedIOException(e);});
			}, errorProcessor);
			// asynchronously, as the thread completing it may be the one of a stage holding the lock of the context
			currentInitializeFuture.whenCompleteAsync((result, error) -> publishState());

			if (!currentInitializeFuture.isCompletedExceptionally()) {
				job.schedule();
			}
		}
		publishState();
	}

	private void markInitializationProgress(LanguageServerContext context) {
		if (context.cancelled.get()) {
			throw new CancellationException();
		}
		advanceInitializeFutureMonitor();
	}

	private void advanceInitializeFutureMonitor() {
		final var initializeFutureMonitor = initializeFutureMonitorRef.get();
		if (initializeFutureMonitor != null) {
			if (initializeFutureMonitor.isCanceled()) {
				throw new CancellationException();
			}
			initializeFutureMonitor.worked(1);
		}
	}

	private Job createInitializeLanguageServerJob() {
		return new Job(NLS.bind(Messages.initializeLanguageServer_job, serverDefinition.label)) {
			@Override
			protected IStatus run(IProgressMonitor monitor) {
				final var initializeFutureMonitor = SubMonitor.convert(monitor, initializeFutureNumberOfStages);
				initializeFutureMonitorRef.set(initializeFutureMonitor);
				CompletableFuture<@Nullable Void> currentInitializeFuture = initializeFuture;
				try {
					if (currentInitializeFuture != null) {
						currentInitializeFuture.join();
					}
				} catch (CancellationException e) {
					return Status.CANCEL_STATUS;
				} catch (Exception e) {
					return new Status(IStatus.ERROR, LanguageServerPlugin.PLUGIN_ID, getRootCauseMessage(e), e);
				} finally {
					initializeFutureMonitor.done();
					initializeFutureMonitorRef.compareAndSet(initializeFutureMonitor, null);
				}
				return Status.OK_STATUS;
			}

			@Override
			public boolean belongsTo(@Nullable Object family) {
				return LanguageServerPlugin.FAMILY_INITIALIZE_LANGUAGE_SERVER == family;
			}
		};
	}

	private CompletableFuture<InitializeResult> initServer(final @Nullable URI rootURI) {
		final IProduct product = Platform.getProduct();
		final String name = product != null ? product.getName() : "Eclipse IDE"; //$NON-NLS-1$

		final var workspaceClientCapabilities = SupportedFeatures.getWorkspaceClientCapabilities();
		final var textDocumentClientCapabilities = SupportedFeatures.getTextDocumentClientCapabilities();

		WindowClientCapabilities windowClientCapabilities = SupportedFeatures.getWindowClientCapabilities();
		initParams.setCapabilities(new ClientCapabilities(
				workspaceClientCapabilities,
				textDocumentClientCapabilities,
				windowClientCapabilities,
				castNonNull(context.lspStreamProvider).getExperimentalFeaturesPOJO()));
		initParams.setClientInfo(getClientInfo(name));
		ServerTrace traceLevel = TraceManager.getInstance().getTraceLevel(serverDefinition.id);
		String trace = traceLevel != ServerTrace.off ? traceLevel.name()
				: castNonNull(context.lspStreamProvider).getTrace(rootURI);
		initParams.setTrace(trace);

		// no then...Async future here as we want this chain of operation to be sequential and "atomic"-ish
		return castNonNull(context.languageServer).initialize(initParams);
		// FIXME race: this.context may not be what it is expected to be, should be parameter
	}

	private String getFullErrorStream() {
		StringBuilder builder = new StringBuilder();
		processErrorStream(castNonNull(context.lspStreamProvider), l -> builder.append(l + '\n'), e -> builder.append("Exception processing error stream: " + e)); //$NON-NLS-1$
		if (!builder.isEmpty()) {
			return builder.toString();
		}
		return "No errors recorded."; //$NON-NLS-1$
	}

	private void processErrorStream(StreamConnectionProvider streamProvider, Consumer<String> lineHandler, Consumer<IOException> exceptionHandler) {
		var errorStream = streamProvider.getErrorStream();
		if (errorStream != null) {
			try (BufferedReader reader = new BufferedReader(new InputStreamReader(errorStream))) {
				for (String line = reader.readLine(); line != null; line = reader.readLine()) {
					if (!line.isBlank()) {
						lineHandler.accept(line);
					}
				}
			} catch (IOException e) {
				exceptionHandler.accept(e);
			}
		}
	}

	@Nullable
	public ProcessHandle getProcessHandle() {
		return Adapters.adapt(context.lspStreamProvider, ProcessHandle.class);
	}

	/**
	 * @return the command line used to start the current process of this language server instance,
	 *         or {@code null} if it isn't a {@link ProcessStreamConnectionProvider} or hasn't started
	 */
	@Nullable
	public List<String> getCurrentProcessCommandLine() {
		ProcessStreamConnectionProvider provider = Adapters.adapt(context.lspStreamProvider,
				ProcessStreamConnectionProvider.class);
		return provider != null ? provider.getCommands() : null;
	}

	/**
	 * @return how long the last startup attempt took (in milliseconds) once it has completed, or
	 *         {@code -1} if the server has never started or is still starting
	 */
	public long getStartupDurationMillis() {
		long requestedAt = startRequestedAtMillis;
		long startedAt = startedAtMillis;
		return requestedAt >= 0 && startedAt >= 0 ? startedAt - requestedAt : -1;
	}

	private ClientInfo getClientInfo(String name) {
		String pluginVersion = Platform.getBundle(LanguageServerPlugin.PLUGIN_ID).getVersion().toString();
		final var clientInfo = new ClientInfo(name, pluginVersion);
		return clientInfo;
	}

	@Nullable
	private URI getRootURI() {
		final IProject project = this.initialProject;
		if (project != null && project.exists()) {
			return LSPEclipseUtils.toUri(project);
		}

		final IPath path = this.initialPath;
		if (path != null) {
			File projectDirectory = path.toFile();
			if (projectDirectory.isFile()) {
				projectDirectory = castNonNull(projectDirectory.getParentFile());
			}
			return LSPEclipseUtils.toUri(projectDirectory);
		}
		return null;
	}

	private static boolean supportsWorkspaceFolders(@Nullable ServerCapabilities serverCapabilities) {
		return serverCapabilities != null
			&& serverCapabilities.getWorkspace() != null
			&& serverCapabilities.getWorkspace().getWorkspaceFolders() != null
			&& Boolean.TRUE.equals(serverCapabilities.getWorkspace().getWorkspaceFolders().getSupported());
	}

	private void logMessage(Message message, boolean sending) {
		if (LanguageServerPlugin.DEBUG) {
			LanguageServerPlugin.logInfo(message.getClass().getSimpleName() + '\n' + message);
		}
		// Trace level is a server-definition-wide setting (see the "Server" detail panel), not
		// tied to this particular instance/connection.
		ServerTrace traceLevel = TraceManager.getInstance().getTraceLevel(serverDefinition.id);
		if (traceLevel != ServerTrace.off) {
			var tracingConsumer = TraceManager.getInstance().getTracingConsumer(this);
			String traceString = tracingConsumer.log(message, sending, traceLevel);
			if (traceString != null) {
				TraceManager.getInstance().addTrace(this, traceString);
			}
		}
	}

	/** The launcher is not started yet, so {@link #isActive()} is still false although the startup is running. */
	private synchronized boolean isLaunching() {
		final var initFuture = initializeFuture;
		return context.launcherFuture == null && initFuture != null && !initFuture.isDone();
	}

	/**
	 * @return whether the underlying connection to language server is still active
	 */
	public synchronized boolean isActive() {
		final var launcherFuture = context.launcherFuture;
		return launcherFuture != null && !launcherFuture.isDone();
	}

	/**
	 * @return whether the last startup attempt has failed
	 */
	public synchronized boolean startupFailed() {
		return this.initializeFuture != null && this.initializeFuture.isCompletedExceptionally();
	}

	/**
	 * Returns the lifecycle state of the language server, without starting it.
	 *
	 * @return the state at present
	 * @see #addStateListener(LanguageServerStateListener)
	 * @since 0.21.0
	 */
	public synchronized LanguageServerState getState() {
		if (stopping) {
			return LanguageServerState.STOPPING;
		}
		final var initFuture = initializeFuture;
		if (initFuture == null) {
			return LanguageServerState.STOPPED;
		}
		if (!initFuture.isDone()) {
			return LanguageServerState.STARTING;
		}
		// initialized, and the connection was not stopped: a connection that is not active terminated by itself
		return initFuture.isCompletedExceptionally() || !isActive() ? LanguageServerState.FAILED
				: LanguageServerState.RUNNING;
	}

	/**
	 * Adds a listener notified when the {@link LanguageServerState} of any language server changes. Adding a listener
	 * that is already added has no effect.
	 *
	 * @param listener
	 *            the listener
	 * @since 0.21.0
	 */
	public static void addStateListener(LanguageServerStateListener listener) {
		STATE_LISTENERS.addIfAbsent(listener);
	}

	/**
	 * Removes a listener added with {@link #addStateListener(LanguageServerStateListener)}.
	 *
	 * @param listener
	 *            the listener
	 * @since 0.21.0
	 */
	public static void removeStateListener(LanguageServerStateListener listener) {
		STATE_LISTENERS.remove(listener);
	}

	/** Notifies the state listeners if the state changed since the last notification. */
	private synchronized void publishState() {
		final LanguageServerState oldState = publishedState;
		final LanguageServerState newState = getState();
		if (oldState == newState) {
			return;
		}
		publishedState = newState;
		stateNotifications = stateNotifications.thenRunAsync(() -> {
			for (final LanguageServerStateListener stateListener : STATE_LISTENERS) {
				try {
					stateListener.stateChanged(this, oldState, newState);
				} catch (RuntimeException e) {
					// a failing listener neither keeps the others nor the later notifications from being delivered
					LanguageServerPlugin.logError(e);
				}
			}
		});
	}

	private void removeStopTimerTask() {
		synchronized (timer) {
			if (stopTimerTask != null) {
				stopTimerTask.cancel();
				stopTimerTask = null;
			}
		}
	}

	private void startStopTimerTask() {
		stopping = true;
		publishState();
		synchronized (timer) {
			if (stopTimerTask != null) {
				stopTimerTask.cancel();
			}
			final var task = new TimerTask() {
				@Override
				public void run() {
					stop();
				}
			};
			stopTimerTask = task;
			timer.schedule(task, TimeUnit.SECONDS.toMillis(this.serverDefinition.lastDocumentDisconnectedTimeout));
		}
	}

	/**
	 * Internal hook so that the unwrapped remote proxy can be matched to the corresponding
	 * wrapper, which tracks things like whether it is still running or not
	 * @param server LanguageServer to match on
	 * @return True if this is the wrapper for the given server
	 */
	boolean isWrapperFor(LanguageServer server) {
		return server == context.languageServer;
	}

	public synchronized void stop() {
		if (getState() == LanguageServerState.STOPPED) {
			return;
		}
		stopping = true;
		publishState();
		if (initializeFuture != null) {
			initializeFuture.cancel(true);
			initializeFuture = null;
		}

		LanguageServerContext contextToStop = context;
		context = new LanguageServerContext();
		contextToStop.cancelled.set(true);
		stoppingContext = contextToStop;
		TraceManager.getInstance().resetTracingConsumer(this);

		shutdown(contextToStop);
		publishState();
	}

	private void shutdown(LanguageServerContext workingContext) {
		removeStopTimerTask();

		if (this.languageClient != null) {
			this.languageClient.dispose();
		}

		registrationManager.clear();

		ResourcesPlugin.getWorkspace().removeResourceChangeListener(workspaceFolderUpdater);
		ResourcesPlugin.getWorkspace().removeResourceChangeListener(watchedFilesListener);
		ResourcesPlugin.getWorkspace().removeResourceChangeListener(projectRelocationListener);
		projectRelocationListener.knownLocations.clear();

		CompletableFuture.runAsync(workingContext::close);

		while (!this.connectedDocuments.isEmpty()) {
			disconnect(this.connectedDocuments.keySet().iterator().next());
		}

		FileBuffers.getTextFileBufferManager().removeFileBufferListener(fileBufferListener);
		ResourcesPlugin.getWorkspace().removeResourceChangeListener(resourceFallbackListener);

	}

	public @Nullable CompletableFuture<LanguageServerWrapper> connect(@Nullable IDocument document, IFile file) {
		final URI uri = LSPEclipseUtils.toUri(file);
		if (uri != null) {
			return connect(uri, document);
		}
		return null;
	}

	public @Nullable CompletableFuture<LanguageServerWrapper> connectDocument(IDocument document) {
		IFile file = LSPEclipseUtils.getFile(document);

		if (file != null && file.exists()) {
			return connect(document, file);
		}

		final URI uri = LSPEclipseUtils.toUri(document);
		return uri == null ? null : connect(uri, document);
	}

	private void watchProjects() {
		if (!supportsWorkspaceFolderCapability()) {
			return;
		}
		final LanguageServer currentLS = context.languageServer;
		new WorkspaceJob("Setting watch projects on server " + serverDefinition.label) { //$NON-NLS-1$
			@Override
			public IStatus runInWorkspace(@Nullable IProgressMonitor monitor) throws CoreException {
				final var wsFolderEvent = new WorkspaceFoldersChangeEvent();
				wsFolderEvent.getAdded().addAll(getRelevantWorkspaceFolders());
				if (currentLS != null && currentLS == context.languageServer) {
					currentLS.getWorkspaceService()
							.didChangeWorkspaceFolders(new DidChangeWorkspaceFoldersParams(wsFolderEvent));
				}
				ResourcesPlugin.getWorkspace().addResourceChangeListener(workspaceFolderUpdater,
						IResourceChangeEvent.POST_CHANGE | IResourceChangeEvent.PRE_DELETE | IResourceChangeEvent.PRE_CLOSE);
				return Status.OK_STATUS;
			}
		}.schedule();
	}

	/**
	 * Check whether this LS is suitable for provided project.
	 *
	 * @return whether this language server can operate on the given project
	 * @since 0.5
	 */
	public boolean canOperate(@Nullable IProject project) {
		return Objects.equals(project, this.initialProject)
			|| serverDefinition.isSingleton
			|| supportsWorkspaceFolderCapability();
	}

	public boolean canOperate(IDocument document) {
		URI documentUri = LSPEclipseUtils.toUri(document);
		if (documentUri == null) {
			return false;
		}
		if (this.isConnectedTo(documentUri)) {
			return true;
		}
		if (this.initialProject == null && this.connectedDocuments.isEmpty()) {
			return true;
		}
		IFile file = LSPEclipseUtils.getFile(document);
		if (file != null && file.exists() && canOperate(file.getProject())) {
			return true;
		}
		return serverDefinition.isSingleton || supportsWorkspaceFolderCapability();
	}

	/**
	 * @return true, if the server supports multi-root workspaces via workspace folders
	 * @since 0.6
	 */
	private boolean supportsWorkspaceFolderCapability() {
		if (this.initializeFuture != null) {
			try {
				this.initializeFuture.get(1, TimeUnit.SECONDS);
			} catch (ExecutionException e) {
				LanguageServerPlugin.logError(e);
			} catch (InterruptedException e) {
				LanguageServerPlugin.logError(e);
				Thread.currentThread().interrupt();
			} catch (TimeoutException e) {
				LanguageServerPlugin.logWarning("Could not get if the workspace folder capability is supported due to timeout after 1 second"); //$NON-NLS-1$
			}
		}
		return initiallySupportsWorkspaceFolders || supportsWorkspaceFolders(registrationManager.getCapabilities());
	}

	/**
	 * To make public when we support non IFiles
	 *
	 * @return null if not connection has happened, a future that completes when file is initialized otherwise
	 * @noreference internal so far
	 */
	private @Nullable CompletableFuture<LanguageServerWrapper> connect(URI uri, @Nullable IDocument document) {
		removeStopTimerTask();
		if (stopping) {
			stopping = false;
			publishState();
		}
		if (this.connectedDocuments.containsKey(uri)) {
			return CompletableFuture.completedFuture(this);
		}
		start();
		if (this.initializeFuture == null) {
			return null;
		}
		if (document == null) {
			final var docFile = (IFile) LSPEclipseUtils.findResourceFor(uri);
			document = LSPEclipseUtils.getDocument(docFile);
		}
		if (document == null) {
			return null;
		}
		final IDocument theDocument = document;
		return castNonNull(initializeFuture).thenAcceptAsync(theVoid -> {
			// Computed outside the connectedDocuments monitor: getCapabilities(uri) takes the
			// registration monitor, under which capability queries resolve a document's language id
			// by reading connectedDocuments - taking the monitors in the opposite order here would
			// risk a deadlock.
			TextDocumentSyncKind syncKind = initializeFuture == null ? null
					: castNonNull(registrationManager.getCapabilities(uri)).getTextDocumentSync().map(Functions.identity(), TextDocumentSyncOptions::getChange);
			synchronized (connectedDocuments) {
				if (this.connectedDocuments.containsKey(uri)) {
					return;
				}
				final var listener = new DocumentContentSynchronizer(this, castNonNull(context.languageServer), theDocument, syncKind);
				theDocument.addPrenotifiedDocumentListener(listener);
				LanguageServerWrapper.this.connectedDocuments.put(uri, listener);
			}
		}).thenApply(theVoid -> this);
	}

	/**
	 * @param uri
	 * @return null if not disconnection has happened, a future tracking the disconnection state otherwise
	 */
	public @Nullable CompletableFuture<@Nullable Void> disconnect(URI uri) {
		DocumentContentSynchronizer documentListener = this.connectedDocuments.remove(uri);
		if (documentListener != null) {
			documentListener.getDocument().removePrenotifiedDocumentListener(documentListener);
			documentListener.documentClosed();
			disconnectTextFileBuffer(uri);
		}
		if (this.connectedDocuments.isEmpty()) {
			if (this.serverDefinition.lastDocumentDisconnectedTimeout != 0) {
				startStopTimerTask();
			} else {
				stop();
			}
		}
		return CompletableFuture.completedFuture(null);
	}

	private static void disconnectTextFileBuffer(URI uri) {
		IPath location = URIUtil.toPath(uri);
		if (location == null) {
			return;
		}
		IFile file = ResourcesPlugin.getWorkspace().getRoot().getFileForLocation(location);
		if (file != null) {
			LSPEclipseUtils.disconnectFromFileBuffer(file.getFullPath());
		}
	}

	public void disconnectContentType(IContentType contentType) {
		final var urisToDisconnect = new ArrayList<URI>();
		for (URI uri : connectedDocuments.keySet()) {
			final var file = ArrayUtil.findFirst(ResourcesPlugin.getWorkspace().getRoot().findFilesForLocationURI(uri));
			if (file != null && LSPEclipseUtils.getFileContentTypes(file).stream().anyMatch(contentType::equals)) {
				urisToDisconnect.add(uri);
			}
		}
		for (URI uri : urisToDisconnect) {
			disconnect(uri);
		}
	}

	/**
	 * checks if the wrapper is already connected to the document at the given uri
	 *
	 * @noreference test only
	 */
	public boolean isConnectedTo(URI uri) {
		return connectedDocuments.containsKey(uri);
	}

	/**
	 * Starts and returns the language server, regardless of if it is initialized.
	 * If not in the UI Thread, will wait to return the initialized server.
	 *
	 */
	@Nullable
	protected LanguageServer getServer() {
		CompletableFuture<LanguageServer> languageServerFuture = getInitializedServer();
		if (Display.getCurrent() != null) { // UI Thread
			return context.languageServer;
		} else {
			return languageServerFuture.join();
		}
	}

	/**
	 * Starts the language server and returns a CompletableFuture waiting for the
	 * server to be initialized and up-to-date (all related pending document changes
	 * notifications are sent).
	 * <p>If done in the UI thread, a job will be created
	 * displaying that the server is being initialized</p>
	 */
	protected CompletableFuture<LanguageServer> getInitializedServer() {
		start();

		final CompletableFuture<@Nullable Void> currentInitializeFuture = initializeFuture;
		if (currentInitializeFuture != null && !currentInitializeFuture.isDone()) {
			return currentInitializeFuture.thenApply(r -> castNonNull(context.languageServer));
		}
		return CompletableFuture.completedFuture(context.languageServer);
	}

	/**
	 * Sends a notification to the wrapped language server
	 *
	 * @param fn
	 *            LS notification to send
	 */
	public void sendNotification(Consumer<LanguageServer> fn) {
		// Enqueues a notification on the dispatch thread associated with the wrapped language server. This
		// ensures the interleaving of document updates and other requests in the UI is mirrored in the
		// order in which they get dispatched to the server
		getInitializedServer().thenAcceptAsync(fn, this.dispatcher);
	}

	/**
	 * Runs a request on the language server
	 *
	 * @param <T> LS response type
	 * @param fn Code block that will be supplied the LS in a state where it is guaranteed to have been initialized.
	 * This should usually be simply invoking a method of LSP4E; more complex work
	 * like result transformation should be avoided here, because
	 * <ul>
	 * <li>LSP4E will cancel those futures when necessary, and the cancellation is expected to
	 * also cancel the LSP request; so this method makes LSP4E support proper cancellation only when
	 * the future here originates from LSP4J API (or transitively cancels the related future from LSP4J
	 * API)
	 * <li>This work will run on the Language Server dispatcher thread; so extraneous work will block the
	 * thread for other work, like other pending LSP requests</li>
	 * </ul>
	 *
	 * @return Async result
	 */
	public <@Nullable T> CompletableFuture<T> execute(Function<LanguageServer, ? extends CompletableFuture<T>> fn) {
		// Send the request on the dispatch thread
		CompletableFuture<T> lsRequest = executeImpl(fn);
		// then additionally make sure the response is delivered on a thread from the default ForkJoinPool.
		// This makes sure the user can't chain on an arbitrary
		// long-running block of code that would tie up the server response listener and prevent any more
		// inbound messages being read
		CompletableFuture<T> future = lsRequest.thenApplyAsync(Function.identity());
		// and ensure cancellation of the returned future cancels the LS request (send cancel event via
		// LSP4J)
		future.exceptionally(t -> {
			if (t instanceof CancellationException) {
				lsRequest.cancel(true);
			}
			return null;
		});
		return future;
	}

	/**
	 * Runs a request on the language server. Internal hook for the LSPexecutor implementations
	 *
	 * @param <T> LS response type
	 * @param fn LSP method to invoke.
	 * This should usually be simply invoking a method of LSP4E; more complex work
	 * like result transformation should be avoided here, because
	 * <ul>
	 * <li>LSP4E will cancel those futures when necessary, and the cancellation is expected to
	 * also cancel the LSP request; so this method makes LSP4E support proper cancellation only when
	 * the future here originates from LSP4J API (or transitively cancels the related future from LSP4J
	 * API)
	 * <li>This work will run on the Language Server dispatcher thread; so extraneous work will block the
	 * thread for other work, like other pending LSP requests</li>
	 * </ul>
	 * @return Async result
	 */
	<@Nullable T> CompletableFuture<T> executeImpl(Function<LanguageServer, ? extends CompletableFuture<T>> fn) {
		// Run the supplied function, ensuring that it is enqueued on the dispatch thread associated with the
		// wrapped language server, and is thus guaranteed to be seen in the correct order with respect
		// to e.g. previous document changes
		//
		// Note this doesn't get the .thenApplyAsync(Function.identity()) chained on additionally, unlike
		// the public-facing version of this method, because we trust the LSPExecutor implementations to
		// make sure the server response thread doesn't get blocked by any further work
		final var request = new AtomicReference<@Nullable CompletableFuture<T>>();
		Function<LanguageServer, CompletableFuture<T>> cancelWrapper = ls -> {
			CompletableFuture<T> res = fn.apply(ls);
			request.set(res);
			return res;
		};
		CompletableFuture<T> res = getInitializedServer().thenComposeAsync(cancelWrapper, this.dispatcher);
		res.exceptionally(e -> {
			if (e instanceof CancellationException) {
				CompletableFuture<T> stage = request.get();
				if (stage != null) {
					stage.cancel(false);
				}
			}
			return null;
		});
		return res;
	}

	/**
	 * @return a {@link CompletableFuture} that provides the {@link InitializeResult}.
	 * <p>
	 * The {@link InitializeResult} will be {@code null} if the server shuts down
	 * immediately after initialization or if it fails to start.
	 */
	public CompletableFuture<@Nullable InitializeResult> getInitializeResultAsync() {
		return getInitializedServer().thenCompose(ls -> CompletableFuture.completedFuture(this.initializeResult));
	}

	/**
	 * <b>IMPORTANT:</b> If the server isn't yet initialized this method will be
	 * blocking for up to 10 seconds!
	 *
	 * @return the server capabilities assuming every dynamic capability registration applies (the
	 *         union view), or null if initialization job didn't complete
	 */
	public @Nullable ServerCapabilities getServerCapabilities() {
		return getServerCapabilities(null);
	}

	/**
	 * <b>IMPORTANT:</b> If the server isn't yet initialized this method will be
	 * blocking for up to 10 seconds!
	 *
	 * @param uri the URI of the document the capabilities are queried for: dynamic capability
	 *            registrations only contribute where their {@code documentSelector} matches it.
	 *            {@code null} yields the union view in which every registration applies.
	 * @return the effective server capabilities for the given document, or null if initialization
	 *         job didn't complete
	 */
	public @Nullable ServerCapabilities getServerCapabilities(@Nullable URI uri) {
		try {
			getInitializedServer().get(10, TimeUnit.SECONDS);
		} catch (TimeoutException e) {
			LanguageServerPlugin.logError("LanguageServer not initialized within 10s", e); //$NON-NLS-1$
		} catch (ExecutionException | CancellationException e) {
			if (!CancellationUtil.isRequestCancelledException(e)) { // do not report error if the server has cancelled the request
				LanguageServerPlugin.logError(e);
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			LanguageServerPlugin.logError(e);
		}

		return registrationManager.getCapabilities(uri);
	}

	/**
	 * @return a {@link CompletableFuture} that provides the {@link ServerCapabilities}, assuming
	 * every dynamic capability registration applies (the union view).
	 * <p>
	 * The {@link ServerCapabilities} will be {@code null} if the server shuts down
	 * immediately after initialization or if it fails to start.
	 */
	public CompletableFuture<@Nullable ServerCapabilities> getServerCapabilitiesAsync() {
		return getServerCapabilitiesAsync(null);
	}

	/**
	 * @param uri the URI of the document the capabilities are queried for: dynamic capability
	 *            registrations only contribute where their {@code documentSelector} matches it.
	 *            {@code null} yields the union view in which every registration applies.
	 * @return a {@link CompletableFuture} that provides the effective {@link ServerCapabilities}
	 * for the given document.
	 * <p>
	 * The {@link ServerCapabilities} will be {@code null} if the server shuts down
	 * immediately after initialization or if it fails to start.
	 */
	public CompletableFuture<@Nullable ServerCapabilities> getServerCapabilitiesAsync(@Nullable URI uri) {
		return getInitializedServer().thenCompose(ls -> CompletableFuture.completedFuture(registrationManager.getCapabilities(uri)));
	}

	/**
	 * @param uri         the URI of the document the registrations are queried for: only registrations
	 *                    whose {@code documentSelector} matches it are returned. {@code null} returns all.
	 * @param method      the LSP method, e.g. {@code textDocument/diagnostic}
	 * @param optionsType the LSP4J type of the method's registration options
	 * @return the options the method is registered with: the static ones from the {@code initialize}
	 *         result followed by those of the live dynamic registrations, in registration order. Unlike
	 *         the effective {@link ServerCapabilities}, which only reflect the most recent registration of
	 *         a method, this gives access to all of them. Only supported for {@code textDocument/diagnostic}.
	 */
	public <T> List<T> getRegistrationOptions(@Nullable URI uri, String method, Class<T> optionsType) {
		return registrationManager.getRegistrationOptions(uri, method, optionsType);
	}

	public CompletableFuture<@Nullable ServerInfo> getServerInfoAsync() {
		return getInitializedServer().thenApply(ls -> this.serverInfo);
	}

	/**
	 * @return The language ID that this wrapper is dealing with if defined in the
	 *         content type mapping for the language server
	 */
	public @Nullable String getLanguageId(IContentType[] contentTypes) {
		for (IContentType contentType : contentTypes) {
			String languageId = serverDefinition.languageIdMappings.get(contentType);
			if (languageId != null) {
				return languageId;
			}
		}
		return null;
	}

	/**
	 * Returns the LSP language id of the document at the given URI for this server: for a connected
	 * document the id that was sent in {@code textDocument/didOpen}, otherwise the id that would be
	 * sent if the document were opened. Used to match the {@code documentSelector}s of dynamic
	 * capability registrations, which must agree with what the server was told at {@code didOpen}.
	 * <p>
	 * Answers for unconnected documents are served read-through from {@link #languageIdsByUri}, so
	 * repeated capability queries do not repeat the content-type lookup.
	 */
	String getLanguageId(URI uri) {
		synchronized (connectedDocuments) {
			DocumentContentSynchronizer synchronizer = connectedDocuments.get(uri);
			if (synchronizer != null) {
				return synchronizer.getLanguageId();
			}
		}
		return castNonNull(languageIdsByUri.computeIfAbsent(uri, u -> computeLanguageIdImpl(u, null)));
	}

	/**
	 * Computes the LSP language id to send in {@code textDocument/didOpen} for the given document:
	 * the {@code languageId} declared in this server's content-type mappings if any, otherwise the
	 * file extension, falling back to the last segment of the URI.
	 * <p>
	 * Deliberately not served from {@link #languageIdsByUri}: with the document in hand, content-type
	 * detection is content-based and thus more authoritative than a cached name-based answer from an
	 * earlier {@link #getLanguageId(URI)} call, so this always computes and overwrites the cache —
	 * keeping post-disconnect queries consistent with what {@code didOpen} last sent.
	 */
	String computeLanguageId(URI uri, IDocument document) {
		String languageId = computeLanguageIdImpl(uri, document);
		languageIdsByUri.put(uri, languageId);
		return languageId;
	}

	private String computeLanguageIdImpl(URI uri, @Nullable IDocument document) {
		List<IContentType> contentTypes = document != null //
				? LSPEclipseUtils.getDocumentContentTypes(document)
				: getContentTypes(uri);
		String languageId = getLanguageId(contentTypes.toArray(IContentType[]::new));
		String uriPath = uri.getPath();
		if (languageId == null && uriPath != null) {
			IPath path = Path.fromPortableString(uriPath);
			languageId = path.getFileExtension();
			if (languageId == null) {
				languageId = path.lastSegment();
			}
		}
		if (languageId == null && !uri.getSchemeSpecificPart().isEmpty()) {
			String part = uri.getSchemeSpecificPart();
			int lastSeparatorIndex = Math.max(part.lastIndexOf('.'), part.lastIndexOf('/'));
			languageId = part.substring(lastSeparatorIndex + 1);
		}
		if (languageId == null) {
			String uriString = uri.toString();
			int lastSeparatorIndex = Math.max(uriString.lastIndexOf('.'), uriString.lastIndexOf('/'));
			languageId = uriString.substring(lastSeparatorIndex + 1);
		}
		return languageId;
	}

	/**
	 * Resolves content types for a not-yet-connected document by file name only. Deliberately no
	 * content-based detection: this runs on capability-query threads (possibly the UI thread) and
	 * under the registration monitor, where reading file contents is not acceptable. The resulting
	 * language id is a best-effort answer for pre-connection selector matching; the authoritative,
	 * content-based id is computed when the document is opened and overwrites the cache (see
	 * {@link #computeLanguageId(URI, IDocument)}).
	 */
	private static List<IContentType> getContentTypes(URI uri) {
		String fileName = LSPEclipseUtils.getFileName(uri);
		if (fileName != null) {
			return List.of(Platform.getContentTypeManager().findContentTypesFor(fileName));
		}
		return List.of();
	}

	/**
	 * Applies the dynamic capability registrations sent by the server via
	 * {@code client/registerCapability}. See {@link DynamicRegistrationManager} for the
	 * capability-recomputation model and its limitations.
	 */
	public void registerCapability(RegistrationParams params) {
		registrationManager.registerCapability(params);
	}

	public void unregisterCapability(UnregistrationParams params) {
		registrationManager.unregisterCapability(params);
	}

	/**
	 * Applies the side effects of a change to the effective server capabilities: (de)activates
	 * the watched-files listener and starts watching projects if workspace folders have become
	 * supported.
	 */
	private void capabilitiesChanged(final @Nullable ServerCapabilities oldCapabilities,
			final ServerCapabilities newCapabilities) {
		if (registrationManager.getFileSystemWatcherManager().hasFilePatterns()) {
			enableWatchedFiles();
		} else {
			disableWatchedFiles();
		}
		final boolean supportedWorkspaceFoldersBefore = initiallySupportsWorkspaceFolders
				|| supportsWorkspaceFolders(oldCapabilities);
		if (!supportedWorkspaceFoldersBefore && supportsWorkspaceFolders(newCapabilities)) {
			watchProjects();
		}
	}

	synchronized void disableWatchedFiles() {
		if (!registrationManager.getFileSystemWatcherManager().hasFilePatterns()) {
			ResourcesPlugin.getWorkspace().removeResourceChangeListener(watchedFilesListener);
		}
	}

	synchronized void enableWatchedFiles() {
		if (registrationManager.getFileSystemWatcherManager().hasFilePatterns()) {
			ResourcesPlugin.getWorkspace().addResourceChangeListener(watchedFilesListener, IResourceChangeEvent.POST_CHANGE);
		}
	}

	/**
	 * return the TextDocument version, suitable to build a TextDocumentIndentifier
	 */
	public int getTextDocumentVersion(URI uri) {
		DocumentContentSynchronizer documentContentSynchronizer = connectedDocuments.get(uri);
		if (documentContentSynchronizer != null) {
			return documentContentSynchronizer.getVersion();
		}
		return -1;
	}

	@Override
	public String toString() {
		final var ph = getProcessHandle();
		return getClass().getSimpleName() + '@' + Integer.toHexString(System.identityHashCode(this)) //
				+ " [serverId=" + serverDefinition.id //$NON-NLS-1$
				+ ", initialPath=" + initialPath //$NON-NLS-1$
				+ ", initialProject=" + initialProject //$NON-NLS-1$
				+ ", isActive=" + isActive() //$NON-NLS-1$
				+ ", pid=" + (ph == null ? null : ph.pid()) //$NON-NLS-1$
				+ ']';
	}

	/**
	 * Resource listener that translates Eclipse resource events into LSP workspace folder events
	 * and dispatches them if the language server is still active
	 */
	private final class WorkspaceFolderListener implements IResourceChangeListener {
		@Override
		public void resourceChanged(IResourceChangeEvent event) {
			WorkspaceFoldersChangeEvent workspaceFolderEvent = toWorkspaceFolderEvent(event);
			if (workspaceFolderEvent == null
					|| (workspaceFolderEvent.getAdded().isEmpty() && workspaceFolderEvent.getRemoved().isEmpty())) {
				return;
			}
			// If shutting down, language server will be set to null, so ignore the event
			final LanguageServer currentServer = context.languageServer;
			if (currentServer != null) {
				currentServer.getWorkspaceService()
						.didChangeWorkspaceFolders(new DidChangeWorkspaceFoldersParams(workspaceFolderEvent));
			}
		}

		private @Nullable WorkspaceFoldersChangeEvent toWorkspaceFolderEvent(IResourceChangeEvent e) {
			if (!isPostChangeEvent(e) && !isPreDeletEvent(e) && !isPreCloseEvent(e)) {
				return null;
			}

			// If a project delete then the delta is null, but we get the project in the top-level resource
			final var wsFolderEvent = new WorkspaceFoldersChangeEvent();
			if (isPreDeletEvent(e) || isPreCloseEvent(e)) {
				final IResource resource = e.getResource();
				if (resource instanceof IProject project) {
					wsFolderEvent.getRemoved().add(LSPEclipseUtils.toWorkspaceFolder(project));
					return wsFolderEvent;
				} else {
					return null;
				}
			}

			// Use the visitor implementation to extract the low-level detail from delta
			var relevantFolders = getRelevantWorkspaceFolders();
			try {
				e.getDelta().accept(delta -> {
					if (delta.getResource() instanceof IProject project) {
						final WorkspaceFolder wsFolder = LSPEclipseUtils.toWorkspaceFolder(project);
						if (relevantFolders.contains(wsFolder)
								&& (isAddEvent(delta) || isProjectOpenCloseEvent(delta))
								&& project.isAccessible()
								&& isValid(wsFolder)) {
							wsFolderEvent.getAdded().add(wsFolder);
						} else if ((isRemoveEvent(delta)|| isProjectOpenCloseEvent(delta))
										&& !project.isAccessible()
										&& isValid(wsFolder)) {
							wsFolderEvent.getRemoved().add(wsFolder);
						}
						// relocated projects are handled by ProjectRelocationListener
					}
					return delta.getResource().getType() == IResource.ROOT;
				});
			} catch (CoreException ex) {
				LanguageServerPlugin.logError(ex);
			}
			if (wsFolderEvent.getAdded().isEmpty() && wsFolderEvent.getRemoved().isEmpty()) {
				return null;
			}
			return wsFolderEvent;
		}

		/**
		 *
		 * @return True if this event is being fired after a change (e.g. a project open/close)
		 */
		private boolean isPostChangeEvent(IResourceChangeEvent e) {
			return e.getType() == IResourceChangeEvent.POST_CHANGE;
		}

		/**
		 *
		 * @return True if this event is being fired prior to a project resource being deleted
		 */
		private boolean isPreDeletEvent(IResourceChangeEvent e) {
			return e.getType() == IResourceChangeEvent.PRE_DELETE;
		}

		/**
		 *
		 * @return True if this event is being fired prior to a project being closed
		 */
		private boolean isPreCloseEvent(IResourceChangeEvent e) {
			return e.getType() == IResourceChangeEvent.PRE_CLOSE;
		}

		/**
		 *
		 * @return True if this delta corresponds to a project resource being added
		 */
		private boolean isAddEvent(IResourceDelta delta) {
			return delta.getKind() == IResourceDelta.ADDED;
		}

		/**
		 *
		 * @return True if this delta corresponds to a project resource being removed
		 */
		private boolean isRemoveEvent(IResourceDelta delta) {
			return delta.getKind() == IResourceDelta.REMOVED;
		}

		/**
		 * Decode the bitmask + enum to work out if this is a project open event
		 *
		 * @param delta
		 * @return True if it is a project open event
		 */
		private boolean isProjectOpenCloseEvent(IResourceDelta delta) {
			return delta.getKind() == IResourceDelta.CHANGED
					&& (delta.getFlags() & IResourceDelta.OPEN) == IResourceDelta.OPEN;
		}

		/**
		 *
		 * @return True if this workspace folder is non-null and has non-empty content
		 */
		private boolean isValid(@Nullable WorkspaceFolder wsFolder) {
			return wsFolder != null && wsFolder.getUri() != null && !wsFolder.getUri().isEmpty();
		}

	}

	/**
	 * Detects projects whose location changed while the project itself stayed the same, e.g. because it was
	 * switched to another Git worktree, and announces the new location to the language server.
	 */
	private final class ProjectRelocationListener implements IResourceChangeListener {

		private record ProjectLocation(URI uri, WorkspaceFolder folder) {
		}

		private final Map<IProject, ProjectLocation> knownLocations = new ConcurrentHashMap<>();

		// relocations are handled in order, so that a quick sequence of them reaches the server as it happened
		private CompletableFuture<@Nullable Void> pendingRelocations = CompletableFuture.completedFuture(null);

		void install() {
			knownLocations.clear();
			for (final IProject project : ResourcesPlugin.getWorkspace().getRoot().getProjects()) {
				updateLocation(project);
			}
			ResourcesPlugin.getWorkspace().addResourceChangeListener(this, IResourceChangeEvent.POST_CHANGE);
		}

		@Override
		public void resourceChanged(final IResourceChangeEvent event) {
			final IResourceDelta rootDelta = event.getDelta();
			if (rootDelta == null) {
				return;
			}
			final var relocated = new HashMap<IProject, Relocation>();
			for (final IResourceDelta delta : rootDelta.getAffectedChildren()) {
				if (delta.getResource() instanceof IProject project) {
					final Relocation relocation = updateLocation(project);
					if (relocation != null) {
						relocated.put(project, relocation);
					}
				}
			}
			if (!relocated.isEmpty()) {
				synchronized (this) {
					pendingRelocations = pendingRelocations.thenRunAsync(() -> projectsRelocated(relocated)).exceptionally(ex -> {
						LanguageServerPlugin.logError(ex);
						return null;
					});
				}
			}
		}

		/** @return the old and new workspace folder of the project if its location changed, {@code null} otherwise */
		private @Nullable Relocation updateLocation(final IProject project) {
			final URI uri = project.getLocationURI();
			if (uri == null) {
				knownLocations.remove(project);
				return null;
			}
			final ProjectLocation known = knownLocations.get(project);
			if (known != null && known.uri().equals(uri)) {
				return null;
			}
			final WorkspaceFolder folder = LSPEclipseUtils.toWorkspaceFolder(project);
			knownLocations.put(project, new ProjectLocation(uri, folder));
			return known != null ? new Relocation(known.folder(), folder) : null;
		}
	}

	private record Relocation(WorkspaceFolder oldFolder, WorkspaceFolder newFolder) {
	}

	private void projectsRelocated(final Map<IProject, Relocation> relocations) {
		final LanguageServer currentServer = context.languageServer;
		if (currentServer == null || !isActive()) {
			return;
		}
		if (supportsWorkspaceFolderCapability()) {
			final var relevantFolders = getRelevantWorkspaceFolders();
			final var event = new WorkspaceFoldersChangeEvent();
			relocations.forEach((project, relocation) -> {
				// closed or excluded projects were not announced, so there is nothing to replace
				if (project.isAccessible() && relevantFolders.contains(LSPEclipseUtils.toWorkspaceFolder(project))) {
					if (isValidFolder(relocation.oldFolder())) {
						event.getRemoved().add(relocation.oldFolder());
					}
					if (isValidFolder(relocation.newFolder())) {
						event.getAdded().add(relocation.newFolder());
					}
				}
			});
			if (!event.getAdded().isEmpty() || !event.getRemoved().isEmpty()) {
				currentServer.getWorkspaceService().didChangeWorkspaceFolders(new DidChangeWorkspaceFoldersParams(event));
			}
		} else if (initialProject != null && relocations.containsKey(initialProject)) {
			// the root URI can only be changed by initializing the server again
			restart();
			return;
		}
		reconnectRelocatedDocuments(relocations.keySet());
	}

	private static boolean isValidFolder(final WorkspaceFolder folder) {
		return folder.getUri() != null && !folder.getUri().isEmpty();
	}

	/** Closes the connected documents of the given projects under their old URI and opens them under the current one. */
	private void reconnectRelocatedDocuments(final Set<IProject> projects) {
		final var relocated = new HashMap<URI, DocumentContentSynchronizer>();
		synchronized (connectedDocuments) {
			for (final var entry : List.copyOf(connectedDocuments.entrySet())) {
				final IDocument document = entry.getValue().getDocument();
				final IFile file = LSPEclipseUtils.getFile(document);
				final URI newUri = LSPEclipseUtils.toUri(document);
				if (file != null && projects.contains(file.getProject()) && newUri != null
						&& !newUri.equals(entry.getKey())) {
					connectedDocuments.remove(entry.getKey());
					relocated.put(newUri, entry.getValue());
				}
			}
		}
		if (relocated.isEmpty()) {
			return;
		}
		// not using disconnect(URI): it would release the file buffer and stop a server left without documents
		relocated.values().forEach(synchronizer -> {
			synchronizer.getDocument().removePrenotifiedDocumentListener(synchronizer);
			synchronizer.documentClosed();
		});
		// sent through the dispatcher so that every didClose precedes the didOpen notifications
		sendNotification(ls -> {
			// connect() would start a server that was stopped in the meantime
			if (isActive()) {
				relocated.forEach((uri, synchronizer) -> connect(uri, synchronizer.getDocument()));
			}
		});
	}

	/**
	 * Resource listener that translates Eclipse resource change events into LSP
	 * file watch events and dispatches them if the language server is still active
	 */
	private final class WatchedFilesListener implements IResourceChangeListener {

		private record WatchedFileChange(URI uri, FileChangeType changeType) {
		}

		@Override
		public void resourceChanged(final IResourceChangeEvent event) {
			// Fast-path: if no watchers are registered, skip work entirely
			if (!registrationManager.getFileSystemWatcherManager().hasFilePatterns())
				return;

			final List<WatchedFileChange> changes = collectChanges(event);
			if (changes.isEmpty())
				return;

			final LanguageServer currentServer = context.languageServer;
			if (currentServer == null)
				return;

			if (dispatcher.isShutdown()) {
				return;
			}

			// Offload potentially expensive glob matching and notification dispatching
			// to the language-server dispatcher thread to avoid blocking the workspace
			// resource change thread.
			dispatcher.execute(() -> {
				final LanguageServer serverInContext = context.languageServer;
				if (serverInContext == null || serverInContext != currentServer)
					return;

				final var fileEvents = new ArrayList<FileEvent>();
				for (final WatchedFileChange change : changes) {
					final int watchKind = toWatchKind(change.changeType());
					if (!registrationManager.getFileSystemWatcherManager().isMatchFilePattern(change.uri(), watchKind)) {
						continue;
					}
					final var fileEvent = new FileEvent();
					fileEvent.setUri(change.uri().toASCIIString());
					fileEvent.setType(change.changeType());
					fileEvents.add(fileEvent);
				}
				if (fileEvents.isEmpty())
					return;
				serverInContext.getWorkspaceService()
						.didChangeWatchedFiles(new DidChangeWatchedFilesParams(fileEvents));
			});
		}

		private List<WatchedFileChange> collectChanges(final IResourceChangeEvent event) {
			if (event.getType() != IResourceChangeEvent.POST_CHANGE || event.getDelta() == null)
				return List.of();

			final var relevantFolders = getRelevantWorkspaceFolders();
			final var changes = new ArrayList<WatchedFileChange>();
			try {
				event.getDelta().accept(delta -> {
					final IResource resource = delta.getResource();
					if (resource.getType() == IResource.ROOT)
						return true;
					if (resource.getType() != IResource.FILE)
						return true;
					if (!(resource instanceof IFile file))
						return false;

					final WorkspaceFolder wsFolder = LSPEclipseUtils.toWorkspaceFolder(file.getProject());
					if (!relevantFolders.contains(wsFolder))
						return false;

					final FileChangeType changeType = getFileChangeType(delta);
					if (changeType == null)
						return false;

					final URI uri = LSPEclipseUtils.toUri(file);
					if (uri == null)
						return false;

					changes.add(new WatchedFileChange(uri, changeType));

					return false;
				});
			} catch (final CoreException ex) {
				LanguageServerPlugin.logError(ex);
			}
			return changes;
		}

		private int toWatchKind(FileChangeType changeType) {
			return switch (changeType) {
			case Created -> WatchKind.Create;
			case Changed -> WatchKind.Change;
			case Deleted -> WatchKind.Delete;
			default -> WatchKind.Create;
			};
		}

		private @Nullable FileChangeType getFileChangeType(final IResourceDelta delta) {
			return switch (delta.getKind()) {
			case IResourceDelta.ADDED -> FileChangeType.Created;
			case IResourceDelta.REMOVED -> FileChangeType.Deleted;
			case IResourceDelta.CHANGED -> {
				int flags = delta.getFlags();
				if ((flags & (IResourceDelta.CONTENT | IResourceDelta.REPLACED | IResourceDelta.MOVED_FROM
						| IResourceDelta.MOVED_TO)) != 0) {
					yield FileChangeType.Changed;
				}
				yield null;
			}
			default -> null;
			};
		}
	}

	/**
	 * Extracts the root cause message from a nested exception chain.
	 * This helps provide cleaner error messages in dialogs by avoiding
	 * the display of exception class names and nested wrapping.
	 */
	private static String getRootCauseMessage(Throwable throwable) {
		Throwable cause = throwable;
		while (cause != null && cause.getCause() != null && cause.getCause() != cause) {
			cause = cause.getCause();
		}
		if (cause == null) {
			return getThrowableMessage(throwable);
		}
		String message = cause.getMessage();
		return message != null ? message : getThrowableMessage(throwable);
	}

	private static String getThrowableMessage(Throwable throwable) {
		String message = throwable.getMessage();
		return message != null ? message : "No exception message available: " + throwable.getClass().getSimpleName(); //$NON-NLS-1$
	}

	// Fallback workspace listener to catch resource-level events for files that are
	// not backed by file buffers
	private final IResourceChangeListener resourceFallbackListener = new ResourceFallbackListener();

	// Allow disabling the workspace resource fallback per language server via a preference
	// Preference key: org.eclipse.lsp4e.resourceFallback.enabled (boolean). Default: false
	private final boolean resourceFallbackEnabled;

	/**
	 * Listener that translates workspace resource changes into LSP file-level
	 * events for files that are not backed by file buffers(Ex. Xtext Documents) and
	 * also handles disconnecting documents on file deletion/move/close events.
	 */
	private final class ResourceFallbackListener implements IResourceChangeListener {

		@Override
		public void resourceChanged(IResourceChangeEvent event) {
			// Handle PRE_DELETE / PRE_CLOSE that carry the resource directly
			handlePreChangeEvent(event);

			// For POST_CHANGE examine the delta for file-level removals/moves/replacements
			// and content changes
			handlePostChangeEvent(event);
		}

		private void handlePostChangeEvent(IResourceChangeEvent event) {
			if (event.getType() != IResourceChangeEvent.POST_CHANGE || event.getDelta() == null) {
				return;
			}
			try {
				event.getDelta().accept(delta -> {
					IResource r = delta.getResource();
					if (r.getType() != IResource.FILE) {
						return true; // continue visiting
					}

					// If a text file buffer exists for this file, skip resource fallback handling
					IFile file = (IFile) r;
					ITextFileBufferManager mgr = FileBuffers.getTextFileBufferManager();
					if (mgr != null && mgr.getTextFileBuffer(file.getFullPath(), LocationKind.IFILE) != null) {
						return false; // skip this file
					}

					int kind = delta.getKind();
					int flags = delta.getFlags();

					// Content change (save/replace) -> attempt to notify documentSaved
					if (kind != IResourceDelta.CHANGED || (flags & IResourceDelta.CONTENT) == 0) {
						return false; // in this visitor: stop visiting this subtree
					}

					URI uri = LSPEclipseUtils.toUri(file);
					if (uri == null) {
						return false; // skip this file if URI can't be determined
					}

					DocumentContentSynchronizer dcs;
					// Guard read to avoid concurrent-modification races with writers that
					// synchronize on connectedDocuments
					synchronized (connectedDocuments) {
						dcs = connectedDocuments.get(uri);
					}
					if (dcs == null) {
						return false;
					}
					// Mirror buffer.dirtyStateChanged(..., false) -> documentSaved
					final var identifier = LSPEclipseUtils.toTextDocumentIdentifier(uri);
					final var params = new DidSaveTextDocumentParams(identifier, dcs.getDocument().get());
					// send didSave notification via wrapper to keep ordering
					LanguageServerWrapper.this.sendNotification(ls -> ls.getTextDocumentService().didSave(params));

					// Moved/Removed/Replacement -> disconnect equivalent to
					// underlyingFileMoved/underlyingFileDeleted
					if (kind == IResourceDelta.REMOVED || (kind == IResourceDelta.CHANGED
							&& ((flags & IResourceDelta.MOVED_FROM) != 0 || (flags & IResourceDelta.MOVED_TO) != 0
									|| (flags & IResourceDelta.REPLACED) != 0))) {
						uri = LSPEclipseUtils.toUri(file);
						if (uri == null) {
							return false; // skip this file if URI can't be determined
						}
						boolean wasConnected;
						// Guard the connected check with the same lock used for mutations
						synchronized (connectedDocuments) {
							wasConnected = connectedDocuments.containsKey(uri);
						}
						if (wasConnected) {
							disconnectTextFileBuffer(uri);
							disconnect(uri);
						}
					}
					return false; // no need to recurse into children of a file
				});
			} catch (CoreException e) {
				LanguageServerPlugin.logError(e);
			}
		}

		private void handlePreChangeEvent(IResourceChangeEvent event) {
			if (event.getType() != IResourceChangeEvent.PRE_DELETE
					&& event.getType() != IResourceChangeEvent.PRE_CLOSE) {
				return;
			}
			IResource res = event.getResource();
			if (!(res instanceof IFile)) {
				return;
			}

			// If a file buffer exists for this file, let buffer listener handle it
			IFile file = (IFile) res;
			ITextFileBufferManager mgr = FileBuffers.getTextFileBufferManager();
			if (mgr != null && mgr.getTextFileBuffer(file.getFullPath(), LocationKind.IFILE) != null) {
				return;
			}

			URI uri = LSPEclipseUtils.toUri(file);
			if (uri == null) {
				return;
			}
			DocumentContentSynchronizer dcs;
			boolean wasConnected;
			// Read guarded by the same lock used elsewhere when mutating
			// connectedDocuments.
			synchronized (connectedDocuments) {
				dcs = connectedDocuments.get(uri);
				wasConnected = connectedDocuments.containsKey(uri);
			}
			if (dcs != null) {
				// Mirror buffer.stateChanging -> documentAboutToBeSaved
				dcs.documentAboutToBeSaved();
			}
			if (wasConnected) {
				disconnectTextFileBuffer(uri);
				disconnect(uri);
			}
		}
	}

	private boolean isNonBufferedFileListenerEnabled() {
		IPreferenceStore store = LanguageServerPlugin.getDefault().getPreferenceStore();
		return store.getBoolean("org.eclipse.lsp4e.resourceFallback.enabled"); //$NON-NLS-1$
	}

	public @Nullable LanguageClient getLanguageClient() {
		return this.languageClient;
	}

	public void setTrace(ServerTrace trace) {
		var server = context.languageServer;
		if(server == null) {
			return;
		}
		SetTraceParams params = new SetTraceParams(trace.name());
		server.setTrace(params);
	}
}
