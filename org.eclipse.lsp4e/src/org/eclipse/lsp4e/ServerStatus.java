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

/**
 * Language server status.
 */
public enum ServerStatus {
	
	none, // initial status
	starting, // The language server process is starting
	started, // The language server is started without error
	stopping, // The language server is stopping
	stopped // The language server is stopped with or without error
	
}
