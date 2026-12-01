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

import org.eclipse.jdt.annotation.Nullable;

/**
 * One trace message, process log line, or error.
 * <p>
 * {@code seq} grows monotonically per instance and per stream (traces / logs / errors).
 * It lets a tab de-duplicate the history snapshot against live notifications,
 * so that nothing is lost or shown twice when a tab is created while traces
 * are still arriving.
 * </p>
 * <p>
 * {@code level}, when present, colors the entry in its tab (see the "Logs" and "Errors" tabs);
 * {@code null} for plain LSP traces, which are colored by content instead (see
 * {@code TraceViewerConfiguration}).
 * </p>
 */
public record TraceEntry(long seq, String text, @Nullable LogLevel level) {

	public TraceEntry(long seq, String text) {
		this(seq, text, null);
	}
}
