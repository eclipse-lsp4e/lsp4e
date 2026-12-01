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

import java.io.IOException;
import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import org.eclipse.jface.preference.IPersistentPreferenceStore;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.lsp4e.LanguageServerPlugin;
import org.eclipse.lsp4e.LanguageServerWrapper;
import org.eclipse.lsp4e.ServerTrace;

/**
 * Centralized manager for LSP traces and process logs.
 * <p>
 * Traces, process logs and the {@link TracingMessageConsumer} (which pairs responses with
 * requests) are keyed by an <b>instance key</b> (one per {@link LanguageServerWrapper}), not by
 * server definition id: two instances of the same server (e.g. two projects) must not share
 * them. Callers must obtain the key with {@link #instanceKey(LanguageServerWrapper)}.
 * </p>
 * <p>
 * The trace <b>level</b>, however, is a server-definition-wide setting (see the "Server" detail
 * panel): callers key it by {@code LanguageServerDefinition#id}, shared by every instance of that
 * definition.
 * </p>
 */
public class TraceManager {

	/** Max number of entries kept per instance and per stream. */
	public static final int MAX_ENTRIES = 2000;
	/** Max total number of characters kept per instance and per stream. */
	public static final long MAX_CHARS = 4_000_000;

	/** Preference key prefix a server definition id's trace level is persisted under. */
	private static final String TRACE_LEVEL_PREF_PREFIX = "traceLevel."; //$NON-NLS-1$

	private static final TraceManager INSTANCE = new TraceManager();

	private static final Map<LanguageServerWrapper, String> KEYS = Collections.synchronizedMap(new WeakHashMap<>());
	private static final AtomicLong KEY_COUNTER = new AtomicLong();

	/**
	 * Enqueued with the matching {@link InstanceKeyRef} once a {@link LanguageServerWrapper} becomes
	 * weakly reachable, so that {@link #reapStaleInstances()} can forget its traces/process
	 * logs/errors/consumer below: those are keyed by the synthetic instance key (a {@code String}),
	 * not by the wrapper itself, so they are not reclaimed by {@link #KEYS} being a weak map.
	 */
	private static final ReferenceQueue<LanguageServerWrapper> STALE_INSTANCES = new ReferenceQueue<>();
	/** Keeps the {@link InstanceKeyRef}s themselves reachable, or they would never be enqueued. */
	private static final Set<InstanceKeyRef> TRACKED_REFS = ConcurrentHashMap.newKeySet();

	private static final class InstanceKeyRef extends WeakReference<LanguageServerWrapper> {
		final String instanceKey;

		InstanceKeyRef(LanguageServerWrapper wrapper, String instanceKey) {
			super(wrapper, STALE_INSTANCES);
			this.instanceKey = instanceKey;
		}
	}

	private final Map<String, TraceBuffer> traces = new ConcurrentHashMap<>();
	private final Map<String, TraceBuffer> processLogs = new ConcurrentHashMap<>();
	private final Map<String, TraceBuffer> errors = new ConcurrentHashMap<>();
	private final Map<String, ServerTrace> traceLevels = new ConcurrentHashMap<>();
	private final Map<String, Boolean> foldByDefault = new ConcurrentHashMap<>();
	private final Map<String, TracingMessageConsumer> traceConsumers = new ConcurrentHashMap<>();
	private final List<ITraceListener> listeners = new CopyOnWriteArrayList<>();

	private TraceManager() {
	}

	public static TraceManager getInstance() {
		return INSTANCE;
	}

	/**
	 * Returns the stable, unique key of a language server instance.
	 */
	public static String instanceKey(LanguageServerWrapper wrapper) {
		reapStaleInstances();
		return KEYS.computeIfAbsent(wrapper, w -> {
			String instanceKey = w.serverDefinition.id + '#' + KEY_COUNTER.incrementAndGet();
			TRACKED_REFS.add(new InstanceKeyRef(w, instanceKey));
			return instanceKey;
		});
	}

	/** Forgets the traces/process logs/errors/consumer of every instance whose wrapper was garbage-collected. */
	private static void reapStaleInstances() {
		Reference<? extends LanguageServerWrapper> ref;
		while ((ref = STALE_INSTANCES.poll()) != null) {
			TRACKED_REFS.remove(ref);
			INSTANCE.removeInstance(((InstanceKeyRef) ref).instanceKey);
		}
	}

	// ---- overloads taking the wrapper: producers should use these, so that the key used to
	// ---- store traces is by construction the one the explorer view looks up

