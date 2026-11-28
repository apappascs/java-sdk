/*
 * Copyright 2026-2026 the original author or authors.
 */

package io.modelcontextprotocol.modern.client;

import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.TypeRef;
import io.modelcontextprotocol.modern.SkillUris;
import io.modelcontextprotocol.modern.SkillsSchema.Skill;
import io.modelcontextprotocol.modern.SkillsSchema.SkillResource;
import io.modelcontextprotocol.modern.SkillsSchema.SkillResources;
import io.modelcontextprotocol.modern.client.McpSkillVerificationException.Reason;
import io.modelcontextprotocol.util.Assert;
import org.jspecify.annotations.Nullable;

/**
 * The checks that Skills (SEP-2640) requires of a host before it uses a skill file, for a
 * host that reads files with plain {@code resources/read} and must make them itself. The
 * clients' {@code skillFile(skill, uri).read()} makes the same checks through this class,
 * so a host that reads files itself and one that lets the client read them refuse the
 * same files for the same reasons.
 * <p>
 * The checks are: {@link #verify} for any file, which compares the bytes read with the
 * entry that the skill's manifest holds for the URI (size, then SHA-256), and
 * {@link #verifyFrontmatter} for a {@code SKILL.md}, which compares the frontmatter of
 * its text with the frontmatter that the server listed. A host must make both for a
 * {@code SKILL.md}, and must not use the content when either fails.
 * <p>
 * Both are stateless. What the host keeps across reads is the host's: use only a
 * {@link Skill} obtained from your own server (this class judges a file against the
 * manifest of the skill it is given, and does not know where the skill came from); stop
 * using a skill's files after a failure, and fetch the skill again with
 * {@code skills/get} before reading it again; and read a skill's {@code SKILL.md} before
 * its supporting files. A skill that has {@link Skill#violations()} is refused by
 * {@link #verify}.
 * <p>
 * Beta extension (SEP-2640), may change in a minor release.
 *
 * @author Alexandros Pappas
 */
public final class SkillVerifier {

	private SkillVerifier() {
	}

	/**
	 * Verifies the raw bytes of the file at {@code uri} against the manifest of
	 * {@code skill}. The bytes are those of the file as it was read: the UTF-8 bytes of a
	 * text content, the decoded bytes of a blob, not the Base64 text.
	 * <p>
	 * The URI is compared with the manifest by its {@link SkillUris#uriKey canonical
	 * key}, so any spelling of the same URI is the same file.
	 * <p>
	 * A skill that breaks the rules of the extension ({@link Skill#violations()}) is
	 * refused whatever its manifest lists, as the clients refuse it before they send a
	 * request: a skill with a root such as {@code /SKILL.md} or
	 * {@code skill://a/../SKILL.md} would otherwise "verify" a file outside any skill
	 * directory. The call checks the skill and builds its manifest index each time, in
	 * time linear in the manifest.
	 * @param skill the skill that the file is a file of, as the host holds it
	 * @param uri the URI that was read
	 * @param bytes the content that was read
	 * @throws McpSkillVerificationException {@link Reason#UNLISTED} if the file is not
	 * within the root of the skill or the manifest doesn't list it,
	 * {@link Reason#DYNAMIC} if the skill has no manifest to verify against (it is
	 * dynamic), {@link Reason#SIZE} if the content has another length than the entry
	 * says, {@link Reason#DIGEST} if its SHA-256 is not the entry's
	 * @throws IllegalArgumentException if an argument is {@code null}, or the skill has
	 * {@link Skill#violations() violations}
	 */
	public static void verify(Skill skill, String uri, byte[] bytes) {
		Assert.notNull(skill, "skill must not be null");
		Assert.notNull(uri, "uri must not be null");
		Assert.notNull(bytes, "bytes must not be null");
		requireValid(skill);
		check(entry(skill, index(skill), uri, false), uri, bytes);
	}

