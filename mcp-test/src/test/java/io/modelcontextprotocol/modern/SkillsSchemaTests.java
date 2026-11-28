/*
 * Copyright 2026-2026 the original author or authors.
 */

package io.modelcontextprotocol.modern;

import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.modern.McpSchema.CacheScope;
import io.modelcontextprotocol.modern.McpSchema.Resource;
import io.modelcontextprotocol.modern.SkillsSchema.GetSkillRequest;
import io.modelcontextprotocol.modern.SkillsSchema.GetSkillResult;
import io.modelcontextprotocol.modern.SkillsSchema.ListSkillsResult;
import io.modelcontextprotocol.modern.SkillsSchema.ReadResourceDirectoryRequest;
import io.modelcontextprotocol.modern.SkillsSchema.ReadResourceDirectoryResult;
import io.modelcontextprotocol.modern.SkillsSchema.Skill;
import io.modelcontextprotocol.modern.SkillsSchema.SkillResource;
import io.modelcontextprotocol.modern.SkillsSchema.SkillResources;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import static io.modelcontextprotocol.modern.SkillsTestFixtures.file;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.skill;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.utf8;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.warnings;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatException;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * Serialization and rule tests for {@link SkillsSchema} and {@link SkillUris} (SEP-2640).
 * They live in {@code mcp-test} because they need a JSON mapper, which {@code mcp-core}
 * does not have.
 *
 * @author Tarun Agarwal
 * @author Alexandros Pappas
 */
class SkillsSchemaTests {

	private static final McpJsonMapper JSON = McpJsonDefaults.getMapper();

	private static final String ROOT = "skill://acme/billing/refunds/";

	private static final String SKILL_URI = ROOT + "SKILL.md";

	private static final String EMAIL_URI = ROOT + "examples/email.md";

	private static final String HELLO_DIGEST = "sha256:2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824";

	private static Map<String, Object> frontmatter(String name) {
		return Map.of("name", name, "description", "Process customer refund requests");
	}

	private static Skill validSkill() {
		return Skill
			.builder(SKILL_URI, frontmatter("refunds"),
					SkillResources.files(List.of(file(SKILL_URI, "# Refunds"), file(EMAIL_URI, "Dear customer"))))
			.build();
	}

	/**
	 * The skill {@code refunds}, unchecked, with SKILL.md and the files at {@code uris}.
	 */
	private static Skill refundsListing(String... uris) {
		List<SkillResource> entries = new ArrayList<>(List.of(file(SKILL_URI, "# Refunds")));
		Arrays.stream(uris).forEach(uri -> entries.add(file(uri, "x")));
		return skill(SKILL_URI, frontmatter("refunds"), SkillResources.files(entries));
	}

	/** A dynamic skill with the given URI and the frontmatter name. */
	private static Skill dynamicAt(String uri, String name) {
		return skill(uri, frontmatter(name), SkillResources.dynamic());
	}

	private static Skill namedDynamic(String name) {
		return dynamicAt("skill://acme/" + name + "/SKILL.md", name);
	}

	private record Parsed<T>(T value, List<String> warnings) {
	}

	private static <T> Parsed<T> parse(String json, Class<T> type) {
		Object[] holder = new Object[1];
		List<String> warnings = warnings(SkillsSchema.class, () -> holder[0] = JSON.readValue(json, type));
		return new Parsed<>(type.cast(holder[0]), warnings);
	}

	// ---------------------------
	// SkillResource: digest, size
	// ---------------------------

	// SEP-2640, Skill Entries, Integrity and Verification
	@Test
	void ofComputesTheSha256AndTheSizeOfTheRawBytes() {
		byte[] accent = utf8("é");

		assertThat(SkillResource.of("u", utf8("hello"))).isEqualTo(new SkillResource("u", HELLO_DIGEST, 5L));
		// the examples of the specification
		assertThat(SkillResource.of("u", utf8("# Invoice\n\nCustomer:\nAmount:\n"))).isEqualTo(
				new SkillResource("u", "sha256:61f4ea6d2c75fde1b4977219e7e3107d491c3c26aefb6686e84d6281c088d9ee", 29L));
		assertThat(SkillResource.of("u", utf8("# Credit note\n\nInvoice:\nCredit amount:\n"))).isEqualTo(
				new SkillResource("u", "sha256:766bffa8d4908ce897e1727ca22e4bf0fa796620b35218ce2132a124545626f1", 39L));
		// bytes, not characters
		assertThat(SkillResource.of("u", accent)).isEqualTo(new SkillResource("u", SkillResource.digest(accent), 2L));
		assertThat(SkillResource.of("u", new byte[] { 0, (byte) 0xFF }).digest()).matches("sha256:[0-9a-f]{64}");
	}

	record Match(SkillResource resource, byte[] content, boolean matches) {
	}

	private static Named<Match> match(String name, SkillResource resource, byte[] content, boolean matches) {
		return Named.of(name, new Match(resource, content, matches));
	}

