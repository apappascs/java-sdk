/*
 * Copyright 2026-2026 the original author or authors.
 */

package io.modelcontextprotocol.modern.client;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.McpSchema.BlobResourceContents;
import io.modelcontextprotocol.modern.McpSchema.DiscoverResult;
import io.modelcontextprotocol.modern.McpSchema.ReadResourceResult;
import io.modelcontextprotocol.modern.McpSchema.Resource;
import io.modelcontextprotocol.modern.McpSchema.ResourceContents;
import io.modelcontextprotocol.modern.McpSchema.TextResourceContents;
import io.modelcontextprotocol.modern.SkillUris;
import io.modelcontextprotocol.modern.SkillsSchema;
import io.modelcontextprotocol.modern.SkillsSchema.GetSkillResult;
import io.modelcontextprotocol.modern.SkillsSchema.ListSkillsResult;
import io.modelcontextprotocol.modern.SkillsSchema.ReadResourceDirectoryResult;
import io.modelcontextprotocol.modern.SkillsSchema.Skill;
import io.modelcontextprotocol.modern.SkillsSchema.SkillResource;
import io.modelcontextprotocol.modern.client.McpSkillVerificationException.Reason;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * What the asynchronous and the synchronous client check about the Skills extension
 * (SEP-2640): that the server advertises it, that what it lists and gets is valid, and
 * that a skill file is the one its skill's manifest describes. The checks keep no state
 * between calls: what a host has to remember about a skill (where it came from, that it
 * failed verification, that its {@code SKILL.md} was read) is the host's.
 */
final class SkillChecks {

	private static final Logger logger = LoggerFactory.getLogger(SkillChecks.class);

	private SkillChecks() {
	}

	/**
	 * @throws McpUnsupportedExtensionException if the server doesn't advertise the
	 * extension
	 */
	static void requireExtension(DiscoverResult discovered) {
		if (settings(discovered) == null) {
			throw new McpUnsupportedExtensionException(SkillsSchema.EXTENSION_ID,
					"The server doesn't advertise the Skills extension (" + SkillsSchema.EXTENSION_ID + ")");
		}
	}

	/**
	 * @throws McpUnsupportedExtensionException if the server doesn't advertise the
	 * extension, or advertises it without {@code directoryRead}
	 */
	static void requireDirectoryRead(DiscoverResult discovered) {
		Map<String, Object> settings = settings(discovered);
		if (settings == null || !Boolean.TRUE.equals(settings.get(SkillsSchema.DIRECTORY_READ))) {
			throw new McpUnsupportedExtensionException(SkillsSchema.EXTENSION_ID, "The server doesn't advertise "
					+ SkillsSchema.DIRECTORY_READ + " for the Skills extension (" + SkillsSchema.EXTENSION_ID + ")");
		}
	}

	@Nullable private static Map<String, Object> settings(DiscoverResult discovered) {
		Map<String, Map<String, Object>> extensions = discovered.capabilities().extensions();
		return extensions == null ? null : extensions.get(SkillsSchema.EXTENSION_ID);
	}

	/**
	 * Peer strings are escaped so they can't break log lines, as
	 * ToolParamHeaderAnnotations does for schema names: every char outside printable
	 * ASCII is written as a backslash, u and four hex digits.
	 */
	static String escaped(@Nullable Object value) {
		String string = String.valueOf(value);
		StringBuilder escaped = new StringBuilder(string.length());
		for (char c : string.toCharArray()) {
			if (c >= 0x20 && c < 0x7F) {
				escaped.append(c);
			}
			else {
				escaped.append(String.format("\\u%04x", (int) c));
			}
		}
		return escaped.toString();
	}

	/** The violations as one escaped text, as they quote what the server sent. */
	static String summary(List<String> violations) {
		return escaped(String.join("; ", violations));
	}

	/**
	 * A page of {@code skills/list} without the skills that break SEP-2640 and the
	 * repeats of a URI, which are logged. One bad skill must not hide the others, as it
	 * would if the page failed to deserialize.
	 */
	static ListSkillsResult listed(ListSkillsResult page) {
		List<Skill> kept = new ArrayList<>();
		Set<String> uris = new HashSet<>();
		for (Skill skill : page.skills()) {
			if (skill == null) {
				logger.warn("Skipping a skill of {} that is null", SkillsSchema.METHOD_SKILLS_LIST);
				continue;
			}
			List<String> violations = skill.violations();
			String problem = !violations.isEmpty() ? "is not valid: " + summary(violations)
					: !uris.add(SkillUris.uriKey(skill.uri())) ? "is a duplicate of an earlier skill of the page"
							: null;
			if (problem == null) {
				kept.add(skill);
			}
			else {
				logger.warn("Skipping the skill '{}' of {}: it {}", escaped(skill.uri()),
						SkillsSchema.METHOD_SKILLS_LIST, problem);
			}
		}
		if (kept.size() == page.skills().size()) {
			return page;
		}
		return new ListSkillsResult(List.copyOf(kept), page.nextCursor(), page.ttlMs(), page.cacheScope(),
				page.resultType(), page.meta());
	}

