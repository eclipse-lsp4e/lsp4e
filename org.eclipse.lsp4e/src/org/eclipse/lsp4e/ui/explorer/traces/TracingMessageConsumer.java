/******************************************************************************
 * Copyright (c) 2016-2019 TypeFox and others.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0,
 * or the Eclipse Distribution License v. 1.0 which is available at
 * http://www.eclipse.org/org/documents/edl-v10.php.
 *
 * SPDX-License-Identifier: EPL-2.0 OR BSD-3-Clause
 ******************************************************************************/
package org.eclipse.lsp4e.ui.explorer.traces;

import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.lsp4e.ServerTrace;
import org.eclipse.lsp4j.jsonrpc.JsonRpcException;
import org.eclipse.lsp4j.jsonrpc.MessageConsumer;
import org.eclipse.lsp4j.jsonrpc.MessageIssueException;
import org.eclipse.lsp4j.jsonrpc.RemoteEndpoint;
import org.eclipse.lsp4j.jsonrpc.json.MessageJsonHandler;
import org.eclipse.lsp4j.jsonrpc.json.StreamMessageConsumer;
import org.eclipse.lsp4j.jsonrpc.messages.Message;
import org.eclipse.lsp4j.jsonrpc.messages.NotificationMessage;
import org.eclipse.lsp4j.jsonrpc.messages.RequestMessage;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseMessage;

/**
 * Outputs logs in a format that can be parsed by the LSP Inspector.
 * https://microsoft.github.io/language-server-protocol/inspector/
 * <p>
 * This class is a copy/paste of
 * https://github.com/eclipse-lsp4j/lsp4j/blob/main/org.eclipse.lsp4j.jsonrpc/src/main/java/org/eclipse/lsp4j/jsonrpc/TracingMessageConsumer.java
 * adapted for IJ.
 */
public class TracingMessageConsumer {

	private static MessageJsonHandler toStringInstance;
	private static java.lang.reflect.Field tracingMessageConsumerField;

	private final Map<String, RequestMetadata> sentRequests;
	private final Map<String, RequestMetadata> receivedRequests;
	private final Clock clock;
	private final DateTimeFormatter dateTimeFormatter;

	private enum MessageDirection {
		sending, receiving, unkwown
	}

	public TracingMessageConsumer() {
		this.sentRequests = new ConcurrentHashMap<>();
		this.receivedRequests = new ConcurrentHashMap<>();
		this.clock = Clock.systemDefaultZone();
		this.dateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(clock.getZone()); //$NON-NLS-1$
	}

	/**
	 * Perform JSON serialization of the given object using the default
	 * configuration of JSON-RPC messages enhanced with the pretty printing option.
	 */
	public static String toJsonString(Object object) {
		if (toStringInstance == null) {
			toStringInstance = new MessageJsonHandler(Collections.emptyMap(), gsonBuilder -> {
				// JSONUtils.configureCompatibilityAdapters(gsonBuilder);
				gsonBuilder.setPrettyPrinting();
			});
		}
		return toStringInstance.getGson().toJson(object);
	}

	/**
	 * Constructs a log string for a given {@link Message}. The type of the
	 * {@link MessageConsumer} determines if we're sending or receiving a message.
	 * The type of the @{link Message} determines if it is a request, response, or
	 * notification.
	 */
	public String log(Message message, MessageConsumer messageConsumer, ServerTrace serverTrace)
			throws MessageIssueException, JsonRpcException {
		final Instant now = clock.instant();
		final String date = dateTimeFormatter.format(now);
		MessageDirection direction = getMessageDirection(messageConsumer);
		if (direction == MessageDirection.sending) {
			return consumeMessageSending(message, now, date, serverTrace);
		} else if (direction == MessageDirection.receiving) {
			return consumeMessageReceiving(message, now, date, serverTrace);
		} else {
			return String.format("Unknown MessageConsumer type: %s", messageConsumer); //$NON-NLS-1$
		}
	}