	/**
	 * The one refusal of a skill that breaks the rules of the extension, shared by the
	 * clients (before they send a request) and {@link #verify}.
	 * @throws IllegalArgumentException if the skill has {@link Skill#violations()}
	 */
	static void requireValid(Skill skill) {
		List<String> violations = skill.violations();
		if (!violations.isEmpty()) {
			throw new IllegalArgumentException("The skill is not valid, so a file can't be verified against it: "
					+ SkillChecks.summary(violations));
		}
	}

	/**
	 * The files that the manifest of {@code skill} lists by canonical key, the first of a
	 * key if there are several (a valid skill has none), or none for a skill without a
	 * manifest.
	 */
	static Map<String, SkillResource> index(Skill skill) {
		if (!(skill.resources() instanceof SkillResources.Files files)) {
			return Map.of();
		}
		Map<String, SkillResource> index = new HashMap<>(files.entries().size() * 2);
		for (SkillResource entry : files.entries()) {
			index.putIfAbsent(SkillUris.uriKey(entry.uri()), entry);
		}
		return index;
	}

	/**
	 * Verifies that the frontmatter of the text of a {@code SKILL.md} is the one that the
	 * server listed for {@code skill}, field by field. The text's frontmatter is parsed
	 * by {@code parser}; both frontmatters are then normalised through {@code mapper}
	 * (written as JSON and read back), so that a number is equal whichever Java type it
	 * has, and compared. Call it for the {@code SKILL.md} of the skill, after
	 * {@link #verify} accepted its bytes.
	 * @param skill the skill whose {@code SKILL.md} was read
	 * @param skillMarkdown the text of the {@code SKILL.md}, decoded as UTF-8
	 * @param parser parses the frontmatter of {@code skillMarkdown}
	 * @param mapper the mapper that normalises both frontmatters, usually the client's
	 * @throws McpSkillVerificationException {@link Reason#FRONTMATTER} if the
	 * frontmatters differ, or the text's can't be parsed or normalised
	 * @throws IllegalArgumentException if an argument is {@code null}
	 */
	public static void verifyFrontmatter(Skill skill, String skillMarkdown, SkillFrontmatterParser parser,
			McpJsonMapper mapper) {
		Assert.notNull(skill, "skill must not be null");
		Assert.notNull(skillMarkdown, "skillMarkdown must not be null");
		Assert.notNull(parser, "parser must not be null");
		Assert.notNull(mapper, "mapper must not be null");
		String uri = skill.uri();
		Map<String, Object> parsed;
		Map<String, Object> listed;
		try {
			Map<String, Object> raw = parser.parse(skillMarkdown);
			if (raw == null) {
				throw new McpSkillVerificationException(Reason.FRONTMATTER, uri,
						"The parser found no frontmatter in '" + SkillChecks.escaped(uri) + "' (it answered nothing)");
			}
			parsed = normalised(mapper, raw);
			listed = normalised(mapper, skill.frontmatter());
		}
		catch (McpSkillVerificationException ex) {
			throw ex;
		}
		catch (RuntimeException ex) {
			McpSkillVerificationException failure = new McpSkillVerificationException(Reason.FRONTMATTER, uri,
					"The frontmatter of '" + SkillChecks.escaped(uri) + "' can't be compared with the listed one: "
							+ SkillChecks.escaped(ex.getMessage()));
			failure.initCause(ex);
			throw failure;
		}
		if (!parsed.equals(listed)) {
			Set<String> notInFile = new LinkedHashSet<>();
			Set<String> notListed = new LinkedHashSet<>();
			Set<String> different = new LinkedHashSet<>();
			listed.forEach((key, value) -> {
				if (!parsed.containsKey(key)) {
					notInFile.add(SkillChecks.escaped(key));
				}
				else if (!Objects.equals(value, parsed.get(key))) {
					different.add(SkillChecks.escaped(key));
				}
			});
			parsed.keySet()
				.stream()
				.filter(key -> !listed.containsKey(key))
				.forEach(key -> notListed.add(SkillChecks.escaped(key)));
			throw new McpSkillVerificationException(Reason.FRONTMATTER, uri,
					"The frontmatter of '" + SkillChecks.escaped(uri) + "' differs from the one the server listed "
							+ "for the skill; fields missing from the file: " + notInFile
							+ ", fields the server didn't list: " + notListed + ", fields with another value: "
							+ different);
		}
	}

