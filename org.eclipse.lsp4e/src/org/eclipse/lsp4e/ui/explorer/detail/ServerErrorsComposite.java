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

import java.util.List;

import org.eclipse.lsp4e.ui.explorer.traces.TraceEntry;
import org.eclipse.lsp4e.ui.explorer.traces.TraceManager;
import org.eclipse.swt.widgets.Composite;

/**
 * "Errors" tab: a merged, chronological view of the errors of one language server instance,
 * whether they came from a trace (a failed LSP response) or a log ({@code window/logMessage} of
 * type Error) — so that "is something wrong with this server" does not require checking two tabs.
 * Foldable like the "Traces" tab, since an error carries the same kind of multi-line JSON payload.
 */
class ServerErrorsComposite extends AbstractEntryTab {

	ServerErrorsComposite(Composite parent, String instanceKey) {
		super(parent, instanceKey, true);
	}

	@Override
	protected List<TraceEntry> snapshot() {
		return TraceManager.getInstance().getErrors(instanceKey);
	}

	@Override
	public void clearHistory() {
		TraceManager.getInstance().clearErrors(instanceKey);
	}
}
