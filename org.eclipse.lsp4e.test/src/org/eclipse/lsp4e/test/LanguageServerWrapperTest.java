/*******************************************************************************
 * Copyright (c) 2019 SAP SE and others.
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *  Markus Ofterdinger (SAP SE) - initial implementation
 *******************************************************************************/
package org.eclipse.lsp4e.test;

import static org.eclipse.lsp4e.test.utils.TestUtils.waitForAndAssertCondition;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.matchesPattern;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;

import org.eclipse.core.filebuffers.FileBuffers;
import org.eclipse.core.filebuffers.ITextFileBufferManager;
import org.eclipse.core.filebuffers.LocationKind;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.jdt.annotation.NonNull;
import org.eclipse.jface.text.IDocument;
import org.eclipse.lsp4e.LSPEclipseUtils;
import org.eclipse.lsp4e.LanguageServerState;
import org.eclipse.lsp4e.LanguageServerStateListener;
import org.eclipse.lsp4e.LanguageServerWrapper;
import org.eclipse.lsp4e.LanguageServiceAccessor;
import org.eclipse.lsp4e.operations.diagnostics.LSPDiagnosticsToMarkers;
import org.eclipse.lsp4e.test.utils.AbstractTestWithProject;
import org.eclipse.lsp4e.test.utils.TestUtils;
import org.eclipse.lsp4e.tests.mock.MockLanguageServer;
import org.eclipse.lsp4e.tests.mock.MockLanguageServerFactory;
import org.eclipse.lsp4e.tests.mock.OutputGate;
import org.eclipse.lsp4j.ConfigurationItem;
import org.eclipse.lsp4j.ConfigurationParams;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.DidOpenTextDocumentParams;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.PublishDiagnosticsParams;
import org.eclipse.lsp4j.Range;
import org.eclipse.ui.IEditorPart;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

public class LanguageServerWrapperTest extends AbstractTestWithProject {

	private IProject project2;
	private final List<LanguageServerStateListener> stateListeners = new ArrayList<>();

	@BeforeEach
	public void setUp() throws Exception {
		project2 = TestUtils.createProject("LanguageServerWrapperTestProject2" + System.currentTimeMillis());
	}

	@AfterEach
	public void removeStateListeners() {
		stateListeners.forEach(LanguageServerWrapper::removeStateListener);
	}

	@Test
	public void testConnect(MockLanguageServerFactory factory) throws Exception {
		factory.withCapabilities(MockLanguageServer::multiRootCapabilities);
		IFile testFile1 = TestUtils.createFile(project, "shouldUseExtension.lspt", "");
		IFile testFile2 = TestUtils.createFile(project2, "shouldUseExtension.lspt", "");

		IEditorPart editor1 = TestUtils.openEditor(testFile1);
		IEditorPart editor2 = TestUtils.openEditor(testFile2);

		@NonNull Collection<LanguageServerWrapper> wrappers = LanguageServiceAccessor.getLSWrappers(testFile1, request -> true);

		assertEquals(1, wrappers.size());

		LanguageServerWrapper wrapper = wrappers.iterator().next();
		waitForAndAssertCondition(2_000, wrapper::isActive);

		// e.g. LanguageServerWrapper@69fe8c75 [serverId=org.eclipse.lsp4e.test.server-with-multi-root-support, initialPath=null, initialProject=P/LanguageServerWrapperTest_testConnect_11691664858710, isActive=true]
		assertThat(wrapper.toString(), matchesPattern("LanguageServerWrapper@[0-9a-f]+ \\[serverId=org.eclipse.lsp4e.test.server, initialPath=null, initialProject=P\\/LanguageServerWrapperTest_testConnect_[0-9]+, isActive=true, pid=(null|[0-9])+\\]"));

		assertTrue(wrapper.isConnectedTo(testFile1.getLocationURI()));
		assertTrue(wrapper.isConnectedTo(testFile2.getLocationURI()));

		TestUtils.closeEditor(editor1, false);
		TestUtils.closeEditor(editor2, false);
	}

