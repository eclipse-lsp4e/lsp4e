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

import java.util.List;
import java.util.stream.Collectors;

import org.eclipse.jdt.annotation.Nullable;
import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.lsp4e.LanguageServerState;
import org.eclipse.lsp4e.LanguageServerStateListener;
import org.eclipse.lsp4e.LanguageServerWrapper;
import org.eclipse.lsp4e.ui.LSPImages;
import org.eclipse.lsp4e.ui.Messages;
import org.eclipse.lsp4e.ui.explorer.ServerTreeComposite;
import org.eclipse.lsp4j.ServerInfo;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CLabel;
import org.eclipse.swt.dnd.Clipboard;
import org.eclipse.swt.dnd.TextTransfer;
import org.eclipse.swt.dnd.Transfer;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;
import org.eclipse.swt.widgets.Text;
import org.eclipse.ui.ISharedImages;

/**
 * "Overview" tab: static and runtime information about <b>one language server instance</b>
 * (status, startup time, process id, start command, server info returned by {@code initialize}).
 * Fields that are not available (or stale because the server is not running) are shown
 * greyed-out.
 * <p>
 * Not an {@link IDetailTab}: it has no find/fold/clear/scroll behavior, so the explorer's toolbar
 * actions are simply disabled while it is active (see {@code ServerDetailComposite#addTab}).
 * </p>
 */
public class ServerOverviewComposite extends Composite {

	private final LanguageServerWrapper wrapper;
	/** Cached at construction time, since {@link #getDisplay()} throws once this composite is disposed. */
	private final Display display;
	private final CLabel statusValue;
	private final Label startupTimeValue;
	private final Label pidValue;
	private final Text commandField;
	private final Label serverInfoValue;

	private final LanguageServerStateListener stateListener;

	public ServerOverviewComposite(Composite parent, LanguageServerWrapper wrapper) {
		super(parent, SWT.NONE);
		this.display = parent.getDisplay();
		this.wrapper = wrapper;
		this.stateListener = (changed, oldState, newState) -> {
			if (changed.equals(wrapper)) {
				refreshAsync();
			}
		};
		GridLayoutFactory.swtDefaults().numColumns(2).applyTo(this);

		addRow(Messages.explorer_info_definition,
				wrapper.serverDefinition.label + " (" + wrapper.serverDefinition.id + ")"); //$NON-NLS-1$ //$NON-NLS-2$
		addRow(Messages.explorer_info_instance, ServerTreeComposite.instanceLabel(wrapper));

		statusValue = addStatusRow();
		startupTimeValue = addRow(Messages.explorer_info_startupTime, startupTimeText());
		pidValue = addRow(Messages.explorer_info_pid, pidText());
		commandField = addCommandRow();
		serverInfoValue = addRow(Messages.explorer_info_serverInfo, Messages.explorer_info_loading);

		updateStatus();
		loadServerInfo();

		LanguageServerWrapper.addStateListener(stateListener);
		addDisposeListener(e -> LanguageServerWrapper.removeStateListener(stateListener));
	}

	/**
	 * Re-reads the process-dependent fields: called whenever this instance's status changes, e.g.
	 * after a restart gives it a new process.
	 */
	private void refreshAsync() {
		if (display.isDisposed()) {
			return;
		}
		display.asyncExec(() -> {
			if (isDisposed()) {
				return;
			}
			updateStatus();
			setValue(startupTimeValue, startupTimeText());
			setValue(pidValue, pidText());
			setValue(commandField, commandText());
			loadServerInfo();
			layout();
		});
	}

	/**
	 * Fetches the {@code initialize} server info <b>only if the server is already started</b>:
	 * {@link LanguageServerWrapper#getServerInfoAsync()} would otherwise start it just because the
	 * Overview tab is being looked at. Shown as "N/A" both while not running and when the server
	 * does not report it (optional per the LSP spec).
	 */
	private void loadServerInfo() {
		if (wrapper.getState() == LanguageServerState.RUNNING) {
			setValue(serverInfoValue, Messages.explorer_info_loading);
			wrapper.getServerInfoAsync().thenAccept(this::showServerInfo);
		} else {
			setValue(serverInfoValue, Messages.explorer_info_notAvailable);
		}
	}

	private void showServerInfo(@Nullable ServerInfo info) {
		if (isDisposed() || display.isDisposed()) {
			return;
		}
		display.asyncExec(() -> {
			if (isDisposed()) {
				return;
			}
			String text = Messages.explorer_info_notAvailable;
			if (info != null) {
				text = info.getVersion() != null ? info.getName() + " " + info.getVersion() : info.getName(); //$NON-NLS-1$
			}
			setValue(serverInfoValue, text);
			layout();
		});
	}

