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
 * "Logs" tab: {@code window/logMessage} notifications of one language server instance, colored by
 * severity (see {@code AbstractEntryTab}).
 */
class ServerLogsComposite extends AbstractEntryTab {

	ServerLogsComposite(Composite parent, String instanceKey) {
		super(parent, instanceKey, false);
	}

	@Override
	protected List<TraceEntry> snapshot() {
		return TraceManager.getInstance().getProcessLogs(instanceKey);
	}

	@Override
	public void clearHistory() {
		TraceManager.getInstance().clearProcessLogs(instanceKey);
	}
}