	private MessageDirection getMessageDirection(MessageConsumer messageConsumer) {
		if (messageConsumer instanceof StreamMessageConsumer) {
			return MessageDirection.sending;
		} else if (messageConsumer instanceof RemoteEndpoint) {
			return MessageDirection.receiving;
		} else if (messageConsumer instanceof org.eclipse.lsp4j.jsonrpc.TracingMessageConsumer t) {
			try {
				if (tracingMessageConsumerField == null) {
					tracingMessageConsumerField = org.eclipse.lsp4j.jsonrpc.TracingMessageConsumer.class.getDeclaredField("messageConsumer"); //$NON-NLS-1$
					tracingMessageConsumerField.setAccessible(true);
				}
				MessageConsumer innerMessageConsumer = (MessageConsumer) tracingMessageConsumerField.get(t);
				return getMessageDirection(innerMessageConsumer);
			} catch (NoSuchFieldException | IllegalAccessException e) {
				return MessageDirection.unkwown;
			}
		}
		return MessageDirection.unkwown;
	}

	private String consumeMessageSending(Message message, Instant now, String date, ServerTrace serverTrace) {
		if (message instanceof RequestMessage) {
			RequestMessage requestMessage = (RequestMessage) message;
			String id = requestMessage.getId();
			String method = requestMessage.getMethod();
			RequestMetadata requestMetadata = new RequestMetadata(method, now);
			sentRequests.put(id, requestMetadata);
			if (serverTrace == ServerTrace.messages) {
				String format = "[Trace - %s] Sending request '%s - (%s)'.\n"; //$NON-NLS-1$
				return String.format(format, date, method, id);
			}
			Object params = requestMessage.getParams();
			String paramsJson = toJsonString(params);
			String format = "[Trace - %s] Sending request '%s - (%s)'.\nParams: %s\n\n\n"; //$NON-NLS-1$
			return String.format(format, date, method, id, paramsJson);
		} else if (message instanceof ResponseMessage) {
			ResponseMessage responseMessage = (ResponseMessage) message;
			String id = responseMessage.getId();
			RequestMetadata requestMetadata = receivedRequests.remove(id);
			String method = getMethod(requestMetadata);
			String latencyMillis = getLatencyMillis(requestMetadata, now);
			if (serverTrace == ServerTrace.messages) {
				String format = "[Trace - %s] Sending response '%s - (%s)'. Processing request took %sms\n"; //$NON-NLS-1$
				return String.format(format, date, method, id, latencyMillis);
			}
			Object result = responseMessage.getResult();
			String resultJson = toJsonString(result);
			Object error = responseMessage.getError();
			String errorJson = toJsonString(error);
			String resultTrace = getResultTrace(resultJson, errorJson);
			String format = "[Trace - %s] Sending response '%s - (%s)'. Processing request took %sms\n%s\n\n\n"; //$NON-NLS-1$
			return String.format(format, date, method, id, latencyMillis, resultTrace);
		} else if (message instanceof NotificationMessage) {
			NotificationMessage notificationMessage = (NotificationMessage) message;
			String method = notificationMessage.getMethod();
			if (serverTrace == ServerTrace.messages) {
				String format = "[Trace - %s] Sending notification '%s'\n"; //$NON-NLS-1$
				return String.format(format, date, method);
			}
			Object params = notificationMessage.getParams();
			String paramsJson = toJsonString(params);
			String format = "[Trace - %s] Sending notification '%s'\nParams: %s\n\n\n"; //$NON-NLS-1$
			return String.format(format, date, method, paramsJson);
		} else {
			return String.format("Unknown message type: %s", message); //$NON-NLS-1$
		}
	}

