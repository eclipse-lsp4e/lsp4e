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

import java.util.Arrays;
import java.util.Collection;
import java.util.List;

import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.lsp4e.LanguageServerState;
import org.eclipse.lsp4e.LanguageServerWrapper;
import org.eclipse.lsp4e.LanguageServiceAccessor;
import org.eclipse.lsp4e.test.utils.AbstractTestWithProject;
import org.eclipse.lsp4e.test.utils.TestUtils;
import org.eclipse.lsp4e.tests.mock.MockLanguageServerFactory;
import org.eclipse.lsp4e.ui.LanguageServersView;
import org.eclipse.lsp4e.ui.UI;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Table;
import org.eclipse.ui.IViewPart;
import org.junit.jupiter.api.Test;

public class LanguageServersViewTest extends AbstractTestWithProject {

	private static final String INITIAL_PROJECT_COLUMN = "Initial Project";

	@Test
	public void showsTheServersThatAreStartingOrRunning(MockLanguageServerFactory factory) throws Exception {
		// the server answers the initialize request late, so that it is starting for a while
		factory.withConfiguration((idx, server) -> server.setTimeToProceedQueries(3_000));
		final IViewPart view = UI.getActivePage().showView(LanguageServersView.ID);
		try {
			final Table table = findTable(view.getSite().getShell());
			assertNotNull(table);

			// without a capabilities predicate, which would wait for the server to be initialized
			final Collection<LanguageServerWrapper> wrappers = LanguageServiceAccessor
					.getLSWrappers(TestUtils.createFile(project, "shouldUseExtension.lspt", ""), null);
			assertEquals(1, wrappers.size());
			final LanguageServerWrapper wrapper = wrappers.iterator().next();

			waitForAndAssertCondition(2_000, () -> initialProjects(table).contains(project.getName()));
			assertEquals(LanguageServerState.STARTING, wrapper.getState());

			waitForAndAssertCondition(10_000, () -> wrapper.getState() == LanguageServerState.RUNNING);
			waitForAndAssertCondition(2_000, () -> initialProjects(table).contains(project.getName()));

			wrapper.stop();
			waitForAndAssertCondition(2_000, () -> !initialProjects(table).contains(project.getName()));
		} finally {
			UI.getActivePage().hideView(view);
		}
	}

	private static List<String> initialProjects(Table table) {
		return Arrays.stream(table.getItems()).map(item -> item.getText(1)).toList();
	}

	private static @Nullable Table findTable(Control control) {
		if (control instanceof Table table && table.getColumnCount() > 1
				&& INITIAL_PROJECT_COLUMN.equals(table.getColumn(1).getText())) {
			return table;
		}
		if (control instanceof Composite composite) {
			for (final Control child : composite.getChildren()) {
				final Table table = findTable(child);
				if (table != null) {
					return table;
				}
			}
		}
		return null;
	}
}