	@Test
	public void testStateFollowsStartAndStop() throws Exception {
		final List<String> transitions = recordTransitions();
		final LanguageServerWrapper wrapper = wrapperOf(TestUtils.createFile(project, "shouldUseExtension.lspt", ""));
		waitForAndAssertCondition(5_000, () -> wrapper.getState() == LanguageServerState.RUNNING);
		wrapper.stop();
		// a restart requested while the server is still shutting down overrides it: the pending shutdown no
		// longer reports STOPPED once it completes
		assertEquals(LanguageServerState.STOPPING, wrapper.getState());
		wrapper.start();
		waitForAndAssertCondition(5_000, () -> wrapper.getState() == LanguageServerState.RUNNING);

		waitForAndAssertCondition(5_000, () -> assertEquals(List.of("STOPPED->STARTING", "STARTING->RUNNING",
				"RUNNING->STOPPING", "STOPPING->STARTING", "STARTING->RUNNING"), transitions));
	}

	@Test
	public void testStateReachesStoppedThroughStopping() throws Exception {
		final List<String> transitions = recordTransitions();
		final LanguageServerWrapper wrapper = wrapperOf(TestUtils.createFile(project, "shouldUseExtension.lspt", ""));
		waitForAndAssertCondition(5_000, () -> wrapper.getState() == LanguageServerState.RUNNING);
		wrapper.stop();
		assertEquals(LanguageServerState.STOPPING, wrapper.getState());
		waitForAndAssertCondition(5_000, () -> wrapper.getState() == LanguageServerState.STOPPED);

		waitForAndAssertCondition(5_000, () -> assertEquals(
				List.of("STOPPED->STARTING", "STARTING->RUNNING", "RUNNING->STOPPING", "STOPPING->STOPPED"),
				transitions));
	}

	@Test
	public void testStateOfAFailedStartAndOfATermination(MockLanguageServerFactory factory) throws Exception {
		factory.withConfiguration((idx, server) -> {
			if (idx == 0) {
				throw new IllegalStateException("launch failed");
			}
		});
		final List<String> transitions = recordTransitions();
		final LanguageServerWrapper wrapper = wrapperOf(TestUtils.createFile(project, "shouldUseExtension.lspt", ""));
		waitForAndAssertCondition(5_000, () -> wrapper.getState() == LanguageServerState.FAILED);
		assertTrue(wrapper.startupFailed());

		wrapper.restart();
		waitForAndAssertCondition(5_000, () -> wrapper.getState() == LanguageServerState.RUNNING);

		// the server terminates without being stopped
		factory.getServer().exit();
		waitForAndAssertCondition(5_000, () -> wrapper.getState() == LanguageServerState.FAILED);
		assertFalse(wrapper.isActive());

		waitForAndAssertCondition(5_000, () -> assertEquals(List.of("STOPPED->STARTING", "STARTING->FAILED",
				"FAILED->STARTING", "STARTING->RUNNING", "RUNNING->FAILED"), transitions));
	}

	@Test
	public void testStopOfATerminatedServerDoesNotWaitForTheAnswerToShutdown(MockLanguageServerFactory factory)
			throws Exception {
		final LanguageServerWrapper wrapper = wrapperOf(TestUtils.createFile(project, "shouldUseExtension.lspt", ""));
		waitForAndAssertCondition(5_000, () -> wrapper.getState() == LanguageServerState.RUNNING);
		// the server terminates without being stopped
		factory.getServer().exit();
		waitForAndAssertCondition(5_000, () -> wrapper.getState() == LanguageServerState.FAILED);

		wrapper.stop();

		// waiting for the answer to shutdown would take its timeout of 5 seconds
		waitForAndAssertCondition(2_000, () -> wrapper.getState() == LanguageServerState.STOPPED);
	}

	@Test
	public void testAFailingStateListenerDoesNotKeepOthersFromBeingNotified() throws Exception {
		addStateListener((wrapper, oldState, newState) -> {
			throw new IllegalStateException("failing listener");
		});
		final List<String> transitions = recordTransitions();
		wrapperOf(TestUtils.createFile(project, "shouldUseExtension.lspt", ""));
		waitForAndAssertCondition(5_000,
				() -> assertEquals(List.of("STOPPED->STARTING", "STARTING->RUNNING"), transitions));
	}

