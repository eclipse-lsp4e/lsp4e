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
 * Server trace level for LSP communication logging. Compatible with VSCode and
 * lsp4ij trace levels.
 */
public enum ServerTrace {
	/**
	 * No tracing.
	 */
	off,

	/**
	 * Trace messages only (method names and IDs).
	 */
	messages,

	/**
	 * Verbose tracing (includes full JSON params and results).
	 */
	verbose;
}
