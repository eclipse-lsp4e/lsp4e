/*******************************************************************************
 * Copyright (c) 2016, 2023 Red Hat Inc. and others.
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *  Mickael Istria (Red Hat Inc.) - initial implementation
 *  Lucas Bullen (Red Hat Inc.) - Bug 520700 - TextEditors within FormEditors are not supported *   Lucas Bullen (Red Hat Inc.) - Refactored for incomplete completion lists
 *								- Refactored for incomplete completion lists
 *******************************************************************************/
package org.eclipse.lsp4e.operations.completion;

import static org.eclipse.lsp4e.internal.ArrayUtil.NO_CHARS;
import static org.eclipse.lsp4e.internal.NullSafetyHelper.castNonNull;

import java.net.URI;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.ITextViewer;
import org.eclipse.jface.text.contentassist.CompletionProposal;
import org.eclipse.jface.text.contentassist.ContentAssistEvent;
import org.eclipse.jface.text.contentassist.ICompletionListener;
import org.eclipse.jface.text.contentassist.ICompletionProposal;
import org.eclipse.jface.text.contentassist.IContentAssistProcessor;
import org.eclipse.jface.text.contentassist.IContextInformation;
import org.eclipse.jface.text.contentassist.IContextInformationValidator;
import org.eclipse.jface.text.source.ContentAssistantFacade;
import org.eclipse.jface.text.source.ISourceViewerExtension4;
import org.eclipse.lsp4e.LSPEclipseUtils;
import org.eclipse.lsp4e.LanguageServerPlugin;
import org.eclipse.lsp4e.LanguageServerWrapper;
import org.eclipse.lsp4e.LanguageServers;
import org.eclipse.lsp4e.internal.CancellationSupport;
import org.eclipse.lsp4e.internal.CancellationUtil;
import org.eclipse.lsp4e.ui.Messages;
import org.eclipse.lsp4e.ui.UI;
import org.eclipse.lsp4j.CompletionContext;
import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.CompletionItemDefaults;
import org.eclipse.lsp4j.CompletionList;
import org.eclipse.lsp4j.CompletionParams;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.SignatureHelpParams;
import org.eclipse.lsp4j.SignatureInformation;
import org.eclipse.lsp4j.jsonrpc.CancelChecker;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.ui.texteditor.ITextEditor;

import com.google.common.base.Functions;
import com.google.common.base.Strings;

public class LSContentAssistProcessor implements IContentAssistProcessor {

	private static final ICompletionProposal[] NO_COMPLETION_PROPOSALS = new ICompletionProposal[0];
	private static final long TRIGGERS_TIMEOUT = 50;
	private static final long CONTEXT_INFORMATION_TIMEOUT = 1000;

	private @Nullable IDocument currentDocument;
	private @Nullable String errorMessage;
	private final boolean errorAsCompletionItem;
	private volatile char[] completionTriggerChars = NO_CHARS;
	private @Nullable CompletableFuture<List<@Nullable Void>> completionTriggerCharsFuture;
	private @Nullable CompletableFuture<List<@Nullable Void>> contextInformationTriggerCharsFuture;
	private @Nullable CompletableFuture<List<@Nullable Void>> contextInformationLanguageServersFuture;
	private volatile char[] contextTriggerChars = NO_CHARS;
	private final boolean incompleteAsCompletionItem;

	private static final int CONTEXT_PREFIX_LENGTH = 64;

