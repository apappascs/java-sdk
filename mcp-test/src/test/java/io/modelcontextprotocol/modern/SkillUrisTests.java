/*
 * Copyright 2026-2026 the original author or authors.
 */

package io.modelcontextprotocol.modern;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import io.modelcontextprotocol.modern.McpSchema.Resource;
import io.modelcontextprotocol.modern.SkillsSchema.ReadResourceDirectoryResult;
import io.modelcontextprotocol.modern.SkillsSchema.Skill;
import io.modelcontextprotocol.modern.SkillsSchema.SkillResources;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import static io.modelcontextprotocol.modern.SkillsTestFixtures.NOT_SKILL_MD_URIS;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.REFUNDS_FRONTMATTER;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.UNSAFE_DIRECTORY_URIS;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.skill;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatException;

/**
 * The rules of {@link SkillUris} (SEP-2640): which URIs are a SKILL.md or a safe
 * directory, and the canonical key by which URIs are compared.
 */
class SkillUrisTests {

	@ParameterizedTest
	@ValueSource(strings = { "skill://acme/refunds", "skill://acme/refunds/examples", "SKILL://ACME/refunds/%65xamples",
			"skill://acme", "file:///srv/skills/a", "https://example.com/skills/x", "urn:skills:x",
			"urn:acme:skills/x/a" })
	void aSafeDirectoryUriIsAcceptedByTheRequestAndTheAnswerCheck(String directory) {
		ReadResourceDirectoryResult page = ReadResourceDirectoryResult
			.builder(List.of(Resource.builder(directory + "/a.md", "a.md").build()))
			.build();

		assertThat(SkillUris.isSafeDirectoryUri(directory)).isTrue();
		assertThat(page.violations(directory)).isEmpty();
	}

	static Stream<String> unsafeDirectoryUris() {
		return UNSAFE_DIRECTORY_URIS.stream();
	}

	@ParameterizedTest
	@MethodSource("unsafeDirectoryUris")
	void anUnsafeDirectoryUriIsRefusedByTheRequestAndTheAnswerCheck(String directory) {
		ReadResourceDirectoryResult empty = ReadResourceDirectoryResult.builder(List.of()).build();
		ReadResourceDirectoryResult page = ReadResourceDirectoryResult
			.builder(List.of(Resource.builder(directory + "/passwd", "passwd").build()))
			.build();

		assertThat(SkillUris.isSafeDirectoryUri(directory)).isFalse();
		// the answer is judged against the directory, so it can't vouch for a hostile one
		assertThat(empty.violations(directory)).isNotEmpty();
		assertThat(page.violations(directory)).isNotEmpty();
	}

	// ---------------------------
	// SkillUris.isSkillMdUri
	// ---------------------------

	static Stream<Arguments> skillMdUris() {
		return Stream.concat(
				Stream
					.of("skill://acme/refunds/SKILL.md", "skill://acme/billing/refunds/SKILL.md",
							"SKILL://Acme/refunds/SKILL%2Emd", "skill://acme/refunds/%53KILL.md",
							"file:///srv/skills/refunds/SKILL.md", "urn:skills:refunds/SKILL.md",
							"https://example.com/a/SKILL.md")
					.map(uri -> Arguments.of(uri, true)),
				NOT_SKILL_MD_URIS.stream().map(uri -> Arguments.of(uri, false)));
	}

	// SEP-2640, Getting a Skill: what a client sends a skills/get for and what a skill's
	// own uri may
	// be are decided by the same helper, so the two never disagree
	@ParameterizedTest(name = "{0} is a SKILL.md: {1}")
	@MethodSource("skillMdUris")
	void aUriIsASkillMdInAnySpellingAndASkillIsReportedExactlyWhenItIsNot(String uri, boolean skillMd) {
		Skill skill = skill(uri, REFUNDS_FRONTMATTER, SkillResources.dynamic());

		assertThat(SkillUris.isSkillMdUri(uri)).isEqualTo(skillMd);
		assertThat(skill.violations().stream().anyMatch(violation -> violation.startsWith("uri must")))
			.isEqualTo(!skillMd);
	}

	// ---------------------------
	// SkillUris.nameSegment
	// ---------------------------

	static Stream<Arguments> nameSegments() {
		return Stream.of(Arguments.of("skill://acme/refunds/SKILL.md", "refunds"),
				Arguments.of("skill://acme/billing/refunds/SKILL.md", "refunds"),
				Arguments.of("SKILL://Acme/refunds/SKILL.md", "refunds"),
				Arguments.of("skill://acme/%72efunds/SKILL.md", "refunds"),
				Arguments.of("skill://refunds/SKILL.md", "refunds"),
				// the case of the segment is kept, also where it is the authority
				Arguments.of("skill://Refunds/SKILL.md", "Refunds"),
				Arguments.of("skill://%52efunds/SKILL.md", "Refunds"),
				Arguments.of("urn:skills:refunds/SKILL.md", "refunds"),
				// not a SKILL.md: no name, as SkillUris.skillRoot has no root
				Arguments.of("skill://acme/refunds", null), Arguments.of("skill://acme/refunds/skill.md", null),
				// SKILL.md is the authority here, so there is no skill directory
				Arguments.of("skill://SKILL.md", null), Arguments.of("K://SKILL.md", null),
				Arguments.of("SKILL://SKILL.md", null), Arguments.of("", null));
	}

