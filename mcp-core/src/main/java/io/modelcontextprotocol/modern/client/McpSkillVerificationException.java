/*
 * Copyright 2026-2026 the original author or authors.
 */

package io.modelcontextprotocol.modern.client;

/**
 * A skill file can't be used because it doesn't match the manifest of its skill, or
 * because it has no manifest entry to match: the host must not load it. See
 * {@link Reason} for the cases.
 * <p>
 * On {@link Reason#SIZE}, {@link Reason#DIGEST} and {@link Reason#FRONTMATTER} the
 * content that was read is not returned and must not be used. The skill the host holds
 * may be out of date, so it should refresh the entry with {@code skills/get} (the
 * clients' {@code skill(uri)}) and read the file again against the refreshed manifest.
 * <p>
 * Beta extension (SEP-2640), may change in a minor release.
 *
 * @author Alexandros Pappas
 */
public class McpSkillVerificationException extends McpClientException {

	private final Reason reason;

	private final String uri;

	public McpSkillVerificationException(Reason reason, String uri, String message) {
		super(message);
		this.reason = reason;
		this.uri = uri;
	}

	/** Why the file failed verification. */
	public Reason reason() {
		return this.reason;
	}

	/** The URI of the file. */
	public String uri() {
		return this.uri;
	}

	/**
	 * Why a skill file failed verification. {@link #UNLISTED} and {@link #DYNAMIC} are
	 * found before any request is sent, {@link #SIZE}, {@link #DIGEST} and
	 * {@link #FRONTMATTER} after the content has been read.
	 */
	public enum Reason {

		/**
		 * The file is not within the skill's root, or the skill's manifest doesn't list
		 * it.
		 */
		UNLISTED,

		/**
		 * The skill is dynamic, so it has no manifest to verify against, and the caller
		 * didn't allow reading its files unverified.
		 */
		DYNAMIC,

		/** The content has another length in bytes than the manifest says. */
		SIZE,

		/** The SHA-256 of the content is not the manifest's digest. */
		DIGEST,

		/**
		 * The frontmatter of the {@code SKILL.md} that was read differs from the
		 * frontmatter the server listed for the skill, or can't be parsed.
		 */
		FRONTMATTER

	}

}