	/**
	 * The last incomplete completion list of a content assist session.
	 *
	 * @param document       the document of the list, weak so that a closed editor
	 *                       is not kept in memory
	 * @param offset         the cursor offset of the list
	 * @param documentLength the length of the document at that offset
	 * @param prefixStart    the start offset of {@code prefix}
	 * @param prefix         up to {@link #CONTEXT_PREFIX_LENGTH} characters of the
	 *                       document immediately before {@code offset}
	 */
	private record IncompleteList(WeakReference<IDocument> document, int offset, int documentLength, int prefixStart,
			String prefix) {

		static @Nullable IncompleteList capture(IDocument document, int offset, int documentLength) {
			int prefixStart = Math.max(0, offset - CONTEXT_PREFIX_LENGTH);
			try {
				String prefix = document.get(prefixStart, offset - prefixStart);
				return new IncompleteList(new WeakReference<>(document), offset, documentLength, prefixStart, prefix);
			} catch (BadLocationException e) {
				return null;
			}
		}

		boolean continuesAt(IDocument currentDocument, int currentOffset, int currentDocumentLength) {
			if (document.get() != currentDocument) {
				return false;
			}
			if (currentDocumentLength - documentLength != currentOffset - offset) {
				return false;
			}
			int sharedEnd = Math.min(offset, currentOffset);
			if (sharedEnd < prefixStart) {
				return false;
			}
			try {
				String currentPrefix = currentDocument.get(prefixStart, sharedEnd - prefixStart);
				return prefix.regionMatches(0, currentPrefix, 0, sharedEnd - prefixStart);
			} catch (BadLocationException e) {
				return false;
			}
		}
	}

	/**
	 * Content assist computes the proposals again for each typed character while
	 * the list is incomplete. This is a restart of the session, not a new session,
	 * so the list stays until a session starts or ends. The proposals are computed
	 * in a background thread and the session events come in the UI thread, so
	 * {@link #incompleteList} and {@link #session} change only together, with this
	 * lock.
	 */
	private final Object sessionLock = new Object();
	private @Nullable IncompleteList incompleteList;
	/**
	 * Changes when a session starts or ends, in the UI thread, also while a
	 * computation runs
	 */
	private int session;
	/**
	 * The content assistants with the {@link #sessionListener}. A processor can be
	 * used in more than one viewer. Weak references, so that a closed editor is not
	 * kept in memory.
	 */
	private final Set<ContentAssistantFacade> listenedContentAssistants = Collections
			.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
	private final ICompletionListener sessionListener = new ICompletionListener() {
		@Override
		public void assistSessionStarted(ContentAssistEvent event) {
			newSession();
		}

		@Override
		public void assistSessionEnded(ContentAssistEvent event) {
			newSession();
		}

		@Override
		public void selectionChanged(@Nullable ICompletionProposal proposal, boolean smartToggle) {
		}
	};

	/**
	 * The cancellation support used to cancel previous LSP requests
	 * 'textDocument/completion' when completion is retriggered
	 */
	private volatile CancellationSupport completionCancellationSupport;
	/**
	 * The cancellation support used to cancel previous LSP requests
	 * for fetching the trigger characters
	 */
	private CancellationSupport triggerCharsCancellationSupport;

	public LSContentAssistProcessor() {
		this(true);
	}

	public LSContentAssistProcessor(boolean errorAsCompletionItem) {
		this(errorAsCompletionItem, true);
	}

	public LSContentAssistProcessor(boolean errorAsCompletionItem, boolean incompleteAsCompletionItem) {
		this.errorAsCompletionItem = errorAsCompletionItem;
		this.completionCancellationSupport = new CancellationSupport();
		this.triggerCharsCancellationSupport = new CancellationSupport();
		this.incompleteAsCompletionItem = incompleteAsCompletionItem;
	}

	private final Comparator<LSCompletionProposal> proposalComparator = new LSCompletionProposalComparator();

