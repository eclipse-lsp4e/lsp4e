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
package org.eclipse.lsp4e;

/**
 * The lifecycle state of the language server of a {@link LanguageServerWrapper}.
 *
 * @see LanguageServerWrapper#getState()
 * @see LanguageServerWrapper#addStateListener(LanguageServerStateListener)
 * @since 0.21.0
 */
public enum LanguageServerState {

	/** The server is not started, or it was stopped. */
	STOPPED,

	/** The server is being launched or connected to, or it has not answered the {@code initialize} request yet. */
	STARTING,

	/** The server is initialized and its connection is active. */
	RUNNING,

	/** The server is shutting down in response to a stop request, but has not terminated yet. */
	STOPPING,

	/**
	 * The last start of the server failed or was cancelled, or the server terminated without being stopped, such as
	 * a server process that crashed or a connection that was lost.
	 */
	FAILED
}
