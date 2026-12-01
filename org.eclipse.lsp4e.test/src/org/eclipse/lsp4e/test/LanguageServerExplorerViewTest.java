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
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.util.Collection;

import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.lsp4e.LanguageServerState;
import org.eclipse.lsp4e.LanguageServerWrapper;
import org.eclipse.lsp4e.LanguageServiceAccessor;
import org.eclipse.lsp4e.test.utils.AbstractTestWithProject;
import org.eclipse.lsp4e.test.utils.TestUtils;
import org.eclipse.lsp4e.tests.mock.MockLanguageServerFactory;
import org.eclipse.lsp4e.ui.UI;
import org.eclipse.lsp4e.ui.explorer.LanguageServerExplorerView;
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
