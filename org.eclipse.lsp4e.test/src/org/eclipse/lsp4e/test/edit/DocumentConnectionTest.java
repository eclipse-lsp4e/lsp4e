/*******************************************************************************
 * Copyright (c) 2026 vogella GmbH and others.
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package org.eclipse.lsp4e.test.edit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;

import org.eclipse.core.filebuffers.FileBuffers;
import org.eclipse.core.filebuffers.ITextFileBufferManager;
import org.eclipse.core.filebuffers.LocationKind;
import org.eclipse.core.resources.IFile;
import org.eclipse.lsp4e.LSPEclipseUtils;
import org.eclipse.lsp4e.test.utils.AbstractTestWithProject;
import org.eclipse.lsp4e.test.utils.TestUtils;
import org.eclipse.lsp4e.ui.UI;
import org.eclipse.lsp4e.tests.mock.MockLanguageServerFactory;
import org.eclipse.lsp4j.DidOpenTextDocumentParams;
import org.eclipse.lsp4j.ServerCapabilities;
import org.eclipse.lsp4j.TextDocumentSyncKind;
import org.eclipse.ui.ide.IDE;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests which documents are connected to language servers without any feature sending a request.
 */
public class DocumentConnectionTest extends AbstractTestWithProject {

	@Test
	public void testFileBufferWithoutEditorDoesNotStartServer(MockLanguageServerFactory factory) throws Exception {
		IFile testFile = TestUtils.createUniqueTestFile(project, "");
		ITextFileBufferManager manager = FileBuffers.getTextFileBufferManager();
		manager.connect(testFile.getFullPath(), LocationKind.IFILE, null);
		try {
			assertFalse(TestUtils.waitForCondition(2_000, () -> factory.getServerCount() > 0),
					"Language server was started for a document not shown in an editor");
		} finally {
			manager.disconnect(testFile.getFullPath(), LocationKind.IFILE, null);
		}
	}

	@Test
	public void testEditorConnectsServerWithoutCapabilities(MockLanguageServerFactory factory) throws Exception {
		final var didOpen = new CompletableFuture<DidOpenTextDocumentParams>();
		factory.withCapabilities(() -> {
			final var capabilities = new ServerCapabilities();
			capabilities.setTextDocumentSync(TextDocumentSyncKind.Full);
			return capabilities;
		});
		factory.withConfiguration((idx, server) -> server.setDidOpenCallback(didOpen));
		IFile testFile = TestUtils.createUniqueTestFile(project, "");

		TestUtils.openEditor(testFile);

		TestUtils.waitForAndAssertCondition(5_000, didOpen::isDone);
		assertEquals(LSPEclipseUtils.toUri(testFile).toString(), didOpen.get().getTextDocument().getUri());
	}

	@Test
	public void testMultiPageEditorConnectsServerWithoutCapabilities(MockLanguageServerFactory factory)
			throws Exception {
		final var didOpen = new CompletableFuture<DidOpenTextDocumentParams>();
		factory.withCapabilities(() -> {
			final var capabilities = new ServerCapabilities();
			capabilities.setTextDocumentSync(TextDocumentSyncKind.Full);
			return capabilities;
		});
		factory.withConfiguration((idx, server) -> server.setDidOpenCallback(didOpen));
		IFile testFile = TestUtils.createUniqueTestFile(project, "");

		IDE.openEditor(UI.getActivePage(), testFile, "org.eclipse.lsp4e.test.edit.multiPageEditor");

		TestUtils.waitForAndAssertCondition(5_000, didOpen::isDone);
		assertEquals(LSPEclipseUtils.toUri(testFile).toString(), didOpen.get().getTextDocument().getUri());
	}

	@Test
	public void testLazySourcePageConnectsServerWithoutCapabilities(MockLanguageServerFactory factory)
			throws Exception {
		final var didOpen = new CompletableFuture<DidOpenTextDocumentParams>();
		factory.withCapabilities(DocumentConnectionTest::syncOnlyCapabilities);
		factory.withConfiguration((idx, server) -> server.setDidOpenCallback(didOpen));
		IFile testFile = TestUtils.createUniqueTestFile(project, "");
		installEditorTracker();

		final var editor = (LazyMultiPageTestEditor) IDE.openEditor(UI.getActivePage(), testFile,
				"org.eclipse.lsp4e.test.edit.lazyMultiPageEditor");
		assertFalse(TestUtils.waitForCondition(2_000, () -> factory.getServerCount() > 0),
				"Language server was started before the source page was created");
		editor.addSourcePage();

		TestUtils.waitForAndAssertCondition(5_000, didOpen::isDone);
		assertEquals(LSPEclipseUtils.toUri(testFile).toString(), didOpen.get().getTextDocument().getUri());
	}

