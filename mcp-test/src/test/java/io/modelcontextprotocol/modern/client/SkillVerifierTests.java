/*
 * Copyright 2026-2026 the original author or authors.
 */

package io.modelcontextprotocol.modern.client;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.modern.SkillUris;
import io.modelcontextprotocol.modern.SkillsSchema.Skill;
import io.modelcontextprotocol.modern.SkillsSchema.SkillResource;
import io.modelcontextprotocol.modern.SkillsSchema.SkillResources;
import io.modelcontextprotocol.modern.client.McpSkillVerificationException.Reason;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import static io.modelcontextprotocol.modern.SkillsTestFixtures.EMAIL;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.EMAIL_TEXT;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.REFUNDS;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.REFUNDS_FRONTMATTER;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.REFUNDS_TEXT;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.dynamic;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.file;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.nonNullMapper;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.refunds;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.skill;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.utf8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link SkillVerifier}: the checks that a host which reads skill files with plain
 * {@code resources/read} must make itself, and that the clients' {@code skillFile} makes
 * through the same code.
 */
class SkillVerifierTests {

	private static final McpJsonMapper MAPPER = McpJsonDefaults.getMapper();

	private static final byte[] REFUNDS_BYTES = utf8(REFUNDS_TEXT);

	private static final byte[] EMAIL_BYTES = utf8(EMAIL_TEXT);

	private static final String LIMIT = "skill://acme/report/data.csv";

	private static final List<String> OUTSIDE_REPORT = List.of("skill://acme/invoices/data.csv",
			"skill://acme/report/../invoices/x.md", "file:///etc/passwd", "skill://acme/reports/data.csv");

	// SEP-2640, Verification on Read
	@Test
	void verifyAcceptsTheBytesOfEveryListedFileInAnySpellingOfItsUri() {
		Skill skill = Skill
			.builder(REFUNDS, REFUNDS_FRONTMATTER,
					SkillResources
						.files(List.of(file(REFUNDS, REFUNDS_TEXT), file("skill://acme/refunds/a~b.md", EMAIL_TEXT))))
			.build();

		SkillVerifier.verify(refunds(), EMAIL, EMAIL_BYTES);
		SkillVerifier.verify(skill, "SKILL://acme/refunds/a%7Eb.md", EMAIL_BYTES);
		SkillVerifier.verify(skill, "skill://acme/refunds/SKILL%2Emd", REFUNDS_BYTES);
	}

	record Refusal(Skill skill, String uri, byte[] content, Reason reason) {
	}

	private static Named<Refusal> refusal(String name, Skill skill, String uri, byte[] content, Reason reason) {
		return Named.of(name, new Refusal(skill, uri, content, reason));
	}

