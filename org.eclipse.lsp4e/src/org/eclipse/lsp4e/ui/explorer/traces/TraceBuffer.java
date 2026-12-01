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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.eclipse.jdt.annotation.Nullable;

/**
 * Bounded, thread-safe history of the entries of one stream (traces or process
 * logs) of one language server instance.
 * <p>
 * The buffer is bounded both by number of entries and by total characters: a
 * single {@code didOpen} or symbol response can weigh several MB, so counting
 * entries alone does not bound memory.
 * </p>
 */
final class TraceBuffer {

	private final ArrayDeque<TraceEntry> entries = new ArrayDeque<>();
	private final int maxEntries;
	private final long maxChars;
	private long nextSeq;
	private long chars;

	TraceBuffer(int maxEntries, long maxChars) {
		this.maxEntries = maxEntries;
		this.maxChars = maxChars;
	}

	/**
	 * Adds an entry and runs {@code onAdded} <b>while holding the lock</b>, so that
	 * listeners are notified in sequence order even when several LSP threads add
	 * entries concurrently. Listeners must therefore be cheap (enqueue only).
	 */
	synchronized TraceEntry add(String text, @Nullable LogLevel level, Consumer<TraceEntry> onAdded) {
		TraceEntry entry = new TraceEntry(nextSeq++, text, level);
		entries.addLast(entry);
		chars += text.length();
		while (entries.size() > 1 && (entries.size() > maxEntries || chars > maxChars)) {
			chars -= entries.removeFirst().text().length();
		}
		onAdded.accept(entry);
		return entry;
	}

	synchronized List<TraceEntry> snapshot() {
		return new ArrayList<>(entries);
	}

	/**
	 * Empties the buffer and runs {@code onCleared} under the lock, so that the
	 * "cleared" notification is ordered relative to the additions. The sequence
	 * counter keeps growing.
	 */
	synchronized void clear(Runnable onCleared) {
		entries.clear();
		chars = 0;
		onCleared.run();
	}
}