	static Stream<Named<Match>> matches() {
		SkillResource hello = SkillResource.of("u", utf8("hello"));
		SkillResource accent = SkillResource.of("u", utf8("é"));
		SkillResource binary = SkillResource.of("u", new byte[] { 0, (byte) 0xFF });
		return Stream.of(match("the exact content", hello, utf8("hello"), true),
				match("one byte changed", hello, utf8("hellp"), false),
				match("one byte more", hello, utf8("hello!"), false), match("no content", hello, new byte[0], false),
				// the digest is right for "hello" but the size says otherwise
				match("a wrong size and the right digest", new SkillResource("u", HELLO_DIGEST, 6L), utf8("hello"),
						false),
				match("the exact bytes of a character", accent, utf8("é"), true),
				match("the same character in another encoding", accent, "é".getBytes(StandardCharsets.ISO_8859_1),
						false),
				match("the exact binary content", binary, new byte[] { 0, (byte) 0xFF }, true),
				match("another binary content", binary, new byte[] { 0, (byte) 0xFE }, false));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("matches")
	void matchesChecksTheSizeAndTheDigestOfTheBytes(Match match) {
		assertThat(match.resource().matches(match.content())).isEqualTo(match.matches());
	}

	// ---------------------------
	// SkillResources: array or "dynamic"
	// ---------------------------

	@Test
	void resourcesAreAnImmutableCopyOfTheirEntries() {
		List<SkillResource> entries = new ArrayList<>(List.of(file(SKILL_URI, "# Refunds")));
		SkillResources.Files files = (SkillResources.Files) SkillResources.files(entries);

		entries.clear();

		assertThat(files.entries()).hasSize(1);
		assertThatException().isThrownBy(() -> files.entries().clear());
	}

	@Test
	void invalidCanOnlyBeCreatedByParsing() {
		assertThat(Modifier.isFinal(SkillResources.Invalid.class.getModifiers())).isTrue();
		assertThat(SkillResources.Invalid.class.getDeclaredConstructors())
			.noneMatch(constructor -> Modifier.isPublic(constructor.getModifiers()));
	}

	// SEP-2640, Resources
	static Stream<Named<String>> malformedResources() {
		return Stream.of(Named.of("object", "{}"), Named.of("number", "7"), Named.of("fraction", "1.5"),
				Named.of("boolean", "true"), Named.of("unknown string", "\"static\""), Named.of("null entry", "[null]"),
				Named.of("null entry after a good one",
						"[{\"uri\":\"skill://bad/SKILL.md\",\"digest\":\"d\",\"size\":1},null]"),
				Named.of("number entry", "[1]"), Named.of("string entry", "[\"x\"]"), Named.of("array entry", "[[]]"),
				Named.of("uri not a string", "[{\"uri\":7,\"digest\":\"d\",\"size\":1}]"),
				Named.of("digest not a string", "[{\"uri\":\"u\",\"digest\":{},\"size\":1}]"),
				Named.of("size not a number", "[{\"uri\":\"u\",\"digest\":\"d\",\"size\":\"big\"}]"),
				Named.of("size not an integer", "[{\"uri\":\"u\",\"digest\":\"d\",\"size\":1.5}]"),
				// what a peer sent is neither echoed in the problem nor in the warning
				Named.of("a hostile string", "\"line1\\nFORGED WARN\""),
				Named.of("a hostile entry", "[\"line1\\nFORGED WARN\"]"),
				Named.of("a hostile uri", "[{\"uri\":\"line1\\nFORGED WARN\",\"digest\":{},\"size\":1}]"));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("malformedResources")
	void malformedResourcesInvalidateOnlyTheirSkillWithoutEchoingThePeer(String resources) {
		String json = """
				{"skills":[
				 {"uri":"skill://good/SKILL.md","frontmatter":{"name":"good","description":"d"},"resources":"dynamic"},
				 {"uri":"skill://bad/SKILL.md","frontmatter":{"name":"bad","description":"d"},"resources":%s}],
				 "ttlMs":0,"cacheScope":"private"}""".formatted(resources);

		Parsed<ListSkillsResult> list = parse(json, ListSkillsResult.class);

		List<Skill> skills = list.value().skills();
		assertThat(skills).hasSize(2);
		assertThat(skills.get(0).violations()).isEmpty();
		assertThat(skills.get(1).violations()).singleElement().asString().startsWith("resources");
		SkillResources.Invalid invalid = (SkillResources.Invalid) skills.get(1).resources();
		assertThat(invalid.problem()).startsWith("expected an array")
			.contains("\"dynamic\"")
			.doesNotContain("static", "FORGED", "\n");
		assertThat(list.warnings()).singleElement()
			.isEqualTo("SkillResources: " + invalid.problem() + "; the skill is invalid");
	}

	@Test
	void anInvalidManifestIsWrittenAsAnEmptyArrayWhichIsInvalidToo() throws Exception {
		Skill skill = skill(SKILL_URI, frontmatter("refunds"), JSON.readValue("7", SkillResources.class));

		String json = JSON.writeValueAsString(skill);

		assertThat(json).contains("\"resources\":[]");
		assertThat(JSON.readValue(json, Skill.class).violations()).isNotEmpty();
	}

	@Test
	void entriesWithMissingFieldsAreAManifestWithDefaultsAndOneWarning() {
		Parsed<SkillResources> parsed = parse("[{\"uri\":\"u\"}]", SkillResources.class);

		assertThat(parsed.value()).isEqualTo(SkillResources.files(List.of(new SkillResource("u", "", 0L))));
		assertThat(parsed.warnings()).singleElement().asString().contains("digest", "size");
	}

	// ---------------------------
	// Wire shape: round trips, defaults, unknown fields
	// ---------------------------

	/**
	 * A value, what the JSON it is written as must contain and must not contain, and the
	 * type that reads it back. The value is a Supplier, so that building it is part of
	 * the test of its row and not of the table.
	 */
	record Wire(Class<?> type, Supplier<?> value, List<String> contains, List<String> absent) {
	}

	private static Named<Wire> wire(String name, Class<?> type, Supplier<?> value, List<String> contains,
			String... absent) {
		return Named.of(name, new Wire(type, value, contains, List.of(absent)));
	}

	static Stream<Named<Wire>> wires() {
		Skill skill = skill(SKILL_URI, Map.of("name", "refunds", "description", "d", "license", "Apache-2.0"),
				SkillResources.files(List.of(file(SKILL_URI, "# Refunds"))));
		Skill withMeta = new Skill(skill.uri(), skill.frontmatter(), skill.resources(),
				Map.of("io.modelcontextprotocol.skills/origin", "docs"));
		Resource child = Resource.builder("skill://s/templates/a.md", "a.md").mimeType("text/markdown").build();
		// SEP-2640, Skill Entries, Getting a Skill, Reading Directories
		return Stream.of(
				wire("files", SkillResources.class, () -> SkillResources.files(List.of(file(SKILL_URI, "# Refunds"))),
						List.of("[{\"uri\":\"" + SKILL_URI + "\"", "\"size\":9")),
				wire("dynamic", SkillResources.class, SkillResources::dynamic, List.of("\"dynamic\"")),
				wire("a skill with meta", Skill.class, () -> withMeta,
						List.of("\"uri\"", "\"frontmatter\"", "\"resources\"", "\"_meta\""), "\"violations\""),
				wire("a skill without meta", Skill.class, SkillsSchemaTests::validSkill, List.of(), "_meta",
						"\"violations\""),
				wire("a list with cursor and cache hints", ListSkillsResult.class,
						() -> ListSkillsResult.builder(List.of(validSkill()))
							.nextCursor("page-2")
							.ttlMs(300000)
							.cacheScope(CacheScope.PUBLIC)
							.meta(Map.of("k", "v"))
							.build(),
						List.of("\"nextCursor\":\"page-2\"", "\"ttlMs\":300000", "\"cacheScope\":\"public\"")),
				wire("an empty list", ListSkillsResult.class, () -> ListSkillsResult.builder(List.of()).build(),
						List.of("\"resultType\":\"complete\""), "nextCursor", "_meta"),
				wire("a skill result", GetSkillResult.class,
						() -> GetSkillResult.builder(validSkill()).ttlMs(1000).cacheScope(CacheScope.PUBLIC).build(),
						List.of("\"skill\":{", "\"resultType\":\"complete\"")),
				wire("a get request", GetSkillRequest.class, () -> new GetSkillRequest(SKILL_URI, Map.of("k", "v")),
						List.of("\"uri\":\"" + SKILL_URI + "\"", "\"_meta\"")),
				wire("a get request without meta", GetSkillRequest.class, () -> new GetSkillRequest(SKILL_URI, null),
						List.of(), "_meta"),
				wire("a directory with cursor", ReadResourceDirectoryResult.class,
						() -> ReadResourceDirectoryResult.builder(List.of(child))
							.nextCursor("c2")
							.ttlMs(5)
							.cacheScope(CacheScope.PRIVATE)
							.build(),
						List.of("\"resources\":[{", "\"nextCursor\":\"c2\"")),
				wire("an empty directory", ReadResourceDirectoryResult.class,
						() -> ReadResourceDirectoryResult.builder(List.of()).build(),
						List.of("\"resources\":[]", "\"resultType\":\"complete\""), "nextCursor"),
				wire("a directory request", ReadResourceDirectoryRequest.class,
						() -> new ReadResourceDirectoryRequest("skill://s/templates", "c1", Map.of("k", "v")),
						List.of("\"cursor\":\"c1\"")),
				wire("a directory request with the uri only", ReadResourceDirectoryRequest.class,
						() -> new ReadResourceDirectoryRequest("skill://s", null, null),
						List.of("{\"uri\":\"skill://s\"}")));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("wires")
	void everyTypeRoundTripsAndWritesOnlyWhatItHas(Wire wire) throws Exception {
		Object value = wire.value().get();
		String json = JSON.writeValueAsString(value);

		wire.contains().forEach(expected -> assertThat(json).contains(expected));
		wire.absent().forEach(unexpected -> assertThat(json).doesNotContain(unexpected));
		Parsed<?> read = parse(json, wire.type());
		assertThat(read.value()).isEqualTo(value);
		assertThat(read.warnings()).isEmpty();
	}

	// SEP-2640, Frontmatter
	@Test
	void skillPassesFrontmatterThroughVerbatim() throws Exception {
		Skill skill = JSON.readValue("""
				{"uri":"skill://git-workflow/SKILL.md",
				 "frontmatter":{"name":"git-workflow","description":"d","license":"MIT",
				   "metadata":{"author":"acme"},"allowed-tools":"Bash(git:*)","future":{"x":[1,2]}},
				 "resources":"dynamic"}""", Skill.class);

		assertThat(skill.frontmatter()).containsEntry("license", "MIT")
			.containsEntry("metadata", Map.of("author", "acme"))
			.containsEntry("allowed-tools", "Bash(git:*)")
			.containsEntry("future", Map.of("x", List.of(1, 2)));
		assertThat(skill.name()).isEqualTo("git-workflow");
		assertThat(skill.description()).isEqualTo("d");
		assertThat(skill.violations()).isEmpty();
	}

	@Test
	void skillCopiesItsFrontmatterAndReadsNameAndDescriptionOnlyAsStrings() {
		Map<String, Object> mutable = new HashMap<>(frontmatter("refunds"));
		Skill skill = skill(SKILL_URI, mutable, SkillResources.dynamic());

		mutable.put("name", "other");

		assertThat(skill.name()).isEqualTo("refunds");
		assertThatException().isThrownBy(() -> skill.frontmatter().put("x", "y"));
		Skill numeric = skill(SKILL_URI, Map.of("name", 1), SkillResources.dynamic());
		assertThat(numeric.name()).isNull();
		assertThat(numeric.description()).isNull();
	}

	record EmptyObject(Class<?> type, Object expected, String... warned) {
	}

	private static Named<EmptyObject> empty(Class<?> type, Object expected, String... warned) {
		return Named.of(type.getSimpleName(), new EmptyObject(type, expected, warned));
	}

	// SEP-2640, Resources, Listing Skills: a missing field has a default, and one WARN
	// per object
	static Stream<Named<EmptyObject>> emptyObjects() {
		Skill empty = new Skill("", Map.of(), SkillResources.files(List.of()), null);
		return Stream.of(empty(Skill.class, empty, "uri", "frontmatter", "resources"),
				empty(ListSkillsResult.class, new ListSkillsResult(List.of(), null, 0L, CacheScope.PRIVATE, null, null),
						"missing required fields"),
				empty(GetSkillResult.class, new GetSkillResult(empty, 0L, CacheScope.PRIVATE, null, null),
						"missing required fields"),
				empty(ReadResourceDirectoryResult.class,
						new ReadResourceDirectoryResult(List.of(), null, 0L, CacheScope.PRIVATE, null, null),
						"missing required fields"));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("emptyObjects")
	void anEmptyObjectDeserializesToItsDefaultsWithOneWarning(EmptyObject empty) {
		Parsed<?> parsed = parse("{}", empty.type());

		assertThat(parsed.value()).isEqualTo(empty.expected());
		assertThat(parsed.warnings()).singleElement().asString().contains(empty.warned());
	}

	@Test
	void aSkillThatIsMissingFromAResultIsAnInvalidPlaceholder() {
		assertThat(parse("{}", GetSkillResult.class).value().skill().violations()).isNotEmpty();
		assertThat(parse("{}", Skill.class).value().violations()).isNotEmpty();
	}

	record MissingField(Class<?> type, String json, Function<Object, Object> accessor, Object expected) {
	}

	private static <T> Named<MissingField> missing(String field, Class<T> type, String json,
			Function<T, Object> accessor, Object expected) {
		@SuppressWarnings("unchecked")
		Function<Object, Object> untyped = value -> accessor.apply((T) value);
		return Named.of(field, new MissingField(type, json, untyped, expected));
	}

	static Stream<Named<MissingField>> missingRequiredFields() {
		String getResult = "{\"skill\":{\"uri\":\"u\",\"frontmatter\":{},\"resources\":\"dynamic\"}}";
		return Stream.of(
				missing("SkillResource.uri", SkillResource.class, "{\"digest\":\"d\",\"size\":1}", SkillResource::uri,
						""),
				missing("SkillResource.digest", SkillResource.class, "{\"uri\":\"u\",\"size\":1}",
						SkillResource::digest, ""),
				missing("SkillResource.size", SkillResource.class, "{\"uri\":\"u\",\"digest\":\"d\"}",
						SkillResource::size, 0L),
				missing("Skill.uri", Skill.class, "{\"frontmatter\":{},\"resources\":\"dynamic\"}", Skill::uri, ""),
				missing("Skill.frontmatter", Skill.class, "{\"uri\":\"u\",\"resources\":\"dynamic\"}",
						Skill::frontmatter, Map.of()),
				missing("Skill.resources", Skill.class, "{\"uri\":\"u\",\"frontmatter\":{}}", Skill::resources,
						SkillResources.files(List.of())),
				missing("ListSkillsResult.skills", ListSkillsResult.class, "{\"ttlMs\":0,\"cacheScope\":\"private\"}",
						ListSkillsResult::skills, List.of()),
				missing("ListSkillsResult.ttlMs", ListSkillsResult.class, "{\"skills\":[],\"cacheScope\":\"public\"}",
						ListSkillsResult::ttlMs, 0L),
				missing("ListSkillsResult.cacheScope", ListSkillsResult.class, "{\"skills\":[],\"ttlMs\":1}",
						ListSkillsResult::cacheScope, CacheScope.PRIVATE),
				missing("GetSkillResult.skill", GetSkillResult.class, "{\"ttlMs\":0,\"cacheScope\":\"private\"}",
						GetSkillResult::skill, new Skill("", Map.of(), SkillResources.files(List.of()), null)),
				missing("GetSkillResult.ttlMs", GetSkillResult.class, getResult, GetSkillResult::ttlMs, 0L),
				missing("GetSkillResult.cacheScope", GetSkillResult.class, getResult, GetSkillResult::cacheScope,
						CacheScope.PRIVATE),
				missing("ReadResourceDirectoryResult.resources", ReadResourceDirectoryResult.class,
						"{\"ttlMs\":0,\"cacheScope\":\"private\"}", ReadResourceDirectoryResult::resources, List.of()),
				missing("ReadResourceDirectoryResult.ttlMs", ReadResourceDirectoryResult.class,
						"{\"resources\":[],\"cacheScope\":\"public\"}", ReadResourceDirectoryResult::ttlMs, 0L),
				missing("ReadResourceDirectoryResult.cacheScope", ReadResourceDirectoryResult.class,
						"{\"resources\":[],\"ttlMs\":1}", ReadResourceDirectoryResult::cacheScope, CacheScope.PRIVATE));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("missingRequiredFields")
	void aMissingRequiredFieldDeserializesToItsDefaultWithOneWarning(MissingField field) {
		Parsed<?> parsed = parse(field.json(), field.type());

		assertThat(field.accessor().apply(parsed.value())).isEqualTo(field.expected());
		assertThat(parsed.warnings()).singleElement().asString().contains("missing required fields");
	}

	private static Named<Map.Entry<Class<?>, String>> valid(Class<?> type, String json) {
		return Named.of(type.getSimpleName(), Map.entry(type, json));
	}

	static Stream<Named<Map.Entry<Class<?>, String>>> minimalValidJson() {
		return Stream.of(valid(SkillResource.class, "{\"uri\":\"u\",\"digest\":\"d\",\"size\":1}"),
				valid(Skill.class, "{\"uri\":\"u\",\"frontmatter\":{},\"resources\":\"dynamic\"}"),
				valid(ListSkillsResult.class, "{\"skills\":[],\"ttlMs\":0,\"cacheScope\":\"private\"}"),
				valid(GetSkillResult.class,
						"{\"skill\":{\"uri\":\"u\",\"frontmatter\":{},\"resources\":\"dynamic\"},\"ttlMs\":0,\"cacheScope\":\"private\"}"),
				valid(GetSkillRequest.class, "{\"uri\":\"u\"}"),
				valid(ReadResourceDirectoryRequest.class, "{\"uri\":\"u\"}"),
				valid(ReadResourceDirectoryResult.class, "{\"resources\":[],\"ttlMs\":0,\"cacheScope\":\"private\"}"));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("minimalValidJson")
	void anUnknownFieldIsIgnored(Map.Entry<Class<?>, String> json) throws Exception {
		String withUnknown = json.getValue().replaceFirst("\\}$", ",\"futureField\":42}");

		assertThat(JSON.readValue(withUnknown, json.getKey()))
			.isEqualTo(JSON.readValue(json.getValue(), json.getKey()));
	}

	@Test
	void anUnknownFieldInsideAManifestEntryDoesNotInvalidateTheSkill() throws Exception {
		Skill skill = JSON.readValue("""
				{"uri":"skill://a/SKILL.md","extra":1,"frontmatter":{"name":"a","description":"d"},
				 "resources":[{"uri":"skill://a/SKILL.md","digest":"%s","size":5,"extra":true}]}"""
			.formatted(HELLO_DIGEST), Skill.class);

		assertThat(skill.violations()).isEmpty();
	}

	@Test
	void aRequestWithoutItsIdentifierFailsDeserialization() {
		assertThatException().isThrownBy(() -> JSON.readValue("{}", GetSkillRequest.class));
		assertThatException()
			.isThrownBy(() -> JSON.readValue("{\"cursor\":\"c\"}", ReadResourceDirectoryRequest.class));
	}

	// SEP-2640, Listing Skills
	@Test
	void specExamplesOfAListAndADirectoryDeserialize() throws Exception {
		ListSkillsResult list = JSON.readValue("""
				{"resultType":"complete","ttlMs":300000,"cacheScope":"public","skills":[
				 {"uri":"skill://git-workflow/SKILL.md",
				  "frontmatter":{"name":"git-workflow","description":"d"},
				  "resources":[{"uri":"skill://git-workflow/SKILL.md",
				    "digest":"sha256:b95a384300adeea2d902f7d19cd7c04b378ef58e09759107b9c7db4dcacbaa25","size":190}]},
				 {"uri":"skill://broken/SKILL.md",
				  "frontmatter":{"name":"other","description":"d"},
				  "resources":[{"uri":"skill://broken/SKILL.md","digest":"nope","size":1}]},
				 {"uri":"skill://a/SKILL.md","frontmatter":{"name":"a","description":"d"},"resources":[{}]},
				 {"uri":"skill://b/SKILL.md","frontmatter":{"name":"b","description":"d"},"resources":"dynamic"}]}""",
				ListSkillsResult.class);
		ReadResourceDirectoryResult directory = JSON.readValue("""
				{"resultType":"complete","resources":[
				 {"uri":"skill://pdf-processing/templates/invoice.md","name":"invoice.md","mimeType":"text/markdown"},
				 {"uri":"skill://pdf-processing/templates/regional","name":"regional","mimeType":"inode/directory"}],
				 "ttlMs":300000,"cacheScope":"public"}""", ReadResourceDirectoryResult.class);

		assertThat(list.skills()).extracting(skill -> skill.violations().isEmpty())
			.containsExactly(true, false, false, true);
		assertThat(directory.resources()).extracting(Resource::name).containsExactly("invoice.md", "regional");
		assertThat(directory.resources().get(1).mimeType()).isEqualTo(SkillsSchema.DIRECTORY_MIME_TYPE);
		assertThat(directory.ttlMs()).isEqualTo(300000L);
		assertThat(directory.cacheScope()).isEqualTo(CacheScope.PUBLIC);
	}

	// ---------------------------
	// Skill.violations(): SEP-2640 rules
	// ---------------------------

	record Violation(Skill skill, String... fragments) {
	}

	private static Named<Violation> violation(String name, Skill skill, String... fragments) {
		return Named.of(name, new Violation(skill, fragments));
	}

	static Stream<Named<Violation>> violations() {
		List<Named<Violation>> rows = new ArrayList<>();
		// SEP-2640, Skill Format, Resources: SKILL.md is listed
		rows.add(violation("SKILL.md missing from the manifest",
				skill(SKILL_URI, frontmatter("refunds"), SkillResources.files(List.of(file(EMAIL_URI, "x")))),
				"SKILL.md", "resources"));
		rows.add(violation("empty manifest", skill(SKILL_URI, frontmatter("refunds"), SkillResources.files(List.of())),
				"SKILL.md"));
		rows.add(violation("a uri that does not end in SKILL.md",
				dynamicAt("skill://acme/billing/refunds/README.md", "refunds"), "SKILL.md"));
		// SEP-2640, Resource Mapping, Frontmatter
		rows.add(violation("name differs from the last segment",
				skill(SKILL_URI, frontmatter("returns"), SkillResources.files(List.of(file(SKILL_URI, "# Refunds")))),
				"returns", "refunds"));
		// The authority is the last segment of a one-segment skill path, and the spec has
		// the name equal that segment, not a case-folded form of it: the name is
		// recoverable from the URI alone.
		rows.add(violation("name differs in case from the authority that is the last segment",
				dynamicAt("skill://Refunds/SKILL.md", "refunds"), "'refunds' must equal", "'Refunds'"));
		rows.add(violation("name differs from an authority that is spelled with an escape",
				dynamicAt("skill://%52efunds/SKILL.md", "refunds"), "'refunds' must equal", "'Refunds'"));
		rows.add(violation("name of an opaque root",
				skill("urn:skills:x/SKILL.md", frontmatter("skills-x"),
						SkillResources.files(List.of(file("urn:skills:x/SKILL.md", "# X")))),
				"must equal the last segment"));
		rows.add(violation("name of a nested opaque root",
				skill("urn:skills:team/x/SKILL.md", frontmatter("team"),
						SkillResources.files(List.of(file("urn:skills:team/x/SKILL.md", "# X")))),
				"must equal the last segment"));
		// SEP-2640, Resource Mapping: the Agent Skills naming rules
		for (String name : List.of("Refunds", "-refunds", "refunds-", "re--funds", "re funds", "re_funds",
				"a".repeat(65), "überprüfung", "café", "ｒefunds", "refunds٣", "返金")) {
			rows.add(violation("invalid name " + name, namedDynamic(name), "name"));
		}
		// SEP-2640, Skill Format, Skill Entries
		Map<String, Object> noDescription = Map.of("name", "refunds");
		rows.add(violation("no name", skill(SKILL_URI, Map.of("description", "d"), SkillResources.dynamic()), "name"));
		rows.add(violation("a numeric name",
				skill(SKILL_URI, Map.of("name", 7, "description", "d"), SkillResources.dynamic()), "name"));
		rows.add(violation("no description", skill(SKILL_URI, noDescription, SkillResources.dynamic()), "description"));
		rows.add(violation("an empty description",
				skill(SKILL_URI, Map.of("name", "refunds", "description", ""), SkillResources.dynamic()),
				"description"));
		rows.add(violation("a description of 1025 characters",
				skill(SKILL_URI, Map.of("name", "refunds", "description", "d".repeat(1025)), SkillResources.dynamic()),
				"description"));
		// the limit counts code points: U+1F600 is one code point and two UTF-16 units
		rows.add(violation("a description of 1025 code points", skill(SKILL_URI,
				Map.of("name", "refunds", "description", "\uD83D\uDE00".repeat(1025)), SkillResources.dynamic()),
				"frontmatter.description"));
		// SEP-2640, Skill Entries: sha256: and 64 lowercase hex digits
		for (String digest : List.of("", "md5:abc", "sha256:ABCDEF", HELLO_DIGEST.toUpperCase(),
				HELLO_DIGEST.substring(0, HELLO_DIGEST.length() - 1), HELLO_DIGEST + "0",
				HELLO_DIGEST.replace("sha256:", "SHA256:"), HELLO_DIGEST.substring("sha256:".length()),
				"sha256:" + HELLO_DIGEST.substring("sha256:".length()).toUpperCase(),
				HELLO_DIGEST.substring(0, HELLO_DIGEST.length() - 1) + "A")) {
			rows.add(
					violation("bad digest '" + digest + "'",
							skill(SKILL_URI, frontmatter("refunds"),
									SkillResources.files(List.of(new SkillResource(SKILL_URI, digest, 5L)))),
							"digest"));
		}
		rows.add(
				violation("negative size",
						skill(SKILL_URI, frontmatter("refunds"),
								SkillResources.files(List.of(new SkillResource(SKILL_URI, HELLO_DIGEST, -1L)))),
						"size"));
		// SEP-2640, Resources: each entry is SKILL.md or within the skill directory
		for (String outside : List.of(ROOT.replace("refunds", "other") + "x.md",
				ROOT.replace("refunds", "refunds-extra") + "x.md", "skill://acme/billing/refunds", ROOT,
				"file:///etc/passwd", ROOT + "../other/x.md", ROOT + "./x.md", ROOT + "/x.md")) {
			rows.add(violation("outside the root: " + outside, refundsListing(outside), outside));
		}
		// SEP-2640, Resources: each file once, by the canonical key of its uri
		rows.add(violation("a duplicate manifest uri", refundsListing(EMAIL_URI, EMAIL_URI), "duplicate", EMAIL_URI));
		rows.add(violation("escape variants of one file",
				skill(SKILL_URI, frontmatter("refunds"),
						SkillResources.files(List.of(file("SKILL://ACME/billing/refunds/%53KILL.md", "# Refunds"),
								file(ROOT + "x%7e.md", "a"), file(ROOT + "x~.md", "b"),
								file("skill://Acme/billing/refunds/examples/email.md", "c")))),
				"duplicate"));
		return rows.stream();
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("violations")
	void violationsReportTheRuleThatIsBroken(Violation violation) {
		List<String> violations = violation.skill().violations();

		assertThat(violations).singleElement().asString().contains(violation.fragments());
		// the builder refuses it and lists the violations
		assertThatIllegalArgumentException()
			.isThrownBy(() -> Skill
				.builder(violation.skill().uri(), violation.skill().frontmatter(), violation.skill().resources())
				.build())
			.withMessageContaining(violation.skill().uri())
			.withMessageContaining(String.join("; ", violations));
	}

	@Test
	void violationsListEveryProblem() {
		Skill skill = skill("skill://acme/billing/refunds/README.md", Map.of(),
				SkillResources.files(List.of(new SkillResource("x", "bad", 1L), new SkillResource("x", "bad", 1L))));

		assertThat(skill.violations()).hasSizeGreaterThan(4);
		assertThat(dynamicAt("skill://acme//SKILL.md", "").violations()).anyMatch(v -> v.contains("name"))
			.anyMatch(v -> v.contains("empty segment"));
		assertThat(refundsListing("skill://acme/billing/%72efunds-extra/x.md", "skill://acme/billing/refunds%2Fx.md")
			.violations()).hasSize(2).allSatisfy(violation -> assertThat(violation).contains("not a file within"));
	}

	static Stream<String> unsafeEntryUris() {
		return Stream.of(ROOT + "../other/x.md", ROOT + "a/../../other/x.md", ROOT + "./x.md", ROOT + "x/.",
				ROOT + "x/..", ROOT + "%2e%2e/x.md", ROOT + "%2E%2E/x.md", ROOT + ".%2e/x.md", ROOT + "%2e./x.md",
				ROOT + "%2e/x.md", ROOT + "a/%2e%2E/%2e%2E/x.md", ROOT + "x.md?y=1", ROOT + "x.md#top",
				ROOT + "a\\b.md", ROOT + "..\\..\\x.md",
				// an escaped separator or NUL, in either case of hex: a host that decodes
				// once is out of the root
				ROOT + "x%2Fy.md", ROOT + "..%2F..%2Fx.md", ROOT + "x%2fy.md", ROOT + "x%5Cy.md", ROOT + "x%5cy.md",
				ROOT + "..%5C..%5Cx.md", ROOT + "x%00.md", ROOT + "%00");
	}

	@ParameterizedTest
	@MethodSource("unsafeEntryUris")
	void violationsReportAnEntryThatCouldEscapeTheSkillRoot(String unsafe) {
		assertThat(refundsListing(unsafe).violations()).isNotEmpty();
	}

	static Stream<String> unsafeSkillUris() {
		return Stream.of("skill://a/../../etc/b/SKILL.md", "skill://a/%2e%2e/%2e%2e/b/SKILL.md",
				"skill://a/%2E%2E/b/SKILL.md", "skill://a/./b/SKILL.md", "skill://b?x#y/b/SKILL.md",
				"skill://a/b?q/b/SKILL.md", "skill://a/b#f/b/SKILL.md", "skill://acme/a\\b/refunds/SKILL.md",
				"skill://a/../b/SKILL.md", "skill:///etc/cron.d/a/SKILL.md", "skill://x//a/SKILL.md",
				"skill:///a/SKILL.md", "skill://x/a//SKILL.md", "file:///srv//skills/a/SKILL.md",
				"file:///srv/skills//a/SKILL.md", "skill://a/x/..%2F..%2Fy/SKILL.md", "skill://a/x%2fy/SKILL.md",
				"skill://a/x%5Cy/SKILL.md", "skill://a/x%00y/SKILL.md",
				// another scheme needs the // before a path: file:/srv is not file:///srv
				"file:/srv/skills/a/SKILL.md",
				// the skill scheme needs an authority
				"skill:x/SKILL.md", "skill:/x/SKILL.md", "skill:a:b/SKILL.md", "SKILL:x/SKILL.md",
				// no root identifier, or one that is a way out of the root
				"urn:/x/SKILL.md", "urn:../x/SKILL.md", "urn:./x/SKILL.md", "urn:.%2e/x/SKILL.md", "urn:a?b/x/SKILL.md",
				"urn:a#b/x/SKILL.md", "urn:a\\b/x/SKILL.md",
				// the path after an identifier follows the rules of a path
				"urn:a:b//x/SKILL.md", "urn:a:b/../x/SKILL.md", "urn:a:b/./x/SKILL.md");
	}

	// SEP-2640, Resource Mapping
	@ParameterizedTest
	@MethodSource("unsafeSkillUris")
	void violationsReportASkillUriThatCouldEscapeItsRoot(String uri) {
		String root = uri.substring(0, uri.length() - "/SKILL.md".length());
		// the name equals the last segment, so that only the URI rules can object
		String name = lastSegmentOf(root);
		Skill skill = skill(uri, frontmatter(name),
				SkillResources.files(List.of(file(uri, "# B"), file(uri.replace("/SKILL.md", "/x"), "x"))));

		assertThat(skill.violations()).as(uri).anyMatch(violation -> violation.startsWith("uri must not"));
	}

	@Test
	void aPathWithOneSlashAfterAnotherSchemeIsRefusedAndTheMessageNamesTheCause() {
		Skill skill = dynamicAt("file:/srv/skills/a/SKILL.md", "a");

		assertThat(skill.violations()).singleElement()
			.asString()
			.startsWith("uri must not")
			.contains("'//'", "file:///srv/a", "not file:/srv/a");
		assertThat(ReadResourceDirectoryResult.builder(List.of()).build().violations("file:/srv/skills/a"))
			.singleElement()
			.asString()
			.contains("'//'", "file:///srv/a");
	}

	/**
	 * The name a root must have: its last segment, or after the last ':' without a path.
	 */
	private static String lastSegmentOf(String root) {
		return root.contains("/") ? root.substring(root.lastIndexOf('/') + 1)
				: root.substring(root.lastIndexOf(':') + 1);
	}

	private static Named<Skill> accepted(String name, Skill skill) {
		return Named.of(name, skill);
	}

	static Stream<Named<Skill>> validSkills() {
		List<Named<Skill>> rows = new ArrayList<>();
		rows.add(accepted("a manifest", validSkill()));
		rows.add(accepted("a dynamic skill", namedDynamic("refunds")));
		// the case of the scheme and of a prefix authority is not the name's; an escaped
		// unreserved letter is the letter (RFC 3986, 6.2.2.2)
		rows.add(accepted("the case of the scheme and of a prefix authority",
				dynamicAt("SKILL://Acme/refunds/SKILL.md", "refunds")));
		rows.add(accepted("an escaped letter in the last segment",
				dynamicAt("skill://acme/%72efunds/SKILL.md", "refunds")));
		rows.add(accepted("an escaped letter in an authority that is the last segment",
				dynamicAt("skill://%72efunds/SKILL.md", "refunds")));
		rows.add(accepted("the case of scheme and authority",
				skill(SKILL_URI, frontmatter("refunds"), SkillResources.files(List.of(file(SKILL_URI, "# Refunds"),
						file("SKILL://ACME/billing/refunds/examples/email.md", "x"))))));
		// SEP-2640, Resource Mapping, Listing Skills
		rows.add(accepted("a scheme other than skill",
				skill("file:///srv/skills/a/SKILL.md", frontmatter("a"),
						SkillResources.files(List.of(file("file:///srv/skills/a/SKILL.md", "# A"),
								file("file:///srv/skills/a/references/r.md", "x"))))));
		rows.add(accepted("an http root", skill("https://example.com/skills/x/SKILL.md", frontmatter("x"),
				SkillResources.files(List.of(file("https://example.com/skills/x/SKILL.md", "# X"))))));
		// an empty file is a file: its size is 0, which is not negative
		rows.add(accepted("an empty file", skill(SKILL_URI, frontmatter("refunds"), SkillResources
			.files(List.of(file(SKILL_URI, "# Refunds"), SkillResource.of(ROOT + "empty.txt", new byte[0]))))));
		// SEP-2640, Resource Mapping
		String escaped = "skill://acme/a%20b/refunds/";
		rows.add(accepted("percent-encoding that is no traversal",
				skill(escaped + "SKILL.md", frontmatter("refunds"),
						SkillResources.files(List.of(file(escaped + "SKILL.md", "# Refunds"),
								file(escaped + "r%C3%A9sum%C3%A9.md", "x"), file(escaped + "..x", "x"),
								file(escaped + "a.b/c", "x"),
								// %25 is a percent sign, so %252F and %2500 are not
								// escapes of a separator or NUL
								file(escaped + "x%252Fy.md", "x"), file(escaped + "x%2500.md", "x"))))));
		// SEP-2640, Skill Format, Nested Skills: nested files and nested skills
		rows.add(
				accepted("nested files and skills", refundsListing(ROOT + "nested/deep/SKILL.md", ROOT + "a/b/c.bin")));
		// SEP-2640, Resource Mapping
		for (String name : List.of("a", "refunds", "pdf-processing", "v2", "a-b-c-3", "a".repeat(64))) {
			rows.add(accepted("name " + name, namedDynamic(name)));
		}
		rows.add(accepted("a description of 1024 code points", skill(SKILL_URI,
				Map.of("name", "refunds", "description", "\uD83D\uDE00".repeat(1024)), SkillResources.dynamic())));
		// SEP-2640, Limits: the limits are SHOULD for servers, and not enforced
		List<SkillResource> many = new ArrayList<>(List.of(file(SKILL_URI, "# Refunds")));
		for (int i = 0; i < 600; i++) {
			many.add(new SkillResource(ROOT + "f" + i + ".md", HELLO_DIGEST, 1L << 40));
		}
		rows.add(accepted("more than 512 entries of 1 TiB",
				skill(SKILL_URI, frontmatter("refunds"), SkillResources.files(many))));
		return rows.stream();
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("validSkills")
	void validSkillsHaveNoViolations(Skill skill) {
		assertThat(skill.violations()).isEmpty();
	}

	static Stream<String> opaqueRoots() {
		return Stream.of("urn:skills:x", "urn:skills:team:x", "urn:acme:skills/x", "urn:acme:skills/a/b/x",
				"tag:acme.com,2026:skills/x", "mcp+skills:acme/x", "URN:Skills:x");
	}

	@ParameterizedTest
	@MethodSource("opaqueRoots")
	void aRootWithASchemeButNoAuthorityIsJudgedOnItsPathOnly(String root) {
		String uri = root + "/SKILL.md";
		Skill skill = skill(uri, frontmatter(lastSegmentOf(root)),
				SkillResources.files(List.of(file(uri, "# X"), file(root + "/references/a.md", "a"))));

		assertThat(skill.violations()).as(uri).isEmpty();
		assertThat(skill.contains(uri)).isTrue();
		assertThat(skill.contains(root + "/references/a.md")).isTrue();
		assertThat(skill.contains(root)).isFalse();
		assertThat(skill.contains("urn:skills:other/references/a.md")).isFalse();
		assertThat(skill.contains(root + "/../y.md")).isFalse();
	}

	// ---------------------------
	// Skill.contains
	// ---------------------------

	// SEP-2640, Relative References
	@ParameterizedTest
	@ValueSource(strings = { SKILL_URI, EMAIL_URI, "SKILL://ACME/billing/refunds/examples/%65mail.md",
			ROOT + "a/b/c.txt", ROOT + "not-in-the-manifest.md" })
	void containsAcceptsTheSkillFileAndFilesWithinItsRoot(String within) {
		assertThat(validSkill().contains(within)).isTrue();
	}

	@ParameterizedTest
	@ValueSource(strings = { "skill://acme/billing/other/x.md", "skill://acme/billing/refunds-extra/x.md",
			"skill://acme/billing/refunds", ROOT, "skill://other/SKILL.md", "file:///etc/passwd", "../x", "",
			ROOT + "../other/x.md", ROOT + "%2e%2e/other/x.md", ROOT + "/x.md", ROOT + "x.md?q", ROOT + "x%2Fy.md",
			ROOT + "..%2f..%2fy.md", ROOT + "a%00b" })
	void containsRefusesWhatIsOutsideItsRoot(String outside) {
		assertThat(validSkill().contains(outside)).isFalse();
	}

	// What a host that does what the javadoc says (checks contains() for every file it
	// reads) must not be open to: the skill's own root is part of the answer.
	@ParameterizedTest
	@ValueSource(strings = { "/SKILL.md", "file:///SKILL.md", "skill://a/../SKILL.md",
			"skill://a/%2e%2e/%2e%2e/SKILL.md", "skill:///SKILL.md", "skill://a//SKILL.md", "SKILL.md" })
	void containsIsFalseForASkillWhoseRootIsUnsafe(String unsafeSkillUri) {
		String root = unsafeSkillUri.substring(0, Math.max(0, unsafeSkillUri.length() - "/SKILL.md".length()));
		Skill skill = dynamicAt(unsafeSkillUri, "x");

		assertThat(skill.violations()).isNotEmpty();
		for (String file : List.of(unsafeSkillUri, root + "/x", root + "/etc/passwd", "/etc/passwd",
				"file:///etc/passwd", "skill://a/../x", "skill://a/%2e%2e/%2e%2e/etc", "C:/Windows/win.ini")) {
			assertThat(skill.contains(file)).as(file).isFalse();
		}
	}

	@Test
	void containsIsFalseForASkillWithoutARoot() {
		assertThat(dynamicAt("skill://acme/billing/refunds", "refunds").contains("skill://acme/billing/refunds/x.md"))
			.isFalse();
	}

	// ---------------------------
	// Directory results
	// ---------------------------

	private static Resource child(String uri) {
		return Resource.builder(uri, "child").mimeType("text/markdown").build();
	}

	private static Resource subdirectory(String uri) {
		return Resource.builder(uri, "child").mimeType(SkillsSchema.DIRECTORY_MIME_TYPE).build();
	}

	record DirectoryCase(String directory, List<Resource> children, String fragment) {
	}

	private static Named<DirectoryCase> directory(String name, String directory, List<Resource> children,
			String fragment) {
		return Named.of(name, new DirectoryCase(directory, children, fragment));
	}

	static Stream<Named<DirectoryCase>> directoryViolations() {
		String dir = "skill://s/templates";
		Resource noName = new Resource("skill://s/d/c.md", "", null, null, "text/markdown", null, null, null, null);
		List<Named<DirectoryCase>> rows = new ArrayList<>(List.of(
				directory("a null entry", "skill://acme/refunds",
						Arrays.asList(null, Resource.builder("skill://acme/refunds/a.md", "a.md").build()), "null"),
				directory("escape variants of one child", "skill://acme/refunds",
						List.of(Resource.builder("SKILL://ACME/refunds/%7Ex.md", "x").build(),
								Resource.builder("skill://acme/refunds/~x.md", "x").build()),
						"duplicate"),
				directory("a child listed twice", dir, List.of(child(dir + "/a.md"), child(dir + "/a.md")),
						"duplicate"),
				directory("a child without a name", "skill://s/d", List.of(noName), "no name"),
				// SEP-2640, Directory Resources
				directory("a trailing slash", dir + "/", List.of(child(dir + "/a.md")), "trailing slash"),
				directory("a trailing slash and no children", "skill://acme/refunds/", List.of(), "trailing slash")));
		// SEP-2640, Reading Directories: a direct child, whatever its type
		for (Resource notAChild : List.of(child("skill://s/other/a.md"), subdirectory(dir), subdirectory(dir + "/"),
				child(dir + "/regional/deep.md"), child("skill://s/templates-extra/a.md"), child(dir + "/../secret.md"),
				subdirectory(dir + "/%2e%2e"), child(dir + "/a.md?x"), child(dir + "/a\\b.md"),
				child("file:///etc/passwd"), child(dir + "/..%2F..%2Fx.md"), child(dir + "/a%5Cb.md"),
				child(dir + "/a%00b"))) {
			rows.add(
					directory("not a direct child: " + notAChild.uri(), dir, List.of(notAChild), "not a direct child"));
		}
		return rows.stream();
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("directoryViolations")
	void directoryViolationsReportTheRuleThatIsBroken(DirectoryCase directory) {
		ReadResourceDirectoryResult result = ReadResourceDirectoryResult.builder(directory.children()).build();

		assertThat(result.violations(directory.directory())).singleElement().asString().contains(directory.fragment());
	}

	@Test
	void directoryViolationsReportEveryDuplicateAndEveryMissingName() {
		Resource noMime = Resource.builder("skill://s/d/b.md", "b.md").build();
		Resource noName = new Resource("skill://s/d/c.md", "", null, null, "text/markdown", null, null, null, null);
		ReadResourceDirectoryResult result = ReadResourceDirectoryResult
			.builder(List.of(child("skill://s/d/a.md"), child("skill://s/d/a.md"), noMime, noName))
			.build();

		// a file need not have a mimeType
		assertThat(result.violations("skill://s/d")).hasSize(2)
			.satisfiesOnlyOnce(v -> assertThat(v).contains("duplicate"))
			.satisfiesOnlyOnce(v -> assertThat(v).contains("name"));
	}

	@Test
	void directoryViolationsAcceptTheDirectChildrenOfTheDirectory() {
		ReadResourceDirectoryResult result = ReadResourceDirectoryResult
			.builder(List.of(child("skill://s/templates/a.md"), subdirectory("skill://s/templates/regional")))
			.build();

		assertThat(result.violations("skill://s/templates")).isEmpty();
		assertThat(ReadResourceDirectoryResult.builder(List.of()).build().violations("skill://s")).isEmpty();
	}

	// ---------------------------
	// Builders and arguments
	// ---------------------------

	private static Named<Runnable> rejects(String what, Runnable construct) {
		return Named.of(what, construct);
	}

	static Stream<Named<Runnable>> invalidArguments() {
		Skill skill = validSkill();
		return Stream.of(rejects("SkillResource.of(empty uri)", () -> SkillResource.of("", new byte[0])),
				rejects("SkillResource.of(null content)", () -> SkillResource.of("u", null)),
				rejects("SkillResources.files(null)", () -> SkillResources.files(null)),
				rejects("SkillResource.uri", () -> new SkillResource(null, HELLO_DIGEST, 1L)),
				rejects("SkillResource.digest", () -> new SkillResource("u", null, 1L)),
				rejects("SkillResource.size", () -> new SkillResource("u", HELLO_DIGEST, null)),
				rejects("Skill.uri", () -> new Skill(null, Map.of(), SkillResources.dynamic(), null)),
				rejects("Skill.frontmatter", () -> new Skill("u", null, SkillResources.dynamic(), null)),
				rejects("Skill.resources", () -> new Skill("u", Map.of(), null, null)),
				rejects("ListSkillsResult.skills",
						() -> new ListSkillsResult(null, null, 0L, CacheScope.PRIVATE, null, null)),
				rejects("ListSkillsResult.ttlMs",
						() -> new ListSkillsResult(List.of(), null, null, CacheScope.PRIVATE, null, null)),
				rejects("ListSkillsResult.cacheScope",
						() -> new ListSkillsResult(List.of(), null, 0L, null, null, null)),
				rejects("GetSkillResult.skill", () -> new GetSkillResult(null, 0L, CacheScope.PRIVATE, null, null)),
				rejects("GetSkillResult.ttlMs", () -> new GetSkillResult(skill, null, CacheScope.PRIVATE, null, null)),
				rejects("GetSkillResult.cacheScope", () -> new GetSkillResult(skill, 0L, null, null, null)),
				rejects("GetSkillRequest.uri", () -> new GetSkillRequest(null, null)),
				rejects("ReadResourceDirectoryRequest.uri", () -> new ReadResourceDirectoryRequest(null, null, null)),
				rejects("ReadResourceDirectoryResult.resources",
						() -> new ReadResourceDirectoryResult(null, null, 0L, CacheScope.PRIVATE, null, null)),
				rejects("ReadResourceDirectoryResult.ttlMs",
						() -> new ReadResourceDirectoryResult(List.of(), null, null, CacheScope.PRIVATE, null, null)),
				rejects("ReadResourceDirectoryResult.cacheScope",
						() -> new ReadResourceDirectoryResult(List.of(), null, 0L, null, null, null)),
				rejects("Skill.builder(empty uri)",
						() -> Skill.builder("", frontmatter("refunds"), SkillResources.dynamic())),
				rejects("Skill.builder(null frontmatter)",
						() -> Skill.builder(SKILL_URI, null, SkillResources.dynamic())),
				rejects("Skill.builder(null resources)", () -> Skill.builder(SKILL_URI, Map.of(), null)),
				rejects("ListSkillsResult.builder(null)", () -> ListSkillsResult.builder(null)),
				rejects("GetSkillResult.builder(null)", () -> GetSkillResult.builder(null)),
				rejects("ReadResourceDirectoryResult.builder(null)", () -> ReadResourceDirectoryResult.builder(null)),
				rejects("Skill.contains(null)", () -> skill.contains(null)),
				rejects("SkillUris.isSkillMdUri(null)", () -> SkillUris.isSkillMdUri(null)));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("invalidArguments")
	void aNullOrEmptyRequiredArgumentIsRejected(Runnable construct) {
		assertThatIllegalArgumentException().isThrownBy(construct::run);
	}

	@Test
	void builderBuildsAValidSkillWithMeta() {
		Skill skill = Skill
			.builder(SKILL_URI, frontmatter("refunds"), SkillResources.files(List.of(file(SKILL_URI, "# Refunds"))))
			.meta(Map.of("k", "v"))
			.build();

		assertThat(skill.meta()).isEqualTo(Map.of("k", "v"));
		assertThat(skill.violations()).isEmpty();
	}

}
