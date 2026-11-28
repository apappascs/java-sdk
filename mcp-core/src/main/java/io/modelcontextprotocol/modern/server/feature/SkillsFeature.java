/*
 * Copyright 2026-2026 the original author or authors.
 */

package io.modelcontextprotocol.modern.server.feature;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.modern.McpException;
import io.modelcontextprotocol.modern.McpSchema.CacheScope;
import io.modelcontextprotocol.modern.McpSchema.PaginatedRequest;
import io.modelcontextprotocol.modern.McpSchema.Result;
import io.modelcontextprotocol.modern.McpSchema.ServerCapabilities;
import io.modelcontextprotocol.modern.SkillUris;
import io.modelcontextprotocol.modern.SkillsSchema;
import io.modelcontextprotocol.modern.SkillsSchema.GetSkillRequest;
import io.modelcontextprotocol.modern.SkillsSchema.GetSkillResult;
import io.modelcontextprotocol.modern.SkillsSchema.ListSkillsResult;
import io.modelcontextprotocol.modern.SkillsSchema.ReadResourceDirectoryRequest;
import io.modelcontextprotocol.modern.SkillsSchema.ReadResourceDirectoryResult;
import io.modelcontextprotocol.modern.SkillsSchema.Skill;
import io.modelcontextprotocol.modern.server.McpAsyncResponse;
import io.modelcontextprotocol.modern.server.McpFeature;
import io.modelcontextprotocol.modern.server.McpRequestContext;
import io.modelcontextprotocol.util.Assert;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Mono;

/**
 * The Skills extension (SEP-2640, {@value SkillsSchema#EXTENSION_ID}):
 * {@code skills/list} and {@code skills/get}, and {@code resources/directory/read} when
 * the repository {@link McpAsyncSkillRepository#supportsDirectoryRead() supports it}.
 * <p>
 * The files of the skills are read with {@code resources/read}, which
 * {@link ResourcesFeature} serves: a server with this feature must register one too, in
 * any order, which {@link #validate} checks when the server is built.
 * <p>
 * Beta extension (SEP-2640), may change in a minor release.
 *
 * @author Tarun Agarwal
 * @author Alexandros Pappas
 */
public final class SkillsFeature implements McpFeature {

	private static final Logger logger = LoggerFactory.getLogger(SkillsFeature.class);

	private final McpAsyncSkillRepository repository;

	private final McpJsonMapper jsonMapper;

	private final long defaultTtlMs;

	private final CacheScope defaultCacheScope;

	private final boolean directoryRead;

	private SkillsFeature(McpAsyncSkillRepository repository, McpJsonMapper jsonMapper, long defaultTtlMs,
			CacheScope defaultCacheScope) {
		Assert.isTrue(defaultTtlMs >= 0, "defaultTtlMs must not be negative");
		Assert.notNull(defaultCacheScope, "defaultCacheScope must not be null");
		this.repository = repository;
		this.jsonMapper = jsonMapper;
		this.defaultTtlMs = defaultTtlMs;
		this.defaultCacheScope = defaultCacheScope;
		// Once, so that what is advertised is what is served.
		this.directoryRead = repository.supportsDirectoryRead();
	}

	/** Uses the default JSON mapper and no caching. */
	public static SkillsFeature ofAsync(McpAsyncSkillRepository repository) {
		return ofAsync(repository, McpJsonDefaults.getMapper(), 0L, CacheScope.PRIVATE);
	}

	/** Uses the default JSON mapper and no caching. */
	public static SkillsFeature ofSync(McpSyncSkillRepository repository) {
		return ofSync(repository, McpJsonDefaults.getMapper(), 0L, CacheScope.PRIVATE);
	}

	public static SkillsFeature ofAsync(McpAsyncSkillRepository repository, McpJsonMapper jsonMapper, long defaultTtlMs,
			CacheScope defaultCacheScope) {
		Assert.notNull(repository, "repository must not be null");
		return new SkillsFeature(repository, jsonMapper, defaultTtlMs, defaultCacheScope);
	}