	private String consumeMessageReceiving(Message message, Instant now, String date, ServerTrace serverTrace) {
		if (message instanceof RequestMessage) {
			RequestMessage requestMessage = (RequestMessage) message;
			String method = requestMessage.getMethod();
			String id = requestMessage.getId();
			RequestMetadata requestMetadata = new RequestMetadata(method, now);
			receivedRequests.put(id, requestMetadata);
			if (serverTrace == ServerTrace.messages) {
				String format = "[Trace - %s] Received request '%s - (%s)'.\n"; //$NON-NLS-1$
				return String.format(format, date, method, id);
			}
			Object params = requestMessage.getParams();
			String paramsJson = toJsonString(params);
			String format = "[Trace - %s] Received request '%s - (%s)'\nParams: %s\n\n\n"; //$NON-NLS-1$
			return String.format(format, date, method, id, paramsJson);
		} else if (message instanceof ResponseMessage) {
			ResponseMessage responseMessage = (ResponseMessage) message;
			String id = responseMessage.getId();
			RequestMetadata requestMetadata = sentRequests.remove(id);
			String method = getMethod(requestMetadata);
			String latencyMillis = getLatencyMillis(requestMetadata, now);
			if (serverTrace == ServerTrace.messages) {
				String format = "[Trace - %s] Received response '%s - (%s)' in %sms.\n"; //$NON-NLS-1$
				return String.format(format, date, method, id, latencyMillis);
			}
			Object result = responseMessage.getResult();
			String resultJson = toJsonString(result);
			Object error = responseMessage.getError();
			String errorJson = toJsonString(error);
			String resultTrace = getResultTrace(resultJson, errorJson);
			String format = "[Trace - %s] Received response '%s - (%s)' in %sms.\n%s\n\n\n"; //$NON-NLS-1$
			return String.format(format, date, method, id, latencyMillis, resultTrace);
		} else if (message instanceof NotificationMessage) {
			NotificationMessage notificationMessage = (NotificationMessage) message;
			String method = notificationMessage.getMethod();
			if (serverTrace == ServerTrace.messages) {
				String format = "[Trace - %s] Received notification '%s'\n"; //$NON-NLS-1$
				return String.format(format, date, method);
			}
			Object params = notificationMessage.getParams();
			String paramsJson = toJsonString(params);
			String format = "[Trace - %s] Received notification '%s'\nParams: %s\n\n\n"; //$NON-NLS-1$
			return String.format(format, date, method, paramsJson);
		} else {
			return String.format("Unknown message type: %s", message); //$NON-NLS-1$
		}
	}

	private static String getResultTrace(String resultJson, String errorJson) {
		StringBuilder result = new StringBuilder();
		if (resultJson != null && !"null".equals(resultJson)) { //$NON-NLS-1$
			result.append("Result: "); //$NON-NLS-1$
			result.append(resultJson);
		} else {
			result.append("No response returned."); //$NON-NLS-1$
		}
		if (errorJson != null && !"null".equals(errorJson)) { //$NON-NLS-1$
			result.append("\nError: "); //$NON-NLS-1$
			result.append(errorJson);
		}
		return result.toString();
	}

	private static String getMethod(RequestMetadata requestMetadata) {
		return requestMetadata != null ? requestMetadata.method : "<unknown>"; //$NON-NLS-1$
	}

	private static String getLatencyMillis(RequestMetadata requestMetadata, Instant now) {
		return requestMetadata != null ? String.valueOf(now.toEpochMilli() - requestMetadata.start.toEpochMilli())
				: "?"; //$NON-NLS-1$
	}

	/**
	 * Data class for holding pending request metadata.
	 */
	public static class RequestMetadata {
		final String method;
		final Instant start;

		public RequestMetadata(String method, Instant start) {
			this.method = method;
			this.start = start;
		}

		@Override
		public boolean equals(Object o) {
			if (this == o)
				return true;
			if (o == null || getClass() != o.getClass())
				return false;
			RequestMetadata that = (RequestMetadata) o;
			return Objects.equals(method, that.method) && Objects.equals(start, that.start);
		}

		@Override
		public int hashCode() {
			return Objects.hash(method, start);
		}
	}
}