	@Override
	public ICompletionProposal[] computeCompletionProposals(ITextViewer viewer, int offset) {
		IDocument document = viewer.getDocument();
		if (document == null) {
			return NO_COMPLETION_PROPOSALS;
		}

		final @Nullable Character triggerChar;
		final Position completionPosition;
		try {
			// Eagerly to try to access the position, so we can fail fast.
			triggerChar = LSPEclipseUtils.getCharacterAtPosition(document, offset);
			completionPosition = LSPEclipseUtils.toPosition(offset, document);
		} catch (BadLocationException e) {
			// Document was changed while we computed completion proposals, which made the
			// offset invalid. We can stop any further computation as the result will be
			// discarded anyway.
			return NO_COMPLETION_PROPOSALS;
		}

		URI uri = LSPEclipseUtils.toUri(document);
		if (uri == null) {
			return NO_COMPLETION_PROPOSALS;
		}

		final boolean sessionsTracked = listenToContentAssistSessions(viewer);
		// Before the request: the user can type more while the server computes
		final int documentLength = document.getLength();
		final @Nullable IncompleteList currentList = sessionsTracked
				? IncompleteList.capture(document, offset, documentLength)
				: null;
		final IncompleteList previousList;
		final int sessionAtStart;
		synchronized (sessionLock) {
			previousList = incompleteList;
			sessionAtStart = session;
		}
		// The previous list is for the same word only if the document changed at the
		// cursor and nowhere else. A replaced selection or an edit before the cursor
		// makes a new completion context.
		final int previousIncompleteListOffset = previousList != null
				&& previousList.continuesAt(document, offset, documentLength)
						? previousList.offset()
						: -1;

		initiateLanguageServers(document);

		final CompletionContext context = LSPEclipseUtils.toCompletionContext(triggerChar, completionTriggerChars);
		final CompletionParams param = LSPEclipseUtils.toCompletionParams(uri, completionPosition, context);

		final var proposals = Collections.synchronizedList(new ArrayList<ICompletionProposal>());
		final var anyIncomplete = new AtomicBoolean(false);
		// Cancel the previous LSP requests 'textDocument/completions' and
		// completionLanguageServersFuture
		this.completionCancellationSupport.cancel();

		// Initialize a new cancel support to register:
		// - LSP requests 'textDocument/completions'
		// - completionLanguageServersFuture
		final var cancellationSupport = new CancellationSupport();
		this.completionCancellationSupport = cancellationSupport;

		try {
			final var completionLanguageServersFuture = cancellationSupport.execute(
					LanguageServers.forDocument(document).withFilter(capabilities -> capabilities.getCompletionProvider() != null) //
					.collectAll((w, ls) -> cancellationSupport.execute(ls.getTextDocumentService().completion(param)) //
							.thenAccept(completion -> {
								boolean isIncomplete = completion != null && completion.isRight()
										&& completion.getRight().isIncomplete();
								proposals.addAll(toProposals(document, offset, completion, w, cancellationSupport,
										isIncomplete));
								if (isIncomplete) {
									anyIncomplete.set(true);
								}
							}).exceptionally(t -> {
								if (!CancellationUtil.isRequestCancelledException(t)) {
									LanguageServerPlugin.logError("'%s' LS failed to compute completion items." //$NON-NLS-1$
											.formatted(w.serverDefinition.label), t);
								}
								return null;
							})));

			// Wait for the result of all LSP requests 'textDocument/completions', this
			// future will be canceled with the next completion
			completionLanguageServersFuture.get();
		} catch (ExecutionException e) {
			// Ideally exceptions from each LS are handled above and we shouldn't be getting
			// into this block
			this.errorMessage = createErrorMessage(offset, e);
			return createErrorProposal(offset, e);
		} catch (InterruptedException e) {
			// The current thread has been interrupted by the AsyncCompletionProposalPopup#cancelFutures to
			// indicate that we can stop computing results, because they won't be used anymore.
			// Forward cancellation to LS and return dummy result
			cancellationSupport.cancel();
			return NO_COMPLETION_PROPOSALS;
		} catch (CancellationException e) {
			// return the elements already collected, if any
		}

		final var completeProposals = new ArrayList<LSCompletionProposal>();
		for (final ICompletionProposal proposal : proposals) {
			if (!(proposal instanceof final LSCompletionProposal completeProposal)) {
				return proposals.toArray(ICompletionProposal[]::new);
			}
			completeProposals.add(completeProposal);
		}
		if (previousIncompleteListOffset >= 0
				&& !containsTriggerCharacter(document, previousIncompleteListOffset, offset)) {
			// The session continues an incomplete list: keep only the proposals for the
			// same word. A proposal whose text edit starts after the cursor offset of the
			// previous list is for a new word, for example after a typed "," or " ".
			// Without this, after "name: String," the popup stays open with the items
			// for the next field, and Enter inserts "pub(crate)". Without a text edit,
			// the start of the word is only a guess from the insert text, and a fuzzy
			// match looks like a new word, so such proposals stay.
			completeProposals.removeIf(proposal -> proposal.getItem().getTextEdit() != null
					&& proposal.getBestOffset() > previousIncompleteListOffset);
		}
		if (currentList != null && anyIncomplete.get() && !completeProposals.isEmpty()) {
			setIncompleteListIfSameSession(sessionAtStart, currentList);
		}
		completeProposals.sort(proposalComparator);
		final ICompletionProposal incompleteProposal = createIncompleteProposal(offset, anyIncomplete.get());
		if (incompleteProposal != null && !completeProposals.isEmpty()) {
			// Only add the incompleteProposal if the list is not empty.
			// Otherwise we might get a completion popup which contains only the incompleteProposal.

			@SuppressWarnings("unchecked")
			final var incompleteProposals = (List<ICompletionProposal>) (List<?>) completeProposals;
			incompleteProposals.add(incompleteProposal);
			return incompleteProposals.toArray(ICompletionProposal[]::new);
		}
		return completeProposals.toArray(ICompletionProposal[]::new);
	}

