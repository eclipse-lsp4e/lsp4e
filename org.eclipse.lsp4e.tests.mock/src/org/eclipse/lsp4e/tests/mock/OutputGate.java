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
package org.eclipse.lsp4e.tests.mock;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Holds back what the client writes to a mock language server while it is closed, like a language server that does
 * not read its input, so that the writes of the client block as on a full pipe.
 */
public final class OutputGate {

	private volatile CountDownLatch open = new CountDownLatch(0);
	private volatile CountDownLatch writeBlocked = new CountDownLatch(1);

	/**
	 * Makes the writes from now on wait until {@link #open()}.
	 */
	public void close() {
		writeBlocked = new CountDownLatch(1);
		open = new CountDownLatch(1);
	}

	/**
	 * Lets the writes through again, including the ones waiting.
	 */
	public void open() {
		open.countDown();
	}

	/**
	 * Waits until a write waits at the closed gate.
	 *
	 * @return whether one did within the given time
	 */
	public boolean awaitBlockedWrite(long timeout, TimeUnit unit) throws InterruptedException {
		return writeBlocked.await(timeout, unit);
	}

	OutputStream wrap(OutputStream out) {
		return new FilterOutputStream(out) {
			@Override
			public void write(int b) throws IOException {
				pass();
				out.write(b);
			}

			@Override
			public void write(byte[] b, int off, int len) throws IOException {
				pass();
				out.write(b, off, len);
			}
		};
	}

	private void pass() throws InterruptedIOException {
		final CountDownLatch latch = open;
		if (latch.getCount() > 0) {
			writeBlocked.countDown();
			try {
				latch.await();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new InterruptedIOException();
			}
		}
	}
}
