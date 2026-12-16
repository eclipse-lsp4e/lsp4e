/*******************************************************************************
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *   See git history
 *******************************************************************************/
package org.eclipse.lsp4e.internal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.eclipse.jdt.annotation.Nullable;

/**
 * Output stream to a language server whose writes do not wait for the server to read them. The bytes written up to
 * each {@link #flush()}, which is one message for the stream consumer of LSP4J, are written to the underlying stream
 * by a thread of the stream, in the order of the flushes.
 * <p>
 * A language server that does not read its input fills the pipe to it, and a write to a full pipe blocks. If the
 * thread reading the output of the server blocked so, while answering a request of the server, the server could
 * block in turn writing to its full output, and neither side would read again (eclipse-lsp4e/lsp4e#1686).
 * <p>
 * Once writing to the underlying stream failed, writes throw an {@link IOException}, and the bytes still waiting are
 * not written.
 */
public final class AsyncOutputStream extends OutputStream {

	private final OutputStream out;
	private final ThreadPoolExecutor writer;
	private volatile @Nullable IOException failure;

	/** The bytes written since the last flush, guarded by {@code this}. */
	private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

	public AsyncOutputStream(OutputStream out, String threadName) {
		this.out = out;
		// a single thread, so that the messages are written in order; it ends when idle, so that a stream that is
		// not closed does not keep it. It is never interrupted: an interrupt would close a channel stream.
		this.writer = new ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>(),
				Thread.ofPlatform().name(threadName).daemon(true).factory());
	}

	@Override
	public synchronized void write(int b) throws IOException {
		ensureNotFailed();
		buffer.write(b);
	}

	@Override
	public synchronized void write(byte[] b, int off, int len) throws IOException {
		ensureNotFailed();
		buffer.write(b, off, len);
	}

	@Override
	public synchronized void flush() throws IOException {
		ensureNotFailed();
		if (buffer.size() == 0) {
			return;
		}
		final byte[] bytes = buffer.toByteArray();
		buffer.reset();
		try {
			writer.execute(() -> writeToServer(bytes));
		} catch (RejectedExecutionException e) {
			throw new IOException("The stream to the language server is closed", e); //$NON-NLS-1$
		}
	}

	private void writeToServer(byte[] bytes) {
		if (failure != null) {
			return;
		}
		try {
			// write(byte[]), as streams such as the one of LoggingStreamConnectionProviderProxy only override it
			out.write(bytes);
			out.flush();
		} catch (IOException e) {
			failure = e;
		}
	}

	private void ensureNotFailed() throws IOException {
		final IOException e = failure;
		if (e != null) {
			throw new IOException("Writing to the language server failed", e); //$NON-NLS-1$
		}
	}

	/**
	 * Waits until the bytes flushed so far were written, or writing them failed.
	 *
	 * @return whether they were written within the given time
	 */
	public boolean awaitWritten(long timeout, TimeUnit unit) throws InterruptedException {
		final var written = new CompletableFuture<@Nullable Void>();
		try {
			writer.execute(() -> written.complete(null));
		} catch (RejectedExecutionException e) {
			return false;
		}
		try {
			written.get(timeout, unit);
			return true;
		} catch (ExecutionException | TimeoutException e) {
			return false;
		}
	}

	/**
	 * Refuses further writes; the bytes already flushed are still written. Does not close the underlying stream,
	 * which belongs to the connection to the server.
	 */
	@Override
	public void close() {
		writer.shutdown();
	}
}
