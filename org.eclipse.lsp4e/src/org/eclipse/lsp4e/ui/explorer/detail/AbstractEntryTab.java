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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Queue;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntConsumer;

import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.jface.preference.JFacePreferences;
import org.eclipse.jface.preference.PreferenceConverter;
import org.eclipse.jface.resource.JFaceResources;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.Document;
import org.eclipse.jface.text.IRegion;
import org.eclipse.jface.text.Position;
import org.eclipse.jface.text.TextPresentation;
import org.eclipse.jface.text.source.AnnotationModel;
import org.eclipse.jface.text.source.CompositeRuler;
import org.eclipse.jface.text.source.LineNumberRulerColumn;
import org.eclipse.jface.text.source.SourceViewer;
import org.eclipse.jface.text.source.SourceViewerConfiguration;
import org.eclipse.jface.text.source.projection.ProjectionAnnotation;
import org.eclipse.jface.text.source.projection.ProjectionSupport;
import org.eclipse.jface.text.source.projection.ProjectionViewer;
import org.eclipse.jface.util.IPropertyChangeListener;
import org.eclipse.lsp4e.LanguageServerPlugin;
import org.eclipse.lsp4e.ui.Messages;
import org.eclipse.lsp4e.ui.explorer.traces.LSPTraceFoldingStrategy;
import org.eclipse.lsp4e.ui.explorer.traces.LogLevel;
import org.eclipse.lsp4e.ui.explorer.traces.TraceEntry;
import org.eclipse.lsp4e.ui.explorer.traces.TraceManager;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyleRange;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;
import org.eclipse.ui.editors.text.EditorsUI;
import org.eclipse.ui.texteditor.AbstractDecoratedTextEditorPreferenceConstants;
import org.eclipse.ui.texteditor.AbstractTextEditor;
import org.eclipse.ui.texteditor.DefaultMarkerAnnotationAccess;
import org.eclipse.ui.texteditor.SourceViewerDecorationSupport;

/**
 * A read-only, editor-styled view of a stream of {@link TraceEntry}.
 * <ul>
 * <li><b>Editor look</b>: text font, foreground/background, selection colors, line numbers and
 * current-line highlight come from the "Text Editors" preferences (so they follow the theme and
 * stay in sync when the user changes them).</li>
 * <li><b>Folding</b> (optional): one fold per multi-line message, added incrementally.</li>
 * <li><b>Find bar</b>: see {@link FindReplaceOverlay}.</li>
 * <li><b>Live updates</b>: entries may be enqueued from any thread; they are appended to the
 * document in batches on the UI thread, de-duplicated by sequence number.</li>
 * </ul>
 */
public abstract class AbstractEntryTab extends Composite implements IDetailTab {

	/** Queued like an entry so that a clear is ordered relative to the additions. */
	private static final TraceEntry CLEAR = new TraceEntry(-1, ""); //$NON-NLS-1$
	private static final int DRAIN_DELAY_MS = 50;
	/** The document may exceed the {@link TraceManager} limits by this margin before it is trimmed. */
	private static final int TRIM_SLACK_ENTRIES = 200;
	private static final int TRIM_SLACK_CHARS = 400_000;

	protected final String instanceKey;

	private final Display display;
	private final Document document = new Document();
	private final SourceViewer viewer;
	private final CompositeRuler ruler = new CompositeRuler();
	private final LineNumberRulerColumn lineNumbers = new LineNumberRulerColumn();
	private final FindReplaceOverlay findOverlay;
	private final LSPTraceFoldingStrategy folding;
	private final ProjectionSupport projectionSupport;
	private final SourceViewerDecorationSupport decorationSupport;
	private final IPropertyChangeListener styleListener;

	private final Queue<TraceEntry> pending = new ConcurrentLinkedQueue<>();
	private final AtomicBoolean drainScheduled = new AtomicBoolean();
	private final ArrayDeque<Integer> entryLengths = new ArrayDeque<>();
	/**
	 * Severity color of each colored entry (see {@link TraceEntry#level()}), keyed by its current
	 * start offset in the document; kept in sync by {@link #shiftLevelStyles(int)} as the document is
	 * trimmed. Applied through {@link #applyLevelColors(TextPresentation)} rather than
	 * {@code StyledText.setStyleRange(...)} directly, so that colors survive
	 * {@link #applyEditorStyle()} (which resets the presentation) and folding (whose widget offsets
	 * {@code modelRange2WidgetRange} cannot resolve for text hidden by a collapsed fold).
	 */
	private final NavigableMap<Integer, StyleRange> levelStyles = new TreeMap<>();
	private long lastSeq = -1;
	private int count;
	private @Nullable IntConsumer countListener;

