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
package org.eclipse.lsp4e.ui.explorer.traces;

import java.util.List;

import org.eclipse.jface.text.source.SourceViewerConfiguration;
import org.eclipse.lsp4e.ui.explorer.detail.AbstractEntryTab;
import org.eclipse.swt.widgets.Composite;

/**
 * "Traces" tab: LSP traces of one language server instance, with folding and error coloring.
 */
public class TracesComposite extends AbstractEntryTab {

	public TracesComposite(Composite parent, String instanceKey) {
		super(parent, instanceKey, true);
	}

	@Override
	protected SourceViewerConfiguration createViewerConfiguration() {
		return new TraceViewerConfiguration();
	}

	@Override
	protected List<TraceEntry> snapshot() {
		return TraceManager.getInstance().getTraces(instanceKey);
	}

	@Override
	public void clearHistory() {
		TraceManager.getInstance().clearTraces(instanceKey);
	}
}
