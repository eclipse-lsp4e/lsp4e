/*******************************************************************************
 * Copyright (c) 2016, 2024 Rogue Wave Software Inc. and others.
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *  Michał Niewrzał (Rogue Wave Software Inc.) - initial implementation
 *  Max Bureck (Fraunhofer FOKUS) - Adjustments to variable replacement test
 *******************************************************************************/
package org.eclipse.lsp4e.test.completion;

import static org.eclipse.lsp4e.test.utils.TestUtils.waitForAndAssertCondition;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.filesystem.EFS;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.ITextOperationTarget;
import org.eclipse.jface.text.ITextViewer;
import org.eclipse.jface.text.contentassist.BoldStylerProvider;
import org.eclipse.jface.text.contentassist.ContentAssistEvent;
import org.eclipse.jface.text.contentassist.ICompletionListener;
import org.eclipse.jface.text.contentassist.ICompletionProposal;
import org.eclipse.jface.text.source.ContentAssistantFacade;
import org.eclipse.jface.text.source.ISourceViewer;
import org.eclipse.jface.text.source.ISourceViewerExtension4;
import org.eclipse.jface.viewers.StyledString;
import org.eclipse.lsp4e.LSPEclipseUtils;
import org.eclipse.lsp4e.LanguageServerWrapper;
import org.eclipse.lsp4e.LanguageServersRegistry;
import org.eclipse.lsp4e.LanguageServersRegistry.LanguageServerDefinition;
import org.eclipse.lsp4e.LanguageServiceAccessor;
import org.eclipse.lsp4e.operations.completion.LSCompletionProposal;
import org.eclipse.lsp4e.operations.completion.LSContentAssistProcessor;
import org.eclipse.lsp4e.test.utils.TestUtils;
import org.eclipse.lsp4e.tests.mock.MockLanguageServerFactory;
import org.eclipse.lsp4e.ui.Messages;
import org.eclipse.lsp4e.ui.UI;
import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.CompletionItemDefaults;
import org.eclipse.lsp4j.CompletionItemKind;
import org.eclipse.lsp4j.CompletionList;
import org.eclipse.lsp4j.InsertTextFormat;
import org.eclipse.lsp4j.MarkupContent;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.TextEdit;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyleRange;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableItem;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.texteditor.ITextEditor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

