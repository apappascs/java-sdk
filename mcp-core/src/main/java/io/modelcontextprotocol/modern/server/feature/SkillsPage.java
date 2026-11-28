/*
 * Copyright 2026-2026 the original author or authors.
 */

package io.modelcontextprotocol.modern.server.feature;

import java.util.List;

import io.modelcontextprotocol.modern.McpSchema.CacheScope;
import io.modelcontextprotocol.modern.SkillsSchema.Skill;
import io.modelcontextprotocol.util.Assert;
import org.jspecify.annotations.Nullable;

/**
 * A page of {@code skills/list}. See {@link ToolsPage} for the caching-hint convention.
 * <p>
 * Beta extension (SEP-2640), may change in a minor release.
 *
 * @author Tarun Agarwal
 * @author Alexandros Pappas
 */
public record SkillsPage(List<Skill> skills, @Nullable String nextCursor, @Nullable Long ttlMs,
		@Nullable CacheScope cacheScope) {

	public SkillsPage {
		Assert.notNull(skills, "skills must not be null");
		Assert.isTrue(ttlMs == null || ttlMs >= 0, "ttlMs must not be negative");
	}

	public static SkillsPage of(List<Skill> skills) {
		return new SkillsPage(skills, null, null, null);
	}

}
