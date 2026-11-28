/*
 * Copyright 2026-2026 the original author or authors.
 */

package io.modelcontextprotocol.modern.client;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.modern.client.transport.McpTransportRequest;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A view of the requests that a client sent over a test transport, to assert what is on
 * the wire instead of what a mock was asked: every request with its method and its params
 * as JSON would carry them, and assertions that fail with the list of what was sent. It
 * is how the tests prove the "must not send" rules of Skills (SEP-2640): no
 * {@code resources/read} ahead of need, no request for an unlisted file, no
 * {@code skills/*} call without the declaration.
 * <p>
 * A tap reads the live list of its source, so one made before a call sees what the call
 * sent; use {@link #mark()} and {@link #assertNothingSince(int)} to assert about a part
 * of a test.
 */
final class WireTap {

	private final Supplier<List<McpTransportRequest>> source;

	WireTap(Supplier<List<McpTransportRequest>> source) {
		this.source = source;
	}

	static WireTap of(MockMcpClientTransport transport) {
		return new WireTap(transport::requests);
	}

	/**
	 * One request as it went out: its method and its params, converted to plain maps and
	 * lists through JSON.
	 */
	record Sent(String method, Map<String, Object> params) {

		/** The {@code _meta} of the request, an empty map if it has none. */
		@SuppressWarnings("unchecked")
		Map<String, Object> meta() {
			return this.params.get("_meta") instanceof Map<?, ?> meta ? (Map<String, Object>) meta : Map.of();
		}

		/** The string value of a param, or {@code null}. */
		String param(String name) {
			Object value = this.params.get(name);
			return value == null ? null : value.toString();
		}

	}

	@SuppressWarnings("unchecked")
	List<Sent> sent() {
		return this.source.get().stream().map(request -> {
			Object params = request.message().params();
			return new Sent(request.message().method(),
					params == null ? Map.of() : McpJsonDefaults.getMapper().convertValue(params, Map.class));
		}).toList();
	}

	List<Sent> sent(String method) {
		return sent().stream().filter(sent -> sent.method().equals(method)).toList();
	}

	List<String> methods() {
		return sent().stream().map(Sent::method).toList();
	}

	/** The number of requests sent so far, to {@link #assertNothingSince(int)} later. */
	int mark() {
		return this.source.get().size();
	}

	WireTap assertNothingSent() {
		assertThat(methods()).as("requests sent").isEmpty();
		return this;
	}

	WireTap assertNothingSince(int mark) {
		List<String> methods = methods();
		assertThat(methods.subList(Math.min(mark, methods.size()), methods.size())).as("requests sent since the mark")
			.isEmpty();
		return this;
	}

	/** Exactly these methods, in this order. */
	WireTap assertExactly(String... methods) {
		assertThat(methods()).as("requests sent").containsExactly(methods);
		return this;
	}

	/** Nothing but these methods (each of them any number of times, or never). */
	WireTap assertOnly(String... methods) {
		assertThat(methods()).as("requests sent").containsOnly(methods);
		return this;
	}

	WireTap assertNoMethod(String method) {
		assertThat(methods()).as("requests sent").doesNotContain(method);
		return this;
	}

	WireTap assertCount(String method, int count) {
		assertThat(methods().stream().filter(method::equals)).as("requests of " + method).hasSize(count);
		return this;
	}

}