	/**
	 * A server that does not read its input, as it waits for the client to read its own output, must not keep the
	 * client from reading that output (eclipse-lsp4e/lsp4e#1686).
	 */
	@Test
	public void testOutputOfTheServerIsReadWhileTheServerDoesNotReadItsInput(MockLanguageServerFactory factory)
			throws Exception {
		final IFile openedFile = TestUtils.createFile(project, "opened.lspt", "");
		final IFile connectedFile = TestUtils.createFile(project, "connected.lspt", "");
		final ITextFileBufferManager bufferManager = FileBuffers.getTextFileBufferManager();
		bufferManager.connect(openedFile.getFullPath(), LocationKind.IFILE, null);
		bufferManager.connect(connectedFile.getFullPath(), LocationKind.IFILE, null);
		final OutputGate gate = factory.clientOutputGate;
		final var firstDidOpen = new CompletableFuture<DidOpenTextDocumentParams>();
		factory.withConfiguration((idx, server) -> server.setDidOpenCallback(firstDidOpen));
		try {
			final LanguageServerWrapper wrapper = wrapperOf(openedFile);
			assertNotNull(wrapper.connectDocument(documentOf(openedFile)).get(5, TimeUnit.SECONDS));
			// connected once didOpen is sent, which the server reads later
			firstDidOpen.get(5, TimeUnit.SECONDS);
			final MockLanguageServer server = factory.getServer();
			final var didOpen = new CompletableFuture<DidOpenTextDocumentParams>();
			server.setDidOpenCallback(didOpen);

			gate.close();
			// the answer of the client cannot be written while the server does not read
			final CompletableFuture<List<Object>> configuration = server.getRemoteProxy()
					.configuration(new ConfigurationParams(List.of(new ConfigurationItem())));
			assertTrue(gate.awaitBlockedWrite(5, TimeUnit.SECONDS));
			// what the server sends then is read all the same
			server.getRemoteProxy().publishDiagnostics(new PublishDiagnosticsParams(openedFile.getLocationURI().toString(),
					List.of(new Diagnostic(new Range(new Position(0, 0), new Position(0, 0)), "read"))));
			waitForAndAssertCondition(5_000, () -> openedFile
					.findMarkers(LSPDiagnosticsToMarkers.LS_DIAGNOSTIC_MARKER_TYPE, true, IResource.DEPTH_ZERO).length == 1);
			// and a document is connected without waiting for the server to read its didOpen
			assertNotNull(wrapper.connectDocument(documentOf(connectedFile)).get(5, TimeUnit.SECONDS));
			assertFalse(didOpen.isDone());

			gate.open();
			assertEquals(LSPEclipseUtils.toUri(connectedFile).toString(),
					didOpen.get(5, TimeUnit.SECONDS).getTextDocument().getUri());
			configuration.get(5, TimeUnit.SECONDS);
		} finally {
			gate.open();
			bufferManager.disconnect(connectedFile.getFullPath(), LocationKind.IFILE, null);
			bufferManager.disconnect(openedFile.getFullPath(), LocationKind.IFILE, null);
		}
	}

	private static IDocument documentOf(IFile file) {
		final IDocument document = LSPEclipseUtils.getDocument(file);
		assertNotNull(document);
		return document;
	}

	private void addStateListener(LanguageServerStateListener listener) {
		stateListeners.add(listener);
		LanguageServerWrapper.addStateListener(listener);
	}

	/**
	 * Records the state transitions of the servers of the project of the test. Call it before the servers are looked
	 * up, as that starts them.
	 */
	private List<String> recordTransitions() {
		final var transitions = new CopyOnWriteArrayList<String>();
		addStateListener((wrapper, oldState, newState) -> {
			if (project.equals(wrapper.initialProject)) {
				transitions.add(oldState + "->" + newState);
			}
		});
		return transitions;
	}

	private static LanguageServerWrapper wrapperOf(IFile file) {
		final Collection<LanguageServerWrapper> wrappers = LanguageServiceAccessor.getLSWrappers(file, request -> true);
		assertEquals(1, wrappers.size());
		return wrappers.iterator().next();
	}

