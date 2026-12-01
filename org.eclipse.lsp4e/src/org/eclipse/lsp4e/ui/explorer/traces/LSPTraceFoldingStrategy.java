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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.Position;
import org.eclipse.jface.text.source.Annotation;
import org.eclipse.jface.text.source.projection.ProjectionAnnotation;
import org.eclipse.jface.text.source.projection.ProjectionAnnotationModel;

/**
 * Folding of LSP trace messages: one foldable region per multi-line message, covering the
 * whole message (header excluded from the hidden part, closing "}" and trailing blank lines
 * included), so that a collapsed message shows only its "[Trace ..." header line.
 * <p>
 * Regions are added <b>incrementally</b> when a message is appended; existing regions (and the
 * collapsed/expanded state chosen by the user) are never recomputed. Because the projection
 * viewer may expand regions when the master document changes around them, the owner snapshots
 * the collapsed folds before changing the document ({@link #collapsedFolds()}) and gives them
 * back afterwards ({@link #reassertCollapsed(Set)}).
 * </p>
 * <p>
 * Appending text exactly at the end of the document makes the document position updater
 * <b>extend</b> the last region over the new text. {@link #restoreLastRegion()} must be called
 * right after each append to give the last region back its length.
 * </p>
 */
public class LSPTraceFoldingStrategy {

	private final ProjectionAnnotationModel annotationModel;
	private final IDocument document;

	private Annotation lastAnnotation;
	private Position lastPosition;
	private int lastLength;

	/**
	 * Set by {@link #collapseAll()} and cleared by {@link #expandAll()}: while on, regions of
	 * messages arriving later are created already collapsed.
	 */
	private boolean collapseNewRegions;

	public LSPTraceFoldingStrategy(ProjectionAnnotationModel annotationModel, IDocument document) {
		this.annotationModel = annotationModel;
		this.document = document;
	}

	/**
	 * Adds one fold per region, in a single model update. The folds are created collapsed when
	 * the user last chose "Collapse All" (see {@link #collapseAll()}), expanded otherwise.
	 */
	public void addRegions(List<Position> regions) {
		if (regions.isEmpty()) {
			return;
		}
		Map<Annotation, Position> additions = new HashMap<>();
		for (Position region : regions) {
			ProjectionAnnotation annotation = new ProjectionAnnotation(collapseNewRegions);
			additions.put(annotation, region);
			lastAnnotation = annotation;
			lastPosition = region;
			lastLength = region.getLength();
		}
		annotationModel.modifyAnnotations(null, additions, null);
	}

	/**
	 * Gives the most recently added region its original length back, if appending text at the
	 * end of the document extended it. Call right after each append, before adding new regions.
	 */
	public void restoreLastRegion() {
		if (lastAnnotation == null || annotationModel.getPosition(lastAnnotation) == null
				|| lastPosition.isDeleted() || lastPosition.getLength() == lastLength) {
			return;
		}
		lastPosition.setLength(lastLength);
		annotationModel.modifyAnnotations(null, null, new Annotation[] { lastAnnotation });
	}

	/**
	 * @return the folds currently collapsed; take it <b>before</b> changing the document
	 */
	public Set<ProjectionAnnotation> collapsedFolds() {
		Set<ProjectionAnnotation> collapsed = new HashSet<>();
		var iterator = annotationModel.getAnnotationIterator();
		while (iterator.hasNext()) {
			Object next = iterator.next();
			if (next instanceof ProjectionAnnotation annotation && annotation.isCollapsed()) {
				collapsed.add(annotation);
			}
		}
		return collapsed;
	}

	/**
	 * Collapses again the folds of {@code collapsed} that are still in the model but were
	 * expanded by the document change.
	 */
	public void reassertCollapsed(Set<ProjectionAnnotation> collapsed) {
		List<Annotation> toCollapse = new ArrayList<>();
		for (ProjectionAnnotation annotation : collapsed) {
			if (!annotation.isCollapsed() && annotationModel.getPosition(annotation) != null) {
				annotation.markCollapsed();
				toCollapse.add(annotation);
			}
		}
		if (!toCollapse.isEmpty()) {
			annotationModel.modifyAnnotations(null, null, toCollapse.toArray(Annotation[]::new));
		}
	}

	/**
	 * Removes the folds starting before {@code offset}. Call it <b>before</b> deleting that part of
	 * the document, so that the viewer never sees folds whose text vanished under them.
	 */
	public void removeRegionsBefore(int offset) {
		List<Annotation> toRemove = new ArrayList<>();
		var iterator = annotationModel.getAnnotationIterator();
		while (iterator.hasNext()) {
			Object next = iterator.next();
			if (next instanceof ProjectionAnnotation annotation) {
				Position position = annotationModel.getPosition(annotation);
				if (position != null && position.getOffset() < offset) {
					toRemove.add(annotation);
				}
			}
		}
		if (toRemove.isEmpty()) {
			return;
		}
		if (toRemove.contains(lastAnnotation)) {
			lastAnnotation = null;
			lastPosition = null;
		}
		annotationModel.modifyAnnotations(toRemove.toArray(Annotation[]::new), null, null);
	}

	/**
	 * Collapses all folds <b>and</b> collapses the folds of the messages that arrive afterwards,
	 * until {@link #expandAll()} is called.
	 */
	public void collapseAll() {
		collapseNewRegions = true;
		annotationModel.collapseAll(0, document.getLength());
	}

	/**
	 * Expands all folds and stops collapsing the messages that arrive afterwards.
	 */
	public void expandAll() {
		collapseNewRegions = false;
		annotationModel.expandAll(0, document.getLength());
	}

	/**
	 * @return whether the user's last choice was {@link #collapseAll()} rather than
	 *         {@link #expandAll()}; unlike {@link #collapsedFolds()}, this reflects the chosen mode
	 *         even when no fold is currently collapsed (e.g. no message has arrived yet).
	 */
	public boolean isCollapseNewRegions() {
		return collapseNewRegions;
	}

	public void clear() {
		annotationModel.removeAllAnnotations();
		lastAnnotation = null;
		lastPosition = null;
	}
}