	public static SkillsFeature ofSync(McpSyncSkillRepository repository, McpJsonMapper jsonMapper, long defaultTtlMs,
			CacheScope defaultCacheScope) {
		Assert.notNull(repository, "repository must not be null");
		return ofAsync(adapt(repository), jsonMapper, defaultTtlMs, defaultCacheScope);
	}

	@Override
	public Set<String> methods() {
		return this.directoryRead
				? Set.of(SkillsSchema.METHOD_SKILLS_LIST, SkillsSchema.METHOD_SKILLS_GET,
						SkillsSchema.METHOD_RESOURCES_DIRECTORY_READ)
				: Set.of(SkillsSchema.METHOD_SKILLS_LIST, SkillsSchema.METHOD_SKILLS_GET);
	}

	// The URI of a request is the client's, and a repository may map it onto a directory
	// tree, so it reaches the repository only if the one shared rule accepts it: a
	// skills/get URI is that of the SKILL.md of a safe skill root
	// (SkillUris.isSkillMdUri, which the clients apply before they send), and a directory
	// is a safe root with no trailing slash (SkillUris.isSafeDirectoryUri). A
	// refused URI is answered as an unknown skill or directory, as a repository would
	// answer it, but the repository is never asked.
	private Mono<Skill> find(McpRequestContext ctx, String uri) {
		return SkillUris.isSkillMdUri(uri) ? this.repository.find(ctx, uri) : Mono.empty();
	}

	private Mono<ResourcesPage> readDirectory(McpRequestContext ctx, ReadResourceDirectoryRequest request) {
		return SkillUris.isSafeDirectoryUri(request.uri())
				? this.repository.readDirectory(ctx, request.uri(), request.cursor()) : Mono.empty();
	}

	@Override
	public Mono<? extends McpAsyncResponse<? extends Result>> handle(McpRequestContext ctx, Object params) {
		return switch (ctx.method()) {
			case SkillsSchema.METHOD_SKILLS_GET -> Params.decode(this.jsonMapper, params, GetSkillRequest.class)
				.flatMap(request -> find(ctx, request.uri())
					.switchIfEmpty(
							Mono.error(() -> McpException.invalidParams("Unknown skill", Map.of("uri", request.uri()))))
					.map(skill -> McpAsyncResponse.result(toGetResult(request.uri(), skill))));
			case SkillsSchema.METHOD_RESOURCES_DIRECTORY_READ ->
				Params.decode(this.jsonMapper, params, ReadResourceDirectoryRequest.class)
					.flatMap(request -> readDirectory(ctx, request)
						.switchIfEmpty(Mono
							.error(() -> McpException.invalidParams("Unknown directory", Map.of("uri", request.uri()))))
						.map(page -> McpAsyncResponse.result(toDirectoryResult(request.uri(), page))));
			default -> Params.decode(this.jsonMapper, params, PaginatedRequest.class)
				.flatMap(request -> this.repository.list(ctx, request.cursor()))
				.map(page -> McpAsyncResponse.result(toListResult(page)));
		};
	}

	@Override
	public void capabilities(ServerCapabilities.Builder builder) {
		builder.extension(SkillsSchema.EXTENSION_ID,
				this.directoryRead ? Map.of(SkillsSchema.DIRECTORY_READ, true) : Map.of());
	}

	@Override
	public void validate(ServerCapabilities capabilities) {
		if (capabilities.resources() == null) {
			throw new IllegalStateException("The Skills extension requires the resources capability: register a "
					+ "ResourcesFeature that serves the skill files");
		}
	}

