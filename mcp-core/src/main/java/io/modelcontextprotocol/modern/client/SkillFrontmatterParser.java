/*
 * Copyright 2026-2026 the original author or authors.
 */

package io.modelcontextprotocol.modern.client;

import java.util.Map;

/**
 * Parses the YAML frontmatter of a {@code SKILL.md} (SEP-2640) into plain Java values, so
 * that the client can compare it with the frontmatter that the server listed. The SDK
 * parses no YAML itself, so a host supplies the parser it already uses for its own
 * skills, through the client builder's {@code skillFrontmatterParser}.
 * <p>
 * The specification requires a host to parse the {@code SKILL.md} it fetched and compare
 * it, field by field, with the frontmatter listed for the skill, and not to load the
 * skill on any difference. The result should hold values that a JSON document can: a
 * parser that types a scalar another way than the author's tooling did when it derived
 * the listed frontmatter (a timestamp as a date object, {@code yes} as a boolean) makes
 * the comparison fail, which is the safe outcome. Numbers need no care: both sides are
 * normalised through the client's {@code McpJsonMapper} (written as JSON and read back)
 * before they are compared, so {@code 1} and {@code 1L}, or {@code 1.0f} and
 * {@code 1.0d}, are equal.
 * <p>
 * The parser reads text that the remote server controls, so it must be a safe loader: one
 * that builds only plain maps, lists and scalars (a SnakeYAML {@code Yaml} with a
 * {@code SafeConstructor}, never its default constructor), that rejects aliases (an alias
 * of a scalar is cheap to parse but is written out in full when the frontmatter is
 * normalised, so a few kilobytes can expand to hundreds of megabytes) and that limits the
 * size and nesting of the document. It must also be thread-safe and cheap: a client calls
 * it for every {@code SKILL.md} it reads, from any thread, and the async client runs it
 * on the thread that received the response. A SnakeYAML {@code Yaml} instance is not
 * thread-safe, so create one per call, or keep one per thread.
 * <p>
 * Beta extension (SEP-2640), may change in a minor release.
 *
 * @author Alexandros Pappas
 */
@FunctionalInterface
public interface SkillFrontmatterParser {

	/**
	 * @param skillMarkdown the text of the {@code SKILL.md}, decoded as UTF-8
	 * @return the frontmatter block of the document as plain Java values (maps, lists,
	 * strings, numbers, booleans, {@code null}); an empty map for a document whose
	 * frontmatter is empty
	 * @throws RuntimeException if the document has no frontmatter, or it isn't valid: the
	 * client then refuses the file as a frontmatter mismatch
	 */
	Map<String, Object> parse(String skillMarkdown);

}
