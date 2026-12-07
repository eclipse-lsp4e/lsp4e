/*******************************************************************************
 * Copyright (c) 2026 Avaloq Group AG and others.
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *   Avaloq Group AG - initial implementation
 *   João Dinis Ferreira (Avaloq Group AG) - inline completion engine
 *******************************************************************************/
package org.eclipse.lsp4e.operations.inlinecompletion.internal;

import static org.eclipse.lsp4e.internal.NullSafetyHelper.castNonNull;

import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.ToIntFunction;

import org.eclipse.core.commands.operations.IOperationHistory;
import org.eclipse.core.commands.operations.IOperationHistoryListener;
import org.eclipse.core.commands.operations.OperationHistoryEvent;
import org.eclipse.core.filebuffers.FileBuffers;
import org.eclipse.core.filebuffers.IFileBuffer;
import org.eclipse.core.filebuffers.IFileBufferListener;
import org.eclipse.core.filebuffers.ITextFileBuffer;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jface.action.IStatusLineManager;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.Document;
import org.eclipse.jface.text.DocumentEvent;
import org.eclipse.jface.text.IBlockTextSelection;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IDocumentListener;
import org.eclipse.jface.text.IMultiTextSelection;
import org.eclipse.jface.text.IRegion;
import org.eclipse.jface.text.IRewriteTarget;
import org.eclipse.jface.text.ITextInputListener;
import org.eclipse.jface.text.ITextPresentationListener;
import org.eclipse.jface.text.ITextViewerExtension;
import org.eclipse.jface.text.ITextViewerExtension2;
import org.eclipse.jface.text.ITextViewerExtension4;
import org.eclipse.jface.text.ITextViewerExtension5;
import org.eclipse.jface.text.Position;
import org.eclipse.jface.text.contentassist.ContentAssistEvent;
import org.eclipse.jface.text.contentassist.ICompletionListener;
import org.eclipse.jface.text.contentassist.ICompletionListenerExtension2;
import org.eclipse.jface.text.contentassist.ICompletionProposal;
import org.eclipse.jface.text.link.LinkedModeModel;
import org.eclipse.jface.text.source.ContentAssistantFacade;
import org.eclipse.jface.text.rules.IWordDetector;
import org.eclipse.jface.text.source.ISourceViewer;
import org.eclipse.jface.text.source.ISourceViewerExtension4;
import org.eclipse.jface.text.source.ISourceViewerExtension5;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.lsp4e.LSPEclipseUtils;
import org.eclipse.lsp4e.LanguageServerPlugin;
import org.eclipse.lsp4e.LanguageServerWrapper;
import org.eclipse.lsp4e.LanguageServers;
import org.eclipse.lsp4e.internal.CancellationSupport;
import org.eclipse.lsp4e.internal.CancellationUtil;
import org.eclipse.lsp4e.internal.FileBufferListenerAdapter;
import org.eclipse.lsp4e.internal.GhostTextRegistry;
import org.eclipse.lsp4e.operations.completion.LSCompletionProposal;
import org.eclipse.lsp4e.operations.inlinecompletion.CurrentCompletionInfo;
import org.eclipse.lsp4e.operations.inlinecompletion.InlineCompletionEvent;
import org.eclipse.lsp4e.operations.inlinecompletion.InlineCompletionEventKind;
import org.eclipse.lsp4e.operations.inlinecompletion.internal.GhostTextLayout.Kind;
import org.eclipse.lsp4e.operations.inlinecompletion.internal.GhostTextLayout.MiningSpec;
import org.eclipse.lsp4e.operations.inlinecompletion.internal.GhostTextMinings.GhostMining;
import org.eclipse.lsp4e.ui.InlineCompletionPreferencePage;
import org.eclipse.lsp4e.ui.Messages;
import org.eclipse.lsp4e.ui.UI;
import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.InlineCompletionContext;
import org.eclipse.lsp4j.InlineCompletionItem;
import org.eclipse.lsp4j.InlineCompletionList;
import org.eclipse.lsp4j.InlineCompletionParams;
import org.eclipse.lsp4j.InlineCompletionTriggerKind;
import org.eclipse.lsp4j.InsertTextFormat;
import org.eclipse.lsp4j.InsertTextMode;
import org.eclipse.lsp4j.SelectedCompletionInfo;
import org.eclipse.lsp4j.ServerCapabilities;
import org.eclipse.lsp4j.TextEdit;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.eclipse.osgi.util.NLS;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CaretListener;
import org.eclipse.swt.custom.StyleRange;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.custom.VerifyKeyListener;
import org.eclipse.swt.events.FocusAdapter;
import org.eclipse.swt.events.FocusEvent;
import org.eclipse.swt.events.FocusListener;
import org.eclipse.swt.events.PaintListener;
import org.eclipse.swt.events.VerifyEvent;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.FontData;
import org.eclipse.swt.graphics.GlyphMetrics;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.TextLayout;
import org.eclipse.swt.graphics.TextStyle;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Listener;
import org.eclipse.ui.IEditorSite;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.contexts.IContextActivation;
import org.eclipse.ui.contexts.IContextService;
import org.eclipse.ui.editors.text.EditorsUI;
import org.eclipse.ui.texteditor.AbstractDecoratedTextEditorPreferenceConstants;
import org.eclipse.ui.texteditor.ITextEditor;
import org.eclipse.ui.texteditor.ITextEditorExtension2;

/**
 * Requests, shows, accepts and dismisses inline completions in one text viewer.
 * <p>
 * Completions are requested automatically, a moment after the user edits at the caret, or explicitly.
 * The candidates of the latest request form a {@link InlineCompletionSession}; the one shown is laid
 * out by {@link GhostTextLayout} and drawn by code minings this controller hands to its
 * {@link InlineCompletionProvider}. As long as the user types through the ghost text (or deletes back
 * within the replaced range), the session is kept and the ghost text updated without a new request.
 * Any other edit, moving the caret or losing focus dismisses it. Tab accepts, Escape dismisses, and
 * commands cycle through the candidates.
 * <p>
 * While the completion popup is open, completions are requested with the selected proposal as
 * {@code selectedCompletionInfo}, and only candidates extending it are shown.
 */
public final class InlineCompletionController {

	/** The context active while ghost text is shown, which enables the cycling key bindings. */
	private static final String VISIBLE_CONTEXT_ID = "org.eclipse.lsp4e.inlineCompletion.visible"; //$NON-NLS-1$

	/** The controllers of the open viewers; used on the UI thread only. */
	private static final Map<ISourceViewer, InlineCompletionController> CONTROLLERS = new HashMap<>();

	/**
	 * What is shown: the ghost text, the caret it was computed for, its layout and the text accepting it
	 * moves to the end of its last line, which is hidden where it is.
	 */
	private record Snapshot(GhostText ghost, int caret, List<MiningSpec> specs, @Nullable IRegion moved) {
	}

	/** The proposal selected in the completion popup: the range it replaces and its text. */
	private record SelectedCompletion(int start, int end, String text) {
	}

	private record ServerResponse(LanguageServerWrapper wrapper,
			@Nullable Either<List<InlineCompletionItem>, InlineCompletionList> response, @Nullable Throwable error) {
	}

	/**
	 * Identifies what was requested for one position: events report its UUID, and requesting more
	 * suggestions for the same position keeps it.
	 */
	private static final class RequestInfo {
		final UUID uuid = UUID.randomUUID();
		final URI uri;
		/** When the request was sent whose result is yet to be reported as viewed, if any. */
		@Nullable Long viewDueSince;
		/** When the result was viewed, until the time since then has been reported. */
		@Nullable Long viewedAt;

		RequestInfo(URI uri) {
			this.uri = uri;
		}

		void fire(InlineCompletionEventKind kind, @Nullable String text, @Nullable Long elapsedMillis) {
			InlineCompletionExtensions.getInstance()
					.fireEvent(new InlineCompletionEvent(uuid, kind, uri, text, elapsedMillis));
		}