	// A skill that breaks SEP-2640, or repeats the URI of an earlier one of the page, is
	// a bug of the repository. It is left out of the listing with a warning, so that it
	// can't take every other skill down with it; a client would drop it anyway.
	private Result toListResult(SkillsPage page) {
		List<Skill> listed = new ArrayList<>(page.skills().size());
		Set<String> uris = new HashSet<>();
		for (Skill skill : page.skills()) {
			if (skill == null) {
				logger.warn("Skipping a skill of {} that is null", SkillsSchema.METHOD_SKILLS_LIST);
				continue;
			}
			List<String> violations = skill.violations();
			if (!violations.isEmpty()) {
				logger.warn("Skipping the skill '{}' of {}: it breaks SEP-2640: {}", escaped(skill.uri()),
						SkillsSchema.METHOD_SKILLS_LIST, summary(violations));
			}
			else if (!uris.add(SkillUris.uriKey(skill.uri()))) {
				logger.warn("Skipping the skill '{}' of {}: it is listed twice in a page, the first is kept",
						escaped(skill.uri()), SkillsSchema.METHOD_SKILLS_LIST);
			}
			else {
				listed.add(skill);
			}
		}
		return ListSkillsResult.builder(List.copyOf(listed))
			.nextCursor(page.nextCursor())
			.ttlMs(page.ttlMs() != null ? page.ttlMs() : this.defaultTtlMs)
			.cacheScope(page.cacheScope() != null ? page.cacheScope() : this.defaultCacheScope)
			.build();
	}

	// A skill of skills/get that is not valid is a server bug, so it fails as an internal
	// error: there is no other skill for it to hide.
	private Result toGetResult(String requestedUri, Skill skill) {
		check(skill);
		if (!SkillUris.uriKey(requestedUri).equals(SkillUris.uriKey(skill.uri()))) {
			throw new IllegalStateException("The repository answered a get of a skill with a different skill");
		}
		return GetSkillResult.builder(skill).ttlMs(this.defaultTtlMs).cacheScope(this.defaultCacheScope).build();
	}

	private Result toDirectoryResult(String requestedUri, ResourcesPage page) {
		ReadResourceDirectoryResult result = ReadResourceDirectoryResult.builder(page.resources())
			.nextCursor(page.nextCursor())
			.ttlMs(page.ttlMs() != null ? page.ttlMs() : this.defaultTtlMs)
			.cacheScope(page.cacheScope() != null ? page.cacheScope() : this.defaultCacheScope)
			.build();
		List<String> violations = result.violations(requestedUri);
		if (!violations.isEmpty()) {
			throw new IllegalStateException(
					"The answer for the requested directory breaks SEP-2640: " + summary(violations));
		}
		return result;
	}

	/**
	 * The skill URIs and the violation texts that are logged or put in an error message
	 * are escaped so they can't break log lines, as ToolParamHeaderAnnotations does for
	 * schema names: every char outside printable ASCII is written as a backslash, u and
	 * four hex digits. They are the repository's own strings (a violation text of a
	 * directory answer may quote the requested directory, which is escaped with it). The
	 * URI of a request is otherwise not logged; it goes into the error data.
	 */
	private static String escaped(Object value) {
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

	private static String summary(List<String> violations) {
		return escaped(String.join("; ", violations));
	}

	private static void check(Skill skill) {
		List<String> violations = skill.violations();
		if (!violations.isEmpty()) {
			throw new IllegalStateException(
					"Skill " + escaped(skill.uri()) + " breaks SEP-2640: " + summary(violations));
		}
	}

	private static McpAsyncSkillRepository adapt(McpSyncSkillRepository repository) {
		return new McpAsyncSkillRepository() {
			@Override
			public Mono<SkillsPage> list(McpRequestContext ctx, String cursor) {
				return SyncAdapters.call(ctx, () -> repository.list(ctx, cursor));
			}

			@Override
			public Mono<Skill> find(McpRequestContext ctx, String uri) {
				return SyncAdapters.call(ctx, () -> repository.find(ctx, uri));
			}

			@Override
			public boolean supportsDirectoryRead() {
				return repository.supportsDirectoryRead();
			}

			@Override
			public Mono<ResourcesPage> readDirectory(McpRequestContext ctx, String uri, String cursor) {
				return SyncAdapters.call(ctx, () -> repository.readDirectory(ctx, uri, cursor));
			}
		};
	}

}