	/**
	 * Listens to the content assist sessions of the viewer, so that a restart of a
	 * session for an incomplete list can be told from a new session.
	 *
	 * @return {@code true} if the sessions of the viewer are tracked
	 */
	private boolean listenToContentAssistSessions(ITextViewer viewer) {
		if (!(viewer instanceof ISourceViewerExtension4 sourceViewer)) {
			return false;
		}
		ContentAssistantFacade contentAssistant = sourceViewer.getContentAssistantFacade();
		if (contentAssistant == null) {
			return false;
		}
		if (listenedContentAssistants.add(contentAssistant)) {
			contentAssistant.addCompletionListener(sessionListener);
		}
		return true;
	}

	private void setIncompleteListIfSameSession(int sessionAtStart, IncompleteList list) {
		synchronized (sessionLock) {
			// After the end of the session, the list belongs to no session
			if (session == sessionAtStart) {
				incompleteList = list;
			}
		}
	}

	private void newSession() {
		synchronized (sessionLock) {
			session++;
			incompleteList = null;
		}
	}

	private boolean containsTriggerCharacter(IDocument document, int start, int end) {
		// The field, and not getCompletionProposalAutoActivationCharacters(), which can
		// switch to the document of the active editor
		getFuture(completionTriggerCharsFuture);
		final char[] triggers = completionTriggerChars;
		try {
			for (int i = start; i < end; i++) {
				char c = document.getChar(i);
				for (char trigger : triggers) {
					if (c == trigger) {
						return true;
					}
				}
			}
		} catch (BadLocationException e) {
			// The document changed: treat it as a new completion context
			return true;
		}
		return false;
	}

	private ICompletionProposal[] createErrorProposal(int offset, Exception ex) {
		if (errorAsCompletionItem) {
			return new ICompletionProposal[] {
					new CompletionProposal("", offset, 0, 0, null, Messages.completionError, null, ex.getMessage()) }; //$NON-NLS-1$
		} else {
			return NO_COMPLETION_PROPOSALS;
		}
	}

	private String createErrorMessage(int offset, Exception ex) {
		return Messages.completionError + " : " + ex.getMessage(); //$NON-NLS-1$
	}

	private @Nullable ICompletionProposal createIncompleteProposal(int offset, boolean incomplete) {
		if (incompleteAsCompletionItem && incomplete) {
			return new CompletionProposal("", offset, 0, 0, null, Messages.completionIncomplete, null, //$NON-NLS-1$
					Messages.continueIncomplete);
		}
		return null;
	}

