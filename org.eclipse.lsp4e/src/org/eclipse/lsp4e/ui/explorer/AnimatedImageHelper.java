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
package org.eclipse.lsp4e.ui.explorer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Timer;
import java.util.TimerTask;

import org.eclipse.jface.viewers.TreeViewer;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.ImageGcDrawer;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Display;

/**
 * Helper class to manage animated icons for language server status.
 */
public class AnimatedImageHelper {

	private static final int ANIMATION_DELAY = 100; // milliseconds between frames
	
	private final TreeViewer viewer;
	private final Timer animationTimer;
	private volatile int currentFrame = 0;
	private final List<Object> animatedElements = new ArrayList<>();
	private final Map<Image, Image[]> animatedImageCache = new HashMap<>();
	private TimerTask animationTask;

	public AnimatedImageHelper(TreeViewer viewer) {
		this.viewer = viewer;
		this.animationTimer = new Timer("Language Server Animation", true); //$NON-NLS-1$
	}

	/**
	 * Registers an element for animation.
	 *
	 * @param element the element to animate
	 */
	public void addAnimatedElement(Object element) {
		synchronized (animatedElements) {
			if (!animatedElements.contains(element)) {
				animatedElements.add(element);
				if (animatedElements.size() == 1) {
					startAnimation();
				}
			}
		}
	}

	/**
	 * Unregisters an element from animation.
	 *
	 * @param element the element to stop animating
	 */
	public void removeAnimatedElement(Object element) {
		synchronized (animatedElements) {
			animatedElements.remove(element);
			if (animatedElements.isEmpty()) {
				stopAnimation();
			}
		}
	}
	
	/**
	 * Returns the current animation frame index.
	 * 
	 * @return the current frame (0-7)
	 */
	public int getCurrentFrame() {
		return currentFrame;
	}
	
	/**
	 * Starts the animation timer. Called while holding the {@link #animatedElements} lock, once the first
	 * element is registered, so the timer only runs while there is something to animate.
	 */
	private void startAnimation() {
		TimerTask task = new TimerTask() {
			@Override
			public void run() {
				currentFrame = (currentFrame + 1) % 8; // 8 frames for smooth rotation

				synchronized (animatedElements) {
					if (!animatedElements.isEmpty() && !viewer.getControl().isDisposed()) {
						// snapshot while holding the lock: the lambda runs later, on the UI thread,
						// after this synchronized block has already released it
						List<Object> elementsToUpdate = new ArrayList<>(animatedElements);
						Display.getDefault().asyncExec(() -> {
							if (!viewer.getControl().isDisposed()) {
								for (Object element : elementsToUpdate) {
									viewer.update(element, null);
								}
							}
						});
					}
				}
			}
		};
		animationTask = task;
		animationTimer.scheduleAtFixedRate(task, ANIMATION_DELAY, ANIMATION_DELAY);
	}

	/**
	 * Stops the animation timer. Called while holding the {@link #animatedElements} lock, once the last
	 * element is unregistered.
	 */
	private void stopAnimation() {
		if (animationTask != null) {
			animationTask.cancel();
			animationTask = null;
		}
	}

	/**
	 * Stops the animation and cleans up resources.
	 */
	public void dispose() {
		synchronized (animatedElements) {
			stopAnimation();
			animatedElements.clear();
		}
		animationTimer.cancel();
		// Dispose all cached animated images
		for (Image[] frames : animatedImageCache.values()) {
			for (Image frame : frames) {
				if (frame != null && !frame.isDisposed()) {
					frame.dispose();
				}
			}
		}
		animatedImageCache.clear();
	}
	
	/**
	 * Returns an animated version of the base image with a rotating overlay indicator.
	 * Uses a cache to avoid recreating frames on every call.
	 * 
	 * @param baseImage the base image to animate
	 * @return an image with an animated overlay
	 */
	public Image getAnimatedImage(Image baseImage) {
		if (baseImage == null) {
			return baseImage;
		}
		
		// Check if we have cached frames for this base image
		Image[] frames = animatedImageCache.get(baseImage);
		if (frames == null) {
			// Create all 8 frames and cache them
			frames = new Image[8];
			for (int frame = 0; frame < 8; frame++) {
				frames[frame] = createAnimatedFrame(baseImage, frame);
			}
			animatedImageCache.put(baseImage, frames);
		}
		
		// Return the current frame
		return frames[currentFrame];
	}
	
	/**
	 * Creates a single animated frame with a rotating indicator.
	 * 
	 * @param baseImage the base image
	 * @param frame the frame number (0-7)
	 * @return the animated frame
	 */
	private Image createAnimatedFrame(Image baseImage, int frame) {
		Rectangle bounds = baseImage.getBounds();
		ImageGcDrawer drawer = (gc, width, height) -> {
			// Draw the base image
			gc.drawImage(baseImage, 0, 0);

			// Draw a small rotating indicator (a dot that moves in a circle)
			int centerX = width / 2;
			int centerY = height / 2;
			int radius = width / 3;

			// Calculate position based on frame (8 frames = 360 degrees / 8 = 45 degrees per frame)
			double angle = (frame * Math.PI * 2) / 8.0;
			int x = centerX + (int) (Math.cos(angle) * radius);
			int y = centerY + (int) (Math.sin(angle) * radius);

			// Draw a small colored dot as indicator
			gc.setBackground(Display.getDefault().getSystemColor(SWT.COLOR_YELLOW));
			gc.fillOval(x - 2, y - 2, 4, 4);
		};
		return new Image(Display.getDefault(), drawer, bounds.width, bounds.height);
	}
}