	protected AbstractEntryTab(Composite parent, String instanceKey, boolean foldable) {
		super(parent, SWT.NONE);
		this.instanceKey = instanceKey;
		this.display = parent.getDisplay();
		GridLayoutFactory.fillDefaults().spacing(0, 0).applyTo(this);

		ruler.addDecorator(0, lineNumbers);
		int styles = SWT.V_SCROLL | SWT.H_SCROLL;
		ProjectionViewer projectionViewer = foldable ? new ProjectionViewer(this, ruler, null, false, styles) : null;
		viewer = projectionViewer != null ? projectionViewer : new SourceViewer(this, ruler, styles);
		viewer.configure(createViewerConfiguration());
		viewer.setEditable(false);
		viewer.addTextPresentationListener(this::applyLevelColors);
		GridDataFactory.fillDefaults().grab(true, true).applyTo(viewer.getControl());

		DefaultMarkerAnnotationAccess annotationAccess = new DefaultMarkerAnnotationAccess();
		if (projectionViewer != null) {
			// Same order as the Java editor: document, then projection support, then enable projection
			projectionViewer.setDocument(document, new AnnotationModel());
			projectionSupport = new ProjectionSupport(projectionViewer, annotationAccess,
					EditorsUI.getSharedTextColors());
			projectionSupport.install();
			projectionViewer.enableProjection();
			folding = new LSPTraceFoldingStrategy(projectionViewer.getProjectionAnnotationModel(), document);
		} else {
			viewer.setDocument(document);
			projectionSupport = null;
			folding = null;
		}

		// Current line highlight, like text editors
		decorationSupport = new SourceViewerDecorationSupport(viewer, null, annotationAccess,
				EditorsUI.getSharedTextColors());
		decorationSupport.setCursorLinePainterPreferenceKeys(
				AbstractDecoratedTextEditorPreferenceConstants.EDITOR_CURRENT_LINE,
				AbstractDecoratedTextEditorPreferenceConstants.EDITOR_CURRENT_LINE_COLOR);
		decorationSupport.install(EditorsUI.getPreferenceStore());

		findOverlay = new FindReplaceOverlay(this, viewer);
		findOverlay.moveAbove(viewer.getControl());

		createRulerContextMenu();

		// Editor colors/font, kept in sync with the preferences and the theme
		applyEditorStyle();
		styleListener = event -> display.asyncExec(() -> {
			if (!isDisposed()) {
				applyEditorStyle();
			}
		});
		EditorsUI.getPreferenceStore().addPropertyChangeListener(styleListener);
		JFaceResources.getFontRegistry().addListener(styleListener);

		addDisposeListener(e -> {
			EditorsUI.getPreferenceStore().removePropertyChangeListener(styleListener);
			JFaceResources.getFontRegistry().removeListener(styleListener);
			decorationSupport.dispose();
			if (projectionSupport != null) {
				projectionSupport.dispose();
			}
		});
	}

	// ---- editor look ----------------------------------------------------

	/**
	 * Viewer configuration (e.g. to color parts of the text). Called from the constructor: an
	 * override must not rely on its own instance state.
	 */
	protected SourceViewerConfiguration createViewerConfiguration() {
		return new SourceViewerConfiguration();
	}

