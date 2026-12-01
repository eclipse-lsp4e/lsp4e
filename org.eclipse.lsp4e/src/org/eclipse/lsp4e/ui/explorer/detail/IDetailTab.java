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
package org.eclipse.lsp4e.ui.explorer.detail;

/**
 * A tab of {@link ServerDetailComposite}. The toolbar actions of the explorer
 * view act on the <i>active</i> tab only.
 */
public interface IDetailTab {

	/** Opens the find bar, pre-filled with the current selection when it is a single short line. */
	void openFind();

	boolean supportsFolding();

	void collapseAll();

	void expandAll();

	boolean isAllCollapsed();

	/** Scrolls to the last line; the tab then keeps following new content. */
	void scrollToEnd();

	/** Clears the history of this tab (in its backing store) and its display. */
	void clearHistory();
}