	@ParameterizedTest(name = "{0} has the name {1}")
	@MethodSource("nameSegments")
	void theNameOfASkillIsTheFinalSegmentAsWrittenAndThereIsNoneWithoutASkillDirectory(String uri, String name) {
		assertThat(SkillUris.nameSegment(uri)).isEqualTo(name);
	}

	@ParameterizedTest
	@MethodSource("skillMdUris")
	void aUriHasANameExactlyWhenItHasASkillRoot(String uri, boolean ignored) {
		assertThat(SkillUris.nameSegment(uri) == null).isEqualTo(SkillUris.skillRoot(uri) == null);
	}

	// ---------------------------
	// SkillUris.uriKey
	// ---------------------------

	// A peer's spelling of a URI is the same resource (RFC 3986 normalisation of
	// the case of scheme and host and of the escapes of unreserved characters)
	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			SKILL://Acme/Billing/SKILL.md      | skill://acme/Billing/SKILL.md
			skill://a/%7Euser                  | skill://a/~user
			skill://a/%7euser                  | skill://a/~user
			skill://a/%41%7a%30%2D%2e%5F%7E    | skill://a/Az0-._~
			skill://a/%c3%a9                   | skill://a/%C3%A9
			skill://a/x%2fy                    | skill://a/x%2Fy
			skill://a/Q%26A.md                 | skill://a/Q%26A.md
			skill://%41cme/x                   | skill://acme/x
			SKILL://ACME%2f/x                  | skill://acme%2F/x
			skill://a/100%                     | skill://a/100%
			skill://a/%2                       | skill://a/%2
			skill://a/%zz                      | skill://a/%zz
			skill://a/%g1%7e                   | skill://a/%g1~
			relative/%7Epath                   | relative/~path
			''                                 | ''
			file:///srv/Skills/a               | file:///srv/Skills/a
			skill://a/%%37%45                  | skill://a/%%37E
			skill://a/%3%37                    | skill://a/%3%37
			skill://a/%%25%37%45               | skill://a/%%257E
			skill://a/%2537                    | skill://a/%2537
			HTTPS://User:Pw@Example.COM:80/P   | https://User:Pw@example.com:80/P
			x://A@B@C/Z                        | x://A@B@c/Z
			skill://%41b%c3%a9@%48/x           | skill://Ab%C3%A9@h/x
			aA%577b-:?/5A                      | aA%577b-:?/5A
			%41%7e:x                           | %41%7E:x
			AbC:%7e                            | abc:~
			%37                                | 7
			a%37                               | a7
			%g%37                              | %g7
			%1%37                              | %1%37
			a+b.c-d1:x                         | a+b.c-d1:x
			_:x                                | _:x
			""")
	void uriKeyNormalisesCaseAndEscapesAndNothingElseAndIsIdempotent(String uri, String key) {
		assertThat(SkillUris.uriKey(uri)).isEqualTo(key);
		assertThat(SkillUris.uriKey(key)).isEqualTo(key);
	}

	// what the key keeps apart: the path and the userinfo are case-sensitive, an escaped
	// separator or reserved character is not the character
	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			skill://acme/A      | skill://acme/a
			skill://a/x%2Fy     | skill://a/x/y
			skill://a/Q%26A.md  | skill://a/Q&A.md
			skill://User@h/x    | skill://user@h/x
			skill://a/%%37%45   | skill://a/~
			""")
	void uriKeyKeepsApartWhatIsNotTheSameResource(String one, String other) {
		assertThat(SkillUris.uriKey(one)).isNotEqualTo(SkillUris.uriKey(other));
	}

	@Test
	void uriKeyIsIdempotentOnEveryShortUriMadeOfTheCharactersThatMatterToIt() {
		String alphabet = "%3gA7a1bfx~_/:@.-+?#";
		List<String> uris = new ArrayList<>(List.of(""));
		List<String> level = List.of("");
		for (int length = 1; length <= 4; length++) {
			level = level.stream().flatMap(uri -> alphabet.chars().mapToObj(c -> uri + (char) c)).toList();
			uris.addAll(level);
		}
		// "%%37%45" would be a new escape, "%7E", once the escapes in it are decoded
		uris.addAll(List.of("SKILL://Acme/%7e/%2f/%c3%A9/%41", "skill://a/%25%32%35", "x%zz%7e%", "skill://a/%%37%45",
				"skill://a/%%32%65", "skill://a/%%25%37%45"));

		for (String uri : uris) {
			for (String prefixed : List.of(uri, "S://" + uri)) {
				String key = SkillUris.uriKey(prefixed);
				assertThat(SkillUris.uriKey(key)).as(prefixed).isEqualTo(key);
			}
		}
	}

	// "%3" repeated, then "7": every "%3" is a stray percent sign, only the last escape
	// is complete. A key that rescanned what it decoded would take minutes here. The loop
	// does not poll the interrupt, so the timeout needs a separate thread.
	@Test
	@Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
	void uriKeyOfAHostileUriIsComputedInLinearTime() {
		String hostile = "skill://a/" + "%3".repeat(500_000) + "7";

		assertThat(SkillUris.uriKey(hostile)).isEqualTo(hostile);
	}

	@Test
	void uriKeyRefusesNull() {
		assertThatException().isThrownBy(() -> SkillUris.uriKey(null));
	}

}
