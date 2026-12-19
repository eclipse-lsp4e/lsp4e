/*******************************************************************************
 * Copyright (c) 2026 vogella GmbH and others.
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *   See git history
 *******************************************************************************/
package org.eclipse.lsp4e.test;

import static org.eclipse.lsp4e.test.utils.TestUtils.waitForAndAssertCondition;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.lsp4e.ConnectDocumentToLanguageServerSetupParticipant;
import org.eclipse.lsp4e.LSPEclipseUtils;
import org.eclipse.lsp4e.LanguageServerWrapper;
import org.eclipse.lsp4e.LanguageServiceAccessor;
import org.eclipse.lsp4e.test.utils.AbstractTestWithProject;
import org.eclipse.lsp4e.test.utils.TestUtils;
import org.eclipse.lsp4e.tests.mock.MockLanguageServer;
import org.eclipse.lsp4e.tests.mock.MockLanguageServerFactory;
import org.eclipse.lsp4j.DidChangeWorkspaceFoldersParams;
import org.eclipse.lsp4j.DidCloseTextDocumentParams;
import org.eclipse.lsp4j.DidOpenTextDocumentParams;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class ProjectRelocationTest extends AbstractTestWithProject {

	@TempDir
	Path newLocation;

	@TempDir
	Path otherLocation;

	@Test
	public void testOpenDocumentIsReconnected(MockLanguageServerFactory factory) throws Exception {
		factory.withCapabilities(MockLanguageServer::multiRootCapabilities);
		final IFile file = TestUtils.createFile(project, "test.lspt", "content");
		final var viewer = TestUtils.openTextViewer(file);
		final LanguageServerWrapper wrapper = connectedWrapper(file);
		final URI oldUri = LSPEclipseUtils.toUri(file);
		final String oldFolder = LSPEclipseUtils.toWorkspaceFolder(project).getUri();

		final MockLanguageServer server = factory.getServer();
		final var didClose = new CompletableFuture<DidCloseTextDocumentParams>();
		final var didOpen = new CompletableFuture<DidOpenTextDocumentParams>();
		server.setDidCloseCallback(didClose);
		server.setDidOpenCallback(didOpen);

		relocateProject(file);

		final URI newUri = LSPEclipseUtils.toUri(file);
		assertNotEquals(oldUri, newUri);
		waitForAndAssertCondition(5_000, () -> didClose.isDone() && didOpen.isDone());
		assertEquals(oldUri.toASCIIString(), didClose.get().getTextDocument().getUri());
		assertEquals(newUri.toASCIIString(), didOpen.get().getTextDocument().getUri());
		waitForAndAssertCondition(5_000, () -> wrapper.isConnectedTo(newUri) && !wrapper.isConnectedTo(oldUri));

		final String newFolder = LSPEclipseUtils.toWorkspaceFolder(project).getUri();
		waitForAndAssertCondition(5_000, () -> server.getWorkspaceService().getWorkspaceFoldersEvents().stream()
				.map(params -> params.getEvent())
				.anyMatch(event -> event.getRemoved().stream().anyMatch(folder -> oldFolder.equals(folder.getUri()))
						&& event.getAdded().stream().anyMatch(folder -> newFolder.equals(folder.getUri()))));

		viewer.getDocument().replace(0, 0, "x");
		waitForAndAssertCondition(5_000, () -> !server.getDidChangeEvents().isEmpty());
		assertEquals(newUri.toASCIIString(), server.getDidChangeEvents().getLast().getTextDocument().getUri());
		assertEquals(1, factory.getServerCount());
	}

	@Test
	public void testServerWithoutWorkspaceFoldersIsRestarted(MockLanguageServerFactory factory) throws Exception {
		final IFile file = TestUtils.createFile(project, "test.lspt", "content");
		TestUtils.openTextViewer(file);
		final LanguageServerWrapper wrapper = connectedWrapper(file);
		final URI oldUri = LSPEclipseUtils.toUri(file);
		assertEquals(1, factory.getServerCount());

		relocateProject(file);

		final URI newUri = LSPEclipseUtils.toUri(file);
		waitForAndAssertCondition(5_000, () -> factory.getServerCount() == 2);
		waitForAndAssertCondition(5_000, () -> wrapper.isConnectedTo(newUri) && !wrapper.isConnectedTo(oldUri));
	}

	@Test
	public void testBackToBackRelocationsAreAnnouncedInOrder(MockLanguageServerFactory factory) throws Exception {
		factory.withCapabilities(MockLanguageServer::multiRootCapabilities);
		final IFile file = TestUtils.createFile(project, "test.lspt", "content");
		TestUtils.openTextViewer(file);
		final LanguageServerWrapper wrapper = connectedWrapper(file);
		final String firstFolder = LSPEclipseUtils.toWorkspaceFolder(project).getUri();
		final MockLanguageServer server = factory.getServer();

		relocateProject(file);
		final String secondFolder = LSPEclipseUtils.toWorkspaceFolder(project).getUri();
		copyProjectContent(file, otherLocation);
		relocateTo(otherLocation.toUri());
		final String thirdFolder = LSPEclipseUtils.toWorkspaceFolder(project).getUri();

		waitForAndAssertCondition(5_000, () -> relocationEvents(server).size() == 2);
		final var events = relocationEvents(server);
		assertEquals(firstFolder, events.get(0).getEvent().getRemoved().get(0).getUri());
		assertEquals(secondFolder, events.get(0).getEvent().getAdded().get(0).getUri());
		assertEquals(secondFolder, events.get(1).getEvent().getRemoved().get(0).getUri());
		assertEquals(thirdFolder, events.get(1).getEvent().getAdded().get(0).getUri());
		final URI newUri = LSPEclipseUtils.toUri(file);
		waitForAndAssertCondition(5_000, () -> wrapper.isConnectedTo(newUri));
	}

	private static List<DidChangeWorkspaceFoldersParams> relocationEvents(MockLanguageServer server) {
		return server.getWorkspaceService().getWorkspaceFoldersEvents().stream()
				.filter(params -> !params.getEvent().getRemoved().isEmpty()).toList();
	}

	private static LanguageServerWrapper connectedWrapper(IFile file) {
		final var wrapper = LanguageServiceAccessor.getLSWrappers(file, capabilities -> true).iterator().next();
		ConnectDocumentToLanguageServerSetupParticipant.waitForAll();
		final URI uri = LSPEclipseUtils.toUri(file);
		waitForAndAssertCondition(5_000, () -> wrapper.isActive() && wrapper.isConnectedTo(uri));
		return wrapper;
	}

	/** Points the project to a copy of its content, as switching to another Git worktree does. */
	private void relocateProject(IFile file) throws Exception {
		copyProjectContent(file, newLocation);
		relocateTo(newLocation.toUri());
	}

	private void copyProjectContent(IFile file, Path target) throws Exception {
		for (final String name : new String[] { IProjectDescription.DESCRIPTION_FILE_NAME, file.getName() }) {
			Files.copy(project.getLocation().append(name).toPath(), target.resolve(name));
		}
	}

	private void relocateTo(URI location) throws CoreException {
		final IProjectDescription description = project.getDescription();
		description.setLocationURI(location);
		project.move(description, IResource.REPLACE | IResource.FORCE, new NullProgressMonitor());
	}
}