	/**
	 * Check if {@code isActive()} is correctly synchronized with  {@code stop()}
	 * @see <a href="https://github.com/eclipse-lsp4e/lsp4e/pull/688">GitHub Pull Request #688</a>
	 */
	@Test
	public void testStartStopAndActive(MockLanguageServerFactory factory) throws CoreException, AssertionError {
		factory.withCapabilities(MockLanguageServer::multiRootCapabilities);
		final int testCount= 100;

		IFile testFile1 = TestUtils.createFile(project, "shouldUseExtension.lspt", "");
		IEditorPart editor1 = TestUtils.openEditor(testFile1);
		@NonNull Collection<LanguageServerWrapper> wrappers = LanguageServiceAccessor.getLSWrappers(testFile1, request -> true);
		assertEquals(1, wrappers.size());
		LanguageServerWrapper wrapper = wrappers.iterator().next();

		final int startingActiveThreads= ForkJoinPool.commonPool().getActiveThreadCount();

		CompletableFuture<Void> startStop= CompletableFuture.runAsync(() -> {
			for (int i= 0; i < testCount - 1; i++) {
				wrapper.stop();
				wrapper.start();
			}
			wrapper.stop();
		});

		CompletableFuture<Void> testActive= CompletableFuture.runAsync(() -> {
			while (!startStop.isDone()) {
				wrapper.isActive();
			}
		});

		try {
			startStop.get(30, TimeUnit.SECONDS);

			try {
				testActive.get(1, TimeUnit.SECONDS);
			} catch (Exception e) {
				throw new AssertionError("testActive terminated with exception");
			}

		} catch (Exception e) {
			throw new AssertionError("test job terminated with exception");
			//TODO improve diagnostics: check for timeout

		} finally {
			TestUtils.closeEditor(editor1, false);
		}

		// Give the various futures created time to execute. ForkJoinPool.commonPool.awaitQuiescence does not
		// work here - other tests may not have cleaned up correctly.
		long timeOut= System.currentTimeMillis() + 60_000;
		do {
			try {
				Thread.sleep(1_000);
			} catch (InterruptedException e) {
				//ignore
			}
		} while (ForkJoinPool.commonPool().getActiveThreadCount() > startingActiveThreads && System.currentTimeMillis() < timeOut);

		if (ForkJoinPool.commonPool().getActiveThreadCount() > startingActiveThreads)
			throw new AssertionError("timeout waiting for ForkJoinPool.commonPool to go quiet");

		// stop() closes the connection in a task of ForkJoinPool.commonPool. A task in
		// the queue is not an active thread, so the pool can be quiet before all
		// connections are closed: wait for the last ones.
		waitForAndAssertCondition(10_000, () -> assertEquals(factory.connectionProviderStartCounter.get(),
				factory.connectionProviderStopCounter.get()));
	}

	/**
	 * A restart while the server is still being launched must stop that launch, so that its failure does not
	 * shut down the server started by the restart.
	 */
	@Test
	public void testRestartWhileStartingIsNotUndoneByFailureOfThatStart(MockLanguageServerFactory factory)
			throws Exception {
		final var starting = new CountDownLatch(1);
		final var failStarting = new CountDownLatch(1);
		factory.withConfiguration((idx, server) -> {
			if (idx == 1) {
				// the launch that the restart is called during, which fails once the restart is done
				starting.countDown();
				try {
					failStarting.await(10, TimeUnit.SECONDS);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
				throw new IllegalStateException("launch failed");
			}
		});
		IFile testFile = TestUtils.createFile(project, "shouldUseExtension.lspt", "");
		IEditorPart editor = TestUtils.openEditor(testFile);
		final Collection<LanguageServerWrapper> wrappers = LanguageServiceAccessor.getLSWrappers(testFile,
				request -> true);
		assertEquals(1, wrappers.size());
		final LanguageServerWrapper wrapper = wrappers.iterator().next();
		try {
			waitForAndAssertCondition(5_000, wrapper::isActive);

			wrapper.stop();
			wrapper.start();
			assertTrue(starting.await(5, TimeUnit.SECONDS));
			wrapper.restart();
			failStarting.countDown();

			waitForAndAssertCondition(5_000, wrapper::isActive);
			// the failure of the launch before comes too late to undo anything
			assertFalse(TestUtils.waitForCondition(2_000, () -> !wrapper.isActive() || wrapper.startupFailed()));
			waitForAndAssertCondition(5_000, () -> factory.connectionProviderStartCounter.get()
					- factory.connectionProviderStopCounter.get() == 1);
		} finally {
			failStarting.countDown();
			TestUtils.closeEditor(editor, false);
			// nothing is left running for the tests after
			wrapper.stop();
			waitForAndAssertCondition(5_000, () -> factory.connectionProviderStartCounter
					.get() == factory.connectionProviderStopCounter.get());
		}
	}

}
