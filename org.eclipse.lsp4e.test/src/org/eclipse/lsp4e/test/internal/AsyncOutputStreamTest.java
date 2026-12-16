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
package org.eclipse.lsp4e.test.internal;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.eclipse.lsp4e.internal.AsyncOutputStream;
import org.junit.jupiter.api.Test;

public class AsyncOutputStreamTest {

	/** A stream to a server that reads its input only once released. */
	private static final class BlockingOutputStream extends OutputStream {
		final CountDownLatch released = new CountDownLatch(1);
		final ByteArrayOutputStream written = new ByteArrayOutputStream();

		@Override
		public void write(int b) throws IOException {
			write(new byte[] { (byte) b }, 0, 1);
		}

		@Override
		public void write(byte[] b, int off, int len) throws IOException {
			try {
				released.await();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new IOException(e);
			}
			synchronized (written) {
				written.write(b, off, len);
			}
		}

		String written() {
			synchronized (written) {
				return written.toString(US_ASCII);
			}
		}
	}

	private static void send(OutputStream stream, String message) throws IOException {
		stream.write(message.getBytes(US_ASCII));
		stream.flush();
	}

	@Test
	public void testMessagesAreSentInOrderWithoutWaitingForTheServerToRead() throws Exception {
		final var server = new BlockingOutputStream();
		final var stream = new AsyncOutputStream(server, "test-writer");
		try {
			send(stream, "first");
			send(stream, "second");
			assertEquals("", server.written());

			server.released.countDown();
			assertTrue(stream.awaitWritten(5, TimeUnit.SECONDS));
			assertEquals("firstsecond", server.written());
		} finally {
			server.released.countDown();
			stream.close();
		}
	}

	@Test
	public void testAFailedWriteFailsTheStream() throws Exception {
		final var brokenPipe = new IOException("broken pipe");
		final var stream = new AsyncOutputStream(new OutputStream() {
			@Override
			public void write(int b) throws IOException {
				throw brokenPipe;
			}
		}, "test-writer");
		try {
			send(stream, "message");
			assertTrue(stream.awaitWritten(5, TimeUnit.SECONDS));
			final IOException e = assertThrows(IOException.class, () -> send(stream, "next"));
			assertSame(brokenPipe, e.getCause());
		} finally {
			stream.close();
		}
	}
}
