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

import java.util.Arrays;
import java.util.regex.PatternSyntaxException;

import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.jface.resource.JFaceResources;
import org.eclipse.jface.preference.JFacePreferences;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.DocumentEvent;
import org.eclipse.jface.text.FindReplaceDocumentAdapter;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IDocumentListener;
import org.eclipse.jface.text.IRegion;
import org.eclipse.jface.text.ITextViewer;
import org.eclipse.jface.text.ITextViewerExtension5;
import org.eclipse.jface.text.Region;
import org.eclipse.lsp4e.LanguageServerPlugin;
import org.eclipse.lsp4e.ui.Messages;
import org.eclipse.osgi.util.NLS;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Text;
import org.eclipse.swt.widgets.ToolBar;
import org.eclipse.swt.widgets.ToolItem;
import org.eclipse.ui.ISharedImages;
import org.eclipse.ui.PlatformUI;

/**
 * Find bar for a text viewer (case / whole word / regex, "i of N" counter).
 * <p>
 * It works directly on the viewer's <b>model document</b> with
 * {@link FindReplaceDocumentAdapter}: all matches are computed once (offsets and
 * lengths), and previous/next navigate in that list. This avoids widget-vs-model
 * offset issues when regions are folded, and gives a real match counter.
 * Matches inside collapsed regions are exposed (expanded) when selected.
 * </p>
 * Counting is capped at {@link #MAX_MATCHES}; navigation then covers the first
 * {@link #MAX_MATCHES} matches only.
 */
public class FindReplaceOverlay extends Composite {

	private static final int MAX_MATCHES = 10_000;
	private static final int RECOUNT_DELAY_MS = 250;

	private final ITextViewer viewer;
	private final Display display;
	private final GridData layoutData = GridDataFactory.fillDefaults().grab(true, false).create();

	private Text searchText;
	private Label resultLabel;
	private ToolItem caseButton;
	private ToolItem wordButton;
	private ToolItem regexButton;

	private int[] matchOffsets = new int[0];
	private int[] matchLengths = new int[0];
	private int matchCount;
	private boolean countCapped;
	private boolean invalidPattern;
	private boolean dirty = true;
	private boolean recountScheduled;

	private final IDocumentListener documentListener = new IDocumentListener() {
		@Override
		public void documentAboutToBeChanged(DocumentEvent event) {
			// nothing to do
		}

		@Override
		public void documentChanged(DocumentEvent event) {
			dirty = true;
			if (isVisible()) {
				scheduleRecount();
			}
		}
	};

	public FindReplaceOverlay(Composite parent, ITextViewer viewer) {
		super(parent, SWT.NONE);
		this.viewer = viewer;
		this.display = parent.getDisplay();

		GridLayoutFactory.fillDefaults().numColumns(4).margins(6, 3).spacing(4, 0).applyTo(this);
		layoutData.exclude = true;
		setLayoutData(layoutData);
		setVisible(false);

		createSearchField();
		createResultLabel();
		createActionButtons();
		createCloseButton();

		IDocument document = viewer.getDocument();
		if (document != null) {
			document.addDocumentListener(documentListener);
		}
		addDisposeListener(e -> {
			IDocument doc = viewer.getDocument();
			if (doc != null) {
				doc.removeDocumentListener(documentListener);
			}
		});
	}

	private void createSearchField() {
		searchText = new Text(this, SWT.SINGLE | SWT.SEARCH | SWT.ICON_SEARCH | SWT.ICON_CANCEL);
		GridDataFactory.fillDefaults().grab(true, false).hint(250, SWT.DEFAULT).applyTo(searchText);
		searchText.setMessage(Messages.explorer_find_placeholder);
		// Typing jumps to the first match at/after the current selection
		searchText.addModifyListener(e -> {
			dirty = true;
			navigate(true, true);
		});
		searchText.addListener(SWT.KeyDown, e -> {
			if (e.keyCode == SWT.CR || e.keyCode == SWT.KEYPAD_CR) {
				navigate((e.stateMask & SWT.SHIFT) == 0, false);
				e.doit = false;
			} else if (e.keyCode == SWT.ESC) {
				close();
				e.doit = false;
			}
		});
	}