	private void initiateLanguageServers(IDocument document) {
		if (currentDocument != document) {
			currentDocument = document;
			triggerCharsCancellationSupport.cancel();
			triggerCharsCancellationSupport = new CancellationSupport();

			completionTriggerChars = NO_CHARS;
			contextTriggerChars = NO_CHARS;

			final URI uri = LSPEclipseUtils.toUri(document);
			completionTriggerCharsFuture = LanguageServers.forDocument(document)
				.withFilter(capabilities -> capabilities.getCompletionProvider() != null) //
				.collectAll((w, ls) -> {
					List<String> triggerChars = castNonNull(w.getServerCapabilities(uri)).getCompletionProvider().getTriggerCharacters();
					completionTriggerChars = mergeTriggers(completionTriggerChars,triggerChars);
					return CompletableFuture.completedFuture(null);
			});
			triggerCharsCancellationSupport.execute(completionTriggerCharsFuture);

			contextInformationTriggerCharsFuture = LanguageServers.forDocument(document)
				.withFilter(capabilities -> capabilities.getSignatureHelpProvider() != null) //
				.collectAll((w, ls) -> {
					List<String> triggerChars = castNonNull(w.getServerCapabilities(uri)).getSignatureHelpProvider().getTriggerCharacters();
					contextTriggerChars = mergeTriggers(contextTriggerChars, triggerChars);
					return CompletableFuture.completedFuture(null);
			});
			contextInformationLanguageServersFuture = triggerCharsCancellationSupport.execute(contextInformationTriggerCharsFuture);
		}

	}

	private void initiateLanguageServers() {
		ITextEditor textEditor = UI.getActiveTextEditor();
		if (textEditor != null) {
			IDocument document = LSPEclipseUtils.getDocument(textEditor);
			if (document != null) {
				initiateLanguageServers(document);
			}
		}
	}

	private static List<ICompletionProposal> toProposals(IDocument document, int offset,
			@Nullable Either<List<CompletionItem>, CompletionList> completionList,
			LanguageServerWrapper languageServerWrapper, CancelChecker cancelChecker, boolean isIncomplete) {
		if (completionList == null) {
			return Collections.emptyList();
		}
		// Stop the compute of ICompletionProposal if the completion has been cancelled
		cancelChecker.checkCanceled();
		CompletionItemDefaults defaults = completionList.map(o -> null, CompletionList::getItemDefaults);
		return completionList.map( Functions.identity(), CompletionList::getItems).stream() //
				.filter(Objects::nonNull) //
				.map(item -> new LSCompletionProposal(document, offset, item, defaults, languageServerWrapper, isIncomplete))
				.filter(proposal -> {
					// Stop the compute of ICompletionProposal if the completion has been cancelled
					cancelChecker.checkCanceled();
					return proposal.validate(document, offset, null);
				}).map(ICompletionProposal.class::cast)
				.toList();
	}

