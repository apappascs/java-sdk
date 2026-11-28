/*
 * Copyright 2026-2026 the original author or authors.
 */

package io.modelcontextprotocol.modern.client;

/**
 * A call needs an extension, or a setting of an extension, that the server doesn't
 * advertise in its {@code server/discover} capabilities. The client didn't send the
 * request.
 * <p>
 * The type is not specific to one extension, but today only the Skills extension
 * (SEP-2640, beta) raises it.
 *
 * @author Alexandros Pappas
 */
public class McpUnsupportedExtensionException extends McpClientException {

	private final String extensionId;

	public McpUnsupportedExtensionException(String extensionId, String message) {
		super(message);
		this.extensionId = extensionId;
	}

	/**
	 * The id of the extension the server doesn't advertise, or advertises without a
	 * setting.
	 */
	public String extensionId() {
		return this.extensionId;
	}

}