	private void createResultLabel() {
		resultLabel = new Label(this, SWT.NONE);
		GridDataFactory.fillDefaults().hint(90, SWT.DEFAULT).align(SWT.BEGINNING, SWT.CENTER).applyTo(resultLabel);
	}

	private void createActionButtons() {
		ToolBar toolbar = new ToolBar(this, SWT.FLAT);

		ToolItem previous = new ToolItem(toolbar, SWT.PUSH);
		previous.setText("\u2191"); //$NON-NLS-1$
		previous.setToolTipText(Messages.explorer_find_previousTooltip);
		previous.addListener(SWT.Selection, e -> navigate(false, false));

		ToolItem next = new ToolItem(toolbar, SWT.PUSH);
		next.setText("\u2193"); //$NON-NLS-1$
		next.setToolTipText(Messages.explorer_find_nextTooltip);
		next.addListener(SWT.Selection, e -> navigate(true, false));

		new ToolItem(toolbar, SWT.SEPARATOR);

		caseButton = createToggle(toolbar, "Aa", Messages.explorer_find_matchCase); //$NON-NLS-1$
		wordButton = createToggle(toolbar, "Ab", Messages.explorer_find_matchWholeWord); //$NON-NLS-1$
		// whole word and regex cannot be combined: FindReplaceDocumentAdapter.find() asserts against it.
		// Update wordButton before navigate() runs so recount() never observes both enabled.
		regexButton = new ToolItem(toolbar, SWT.CHECK);
		regexButton.setText(".*"); //$NON-NLS-1$
		regexButton.setToolTipText(Messages.explorer_find_useRegex);
		regexButton.addListener(SWT.Selection, e -> {
			boolean useRegex = regexButton.getSelection();
			if (useRegex) {
				wordButton.setSelection(false);
			}
			wordButton.setEnabled(!useRegex);
			dirty = true;
			navigate(true, true);
		});
	}

	private ToolItem createToggle(ToolBar toolbar, String text, String tooltip) {
		ToolItem item = new ToolItem(toolbar, SWT.CHECK);
		item.setText(text);
		item.setToolTipText(tooltip);
		item.addListener(SWT.Selection, e -> {
			dirty = true;
			navigate(true, true);
		});
		return item;
	}

	private void createCloseButton() {
		ToolBar closeToolbar = new ToolBar(this, SWT.FLAT);
		ToolItem close = new ToolItem(closeToolbar, SWT.PUSH);
		close.setImage(PlatformUI.getWorkbench().getSharedImages().getImage(ISharedImages.IMG_ELCL_REMOVE));
		close.setToolTipText(Messages.explorer_find_closeTooltip);
		close.addListener(SWT.Selection, e -> close());
	}

	/**
	 * Shows the bar and gives focus to the search field.
	 *
	 * @param initialText text to search for, or {@code null} to keep the previous one
	 */
	public void open(String initialText) {
		layoutData.exclude = false;
		setVisible(true);
		getParent().layout(true, true);
		if (initialText != null) {
			searchText.setText(initialText);
		}
		searchText.setFocus();
		searchText.selectAll();
		dirty = true;
		recount();
		updateLabel();
	}

	public void close() {
		setVisible(false);
		layoutData.exclude = true;
		getParent().layout(true, true);
		viewer.getTextWidget().setFocus();
	}

	// ---- searching ------------------------------------------------------

	private void scheduleRecount() {
		if (recountScheduled) {
			return;
		}
		recountScheduled = true;
		display.timerExec(RECOUNT_DELAY_MS, () -> {
			recountScheduled = false;
			if (!isDisposed() && isVisible()) {
				recount();
				updateLabel();
			}
		});
	}

