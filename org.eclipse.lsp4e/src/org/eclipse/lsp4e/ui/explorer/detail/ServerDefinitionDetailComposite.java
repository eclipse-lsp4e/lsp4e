/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *  Angelo ZERR (IBM Inc.) - initial implementation
 *******************************************************************************/
package org.eclipse.lsp4e.ui.explorer.detail;

import org.eclipse.core.runtime.content.IContentType;
import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.jface.resource.JFaceColors;
import org.eclipse.lsp4e.ContentTypeToLanguageServerDefinition;
import org.eclipse.lsp4e.LanguageServerWrapper;
import org.eclipse.lsp4e.LanguageServersRegistry;
import org.eclipse.lsp4e.LanguageServersRegistry.LanguageServerDefinition;
import org.eclipse.lsp4e.LanguageServiceAccessor;
import org.eclipse.lsp4e.ServerTrace;
import org.eclipse.lsp4e.ui.Messages;
import org.eclipse.lsp4e.ui.explorer.traces.TraceManager;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;
import org.eclipse.ui.dialogs.PreferencesUtil;

/**
 * Detail composite for <b>one language server definition</b>: id, label, singleton flag, trace
 * level and the content-type to language-id mappings that trigger it.
 */
public class ServerDefinitionDetailComposite extends Composite {

	/** Id of the platform's "General &gt; Content Types" preference page. */
	private static final String CONTENT_TYPES_PREFERENCE_PAGE_ID = "org.eclipse.ui.preferencePages.ContentTypes"; //$NON-NLS-1$

	private final LanguageServerDefinition definition;
	private Combo traceLevelCombo;

	public ServerDefinitionDetailComposite(Composite parent, LanguageServerDefinition definition) {
		super(parent, SWT.NONE);
		this.definition = definition;
		GridLayoutFactory.swtDefaults().numColumns(2).applyTo(this);

		addRow(Messages.explorer_def_label, definition.label);
		addRow(Messages.explorer_def_id, definition.id);

		Label singletonLabel = new Label(this, SWT.NONE);
		singletonLabel.setText(Messages.explorer_def_singleton);
		GridDataFactory.swtDefaults().align(SWT.LEFT, SWT.TOP).applyTo(singletonLabel);
		Button singletonCheckbox = new Button(this, SWT.CHECK);
		singletonCheckbox.setSelection(definition.isSingleton);
		singletonCheckbox.setEnabled(false);

		addRow(Messages.explorer_def_stopTimeout, String.valueOf(definition.lastDocumentDisconnectedTimeout));

		addTraceLevelRow(definition);

		Label mappingsLabel = new Label(this, SWT.NONE);
		mappingsLabel.setText(Messages.explorer_def_mappings);
		GridDataFactory.swtDefaults().span(2, 1).applyTo(mappingsLabel);

		Table table = new Table(this, SWT.BORDER | SWT.FULL_SELECTION);
		table.setHeaderVisible(true);
		table.setLinesVisible(true);
		GridDataFactory.fillDefaults().grab(true, true).span(2, 1).applyTo(table);

		TableColumn contentTypeColumn = new TableColumn(table, SWT.NONE);
		contentTypeColumn.setText(Messages.explorer_def_contentType);
		contentTypeColumn.setWidth(300);
		TableColumn languageIdColumn = new TableColumn(table, SWT.NONE);
		languageIdColumn.setText(Messages.explorer_def_languageId);
		languageIdColumn.setWidth(150);

		for (ContentTypeToLanguageServerDefinition mapping : LanguageServersRegistry.getInstance()
				.getContentTypeToLSPExtensions()) {
			if (!mapping.getValue().equals(definition)) {
				continue;
			}
			IContentType contentType = mapping.getKey();
			String languageId = definition.languageIdMappings.get(contentType);
			TableItem item = new TableItem(table, SWT.NONE);
			item.setText(0, contentType.getName());
			item.setText(1, languageId != null ? languageId : ""); //$NON-NLS-1$
			item.setData(contentType);
			item.setForeground(0, JFaceColors.getHyperlinkText(getDisplay()));
		}

		// Content type names act as links to the "Content Types" preference page.
		table.addListener(SWT.MouseUp, e -> {
			TableItem item = table.getItem(new Point(e.x, e.y));
			if (item != null && item.getBounds(0).contains(e.x, e.y) && item.getData() instanceof IContentType contentType) {
				openContentTypePreferencePage(contentType);
			}
		});
		table.addListener(SWT.MouseMove, e -> {
			TableItem item = table.getItem(new Point(e.x, e.y));
			boolean overLink = item != null && item.getBounds(0).contains(e.x, e.y);
			table.setCursor(overLink ? getDisplay().getSystemCursor(SWT.CURSOR_HAND) : null);
		});
	}

	/**
	 * Opens the platform "Content Types" preference page, pre-selecting {@code contentType} on a
	 * best-effort basis (depends on that page's support for {@code applyData}, which is not
	 * guaranteed API): the page always opens regardless.
	 */
	private void openContentTypePreferencePage(IContentType contentType) {
		PreferencesUtil.createPreferenceDialogOn(getShell(), CONTENT_TYPES_PREFERENCE_PAGE_ID, null,
				contentType.getId()).open();
	}

	/**
	 * Trace level: a server-definition-wide setting (see {@link TraceManager}), applied
	 * immediately to every currently running instance of this definition.
	 */
	private void addTraceLevelRow(LanguageServerDefinition definition) {
		Label label = new Label(this, SWT.NONE);
		label.setText(Messages.explorer_info_traceLevel);
		label.setToolTipText(Messages.explorer_info_traceLevelTooltip);
		GridDataFactory.swtDefaults().align(SWT.LEFT, SWT.CENTER).applyTo(label);

		traceLevelCombo = new Combo(this, SWT.READ_ONLY | SWT.DROP_DOWN);
		traceLevelCombo.setToolTipText(Messages.explorer_info_traceLevelTooltip);
		for (ServerTrace trace : ServerTrace.values()) {
			traceLevelCombo.add(trace.name());
		}
		refreshTraceLevel();
		traceLevelCombo.addListener(SWT.Selection, e -> {
			ServerTrace selected = ServerTrace.values()[traceLevelCombo.getSelectionIndex()];
			TraceManager.getInstance().setTraceLevel(definition.id, selected);
			for (LanguageServerWrapper wrapper : LanguageServiceAccessor.getStartedWrappers(null, false)) {
				if (wrapper.serverDefinition.equals(definition)) {
					wrapper.setTrace(selected);
				}
			}
		});
		GridDataFactory.swtDefaults().align(SWT.LEFT, SWT.CENTER).applyTo(traceLevelCombo);
	}

	/** Synchronizes the trace level combo with {@link TraceManager} (e.g. after enabling trace from a tab). */
	public void refreshTraceLevel() {
		if (!traceLevelCombo.isDisposed()) {
			traceLevelCombo.select(TraceManager.getInstance().getTraceLevel(definition.id).ordinal());
		}
	}

	private void addRow(String label, String value) {
		Label l = new Label(this, SWT.NONE);
		l.setText(label);
		Label v = new Label(this, SWT.WRAP);
		v.setText(value);
		GridDataFactory.fillDefaults().grab(true, false).applyTo(v);
	}
}
