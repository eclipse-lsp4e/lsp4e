/*******************************************************************************
 * Copyright (c) 2026 Avaloq Group AG.
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *   Avaloq Group AG - initial implementation
 *******************************************************************************/
package org.eclipse.lsp4e.test;

import static org.eclipse.lsp4e.test.utils.TestUtils.waitForAndAssertCondition;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collection;

import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jface.text.Document;
import org.eclipse.jface.text.TextViewer;
import org.eclipse.lsp4e.LanguageServerState;
import org.eclipse.lsp4e.LanguageServerWrapper;
import org.eclipse.lsp4e.LanguageServiceAccessor;
import org.eclipse.lsp4e.test.utils.AbstractTestWithProject;
import org.eclipse.lsp4e.test.utils.TestUtils;
import org.eclipse.lsp4e.tests.mock.MockLanguageServerFactory;
import org.eclipse.lsp4e.ui.UI;
import org.eclipse.lsp4e.ui.explorer.LanguageServerExplorerView;
import org.eclipse.lsp4e.ui.explorer.detail.FindReplaceOverlay;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.ToolBar;
import org.eclipse.swt.widgets.ToolItem;
import org.eclipse.swt.widgets.Tree;
import org.eclipse.swt.widgets.TreeItem;
import org.eclipse.ui.IViewPart;
import org.junit.jupiter.api.Test;

public class LanguageServerExplorerViewTest extends AbstractTestWithProject {

	@Test
	public void showsTheServerAndItsState(MockLanguageServerFactory factory) throws Exception {
		// the server answers the initialize request late, so that it is starting for a while
		factory.withConfiguration((idx, server) -> server.setTimeToProceedQueries(3_000));
		final IViewPart view = UI.getActivePage().showView(LanguageServerExplorerView.ID);
		try {
			final Tree tree = ((LanguageServerExplorerView) view).getTreeViewer().getTree();
			assertNotNull(tree);

			final Collection<LanguageServerWrapper> wrappers = LanguageServiceAccessor
					.getLSWrappers(TestUtils.createFile(project, "shouldUseExtension.lspt", ""), null);
			assertEquals(1, wrappers.size());
			final LanguageServerWrapper wrapper = wrappers.iterator().next();

			waitForAndAssertCondition(2_000, () -> labelOf(tree, wrapper).contains("[Starting]"));
			assertEquals(LanguageServerState.STARTING, wrapper.getState());

			waitForAndAssertCondition(10_000, () -> wrapper.getState() == LanguageServerState.RUNNING);
			waitForAndAssertCondition(2_000, () -> labelOf(tree, wrapper).contains("[Running]"));

			// the server also answers the shutdown request late, so that it is observably STOPPING for a while
			wrapper.stop();
			waitForAndAssertCondition(2_000, () -> labelOf(tree, wrapper).contains("[Stopping]"));

			waitForAndAssertCondition(10_000, () -> wrapper.getState() == LanguageServerState.STOPPED);
			waitForAndAssertCondition(2_000, () -> labelOf(tree, wrapper).contains("[Stopped]"));
		} finally {
			UI.getActivePage().hideView(view);
		}
	}

	@Test
	public void enablingRegexAfterWholeWordInFindOverlayDoesNotFail() {
		final Shell shell = new Shell(UI.getDisplay());
		try {
			shell.setLayout(new GridLayout(1, false));
			final TextViewer viewer = new TextViewer(shell, SWT.NONE);
			viewer.setDocument(new Document("foo bar foobar"));
			final FindReplaceOverlay overlay = new FindReplaceOverlay(shell, viewer);
			overlay.open("foo");

			final ToolItem wordButton = findToolItem(overlay, "Ab");
			final ToolItem regexButton = findToolItem(overlay, ".*");
			assertNotNull(wordButton);
			assertNotNull(regexButton);

			wordButton.setSelection(true);
			wordButton.notifyListeners(SWT.Selection, new Event());
			assertTrue(wordButton.getSelection());

			regexButton.setSelection(true);
			regexButton.notifyListeners(SWT.Selection, new Event());
			assertFalse(wordButton.getSelection());
			assertFalse(wordButton.isEnabled());
		} finally {
			shell.dispose();
		}
	}

	private static @Nullable ToolItem findToolItem(FindReplaceOverlay overlay, String text) {
		for (final Control child : overlay.getChildren()) {
			if (child instanceof ToolBar toolBar) {
				for (final ToolItem item : toolBar.getItems()) {
					if (text.equals(item.getText())) {
						return item;
					}
				}
			}
		}
		return null;
	}

	/** @return the tree item's text for the instance of {@code wrapper}, or an empty string if not shown yet */
	private static String labelOf(Tree tree, LanguageServerWrapper wrapper) {
		final TreeItem item = findItem(tree, wrapper);
		return item == null ? "" : item.getText();
	}

	private static @Nullable TreeItem findItem(Tree tree, LanguageServerWrapper wrapper) {
		for (final TreeItem definitionItem : tree.getItems()) {
			for (final TreeItem instanceItem : definitionItem.getItems()) {
				if (wrapper.equals(instanceItem.getData())) {
					return instanceItem;
				}
			}
		}
		return null;
	}
}