	/** Computes all matches (offsets and lengths, in model coordinates). */
	private void recount() {
		dirty = false;
		matchCount = 0;
		countCapped = false;
		invalidPattern = false;
		String query = searchText.getText();
		IDocument document = viewer.getDocument();
		if (query.isEmpty() || document == null) {
			return;
		}
		int[] offsets = new int[64];
		int[] lengths = new int[64];
		boolean caseSensitive = caseButton.getSelection();
		boolean useRegex = regexButton.getSelection();
		boolean wholeWord = !useRegex && wordButton.getSelection();
		try {
			FindReplaceDocumentAdapter adapter = new FindReplaceDocumentAdapter(document);
			int offset = 0;
			while (offset < document.getLength()) {
				IRegion match = adapter.find(offset, query, true, caseSensitive, wholeWord, useRegex);
				if (match == null) {
					break;
				}
				if (matchCount == offsets.length) {
					offsets = Arrays.copyOf(offsets, matchCount * 2);
					lengths = Arrays.copyOf(lengths, matchCount * 2);
				}
				offsets[matchCount] = match.getOffset();
				lengths[matchCount] = match.getLength();
				matchCount++;
				if (matchCount >= MAX_MATCHES) {
					countCapped = true;
					break;
				}
				// zero-length regex matches must not loop forever
				offset = match.getOffset() + Math.max(1, match.getLength());
			}
		} catch (PatternSyntaxException e) {
			invalidPattern = true;
			matchCount = 0;
		} catch (BadLocationException e) {
			LanguageServerPlugin.logError(e);
			matchCount = 0;
		}
		matchOffsets = offsets;
		matchLengths = lengths;
	}

	private void navigate(boolean forward, boolean fromSelectionStart) {
		if (searchText.getText().isEmpty()) {
			matchCount = 0;
			dirty = true;
			updateLabel();
			return;
		}
		if (dirty) {
			recount();
		}
		if (matchCount == 0) {
			updateLabel();
			return;
		}
		Point selection = viewer.getSelectedRange();
		int index;
		if (forward) {
			int from = (!fromSelectionStart && selection.y > 0) ? selection.x + 1 : selection.x;
			index = firstMatchAtOrAfter(from);
			if (index < 0) {
				index = 0; // wrap around
			}
		} else {
			index = lastMatchBefore(selection.x);
			if (index < 0) {
				index = matchCount - 1; // wrap around
			}
		}
		reveal(index);
	}

	private void reveal(int index) {
		int offset = matchOffsets[index];
		int length = matchLengths[index];
		if (viewer instanceof ITextViewerExtension5 extension) {
			extension.exposeModelRange(new Region(offset, length)); // expands folded regions
		}
		viewer.setSelectedRange(offset, length);
		viewer.revealRange(offset, length);
		updateLabel();
	}

	/** @return the index of the first match starting at or after {@code offset}, or -1 */
	private int firstMatchAtOrAfter(int offset) {
		int low = 0;
		int high = matchCount;
		while (low < high) {
			int mid = (low + high) >>> 1;
			if (matchOffsets[mid] < offset) {
				low = mid + 1;
			} else {
				high = mid;
			}
		}
		return low < matchCount ? low : -1;
	}

	/** @return the index of the last match starting before {@code offset}, or -1 */
	private int lastMatchBefore(int offset) {
		int first = firstMatchAtOrAfter(offset);
		int index = first < 0 ? matchCount - 1 : first - 1;
		return index >= 0 ? index : -1;
	}

	/** @return the index of the match equal to the current selection, or -1 */
	private int currentIndex() {
		Point selection = viewer.getSelectedRange();
		int index = Arrays.binarySearch(matchOffsets, 0, matchCount, selection.x);
		return index >= 0 && matchLengths[index] == selection.y ? index : -1;
	}

	private void updateLabel() {
		if (isDisposed()) {
			return;
		}
		if (searchText.getText().isEmpty()) {
			resultLabel.setText(""); //$NON-NLS-1$
			resultLabel.setForeground(null);
			return;
		}
		if (invalidPattern || matchCount == 0) {
			resultLabel.setText(invalidPattern ? Messages.explorer_find_invalidPattern : Messages.explorer_find_noResults);
			resultLabel.setForeground(JFaceResources.getColorRegistry().get(JFacePreferences.ERROR_COLOR));
			return;
		}
		resultLabel.setForeground(null);
		String total = countCapped ? MAX_MATCHES + "+" : Integer.toString(matchCount); //$NON-NLS-1$
		int current = currentIndex();
		resultLabel.setText(current >= 0 ? NLS.bind(Messages.explorer_find_matchOf, current + 1, total)
				: NLS.bind(Messages.explorer_find_matchResults, total));
	}
}