	/**
	 * The manifest entry that the content of the file at {@code uri} must match, found
	 * before the file is read.
	 * @param index the files of the skill's manifest by canonical key ({@link #index})
	 * @param allowUnverified whether a file of a skill without a manifest may be read
	 * unverified
	 * @return the entry, or {@code null} for a dynamic skill whose file may be read
	 * unverified
	 * @throws McpSkillVerificationException {@link Reason#UNLISTED} if the file is not
	 * within the skill's root, or the manifest doesn't list it, {@link Reason#DYNAMIC} if
	 * the skill has no manifest and {@code allowUnverified} is not set
	 */
	@Nullable static SkillResource entry(Skill skill, Map<String, SkillResource> index, String uri, boolean allowUnverified) {
		// For every skill, dynamic or not: a file of another skill, or outside any,
		// is not a file of this one.
		if (!skill.contains(uri)) {
			throw new McpSkillVerificationException(Reason.UNLISTED, uri, "The file '" + SkillChecks.escaped(uri)
					+ "' is not within the root of the skill '" + SkillChecks.escaped(skill.uri()) + "'");
		}
		SkillResources resources = skill.resources();
		if (resources instanceof SkillResources.Files) {
			SkillResource entry = index.get(SkillUris.uriKey(uri));
			if (entry == null) {
				throw new McpSkillVerificationException(Reason.UNLISTED, uri, "The file '" + SkillChecks.escaped(uri)
						+ "' is not in the manifest of the skill '" + SkillChecks.escaped(skill.uri()) + "'");
			}
			return entry;
		}
		if (resources instanceof SkillResources.Dynamic) {
			if (!allowUnverified) {
				throw new McpSkillVerificationException(Reason.DYNAMIC, uri,
						"The skill '" + SkillChecks.escaped(skill.uri())
								+ "' is dynamic, so it has no manifest to verify the file '" + SkillChecks.escaped(uri)
								+ "' against; call allowUnverified() to read it anyway");
			}
			return null;
		}
		// Whatever else the resources of a skill are, they list no file to verify
		// against.
		throw new McpSkillVerificationException(Reason.UNLISTED, uri, "The skill '" + SkillChecks.escaped(skill.uri())
				+ "' has no usable manifest that lists the file '" + SkillChecks.escaped(uri) + "'");
	}

	/**
	 * Compares the raw {@code bytes} of the file at {@code uri} with its manifest entry:
	 * the size first, then the SHA-256.
	 * @param entry the entry, or {@code null} for a file that is read unverified
	 * @throws McpSkillVerificationException {@link Reason#SIZE} or {@link Reason#DIGEST}
	 */
	static void check(@Nullable SkillResource entry, String uri, byte[] bytes) {
		if (entry == null || entry.matches(bytes)) {
			return;
		}
		if (entry.size() != bytes.length) {
			throw new McpSkillVerificationException(Reason.SIZE, uri, "The file '" + SkillChecks.escaped(uri) + "' is "
					+ bytes.length + " bytes long, the manifest says " + entry.size());
		}
		throw new McpSkillVerificationException(Reason.DIGEST, uri,
				"The digest of the file '" + SkillChecks.escaped(uri) + "' is " + SkillResource.digest(bytes)
						+ ", the manifest says " + SkillChecks.escaped(entry.digest()));
	}

	// Through JSON text, not convertValue: converting keeps the Java type of a number
	// (an Integer stays one, and is not equal to the Long the listing was read as), while
	// a round trip types it as the listing was typed.
	private static Map<String, Object> normalised(McpJsonMapper mapper, Map<String, Object> frontmatter) {
		try {
			Map<String, Object> normalised = mapper.readValue(mapper.writeValueAsString(frontmatter),
					new TypeRef<Map<String, Object>>() {
					});
			if (normalised == null) {
				throw new IllegalArgumentException("the frontmatter is empty after normalisation");
			}
			return normalised;
		}
		catch (IOException ex) {
			throw new IllegalArgumentException(ex.getMessage(), ex);
		}
	}

}