public class IncompleteCompletionTest extends AbstractCompletionTest {
	/*
	 * This tests the not-so-official way to associate a LS to a file programmatically, and then to retrieve the LS
	 * for the file independently of the content-types. Although doing it programmatically isn't recommended, consuming
	 * file-specific LS already associated is something we want to support.
	 */
	@Test
	public void testAssistForUnknownButConnectedType(MockLanguageServerFactory factory) throws CoreException {
		final var items = new ArrayList<CompletionItem>();
		items.add(createCompletionItem("FirstClass", CompletionItemKind.Class));
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(new CompletionList(true, items));
		});
		
		IFile testFile = TestUtils.createUniqueTestFileOfUnknownType(project, "");
		ITextViewer viewer = TestUtils.openTextViewer(testFile);

		LanguageServerDefinition serverDefinition = LanguageServersRegistry.getInstance().getDefinition("org.eclipse.lsp4e.test.server");
		assertNotNull(serverDefinition);
		LanguageServerWrapper lsWrapper = LanguageServiceAccessor.getLSWrapper(testFile.getProject(), serverDefinition);
		URI fileLocation = testFile.getLocationURI();
		// force connection (that's what LSP4E should be designed to prevent 3rd party from having to use it).
		lsWrapper.connect(null, testFile);

		waitForAndAssertCondition(3_000, () -> lsWrapper.isConnectedTo(fileLocation));

		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, 0);
		assertEquals(items.size(), proposals.length);
		// TODO compare both structures
		final var LSIncompleteCompletionProposal = (LSCompletionProposal) proposals[0];
		LSIncompleteCompletionProposal.apply(viewer.getDocument());
		assertEquals(new Point("FirstClass".length(), 0),
				LSIncompleteCompletionProposal.getSelection(viewer.getDocument()));
	}

	@Test
	public void testNoPrefix(MockLanguageServerFactory factory) throws CoreException {
		final var items = new ArrayList<CompletionItem>();
		items.add(createCompletionItem("FirstClass", CompletionItemKind.Class));
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(new CompletionList(true, items));
		});

		IFile testFile = TestUtils.createUniqueTestFile(project, "");
		ITextViewer viewer = TestUtils.openTextViewer(testFile);

		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, 0);
		assertEquals(items.size(), proposals.length);
		// TODO compare both structures
		final var LSIncompleteCompletionProposal = (LSCompletionProposal) proposals[0];
		LSIncompleteCompletionProposal.apply(viewer.getDocument());
		assertEquals(new Point("FirstClass".length(), 0),
				LSIncompleteCompletionProposal.getSelection(viewer.getDocument()));
	}

	@Test
	public void testDeprecatedCompletion(MockLanguageServerFactory factory) throws Exception {
		BoldStylerProvider boldStyleProvider = null;
		try {
			final var items = new ArrayList<CompletionItem>();
			CompletionItem completionItem = createCompletionItem("FirstClassDeprecated", CompletionItemKind.Class);
			completionItem.setDeprecated(true);
			items.add(completionItem);
			factory.withConfiguration((idx, server) -> {
				server.setCompletionList(new CompletionList(true, items));
			});

			final var content = "First";
			ITextViewer viewer = TestUtils.openTextViewer(TestUtils.createUniqueTestFile(project, content));

			ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer,
					content.length());
			assertEquals(1, proposals.length);
			final var proposal = (LSCompletionProposal) proposals[0];

			StyledString simpleStyledStr = proposal.getStyledDisplayString();
			assertEquals("FirstClassDeprecated", simpleStyledStr.getString());
			assertEquals(1, simpleStyledStr.getStyleRanges().length);
			StyleRange styleRange = simpleStyledStr.getStyleRanges()[0];
			assertTrue(styleRange.strikeout);

			boldStyleProvider = new BoldStylerProvider(UI.getActiveShell().getFont());
			StyledString styledStr = proposal.getStyledDisplayString(viewer.getDocument(), 4, boldStyleProvider);
			assertTrue(styledStr.getStyleRanges().length > 1);
			for (StyleRange sr : styledStr.getStyleRanges()) {
				assertTrue(sr.strikeout);
			}
		} finally {
			if (boldStyleProvider != null) {
				boldStyleProvider.dispose();
			}
		}
	}

	@Test
	public void testPrefix(MockLanguageServerFactory factory) throws CoreException {
		final var items = new ArrayList<CompletionItem>();
		items.add(createCompletionItem("FirstClass", CompletionItemKind.Class));
		items.add(createCompletionItem("SecondClass", CompletionItemKind.Class));
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(new CompletionList(true, items));
		});

		final var content = "First";
		ITextViewer viewer = TestUtils.openTextViewer(TestUtils.createUniqueTestFile(project, content));

		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, content.length());
		assertEquals(1, proposals.length);
		// TODO compare items
		final var LSIncompleteCompletionProposal = (LSCompletionProposal) proposals[0];
		LSIncompleteCompletionProposal.apply(viewer.getDocument());
		assertEquals(new Point("FirstClass".length(), 0),
				LSIncompleteCompletionProposal.getSelection(viewer.getDocument()));
	}

	@Test
	public void testPrefixCaseSensitivity(MockLanguageServerFactory factory) throws CoreException {
		final var items = new ArrayList<CompletionItem>();
		items.add(createCompletionItem("FirstClass", CompletionItemKind.Class));
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(new CompletionList(true, items));
		});

		final var content = "FIRST";
		ITextViewer viewer = TestUtils.openTextViewer(TestUtils.createUniqueTestFile(project, content));

		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, content.length());
		assertEquals(1, proposals.length);
		// TODO compare items
		final var LSIncompleteCompletionProposal = (LSCompletionProposal) proposals[0];
		LSIncompleteCompletionProposal.apply(viewer.getDocument());
		assertEquals(new Point("FirstClass".length(), 0),
				LSIncompleteCompletionProposal.getSelection(viewer.getDocument()));
	}

	@Test
	public void testCompleteOnFileEnd(MockLanguageServerFactory factory) throws CoreException { // bug 508842
		final var item = new CompletionItem();
		item.setLabel("1024M");
		item.setKind(CompletionItemKind.Value);
		item.setTextEdit(Either.forLeft(new TextEdit(new Range(new Position(2, 10), new Position(2, 10)), "1024M")));
		final var completionList = new CompletionList(true, List.of(item));
		
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(completionList);
		});

		final var content = "applications:\n" + "- name: hello\n" + "  memory: ";
		ITextViewer viewer = TestUtils.openTextViewer(TestUtils.createUniqueTestFile(project, content));

		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, content.length());
		assertEquals(1, proposals.length);

		final var LSIncompleteCompletionProposal = (LSCompletionProposal) proposals[0];
		LSIncompleteCompletionProposal.apply(viewer.getDocument());
		assertEquals(content + "1024M", viewer.getDocument().get());
		assertEquals(new Point(viewer.getDocument().getLength(), 0),
				LSIncompleteCompletionProposal.getSelection(viewer.getDocument()));
	}

	@Test
	public void testCompletionWithAdditionalEditsBeforeOffsetInSameLine(MockLanguageServerFactory factory) throws CoreException {
		final var items = new ArrayList<CompletionItem>();
		final var item = new CompletionItem("additionaEditsCompletion");
		item.setKind(CompletionItemKind.Function);
		item.setInsertText("MainInsertText");

		final var additionalTextEdits = new ArrayList<TextEdit>();

		final var additionaEdit1 = new TextEdit(new Range(new Position(0, 6), new Position(0, 6)), "addOnText1");
		final var additionaEdit2 = new TextEdit(new Range(new Position(0, 12), new Position(0, 12)), "addOnText2");
		additionalTextEdits.add(additionaEdit1);
		additionalTextEdits.add(additionaEdit2);

		item.setAdditionalTextEdits(additionalTextEdits);
		items.add(item);
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(new CompletionList(true, items));
		});

		final var content = "this <> is <> the main <> content of the file";
		IFile testFile = TestUtils.createUniqueTestFile(project, content);
		ITextViewer viewer = TestUtils.openTextViewer(testFile);

		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, 24);
		assertEquals(items.size(), proposals.length);
		// TODO compare both structures
		final var LSIncompleteCompletionProposal = (LSCompletionProposal) proposals[0];
		LSIncompleteCompletionProposal.apply(viewer.getDocument());

		String newContent = viewer.getDocument().get();
		assertEquals("this <addOnText1> is <addOnText2> the main <MainInsertText> content of the file", newContent);
	}

	@Test
	public void testCompletionWithAdditionalEditsBeforeAndAfterOffsetInSameLine(MockLanguageServerFactory factory) throws CoreException {
		final var items = new ArrayList<CompletionItem>();
		final var item = new CompletionItem("additionaEditsCompletion");
		item.setKind(CompletionItemKind.Function);
		item.setInsertText("MainInsertText");

		final var additionalTextEdits = new ArrayList<TextEdit>();

		final var additionaEdit1 = new TextEdit(new Range(new Position(0, 6), new Position(0, 6)), "addOnText1");
		final var additionaEdit2 = new TextEdit(new Range(new Position(0, 24), new Position(0, 24)), "addOnText2");
		additionalTextEdits.add(additionaEdit1);
		additionalTextEdits.add(additionaEdit2);

		item.setAdditionalTextEdits(additionalTextEdits);
		items.add(item);
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(new CompletionList(true, items));
		});

		final var content = "this <> is <> the main <> content of the file";
		IFile testFile = TestUtils.createUniqueTestFile(project, content);
		ITextViewer viewer = TestUtils.openTextViewer(testFile);

		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, 12);
		assertEquals(items.size(), proposals.length);
		// TODO compare both structures
		final var LSIncompleteCompletionProposal = (LSCompletionProposal) proposals[0];
		LSIncompleteCompletionProposal.apply(viewer.getDocument());

		String newContent = viewer.getDocument().get();
		assertEquals("this <addOnText1> is <MainInsertText> the main <addOnText2> content of the file", newContent);
	}

	@Test
	public void testCompletionWithAdditionalEditsBeforeAndAfterOffsetInVariousLines(MockLanguageServerFactory factory) throws CoreException {
		final var items = new ArrayList<CompletionItem>();
		final var item = new CompletionItem("additionaEditsCompletion");
		item.setKind(CompletionItemKind.Function);
		item.setInsertText("MainInsertText");

		final var additionalTextEdits = new ArrayList<TextEdit>();

		final var additionaEdit1 = new TextEdit(new Range(new Position(0, 6), new Position(0, 6)), "addOnText1");
		final var additionaEdit2 = new TextEdit(new Range(new Position(0, 24), new Position(0, 24)), "addOnText2");
		final var additionaEdit3 = new TextEdit(new Range(new Position(1, 9), new Position(1, 9)), "addOnText3");
		additionalTextEdits.add(additionaEdit1);
		additionalTextEdits.add(additionaEdit2);
		additionalTextEdits.add(additionaEdit3);

		item.setAdditionalTextEdits(additionalTextEdits);
		items.add(item);
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(new CompletionList(true, items));
		});

		final var content = "this <> is <> the main <> content of the file\nthis is <> the second line";
		IFile testFile = TestUtils.createUniqueTestFile(project, content);
		ITextViewer viewer = TestUtils.openTextViewer(testFile);

		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, 12);
		assertEquals(items.size(), proposals.length);
		// TODO compare both structures
		final var LSIncompleteCompletionProposal = (LSCompletionProposal) proposals[0];
		LSIncompleteCompletionProposal.apply(viewer.getDocument());

		String newContent = viewer.getDocument().get();
		assertEquals("this <addOnText1> is <MainInsertText> the main <addOnText2> content of the file\nthis is <addOnText3> the second line", newContent);
	}

	@Test
	public void testCompletionWithAdditionalEditsBeforeAndAfterOffsetInVariousLinesAndTypedText(MockLanguageServerFactory factory) throws CoreException {
		final var items = new ArrayList<CompletionItem>();
		final var item = new CompletionItem("additionaEditsCompletion");
		item.setKind(CompletionItemKind.Function);
		item.setInsertText("MainInsertText");

		final var additionalTextEdits = new ArrayList<TextEdit>();

		final var additionaEdit1 = new TextEdit(new Range(new Position(0, 6), new Position(0, 6)), "addOnText1");
		final var additionaEdit2 = new TextEdit(new Range(new Position(0, 24), new Position(0, 24)), "addOnText2");
		final var additionaEdit3 = new TextEdit(new Range(new Position(1, 9), new Position(1, 9)), "addOnText3");
		additionalTextEdits.add(additionaEdit1);
		additionalTextEdits.add(additionaEdit2);
		additionalTextEdits.add(additionaEdit3);

		item.setAdditionalTextEdits(additionalTextEdits);
		items.add(item);
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(new CompletionList(true, items));
		});

		final var content = "this <> is <Main> the main <> content of the file\nthis is <> the second line";
		IFile testFile = TestUtils.createUniqueTestFile(project, content);
		ITextViewer viewer = TestUtils.openTextViewer(testFile);

		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, 12);
		assertEquals(items.size(), proposals.length);
		// TODO compare both structures
		final var LSIncompleteCompletionProposal = (LSCompletionProposal) proposals[0];
		LSIncompleteCompletionProposal.apply(viewer.getDocument(), Character.MIN_VALUE, 16);

		String newContent = viewer.getDocument().get();
		assertEquals("this <addOnText1> is <MainInsertText> the main <addOnText2> content of the file\nthis is <addOnText3> the second line", newContent);
	}

	@Test
	public void testSnippetCompletionWithAdditionalEdits(MockLanguageServerFactory factory) throws CoreException {
		final var item = new CompletionItem("snippet item");
		item.setInsertText("$1 and ${2:foo}");
		item.setKind(CompletionItemKind.Class);
		item.setInsertTextFormat(InsertTextFormat.Snippet);
		final var additionalTextEdits = new ArrayList<TextEdit>();

		final var additionaEdit1 = new TextEdit(new Range(new Position(0, 6), new Position(0, 6)), "addOnText1");
		final var additionaEdit2 = new TextEdit(new Range(new Position(0, 12), new Position(0, 12)), "addOnText2");
		additionalTextEdits.add(additionaEdit1);
		additionalTextEdits.add(additionaEdit2);

		item.setAdditionalTextEdits(additionalTextEdits);

		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(new CompletionList(true, List.of(item)));
		});

		final var content = "this <> is <> the main <> content of the file";
		ITextViewer viewer = TestUtils.openTextViewer(TestUtils.createUniqueTestFile(project, content));

		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, 24);
		assertEquals(1, proposals.length);
		((LSCompletionProposal) proposals[0]).apply(viewer.getDocument());

		String newContent = viewer.getDocument().get();
		assertEquals("this <addOnText1> is <addOnText2> the main < and foo> content of the file", newContent);
		// TODO check link edit groups
	}

	@Test
	public void testApplyCompletionWithPrefix(MockLanguageServerFactory factory) throws CoreException {
		final var range = new Range(new Position(0, 0), new Position(0, 5));
		List<CompletionItem> items = List
				.of(createCompletionItem("FirstClass", CompletionItemKind.Class, range));
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(new CompletionList(true, items));
		});

		final var content = "First";
		ITextViewer viewer = TestUtils.openTextViewer(TestUtils.createUniqueTestFile(project, content));

		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, content.length());
		final var LSIncompleteCompletionProposal = (LSCompletionProposal) proposals[0];
		LSIncompleteCompletionProposal.apply(viewer.getDocument());
		assertEquals(true, viewer.getDocument().get().equals("FirstClass"));
		assertEquals(new Point(viewer.getDocument().getLength(), 0),
				LSIncompleteCompletionProposal.getSelection(viewer.getDocument()));
	}

	@Test
	public void testApplyCompletionReplace(MockLanguageServerFactory factory) throws CoreException {
		final var range = new Range(new Position(0, 0), new Position(0, 20));
		List<CompletionItem> items = List
				.of(createCompletionItem("FirstClass", CompletionItemKind.Class, range));
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(new CompletionList(true, items));
		});

		final var content = "FirstNotMatchedLabel";
		ITextViewer viewer = TestUtils.openTextViewer(TestUtils.createUniqueTestFile(project, content));
		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, 5);
		final var LSIncompleteCompletionProposal = (LSCompletionProposal) proposals[0];
		LSIncompleteCompletionProposal.apply(viewer.getDocument());
		assertEquals("FirstClass", viewer.getDocument().get());
		assertEquals(new Point("FirstClass".length(), 0),
				LSIncompleteCompletionProposal.getSelection(viewer.getDocument()));
	}

	@Test
	public void testApplyCompletionReplaceAndTypingWithTextEdit(MockLanguageServerFactory factory) throws CoreException, BadLocationException {
		final var range = new Range(new Position(0, 0), new Position(0, 22));
		List<CompletionItem> items = List
				.of(createCompletionItem("FirstClass", CompletionItemKind.Class, range));
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(new CompletionList(true, items));
		});

		final var content = "FirstNotMatchedLabel";
		ITextViewer viewer = TestUtils.openTextViewer(TestUtils.createUniqueTestFile(project,content));

		int invokeOffset = 5;
		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, invokeOffset);
		final var LSIncompleteCompletionProposal = (LSCompletionProposal) proposals[0];

		// simulate additional typing (to filter) after invoking completion
		viewer.getDocument().replace(5, 0, "No");

		LSIncompleteCompletionProposal.apply(viewer.getDocument());
		assertEquals("FirstClass", viewer.getDocument().get());
		assertEquals(new Point("FirstClass".length(), 0),
				LSIncompleteCompletionProposal.getSelection(viewer.getDocument()));
	}

	@Test
	public void testApplyCompletionReplaceAndTyping(MockLanguageServerFactory factory) throws CoreException, BadLocationException {
		final var item = new CompletionItem("strncasecmp");
		item.setKind(CompletionItemKind.Function);
		item.setInsertText("strncasecmp()");
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(new CompletionList(true, List.of(item)));
		});

		final var content = "str";
		ITextViewer viewer = TestUtils.openTextViewer(TestUtils.createUniqueTestFile(project, content));

		int invokeOffset = content.length();
		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, invokeOffset);
		assertEquals(1, proposals.length);
		final var LSIncompleteCompletionProposal = (LSCompletionProposal) proposals[0];

		// simulate additional typing (to filter) after invoking completion
		viewer.getDocument().replace(content.length(), 0, "nc");

		LSIncompleteCompletionProposal.apply(viewer.getDocument());
		assertEquals(item.getInsertText(), viewer.getDocument().get());
		assertEquals(new Point(item.getInsertText().length(), 0),
				LSIncompleteCompletionProposal.getSelection(viewer.getDocument()));
	}

	@Test
	public void testCompletionReplace(MockLanguageServerFactory factory) throws CoreException {
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(
					new CompletionList(true, List.of(createCompletionItem("Inserted", CompletionItemKind.Text,
							new Range(new Position(1, 4), new Position(1, 4 + "InsertHere".length()))))));
		});
		IFile file = TestUtils.createUniqueTestFile(project, "line1\nlineInsertHere");
		ITextViewer viewer = TestUtils.openTextViewer(file);

		int invokeOffset = viewer.getDocument().getLength() - "InsertHere".length();
		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, invokeOffset);
		final var LSIncompleteCompletionProposal = (LSCompletionProposal) proposals[0];
		LSIncompleteCompletionProposal.apply(viewer.getDocument());
		assertEquals("line1\nlineInserted", viewer.getDocument().get());
		assertEquals(new Point(viewer.getDocument().getLength(), 0),
				LSIncompleteCompletionProposal.getSelection(viewer.getDocument()));
	}

	@Test
	public void testItemOrdering(MockLanguageServerFactory factory) throws Exception {
		final var range = new Range(new Position(0, 0), new Position(0, 1));
		List<CompletionItem> items = List.of( //
				createCompletionItem("AA", CompletionItemKind.Class, range),
				createCompletionItem("AB", CompletionItemKind.Class, range),
				createCompletionItem("BA", CompletionItemKind.Class, range),
				createCompletionItem("BB", CompletionItemKind.Class, range),
				createCompletionItem("CB", CompletionItemKind.Class, range),
				createCompletionItem("CC", CompletionItemKind.Class, range));
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(new CompletionList(true, items));
		});

		final var content = "B";
		ITextViewer viewer = TestUtils.openTextViewer(TestUtils.createUniqueTestFile(project,content));

		int invokeOffset = 1;
		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, invokeOffset);
		assertEquals(4, proposals.length);
		assertEquals("BA", proposals[0].getDisplayString());
		assertEquals("BB", proposals[1].getDisplayString());
		assertEquals("AB", proposals[2].getDisplayString());
		assertEquals("CB", proposals[3].getDisplayString());

		((LSCompletionProposal) proposals[0]).apply(viewer.getDocument());
		assertEquals("BA", viewer.getDocument().get());
	}

	@Test
	public void testBasicSnippet(MockLanguageServerFactory factory) throws CoreException {
		CompletionItem completionItem = createCompletionItem("$1 and ${2:foo}", CompletionItemKind.Class, new Range(new Position(0, 0), new Position(0, 1)));
		completionItem.setInsertTextFormat(InsertTextFormat.Snippet);
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(new CompletionList(true, List.of(completionItem)));
		});
		ITextViewer viewer = TestUtils.openTextViewer(TestUtils.createUniqueTestFile(project,""));
		int invokeOffset = 0;
		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, invokeOffset);
		assertEquals(1, proposals.length);
		((LSCompletionProposal) proposals[0]).apply(viewer.getDocument());
		assertEquals(" and foo", viewer.getDocument().get());
		// TODO check link edit groups
	}

	@Test
	public void testMultipleLS(MockLanguageServerFactory factory) throws Exception {
		final var items = new ArrayList<CompletionItem>();
		items.add(createCompletionItem("FirstClass", CompletionItemKind.Class));
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(new CompletionList(true, items));
		});

		IFile testFile = TestUtils.createUniqueTestFileMultiLS(project, "");
		ITextViewer viewer = TestUtils.openTextViewer(testFile);

		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, 0);
		assertEquals(2 * items.size(), proposals.length);
	}

	@Test
	public void testCompletionWithAdditionalTextEditInsertion(MockLanguageServerFactory factory) throws Exception {
		IFile file = TestUtils.createUniqueTestFile(project, "Some Text Before\n<tag>tagText</tag>\nSome Text After");
		ITextViewer viewer = TestUtils.openTextViewer(file);
		// Create item
		CompletionItem item = createCompletionItem("tagText",
				CompletionItemKind.Text,
				new Range(
						new Position(1, "<tag>".length()),
						new Position(1,  "<tag>".length() + "tag".length())));
		// Set additional TExtEdits on the item
		final var additionalEdits = new ArrayList<TextEdit>(2);
		// Prefix to be inserted to the end of line that precedes the line to be "completed"
		additionalEdits.add(new TextEdit(new Range(
				new Position(1, 0),
				new Position(1, 0)),
				"<prefix>prefixText</prefix>\n"));
		// Postfix to be inserted to the end of line to be "completed"
		additionalEdits.add(new TextEdit(new Range(
				new Position(1, "<tag>tag</tag>".length()),
				new Position(1, "<tag>tag</tag>".length())),
				"\n<postfix>postfixText</postfix>"));
		item.setAdditionalTextEdits(additionalEdits);

		factory.getServer().setCompletionList(new CompletionList(true, List.of(item)));

		String text = viewer.getDocument().get();
		int invokeOffset = text.indexOf("<tag>tag") + "<tag>tag".length();
		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, invokeOffset);
		final var LSIncompleteCompletionProposal = (LSCompletionProposal) proposals[0];

		// Apply the proposal using an offset shifted by 4 chars, thus emulating a user typed character after the CA invocation
		int currentOffset = invokeOffset + "Text".length(); // Emulate 1 character typed in after CA invocation
		LSIncompleteCompletionProposal.apply(viewer.getDocument(), Character.MIN_VALUE, currentOffset);

		final var expectedText = "Some Text Before\n"
				+ "<prefix>prefixText</prefix>\n"
				+ "<tag>tagText</tag>\n"
				+ "<postfix>postfixText</postfix>\n"
				+ "Some Text After";
		assertEquals(expectedText, viewer.getDocument().get());
		assertEquals(new Point(viewer.getDocument().get().indexOf("</tag>") , 0),
				LSIncompleteCompletionProposal.getSelection(viewer.getDocument()));
	}

	@Test
	public void testCompletionExternalFile(@TempDir Path tempDir, MockLanguageServerFactory factory) throws Exception {
		final var items = new ArrayList<CompletionItem>();
		items.add(createCompletionItem("FirstClassExternal", CompletionItemKind.Class));
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(new CompletionList(true, items));
		});

		Path file = Files.createFile(tempDir.resolve("testCompletionExternalFile.lspt"));
		final var editor = (ITextEditor) IDE.openEditorOnFileStore(UI.getActivePage(), EFS.getStore(file.toUri()));
		ITextViewer viewer = LSPEclipseUtils.getTextViewer(editor);
		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, 0);
		assertEquals(1, proposals.length);
		proposals[0].apply(viewer.getDocument());
		assertEquals("FirstClassExternal", viewer.getDocument().get());
	}

	@Test
	public void testAdditionalInformation() throws Exception {
		IFile testFile = TestUtils.createUniqueTestFile(project, "");
		IDocument document = TestUtils.openTextViewer(testFile).getDocument();
		LanguageServerWrapper wrapper = LanguageServiceAccessor.getLSWrappers(testFile, capabilities -> capabilities.getCompletionProvider() != null
						|| capabilities.getSignatureHelpProvider() != null)
				.get(0);
		final var completionProposal = new LSCompletionProposal(document, 0,
				new CompletionItem("blah"), wrapper);
		completionProposal.getAdditionalProposalInfo(new NullProgressMonitor()); // check no exception is sent
	}

	static List<Arguments> testAdditionalInformationRendering() {
		final var emptyDetail = new CompletionItem("blah");
		emptyDetail.setDetail("");

		final var detailWithHtmlChar = new CompletionItem("blah");
		detailWithHtmlChar.setDetail("detail with some special chars <");

		final var emptyDoc = new CompletionItem("blah");
		emptyDoc.setDocumentation("");

		final var withDocumentation = new CompletionItem("blah");
		withDocumentation.setDocumentation("documentation");
		
		final var withDetailAndDocumentation = new CompletionItem("blah");
		withDetailAndDocumentation.setDetail("foobar");
		withDetailAndDocumentation.setDocumentation("documentation");

		final var withMarkdownDoc = new CompletionItem("blah");
		withMarkdownDoc.setDocumentation(new MarkupContent("markdown", "Doc with another code `test`"));

		final var withDetailAndMarkdownDoc = new CompletionItem("blah");
		withDetailAndMarkdownDoc.setDetail("some details");
		withDetailAndMarkdownDoc.setDocumentation(new MarkupContent("markdown", "Doc with another code `test`"));

		return List.of(Arguments.arguments(emptyDetail, ""), //
				Arguments.arguments(detailWithHtmlChar, "<p><code>detail with some special chars &lt;</code></p>"), //
				Arguments.arguments(emptyDoc, ""), //
				Arguments.arguments(withDocumentation, "<p>documentation</p>"), //
				Arguments.arguments(withDetailAndDocumentation, "<p><code>foobar</code></p><p>documentation</p>"), //
				Arguments.arguments(withMarkdownDoc, """
						<p>Doc with another code <code>test</code></p>
						"""), //
				Arguments.arguments(withDetailAndMarkdownDoc, """
						<p><code>some details</code></p><p>Doc with another code <code>test</code></p>
						""") //
		);
	}
	
	@ParameterizedTest
	@MethodSource
	public void testAdditionalInformationRendering(CompletionItem item, String expectedAdditionalInfo) throws Exception {
		IFile testFile = TestUtils.createUniqueTestFile(project, "");
		IDocument document = TestUtils.openTextViewer(testFile).getDocument();
		LanguageServerWrapper wrapper = LanguageServiceAccessor.getLSWrappers(testFile, capabilities -> capabilities.getCompletionProvider() != null
						|| capabilities.getSignatureHelpProvider() != null)
				.get(0);
		final var completionProposal = new LSCompletionProposal(document, 0,
				item, wrapper);
		String addInfo = (String) completionProposal.getAdditionalProposalInfo(new NullProgressMonitor()); // check no exception is sent
		assertEquals(expectedAdditionalInfo, addInfo);
	}
	
	@Test
	public void testIncompleteIndication(MockLanguageServerFactory factory) throws CoreException {
		final var items = new ArrayList<CompletionItem>();
		items.add(createCompletionItem("FirstClass", CompletionItemKind.Class));
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(new CompletionList(true, items));
		});

		IFile testFile = TestUtils.createUniqueTestFile(project, "");
		ITextViewer viewer = TestUtils.openTextViewer(testFile);

		// without incomplete indication
		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, 0);
		assertEquals(1, proposals.length);

		// with incomplete indication
		final var incompleIndicatingProcessor = new LSContentAssistProcessor(true, true);
		ICompletionProposal[] proposalsWithIncompleteProposal = incompleIndicatingProcessor.computeCompletionProposals(viewer, 0);
		assertEquals(2, proposalsWithIncompleteProposal.length);

		// compare both proposal lists
		assertEquals("FirstClass", proposals[0].getDisplayString());
		assertEquals("FirstClass", proposalsWithIncompleteProposal[0].getDisplayString());
		assertEquals("➕ Continue typing for more proposals...", proposalsWithIncompleteProposal[1].getDisplayString());
	}
	
	@Test
	public void testIncompleteIndicationWithEmptyList(MockLanguageServerFactory factory) throws CoreException {
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(new CompletionList(true, List.of()));
		});

		IFile testFile = TestUtils.createUniqueTestFile(project, "");
		ITextViewer viewer = TestUtils.openTextViewer(testFile);

		// without incomplete indication
		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, 0);
		assertEquals(0, proposals.length);

		// with incomplete indication
		final var incompleIndicatingProcessor = new LSContentAssistProcessor(true, true);
		ICompletionProposal[] proposalsWithIncompleteProposal = incompleIndicatingProcessor.computeCompletionProposals(viewer, 0);
		assertEquals(0, proposalsWithIncompleteProposal.length);
	}

	/**
	 * The text in the range of the text edit must match the filter text, not only
	 * the end of that text. rust-analyzer gives "pub(crate)" for the start of a
	 * struct field, with a range that covers the typed "na": "a" is in "crate", but
	 * "na" is not.
	 */
	@Test
	public void testFilterUsesAllReplacedText(MockLanguageServerFactory factory) throws CoreException {
		final var replacedRange = new Range(new Position(0, 0), new Position(0, 2));
		final var items = List.of(createCompletionItem("pub(crate)", CompletionItemKind.Keyword, replacedRange),
				createCompletionItem("name", CompletionItemKind.Field, replacedRange));
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(new CompletionList(true, items));
		});

		ITextViewer viewer = TestUtils.openTextViewer(TestUtils.createUniqueTestFile(project, "na"));

		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, 2);
		assertEquals(List.of("name"), displayStrings(proposals));
	}

	/**
	 * The first typed character must match at the start of a word of the filter
	 * text: "user" is in "pub(super)" in this order, but not from the start of a
	 * word.
	 */
	@Test
	public void testFilterMatchesFirstCharacterAtWordStart(MockLanguageServerFactory factory) throws CoreException {
		final var replacedRange = new Range(new Position(0, 0), new Position(0, 4));
		final var items = List.of(createCompletionItem("pub(super)", CompletionItemKind.Keyword, replacedRange),
				createCompletionItem("userName", CompletionItemKind.Field, replacedRange));
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(new CompletionList(true, items));
		});

		ITextViewer viewer = TestUtils.openTextViewer(TestUtils.createUniqueTestFile(project, "user"));

		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, 4);
		assertEquals(List.of("userName"), displayStrings(proposals));
	}

	/**
	 * A contiguous substring of length 2 or more still matches mid-word in an
	 * incomplete list (for example, "ln" matches "println"), consistent with
	 * complete lists.
	 */
	@Test
	public void testFilterMatchesContiguousSubstringMidWord(MockLanguageServerFactory factory) throws CoreException {
		final var replacedRange = new Range(new Position(0, 0), new Position(0, 2));
		final var items = List.of(createCompletionItem("println", CompletionItemKind.Function, replacedRange),
				createCompletionItem("pub(crate)", CompletionItemKind.Keyword, replacedRange));
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(new CompletionList(true, items));
		});

		ITextViewer viewer = TestUtils.openTextViewer(TestUtils.createUniqueTestFile(project, "ln"));

		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, 2);
		assertEquals(List.of("println"), displayStrings(proposals));
	}

	/**
	 * A contiguous substring matches mid-word only in the first identifier of the
	 * filter text: "at" matches "matches", but not "crate" in "pub(crate)".
	 */
	@Test
	public void testFilterMatchesMidWordOnlyInFirstIdentifier(MockLanguageServerFactory factory)
			throws CoreException {
		final var replacedRange = new Range(new Position(0, 0), new Position(0, 2));
		final var items = List.of(createCompletionItem("matches", CompletionItemKind.Function, replacedRange),
				createCompletionItem("pub(crate)", CompletionItemKind.Keyword, replacedRange));
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(new CompletionList(true, items));
		});

		ITextViewer viewer = TestUtils.openTextViewer(TestUtils.createUniqueTestFile(project, "at"));

		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, 2);
		assertEquals(List.of("matches"), displayStrings(proposals));
	}

	/**
	 * "er" matches "user", but not "super" in "pub(super)".
	 */
	@Test
	public void testFilterDoesNotMatchMidWordAfterParenthesis(MockLanguageServerFactory factory)
			throws CoreException {
		final var replacedRange = new Range(new Position(0, 0), new Position(0, 2));
		final var items = List.of(createCompletionItem("user", CompletionItemKind.Field, replacedRange),
				createCompletionItem("pub(super)", CompletionItemKind.Keyword, replacedRange));
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(new CompletionList(true, items));
		});

		ITextViewer viewer = TestUtils.openTextViewer(TestUtils.createUniqueTestFile(project, "er"));

		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, 2);
		assertEquals(List.of("user"), displayStrings(proposals));
	}

	/**
	 * The same rules apply to an item that gets its text edit from the edit range
	 * in the item defaults of the list.
	 */
	@Test
	public void testFilterUsesAllReplacedTextOfDefaultEditRange(MockLanguageServerFactory factory)
			throws CoreException {
		final var list = new CompletionList(true, List.of(new CompletionItem("pub(crate)"), new CompletionItem("name")));
		list.setItemDefaults(editRangeDefaults(new Range(new Position(0, 0), new Position(0, 2))));
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(list);
		});

		ITextViewer viewer = TestUtils.openTextViewer(TestUtils.createUniqueTestFile(project, "na"));

		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, 2);
		assertEquals(List.of("name"), displayStrings(proposals));
	}

	/**
	 * Content assist computes the proposals again for each typed character while
	 * the list is incomplete. After a typed "," the server gives proposals for a
	 * new word, like "pub(crate)" for the next struct field. These must not show,
	 * so that the popup closes, as it does for complete lists.
	 */
	@Test
	public void testNoProposalsForNewWordWhenIncompleteListContinues(MockLanguageServerFactory factory)
			throws Exception {
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(nameList());
		});

		ITextViewer viewer = TestUtils.openTextViewer(TestUtils.createUniqueTestFile(project, "na"));

		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, 2);
		assertEquals(List.of("name"), displayStrings(proposals));

		// The same session continues after the typed ","
		factory.getServer().setCompletionList(newWordList());
		viewer.getDocument().replace(2, 0, ",");
		proposals = contentAssistProcessor.computeCompletionProposals(viewer, 3);
		assertEquals(List.of(), displayStrings(proposals));

		// A new session after "," (for example Ctrl+Space) still gives the proposals
		// for the new word
		proposals = new LSContentAssistProcessor(true, false).computeCompletionProposals(viewer, 3);
		assertEquals(List.of("pub(crate)"), displayStrings(proposals));
	}

	/**
	 * The user can type while the server computes the list. The list is for the
	 * document at the time of the request, so the typed "," still starts a new word.
	 */
	@Test
	public void testNoProposalsForNewWordWhenTypedDuringRequest(MockLanguageServerFactory factory)
			throws Exception {
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(nameList());
		});

		ITextViewer viewer = TestUtils.openTextViewer(TestUtils.createUniqueTestFile(project, "na"));
		// Start the language server before the delay
		assertEquals(List.of("name"), displayStrings(contentAssistProcessor.computeCompletionProposals(viewer, 2)));

		factory.getServer().setTimeToProceedQueries(500);
		final var request = CompletableFuture
				.supplyAsync(() -> contentAssistProcessor.computeCompletionProposals(viewer, 2));
		Thread.sleep(100);
		viewer.getDocument().replace(2, 0, ",");
		waitForAndAssertCondition("request done", TIMEOUT, request::isDone);
		assertEquals(List.of("name"), displayStrings(request.get(0, TimeUnit.SECONDS)));

		factory.getServer().setTimeToProceedQueries(0);
		factory.getServer().setCompletionList(newWordList());
		assertEquals(List.of(), displayStrings(contentAssistProcessor.computeCompletionProposals(viewer, 3)));
	}

	/**
	 * The same rule applies to an item that gets its text edit from the edit range
	 * in the item defaults of the list.
	 */
	@Test
	public void testNoProposalsForNewWordOfDefaultEditRange(MockLanguageServerFactory factory) throws Exception {
		final var firstList = new CompletionList(true, List.of(new CompletionItem("name")));
		firstList.setItemDefaults(editRangeDefaults(new Range(new Position(0, 0), new Position(0, 2))));
		final var secondList = new CompletionList(true, List.of(new CompletionItem("pub(crate)")));
		secondList.setItemDefaults(editRangeDefaults(new Range(new Position(0, 3), new Position(0, 3))));
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(firstList);
		});

		ITextViewer viewer = TestUtils.openTextViewer(TestUtils.createUniqueTestFile(project, "na"));

		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, 2);
		assertEquals(List.of("name"), displayStrings(proposals));

		factory.getServer().setCompletionList(secondList);
		viewer.getDocument().replace(2, 0, ",");
		proposals = contentAssistProcessor.computeCompletionProposals(viewer, 3);
		assertEquals(List.of(), displayStrings(proposals));
	}

	/**
	 * When the document did not change at the cursor only, for example after a
	 * replaced selection, the completion context is new, so the proposals for a new
	 * word show.
	 */
	@Test
	public void testProposalsForNewWordWhenDocumentChangedElsewhere(MockLanguageServerFactory factory)
			throws Exception {
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(nameList());
		});

		ITextViewer viewer = TestUtils.openTextViewer(TestUtils.createUniqueTestFile(project, "na,"));

		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, 2);
		assertEquals(List.of("name"), displayStrings(proposals));

		// The cursor moves, but the document does not change
		factory.getServer().setCompletionList(newWordList());
		proposals = contentAssistProcessor.computeCompletionProposals(viewer, 3);
		assertEquals(List.of("pub(crate)"), displayStrings(proposals));
	}

	/**
	 * Replacing a backward selection ending at the cursor changes document length
	 * and cursor offset by the same delta, yet it is a new completion context
	 * because the text before the previous cursor changed.
	 */
	@Test
	public void testProposalsForNewWordWhenSelectionReplacedEndingAtCursor(MockLanguageServerFactory factory)
			throws Exception {
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(nameList());
		});

		ITextViewer viewer = TestUtils.openTextViewer(TestUtils.createUniqueTestFile(project, "na"));

		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, 2);
		assertEquals(List.of("name"), displayStrings(proposals));

		// Replace "a" ([1, 2)) with ", " -> "n, " (length +1, offset +1)
		factory.getServer().setCompletionList(newWordList());
		viewer.getDocument().replace(1, 1, ", ");
		proposals = contentAssistProcessor.computeCompletionProposals(viewer, 3);
		assertEquals(List.of("pub(crate)"), displayStrings(proposals));
	}

	/**
	 * An edit earlier in the document that shifts the cursor by the same delta as
	 * the document length change is a new completion context.
	 */
	@Test
	public void testProposalsForNewWordWhenInsertedBeforeCursor(MockLanguageServerFactory factory) throws Exception {
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(nameList());
		});

		ITextViewer viewer = TestUtils.openTextViewer(TestUtils.createUniqueTestFile(project, "na"));

		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, 2);
		assertEquals(List.of("name"), displayStrings(proposals));

		// Insert "  " before "na" -> "  na" (length +2, offset +2)
		factory.getServer().setCompletionList(new CompletionList(true, List.of(createCompletionItem("name",
				CompletionItemKind.Field, new Range(new Position(0, 2), new Position(0, 4))))));
		viewer.getDocument().replace(0, 0, "  ");
		proposals = contentAssistProcessor.computeCompletionProposals(viewer, 4);
		assertEquals(List.of("name"), displayStrings(proposals));
	}

	/**
	 * A new content assist session, for example Ctrl+Space, ends the incomplete
	 * list of the previous session, so the proposals for a new word show again.
	 */
	@Test
	public void testNewSessionShowsProposalsForNewWord(MockLanguageServerFactory factory) throws Exception {
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(nameList());
		});

		final var viewer = (ISourceViewer) TestUtils.openTextViewer(TestUtils.createUniqueTestFile(project, "na"));
		final var sessions = listenToSessions(viewer);

		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, 2);
		assertEquals(List.of("name"), displayStrings(proposals));

		factory.getServer().setCompletionList(newWordList());
		viewer.getDocument().replace(2, 0, ",");
		viewer.setSelectedRange(3, 0);
		((ITextOperationTarget) viewer).doOperation(ISourceViewer.CONTENTASSIST_PROPOSALS);
		try {
			waitForAndAssertCondition("session started", TIMEOUT, () -> sessions.started.get() > 0);
			proposals = contentAssistProcessor.computeCompletionProposals(viewer, 3);
			assertEquals(List.of("pub(crate)"), displayStrings(proposals));
		} finally {
			closePopup(viewer, sessions);
		}
	}

	/**
	 * A typed trigger character starts a new completion context, so the proposals
	 * after it show, also when the list before it was incomplete.
	 */
	@Test
	public void testProposalsAfterTriggerCharacterWhenIncompleteListContinues(MockLanguageServerFactory factory)
			throws Exception {
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(new CompletionList(true, List.of(createCompletionItem("abc",
					CompletionItemKind.Variable, new Range(new Position(0, 0), new Position(0, 1))))));
			server.setCompletionTriggerChars(Set.of("."));
		});

		ITextViewer viewer = TestUtils.openTextViewer(TestUtils.createUniqueTestFile(project, "a"));

		ICompletionProposal[] proposals = contentAssistProcessor.computeCompletionProposals(viewer, 1);
		assertEquals(List.of("abc"), displayStrings(proposals));
		assertEquals(".", String.valueOf(contentAssistProcessor.getCompletionProposalAutoActivationCharacters()));

		factory.getServer().setCompletionList(new CompletionList(true, List.of(createCompletionItem("length",
				CompletionItemKind.Field, new Range(new Position(0, 2), new Position(0, 2))))));
		viewer.getDocument().replace(1, 0, ".");
		proposals = contentAssistProcessor.computeCompletionProposals(viewer, 2);
		assertEquals(List.of("length"), displayStrings(proposals));
	}

	/**
	 * Types in the editor while the proposal popup of an incomplete list is open.
	 * The processor of the editor adds the "Continue typing" item, so JFace computes
	 * the proposals again for each typed character. After the typed ",", no
	 * proposal is for the same word, so the popup closes and does not offer
	 * "pub(crate)".
	 */
	@Test
	public void testPopupClosesAfterTypedSeparator(MockLanguageServerFactory factory) throws Exception {
		factory.withConfiguration((idx, server) -> {
			server.setCompletionList(nameList());
		});

		final var viewer = (ISourceViewer) TestUtils.openTextViewer(TestUtils.createUniqueTestFile(project, "na"));
		final var sessions = listenToSessions(viewer);
		viewer.getTextWidget().forceFocus();
		viewer.setSelectedRange(2, 0);
		// The viewer takes the first key pressed in it for a scroll, which closes the
		// popup: press one before
		press(viewer, SWT.SHIFT, (char) 0);
		((ITextOperationTarget) viewer).doOperation(ISourceViewer.CONTENTASSIST_PROPOSALS);
		try {
			final var expected = List.of("name", Messages.completionIncomplete);
			waitForAndAssertCondition("popup shows the proposals for \"na\"", TIMEOUT,
					() -> assertEquals(expected, sessions.shownItems()));

			factory.getServer().setCompletionList(newWordList());
			press(viewer, ',', ',');
			waitForAndAssertCondition(TIMEOUT, () -> assertTrue(sessions.isEnded(),
					"session ended, document \"" + viewer.getDocument().get() + "\", shown " + sessions.shownItems()));
			assertEquals("na,", viewer.getDocument().get());
			assertEquals(expected, sessions.shownItems());
		} finally {
			closePopup(viewer, sessions);
		}
	}

	private static final int TIMEOUT = 5_000;

	/**
	 * @return the incomplete list of the server for the typed "na"
	 */
	private CompletionList nameList() {
		return new CompletionList(true, List.of(
				createCompletionItem("name", CompletionItemKind.Field, new Range(new Position(0, 0), new Position(0, 2)))));
	}

	/**
	 * @return the incomplete list of the server after "na,": an item for a new word
	 */
	private CompletionList newWordList() {
		return new CompletionList(true, List.of(createCompletionItem("pub(crate)", CompletionItemKind.Keyword,
				new Range(new Position(0, 3), new Position(0, 3)))));
	}

	private static CompletionItemDefaults editRangeDefaults(Range range) {
		final var defaults = new CompletionItemDefaults();
		defaults.setEditRange(Either.forLeft(range));
		return defaults;
	}

	private static List<String> displayStrings(ICompletionProposal[] proposals) {
		return Arrays.stream(proposals).map(ICompletionProposal::getDisplayString).toList();
	}

	/** Presses a key in the editor like the user, verify key listeners included. */
	private static void press(ISourceViewer viewer, int keyCode, char character) {
		final var event = new Event();
		event.widget = viewer.getTextWidget();
		event.keyCode = keyCode;
		event.character = character;
		viewer.getTextWidget().notifyListeners(SWT.KeyDown, event);
	}

	private static void closePopup(ISourceViewer viewer, Sessions sessions) {
		if (!sessions.isEnded()) {
			press(viewer, SWT.ESC, SWT.ESC);
			waitForAndAssertCondition("session ended", TIMEOUT, sessions::isEnded);
		}
		viewer.getTextWidget().getDisplay().syncExec(() -> {
			((ISourceViewerExtension4) viewer).getContentAssistantFacade().removeCompletionListener(sessions);
		});
	}

	private static Sessions listenToSessions(ISourceViewer viewer) {
		final var sessions = new Sessions();
		final ContentAssistantFacade contentAssistant = ((ISourceViewerExtension4) viewer).getContentAssistantFacade();
		assertNotNull(contentAssistant);
		contentAssistant.addCompletionListener(sessions);
		return sessions;
	}

	/**
	 * Counts the content assist sessions and records the shown proposals. JFace
	 * sends the events of a session more than once.
	 */
	private static class Sessions implements ICompletionListener {
		final AtomicInteger started = new AtomicInteger();
		final AtomicInteger ended = new AtomicInteger();
		private List<String> shownItems = List.of();

		boolean isEnded() {
			return started.get() > 0 && ended.get() >= started.get();
		}

		@Override
		public void assistSessionStarted(ContentAssistEvent event) {
			started.incrementAndGet();
		}

		@Override
		public void assistSessionEnded(ContentAssistEvent event) {
			ended.incrementAndGet();
		}

		@Override
		public void selectionChanged(@Nullable ICompletionProposal proposal, boolean smartToggle) {
		}

		/** @return the items of the open proposal popup, or the last items shown */
		List<String> shownItems() {
			for (Shell shell : UI.getDisplay().getShells()) {
				final Table table = shell.isVisible() ? TestUtils.findCompletionSelectionControl(shell) : null;
				if (table != null && table.getItemCount() > 0) {
					shownItems = Arrays.stream(table.getItems()).map(TableItem::getText).toList();
				}
			}
			return shownItems;
		}
	}
}