	private void applyEditorStyle() {
		IPreferenceStore store = EditorsUI.getPreferenceStore();
		StyledText text = viewer.getTextWidget();
		text.setFont(JFaceResources.getTextFont());
		text.setForeground(color(store, AbstractTextEditor.PREFERENCE_COLOR_FOREGROUND,
				AbstractTextEditor.PREFERENCE_COLOR_FOREGROUND_SYSTEM_DEFAULT));
		text.setBackground(color(store, AbstractTextEditor.PREFERENCE_COLOR_BACKGROUND,
				AbstractTextEditor.PREFERENCE_COLOR_BACKGROUND_SYSTEM_DEFAULT));
		text.setSelectionForeground(color(store, AbstractTextEditor.PREFERENCE_COLOR_SELECTION_FOREGROUND,
				AbstractTextEditor.PREFERENCE_COLOR_SELECTION_FOREGROUND_SYSTEM_DEFAULT));
		text.setSelectionBackground(color(store, AbstractTextEditor.PREFERENCE_COLOR_SELECTION_BACKGROUND,
				AbstractTextEditor.PREFERENCE_COLOR_SELECTION_BACKGROUND_SYSTEM_DEFAULT));
		lineNumbers.setForeground(EditorsUI.getSharedTextColors().getColor(PreferenceConverter.getColor(store,
				AbstractDecoratedTextEditorPreferenceConstants.EDITOR_LINE_NUMBER_RULER_COLOR)));
		lineNumbers.setBackground(text.getBackground());
		viewer.invalidateTextPresentation(); // e.g. error color of the traces follows the theme
		viewer.getControl().redraw();
	}

	/** @return the preference color, or {@code null} (= widget default) when "system default" is set */
	private static Color color(IPreferenceStore store, String key, String systemDefaultKey) {
		if (store.getBoolean(systemDefaultKey)) {
			return null;
		}
		return EditorsUI.getSharedTextColors().getColor(PreferenceConverter.getColor(store, key));
	}

	/** Right-click on the ruler: toggle the line number column for this tab. */
	private void createRulerContextMenu() {
		Menu menu = new Menu(ruler.getControl());
		MenuItem showLineNumbers = new MenuItem(menu, SWT.CHECK);
		showLineNumbers.setText(Messages.explorer_showLineNumbers);
		showLineNumbers.setSelection(true);
		showLineNumbers.addListener(SWT.Selection, e -> {
			if (showLineNumbers.getSelection()) {
				ruler.addDecorator(0, lineNumbers);
			} else {
				ruler.removeDecorator(lineNumbers);
			}
		});
		ruler.getControl().setMenu(menu);
	}

	// ---- IDetailTab -----------------------------------------------------

	@Override
	public void openFind() {
		String selected = viewer.getTextWidget().getSelectionText();
		boolean usable = !selected.isEmpty() && selected.length() <= 200 && selected.indexOf('\n') < 0
				&& selected.indexOf('\r') < 0;
		findOverlay.open(usable ? selected : null);
	}

	@Override
	public boolean supportsFolding() {
		return folding != null;
	}

	@Override
	public void collapseAll() {
		if (folding != null) {
			folding.collapseAll();
		}
	}

	@Override
	public void expandAll() {
		if (folding != null) {
			folding.expandAll();
		}
	}

	@Override
	public boolean isAllCollapsed() {
		return folding != null && folding.isCollapseNewRegions();
	}

	@Override
	public void scrollToEnd() {
		revealEnd();
	}

	// ---- content --------------------------------------------------------

	/** @return a snapshot of the history of this tab's stream */
	protected abstract List<TraceEntry> snapshot();

	/**
	 * Loads the history. Must be called on the UI thread <b>after</b> this tab has been
	 * registered to receive live entries: entries seen both in the snapshot and in the
	 * live queue are de-duplicated by sequence number.
	 */
	public void loadHistory() {
		List<TraceEntry> batch = new ArrayList<>();
		for (TraceEntry entry : snapshot()) {
			if (entry.seq() > lastSeq) {
				lastSeq = entry.seq();
				batch.add(entry);
			}
		}
		count += batch.size();
		append(batch, true);
		notifyCount();
	}

	/**
	 * Calls {@code listener} with the current entry count, then again every time it changes
	 * (entries added, or cleared back to 0). Must be called on the UI thread.
	 */
	public void setCountListener(IntConsumer listener) {
		this.countListener = listener;
		listener.accept(count);
	}

	private void notifyCount() {
		IntConsumer listener = countListener;
		if (listener != null) {
			listener.accept(count);
		}
	}

	/** Enqueues a live entry. Thread-safe, never blocks. */
	public void enqueue(TraceEntry entry) {
		pending.add(entry);
		scheduleDrain();
	}

	/** Enqueues a clear, ordered relative to the entries. Thread-safe. */
	public void enqueueClear() {
		pending.add(CLEAR);
		scheduleDrain();
	}

	private void scheduleDrain() {
		if (drainScheduled.compareAndSet(false, true)) {
			if (display.isDisposed()) {
				drainScheduled.set(false);
				return;
			}
			display.asyncExec(() -> {
				if (!isDisposed()) {
					display.timerExec(DRAIN_DELAY_MS, this::drain);
				}
			});
		}
	}