	@Test
	public void testSelectedPageConnectsSecondFile(MockLanguageServerFactory factory) throws Exception {
		final var didOpen = new CompletableFuture<DidOpenTextDocumentParams>();
		factory.withCapabilities(DocumentConnectionTest::syncOnlyCapabilities);
		factory.withConfiguration((idx, server) -> server.setDidOpenCallback(didOpen));
		IFile inputFile = TestUtils.createUniqueTestFileOfUnknownType(project, "");
		IFile secondFile = TestUtils.createFile(project, SecondFileMultiPageTestEditor.SECOND_FILE_NAME, "");

		final var editor = (SecondFileMultiPageTestEditor) IDE.openEditor(UI.getActivePage(), inputFile,
				"org.eclipse.lsp4e.test.edit.secondFileMultiPageEditor");
		assertFalse(TestUtils.waitForCondition(2_000, () -> factory.getServerCount() > 0),
				"Language server was started for a page that is not shown");
		editor.showSecondFile();

		TestUtils.waitForAndAssertCondition(5_000, didOpen::isDone);
		assertEquals(LSPEclipseUtils.toUri(secondFile).toString(), didOpen.get().getTextDocument().getUri());
	}

	@Test
	public void testMultiPageEditorConnectsExternalFile(MockLanguageServerFactory factory, @TempDir Path dir)
			throws Exception {
		final var didOpen = new CompletableFuture<DidOpenTextDocumentParams>();
		factory.withCapabilities(DocumentConnectionTest::syncOnlyCapabilities);
		factory.withConfiguration((idx, server) -> server.setDidOpenCallback(didOpen));
		final Path externalFile = Files.writeString(dir.resolve("external.lspt"), "");

		IDE.openEditor(UI.getActivePage(), externalFile.toUri(), "org.eclipse.lsp4e.test.edit.multiPageEditor", true);

		TestUtils.waitForAndAssertCondition(5_000, didOpen::isDone);
		assertEquals(LSPEclipseUtils.toUri(externalFile.toFile()).toString(),
				didOpen.get().getTextDocument().getUri());
	}

	// the tracker is installed with the first file buffer, as it is long before in a running IDE
	private void installEditorTracker() throws Exception {
		IFile other = TestUtils.createUniqueTestFile(project, "txt", "");
		ITextFileBufferManager manager = FileBuffers.getTextFileBufferManager();
		manager.connect(other.getFullPath(), LocationKind.IFILE, null);
		manager.disconnect(other.getFullPath(), LocationKind.IFILE, null);
		TestUtils.waitForCondition(500, () -> false);
	}

	private static ServerCapabilities syncOnlyCapabilities() {
		final var capabilities = new ServerCapabilities();
		capabilities.setTextDocumentSync(TextDocumentSyncKind.Full);
		return capabilities;
	}

	@Test
	public void testFileBufferConnectsServerDeclaringConnectFileBuffers(MockLanguageServerFactory factory)
			throws Exception {
		final var didOpen = new CompletableFuture<DidOpenTextDocumentParams>();
		factory.withConfiguration((idx, server) -> server.setDidOpenCallback(didOpen));
		IFile testFile = TestUtils.createUniqueTestFile(project, "lsptbuffer", "");
		ITextFileBufferManager manager = FileBuffers.getTextFileBufferManager();
		manager.connect(testFile.getFullPath(), LocationKind.IFILE, null);
		try {
			TestUtils.waitForAndAssertCondition(5_000, didOpen::isDone);
			assertEquals(LSPEclipseUtils.toUri(testFile).toString(), didOpen.get().getTextDocument().getUri());
		} finally {
			manager.disconnect(testFile.getFullPath(), LocationKind.IFILE, null);
		}
	}
}
