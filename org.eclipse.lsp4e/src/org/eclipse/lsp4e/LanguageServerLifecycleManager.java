/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package org.eclipse.lsp4e;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.jdt.annotation.NonNull;

/**
 * Central manager for language server lifecycle listeners.
 * Allows listeners to be registered before the wrapper is created.
 */
public class LanguageServerLifecycleManager {

	private static final LanguageServerLifecycleManager INSTANCE = new LanguageServerLifecycleManager();

	private final List<LanguageServerLifecycleListener> globalListeners = new ArrayList<>();

	private LanguageServerLifecycleManager() {
	}

	public static LanguageServerLifecycleManager getInstance() {
		return INSTANCE;
	}

	/**
	 * Adds a global lifecycle listener that will be notified of all language server
	 * lifecycle events.
	 *
	 * @param listener the listener to add
	 */
	public void addLifecycleListener(LanguageServerLifecycleListener listener) {
		synchronized (globalListeners) {
			if (!globalListeners.contains(listener)) {
				globalListeners.add(listener);
			}
		}
	}

	/**
	 * Removes a global lifecycle listener.
	 *
	 * @param listener the listener to remove
	 */
	public void removeLifecycleListener(LanguageServerLifecycleListener listener) {
		synchronized (globalListeners) {
			globalListeners.remove(listener);
		}
	}

	/**
	 * Notifies all global listeners of a status change.
	 *
	 * @param wrapper the wrapper whose status changed
	 * @param status the new server status
	 */
	void notifyStatusChanged(@NonNull LanguageServerWrapper wrapper, @NonNull ServerStatus status) {
		List<LanguageServerLifecycleListener> listeners;
		synchronized (globalListeners) {
			listeners = new ArrayList<>(globalListeners);
		}
		for (LanguageServerLifecycleListener listener : listeners) {
			try {
				listener.handleStatusChanged(wrapper, status);
			} catch (Exception e) {
				LanguageServerPlugin.logError("Error notifying lifecycle listener", e); //$NON-NLS-1$
			}
		}
	}

	/**
	 * Notifies all global listeners of an error.
	 *
	 * @param wrapper the wrapper that encountered the error
	 * @param error the error that occurred
	 */
	void notifyError(LanguageServerWrapper wrapper, Throwable error) {
		List<LanguageServerLifecycleListener> listeners;
		synchronized (globalListeners) {
			listeners = new ArrayList<>(globalListeners);
		}
		for (LanguageServerLifecycleListener listener : listeners) {
			try {
				listener.handleError(wrapper, error);
			} catch (Exception e) {
				LanguageServerPlugin.logError("Error notifying lifecycle listener", e); //$NON-NLS-1$
			}
		}
	}
}