	public void addTrace(LanguageServerWrapper wrapper, String traceString) {
		addTrace(instanceKey(wrapper), traceString);
	}

	public void addProcessLog(LanguageServerWrapper wrapper, LogLevel level, String logLine) {
		addProcessLog(instanceKey(wrapper), level, logLine);
	}

	public TracingMessageConsumer getTracingConsumer(LanguageServerWrapper wrapper) {
		return getTracingConsumer(instanceKey(wrapper));
	}

	public void resetTracingConsumer(LanguageServerWrapper wrapper) {
		resetTracingConsumer(instanceKey(wrapper));
	}

	/**
	 * Adds a formatted trace string for a language server instance. Also mirrored into the
	 * "Errors" stream (see {@link #getErrors(String)}) when it carries an LSP error.
	 *
	 * @param instanceKey the key returned by {@link #instanceKey(LanguageServerWrapper)}
	 * @param traceString the formatted trace string
	 */
	public void addTrace(String instanceKey, String traceString) {
		if (traceString == null || traceString.isEmpty()) {
			return;
		}
		buffer(traces, instanceKey).add(traceString, null, entry -> fire(l -> l.traceAdded(instanceKey, entry)));
		if (isErrorTrace(traceString)) {
			addError(instanceKey, traceString);
		}
	}

	/**
	 * Adds a process log line for a language server instance. Also mirrored into the "Errors"
	 * stream (see {@link #getErrors(String)}) when {@code level} is {@link LogLevel#ERROR}.
	 */
	public void addProcessLog(String instanceKey, LogLevel level, String logLine) {
		if (logLine == null) {
			return;
		}
		buffer(processLogs, instanceKey).add(logLine, level,
				entry -> fire(l -> l.processLogAdded(instanceKey, entry)));
		if (level == LogLevel.ERROR) {
			addError(instanceKey, logLine);
		}
	}

	private void addError(String instanceKey, String text) {
		buffer(errors, instanceKey).add(text, LogLevel.ERROR, entry -> fire(l -> l.errorAdded(instanceKey, entry)));
	}

	/** A trace message is an error when one of its lines starts with {@code Error:} (a failed response). */
	private static boolean isErrorTrace(String traceString) {
		for (String line : traceString.split("\n")) { //$NON-NLS-1$
			if (line.startsWith("Error:")) { //$NON-NLS-1$
				return true;
			}
		}
		return false;
	}

	/**
	 * Gets a snapshot of the traces of an instance.
	 */
	public List<TraceEntry> getTraces(String instanceKey) {
		TraceBuffer buffer = traces.get(instanceKey);
		return buffer == null ? List.of() : buffer.snapshot();
	}

	/**
	 * Gets a snapshot of the process logs of an instance.
	 */
	public List<TraceEntry> getProcessLogs(String instanceKey) {
		TraceBuffer buffer = processLogs.get(instanceKey);
		return buffer == null ? List.of() : buffer.snapshot();
	}

	/**
	 * Gets a snapshot of the errors of an instance: a merged, chronological view of the traces and
	 * process logs that carry an error, so that "is something wrong" does not require checking two
	 * tabs.
	 */
	public List<TraceEntry> getErrors(String instanceKey) {
		TraceBuffer buffer = errors.get(instanceKey);
		return buffer == null ? List.of() : buffer.snapshot();
	}

	public void clearTraces(String instanceKey) {
		TraceBuffer buffer = traces.get(instanceKey);
		if (buffer != null) {
			buffer.clear(() -> fire(l -> l.tracesCleared(instanceKey)));
		}
	}

	public void clearProcessLogs(String instanceKey) {
		TraceBuffer buffer = processLogs.get(instanceKey);
		if (buffer != null) {
			buffer.clear(() -> fire(l -> l.processLogsCleared(instanceKey)));
		}
	}

	public void clearErrors(String instanceKey) {
		TraceBuffer buffer = errors.get(instanceKey);
		if (buffer != null) {
			buffer.clear(() -> fire(l -> l.errorsCleared(instanceKey)));
		}
	}

	/**
	 * Gets or creates the {@link TracingMessageConsumer} of an instance. Call
	 * {@link #resetTracingConsumer(String)} when the instance (re)starts its
	 * connection, so that request/response pairing state is not carried over.
	 */
	public TracingMessageConsumer getTracingConsumer(String instanceKey) {
		return traceConsumers.computeIfAbsent(instanceKey, k -> new TracingMessageConsumer());
	}