	private void drain() {
		drainScheduled.set(false);
		if (isDisposed()) {
			return;
		}
		List<TraceEntry> batch = new ArrayList<>();
		TraceEntry entry;
		while ((entry = pending.poll()) != null) {
			if (entry == CLEAR) {
				batch.clear();
				resetDisplay();
			} else if (entry.seq() > lastSeq) {
				lastSeq = entry.seq();
				batch.add(entry);
			}
		}
		count += batch.size();
		append(batch, false);
		notifyCount();
	}

	private void resetDisplay() {
		if (folding != null) {
			folding.clear();
		}
		document.set(""); //$NON-NLS-1$
		entryLengths.clear();
		levelStyles.clear();
		count = 0;
	}

	private void append(List<TraceEntry> batch, boolean forceFollow) {
		if (batch.isEmpty()) {
			return;
		}
		StyledText text = viewer.getTextWidget();
		boolean follow = forceFollow || isAtBottom();

		StringBuilder content = new StringBuilder();
		List<Position> regions = new ArrayList<>();
		List<StyleRange> levelRanges = new ArrayList<>();
		int base = document.getLength();
		for (TraceEntry entry : batch) {
			String entryText = entry.text();
			if (!entryText.endsWith("\n")) { //$NON-NLS-1$
				entryText += '\n';
			}
			if (folding != null) {
				int foldLength = foldableLength(entryText);
				if (foldLength > 0) {
					regions.add(new Position(base + content.length(), foldLength));
				}
			}
			if (entry.level() != null) {
				levelRanges.add(new StyleRange(base + content.length(), entryText.length(),
						levelColor(entry.level()), null));
			}
			entryLengths.addLast(entryText.length());
			content.append(entryText);
		}

		// What the user collapsed must stay collapsed whatever the viewer does on a document change
		Set<ProjectionAnnotation> collapsed = folding != null ? folding.collapsedFolds() : Set.of();

		text.setRedraw(false);
		try {
			// One append (never document.set(get() + ...)): keeps folds, selection and scroll position
			document.replace(base, 0, content.toString());
			if (folding != null) {
				folding.restoreLastRegion(); // the insertion at the end extended the previous fold
				folding.addRegions(regions);
			}
			int removed = trim();
			shiftLevelStyles(removed);
			if (folding != null) {
				folding.reassertCollapsed(collapsed);
			}
			for (StyleRange range : levelRanges) {
				int modelStart = range.start - removed; // trim() may have deleted text before this batch
				if (modelStart < 0) {
					continue;
				}
				range.start = modelStart;
				levelStyles.put(modelStart, range);
				// Through the presentation listener rather than a direct StyledText.setStyleRange(...):
				// that call resolves widget offsets through the fold, so the color is not lost when the
				// entry is appended already collapsed, and survives later redraws (e.g. a theme change).
				viewer.invalidateTextPresentation(modelStart, range.length);
			}
		} catch (BadLocationException e) {
			LanguageServerPlugin.logError(e);
		} finally {
			text.setRedraw(true);
		}
		if (follow) {
			revealEnd();
		}
	}

	/** Foreground color an entry of this severity is shown in, {@code null} for the default one. */
	private Color levelColor(LogLevel level) {
		return switch (level) {
		case ERROR -> JFaceResources.getColorRegistry().get(JFacePreferences.ERROR_COLOR);
		case WARNING -> display.getSystemColor(SWT.COLOR_DARK_YELLOW);
		case INFO -> display.getSystemColor(SWT.COLOR_DARK_BLUE);
		case LOG -> null;
		};
	}

	/**
	 * Shifts (or drops) every {@link #levelStyles} entry after {@code trim()} removed that many
	 * characters from the start of the document. {@code trim()} only ever removes whole entries, so
	 * every surviving entry's start is {@code >= removed}.
	 */
	private void shiftLevelStyles(int removed) {
		if (removed <= 0) {
			return;
		}
		NavigableMap<Integer, StyleRange> shifted = new TreeMap<>();
		for (Map.Entry<Integer, StyleRange> entry : levelStyles.tailMap(removed).entrySet()) {
			StyleRange style = entry.getValue();
			style.start -= removed;
			shifted.put(entry.getKey() - removed, style);
		}
		levelStyles.clear();
		levelStyles.putAll(shifted);
	}

