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
 * Notified when the {@link LanguageServerState} of a language server changes.
 * <p>
 * The notifications of a server are delivered in the order of its changes, on a background thread and never while
 * the server holds a lock, so a listener may query the server. A state can be passed by without notification when it
 * lasts only briefly, so a listener sees the state at the time of the notification rather than every step.
 *
 * @see LanguageServerWrapper#addStateListener(LanguageServerStateListener)
 * @since 0.21.0
 */
@FunctionalInterface
public interface LanguageServerStateListener {

	/**
	 * Called when the state of a language server changed.
	 *
	 * @param wrapper
	 *            the wrapper of the language server
	 * @param oldState
	 *            the state notified before, {@link LanguageServerState#STOPPED} for the first notification
	 * @param newState
	 *            the new state
	 */
	void stateChanged(LanguageServerWrapper wrapper, LanguageServerState oldState, LanguageServerState newState);
}
