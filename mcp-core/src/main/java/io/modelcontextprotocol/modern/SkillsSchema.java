/*
 * Copyright 2026-2026 the original author or authors.
 */

package io.modelcontextprotocol.modern;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonValue;
import io.modelcontextprotocol.modern.McpSchema.CacheScope;
import io.modelcontextprotocol.modern.McpSchema.CacheableResult;
import io.modelcontextprotocol.modern.McpSchema.Resource;
import io.modelcontextprotocol.modern.McpSchema.ResultType;
import io.modelcontextprotocol.util.Assert;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Wire types of the Skills extension (SEP-2640, {@value #EXTENSION_ID}) for the MCP
 * {@code 2026-07-28} revision: the {@code skills/list}, {@code skills/get} and
 * {@code resources/directory/read} methods and the {@link Skill} entry they return.
 * <p>
 * The extension serves skill files through {@code resources/read}; no skill-specific read
 * method exists. The skill format itself (name rules, frontmatter) is that of the Agent
 * Skills specification.
 * <p>
 * Records follow the wire rules of {@link McpSchema}: a lenient parser that substitutes a
 * default and logs a warning for a missing spec-required field, so a peer's mistake does
 * not fail a whole response. The SEP-2640 rules are checked separately, by
 * {@link Skill#violations()} and the strict {@link Skill#builder}, so that one malformed
 * skill does not fail the {@code skills/list} it is part of. The URI rules behind them,
 * and the canonical key that compares two URIs, are those of {@link SkillUris}.
 * <p>
 * Beta extension (SEP-2640), may change in a minor release.
 *
 * @author Tarun Agarwal
 * @author Alexandros Pappas
 */
public final class SkillsSchema {

	private static final Logger logger = LoggerFactory.getLogger(SkillsSchema.class);

	private SkillsSchema() {
	}

	// ---------------------------
	// Protocol constants
	// ---------------------------

	/** The identifier of the extension, the key under {@code capabilities.extensions}. */
	public static final String EXTENSION_ID = "io.modelcontextprotocol/skills";

	/**
	 * The extension setting a server sets to {@code true} when it implements
	 * {@link #METHOD_RESOURCES_DIRECTORY_READ}.
	 */
	public static final String DIRECTORY_READ = "directoryRead";

	public static final String METHOD_SKILLS_LIST = "skills/list";

	public static final String METHOD_SKILLS_GET = "skills/get";

	public static final String METHOD_RESOURCES_DIRECTORY_READ = "resources/directory/read";

	/** The {@code mimeType} of a directory resource. */
	public static final String DIRECTORY_MIME_TYPE = "inode/directory";

	/**
	 * The file every skill has at its root; the URI of a skill is the URI of this file.
	 */
	public static final String SKILL_FILE_NAME = "SKILL.md";

	private static final String DYNAMIC_MARKER = "dynamic";

	private static final String INVALID_PROBLEM = "expected an array of {uri, digest, size} objects or \""
			+ DYNAMIC_MARKER + "\"";

	private static final Pattern DIGEST = Pattern.compile("sha256:[0-9a-f]{64}");

	// The Agent Skills specification: lowercase alphanumerics (a-z, 0-9) and hyphens,
	// with no leading, trailing or consecutive hyphen. ASCII only, as the name is also
	// the last segment of the skill's URI.
	private static final Pattern NAME = Pattern.compile("[a-z0-9]+(?:-[a-z0-9]+)*");

	private static final int MAX_NAME_LENGTH = 64;

	private static final int MAX_DESCRIPTION_LENGTH = 1024;

	// ---------------------------
	// Skill entries
	// ---------------------------

	/**
	 * A file of a skill, with the digest and size of its content.
	 *
	 * @param uri the URI of the file, readable with {@code resources/read}
	 * @param digest {@code sha256:} followed by 64 lowercase hexadecimal characters: the
	 * SHA-256 of the raw bytes of the file
	 * @param size the length in bytes of the raw content that {@code digest} covers
	 */
	@JsonInclude(JsonInclude.Include.NON_ABSENT)
	@JsonIgnoreProperties(ignoreUnknown = true)
	public record SkillResource( // @formatter:off
		@JsonProperty("uri") String uri,
		@JsonProperty("digest") String digest,
		@JsonProperty("size") Long size) { // @formatter:on

		public SkillResource {
			Assert.notNull(uri, "uri must not be null");
			Assert.notNull(digest, "digest must not be null");
			Assert.notNull(size, "size must not be null");
		}

		@JsonCreator
		static SkillResource fromJson(@JsonProperty("uri") String uri, @JsonProperty("digest") String digest,
				@JsonProperty("size") Long size) {
			if (uri == null || digest == null || size == null) {
				List<String> missing = new ArrayList<>();
				if (uri == null) {
					missing.add("uri -> ''");
					uri = "";
				}
				if (digest == null) {
					missing.add("digest -> ''");
					digest = "";
				}
				if (size == null) {
					missing.add("size -> 0");
					size = 0L;
				}
				logger.warn("SkillResource: missing required fields during deserialization: {}",
						String.join(", ", missing));
			}
			return new SkillResource(uri, digest, size);
		}

		/**
		 * The entry for the file at {@code uri} whose raw bytes are {@code content}, with
		 * its digest and size computed from them.
		 */
		public static SkillResource of(String uri, byte[] content) {
			Assert.hasText(uri, "uri must not be empty");
			Assert.notNull(content, "content must not be null");
			return new SkillResource(uri, digest(content), (long) content.length);
		}

		/**
		 * {@code sha256:} followed by the lowercase hexadecimal SHA-256 of
		 * {@code content}.
		 */
		public static String digest(byte[] content) {
			Assert.notNull(content, "content must not be null");
			try {
				return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
			}
			catch (NoSuchAlgorithmException ex) {
				throw new IllegalStateException("SHA-256 is not available", ex);
			}
		}

		/**
		 * Whether {@code content}, the raw bytes of the file as read, is what this entry
		 * describes: the length matches {@link #size()}, checked first, and the SHA-256
		 * matches {@link #digest()}. A host must not use content for which this is
		 * {@code false}.
		 */
		public boolean matches(byte[] content) {
			Assert.notNull(content, "content must not be null");
			return this.size == content.length && this.digest.equals(digest(content));
		}

	}

	/**
	 * The {@code resources} of a skill: either {@link Files}, the complete list of the
	 * files of the skill, or {@link Dynamic}, for a skill whose content is generated such
	 * that no stable digests can be published. Written as a JSON array or the string
	 * {@code "dynamic"}. Anything else read from the wire is {@link Invalid}.
	 */
	public sealed interface SkillResources
			permits SkillResources.Files, SkillResources.Dynamic, SkillResources.Invalid {

		/** A skill whose {@code resources} list these files. */
		static SkillResources files(List<SkillResource> entries) {
			return new Files(entries);
		}

		/** A skill whose content is generated, so that it has no digests to verify. */
		static SkillResources dynamic() {
			return Dynamic.INSTANCE;
		}

		/**
		 * Reads the wire form: an array of {@code {uri, digest, size}} objects, or
		 * {@code "dynamic"}. Any other value, or an array with an entry that is not such
		 * an object, is an {@link Invalid} manifest, which {@link Skill#violations()}
		 * reports, so that one invalid skill does not fail the listing it is part of. A
		 * missing field of an entry is defaulted, with a warning, as for
		 * {@link SkillResource}.
		 */
		@JsonCreator(mode = JsonCreator.Mode.DELEGATING)
		private static SkillResources fromJson(Object value) {
			if (DYNAMIC_MARKER.equals(value)) {
				return dynamic();
			}
			if (value instanceof List<?> items) {
				List<SkillResource> entries = new ArrayList<>(items.size());
				for (Object item : items) {
					SkillResource entry = item instanceof Map<?, ?> map ? entryOf(map) : null;
					if (entry == null) {
						return invalid();
					}
					entries.add(entry);
				}
				return files(entries);
			}
			return invalid();
		}

		private static SkillResources invalid() {
			logger.warn("SkillResources: {}; the skill is invalid", INVALID_PROBLEM);
			return new Invalid(INVALID_PROBLEM);
		}

		private static @Nullable SkillResource entryOf(Map<?, ?> map) {
			Object uri = map.get("uri");
			Object digest = map.get("digest");
			Object size = map.get("size");
			boolean wellTyped = (uri == null || uri instanceof String) && (digest == null || digest instanceof String)
					&& (size == null || size instanceof Number number && number.doubleValue() == number.longValue());
			return wellTyped ? SkillResource.fromJson((String) uri, (String) digest,
					size != null ? ((Number) size).longValue() : null) : null;
		}

		/** The wire form. */
		@JsonValue
		Object toJson();

		/**
		 * The files of a skill: {@code SKILL.md} and every supporting file, each once.
		 * Immutable.
		 */
		record Files(List<SkillResource> entries) implements SkillResources {

			public Files {
				Assert.notNull(entries, "entries must not be null");
				entries = List.copyOf(entries);
			}

			@Override
			public Object toJson() {
				return this.entries;
			}

		}

		/**
		 * The marker of a skill that offers no content integrity.
		 */
		enum Dynamic implements SkillResources {

			INSTANCE;

			@Override
			public Object toJson() {
				return DYNAMIC_MARKER;
			}

		}

		/**
		 * A {@code resources} value that is neither an array of files nor
		 * {@code "dynamic"}: what a peer sent is not a manifest, so the skill is invalid.
		 * Only parsing produces it. It is written as an empty array, which is invalid
		 * too.
		 */
		final class Invalid implements SkillResources {

			private final String problem;

			private Invalid(String problem) {
				Assert.notNull(problem, "problem must not be null");
				this.problem = problem;
			}

			/** What is wrong with the value; the value itself is not kept. */
			public String problem() {
				return this.problem;
			}

			@Override
			public Object toJson() {
				return List.of();
			}

			@Override
			public boolean equals(Object other) {
				return other instanceof Invalid invalid && this.problem.equals(invalid.problem);
			}

			@Override
			public int hashCode() {
				return this.problem.hashCode();
			}

			@Override
			public String toString() {
				return "Invalid[problem=" + this.problem + "]";
			}

		}

	}

	/**
	 * The entry for a single skill, as {@code skills/list} and {@code skills/get} return
	 * it. A complete manifest of the skill: a host needs nothing more to register,
	 * present and verify it.
	 * <p>
	 * Parsing is lenient; the SEP-2640 rules are those of {@link #violations()}. A server
	 * must not send, and a host must not load, a skill that has violations.
	 *
	 * @param uri the URI of the {@code SKILL.md} of the skill, readable with
	 * {@code resources/read}; its last segment before {@code /SKILL.md} is the skill's
	 * name
	 * @param frontmatter the YAML frontmatter of {@code SKILL.md}, verbatim as a JSON
	 * object. {@code name} and {@code description} are always present, and everything
	 * else the author wrote passes through unchanged
	 * @param resources the files of the skill, or {@link SkillResources#dynamic()}
	 * @param meta extension metadata; keys defined by the Skills extension have the
	 * prefix {@code io.modelcontextprotocol.skills/}
	 */
	@JsonInclude(JsonInclude.Include.NON_ABSENT)
	@JsonIgnoreProperties(ignoreUnknown = true)
	public record Skill( // @formatter:off
		@JsonProperty("uri") String uri,
		@JsonProperty("frontmatter") Map<String, Object> frontmatter,
		@JsonProperty("resources") SkillResources resources,
		@JsonProperty("_meta") Map<String, Object> meta) { // @formatter:on

		public Skill {
			Assert.notNull(uri, "uri must not be null");
			Assert.notNull(frontmatter, "frontmatter must not be null");
			Assert.notNull(resources, "resources must not be null");
			frontmatter = Collections.unmodifiableMap(new LinkedHashMap<>(frontmatter));
		}

		@JsonCreator
		static Skill fromJson(@JsonProperty("uri") String uri,
				@JsonProperty("frontmatter") Map<String, Object> frontmatter,
				@JsonProperty("resources") SkillResources resources, @JsonProperty("_meta") Map<String, Object> meta) {
			if (uri == null || frontmatter == null || resources == null) {
				List<String> missing = new ArrayList<>();
				if (uri == null) {
					missing.add("uri -> ''");
					uri = "";
				}
				if (frontmatter == null) {
					missing.add("frontmatter -> {}");
					frontmatter = Map.of();
				}
				if (resources == null) {
					missing.add("resources -> []");
					resources = SkillResources.files(List.of());
				}
				logger.warn("Skill: missing required fields during deserialization: {}", String.join(", ", missing));
			}
			return new Skill(uri, frontmatter, resources, meta);
		}

		/**
		 * The {@code name} of the frontmatter, or {@code null} if it is not a string.
		 */
		public @Nullable String name() {
			return this.frontmatter.get("name") instanceof String name ? name : null;
		}

		/**
		 * The {@code description} of the frontmatter, or {@code null} if it is not a
		 * string.
		 */
		public @Nullable String description() {
			return this.frontmatter.get("description") instanceof String description ? description : null;
		}

		/**
		 * The ways in which this entry breaks SEP-2640; empty if it is valid.
		 * <ul>
		 * <li>the {@code uri} is a full resource URI that ends with {@code /SKILL.md},
		 * with a safe skill root before it ({@link SkillUris#isSkillMdUri(String)}: a
		 * scheme, no {@code .}, {@code ..} or empty segment, no {@code ?}, {@code #},
		 * backslash, {@code %2F}, {@code %5C} or {@code %00}), and the segment before
		 * {@code /SKILL.md} equals {@code frontmatter.name}, in the case it is written in
		 * (also where it is the authority, as in {@code skill://refunds/SKILL.md});
		 * <li>{@code frontmatter.name} has 1-64 characters, each of {@code a-z},
		 * {@code 0-9} or a hyphen, with no leading, trailing or consecutive hyphen;
		 * <li>{@code frontmatter.description} has 1-1024 characters;
		 * <li>unless {@code resources} is dynamic, it lists the {@code SKILL.md} of the
		 * skill and files within the skill directory only, each once, a {@code sha256:}
		 * digest of 64 lowercase hexadecimal characters and a size that is not negative.
		 * </ul>
		 * URIs are compared by their {@link SkillUris#uriKey canonical key}, so that two
		 * spellings of one URI are one entry. The rules are structural: what a host that
		 * maps a URI onto its file system must also refuse is the host's to decide (see
		 * the client documentation). The messages quote what a peer sent as it is, so
		 * escape control characters before logging them. The limits of 512 files and 16
		 * MiB per skill are for servers to respect and are not checked. Whether the
		 * frontmatter equals that of {@code SKILL.md} is for the host to check, when it
		 * reads the file (the modern clients' {@code skillFile} does, with a frontmatter
		 * parser).
		 */
		public List<String> violations() {
			List<String> violations = new ArrayList<>();
			// The root is a key already: once per skill, not once per manifest entry.
			String root = SkillUris.skillRoot(this.uri);
			if (!SkillUris.isSkillMdUri(this.uri)) {
				violations.add(root == null ? "uri must end with " + SkillUris.SKILL_FILE_SUFFIX + ": " + this.uri
						: "uri must not lack a scheme, or have a '.' or '..' segment, an empty segment, '?', '#', a "
								+ "backslash, an escaped separator or NUL (%2F, %5C, %00); a skill: uri needs a name as its "
								+ "authority, and another scheme needs '//' before a path (file:///srv/a, not file:/srv/a): "
								+ this.uri);
			}
			String name = name();
			if (name == null || name.isEmpty() || name.codePointCount(0, name.length()) > MAX_NAME_LENGTH
					|| !NAME.matcher(name).matches()) {
				violations.add("frontmatter.name must be 1-" + MAX_NAME_LENGTH + " characters of a-z, 0-9 or hyphen, "
						+ "with no leading, trailing or consecutive hyphen: " + this.frontmatter.get("name"));
			}
			if (name != null && root != null) {
				String segment = SkillUris.nameSegment(this.uri);
				if (!name.equals(segment)) {
					violations.add("frontmatter.name '" + name + "' must equal the last segment of the uri, '" + segment
							+ "'");
				}
			}
			String description = description();
			if (description == null || description.isEmpty()
					|| description.codePointCount(0, description.length()) > MAX_DESCRIPTION_LENGTH) {
				violations.add("frontmatter.description must have 1-" + MAX_DESCRIPTION_LENGTH + " characters");
			}
			if (this.resources instanceof SkillResources.Files files) {
				manifestViolations(files, root, violations);
			}
			else if (this.resources instanceof SkillResources.Invalid invalid) {
				violations.add("resources is not a manifest: " + invalid.problem());
			}
			return List.copyOf(violations);
		}

		private void manifestViolations(SkillResources.Files files, @Nullable String root, List<String> violations) {
			// By key, so that two spellings of one URI are one entry.
			String skillKey = SkillUris.uriKey(this.uri);
			Set<String> seen = new HashSet<>();
			Set<String> duplicated = new HashSet<>();
			boolean listsSkillFile = false;
			for (SkillResource entry : files.entries()) {
				String entryKey = SkillUris.uriKey(entry.uri());
				if (!seen.add(entryKey) && duplicated.add(entryKey)) {
					violations.add("resources contains a duplicate entry: " + entry.uri());
				}
				listsSkillFile |= entryKey.equals(skillKey);
				if (root != null && !SkillUris.isFileWithin(root, entryKey)) {
					violations.add("resources entry " + entry.uri() + " is not a file within the skill root " + root);
				}
				if (!DIGEST.matcher(entry.digest()).matches()) {
					violations.add("resources entry " + entry.uri()
							+ ": digest must be sha256: followed by 64 lowercase hexadecimal characters");
				}
				if (entry.size() < 0) {
					violations.add("resources entry " + entry.uri() + ": size must not be negative");
				}
			}
			if (!listsSkillFile) {
				violations.add("resources must include the " + SKILL_FILE_NAME + " entry " + this.uri);
			}
		}

		/**
		 * Whether {@code uri} is the {@code SKILL.md} of this skill or a file within its
		 * directory: a safe path below the skill root, after both are put through their
		 * {@link SkillUris#uriKey canonical key}, so that the spellings of one URI are
		 * one. A host checks it for every file it reads for the skill.
		 * <p>
		 * The skill's own root must be safe too, as
		 * {@link SkillUris#isSkillMdUri(String)} judges it: a skill whose URI is
		 * {@code /SKILL.md} or {@code skill://a/../SKILL.md} contains no file. The other
		 * {@link #violations()} (a name, a digest, an unlisted file) are not checked
		 * here.
		 * @return {@code false} if this skill's own URI is not that of a {@code SKILL.md}
		 * in a safe skill directory ({@link SkillUris#isSkillMdUri(String)}), or
		 * {@code uri} is not a safe file within that directory
		 */
		public boolean contains(String uri) {
			Assert.notNull(uri, "uri must not be null");
			String root = SkillUris.skillRoot(this.uri);
			return root != null && SkillUris.isSafeRoot(root) && SkillUris.isFileWithin(root, SkillUris.uriKey(uri));
		}

		/**
		 * Starts a skill whose rules are checked on {@link Builder#build()}.
		 */
		public static Builder builder(String uri, Map<String, Object> frontmatter, SkillResources resources) {
			return new Builder(uri, frontmatter, resources);
		}

		/**
		 * Builder of a {@link Skill}.
		 */
		public static final class Builder {

			private final String uri;

			private final Map<String, Object> frontmatter;

			private final SkillResources resources;

			private Map<String, Object> meta;

			private Builder(String uri, Map<String, Object> frontmatter, SkillResources resources) {
				Assert.hasText(uri, "uri must not be empty");
				Assert.notNull(frontmatter, "frontmatter must not be null");
				Assert.notNull(resources, "resources must not be null");
				this.uri = uri;
				this.frontmatter = frontmatter;
				this.resources = resources;
			}

			public Builder meta(Map<String, Object> meta) {
				this.meta = meta;
				return this;
			}

			/**
			 * @throws IllegalArgumentException listing every {@link Skill#violations()}
			 * of the skill, if there are any
			 */
			public Skill build() {
				Skill skill = new Skill(this.uri, this.frontmatter, this.resources, this.meta);
				List<String> violations = skill.violations();
				Assert.isTrue(violations.isEmpty(), "Invalid skill " + this.uri + ": " + String.join("; ", violations));
				return skill;
			}

		}

	}

	// ---------------------------
	// skills/list
	// ---------------------------

	/**
	 * The result of {@code skills/list}: one page of skills.
	 */
	@JsonInclude(JsonInclude.Include.NON_ABSENT)
	@JsonIgnoreProperties(ignoreUnknown = true)
	public record ListSkillsResult( // @formatter:off
		@JsonProperty("skills") List<Skill> skills,
		@JsonProperty("nextCursor") String nextCursor,
		@JsonProperty("ttlMs") Long ttlMs,
		@JsonProperty("cacheScope") CacheScope cacheScope,
		@JsonProperty("resultType") String resultType,
		@JsonProperty("_meta") Map<String, Object> meta) implements CacheableResult { // @formatter:on

		public ListSkillsResult {
			Assert.notNull(skills, "skills must not be null");
			Assert.notNull(ttlMs, "ttlMs must not be null");
			Assert.notNull(cacheScope, "cacheScope must not be null");
			resultType = resultType == null ? ResultType.COMPLETE : resultType;
		}

		@JsonCreator
		static ListSkillsResult fromJson(@JsonProperty("skills") List<Skill> skills,
				@JsonProperty("nextCursor") String nextCursor, @JsonProperty("ttlMs") Long ttlMs,
				@JsonProperty("cacheScope") CacheScope cacheScope, @JsonProperty("resultType") String resultType,
				@JsonProperty("_meta") Map<String, Object> meta) {
			if (skills == null || ttlMs == null || cacheScope == null) {
				logger.warn("ListSkillsResult: missing required fields during deserialization; substituting defaults");
			}
			skills = skills == null ? List.of() : skills;
			ttlMs = ttlMs == null ? 0L : ttlMs;
			cacheScope = cacheScope == null ? CacheScope.PRIVATE : cacheScope;
			return new ListSkillsResult(skills, nextCursor, ttlMs, cacheScope, resultType, meta);
		}

		public static Builder builder(List<Skill> skills) {
			return new Builder(skills);
		}

		/**
		 * Builder of a {@link ListSkillsResult}.
		 */
		public static final class Builder {

			private final List<Skill> skills;

			private String nextCursor;

			private Long ttlMs = 0L;

			private CacheScope cacheScope = CacheScope.PRIVATE;

			private Map<String, Object> meta;

			private Builder(List<Skill> skills) {
				Assert.notNull(skills, "skills must not be null");
				this.skills = skills;
			}

			public Builder nextCursor(String nextCursor) {
				this.nextCursor = nextCursor;
				return this;
			}

			public Builder ttlMs(long ttlMs) {
				Assert.isTrue(ttlMs >= 0, "ttlMs must not be negative");
				this.ttlMs = ttlMs;
				return this;
			}

			public Builder cacheScope(CacheScope cacheScope) {
				Assert.notNull(cacheScope, "cacheScope must not be null");
				this.cacheScope = cacheScope;
				return this;
			}

			public Builder meta(Map<String, Object> meta) {
				this.meta = meta;
				return this;
			}

			public ListSkillsResult build() {
				return new ListSkillsResult(skills, nextCursor, ttlMs, cacheScope, ResultType.COMPLETE, meta);
			}

		}
	}

	// ---------------------------
	// skills/get
	// ---------------------------

	/**
	 * The params of {@code skills/get}.
	 *
	 * @param uri the URI of the {@code SKILL.md} of the skill; the identifier the request
	 * is dispatched on, so that without it the request is invalid
	 */
	@JsonInclude(JsonInclude.Include.NON_ABSENT)
	@JsonIgnoreProperties(ignoreUnknown = true)
	public record GetSkillRequest( // @formatter:off
		@JsonProperty("uri") String uri,
		@JsonProperty("_meta") Map<String, Object> meta) { // @formatter:on

		public GetSkillRequest {
			Assert.notNull(uri, "uri must not be null");
		}

	}

	/**
	 * The result of {@code skills/get}: the skill at the requested URI.
	 */
	@JsonInclude(JsonInclude.Include.NON_ABSENT)
	@JsonIgnoreProperties(ignoreUnknown = true)
	public record GetSkillResult( // @formatter:off
		@JsonProperty("skill") Skill skill,
		@JsonProperty("ttlMs") Long ttlMs,
		@JsonProperty("cacheScope") CacheScope cacheScope,
		@JsonProperty("resultType") String resultType,
		@JsonProperty("_meta") Map<String, Object> meta) implements CacheableResult { // @formatter:on

		public GetSkillResult {
			Assert.notNull(skill, "skill must not be null");
			Assert.notNull(ttlMs, "ttlMs must not be null");
			Assert.notNull(cacheScope, "cacheScope must not be null");
			resultType = resultType == null ? ResultType.COMPLETE : resultType;
		}

		@JsonCreator
		static GetSkillResult fromJson(@JsonProperty("skill") Skill skill, @JsonProperty("ttlMs") Long ttlMs,
				@JsonProperty("cacheScope") CacheScope cacheScope, @JsonProperty("resultType") String resultType,
				@JsonProperty("_meta") Map<String, Object> meta) {
			if (skill == null || ttlMs == null || cacheScope == null) {
				logger.warn("GetSkillResult: missing required fields during deserialization; substituting defaults");
			}
			// A skill without a uri, a name and files, which has violations
			skill = skill == null ? new Skill("", Map.of(), SkillResources.files(List.of()), null) : skill;
			ttlMs = ttlMs == null ? 0L : ttlMs;
			cacheScope = cacheScope == null ? CacheScope.PRIVATE : cacheScope;
			return new GetSkillResult(skill, ttlMs, cacheScope, resultType, meta);
		}

		public static Builder builder(Skill skill) {
			return new Builder(skill);
		}

		/**
		 * Builder of a {@link GetSkillResult}.
		 */
		public static final class Builder {

			private final Skill skill;

			private Long ttlMs = 0L;

			private CacheScope cacheScope = CacheScope.PRIVATE;

			private Map<String, Object> meta;

			private Builder(Skill skill) {
				Assert.notNull(skill, "skill must not be null");
				this.skill = skill;
			}

			public Builder ttlMs(long ttlMs) {
				Assert.isTrue(ttlMs >= 0, "ttlMs must not be negative");
				this.ttlMs = ttlMs;
				return this;
			}

			public Builder cacheScope(CacheScope cacheScope) {
				Assert.notNull(cacheScope, "cacheScope must not be null");
				this.cacheScope = cacheScope;
				return this;
			}

			public Builder meta(Map<String, Object> meta) {
				this.meta = meta;
				return this;
			}

			public GetSkillResult build() {
				return new GetSkillResult(skill, ttlMs, cacheScope, ResultType.COMPLETE, meta);
			}

		}
	}

	// ---------------------------
	// resources/directory/read
	// ---------------------------

	/**
	 * The params of {@code resources/directory/read}.
	 *
	 * @param uri the URI of the directory resource, without a trailing slash; the
	 * identifier the request is dispatched on, so that without it the request is invalid
	 * @param cursor the {@code nextCursor} of the previous page
	 */
	@JsonInclude(JsonInclude.Include.NON_ABSENT)
	@JsonIgnoreProperties(ignoreUnknown = true)
	public record ReadResourceDirectoryRequest( // @formatter:off
		@JsonProperty("uri") String uri,
		@JsonProperty("cursor") String cursor,
		@JsonProperty("_meta") Map<String, Object> meta) { // @formatter:on

		public ReadResourceDirectoryRequest {
			Assert.notNull(uri, "uri must not be null");
		}

	}

	/**
	 * The direct children of a directory resource: files with their ordinary metadata and
	 * subdirectories as resources whose {@code mimeType} is {@link #DIRECTORY_MIME_TYPE}.
	 * Not recursive.
	 */
	@JsonInclude(JsonInclude.Include.NON_ABSENT)
	@JsonIgnoreProperties(ignoreUnknown = true)
	public record ReadResourceDirectoryResult( // @formatter:off
		@JsonProperty("resources") List<Resource> resources,
		@JsonProperty("nextCursor") String nextCursor,
		@JsonProperty("ttlMs") Long ttlMs,
		@JsonProperty("cacheScope") CacheScope cacheScope,
		@JsonProperty("resultType") String resultType,
		@JsonProperty("_meta") Map<String, Object> meta) implements CacheableResult { // @formatter:on

		public ReadResourceDirectoryResult {
			Assert.notNull(resources, "resources must not be null");
			Assert.notNull(ttlMs, "ttlMs must not be null");
			Assert.notNull(cacheScope, "cacheScope must not be null");
			resultType = resultType == null ? ResultType.COMPLETE : resultType;
		}

		@JsonCreator
		static ReadResourceDirectoryResult fromJson(@JsonProperty("resources") List<Resource> resources,
				@JsonProperty("nextCursor") String nextCursor, @JsonProperty("ttlMs") Long ttlMs,
				@JsonProperty("cacheScope") CacheScope cacheScope, @JsonProperty("resultType") String resultType,
				@JsonProperty("_meta") Map<String, Object> meta) {
			if (resources == null || ttlMs == null || cacheScope == null) {
				logger.warn(
						"ReadResourceDirectoryResult: missing required fields during deserialization; substituting defaults");
			}
			resources = resources == null ? List.of() : resources;
			ttlMs = ttlMs == null ? 0L : ttlMs;
			cacheScope = cacheScope == null ? CacheScope.PRIVATE : cacheScope;
			return new ReadResourceDirectoryResult(resources, nextCursor, ttlMs, cacheScope, resultType, meta);
		}

		/**
		 * The ways in which this page breaks SEP-2640 as the answer for the directory at
		 * {@code directoryUri}; empty if it is valid. The directory's URI is written
		 * without a trailing slash, so one with it is a violation, and it must be a safe
		 * directory ({@link SkillUris#isSafeDirectoryUri}), so one that is not is a
		 * violation too, whatever its children are: the same rule that refuses the
		 * request. Every child must be a direct child of the directory (its URI is the
		 * directory's followed by one safe segment), listed once, and have a name; a
		 * {@code null} entry is a violation. Its {@code mimeType},
		 * {@link #DIRECTORY_MIME_TYPE} for a subdirectory, is that of a {@link Resource}
		 * and so is not required. URIs are compared by their {@link SkillUris#uriKey
		 * canonical key}. The messages quote what a peer sent as
		 * {@link Skill#violations()} does.
		 */
		public List<String> violations(String directoryUri) {
			Assert.notNull(directoryUri, "directoryUri must not be null");
			List<String> violations = new ArrayList<>();
			boolean trailingSlash = directoryUri.endsWith("/");
			if (trailingSlash) {
				violations.add("the directory uri must not have a trailing slash: " + directoryUri);
			}
			else if (!SkillUris.isSafeDirectoryUri(directoryUri)) {
				// The children are judged against this URI, so an unsafe one would vouch
				// for anything.
				violations.add("the directory uri is not a safe skill directory (a scheme, and no '.' or '..' "
						+ "segment, empty segment, '?', '#', backslash, %2F, %5C or %00; another scheme than skill "
						+ "needs '//' before a path: file:///srv/a, not file:/srv/a): " + directoryUri);
			}
			String prefix = SkillUris.uriKey(trailingSlash ? directoryUri : directoryUri + "/");
			Set<String> seen = new HashSet<>();
			for (Resource child : this.resources) {
				if (child == null) {
					violations.add("resources contains a null entry");
					continue;
				}
				String uri = child.uri();
				String key = SkillUris.uriKey(uri);
				if (!key.startsWith(prefix) || key.indexOf('/', prefix.length()) >= 0
						|| !SkillUris.isSafePath(key.substring(prefix.length()))) {
					violations
						.add("resources entry " + uri + " is not a direct child of the directory " + directoryUri);
				}
				else if (!seen.add(key)) {
					violations.add("resources contains a duplicate entry: " + uri);
				}
				if (child.name().isEmpty()) {
					violations.add("resources entry " + uri + " has no name");
				}
			}
			return List.copyOf(violations);
		}

		public static Builder builder(List<Resource> resources) {
			return new Builder(resources);
		}

		/**
		 * Builder of a {@link ReadResourceDirectoryResult}.
		 */
		public static final class Builder {

			private final List<Resource> resources;

			private String nextCursor;

			private Long ttlMs = 0L;

			private CacheScope cacheScope = CacheScope.PRIVATE;

			private Map<String, Object> meta;

			private Builder(List<Resource> resources) {
				Assert.notNull(resources, "resources must not be null");
				this.resources = resources;
			}

			public Builder nextCursor(String nextCursor) {
				this.nextCursor = nextCursor;
				return this;
			}

			public Builder ttlMs(long ttlMs) {
				Assert.isTrue(ttlMs >= 0, "ttlMs must not be negative");
				this.ttlMs = ttlMs;
				return this;
			}

			public Builder cacheScope(CacheScope cacheScope) {
				Assert.notNull(cacheScope, "cacheScope must not be null");
				this.cacheScope = cacheScope;
				return this;
			}

			public Builder meta(Map<String, Object> meta) {
				this.meta = meta;
				return this;
			}

			public ReadResourceDirectoryResult build() {
				return new ReadResourceDirectoryResult(resources, nextCursor, ttlMs, cacheScope, ResultType.COMPLETE,
						meta);
			}

		}
	}

}
