/*******************************************************************************
 * Copyright (c) 2026 vogella GmbH and others.
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package org.eclipse.lsp4e.test.edit;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.IPath;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Label;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.editors.text.TextEditor;
import org.eclipse.ui.part.FileEditorInput;

/**
 * Multi-page editor like the PDE manifest editor: a text page shows a second file next to the editor input, without
 * using LSP4E features itself.
 */
public class SecondFileMultiPageTestEditor extends MultiPageTestEditor {

	public static final String SECOND_FILE_NAME = "second.lspt"; //$NON-NLS-1$

	@Override
	protected void createPages() {
		addPage(new Label(getContainer(), SWT.NONE));
		final IFile input = getEditorInput().getAdapter(IFile.class);
		try {
			addPage(new TextEditor() {
				@Override
				protected void installCodeMiningProviders() {
					// code minings of LSP4E would connect the document themselves
				}
			}, new FileEditorInput(input.getParent().getFile(IPath.fromOSString(SECOND_FILE_NAME))));
		} catch (PartInitException e) {
			throw new IllegalStateException(e);
		}
	}

	public void showSecondFile() {
		setActivePage(1);
	}
}