	/**
	 * @throws IllegalArgumentException if {@code uri} is not that of a {@code SKILL.md}
	 * in a skill directory (SEP-2640: the {@code uri} of {@code skills/get} is one), by
	 * the rule {@link SkillUris#isSkillMdUri} that also decides whether a skill's own URI
	 * is valid, so that no request is sent
	 */
	static void requireSkillMdUri(String uri) {
		if (!SkillUris.isSkillMdUri(uri)) {
			throw new IllegalArgumentException("The URI '" + escaped(uri)
					+ "' is not that of a SKILL.md: skills/get takes the URI of the SKILL.md of a skill, which ends "
					+ "with /" + SkillsSchema.SKILL_FILE_NAME + " in a skill directory");
		}
	}

	/**
	 * @throws IllegalArgumentException if {@code uri} ends with a slash (SEP-2640: a
	 * directory URI is written without), so that no request is sent
	 */
	static void requireNoTrailingSlash(String uri) {
		if (uri.endsWith("/")) {
			throw new IllegalArgumentException("The directory URI '" + escaped(uri)
					+ "' has a trailing slash, which a directory URI is written without");
		}
	}

	/**
	 * @throws IllegalArgumentException if {@code uri} is not a safe directory URI by the
	 * rule that the server applies to the request and that judges the answer
	 * ({@link SkillUris#isSafeDirectoryUri}: no {@code .}, {@code ..} or empty segment
	 * and so on), so that no request is sent
	 */
	static void requireSafeDirectoryUri(String uri) {
		if (!SkillUris.isSafeDirectoryUri(uri)) {
			throw new IllegalArgumentException("The directory URI '" + escaped(uri)
					+ "' is not a safe skill directory: it has a '.' or '..' segment, an empty segment, a '?', a '#', "
					+ "a backslash, an escaped separator or NUL (%2F, %5C, %00), no scheme, or, after a scheme other "
					+ "than skill, a path that does not start with '//' (file:///srv/a, not file:/srv/a)");
		}
	}

	/**
	 * A page of {@code resources/directory/read} without the children that aren't direct
	 * children of the directory, repeat a URI or have no name, which are logged (the
	 * rules are those of {@link ReadResourceDirectoryResult#violations(String)}).
	 */
	static ReadResourceDirectoryResult directoryListed(String directoryUri, ReadResourceDirectoryResult page) {
		List<Resource> kept = new ArrayList<>();
		Set<String> uris = new HashSet<>();
		for (Resource child : page.resources()) {
			// The rules are applied to one child at a time, so that one bad child doesn't
			// hide the others.
			List<String> violations = new ReadResourceDirectoryResult(Collections.singletonList(child), null, 0L,
					page.cacheScope(), page.resultType(), null)
				.violations(directoryUri);
			String problem = !violations.isEmpty() ? summary(violations) : !uris.add(SkillUris.uriKey(child.uri()))
					? "resources contains a duplicate entry: " + escaped(child.uri()) : null;
			if (problem == null) {
				kept.add(child);
			}
			else {
				logger.warn("Skipping a child of the directory '{}' of {}: {}", escaped(directoryUri),
						SkillsSchema.METHOD_RESOURCES_DIRECTORY_READ, problem);
			}
		}
		if (kept.size() == page.resources().size()) {
			return page;
		}
		return new ReadResourceDirectoryResult(List.copyOf(kept), page.nextCursor(), page.ttlMs(), page.cacheScope(),
				page.resultType(), page.meta());
	}

	/**
	 * @throws McpInvalidResultException if the result is not for {@code uri}, or its
	 * skill breaks SEP-2640
	 * @return the result
	 */
	static GetSkillResult got(String uri, GetSkillResult result) {
		Skill skill = result.skill();
		if (!SkillUris.uriKey(uri).equals(SkillUris.uriKey(skill.uri()))) {
			throw new McpInvalidResultException(SkillsSchema.METHOD_SKILLS_GET, result.resultType(),
					"The server answered the skill '" + escaped(skill.uri()) + "' to a get of '" + escaped(uri) + "'");
		}
		List<String> violations = skill.violations();
		if (!violations.isEmpty()) {
			throw new McpInvalidResultException(SkillsSchema.METHOD_SKILLS_GET, result.resultType(),
					"The skill '" + escaped(uri) + "' is not valid: " + summary(violations));
		}
		return result;
	}