	public void resetTracingConsumer(String instanceKey) {
		traceConsumers.remove(instanceKey);
	}

	/**
	 * Also derives and stores whether new traces should be folded by default (see
	 * {@link #isFoldByDefault(String)}): verbose traces are long JSON blobs worth folding,
	 * messages traces are short one-liners that are not. Persisted, so it survives a restart.
	 *
	 * @param key a server definition id (see the class javadoc)
	 */
	public void setTraceLevel(String key, ServerTrace traceLevel) {
		traceLevels.put(key, traceLevel);
		foldByDefault.put(key, traceLevel == ServerTrace.verbose);
		persistTraceLevel(key, traceLevel);
	}

	/**
	 * Gets the trace level of a server definition, {@link ServerTrace#off} by default: tracing is
	 * opt-in, turned on from the "Server" detail panel. Loaded from (persisted) preferences the
	 * first time a given key is looked up.
	 *
	 * @param key a server definition id (see the class javadoc)
	 */
	public ServerTrace getTraceLevel(String key) {
		return traceLevels.computeIfAbsent(key, this::loadTraceLevel);
	}

	/**
	 * Whether new trace entries should be folded by default, set alongside the trace level (see
	 * {@link #setTraceLevel(String, ServerTrace)}): {@code true} for {@link ServerTrace#verbose},
	 * {@code false} otherwise.
	 *
	 * @param key a server definition id (see the class javadoc)
	 */
	public boolean isFoldByDefault(String key) {
		getTraceLevel(key); // ensure foldByDefault has been loaded alongside the trace level
		return foldByDefault.getOrDefault(key, false);
	}

	private static String traceLevelPrefKey(String key) {
		return TRACE_LEVEL_PREF_PREFIX + key;
	}

	private void persistTraceLevel(String key, ServerTrace traceLevel) {
		IPreferenceStore store = LanguageServerPlugin.getDefault().getPreferenceStore();
		store.setValue(traceLevelPrefKey(key), traceLevel.name());
		if (store instanceof IPersistentPreferenceStore persistentStore) {
			try {
				persistentStore.save();
			} catch (IOException e) {
				LanguageServerPlugin.logError(e);
			}
		}
	}

	private ServerTrace loadTraceLevel(String key) {
		IPreferenceStore store = LanguageServerPlugin.getDefault().getPreferenceStore();
		String value = store.getString(traceLevelPrefKey(key));
		ServerTrace level = ServerTrace.off;
		if (!value.isEmpty()) {
			try {
				level = ServerTrace.valueOf(value);
			} catch (IllegalArgumentException e) {
				// stale/corrupt preference value: keep off
			}
		}
		foldByDefault.put(key, level == ServerTrace.verbose);
		return level;
	}

	/**
	 * Forgets everything about an instance that no longer exists. Also called automatically, via
	 * {@link #reapStaleInstances()}, once the corresponding {@link LanguageServerWrapper} is
	 * garbage-collected; callers that know of an earlier, explicit removal point (e.g. a "remove
	 * instance" UI action) may still call this directly for immediate cleanup.
	 */
	public void removeInstance(String instanceKey) {
		traces.remove(instanceKey);
		processLogs.remove(instanceKey);
		errors.remove(instanceKey);
		traceConsumers.remove(instanceKey);
	}

	public void addTraceListener(ITraceListener listener) {
		listeners.add(listener);
	}

	public void removeTraceListener(ITraceListener listener) {
		listeners.remove(listener);
	}

	private static TraceBuffer buffer(Map<String, TraceBuffer> map, String instanceKey) {
		return map.computeIfAbsent(instanceKey, k -> new TraceBuffer(MAX_ENTRIES, MAX_CHARS));
	}

	/**
	 * Notifies listeners; a failing listener must never break the LSP pipeline.
	 */
	private void fire(Consumer<ITraceListener> notification) {
		for (ITraceListener listener : listeners) {
			try {
				notification.accept(listener);
			} catch (RuntimeException e) {
				LanguageServerPlugin.logError(e);
			}
		}
	}

	/**
	 * Listener for trace events. Methods are called on arbitrary (LSP) threads,
	 * under a lock: implementations must return quickly and never block.
	 */
	public interface ITraceListener {
		void traceAdded(String instanceKey, TraceEntry entry);

		void processLogAdded(String instanceKey, TraceEntry entry);

		void errorAdded(String instanceKey, TraceEntry entry);

		void tracesCleared(String instanceKey);

		void processLogsCleared(String instanceKey);

		void errorsCleared(String instanceKey);
	}
}
