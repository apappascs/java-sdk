/*
 * Copyright 2026-2026 the original author or authors.
 */

package io.modelcontextprotocol.modern.server.feature;

import io.modelcontextprotocol.modern.SkillsSchema.Skill;
import io.modelcontextprotocol.modern.server.McpRequestContext;
import org.jspecify.annotations.Nullable;

/**
 * The blocking counterpart of {@link McpAsyncSkillRepository}.
 * <p>
 * Beta extension (SEP-2640), may change in a minor release.
 *
 * @author Tarun Agarwal
 * @author Alexandros Pappas
 */
public interface McpSyncSkillRepository {

	SkillsPage list(McpRequestContext ctx, @Nullable String cursor);

	/**
	 * See {@link McpAsyncSkillRepository#find}, which says that the {@code uri} is
	 * untrusted input that the feature has already checked; {@code null} if there is
	 * none.
	 */
	@Nullable Skill find(McpRequestContext ctx, String uri);

	/** See {@link McpAsyncSkillRepository#supportsDirectoryRead()}. */
	default boolean supportsDirectoryRead() {
		return false;
	}

	/**
	 * See {@link McpAsyncSkillRepository#readDirectory}, which says that the {@code uri}
	 * is untrusted input that the feature has already checked; {@code null} if there is
	 * none.
	 */
	default @Nullable ResourcesPage readDirectory(McpRequestContext ctx, String uri, @Nullable String cursor) {
		return null;
	}

}