	@Override
	public IContextInformation @Nullable [] computeContextInformation(ITextViewer viewer, int offset) {
		IDocument document = viewer.getDocument();
		if (document == null) {
			return new IContextInformation[] { /* TODO? show error in context information */ };
		}
		initiateLanguageServers(document);
		SignatureHelpParams param;
		try {
			param = LSPEclipseUtils.toSignatureHelpParams(offset, document);
		} catch (BadLocationException e) {
			LanguageServerPlugin.logError(e);
			return new IContextInformation[] { /* TODO? show error in context information */ };
		}
		List<IContextInformation> contextInformations = Collections.synchronizedList(new ArrayList<>());
		try {
			this.contextInformationLanguageServersFuture = LanguageServers.forDocument(document)
					.withFilter(capabilities -> capabilities.getSignatureHelpProvider() != null)
					.collectAll(ls -> ls.getTextDocumentService().signatureHelp(param).thenAccept(signatureHelp -> {
						if (signatureHelp != null) {
							signatureHelp.getSignatures().stream().map(LSContentAssistProcessor::toContextInformation)
									.forEach(contextInformations::add);
						}
					}));
			this.contextInformationLanguageServersFuture.get(CONTEXT_INFORMATION_TIMEOUT, TimeUnit.MILLISECONDS);
		} catch (ResponseErrorException | ExecutionException e) {
			if (!CancellationUtil.isRequestCancelledException(e)) { // do not report error if the server has cancelled
																	// the request
				LanguageServerPlugin.logError(e);
			}
			return new IContextInformation[] { /* TODO? show error in context information */ };
		} catch (InterruptedException e) {
			LanguageServerPlugin.logError(e);
			Thread.currentThread().interrupt();
			return new IContextInformation[] { /* TODO? show error in context information */ };
		} catch (TimeoutException e) {
			LanguageServerPlugin.logWarning("Could not compute  context information due to timeout after " //$NON-NLS-1$
					+ CONTEXT_INFORMATION_TIMEOUT + " milliseconds"); //$NON-NLS-1$
			return new IContextInformation[] { /* TODO? show error in context information */ };
		}
		return contextInformations.toArray(IContextInformation[]::new);
	}

	private static IContextInformation toContextInformation(SignatureInformation information) {
		final var signature = new StringBuilder(information.getLabel());
		String docString = LSPEclipseUtils.getDocString(information.getDocumentation());
		if (docString != null && !docString.isEmpty()) {
			signature.append('\n').append(docString);
		}

		LocationInString activeParameter = CompletionProposalTools.extractActiveParameter(information);
		return new LSContextInformation(information.getLabel(), signature.toString(), activeParameter);
	}

	private void getFuture(@Nullable CompletableFuture<?> future) {
		if (future == null) {
			return;
		}

		try {
			future.get(TRIGGERS_TIMEOUT, TimeUnit.MILLISECONDS);
		} catch (InterruptedException e) {
			LanguageServerPlugin.logError(e);
			Thread.currentThread().interrupt();
		} catch (TimeoutException e) {
			LanguageServerPlugin.logWarning(
					"Could not get trigger characters due to timeout after " + TRIGGERS_TIMEOUT + " milliseconds"); //$NON-NLS-1$//$NON-NLS-2$
		} catch (OperationCanceledException | ResponseErrorException | ExecutionException | CancellationException e) {
			if (!CancellationUtil.isRequestCancelledException(e)) { // do not report error if the server has cancelled
																	// the request
				LanguageServerPlugin.logError(e);
			}
		}
	}

	private static char[] mergeTriggers(char @Nullable [] initialArray,
			@Nullable Collection<String> additionalTriggers) {
		if (initialArray == null) {
			initialArray = NO_CHARS;
		}
		if (additionalTriggers == null) {
			additionalTriggers = Collections.emptySet();
		}
		final var triggers = new HashSet<Character>(initialArray.length);
		for (char c : initialArray) {
			triggers.add(c);
		}
		additionalTriggers.stream().filter(s -> !Strings.isNullOrEmpty(s)).map(triggerChar -> triggerChar.charAt(0))
				.forEach(triggers::add);
		final var res = new char[triggers.size()];
		int i = 0;
		for (Character c : triggers) {
			res[i] = c;
			i++;
		}
		return res;
	}

	@Override
	public char @Nullable [] getCompletionProposalAutoActivationCharacters() {
		initiateLanguageServers();
		getFuture(completionTriggerCharsFuture);
		return completionTriggerChars;
	}

	@Override
	public char @Nullable [] getContextInformationAutoActivationCharacters() {
		initiateLanguageServers();
		getFuture(contextInformationTriggerCharsFuture);
		return contextTriggerChars;
	}

	@Override
	public @Nullable String getErrorMessage() {
		return this.errorMessage;
	}

	@Override
	public @Nullable IContextInformationValidator getContextInformationValidator() {
		return new LSContextInformationValidator(this);
	}
}
