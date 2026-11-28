/*
 * Copyright 2026-2026 the original author or authors.
 */

package io.modelcontextprotocol.modern.server.feature;

import io.modelcontextprotocol.modern.McpException;
import io.modelcontextprotocol.modern.SkillUris;
import io.modelcontextprotocol.modern.SkillsSchema.Skill;
import io.modelcontextprotocol.modern.server.McpRequestContext;
import org.jspecify.annotations.Nullable;
import reactor.core.publisher.Mono;

/**
 * User-implemented catalogue of skills, for {@link SkillsFeature}. The files of the
 * skills are not served from here but by the {@link ResourcesFeature}, through
 * {@code resources/read}.
 * <p>
 * Beta extension (SEP-2640), may change in a minor release.
 *
 * @author Tarun Agarwal
 * @author Alexandros Pappas
 */
public interface McpAsyncSkillRepository {

	/**
	 * List (a page of) the skills. The listing may be partial or empty: every skill the
	 * repository serves is retrievable with {@link #find}. An unrecognized cursor is an
	 * {@link McpException#invalidParams(String) invalid-params error}.
	 */
	Mono<SkillsPage> list(McpRequestContext ctx, @Nullable String cursor);

	/**
	 * The skill whose {@code SKILL.md} is at this URI, or empty if there is none. It must
	 * answer for every skill it serves, whether or not {@link #list} returns it.
	 * <p>
	 * The {@code uri} comes from the client and is untrusted input, but the feature has
	 * checked it before it asks: it is the URI of a {@code SKILL.md} in a safe skill
	 * directory ({@link SkillUris#isSkillMdUri(String)}: no {@code .} or {@code ..}
	 * segment, no empty segment, no {@code ?}, {@code #}, backslash, {@code %2F},
	 * {@code %5C} or {@code %00}). That rule is structural, not a file-system policy. It
	 * is passed as the client wrote it, not in canonical form: compare it through
	 * {@link SkillUris#uriKey}, and never map it onto a file path as it is, without the
	 * check of your own that a path needs (a base directory that is checked after the URI
	 * is resolved).
	 */
	Mono<Skill> find(McpRequestContext ctx, String uri);

	/**
	 * Whether {@link #readDirectory} is implemented, advertised as {@code directoryRead}
	 * and serving {@code resources/directory/read}.
	 */
	default boolean supportsDirectoryRead() {
		return false;
	}

	/**
	 * The direct children of the directory resource at this URI, files and
	 * {@code inode/directory} subdirectories, or empty if the URI is not a directory this
	 * repository serves. Only consulted when {@link #supportsDirectoryRead()} is
	 * {@code true}.
	 * <p>
	 * The {@code uri} comes from the client and is untrusted input, but the feature has
	 * checked it before it asks: it is a safe directory URI without a trailing slash
	 * ({@link SkillUris#isSafeDirectoryUri(String)}: no {@code .} or {@code ..} segment,
	 * no empty segment, escaped separator and so on). That rule is structural, not a
	 * file-system policy. It is passed as the client wrote it, not in canonical form:
	 * compare it through {@link SkillUris#uriKey}, and never map it onto a file path as
	 * it is, without the check of your own that a path needs (a base directory that is
	 * checked after the URI is resolved).
	 * <p>
	 * A server that supports {@code resources/directory/read} must answer it for every
	 * directory, however deep, of the skill namespaces it serves as individual files
	 * (<em>Reading Directories</em> in the Skills specification), not only for the
	 * directories it lists. The SDK has no catalogue to check this against: derive the
	 * children from the same map of files that feeds the manifests and
	 * {@code resources/read}, so that every directory that a skill file lies in is
	 * covered.
	 */
	default Mono<ResourcesPage> readDirectory(McpRequestContext ctx, String uri, @Nullable String cursor) {
		return Mono.empty();
	}

}