	/**
	 * What {@code resources/read} answered for the file at {@code uri} of {@code skill},
	 * once checked: exactly one content, for that URI; against its manifest entry, the
	 * size and the digest of the raw bytes; for a {@code SKILL.md}, the frontmatter.
	 * @param entry the manifest entry, or {@code null} for a file of a dynamic skill that
	 * is read unverified, which still has to answer the one resource that was asked for
	 * @throws McpSkillVerificationException {@link Reason#SIZE}, {@link Reason#DIGEST} or
	 * {@link Reason#FRONTMATTER} if the content is not what the skill describes
	 * @throws McpInvalidResultException if the result doesn't have exactly one content,
	 * or the content of a blob is not Base64
	 */
	static ReadResourceResult fileRead(Skill skill, String uri, @Nullable SkillResource entry,
			boolean skipFrontmatterCheck, @Nullable SkillFrontmatterParser parser, McpJsonMapper mapper,
			ReadResourceResult result) {
		List<ResourceContents> contents = result.contents();
		if (contents.size() != 1 || contents.get(0) == null) {
			throw new McpInvalidResultException(McpSchema.METHOD_RESOURCES_READ, result.resultType(),
					"The read of the skill file '" + escaped(uri) + "' answered "
							+ (contents.size() == 1 ? "a null content" : contents.size() + " contents instead of one"));
		}
		if (!SkillUris.uriKey(uri).equals(SkillUris.uriKey(contents.get(0).uri()))) {
			throw new McpInvalidResultException(McpSchema.METHOD_RESOURCES_READ, result.resultType(),
					"The read of the skill file '" + escaped(uri) + "' answered a different resource");
		}
		boolean compareFrontmatter = !skipFrontmatterCheck && isSkillMd(skill, uri);
		if (entry == null && !compareFrontmatter) {
			return result;
		}
		byte[] bytes = bytes(uri, result);
		SkillVerifier.check(entry, uri, bytes);
		if (!compareFrontmatter) {
			return result;
		}
		if (parser == null) {
			// requireFrontmatterCheck refused this before the request was sent.
			throw new IllegalStateException("The client has no frontmatter parser");
		}
		SkillVerifier.verifyFrontmatter(skill, new String(bytes, StandardCharsets.UTF_8), parser, mapper);
		return result;
	}

	/**
	 * Whether {@code uri} is the {@code SKILL.md} of {@code skill}, whose frontmatter a
	 * host must compare.
	 */
	static boolean isSkillMd(Skill skill, String uri) {
		return SkillUris.uriKey(uri).equals(SkillUris.uriKey(skill.uri()));
	}

	/**
	 * Checked before the file is read: a {@code SKILL.md} can only be loaded if its
	 * frontmatter can be compared with the listed one, or the caller opted out.
	 * @param skipFrontmatterCheck whether the caller opted out for this read
	 * @throws IllegalStateException if the file is the {@code SKILL.md}, the client has
	 * no frontmatter parser and the caller didn't opt out, so that no request is sent
	 */
	static void requireFrontmatterCheck(Skill skill, String uri, boolean skipFrontmatterCheck,
			@Nullable SkillFrontmatterParser parser) {
		if (!skipFrontmatterCheck && parser == null && isSkillMd(skill, uri)) {
			throw new IllegalStateException("The file '" + escaped(uri) + "' is the SKILL.md of the skill '"
					+ escaped(skill.uri()) + "', and a host must compare its frontmatter with the one the "
					+ "server listed (SEP-2640) before it loads the skill. Configure the client with "
					+ "skillFrontmatterParser(parser), or call skipFrontmatterCheck() on this read to load it "
					+ "without that comparison");
		}
	}

	private static byte[] bytes(String uri, ReadResourceResult result) {
		ResourceContents contents = result.contents().get(0);
		if (contents instanceof TextResourceContents text) {
			return text.text().getBytes(StandardCharsets.UTF_8);
		}
		if (contents instanceof BlobResourceContents blob) {
			try {
				return Base64.getDecoder().decode(blob.blob());
			}
			catch (IllegalArgumentException ex) {
				McpInvalidResultException invalid = new McpInvalidResultException(McpSchema.METHOD_RESOURCES_READ,
						result.resultType(), "The blob of the skill file '" + escaped(uri) + "' is not Base64");
				invalid.initCause(ex);
				throw invalid;
			}
		}
		throw new McpInvalidResultException(McpSchema.METHOD_RESOURCES_READ, result.resultType(),
				"The read of the skill file '" + escaped(uri) + "' answered neither text nor a blob");
	}

}