	/**
	 * Merges the severity colors of {@link #levelStyles} into a presentation about to be applied,
	 * including the one {@link #applyEditorStyle()} resets on every theme/font/preference change:
	 * since colors are re-applied here rather than once via {@code StyledText.setStyleRange(...)},
	 * they cannot be wiped by it. The viewer translates model to widget offsets itself (fold-aware),
	 * so entries hidden by a collapsed fold are handled correctly too.
	 */
	private void applyLevelColors(TextPresentation presentation) {
		if (levelStyles.isEmpty()) {
			return;
		}
		IRegion coverage = presentation.getCoverage();
		if (coverage == null) {
			return;
		}
		int coverageStart = coverage.getOffset();
		int coverageEnd = coverageStart + coverage.getLength();
		Integer floorKey = levelStyles.floorKey(coverageStart);
		int fromKey = floorKey != null ? floorKey : coverageStart;
		for (Map.Entry<Integer, StyleRange> entry : levelStyles.tailMap(fromKey).entrySet()) {
			int start = entry.getKey();
			if (start >= coverageEnd) {
				break;
			}
			StyleRange style = entry.getValue();
			int end = start + style.length;
			int clippedStart = Math.max(start, coverageStart);
			int clippedEnd = Math.min(end, coverageEnd);
			if (clippedEnd <= clippedStart) {
				continue;
			}
			StyleRange clipped = (StyleRange) style.clone();
			clipped.start = clippedStart;
			clipped.length = clippedEnd - clippedStart;
			presentation.mergeStyleRange(clipped);
		}
	}

	/**
	 * Length of the foldable region of an entry: the <b>whole</b> entry (header line, body, closing
	 * "}" and trailing blank lines), or 0 when there is nothing to fold (header only). When
	 * collapsed, only the first line ("[Trace ...") remains visible.
	 * <p>
	 * Since the fold ends exactly at the end of the entry, appending the next entry at the end of
	 * the document extends it; {@link LSPTraceFoldingStrategy#restoreLastRegion()} undoes that.
	 * </p>
	 */
	private static int foldableLength(String entryText) {
		int end = entryText.length();
		while (end > 0 && (entryText.charAt(end - 1) == '\n' || entryText.charAt(end - 1) == '\r')) {
			end--;
		}
		int firstLineBreak = entryText.indexOf('\n');
		boolean hasBody = firstLineBreak >= 0 && firstLineBreak < end;
		return hasBody ? entryText.length() : 0;
	}

	/**
	 * Drops the oldest whole entries beyond the limits (same limits as the {@link TraceManager}).
	 * <p>
	 * Done in batches (only once the limits are exceeded by a margin, then back down to the
	 * limits) rather than on every append: a deletion at the start of the document is a heavy
	 * operation for the projection viewer and, with a chatty server at the limit, it would happen
	 * on every single trace. The folds of the dropped entries are removed <b>before</b> their text
	 * is deleted, so the viewer never handles folds whose text vanished under them.
	 * </p>
	 *
	 * @return the number of characters removed from the start of the document, 0 if none
	 */
	private int trim() throws BadLocationException {
		int length = document.getLength();
		if (entryLengths.size() <= TraceManager.MAX_ENTRIES + TRIM_SLACK_ENTRIES
				&& length <= TraceManager.MAX_CHARS + TRIM_SLACK_CHARS) {
			return 0;
		}
		int remove = 0;
		while (entryLengths.size() > 1
				&& (entryLengths.size() > TraceManager.MAX_ENTRIES || length - remove > TraceManager.MAX_CHARS)) {
			remove += entryLengths.removeFirst();
		}
		if (remove > 0) {
			if (folding != null) {
				folding.removeRegionsBefore(remove);
			}
			document.replace(0, remove, ""); //$NON-NLS-1$
		}
		return remove;
	}

	private boolean isAtBottom() {
		StyledText text = viewer.getTextWidget();
		int visibleLines = Math.max(1, text.getClientArea().height / text.getLineHeight());
		return text.getTopIndex() + visibleLines >= text.getLineCount() - 1;
	}

	private void revealEnd() {
		StyledText text = viewer.getTextWidget();
		text.setTopIndex(Math.max(0, text.getLineCount() - 1));
	}
}
