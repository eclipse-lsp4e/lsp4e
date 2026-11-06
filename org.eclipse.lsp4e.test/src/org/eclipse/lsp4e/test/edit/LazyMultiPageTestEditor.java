/*******************************************************************************
 * Copyright (c) 2026 vogella GmbH and others.
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package org.eclipse.lsp4e.test.edit;

import org.eclipse.core.filebuffers.FileBuffers;
import org.eclipse.core.filebuffers.LocationKind;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Label;

/**
 * Multi-page editor that loads the file buffer of its input only on request, like form editors creating their
 * source page on first use.
 */
public class LazyMultiPageTestEditor extends MultiPageTestEditor {

	private IPath bufferPath;

	@Override
	protected void createPages() {
		addPage(new Label(getContainer(), SWT.NONE));
	}

	@Override
	public void addSourcePage() {
		final IPath path = getEditorInput().getAdapter(IFile.class).getFullPath();
		try {
			FileBuffers.getTextFileBufferManager().connect(path, LocationKind.IFILE, null);
		} catch (CoreException e) {
			throw new IllegalStateException(e);
		}
		bufferPath = path;
	}

	@Override
	public void dispose() {
		if (bufferPath != null) {
			try {
				FileBuffers.getTextFileBufferManager().disconnect(bufferPath, LocationKind.IFILE, null);
			} catch (CoreException e) {
				// editor is closing anyway
			}
		}
		super.dispose();
	}
}