		/** Returns the milliseconds since the result was viewed, the first time it is asked after a view. */
		@Nullable Long takeTimeSinceView() {
			final Long since = viewedAt;
			viewedAt = null;
			return since == null ? null : TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - since);
		}
	}

	/**
	 * The request in flight. Inline completions are requested one at a time: while the user keeps
	 * editing at the caret, the request is kept, and its reply is shown if it still fits what was typed
	 * meanwhile. For that it records the document as it was when sent and the edits made since.
	 */
	private static final class PendingRequest {
		final RequestInfo info;
		final String text;
		final int caret;
		final InlineCompletionTriggerKind triggerKind;
		final @Nullable SelectedCompletion selected;
		final CancellationSupport cancellation = new CancellationSupport();
		final long sentAt = System.nanoTime();
		/** Edits made at the caret since the request was sent: offset, deleted length, inserted length. */
		final List<int[]> edits = new ArrayList<>();
		int remainingResponses;
		boolean cancelled;
		/** Whether candidates of this request were shown yet, for which a view is reported once. */
		boolean viewScheduled;
		/** Whether a server with the capability got this request. */
		boolean reachedServer;
		boolean failed;
		/** Whether this request follows a suggestion the user used up, see {@link #requestFollowUp}. */
		boolean followUp;
		private @Nullable Document sentDocument;

		PendingRequest(RequestInfo info, String text, int caret, InlineCompletionTriggerKind triggerKind,
				@Nullable SelectedCompletion selected) {
			this.info = info;
			this.text = text;
			this.caret = caret;
			this.triggerKind = triggerKind;
			this.selected = selected;
		}

		/** Returns the document as it was when the request was sent, which replies refer to. */
		Document sentDocument() {
			Document document = sentDocument;
			if (document == null) {
				document = new Document(text);
				sentDocument = document;
			}
			return document;
		}
	}

	/** After this long without a reply, a request no longer holds back new requests (a hung server). */
	private long staleRequestNanos = TimeUnit.SECONDS.toNanos(10);

	private final ISourceViewer viewer;
	private final StyledText textWidget;
	private final Display display;
	private final @Nullable ITextEditor editor;

	private @Nullable IDocument document;
	private @Nullable InlineCompletionSession session;
	private @Nullable RequestInfo sessionInfo;
	private @Nullable Snapshot snapshot;
	private List<GhostMining> shownMinings = List.of();
	private List<GhostMining> replacedMinings = List.of();
	private final List<Position> trackedPositions = new ArrayList<>();

	private @Nullable PendingRequest pending;
	/** Servers whose last request failed, so that a failing server is logged once rather than per request. */
	private final Set<LanguageServerWrapper> failingServers = new HashSet<>();
	/** Whether the last request that reached a server failed, until one succeeds again. */
	private boolean lastRequestFailed;
	/** Whether a server for the document is known to have the capability. */
	private boolean serverCapable;
	/** Whether the servers of the document have answered whether they have the capability. */
	private boolean serversChecked;
	/**
	 * Whether no server for the document is known to have the capability while one of them failed to start, and
	 * so might be the one that has it.
	 */
	private boolean serverFailed;
	private boolean requestedAlternatives;

	private int caretBeforeChange;
	private boolean changeInProgress;
	private boolean applying;
	private boolean undoRedoInProgress;
	/** Whether the document is being saved: edits then are not the user's, such as formatting on save. */
	private volatile boolean saving;
	private boolean painted;
	private boolean refreshScheduled;
	private boolean disposed;
	/** Whether the editor lost the focus, after which only explicit requests are sent. */
	private boolean focusLost;
	private boolean noSuggestionsShown;

	private boolean contentAssistActive;
	private boolean proposalApplied;
	private @Nullable SelectedCompletion selectedCompletion;
	private @Nullable SelectedCompletion appliedSelection;
	private List<InlineCompletionCandidate> selectionCandidates = List.of();
	private @Nullable RequestInfo selectionInfo;

	private int originalBottomMargin = -1;
	private @Nullable IContextActivation contextActivation;

	private final Runnable automaticTrigger = () -> request(InlineCompletionTriggerKind.Automatic, false);

	private final IDocumentListener documentListener = new IDocumentListener() {
		@Override
		public void documentAboutToBeChanged(DocumentEvent event) {
			if (Display.getCurrent() == display) {
				caretBeforeChange = caretOffset();
				changeInProgress = true;
			}
		}

		@Override
		public void documentChanged(DocumentEvent event) {
			if (Display.getCurrent() == display) {
				onDocumentChanged(event);
			} else if (!display.isDisposed()) {
				// not the user typing, and what is shown belongs to the UI thread
				display.asyncExec(() -> {
					if (!disposed) {
						clear();
					}
				});
			}
		}
	};

	private final ITextInputListener inputListener = new ITextInputListener() {
		@Override
		public void inputDocumentAboutToBeChanged(@Nullable IDocument oldInput, @Nullable IDocument newInput) {
			setDocument(null);
		}

		@Override
		public void inputDocumentChanged(@Nullable IDocument oldInput, @Nullable IDocument newInput) {
			setDocument(newInput);
			refreshServerCapable();
			publishStatus();
		}
	};

	private final CaretListener caretListener = event -> onCaretMoved();

	private final FocusListener focusListener = new FocusAdapter() {
		@Override
		public void focusGained(FocusEvent e) {
			focusLost = false;
			refreshServerCapable();
			publishStatus();
		}

		@Override
		public void focusLost(FocusEvent e) {
			if (!contentAssistActive) {
				focusLost = true;
				fireDisabled();
				clear();
			}
		}
	};

	private final VerifyKeyListener verifyKeyListener = this::onVerifyKey;

	private final IFileBufferListener saveListener = new FileBufferListenerAdapter() {
		@Override
		public void stateChanging(IFileBuffer buffer) {
			if (buffer.isDirty() && buffer instanceof ITextFileBuffer textBuffer && textBuffer.getDocument() == document) {
				saving = true;
				// saving runs in one go, or off the UI thread, where edits do not trigger requests anyway
				display.asyncExec(() -> saving = false);
			}
		}

		@Override
		public void stateValidationChanged(IFileBuffer buffer, boolean isStateValidated) {
			// the state was changing for the validation that a first edit causes, not for a save
			saving = false;
		}
	};

	/** What the layout of the shown ghost text depends on, other than the document. */
	private record Geometry(int tabs, boolean wordWrap, int wrapWidth, @Nullable Font font) {
	}

	/** How many times the moved text of {@link #rehiddenFor} was hidden again, see {@link #ghostPainted()}. */
	private int rehidden;
	private @Nullable Snapshot rehiddenFor;
	private static final int MAX_REHIDDEN = 3;

	/** The geometry the shown ghost text was laid out for. */
	private @Nullable Geometry laidOutFor;

	/** Lays the shown ghost text out again when the editor's tab width, font or width changed. */
	private final PaintListener geometryListener = event -> {
		if (snapshot != null && !geometry().equals(laidOutFor)) {
			event.display.asyncExec(() -> {
				final Snapshot shown = snapshot;
				if (!disposed && shown != null && !geometry().equals(laidOutFor)) {
					display(shown.ghost(), shown.caret());
				}
			});
		}
	};

	/** The editor font that {@link #styledFonts} are derived from. */
	private @Nullable Font styledFontsBase;
	/** The editor font made bold, italic or both, indexed by {@code SWT.BOLD | SWT.ITALIC} bits. */
	private final @Nullable Font[] styledFonts = new Font[4];

	private final ITextPresentationListener presentationListener = presentation -> {
		final Snapshot current = snapshot;
		final IRegion moved = current == null ? null : current.moved();
		if (moved == null) {
			return;
		}
		final IRegion extent = presentation.getExtent();
		final int start = Math.max(moved.getOffset(), extent.getOffset());
		final int end = Math.min(moved.getOffset() + moved.getLength(), extent.getOffset() + extent.getLength());
		if (start < end) {
			// drawn at the end of the last row instead
			final var style = new StyleRange(start, end - start, null, null);
			style.metrics = new GlyphMetrics(0, 0, 0);
			presentation.mergeStyleRange(style);
		}
	};

	private final IOperationHistoryListener historyListener = event -> {
		switch (event.getEventType()) {
		case OperationHistoryEvent.ABOUT_TO_UNDO, OperationHistoryEvent.ABOUT_TO_REDO -> undoRedoInProgress = true;
		case OperationHistoryEvent.UNDONE, OperationHistoryEvent.REDONE, OperationHistoryEvent.OPERATION_NOT_OK -> undoRedoInProgress = false;
		default -> {
			// not relevant
		}
		}
	};

	private final ICompletionListener completionListener = new CompletionListener();

	private final Listener disposeListener = event -> uninstall();

	InlineCompletionController(ISourceViewer viewer, @Nullable ITextEditor editor) {
		this.viewer = viewer;
		this.textWidget = viewer.getTextWidget();
		this.display = textWidget.getDisplay();
		this.editor = editor;
	}

	/**
	 * Returns the suggestion currently shown in the active editor.
	 *
	 * @return the suggestion, or {@link CurrentCompletionInfo#NONE} if none is shown or the caller is
	 *         not on the UI thread, which the controllers belong to
	 */
	public static CurrentCompletionInfo getCurrentCompletionInfo() {
		if (Display.getCurrent() == null) {
			return CurrentCompletionInfo.NONE;
		}
		final InlineCompletionController controller = UI.getActiveTextViewer() instanceof ISourceViewer activeViewer
				? get(activeViewer)
				: null;
		final Snapshot shown = controller == null ? null : controller.snapshot;
		final RequestInfo info = controller == null ? null : controller.sessionInfo;
		return shown == null || info == null ? CurrentCompletionInfo.NONE
				: new CurrentCompletionInfo(info.uuid, shown.ghost().candidate().text());
	}

	/** Shows the status of the active editor: inline completion does not apply to one without a controller. */
	public static void publishActiveEditorStatus() {
		final InlineCompletionController controller = PlatformUI.isWorkbenchRunning()
				&& UI.getActiveTextViewer() instanceof ISourceViewer activeViewer ? get(activeViewer) : null;
		if (controller == null) {
			InlineCompletionStatus.getInstance().setState(InlineCompletionStatus.State.NOT_APPLICABLE);
		} else {
			controller.refreshServerCapable();
			controller.publishStatus();
		}
	}

	/** Returns the controller of the given viewer, or {@code null} if it has none. */
	public static @Nullable InlineCompletionController get(@Nullable ISourceViewer viewer) {
		return viewer == null ? null : CONTROLLERS.get(viewer);
	}

	void install() {
		CONTROLLERS.put(viewer, this);
		viewer.addTextInputListener(inputListener);
		setDocument(viewer.getDocument());
		textWidget.addCaretListener(caretListener);
		textWidget.addPaintListener(geometryListener);
		textWidget.addFocusListener(focusListener);
		textWidget.addListener(SWT.Dispose, disposeListener);
		FileBuffers.getTextFileBufferManager().addFileBufferListener(saveListener);
		if (viewer instanceof ITextViewerExtension extension) {
			extension.prependVerifyKeyListener(verifyKeyListener);
		}
		if (viewer instanceof ITextViewerExtension4 extension) {
			extension.addTextPresentationListener(presentationListener);
		}
		final ContentAssistantFacade facade = contentAssistantFacade();
		if (facade != null) {
			facade.addCompletionListener(completionListener);
		}
		final IOperationHistory history = operationHistory();
		if (history != null) {
			history.addOperationHistoryListener(historyListener);
		}
		refreshServerCapable();
		publishStatus();
	}

	void uninstall() {
		if (disposed) {
			return;
		}
		disposed = true;
		CONTROLLERS.remove(viewer);
		fireDisabled();
		cancelPending();
		session = null;
		final Snapshot shown = snapshot;
		snapshot = null;
		if (shown != null) {
			InlineCompletionPopup.hidePopup();
			invalidatePresentation(shown.moved());
		}
		if (shown != null || noSuggestionsShown) {
			setStatusMessage(null);
		}
		if (viewer instanceof ITextViewerExtension4 extension) {
			extension.removeTextPresentationListener(presentationListener);
		}
		final IDocument current = document;
		if (current != null) {
			GhostTextRegistry.clear(current);
		}
		setDocument(null);
		FileBuffers.getTextFileBufferManager().removeFileBufferListener(saveListener);
		viewer.removeTextInputListener(inputListener);
		disposeStyledFonts();
		if (!textWidget.isDisposed()) {
			restoreBottomMargin();
			textWidget.removeCaretListener(caretListener);
			textWidget.removePaintListener(geometryListener);
			textWidget.removeFocusListener(focusListener);
			textWidget.removeListener(SWT.Dispose, disposeListener);
		}
		if (viewer instanceof ITextViewerExtension extension) {
			extension.removeVerifyKeyListener(verifyKeyListener);
		}
		final ContentAssistantFacade facade = contentAssistantFacade();
		if (facade != null) {
			facade.removeCompletionListener(completionListener);
		}
		final IOperationHistory history = operationHistory();
		if (history != null) {
			history.removeOperationHistoryListener(historyListener);
		}
		setVisibleContext(false);
		if (!display.isDisposed()) {
			display.asyncExec(InlineCompletionController::publishActiveEditorStatus);
		}
	}

	private void setDocument(@Nullable IDocument newDocument) {
		final IDocument old = document;
		if (old == newDocument) {
			return;
		}
		if (old != null) {
			cancelPending();
			old.removeDocumentListener(documentListener);
			removeTrackedPositions(old);
			GhostTextRegistry.clear(old);
			endSession();
		}
		document = newDocument;
		// the answers about the capability, and the failure of a request, were for the document before
		serverCapable = false;
		serverFailed = false;
		serversChecked = false;
		lastRequestFailed = false;
		if (newDocument != null) {
			newDocument.addDocumentListener(documentListener);
		}
	}

	// ---- public operations, used by the commands -----------------------------------------------------

	/** Requests inline completions explicitly ({@link InlineCompletionTriggerKind#Invoked}). */
	public void trigger() {
		request(InlineCompletionTriggerKind.Invoked, false);
	}

	/** Shows the next ({@code forward}) or previous candidate. */
	public void cycle(boolean forward) {
		final InlineCompletionSession current = session;
		final IDocument doc = document;
		if (current == null || doc == null) {
			return;
		}
		final int caret = caretOffset();
		if (!requestedAlternatives && current.getTriggerKind() == InlineCompletionTriggerKind.Automatic
				&& current.position(doc, caret)[1] <= 1) {
			// an automatic request may have returned a single item: ask for alternatives to cycle through
			requestedAlternatives = true;
			request(InlineCompletionTriggerKind.Invoked, true);
		}
		final GhostText ghost = current.cycle(doc, caret, forward);
		if (ghost != null && display(ghost, caret)) {
			final int[] position = current.position(doc, caret);
			InlineCompletionPopup.showPopup(viewer, NLS.bind(Messages.InlineCompletion_position, position[0], position[1]),
					caret);
		}
	}

	/** Dismisses the ghost text, if any, and gives up on the inline completions requested or about to be. */
	public void dismiss() {
		final Snapshot shown = snapshot;
		final RequestInfo info = sessionInfo;
		clear();
		if (shown != null && info != null) {
			info.fire(InlineCompletionEventKind.DISMISS, shown.ghost().candidate().text(), info.takeTimeSinceView());
		}
	}

	/** Ends what is shown and requested, without the user having dismissed it. */
	private void clear() {
		cancelPending();
		endSession();
	}

	/** Reports that the ghost text shown, if any, goes away because the editor loses the focus or closes. */
	private void fireDisabled() {
		final RequestInfo info = sessionInfo;
		if (snapshot != null && info != null) {
			info.fire(InlineCompletionEventKind.DISABLED, null, info.takeTimeSinceView());
		}
	}

	private void endSession() {
		session = null;
		sessionInfo = null;
		requestedAlternatives = false;
		hide();
	}

	/** Accepts the ghost text shown, if any. */
	public void accept() {
		accept(InlineCompletionEventKind.ACCEPT_FULL);
	}

	/** Accepts the next word of the ghost text shown, if any, and keeps showing the rest. */
	public void acceptNextWord() {
		final IDocument doc = document;
		if (doc != null) {
			final IWordDetector detector = InlineCompletionExtensions.getInstance().getWordDetector(doc);
			acceptNextPart(text -> InlineCompletionUtil.getWordLength(text, detector), InlineCompletionEventKind.ACCEPT_WORD);
		}
	}

	/** Accepts the ghost text shown, if any, up to and including its next line break, and keeps showing the rest. */
	public void acceptNextLine() {
		acceptNextPart(InlineCompletionUtil::getLineLength, InlineCompletionEventKind.ACCEPT_LINE);
	}

	/**
	 * Inserts the start of the ghost text as if the user typed it, which keeps showing the rest. The last part is
	 * accepted like a whole suggestion, since only that expands its snippet and runs its command.
	 */
	private void acceptNextPart(ToIntFunction<String> partLength, InlineCompletionEventKind kind) {
		// first, since validating may reload the document: what is accepted must be computed against it
		if (editor instanceof ITextEditorExtension2 extension && !extension.validateEditorInputState()) {
			return;
		}
		final Snapshot current = upToDateSnapshot();
		final IDocument doc = document;
		final InlineCompletionSession currentSession = session;
		final RequestInfo info = sessionInfo;
		if (current == null || doc == null || currentSession == null || info == null) {
			return;
		}
		final GhostText ghost = current.ghost();
		final int length = partLength.applyAsInt(ghost.text());
		if (length >= ghost.text().length()) {
			accept(kind);
			return;
		}
		final String part = ghost.text().substring(0, length);
		final int anchor = ghost.anchor();
		currentSession.keepCurrentMatching();
		// the caret moves below belong to this edit
		changeInProgress = true;
		try {
			viewer.setSelectedRange(anchor, 0);
			doc.replace(anchor, 0, part);
			viewer.setSelectedRange(anchor + length, 0);
			viewer.revealRange(anchor + length, 0);
			info.fire(kind, part, info.takeTimeSinceView());
		} catch (BadLocationException e) {
			changeInProgress = false;
			LanguageServerPlugin.logError(e);
		}
	}

	private void accept(InlineCompletionEventKind kind) {
		// first, since validating may reload the document: what is accepted must be computed against it
		if (editor instanceof ITextEditorExtension2 extension && !extension.validateEditorInputState()) {
			return;
		}
		final Snapshot current = upToDateSnapshot();
		final IDocument doc = document;
		if (current == null || doc == null) {
			return;
		}
		final GhostText ghost = current.ghost();
		final InlineCompletionCandidate candidate = ghost.candidate();
		final RequestInfo info = sessionInfo;
		clear();
		if (ghost.replaceStart() < 0 || ghost.replaceStart() > ghost.replaceEnd() || ghost.replaceEnd() > doc.getLength()) {
			return;
		}
		final IRewriteTarget rewriteTarget = editor == null ? null : editor.getAdapter(IRewriteTarget.class);
		boolean accepted = false;
		applying = true;
		if (rewriteTarget != null) {
			rewriteTarget.beginCompoundChange();
		}
		try {
			final LanguageServerWrapper wrapper = castNonNull(candidate.source());
			final String snippet = candidate.snippet();
			final var item = new CompletionItem(""); //$NON-NLS-1$
			item.setTextEdit(Either.forLeft(new TextEdit(LSPEclipseUtils.toRange(ghost.replaceStart(), ghost.replaceEnd(), doc),
					snippet != null ? snippet : candidate.text())));
			item.setInsertTextFormat(snippet != null ? InsertTextFormat.Snippet : InsertTextFormat.PlainText);
			item.setInsertTextMode(InsertTextMode.AsIs);
			if (candidate.command() != null && wrapper.isActive()) {
				item.setCommand(candidate.command());
			}
			final int caret = caretOffset();
			final var proposal = new LSCompletionProposal(doc, caret, item, wrapper);
			proposal.apply(viewer, '\0', 0, caret);
			final Point selection = proposal.getSelection(doc);
			if (selection != null && !LinkedModeModel.hasInstalledModel(doc)) {
				viewer.setSelectedRange(selection.x, selection.y);
				viewer.revealRange(selection.x, selection.y);
			}
			if (info != null) {
				info.fire(kind, ghost.text(), info.takeTimeSinceView());
			}
			accepted = true;
		} catch (BadLocationException e) {
			LanguageServerPlugin.logError(e);
		} finally {
			if (rewriteTarget != null) {
				rewriteTarget.endCompoundChange();
			}
			applying = false;
		}
		if (accepted) {
			// asked for by the user, like the accepted suggestion: also when requests are not automatic
			requestFollowUp(InlineCompletionTriggerKind.Invoked);
		}
	}

	/**
	 * Requests what comes after a suggestion that the user used up, by accepting it or by typing it to its
	 * end, at once rather than after the delay, if the preference asks for it. Nothing is requested while a
	 * snippet's placeholders are edited, as for any request.
	 *
	 * @return whether the follow-up request stands in for the automatic request that typing schedules
	 */
	private boolean requestFollowUp(InlineCompletionTriggerKind triggerKind) {
		final IPreferenceStore store = LanguageServerPlugin.getDefault().getPreferenceStore();
		if (!store.getBoolean(InlineCompletionPreferencePage.PREF_FOLLOW_UP)
				|| triggerKind == InlineCompletionTriggerKind.Automatic
						&& (focusLost || !store.getBoolean(InlineCompletionPreferencePage.PREF_AUTOMATIC))) {
			return false;
		}
		request(triggerKind, false);
		final PendingRequest sent = pending;
		if (sent != null) {
			sent.followUp = true;
		}
		return true;
	}

	// ---- requests ------------------------------------------------------------------------------------

	private void request(InlineCompletionTriggerKind triggerKind, boolean appendToSession) {
		display.timerExec(-1, automaticTrigger);
		final IDocument doc = document;
		if (disposed || doc == null || !canRequest(doc)) {
			return;
		}
		final URI uri = LSPEclipseUtils.toUri(doc);
		if (uri == null) {
			return;
		}
		final PendingRequest inFlight = pending;
		if (inFlight != null) {
			final boolean stale = System.nanoTime() - inFlight.sentAt > staleRequestNanos;
			if (triggerKind == InlineCompletionTriggerKind.Automatic && !appendToSession && !stale) {
				// one request at a time: its reply is shown if it still fits, otherwise a new request follows
				return;
			}
			cancelPending();
		}
		// with the popup open but no LSP proposal selected (editors open it while typing), request as usual
		final SelectedCompletion selected = contentAssistActive ? selectedCompletion : null;
		final int caret = caretOffset();
		final InlineCompletionParams params;
		try {
			final SelectedCompletionInfo selectedInfo = selected == null ? null
					: new SelectedCompletionInfo(LSPEclipseUtils.toRange(selected.start(), selected.end(), doc), selected.text());
			params = new InlineCompletionParams(LSPEclipseUtils.toTextDocumentIdentifier(uri),
					LSPEclipseUtils.toPosition(caret, doc), new InlineCompletionContext(triggerKind, selectedInfo));
		} catch (BadLocationException e) {
			LanguageServerPlugin.logError(e);
			return;
		}
		final RequestInfo sessionRequest = sessionInfo;
		final RequestInfo info = appendToSession && sessionRequest != null ? sessionRequest : new RequestInfo(uri);
		final var request = new PendingRequest(info, doc.get(), caret, triggerKind, selected);
		final InlineCompletionEventKind fetchKind = info == sessionRequest ? InlineCompletionEventKind.FETCH_ADDITIONAL
				: InlineCompletionEventKind.FETCH_FIRST;
		final var fetchReported = new AtomicBoolean();
		final List<CompletableFuture<@Nullable ServerResponse>> responses = LanguageServers.forDocument(doc)
				.withCapability(ServerCapabilities::getInlineCompletionProvider)
				.computeAll((wrapper, server) -> {
					// only servers with the capability get here, each on a thread of its own, possibly long after
					// the request was made when a server is still starting: by then it may be cancelled
					if (request.cancellation.isCanceled()) {
						return CompletableFuture.<@Nullable ServerResponse>completedFuture(null);
					}
					if (fetchReported.compareAndSet(false, true)) {
						info.fire(fetchKind, null, null);
						display.asyncExec(() -> requestReachedServer(request));
					}
					return request.cancellation.execute(server.getTextDocumentService().inlineCompletion(params))
							.handle((response, error) -> new ServerResponse(wrapper, response, error));
				});
		if (responses.isEmpty()) {
			return;
		}
		pending = request;
		request.remainingResponses = responses.size();
		for (final CompletableFuture<@Nullable ServerResponse> response : responses) {
			response.whenComplete((result, error) -> display.asyncExec(() -> onResponse(request, result, error)));
		}
	}

	/** Cancels the request in flight and the automatic request about to be sent, if any. */
	private void cancelPending() {
		display.timerExec(-1, automaticTrigger);
		final PendingRequest inFlight = pending;
		pending = null;
		if (inFlight != null) {
			inFlight.cancelled = true;
			inFlight.cancellation.cancel();
			publishStatus();
		}
	}

	private void requestReachedServer(PendingRequest request) {
		serverCapable = true;
		serverFailed = false;
		request.reachedServer = true;
		publishStatus();
	}

	private void onResponse(PendingRequest request, @Nullable ServerResponse result, @Nullable Throwable error) {
		handleResponse(request, result, error);
		publishStatus();
	}

	private void handleResponse(PendingRequest request, @Nullable ServerResponse result, @Nullable Throwable error) {
		request.remainingResponses--;
		final boolean last = request.remainingResponses == 0;
		if (last && pending == request) {
			pending = null;
		}
		final IDocument doc = document;
		if (disposed || doc == null || request.cancelled) {
			return;
		}
		if (error != null) {
			request.failed |= logFailure(null, error);
		} else if (result != null && result.error() != null) {
			request.failed |= logFailure(result.wrapper(), castNonNull(result.error()));
		} else if (result != null) {
			failingServers.remove(result.wrapper());
			final Document sent = request.sentDocument();
			final List<InlineCompletionCandidate> candidates = new ArrayList<>();
			for (final InlineCompletionCandidate candidate : CandidateNormalizer.normalize(result.response(), sent,
					request.caret, result.wrapper(), snippet -> expandSnippet(result.wrapper(), doc, snippet, caretOffset()))) {
				final SelectedCompletion selected = request.selected;
				if (selected != null && !GhostTextComputer.extendsSelectedCompletion(candidate, selected.start(),
						selected.end(), selected.text())) {
					continue;
				}
				// carry it over the edits made at the caret since the request was sent
				final InlineCompletionCandidate current = replay(candidate, request.edits);
				if (current != null) {
					candidates.add(current);
				}
			}
			if (!candidates.isEmpty()) {
				InlineCompletionSession current = session;
				if (current == null || sessionInfo != request.info) {
					current = new InlineCompletionSession(request.triggerKind, request.selected != null);
					session = current;
					sessionInfo = request.info;
					requestedAlternatives = false;
					selectionCandidates = List.of();
				}
				final int candidatesBefore = current.size();
				current.addCandidates(candidates);
				if (current.size() > candidatesBefore && !request.viewScheduled) {
					request.viewScheduled = true;
					request.info.viewDueSince = request.sentAt;
				}
				if (request.selected != null) {
					final var all = new ArrayList<>(selectionCandidates);
					all.addAll(candidates);
					selectionCandidates = List.copyOf(all);
					selectionInfo = request.info;
				}
				show();
			}
		}
		if (!last) {
			return;
		}
		if (request.reachedServer) {
			lastRequestFailed = request.failed;
		}
		if (snapshot == null && session != null && !contentAssistActive) {
			// none of the candidates can be shown here: do not keep them hidden, to appear later elsewhere
			endSession();
		}
		if (snapshot == null && !request.edits.isEmpty()) {
			// the user moved on while waiting and nothing fits any more: ask again for where they are now.
			// The user did not ask for a follow-up request as such, so it is asked again only as any
			// request is while typing: not when requests are not automatic.
			final InlineCompletionTriggerKind triggerKind = request.followUp ? InlineCompletionTriggerKind.Automatic
					: request.triggerKind;
			if (triggerKind == InlineCompletionTriggerKind.Invoked || LanguageServerPlugin.getDefault()
					.getPreferenceStore().getBoolean(InlineCompletionPreferencePage.PREF_AUTOMATIC)) {
				display.asyncExec(() -> {
					if (!disposed && pending == null && snapshot == null) {
						request(triggerKind, false);
					}
				});
			}
		} else if (request.triggerKind == InlineCompletionTriggerKind.Invoked && session == null && !request.followUp) {
			// the user did not ask for a follow-up request as such: finding nothing is not worth a message
			setStatusMessage(Messages.InlineCompletion_noSuggestions);
			noSuggestionsShown = true;
		}
	}

	/**
	 * Returns the candidate with its range carried over the given edits, or {@code null} if an edit
	 * removed its start (the same rule as {@link InlineCompletionSession#documentChanged}).
	 */
	private static @Nullable InlineCompletionCandidate replay(InlineCompletionCandidate candidate, List<int[]> edits) {
		TrackedRange range = new TrackedRange(candidate.start(), candidate.end());
		for (final int[] edit : edits) {
			if (edit[0] < range.start()) {
				return null;
			}
			range = range.apply(edit[0], edit[1], edit[2]);
			if (range == null) {
				return null;
			}
		}
		return new InlineCompletionCandidate(candidate.source(), range.start(), range.end(), candidate.text(),
				candidate.snippet(), candidate.filterText(), candidate.command());
	}

	/**
	 * Logs a failed request, once per server until it succeeds again.
	 *
	 * @return whether it really failed, rather than being cancelled or outdated
	 */
	private boolean logFailure(@Nullable LanguageServerWrapper wrapper, Throwable error) {
		Throwable cause = error;
		while (cause instanceof CompletionException && cause.getCause() != null) {
			cause = castNonNull(cause.getCause());
		}
		if (cause instanceof CancellationException || CancellationUtil.isRequestCancelledException(cause)
				|| isContentModified(cause)) {
			return false;
		}
		if (wrapper == null || failingServers.add(wrapper)) {
			LanguageServerPlugin.logError(cause);
		}
		return true;
	}

	/** Returns whether the server gave up because the document changed, which typing makes usual. */
	private static boolean isContentModified(Throwable error) {
		return error instanceof ResponseErrorException responseError && responseError.getResponseError() != null
				&& responseError.getResponseError().getCode() == ResponseErrorCode.ContentModified.getValue();
	}

	private String expandSnippet(LanguageServerWrapper wrapper, IDocument doc, String snippet, int offset) {
		return new LSCompletionProposal(doc, offset, new CompletionItem(""), wrapper).expandSnippet(viewer, snippet, offset); //$NON-NLS-1$
	}

	private boolean canRequest(IDocument doc) {
		if (!viewer.isEditable() || textWidget.isDisposed() || textWidget.getSelectionCount() > 0
				|| textWidget.getBlockSelection() || LinkedModeModel.hasInstalledModel(doc) || isComposing() || saving) {
			return false;
		}
		if (!InlineCompletionExtensions.getInstance().isEnabled()) {
			return false;
		}
		final ISelection selection = viewer.getSelectionProvider().getSelection();
		return !(selection instanceof IBlockTextSelection)
				&& !(selection instanceof IMultiTextSelection multi && multi.getRegions().length > 1);
	}

	private void scheduleAutomaticRequest() {
		final IPreferenceStore store = LanguageServerPlugin.getDefault().getPreferenceStore();
		if (!disposed && !focusLost && store.getBoolean(InlineCompletionPreferencePage.PREF_AUTOMATIC)) {
			display.timerExec(Math.max(0, store.getInt(InlineCompletionPreferencePage.PREF_DELAY)), automaticTrigger);
		}
	}

	// ---- status --------------------------------------------------------------------------------------

	/**
	 * Finds out, without blocking, whether a server for the document has the capability, and whether one that
	 * might have it failed to start. A server that cannot be started does not keep the others from being found.
	 */
	private void refreshServerCapable() {
		final IDocument doc = document;
		if (doc == null) {
			return;
		}
		final URI uri = LSPEclipseUtils.toUri(doc);
		final List<CompletableFuture<ServerCheck>> checks = LanguageServers.forDocument(doc)
				.computeAll((wrapper, server) -> wrapper.getServerCapabilitiesAsync(uri)
						.thenApply(capabilities -> capabilities != null
								&& LSPEclipseUtils.hasCapability(capabilities.getInlineCompletionProvider())))
				.stream().map(check -> check.handle(ServerCheck::of)).toList();
		if (checks.isEmpty()) {
			// answered already: applied at once, so that the progress is not shown in the meantime
			applyServerChecks(List.of());
			return;
		}
		CompletableFuture.allOf(checks.toArray(new CompletableFuture<?>[0])).thenRun(() -> {
			final List<ServerCheck> results = checks.stream().map(CompletableFuture::join).toList();
			display.asyncExec(() -> {
				if (!disposed && document == doc) {
					applyServerChecks(results);
				}
			});
		});
	}

	/** Takes the answers of the servers of the document about the capability. To be called on the UI thread. */
	private void applyServerChecks(List<ServerCheck> results) {
		serverCapable = results.contains(ServerCheck.CAPABLE);
		serverFailed = !serverCapable && results.contains(ServerCheck.FAILED);
		serversChecked = true;
		publishStatus();
	}

	/** The outcome of checking one server of the document for the capability. */
	private enum ServerCheck {
		CAPABLE, NOT_CAPABLE,
		/** The server failed to start, or stopped right after, so whether it has the capability is unknown. */
		FAILED;

		static ServerCheck of(@Nullable Boolean capable, @Nullable Throwable error) {
			if (error != null || capable == null) {
				return FAILED;
			}
			return capable ? CAPABLE : NOT_CAPABLE;
		}
	}

	/** Shows the status of this editor, if it is the active one. */
	private void publishStatus() {
		if (disposed || UI.getActiveTextViewer() != viewer) {
			return;
		}
		final PendingRequest inFlight = pending;
		final InlineCompletionStatus.State state;
		if (document == null) {
			// nothing to check the servers for, so nothing is pending either
			state = InlineCompletionStatus.State.NOT_APPLICABLE;
		} else if (inFlight != null && inFlight.reachedServer) {
			state = InlineCompletionStatus.State.FETCHING;
		} else if (lastRequestFailed || serverFailed) {
			state = InlineCompletionStatus.State.ERROR;
		} else if (serverCapable) {
			state = InlineCompletionStatus.State.ready();
		} else {
			state = serversChecked ? InlineCompletionStatus.State.NOT_APPLICABLE
					: InlineCompletionStatus.State.INITIALIZING;
		}
		InlineCompletionStatus.getInstance().setState(state);
	}

	// ---- edits, caret, keys ----------------------------------------------------------------------------

	private void onCaretMoved() {
		clearNoSuggestions();
		if (changeInProgress || applying) {
			// moved by an edit, which is handled as such
			return;
		}
		// a request for where the caret was is of no use any more
		cancelPending();
		// Check once pending edits are processed: a caret move caused by typing through the ghost text
		// has then updated where it is shown, while any other move leaves it behind.
		display.asyncExec(() -> {
			if (disposed || applying || changeInProgress) {
				return;
			}
			final Snapshot current = snapshot;
			if (current != null && (caretOffset() != current.caret() || textWidget.getSelectionCount() > 0)) {
				endSession();
			}
		});
	}

	private void onVerifyKey(VerifyEvent event) {
		if (!event.doit) {
			return;
		}
		if (event.character == SWT.ESC && (event.stateMask & SWT.MODIFIER_MASK) == 0) {
			// dismiss, but let Escape do whatever else it does
			dismiss();
			return;
		}
		if (event.character != SWT.TAB) {
			return;
		}
		final Snapshot current = upToDateSnapshot();
		if (current == null) {
			return;
		}
		final String linePrefix = linePrefix(current.caret());
		if (TabKeyPolicy.tabAccepts(event.character, event.stateMask, painted, linePrefix, current.ghost().text(),
				TabKeyPolicy.tabInsertion(linePrefix, textWidget.getTabs(), EditorsUI.getPreferenceStore()
						.getBoolean(AbstractDecoratedTextEditorPreferenceConstants.EDITOR_SPACES_FOR_TABS)))) {
			event.doit = false;
			accept();
		}
	}

	/**
	 * Returns the ghost text shown for the current document and caret. Edits and caret moves update it
	 * once pending UI events are processed, so a key typed right after them, before that, would act on
	 * the ghost text shown before them.
	 */
	private @Nullable Snapshot upToDateSnapshot() {
		final Snapshot current = snapshot;
		if (current == null || (!changeInProgress && current.caret() == caretOffset())) {
			return current;
		}
		return show() ? snapshot : null;
	}

	private void onDocumentChanged(DocumentEvent event) {
		if (applying) {
			// our own edit: nothing to update, but caret moves must be noticed again afterwards
			changeInProgress = false;
			return;
		}
		clearNoSuggestions();
		final String text = event.getText() == null ? "" : event.getText(); //$NON-NLS-1$
		final EditKind kind = EditKind.classify(caretBeforeChange, event.getOffset(), event.getLength(), text);
		final InlineCompletionSession current = session;
		final Snapshot shown = snapshot;
		// text inserted where the ghost text is shown that is close to it, see afterDocumentChanged
		final String nearMatch = kind == EditKind.TYPE_AT_CARET && current != null && !current.isSelectionBound()
				&& shown != null && shown.caret() == caretBeforeChange && shown.ghost().anchor() == event.getOffset()
				&& GhostTextComputer.isNearMatch(text, shown.ghost().text()) ? text : null;
		if (current != null) {
			if (current.isSelectionBound()) {
				// keep the candidates in case this change is the application of the selected proposal
				appliedSelection = selectedCompletion;
			}
			if (kind == EditKind.OTHER) {
				endSession();
			} else {
				current.documentChanged(event.getOffset(), event.getLength(), text.length());
			}
		}
		display.timerExec(-1, automaticTrigger);
		final PendingRequest inFlight = pending;
		if (inFlight != null) {
			if (kind == EditKind.OTHER) {
				cancelPending();
			} else {
				inFlight.edits.add(new int[] { event.getOffset(), event.getLength(), text.length() });
			}
		}
		final boolean userEdit = kind.triggersAutomatically() && !undoRedoInProgress && !saving;
		display.asyncExec(() -> afterDocumentChanged(userEdit, nearMatch));
	}

	/**
	 * @param nearMatch the text inserted if it is close to the suggestion that was shown, see
	 *            {@link GhostTextComputer#isNearMatch}
	 */
	private void afterDocumentChanged(boolean userEdit, @Nullable String nearMatch) {
		changeInProgress = false;
		if (disposed) {
			return;
		}
		final RequestInfo info = sessionInfo;
		final boolean typedCompletion = userEdit && fireIfTypedCompletion();
		if (session != null && show()) {
			return;
		}
		endSession();
		if (userEdit && nearMatch != null && info != null && !typedCompletion) {
			// the user wrote much the same as the suggestion, which ends it: that counts as taking it over
			info.fire(InlineCompletionEventKind.ACCEPT_EDIT, nearMatch, info.takeTimeSinceView());
		}
		if (userEdit && !(typedCompletion && requestFollowUp(InlineCompletionTriggerKind.Automatic))) {
			scheduleAutomaticRequest();
		}
	}

	/**
	 * Reports it when what the user typed is the suggestion, rather than accepting it.
	 *
	 * @return whether the user typed the suggestion to its end
	 */
	private boolean fireIfTypedCompletion() {
		final InlineCompletionSession current = session;
		final RequestInfo info = sessionInfo;
		final IDocument doc = document;
		if (current != null && info != null && doc != null) {
			final String typed = current.typedCompletion(doc, caretOffset());
			if (typed != null) {
				info.fire(InlineCompletionEventKind.ACCEPT_EDIT, typed, info.takeTimeSinceView());
				return true;
			}
		}
		return false;
	}

	// ---- showing -------------------------------------------------------------------------------------

	private boolean show() {
		final InlineCompletionSession current = session;
		final IDocument doc = document;
		if (current == null || doc == null) {
			hide();
			return false;
		}
		final int caret = caretOffset();
		final GhostText ghost = current.current(doc, caret);
		if (ghost == null) {
			hide();
			return false;
		}
		return display(ghost, caret);
	}

	private boolean display(GhostText ghost, int caret) {
		final IDocument doc = document;
		if (doc == null) {
			return false;
		}
		final List<MiningSpec> specs;
		final IRegion moved;
		final Geometry geometry = geometry();
		try {
			specs = GhostTextLayout.layout(doc, ghost, textWidget.getTabs(), this::isLineVisible, contentAssistActive,
					geometry.wordWrap() ? this::lineBreaks : null);
			moved = GhostTextLayout.movedText(doc, ghost, specs);
		} catch (BadLocationException e) {
			LanguageServerPlugin.logError(e);
			hide();
			return false;
		}
		final Snapshot old = snapshot;
		snapshot = new Snapshot(ghost, caret, specs, moved);
		laidOutFor = geometry;
		final IRegion oldMoved = old == null ? null : old.moved();
		if (!Objects.equals(oldMoved, moved)) {
			invalidatePresentation(oldMoved);
			invalidatePresentation(moved);
		}
		registerOccupied(doc, specs, moved);
		updateBottomMargin(specs);
		setVisibleContext(true);
		updateStatus(doc, caret);
		if (old != null && hasSameStructure(shownMinings, specs)) {
			for (int i = 0; i < specs.size(); i++) {
				shownMinings.get(i).update(specs.get(i));
			}
			// the minings these replace are drawn until the code mining manager has all providers' minings
			if (hasSameStructure(replacedMinings, specs)) {
				for (int i = 0; i < specs.size(); i++) {
					replacedMinings.get(i).update(specs.get(i));
				}
			}
			textWidget.redraw();
		} else {
			painted = false;
			refreshCodeMinings();
		}
		return true;
	}

	private Geometry geometry() {
		final boolean wordWrap = textWidget.getWordWrap() && !contentAssistActive;
		return wordWrap ? new Geometry(textWidget.getTabs(), true, wrapWidth(), textWidget.getFont())
				: new Geometry(textWidget.getTabs(), false, 0, null);
	}

	/** Returns the width StyledText wraps lines to. */
	private int wrapWidth() {
		return textWidget.getClientArea().width - textWidget.getLeftMargin() - textWidget.getRightMargin();
	}

	/** Returns where the editor breaks the given line with word wrap on, as StyledText does. */
	private int[] lineBreaks(String line) {
		final var layout = new TextLayout(display);
		try {
			layout.setFont(textWidget.getFont());
			layout.setWidth(Math.max(1, wrapWidth()));
			layout.setText(line);
			final int[] offsets = layout.getLineOffsets();
			return offsets.length <= 2 ? new int[0] : Arrays.copyOfRange(offsets, 1, offsets.length - 1);
		} finally {
			layout.dispose();
		}
	}

	private void hide() {
		final IDocument doc = document;
		final Snapshot shown = snapshot;
		if (shown == null) {
			return;
		}
		snapshot = null;
		InlineCompletionPopup.hidePopup();
		invalidatePresentation(shown.moved());
		if (doc != null) {
			GhostTextRegistry.clear(doc);
		}
		restoreBottomMargin();
		setVisibleContext(false);
		setStatusMessage(null);
		refreshCodeMinings();
	}

	/**
	 * Returns whether the shown minings can draw the given layout: same kinds at the same (tracked)
	 * positions, so that updating their labels is enough.
	 */
	private static boolean hasSameStructure(List<GhostMining> minings, List<MiningSpec> specs) {
		if (minings.size() != specs.size()) {
			return false;
		}
		for (int i = 0; i < specs.size(); i++) {
			final MiningSpec spec = specs.get(i);
			final GhostMining mining = minings.get(i);
			final Position position = mining.getPosition();
			if (position.isDeleted() || position.getOffset() != spec.offset() || position.getLength() != spec.length()
					|| kindOf(mining) != spec.kind()) {
				return false;
			}
		}
		return true;
	}

	private static Kind kindOf(GhostMining mining) {
		if (mining instanceof GhostTextMinings.Header) {
			return Kind.HEADER;
		}
		return mining instanceof GhostTextMinings.EndOfDocument ? Kind.END_OF_DOCUMENT : Kind.CONTENT;
	}

	/**
	 * Creates the minings drawing the shown ghost text; called by the provider on every refresh, on the
	 * UI thread.
	 */
	List<GhostMining> createMinings(InlineCompletionProvider provider) {
		final IDocument doc = document;
		removeTrackedPositions(doc);
		replacedMinings = shownMinings;
		final Snapshot current = snapshot;
		if (current == null || doc == null) {
			shownMinings = List.of();
			return shownMinings;
		}
		final var minings = new ArrayList<GhostMining>(current.specs().size());
		try {
			for (final MiningSpec spec : current.specs()) {
				final var position = new Position(spec.offset(), spec.length());
				doc.addPosition(position);
				trackedPositions.add(position);
				minings.add(GhostTextMinings.create(spec, position, provider, this));
			}
		} catch (BadLocationException e) {
			LanguageServerPlugin.logError(e);
			removeTrackedPositions(doc);
			minings.clear();
		}
		shownMinings = List.copyOf(minings);
		return shownMinings;
	}

	/** Has the presentation of the given range computed again, to hide the moved text or show it again. */
	private void invalidatePresentation(@Nullable IRegion region) {
		final IDocument doc = document;
		if (region == null || doc == null || textWidget.isDisposed()
				|| !(viewer instanceof ITextViewerExtension2 extension)) {
			return;
		}
		final int start = Math.min(region.getOffset(), doc.getLength());
		final int end = Math.min(region.getOffset() + region.getLength(), doc.getLength());
		if (start < end) {
			extension.invalidateTextPresentation(start, end - start);
		}
	}

	private void removeTrackedPositions(@Nullable IDocument doc) {
		if (doc != null) {
			trackedPositions.forEach(doc::removePosition);
		}
		trackedPositions.clear();
	}

	/** Refreshes the code minings once the current UI event is processed, coalescing requests. */
	private void refreshCodeMinings() {
		if (refreshScheduled || disposed) {
			return;
		}
		refreshScheduled = true;
		display.asyncExec(() -> {
			refreshScheduled = false;
			if (disposed || textWidget.isDisposed()) {
				return;
			}
			final var extension = (ISourceViewerExtension5) viewer;
			final IDocument doc = document;
			if (doc == null) {
				extension.updateCodeMinings();
			} else {
				GhostTextRegistry.refreshForGhostText(doc, extension::updateCodeMinings);
			}
		});
	}

	private void registerOccupied(IDocument doc, List<MiningSpec> specs, @Nullable IRegion moved) {
		int contentOffset = -1;
		int headerLine = -1;
		for (final MiningSpec spec : specs) {
			if (spec.kind() == Kind.HEADER) {
				try {
					headerLine = doc.getLineOfOffset(spec.offset());
				} catch (BadLocationException e) {
					// ignore
				}
			} else if (spec.kind() == Kind.CONTENT || contentOffset < 0) {
				// the first line, at the caret, rather than further lines below the end of the document
				contentOffset = spec.offset();
			}
		}
		GhostTextRegistry.set(doc, contentOffset, headerLine, moved == null ? -1 : moved.getOffset(),
				moved == null ? 0 : moved.getLength());
	}

	private void updateBottomMargin(List<MiningSpec> specs) {
		final int rows = specs.stream().filter(spec -> spec.kind() == Kind.END_OF_DOCUMENT)
				.mapToInt(spec -> spec.rows().size()).sum();
		if (rows == 0) {
			restoreBottomMargin();
			return;
		}
		if (originalBottomMargin < 0) {
			originalBottomMargin = textWidget.getBottomMargin();
		}
		textWidget.setBottomMargin(originalBottomMargin + rows * (textWidget.getLineHeight() + textWidget.getLineSpacing()));
	}

	private void restoreBottomMargin() {
		if (originalBottomMargin >= 0 && !textWidget.isDisposed()) {
			textWidget.setBottomMargin(originalBottomMargin);
			textWidget.redraw();
		}
		originalBottomMargin = -1;
	}

	private void setVisibleContext(boolean visible) {
		final IContextService contextService = editor == null ? null : editor.getSite().getService(IContextService.class);
		if (visible && contextActivation == null && contextService != null) {
			contextActivation = contextService.activateContext(VISIBLE_CONTEXT_ID);
		} else if (!visible && contextActivation != null) {
			if (contextService != null) {
				contextService.deactivateContext(contextActivation);
			}
			contextActivation = null;
		}
	}

	private void updateStatus(IDocument doc, int caret) {
		final InlineCompletionSession current = session;
		if (current != null) {
			final int[] position = current.position(doc, caret);
			setStatusMessage(NLS.bind(Messages.InlineCompletion_status, position[0], position[1]));
		}
	}

	private void clearNoSuggestions() {
		if (noSuggestionsShown) {
			noSuggestionsShown = false;
			setStatusMessage(null);
		}
	}

	private void setStatusMessage(@Nullable String message) {
		final IEditorSite site = editor == null ? null : editor.getEditorSite();
		if (site != null) {
			final IStatusLineManager statusLine = site.getActionBars().getStatusLineManager();
			if (statusLine != null) {
				statusLine.setMessage(message);
			}
		}
	}

	// ---- called by the minings -------------------------------------------------------------------------

	boolean isOwnWidget(StyledText widget) {
		return widget == textWidget;
	}

	/**
	 * Returns how the editor draws the moved text, for drawing it at the end of the last row, where its
	 * characters start at the given column: one style for each character of the row's moved part, with
	 * the editor's foreground and font resolved, without background.
	 */
	List<TextStyle> movedTextStyles(int movedLength, int startColumn) {
		final Snapshot current = snapshot;
		final IDocument doc = document;
		final IRegion moved = current == null ? null : current.moved();
		final var styles = new ArrayList<TextStyle>(movedLength);
		String movedText = ""; //$NON-NLS-1$
		StyleRange[] ranges = new StyleRange[0];
		if (moved != null && doc != null) {
			try {
				movedText = doc.get(moved.getOffset(), moved.getLength());
				final IRegion widgetRange = viewer instanceof ITextViewerExtension5 extension
						? extension.modelRange2WidgetRange(moved)
						: moved;
				if (widgetRange != null && widgetRange.getLength() == moved.getLength()) {
					ranges = textWidget.getStyleRanges(widgetRange.getOffset(), widgetRange.getLength(), true);
					for (final StyleRange range : ranges) {
						range.start -= widgetRange.getOffset();
					}
				}
			} catch (BadLocationException e) {
				movedText = ""; //$NON-NLS-1$
			}
		}
		final int[] sources = GhostTextLayout.movedRowSources(movedText, startColumn, textWidget.getTabs());
		int next = 0;
		for (int i = 0; i < movedLength; i++) {
			final int source = i < sources.length ? sources[i] : -1;
			StyleRange range = null;
			if (source >= 0) {
				while (next < ranges.length && ranges[next].start + ranges[next].length <= source) {
					next++;
				}
				if (next < ranges.length && ranges[next].start <= source) {
					range = ranges[next];
				}
			}
			styles.add(editorStyle(range));
		}
		return styles;
	}

	/** Returns the style the editor draws text with, given the widget's style range over it. */
	private TextStyle editorStyle(@Nullable StyleRange range) {
		final var style = range == null ? new TextStyle() : new TextStyle(range);
		style.background = null;
		style.metrics = null;
		style.borderStyle = SWT.NONE;
		if (style.foreground == null) {
			style.foreground = textWidget.getForeground();
		}
		if (style.font == null) {
			style.font = styledFont(range == null ? SWT.NORMAL : range.fontStyle);
		}
		return style;
	}

	/** Returns the editor font in the given style, as StyledText draws text with that font style. */
	private Font styledFont(int fontStyle) {
		final Font base = textWidget.getFont();
		final int style = fontStyle & (SWT.BOLD | SWT.ITALIC);
		if (style == SWT.NORMAL) {
			return base;
		}
		if (base != styledFontsBase) {
			disposeStyledFonts();
			styledFontsBase = base;
		}
		Font font = styledFonts[style];
		if (font == null) {
			final FontData[] data = base.getFontData();
			for (final FontData fontData : data) {
				fontData.setStyle(fontData.getStyle() | style);
			}
			font = new Font(display, data);
			styledFonts[style] = font;
		}
		return font;
	}

	private void disposeStyledFonts() {
		for (int i = 0; i < styledFonts.length; i++) {
			final Font font = styledFonts[i];
			if (font != null) {
				font.dispose();
				styledFonts[i] = null;
			}
		}
		styledFontsBase = null;
	}

	void ghostPainted() {
		painted = true;
		final Snapshot current = snapshot;
		final RequestInfo info = sessionInfo;
		final Long viewDueSince = info == null ? null : info.viewDueSince;
		if (info != null && viewDueSince != null && current != null) {
			final long now = System.nanoTime();
			info.viewDueSince = null;
			info.viewedAt = now;
			info.fire(InlineCompletionEventKind.VIEW, null, TimeUnit.NANOSECONDS.toMillis(now - viewDueSince));
		}
		final IRegion moved = current == null ? null : current.moved();
		if (current != rehiddenFor) {
			rehiddenFor = current;
			rehidden = 0;
		}
		if (moved != null && rehidden < MAX_REHIDDEN && wasReset(moved)) {
			// JFace resets the style of the character a removed line content mining covered, which can
			// be moved text: hide it again (a few times at most, should the hiding not take). Until JFace
			// removes that mining, it keeps the character wide: waited out, not counted
			rehidden++;
			display.asyncExec(() -> {
				if (!disposed && snapshot == current) {
					invalidatePresentation(moved);
				}
			});
		}
	}

	/**
	 * Returns whether some of the given model range lost the zero width it is hidden with, rather than having it or
	 * the width of a line content mining that covers it.
	 */
	private boolean wasReset(IRegion region) {
		final IRegion widgetRange = viewer instanceof ITextViewerExtension5 extension
				? extension.modelRange2WidgetRange(region)
				: region;
		if (widgetRange == null) {
			return false;
		}
		int styledUpTo = widgetRange.getOffset();
		for (final StyleRange range : textWidget.getStyleRanges(widgetRange.getOffset(), widgetRange.getLength(), true)) {
			if (range.start > styledUpTo || range.metrics == null) {
				return true;
			}
			styledUpTo = Math.max(styledUpTo, range.start + range.length);
		}
		return styledUpTo < widgetRange.getOffset() + widgetRange.getLength();
	}

	// ---- completion popup ------------------------------------------------------------------------------

	private final class CompletionListener implements ICompletionListener, ICompletionListenerExtension2 {

		@Override
		public void assistSessionStarted(ContentAssistEvent event) {
			contentAssistActive = true;
			proposalApplied = false;
			selectedCompletion = null;
			appliedSelection = null;
			selectionCandidates = List.of();
			// the popup covers the lines below the caret: show only the first line
			if (session != null) {
				show();
			}
		}

		@Override
		public void assistSessionEnded(ContentAssistEvent event) {
			// applied() may be notified after this, so decide once the current event is processed
			display.asyncExec(() -> {
				contentAssistActive = false;
				selectedCompletion = null;
				if (disposed) {
					return;
				}
				if (!textWidget.isFocusControl()) {
					// the popup closed because the user went elsewhere: do what losing the focus does
					focusLost = true;
					fireDisabled();
					clear();
					return;
				}
				final InlineCompletionSession current = session;
				final PendingRequest inFlight = pending;
				if (!proposalApplied && (current != null && current.isSelectionBound()
						|| inFlight != null && inFlight.selected != null)) {
					// what was shown or asked for extends a proposal that is gone
					clear();
					scheduleAutomaticRequest();
				} else if (current != null) {
					// show the further lines that were hidden under the popup
					show();
				}
			});
		}

		@Override
		public void selectionChanged(@Nullable ICompletionProposal proposal, boolean smartToggle) {
			final SelectedCompletion selected = toSelectedCompletion(proposal);
			if (selected == null ? selectedCompletion == null : selected.equals(selectedCompletion)) {
				return;
			}
			final SelectedCompletion previous = selectedCompletion;
			if (selected != null && previous != null && selected.start() == previous.start()
					&& selected.text().equals(previous.text())) {
				// The popup re-selects the same proposal after each typed character, its range now ending at
				// the new caret: what is shown still extends it, and typing through it updates it.
				selectedCompletion = selected;
				return;
			}
			selectedCompletion = selected;
			selectionCandidates = List.of();
			// a reply for the previously selected proposal would not extend the new one
			cancelPending();
			if (selected != null) {
				// what was shown does not extend the newly selected proposal
				endSession();
				scheduleAutomaticRequest();
			} else if (session != null && session.isSelectionBound()) {
				endSession();
			}
		}

		@Override
		public void applied(@Nullable ICompletionProposal proposal) {
			proposalApplied = true;
			final SelectedCompletion selected = appliedSelection != null ? appliedSelection : selectedCompletion;
			final List<InlineCompletionCandidate> candidates = selectionCandidates;
			appliedSelection = null;
			selectionCandidates = List.of();
			final IDocument doc = document;
			final RequestInfo info = selectionInfo;
			if (selected == null || candidates.isEmpty() || doc == null || info == null) {
				return;
			}
			// the selected text now replaces the selected range: continue with what the candidates add to it
			final int end = selected.start() + selected.text().length();
			final var moved = candidates.stream().map(candidate -> new InlineCompletionCandidate(candidate.source(),
					selected.start(), end, candidate.text(), candidate.snippet(), candidate.filterText(), candidate.command()))
					.toList();
			final var current = new InlineCompletionSession(InlineCompletionTriggerKind.Automatic, false);
			current.addCandidates(moved);
			session = current;
			sessionInfo = info;
			display.asyncExec(() -> {
				if (!disposed && session == current) {
					show();
				}
			});
		}
	}

	private @Nullable SelectedCompletion toSelectedCompletion(@Nullable ICompletionProposal proposal) {
		final IDocument doc = document;
		if (!(proposal instanceof LSCompletionProposal lsProposal) || doc == null) {
			return null;
		}
		try {
			final TextEdit edit = lsProposal.getEffectiveEdit(viewer, caretOffset());
			final var range = edit.getRange();
			if (range.getStart().getLine() != range.getEnd().getLine()) {
				return null;
			}
			final int start = LSPEclipseUtils.toOffset(range.getStart(), doc);
			final int end = LSPEclipseUtils.toOffset(range.getEnd(), doc);
			// sent even when it replaces the typed text by something else, such as "String" for "str": the
			// server must then extend it, and what cannot be shown as an insertion is not shown
			return new SelectedCompletion(start, end, edit.getNewText());
		} catch (BadLocationException e) {
			return null;
		} catch (RuntimeException e) {
			// a failure here must not get in the way of the completion popup
			LanguageServerPlugin.logError(e);
			return null;
		}
	}

	// ---- helpers ---------------------------------------------------------------------------------------

	private int caretOffset() {
		return viewer.getSelectedRange().x;
	}

	private String linePrefix(int offset) {
		final IDocument doc = document;
		if (doc == null) {
			return ""; //$NON-NLS-1$
		}
		try {
			final IRegion line = doc.getLineInformationOfOffset(offset);
			return doc.get(line.getOffset(), offset - line.getOffset());
		} catch (BadLocationException e) {
			return ""; //$NON-NLS-1$
		}
	}

	private boolean isLineVisible(int modelLine) {
		return !(viewer instanceof ITextViewerExtension5 extension) || extension.modelLine2WidgetLine(modelLine) >= 0;
	}

	private boolean isComposing() {
		final var ime = textWidget.getIME();
		return ime != null && ime.getText() != null && !ime.getText().isEmpty();
	}

	private @Nullable ContentAssistantFacade contentAssistantFacade() {
		return viewer instanceof ISourceViewerExtension4 extension ? extension.getContentAssistantFacade() : null;
	}

	private static @Nullable IOperationHistory operationHistory() {
		return PlatformUI.isWorkbenchRunning() ? PlatformUI.getWorkbench().getOperationSupport().getOperationHistory() : null;
	}

	// ---- test support ----------------------------------------------------------------------------------

	/** Returns the ghost text shown, or {@code null}; for tests. */
	public @Nullable GhostText getShownGhostText() {
		final Snapshot current = snapshot;
		return current == null ? null : current.ghost();
	}

	/** Returns the layout of the ghost text shown, empty if none; for tests. */
	public List<MiningSpec> getShownLayout() {
		final Snapshot current = snapshot;
		return current == null ? List.of() : current.specs();
	}

	/** Returns the session of the latest request, or {@code null}; for tests. */
	public @Nullable InlineCompletionSession getSession() {
		return session;
	}

	/**
	 * Returns the styles of the characters drawn for the moved text at the end of the last row, empty if
	 * none; for tests.
	 */
	public List<TextStyle> getMovedTextStyles() {
		for (final MiningSpec spec : getShownLayout()) {
			if (spec.moved() > 0) {
				return movedTextStyles(spec.moved(), spec.movedColumn());
			}
		}
		return List.of();
	}

	/** Returns whether the status line says that an explicit request found nothing; for tests. */
	public boolean isNoSuggestionsShown() {
		return noSuggestionsShown;
	}

	/** Returns whether the ghost text shown has been drawn; for tests. */
	public boolean isGhostPainted() {
		return painted;
	}

	/** Sets how long a request holds back new requests without a reply; for tests. */
	public void setStaleRequestTimeout(long millis) {
		staleRequestNanos = TimeUnit.MILLISECONDS.toNanos(millis);
	}
}