	private void updateStatus() {
		LanguageServerState state = wrapper.getState();
		statusValue.setImage(statusIcon(state));
		statusValue.setText(ServerTreeComposite.stateLabel(state));
	}

	private static @Nullable Image statusIcon(LanguageServerState state) {
		return switch (state) {
		case STARTING -> LSPImages.getImage(LSPImages.IMG_SERVER_STARTING);
		case RUNNING -> LSPImages.getImage(LSPImages.IMG_SERVER_RUNNING);
		case STOPPING -> LSPImages.getImage(LSPImages.IMG_SERVER_STOPPING);
		case FAILED -> LSPImages.getSharedImage(ISharedImages.IMG_OBJS_ERROR_TSK);
		case STOPPED -> LSPImages.getImage(LSPImages.IMG_SERVER_STOPPED);
		};
	}

	private String startupTimeText() {
		long durationMillis = wrapper.getStartupDurationMillis();
		return durationMillis >= 0 ? String.format("%.1f s", durationMillis / 1000.0) //$NON-NLS-1$
				: Messages.explorer_info_notAvailable;
	}

	private String pidText() {
		ProcessHandle processHandle = wrapper.getProcessHandle();
		return processHandle != null ? String.valueOf(processHandle.pid()) : Messages.explorer_info_notAvailable;
	}

	private String commandText() {
		List<String> command = wrapper.getCurrentProcessCommandLine();
		return command != null ? formatCommand(command) : Messages.explorer_info_notAvailable;
	}

	private Label addRow(String label, String value) {
		Label l = new Label(this, SWT.NONE);
		l.setText(label);
		GridDataFactory.swtDefaults().align(SWT.LEFT, SWT.TOP).applyTo(l);
		Label v = new Label(this, SWT.WRAP);
		GridDataFactory.fillDefaults().grab(true, false).applyTo(v);
		setValue(v, value);
		return v;
	}

	private CLabel addStatusRow() {
		Label l = new Label(this, SWT.NONE);
		l.setText(Messages.explorer_info_status);
		GridDataFactory.swtDefaults().align(SWT.LEFT, SWT.TOP).applyTo(l);
		CLabel v = new CLabel(this, SWT.NONE);
		GridDataFactory.fillDefaults().grab(true, false).applyTo(v);
		return v;
	}

	private Text addCommandRow() {
		Label label = new Label(this, SWT.NONE);
		label.setText(Messages.explorer_info_startCommand);
		GridDataFactory.swtDefaults().align(SWT.LEFT, SWT.TOP).applyTo(label);

		Text field = new Text(this, SWT.READ_ONLY | SWT.WRAP | SWT.MULTI);
		GridDataFactory.fillDefaults().grab(true, false).applyTo(field);
		setValue(field, commandText());

		Menu menu = new Menu(field);
		MenuItem copyItem = new MenuItem(menu, SWT.PUSH);
		copyItem.setText(Messages.explorer_info_copy);
		copyItem.addListener(SWT.Selection, e -> copyToClipboard(field.getText()));
		field.setMenu(menu);
		field.setToolTipText(Messages.explorer_info_copyTooltip);
		return field;
	}

	private static String formatCommand(List<String> command) {
		return command.stream().map(arg -> arg.indexOf(' ') != -1 ? '"' + arg + '"' : arg)
				.collect(Collectors.joining(" ")); //$NON-NLS-1$
	}

	/** Sets a value, greyed-out when it is {@link Messages#explorer_info_notAvailable}. */
	private void setValue(Label label, String value) {
		label.setText(value);
		applyAvailability(label, value);
	}

	/** Sets a value, greyed-out when it is {@link Messages#explorer_info_notAvailable}. */
	private void setValue(Text text, String value) {
		text.setText(value);
		applyAvailability(text, value);
	}

	private void applyAvailability(Control control, String value) {
		boolean available = !Messages.explorer_info_notAvailable.equals(value);
		control.setForeground(available ? null : greyColor());
	}

	private Color greyColor() {
		return display.getSystemColor(SWT.COLOR_GRAY);
	}

	private void copyToClipboard(String text) {
		Clipboard clipboard = new Clipboard(display);
		try {
			clipboard.setContents(new Object[] { text }, new Transfer[] { TextTransfer.getInstance() });
		} finally {
			clipboard.dispose();
		}
	}
}
