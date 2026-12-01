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
package org.eclipse.lsp4e.ui.explorer.traces;

import org.eclipse.jface.preference.JFacePreferences;
import org.eclipse.jface.resource.JFaceResources;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IRegion;
import org.eclipse.jface.text.TextAttribute;
import org.eclipse.jface.text.presentation.IPresentationReconciler;
import org.eclipse.jface.text.presentation.PresentationReconciler;
import org.eclipse.jface.text.rules.DefaultDamagerRepairer;
import org.eclipse.jface.text.rules.IToken;
import org.eclipse.jface.text.rules.ITokenScanner;
import org.eclipse.jface.text.rules.Token;
import org.eclipse.jface.text.source.ISourceViewer;
import org.eclipse.jface.text.source.SourceViewerConfiguration;
import org.eclipse.lsp4e.LanguageServerPlugin;

/**
 * Viewer configuration of the "Traces" tab: LSP trace messages that carry an error are shown in
 * the theme's error color (the whole message, header included, so that a collapsed message is
 * still recognizable).
 * <p>
 * A message is an <i>error</i> when its header starts with {@code [Error} or when one of its
 * lines starts with {@code Error:} (as in {@code Received response '...' in 3ms.} followed by
 * {@code Error: {...}}). The coloring goes through the standard presentation reconciler, so it
 * stays correct when messages are folded/unfolded, appended or trimmed.
 * </p>
 */
class TraceViewerConfiguration extends SourceViewerConfiguration {

	@Override
	public IPresentationReconciler getPresentationReconciler(ISourceViewer sourceViewer) {
		PresentationReconciler reconciler = new PresentationReconciler();
		DefaultDamagerRepairer damagerRepairer = new DefaultDamagerRepairer(new TraceErrorScanner());
		reconciler.setDamager(damagerRepairer, IDocument.DEFAULT_CONTENT_TYPE);
		reconciler.setRepairer(damagerRepairer, IDocument.DEFAULT_CONTENT_TYPE);
		return reconciler;
	}

	/**
	 * Splits the document into trace messages (a message starts at a header line and ends before
	 * the next header line) and returns one token per message: red for errors, default otherwise.
	 * <p>
	 * The range to scan may start in the middle of a message (e.g. after an unfold), so the scanner
	 * looks backwards for the header of the message containing the start of the range.
	 * </p>
	 */
	static final class TraceErrorScanner implements ITokenScanner {

		/** Prefixes of the first line of a trace message. */
		private static final String[] HEADER_PREFIXES = { "[Trace", "[Error", "[Info", "[Warn" }; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
		private static final String ERROR_HEADER_PREFIX = "[Error"; //$NON-NLS-1$
		private static final String ERROR_LINE_PREFIX = "Error:"; //$NON-NLS-1$

		private final IToken defaultToken = new Token(null);
		private IToken errorToken = new Token(null);

		private IDocument document;
		private int offset;
		private int rangeEnd;
		private int tokenOffset;
		private int tokenLength;

		/** End offset (exclusive) of the message containing {@link #offset}, -1 if not located yet. */
		private int messageEnd = -1;
		private boolean messageIsError;

		@Override
		public void setRange(IDocument document, int offset, int length) {
			this.document = document;
			this.offset = offset;
			this.rangeEnd = offset + length;
			this.tokenOffset = offset;
			this.tokenLength = 0;
			this.messageEnd = -1;
			this.messageIsError = false;
			// Looked up for each range, so the color follows the current theme
			this.errorToken = new Token(
					new TextAttribute(JFaceResources.getColorRegistry().get(JFacePreferences.ERROR_COLOR)));
		}

		@Override
		public IToken nextToken() {
			tokenOffset = offset;
			if (offset >= rangeEnd) {
				tokenLength = 0;
				return Token.EOF;
			}
			if (offset >= messageEnd) {
				locateMessage(offset);
			}
			int end = Math.min(messageEnd, rangeEnd);
			tokenLength = end - offset;
			offset = end;
			return messageIsError ? errorToken : defaultToken;
		}

		@Override
		public int getTokenOffset() {
			return tokenOffset;
		}

		@Override
		public int getTokenLength() {
			return tokenLength;
		}

		/** Computes the end and the kind of the message that contains {@code at}. */
		private void locateMessage(int at) {
			try {
				int startLine = document.getLineOfOffset(at);
				while (startLine > 0 && !isHeader(startLine)) {
					startLine--;
				}
				boolean error = startsWith(startLine, ERROR_HEADER_PREFIX);
				int lineCount = document.getNumberOfLines();
				int endLine = startLine + 1;
				while (endLine < lineCount && !isHeader(endLine)) {
					if (!error) {
						error = startsWith(endLine, ERROR_LINE_PREFIX);
					}
					endLine++;
				}
				messageEnd = endLine < lineCount ? document.getLineOffset(endLine) : document.getLength();
				messageIsError = error;
			} catch (BadLocationException e) {
				LanguageServerPlugin.logError(e);
				messageEnd = rangeEnd; // give up: the rest of the range is left uncolored
				messageIsError = false;
			}
		}

		private boolean isHeader(int line) throws BadLocationException {
			for (String prefix : HEADER_PREFIXES) {
				if (startsWith(line, prefix)) {
					return true;
				}
			}
			return false;
		}

		private boolean startsWith(int line, String prefix) throws BadLocationException {
			IRegion info = document.getLineInformation(line);
			return info.getLength() >= prefix.length() && document.get(info.getOffset(), prefix.length()).equals(prefix);
		}
	}
}
