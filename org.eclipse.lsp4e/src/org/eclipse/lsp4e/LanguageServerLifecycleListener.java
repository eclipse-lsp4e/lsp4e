/*******************************************************************************
 * Copyright (c) 2024 Red Hat Inc. and others.
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/
package org.eclipse.lsp4e;

import org.eclipse.jdt.annotation.NonNull;

/**
 * Listener for language server lifecycle events.
 */
public interface LanguageServerLifecycleListener {

	/**
	 * Called when the server status changes.
	 *
	 * @param wrapper the language server wrapper
	 * @param status the new server status
	 */
	void handleStatusChanged(@NonNull LanguageServerWrapper wrapper, @NonNull ServerStatus status);

	/**
	 * Called when an error occurs in the server.
	 * 
	 * @param wrapper the language server wrapper
	 * @param error the error that occurred
	 */
	default void handleError(@NonNull LanguageServerWrapper wrapper, @NonNull Throwable error) {
		// Default implementation does nothing
	}

}