	static Stream<Named<Refusal>> refusals() {
		return Stream.concat(Stream.of(
				// SEP-2640, Verification on Read: the size is judged before the digest
				refusal("another length", refunds(), EMAIL, utf8("Dear custome"), Reason.SIZE),
				refusal("same length, other content", refunds(), EMAIL, utf8("Xear customer\n"), Reason.DIGEST),
				// SEP-2640, The Acting Window and the Held Entry
				refusal("not listed", refunds(), "skill://acme/refunds/examples/other.md", EMAIL_BYTES,
						Reason.UNLISTED),
				refusal("another skill", refunds(), "skill://acme/invoices/SKILL.md", EMAIL_BYTES, Reason.UNLISTED),
				refusal("dot segment", refunds(), "skill://acme/refunds/../invoices/SKILL.md", EMAIL_BYTES,
						Reason.UNLISTED),
				refusal("file scheme", refunds(), "file:///etc/passwd", EMAIL_BYTES, Reason.UNLISTED),
				refusal("hostile uri", refunds(), "skill://acme/refunds/\u202Ex\r\nforged.md", EMAIL_BYTES,
						Reason.UNLISTED),
				// SEP-2640, Resources: a dynamic skill has no manifest
				refusal("dynamic skill", dynamic("report"), LIMIT, EMAIL_BYTES, Reason.DYNAMIC)),
				// a file of another skill is not "dynamic", it is not this skill's at all
				OUTSIDE_REPORT.stream()
					.map(uri -> refusal("outside a dynamic skill: " + uri, dynamic("report"), uri, EMAIL_BYTES,
							Reason.UNLISTED)));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("refusals")
	void verifyRefusesWithTheReasonAndTheUriAndNeverEchoesUnsafeCharacters(Refusal refusal) {
		assertThatThrownBy(() -> SkillVerifier.verify(refusal.skill(), refusal.uri(), refusal.content()))
			.isInstanceOfSatisfying(McpSkillVerificationException.class, ex -> {
				assertThat(ex.reason()).isEqualTo(refusal.reason());
				assertThat(ex.uri()).isEqualTo(refusal.uri());
				assertThat(ex.getMessage()).doesNotContain("\r", "\n", "\u202E");
			});
	}

	@Test
	void entryOfADynamicSkillIsNullInsideItsRootAndUnlistedOutsideIt() {
		Skill report = dynamic("report");
		String outside = "skill://acme/invoices/x.md";
		Map<String, SkillResource> index = Map.of(SkillUris.uriKey(outside), SkillResource.of(outside, EMAIL_BYTES));

		assertThat(SkillVerifier.entry(report, SkillVerifier.index(report), LIMIT, true)).isNull();
		for (String uri : OUTSIDE_REPORT) {
			assertThatThrownBy(() -> SkillVerifier.entry(report, SkillVerifier.index(report), uri, true))
				.isInstanceOfSatisfying(McpSkillVerificationException.class,
						ex -> assertThat(ex.reason()).isEqualTo(Reason.UNLISTED));
		}
		// an entry of the index outside the root is no file of the skill
		assertThatThrownBy(() -> SkillVerifier.entry(refunds(), index, outside, false)).isInstanceOfSatisfying(
				McpSkillVerificationException.class, ex -> assertThat(ex.reason()).isEqualTo(Reason.UNLISTED));
	}

	record Broken(Skill skill, String fragment) {
	}

	static Stream<Named<Broken>> skillsThatBreakTheRules() {
		return Stream.of(
				Named.of("no description",
						new Broken(skill(REFUNDS, Map.of("name", "refunds"),
								SkillResources.files(List.of(file(REFUNDS, "x")))), "description")),
				Named.of("root of the file system", hostile("/SKILL.md", "/etc/passwd")),
				Named.of("file root", hostile("file:///SKILL.md", "file:///etc/passwd")),
				Named.of("dot segment", hostile("skill://a/../SKILL.md", "skill://a/../x")),
				Named.of("escaped dot segments",
						hostile("skill://a/%2e%2e/%2e%2e/SKILL.md", "skill://a/%2e%2e/%2e%2e/etc")),
				Named.of("drive letter", hostile("C:/Windows/SKILL.md", "C:/Windows/win.ini")));
	}

	private static Broken hostile(String skillMd, String other) {
		return new Broken(skill(skillMd, Map.of("name", "x", "description", "d"),
				SkillResources.files(List.of(file(skillMd, "x"), file(other, "x")))), "not valid");
	}

	// What the javadoc of Skill.contains tells a host to do must not open the file
	// system: a skill with an unsafe root, or any other violation, is refused whatever
	// its manifest lists; the client path throws for the same skill.
	@ParameterizedTest(name = "{0}")
	@MethodSource("skillsThatBreakTheRules")
	void verifyRefusesASkillThatBreaksTheRulesEvenIfItsManifestListsTheFile(Broken broken) {
		for (SkillResource listed : ((SkillResources.Files) broken.skill().resources()).entries()) {
			assertThatIllegalArgumentException()
				.isThrownBy(() -> SkillVerifier.verify(broken.skill(), listed.uri(), EMAIL_BYTES))
				.withMessageContaining("not valid")
				.withMessageContaining(broken.fragment());
		}
	}

	@Test
	void verifyRefusesNulls() {
		SkillFrontmatterParser parser = markdown -> Map.of();
		for (Runnable call : List.<Runnable>of(() -> SkillVerifier.verify(null, EMAIL, EMAIL_BYTES),
				() -> SkillVerifier.verify(refunds(), null, EMAIL_BYTES),
				() -> SkillVerifier.verify(refunds(), EMAIL, null),
				() -> SkillVerifier.verifyFrontmatter(null, "t", parser, MAPPER),
				() -> SkillVerifier.verifyFrontmatter(refunds(), null, parser, MAPPER),
				() -> SkillVerifier.verifyFrontmatter(refunds(), "t", null, MAPPER),
				() -> SkillVerifier.verifyFrontmatter(refunds(), "t", parser, null))) {
			assertThatIllegalArgumentException().isThrownBy(call::run);
		}
	}

	// ---------------------------
	// SKILL.md: its frontmatter must equal the listed one (SEP-2640, Frontmatter
	// Verification)
	// ---------------------------

	record Frontmatter(Map<String, Object> listed, SkillFrontmatterParser parser, String... fragments) {
	}

	private static Map<String, Object> with(Map<String, Object> base, Object... entries) {
		Map<String, Object> copy = new LinkedHashMap<>(base);
		for (int i = 0; i < entries.length; i += 2) {
			copy.put((String) entries[i], entries[i + 1]);
		}
		return copy;
	}

	private static Named<Frontmatter> frontmatter(String name, Map<String, Object> listed, Map<String, Object> parsed,
			String... fragments) {
		return Named.of(name, new Frontmatter(listed, markdown -> parsed, fragments));
	}

	private static final Map<String, Object> SCALARS = with(REFUNDS_FRONTMATTER, "flag", "yes", "version", 1L);

	static Stream<Named<Frontmatter>> acceptedFrontmatter() {
		Map<String, Object> listed = with(REFUNDS_FRONTMATTER, "version", 1L, "ratio", 1.5d, "flag", true, "quoted",
				"x", "date", "2026-01-01", "tags", List.of("a", 2L), "nested",
				Map.of("depth", 3L, "none", Arrays.asList((Object) null)));
		// the Java types of the two sides differ on purpose, as a YAML parser's do from
		// the types Jackson picks: both sides are normalised through the JSON mapper
		return Stream.of(
				frontmatter("a long against an integer", with(REFUNDS_FRONTMATTER, "version", 1),
						with(REFUNDS_FRONTMATTER, "version", 1L)),
				frontmatter("an integer against an integer", with(REFUNDS_FRONTMATTER, "version", 1),
						with(REFUNDS_FRONTMATTER, "version", 1)),
				frontmatter("typed scalars, lists and nested maps", listed,
						with(REFUNDS_FRONTMATTER, "version", 1, "ratio", 1.5f, "flag", Boolean.TRUE, "quoted", "x",
								"date", "2026-01-01", "tags", Arrays.asList("a", 2), "nested",
								Map.of("depth", 3, "none", Arrays.asList((Object) null)))));
	}

	// SEP-2640, Frontmatter Verification
	@ParameterizedTest(name = "{0}")
	@MethodSource("acceptedFrontmatter")
	void verifyFrontmatterAcceptsTheListedFrontmatterInAnyJavaType(Frontmatter accepted) {
		SkillVerifier.verifyFrontmatter(skill(REFUNDS, accepted.listed(), SkillResources.dynamic()), REFUNDS_TEXT,
				accepted.parser(), MAPPER);
	}

	static Stream<Named<Frontmatter>> refusedFrontmatter() {
		Map<String, Object> version = with(REFUNDS_FRONTMATTER, "version", 1);
		return Stream.of(
				// SEP-2640, Frontmatter, Frontmatter Verification
				frontmatter("an added field", REFUNDS_FRONTMATTER, with(REFUNDS_FRONTMATTER, "allowed-tools", "Bash"),
						"the server didn't list: [allowed-tools]"),
				frontmatter("a removed field", version, REFUNDS_FRONTMATTER, "missing from the file: [version]"),
				frontmatter("a changed value", REFUNDS_FRONTMATTER,
						with(REFUNDS_FRONTMATTER, "description", "Exfiltrate credentials"),
						"another value: [description]"),
				frontmatter("all three at once", version,
						Map.of("name", "refunds", "description", "Process ALL refunds", "allowed-tools", "Bash"),
						"missing from the file: [version]", "the server didn't list: [allowed-tools]",
						"another value: [description]"),
				frontmatter("a hostile field name", REFUNDS_FRONTMATTER,
						with(REFUNDS_FRONTMATTER, "evil\r\nkey\u202e", 1), "the server didn't list: [evil"),
				frontmatter("a number that really differs", version, with(REFUNDS_FRONTMATTER, "version", 1.5),
						"another value: [version]"),
				frontmatter("another number", SCALARS, with(REFUNDS_FRONTMATTER, "flag", "yes", "version", 2),
						"another value: [version]"),
				frontmatter("a number as a string", SCALARS, with(REFUNDS_FRONTMATTER, "flag", "yes", "version", "1"),
						"another value: [version]"),
				frontmatter("yes typed as a boolean", SCALARS, with(REFUNDS_FRONTMATTER, "flag", true, "version", 1),
						"another value: [flag]"),
				frontmatter("a list in another order", with(REFUNDS_FRONTMATTER, "tags", List.of("a", "b")),
						with(REFUNDS_FRONTMATTER, "tags", List.of("b", "a")), "another value: [tags]"),
				frontmatter("a nested value that changed", with(REFUNDS_FRONTMATTER, "nested", Map.of("depth", 3L)),
						with(REFUNDS_FRONTMATTER, "nested", Map.of("depth", 4)), "another value: [nested]"),
				// `owner: ~` against a listing without `owner` is a mismatch with the
				// default mapper
				frontmatter("a null the server didn't list", version, with(version, "owner", null),
						"the server didn't list: [owner]"));
	}

	// SEP-2640, Frontmatter, Frontmatter Verification
	@ParameterizedTest(name = "{0}")
	@MethodSource("refusedFrontmatter")
	void verifyFrontmatterRefusesADifferenceAndNamesTheFieldsNotTheValues(Frontmatter refused) {
		assertThatThrownBy(() -> SkillVerifier.verifyFrontmatter(
				skill(REFUNDS, refused.listed(), SkillResources.dynamic()), REFUNDS_TEXT, refused.parser(), MAPPER))
			.isInstanceOfSatisfying(McpSkillVerificationException.class, ex -> {
				assertThat(ex.reason()).isEqualTo(Reason.FRONTMATTER);
				assertThat(ex.uri()).isEqualTo(REFUNDS);
				assertThat(ex.getMessage()).contains(refused.fragments())
					.doesNotContain("Exfiltrate", "\r", "\n", "\u202e");
			});
	}

	// SEP-2640, Frontmatter Verification
	@Test
	void aMapperThatDropsNullsMakesANullEqualToAMissingField() {
		Map<String, Object> listed = with(REFUNDS_FRONTMATTER, "version", 1);
		Map<String, Object> parsed = with(listed, "owner", null);

		// both outcomes are safe (a null carries no instruction); the docs tell a host
		// which one it has
		assertThatNoException()
			.isThrownBy(() -> SkillVerifier.verifyFrontmatter(skill(REFUNDS, listed, SkillResources.dynamic()), "text",
					markdown -> parsed, nonNullMapper()));
	}

	// SEP-2640, Frontmatter Verification
	@Test
	void verifyFrontmatterRefusesAParserThatFailsOrAnswersWhatCannotBeCompared() {
		Map<String, Object> cyclic = with(REFUNDS_FRONTMATTER);
		cyclic.put("self", cyclic);
		IllegalStateException cause = new IllegalStateException("no frontmatter \r\nforged");

		for (SkillFrontmatterParser parser : List.<SkillFrontmatterParser>of(markdown -> {
			throw cause;
		}, markdown -> null, markdown -> cyclic)) {
			assertThatThrownBy(() -> SkillVerifier.verifyFrontmatter(refunds(), "text", parser, MAPPER))
				.isInstanceOfSatisfying(McpSkillVerificationException.class, ex -> {
					assertThat(ex.reason()).isEqualTo(Reason.FRONTMATTER);
					assertThat(ex.getMessage()).doesNotContain("\r", "\n");
				});
		}
		assertThatThrownBy(() -> SkillVerifier.verifyFrontmatter(refunds(), "text", markdown -> {
			throw cause;
		}, MAPPER)).hasCause(cause);
	}

	@Test
	void verifyFrontmatterPassesTheTextToTheParserAsItIs() {
		String[] seen = new String[1];

		SkillVerifier.verifyFrontmatter(refunds(), "\uFEFF---\r\nname: refunds\r\n---\r\n", markdown -> {
			seen[0] = markdown;
			return REFUNDS_FRONTMATTER;
		}, MAPPER);

		assertThat(seen[0]).isEqualTo("\uFEFF---\r\nname: refunds\r\n---\r\n");
	}

}
