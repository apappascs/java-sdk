/*
 * Copyright 2026-2026 the original author or authors.
 */

package io.modelcontextprotocol.modern.client;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.stream.Stream;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.modern.JsonRpc.JSONRPCMessage;
import io.modelcontextprotocol.modern.JsonRpc.JSONRPCResponse;
import io.modelcontextprotocol.modern.McpException;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.McpSchema.BlobResourceContents;
import io.modelcontextprotocol.modern.McpSchema.ErrorCodes;
import io.modelcontextprotocol.modern.McpSchema.Implementation;
import io.modelcontextprotocol.modern.McpSchema.ReadResourceResult;
import io.modelcontextprotocol.modern.McpSchema.Resource;
import io.modelcontextprotocol.modern.McpSchema.ResourceContents;
import io.modelcontextprotocol.modern.McpSchema.TextResourceContents;
import io.modelcontextprotocol.modern.SkillsSchema;
import io.modelcontextprotocol.modern.SkillsSchema.GetSkillResult;
import io.modelcontextprotocol.modern.SkillsSchema.ListSkillsResult;
import io.modelcontextprotocol.modern.SkillsSchema.ReadResourceDirectoryResult;
import io.modelcontextprotocol.modern.SkillsSchema.Skill;
import io.modelcontextprotocol.modern.SkillsSchema.SkillResource;
import io.modelcontextprotocol.modern.SkillsSchema.SkillResources;
import io.modelcontextprotocol.modern.client.McpSkillVerificationException.Reason;
import io.modelcontextprotocol.modern.client.transport.McpClientTransport;
import io.modelcontextprotocol.modern.client.transport.McpTransportRequest;
import io.modelcontextprotocol.modern.server.McpRequestContext;
import io.modelcontextprotocol.modern.server.McpServer;
import io.modelcontextprotocol.modern.server.McpSyncResponse;
import io.modelcontextprotocol.modern.server.feature.McpSyncResource;
import io.modelcontextprotocol.modern.server.feature.McpSyncResourceRepository;
import io.modelcontextprotocol.modern.server.feature.McpSyncSkillRepository;
import io.modelcontextprotocol.modern.server.feature.ResourcesFeature;
import io.modelcontextprotocol.modern.server.feature.ResourcesPage;
import io.modelcontextprotocol.modern.server.feature.SkillsFeature;
import io.modelcontextprotocol.modern.server.feature.SkillsPage;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import static io.modelcontextprotocol.modern.SkillsTestFixtures.DIRECTORY;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.EMAIL;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.EMAIL_TEXT;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.LOGO;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.LOGO_BYTES;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.REFUNDS;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.REFUNDS_FRONTMATTER;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.REFUNDS_TEXT;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.dynamic;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.file;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.nonNullMapper;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.otherRefunds;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.refunds;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.skill;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.skillNamed;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.utf8;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.warnings;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * The Skills extension (SEP-2640) on {@link McpAsyncClient} and {@link McpSyncClient}:
 * the listing, the gating on what the server advertises, and the verification of skill
 * files against the manifest of their skill. What both clients share is tested through
 * {@link Api}, once for each client; the verification rules themselves are in
 * {@link SkillVerifierTests}.
 */
class SkillsClientTests {

	private static final McpJsonMapper JSON_MAPPER = McpJsonDefaults.getMapper();

	private static final Duration TIMEOUT = Duration.ofSeconds(5);

	private static final long DISCOVER_TTL_MS = 60_000;

	private static final String CLIENT_LOGGER = McpAsyncClient.class.getPackageName();

	private static final String INVOICES = "skill://acme/invoices/SKILL.md";

	private static final String REPORT = "skill://acme/report/SKILL.md";

	private final Map<String, byte[]> served = new LinkedHashMap<>();

	private static Skill invoices() {
		return skillNamed("invoices");
	}

	// ---------------------------
	// One API over both clients
	// ---------------------------

	private enum Mode {

		ASYNC, SYNC

	}

	/** What the two clients have in common, blocking. */
	private interface Api {

		ListSkillsResult list(String cursor);

		GetSkillResult get(String uri);

		ReadResourceDirectoryResult directory(String uri, String cursor);

		default ReadResourceDirectoryResult directory(String uri) {
			return directory(uri, null);
		}

		ReadResourceResult read(Skill skill, String uri, boolean skipFrontmatterCheck, boolean allowUnverified);

		/**
		 * The read of a host that checks everything: digest, size and the frontmatter of
		 * a SKILL.md.
		 */
		default ReadResourceResult read(Skill skill, String uri) {
			return read(skill, uri, false, false);
		}

		default ReadResourceResult readWithoutFrontmatterCheck(Skill skill, String uri) {
			return read(skill, uri, true, false);
		}

		/** The read of a file of a skill without a manifest. */
		default ReadResourceResult readUnverified(Skill skill, String uri) {
			return read(skill, uri, false, true);
		}

		default ReadResourceResult readUnverifiedWithoutFrontmatterCheck(Skill skill, String uri) {
			return read(skill, uri, true, true);
		}

	}

	private static Api api(Mode mode, McpClientTransport transport) {
		return api(mode, transport, null, JSON_MAPPER);
	}

	private static Api api(Mode mode, McpClientTransport transport, SkillFrontmatterParser parser) {
		return api(mode, transport, parser, JSON_MAPPER);
	}

	private static Api api(Mode mode, McpClientTransport transport, SkillFrontmatterParser parser,
			McpJsonMapper mapper) {
		if (mode == Mode.SYNC) {
			McpClient.SyncBuilder builder = McpClient.sync(transport)
				.jsonMapper(mapper)
				.roundTimeout(Duration.ofSeconds(2));
			McpSyncClient client = (parser == null ? builder : builder.skillFrontmatterParser(parser)).build();
			return new Api() {
				@Override
				public ListSkillsResult list(String cursor) {
					return cursor == null ? client.skills().list() : client.skills().cursor(cursor).list();
				}

				@Override
				public GetSkillResult get(String uri) {
					return client.skill(uri).get();
				}

				@Override
				public ReadResourceDirectoryResult directory(String uri, String cursor) {
					return client.skillDirectory(uri).cursor(cursor).list();
				}

				@Override
				public ReadResourceResult read(Skill skill, String uri, boolean skip, boolean allow) {
					McpSyncClient.SkillFileSpec spec = client.skillFile(skill, uri);
					spec = skip ? spec.skipFrontmatterCheck() : spec;
					return (allow ? spec.allowUnverified() : spec).read();
				}
			};
		}
		McpClient.AsyncBuilder builder = McpClient.async(transport)
			.jsonMapper(mapper)
			.roundTimeout(Duration.ofSeconds(2));
		McpAsyncClient client = (parser == null ? builder : builder.skillFrontmatterParser(parser)).build();
		return new Api() {
			@Override
			public ListSkillsResult list(String cursor) {
				return (cursor == null ? client.skills().list() : client.skills().cursor(cursor).list()).block(TIMEOUT);
			}

			@Override
			public GetSkillResult get(String uri) {
				return client.skill(uri).get().block(TIMEOUT);
			}

			@Override
			public ReadResourceDirectoryResult directory(String uri, String cursor) {
				return client.skillDirectory(uri).cursor(cursor).list().block(TIMEOUT);
			}

			@Override
			public ReadResourceResult read(Skill skill, String uri, boolean skip, boolean allow) {
				McpAsyncClient.SkillFileSpec spec = client.skillFile(skill, uri);
				spec = skip ? spec.skipFrontmatterCheck() : spec;
				return (allow ? spec.allowUnverified() : spec).read().block(TIMEOUT);
			}
		};
	}

	/** The rows of a table, once for each client. */
	private static <T> Stream<Arguments> forBothClients(Stream<T> rows) {
		return rows.flatMap(row -> Stream.of(Arguments.of(Mode.ASYNC, row), Arguments.of(Mode.SYNC, row)));
	}

	private static String text(ReadResourceResult read) {
		return ((TextResourceContents) read.contents().get(0)).text();
	}

	private static Throwable thrown(Runnable call) {
		return catchThrowable(call::run);
	}

	// ---------------------------
	// A real server, and a transport that answers as scripted
	// ---------------------------

	private MockMcpClientTransport serverWithoutSkills() {
		return server(false, false, DISCOVER_TTL_MS);
	}

	private MockMcpClientTransport serverWithSkills() {
		return server(true, false, DISCOVER_TTL_MS);
	}

	private MockMcpClientTransport serverWithSkillsAndDirectoryRead() {
		return server(true, true, DISCOVER_TTL_MS);
	}

	/**
	 * A server whose skill files are served from {@link #served}, which a test may change
	 * after the manifest was computed. {@code skills} is nothing for a server without the
	 * extension.
	 */
	private MockMcpClientTransport server(boolean withSkills, boolean directoryRead, long discoverTtlMs) {
		served.put(REFUNDS, utf8(REFUNDS_TEXT));
		served.put(EMAIL, utf8(EMAIL_TEXT));
		served.put(LOGO, LOGO_BYTES);
		served.put(INVOICES, utf8("invoices"));
		McpSyncResourceRepository resources = new McpSyncResourceRepository() {
			@Override
			public ResourcesPage list(McpRequestContext ctx, String cursor) {
				return ResourcesPage.of(List.of());
			}

			@Override
			public McpSyncResource find(McpRequestContext ctx, String uri) {
				byte[] content = served.get(uri);
				if (content == null) {
					return null;
				}
				ResourceContents contents = uri.endsWith(".bin")
						? BlobResourceContents.builder(uri, Base64.getEncoder().encodeToString(content)).build()
						: TextResourceContents.builder(uri, new String(content, StandardCharsets.UTF_8)).build();
				return McpSyncResource
					.of((c, request) -> McpSyncResponse.result(ReadResourceResult.builder(List.of(contents)).build()));
			}
		};
		McpServer.Builder server = McpServer.builder()
			.serverInfo(Implementation.builder("test-server", "1.0.0").build())
			.jsonMapper(JSON_MAPPER)
			.discoverCache(discoverTtlMs, McpSchema.CacheScope.PUBLIC)
			.feature(ResourcesFeature.ofSync(resources));
		if (withSkills) {
			List<Skill> all = List.of(refunds(), invoices(), dynamic("report"));
			server.feature(SkillsFeature.ofSync(new McpSyncSkillRepository() {
				@Override
				public SkillsPage list(McpRequestContext ctx, String cursor) {
					return cursor == null ? new SkillsPage(List.of(refunds()), "page-2", 0L, null)
							: SkillsPage.of(List.of(invoices(), dynamic("report")));
				}

				@Override
				public Skill find(McpRequestContext ctx, String uri) {
					return all.stream().filter(skill -> skill.uri().equals(uri)).findFirst().orElse(null);
				}

				@Override
				public boolean supportsDirectoryRead() {
					return directoryRead;
				}

				@Override
				public ResourcesPage readDirectory(McpRequestContext ctx, String uri, String cursor) {
					return DIRECTORY.equals(uri)
							? ResourcesPage
								.of(List.of(Resource.builder(EMAIL, "email.md").mimeType("text/markdown").build()))
							: null;
				}
			}));
		}
		return new MockMcpClientTransport(server.build(), JSON_MAPPER, false);
	}

	/**
	 * A transport that answers as scripted, for what a well-behaved server doesn't send.
	 */
	private static final class Scripted implements McpClientTransport {

		private final List<McpTransportRequest> requests = new CopyOnWriteArrayList<>();

		private final Function<McpTransportRequest, Object> answer;

		private final Map<String, Object> discovered;

		Scripted(Function<McpTransportRequest, Object> answer) {
			this(answer, discover(true));
		}

		Scripted(Function<McpTransportRequest, Object> answer, Map<String, Object> discovered) {
			this.answer = answer;
			this.discovered = discovered;
		}

		/** Answers every request that is not a discover with {@code answer}. */
		static Scripted answering(Object answer) {
			return new Scripted(request -> answer);
		}

		WireTap tap() {
			return new WireTap(() -> List.copyOf(this.requests));
		}

		@Override
		public Flux<JSONRPCMessage> exchange(McpTransportRequest request) {
			return request.withRoundTimeout(Flux.defer(() -> {
				this.requests.add(request);
				Object result = McpSchema.METHOD_SERVER_DISCOVER.equals(request.message().method()) ? this.discovered
						: this.answer.apply(request);
				return Flux.<JSONRPCMessage>just(JSONRPCResponse.result(request.message().id(), result));
			}));
		}

	}

	private static Map<String, Object> discover(boolean skills) {
		return discover(skills ? Map.of(SkillsSchema.DIRECTORY_READ, true) : null);
	}

	private static Map<String, Object> discover(Map<String, Object> skillsSettings) {
		Map<String, Object> capabilities = skillsSettings == null ? Map.of()
				: Map.of("extensions", Map.of(SkillsSchema.EXTENSION_ID, skillsSettings));
		return Map.of("supportedVersions", List.of(McpSchema.LATEST_PROTOCOL_VERSION), "capabilities", capabilities,
				"ttlMs", 60_000, "cacheScope", "public");
	}

	@SuppressWarnings("unchecked")
	private static <T> Map<String, T> map(Object record) {
		return JSON_MAPPER.convertValue(record, Map.class);
	}

	private static Map<String, Object> cacheable(String key, Object value, Object ttlMs) {
		return Map.of(key, value, "ttlMs", ttlMs, "cacheScope", "public");
	}

	private static Map<String, Object> list(Skill... skills) {
		return cacheable("skills", Arrays.stream(skills).map(skill -> map(skill)).toList(), 0);
	}

	/** Not List.of, so that an entry may be null, as a peer may send it. */
	private static Map<String, Object> listOf(Object... skills) {
		return cacheable("skills", Arrays.asList(skills), 0);
	}

	private static Map<String, Object> got(Skill skill) {
		return cacheable("skill", map(skill), 0);
	}

	private static Map<String, Object> contents(Object... contents) {
		return cacheable("contents", List.of(contents), 0);
	}

	private static Map<String, Object> directoryPage(Object... children) {
		return cacheable("resources", Arrays.asList(children), 0);
	}

	private static Map<String, Object> child(String uri) {
		return Map.of("uri", uri, "name", "child", "mimeType", "text/markdown");
	}

	/**
	 * A skill whose resources is neither an array nor "dynamic", as only a peer sends it.
	 */
	private static Map<String, Object> withMalformedResources(Skill skill) {
		Map<String, Object> wire = new LinkedHashMap<>(map(skill));
		wire.put("resources", "everything");
		return wire;
	}

	private static Skill withBadDigest(Skill skill) {
		return skill(skill.uri(), skill.frontmatter(),
				SkillResources.files(List.of(new SkillResource(skill.uri(), "md5:abc", 3L))));
	}

	/** The rule of the escape: nothing outside printable ASCII is written as it is. */
	private static boolean hasUnsafe(String text) {
		return text.chars().anyMatch(c -> c < 0x20 || c > 0x7E);
	}

	private static boolean isMethod(McpTransportRequest request, String method) {
		return method.equals(request.message().method());
	}

	// ---------------------------
	// skills(), skill(uri), skillDirectory(uri), skillFile(skill, uri)
	// ---------------------------

	// SEP-2640, Listing Skills, Lazy Retrieval: listing, getting and listing a directory
	// send only their own requests, no read of a file ahead of need; a read is checked
	// against the manifest of the skill it is given, whether or not the client got it
	@ParameterizedTest
	@EnumSource(Mode.class)
	void listGetAndDirectoryReadSendNothingElseAndFilesAreReadOnRequest(Mode mode) {
		MockMcpClientTransport transport = serverWithSkillsAndDirectoryRead();
		Api api = api(mode, transport);

		ListSkillsResult first = api.list(null);
		ListSkillsResult second = api.list(first.nextCursor());
		GetSkillResult got = api.get(REFUNDS);
		GetSkillResult unlisted = api.get(REPORT);
		ReadResourceDirectoryResult directory = api.directory(DIRECTORY, "c1");

		assertThat(first.skills()).extracting(Skill::uri).containsExactly(REFUNDS);
		assertThat(first.nextCursor()).isEqualTo("page-2");
		assertThat(first.skills().get(0).violations()).isEmpty();
		assertThat(second.skills()).extracting(Skill::uri).containsExactly(INVOICES, REPORT);
		assertThat(second.nextCursor()).isNull();
		assertThat(got.skill().uri()).isEqualTo(REFUNDS);
		assertThat(unlisted.skill().resources()).isEqualTo(SkillResources.dynamic());
		assertThat(directory.resources()).extracting(Resource::uri).containsExactly(EMAIL);
		WireTap.of(transport)
			.assertExactly(McpSchema.METHOD_SERVER_DISCOVER, SkillsSchema.METHOD_SKILLS_LIST,
					SkillsSchema.METHOD_SKILLS_LIST, SkillsSchema.METHOD_SKILLS_GET, SkillsSchema.METHOD_SKILLS_GET,
					SkillsSchema.METHOD_RESOURCES_DIRECTORY_READ);
		// the cursor of a page is what the next request carries
		assertThat(WireTap.of(transport).sent(SkillsSchema.METHOD_SKILLS_LIST)).extracting(sent -> sent.param("cursor"))
			.containsExactly(null, "page-2");
		assertThat(WireTap.of(transport).sent(SkillsSchema.METHOD_RESOURCES_DIRECTORY_READ))
			.extracting(sent -> sent.param("cursor"))
			.containsExactly("c1");

		assertThat(text(api.readWithoutFrontmatterCheck(got.skill(), REFUNDS))).isEqualTo(REFUNDS_TEXT);
		assertThat(
				Base64.getDecoder().decode(((BlobResourceContents) api.read(refunds(), LOGO).contents().get(0)).blob()))
			.isEqualTo(LOGO_BYTES);
		assertThat(api.read(refunds(), EMAIL).contents()).hasSize(1);
		assertThat(WireTap.of(transport).sent(McpSchema.METHOD_RESOURCES_READ)).hasSize(3);
	}

	// SEP-2640, Protocol Revision
	@Test
	void listingSendsTheCursorAndMeta() {
		MockMcpClientTransport transport = serverWithSkills();

		McpClient.async(transport)
			.jsonMapper(JSON_MAPPER)
			.build()
			.skills()
			.cursor("page-2")
			.meta(Map.of("acme/trace", "t1"))
			.list()
			.block(TIMEOUT);

		WireTap.Sent sent = WireTap.of(transport).sent(SkillsSchema.METHOD_SKILLS_LIST).get(0);
		assertThat(sent.param("cursor")).isEqualTo("page-2");
		// the request metadata that every request carries
		assertThat(sent.meta()).containsEntry("acme/trace", "t1")
			.containsEntry(McpSchema.MetaKeys.PROTOCOL_VERSION, McpSchema.LATEST_PROTOCOL_VERSION)
			.containsKey(McpSchema.MetaKeys.CLIENT_CAPABILITIES);
	}

	// SEP-2640, Getting a Skill, Reading Directories, Error Handling
	@ParameterizedTest
	@EnumSource(Mode.class)
	void anUnknownSkillOrDirectoryFailsWithInvalidParams(Mode mode) {
		Api api = api(mode, serverWithSkillsAndDirectoryRead());

		for (Runnable call : List.<Runnable>of(() -> api.get("skill://acme/none/SKILL.md"),
				() -> api.directory("skill://acme/none"))) {
			assertThat(thrown(call)).isInstanceOfSatisfying(McpException.class,
					ex -> assertThat(ex.error().code()).isEqualTo(ErrorCodes.INVALID_PARAMS));
		}
	}

	@ParameterizedTest
	@EnumSource(Mode.class)
	void theErrorOfTheServerForAFileItDoesNotServeIsPassedOn(Mode mode) {
		MockMcpClientTransport transport = serverWithSkills();
		served.remove(EMAIL);

		assertThat(thrown(() -> api(mode, transport).read(refunds(), EMAIL))).isInstanceOf(McpException.class);
	}

	record Skipped(Map<String, Object> answer, List<String> kept, String... warned) {
	}

	private static Named<Skipped> skipped(String name, Map<String, Object> answer, List<String> kept,
			String... warned) {
		return Named.of(name, new Skipped(answer, kept, warned));
	}

	static Stream<Named<Skipped>> skippedSkills() {
		Skill variant = Skill
			.builder("SKILL://ACME/invoices/SKILL.md", Map.of("name", "invoices", "description", "Process invoices"),
					SkillResources.dynamic())
			.build();
		return Stream.of(
				skipped("a bad digest", list(withBadDigest(refunds()), invoices()), List.of(INVOICES), REFUNDS,
						"digest"),
				skipped("a duplicate of a uri", list(invoices(), invoices(), refunds()), List.of(INVOICES, REFUNDS),
						INVOICES, "duplicate"),
				skipped("an escape variant of an earlier uri", list(invoices(), variant, refunds()),
						List.of(INVOICES, REFUNDS), "duplicate"),
				skipped("malformed resources", listOf(withMalformedResources(refunds()), map(invoices())),
						List.of(INVOICES), REFUNDS, "resources"),
				skipped("a null skill", listOf(null, map(invoices())), List.of(INVOICES), "null"));
	}

	static Stream<Arguments> skippedSkillsOnBothClients() {
		return forBothClients(skippedSkills());
	}

	@ParameterizedTest(name = "{0}: {1}")
	@MethodSource("skippedSkillsOnBothClients")
	void listSkipsWhatIsInvalidWithOneWarningAndKeepsTheRest(Mode mode, Skipped skipped) {
		Api api = api(mode, Scripted.answering(skipped.answer()));

		List<ListSkillsResult> listed = new ArrayList<>();
		List<String> warnings = warnings(CLIENT_LOGGER, () -> listed.add(api.list(null)));

		assertThat(listed.get(0).skills()).extracting(Skill::uri).containsExactlyElementsOf(skipped.kept());
		assertThat(warnings).hasSize(1);
		assertThat(warnings.get(0)).contains(skipped.warned());
	}

	// SEP-2640, Names: a host must not assume that names are unique, so two valid skills
	// of one name and different URIs are both listed
	@ParameterizedTest
	@EnumSource(Mode.class)
	void twoSkillsWithTheSameNameAreBothListedWithoutAWarning(Mode mode) {
		Api api = api(mode, Scripted.answering(list(refunds(), otherRefunds())));

		List<ListSkillsResult> listed = new ArrayList<>();
		List<String> warnings = warnings(CLIENT_LOGGER, () -> listed.add(api.list(null)));

		assertThat(listed.get(0).skills()).extracting(Skill::uri)
			.containsExactly(REFUNDS, "skill://other/refunds/SKILL.md");
		assertThat(warnings).isEmpty();
	}

	// SEP-2640, Listing Skills, Reading Directories: what the server sent other than the
	// skills is kept
	@ParameterizedTest
	@EnumSource(Mode.class)
	void theCursorAndTheCacheHintsOfAValidAnswerAreKept(Mode mode) {
		Api api = api(mode,
				new Scripted(request -> isMethod(request, SkillsSchema.METHOD_SKILLS_LIST)
						? Map.of("skills", List.of(map(invoices())), "nextCursor", "next", "ttlMs", 1234, "cacheScope",
								"public")
						: Map.of("resources", List.of(child(EMAIL)), "nextCursor", "more", "ttlMs", 99, "cacheScope",
								"public")));

		ListSkillsResult listed = api.list(null);
		ReadResourceDirectoryResult directory = api.directory(DIRECTORY);

		assertThat(listed.nextCursor()).isEqualTo("next");
		assertThat(listed.ttlMs()).isEqualTo(1234L);
		assertThat(listed.cacheScope()).isEqualTo(McpSchema.CacheScope.PUBLIC);
		assertThat(directory.resources()).extracting(Resource::uri).containsExactly(EMAIL);
		assertThat(directory.nextCursor()).isEqualTo("more");
		assertThat(directory.ttlMs()).isEqualTo(99L);
	}

	// SEP-2640, Reading Directories
	@ParameterizedTest
	@EnumSource(Mode.class)
	void directoryChildrenThatAreNotDirectChildrenAreSkippedWithAWarning(Mode mode) {
		Api api = api(mode, Scripted.answering(directoryPage(child(EMAIL), child(DIRECTORY + "/../x.md"),
				child(DIRECTORY + "/a/b.md"), child(EMAIL), null, child("skill://acme/other/y.md"))));

		List<ReadResourceDirectoryResult> listed = new ArrayList<>();
		List<String> warnings = warnings(CLIENT_LOGGER, () -> listed.add(api.directory(DIRECTORY)));

		assertThat(listed.get(0).resources()).extracting(Resource::uri).containsExactly(EMAIL);
		assertThat(warnings).hasSize(5)
			.anySatisfy(w -> assertThat(w).contains("/../x.md", "direct child"))
			.anySatisfy(w -> assertThat(w).contains("/a/b.md"))
			.anySatisfy(w -> assertThat(w).contains("duplicate"))
			.anySatisfy(w -> assertThat(w).contains("null"))
			.anySatisfy(w -> assertThat(w).contains("skill://acme/other/y.md"));
	}

	record WrongGet(Map<String, Object> answer, String... fragments) {
	}

	private static Named<WrongGet> wrongGet(String name, Map<String, Object> answer, String... fragments) {
		return Named.of(name, new WrongGet(answer, fragments));
	}

	static Stream<Named<WrongGet>> wrongGets() {
		return Stream.of(wrongGet("another skill", got(invoices()), REFUNDS, INVOICES),
				wrongGet("a skill that breaks the rules", got(withBadDigest(refunds())), "digest"),
				wrongGet("malformed resources", cacheable("skill", withMalformedResources(refunds()), 0), "resources"),
				wrongGet("no skill", Map.of("ttlMs", 0, "cacheScope", "public")));
	}

	static Stream<Arguments> wrongGetsOnBothClients() {
		return forBothClients(wrongGets());
	}

	@ParameterizedTest(name = "{0}: {1}")
	@MethodSource("wrongGetsOnBothClients")
	void getRefusesAnAnswerThatIsNotTheSkillThatWasAskedFor(Mode mode, WrongGet wrong) {
		Api api = api(mode, Scripted.answering(wrong.answer()));

		assertThat(thrown(() -> api.get(REFUNDS))).isInstanceOf(McpInvalidResultException.class).satisfies(ex -> {
			for (String fragment : wrong.fragments()) {
				assertThat(ex).hasMessageContaining(fragment);
			}
		});
	}

	// The answer is judged by the canonical key of the URI, so any spelling of a
	// URI is the same resource, whichever side uses it
	@ParameterizedTest
	@EnumSource(Mode.class)
	void anEscapeVariantOfAUriIsTheSameResource(Mode mode) {
		Skill variant = Skill.builder("SKILL://ACME/refunds/SKILL.md", REFUNDS_FRONTMATTER, SkillResources.dynamic())
			.build();
		Skill escaped = Skill.builder("skill://acme/refunds/SKILL%2Emd", REFUNDS_FRONTMATTER, SkillResources.dynamic())
			.build();
		Api answersVariant = api(mode, Scripted.answering(got(variant)));
		Api answersEscaped = api(mode, Scripted.answering(got(escaped)));
		Api answersPlain = api(mode, Scripted.answering(got(refunds())));
		Api answersContents = api(mode, Scripted
			.answering(contents(Map.of("uri", "SKILL://Acme/refunds/examples/%65mail.md", "text", EMAIL_TEXT))));
		// the manifest lists %7Elogo.bin; the host asks for ~logo.bin under another case
		String listed = "skill://acme/refunds/assets/%7Elogo.bin";
		String requested = "skill://ACME/refunds/assets/~logo.bin";
		Skill spelled = Skill
			.builder(REFUNDS, REFUNDS_FRONTMATTER,
					SkillResources.files(List.of(file(REFUNDS, REFUNDS_TEXT), SkillResource.of(listed, LOGO_BYTES))))
			.build();
		MockMcpClientTransport transport = serverWithSkills();
		served.put(requested, LOGO_BYTES);

		assertThat(answersVariant.get(REFUNDS).skill().uri()).isEqualTo(variant.uri());
		assertThat(answersEscaped.get(REFUNDS).skill().uri()).isEqualTo(escaped.uri());
		assertThat(answersPlain.get(escaped.uri()).skill().uri()).isEqualTo(REFUNDS);
		assertThat(answersContents.read(refunds(), EMAIL).contents()).hasSize(1);
		assertThat(api(mode, transport).read(spelled, requested).contents()).singleElement()
			.satisfies(contents -> assertThat(contents.uri()).isEqualTo(requested));
		// and the request for a SKILL.md is accepted in any spelling
		assertThat(api(mode, Scripted.answering(got(refunds()))).get("SKILL://acme/refunds/SKILL%2Emd").skill().uri())
			.isEqualTo(REFUNDS);
	}

	// ---------------------------
	// Requests that are refused before any is sent
	// ---------------------------

	// SEP-2640, Getting a Skill: a skills/get is for the URI of a SKILL.md. Both clients
	// call the same checks of SkillChecks, which SkillUrisTests runs over every spelling:
	// a few rows prove the wiring of each rule
	static Stream<Arguments> notSkillMdUris() {
		return forBothClients(
				Stream.of("", "SKILL.md", "skill://acme/../SKILL.md", "skill://acme/refunds/SKILL.md?x=1"));
	}

	@ParameterizedTest(name = "{0}: {1}")
	@MethodSource("notSkillMdUris")
	void skillRefusesAUriThatIsNotASkillMdBeforeAnyRequest(Mode mode, String uri) {
		MockMcpClientTransport transport = serverWithSkills();
		Api api = api(mode, transport);

		assertThat(thrown(() -> api.get(uri))).isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining(uri.isEmpty() ? "must not be empty" : "SKILL.md");
		WireTap.of(transport).assertNothingSent();
	}

	// SEP-2640, Directory Resources, Reading Directories: a directory URI is a safe root
	// without a trailing slash,
	// checked before it is sent by the rule that judges the answer and that the server
	// applies to the request
	static Stream<Arguments> unsafeDirectoryUris() {
		return forBothClients(Stream.of("", "skill://acme/refunds/", "skill://acme/..", "refunds"));
	}

	@ParameterizedTest(name = "{0}: {1}")
	@MethodSource("unsafeDirectoryUris")
	void skillDirectoryRefusesAnUnsafeUriBeforeAnyRequest(Mode mode, String uri) {
		MockMcpClientTransport transport = serverWithSkillsAndDirectoryRead();
		Api api = api(mode, transport);

		assertThat(thrown(() -> api.directory(uri))).isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining(uri.isEmpty() ? "must not be empty"
					: uri.endsWith("/") ? "trailing slash" : "not a safe skill directory");
		WireTap.of(transport).assertNothingSent();
	}

	@Test
	void anEmptyOrMissingArgumentIsRefusedAtOnceByBothClients() {
		MockMcpClientTransport transport = serverWithSkillsAndDirectoryRead();
		McpAsyncClient async = McpClient.async(transport).jsonMapper(JSON_MAPPER).build();
		McpSyncClient sync = McpClient.sync(transport).jsonMapper(JSON_MAPPER).build();

		for (Runnable call : List.<Runnable>of(() -> async.skill(null), () -> async.skill(""),
				() -> async.skillDirectory(" "), () -> async.skillFile(null, REFUNDS),
				() -> async.skillFile(refunds(), " "), () -> sync.skill(null), () -> sync.skillDirectory(""),
				() -> sync.skillFile(null, REFUNDS), () -> sync.skillFile(refunds(), ""))) {
			assertThat(thrown(call)).isInstanceOf(IllegalArgumentException.class);
		}
	}

	// The async client checks inside the Mono, as every other call of it does, and so a
	// caller that composes the spec with Mono.just or builds it ahead gets no throw.
	@Test
	void theAsyncFactoriesCheckInsideTheMonoOnEverySubscriptionAndSendNothing() {
		MockMcpClientTransport transport = serverWithSkillsAndDirectoryRead();
		McpAsyncClient client = McpClient.async(transport).jsonMapper(JSON_MAPPER).build();
		Skill broken = skill(REFUNDS, REFUNDS_FRONTMATTER,
				SkillResources.files(List.of(file(REFUNDS, REFUNDS_TEXT), file("file:///etc/passwd", "x"))));

		for (Mono<?> mono : List.of(client.skill("skill://acme/refunds/README.md").get(),
				client.skill("refunds/SKILL.md").get(), client.skillDirectory(DIRECTORY + "/").list(),
				client.skillDirectory("skill://acme/..").list(), client.skillFile(broken, REFUNDS).read())) {
			assertThatThrownBy(() -> mono.block(TIMEOUT)).isInstanceOf(IllegalArgumentException.class);
			assertThatThrownBy(() -> mono.block(TIMEOUT)).isInstanceOf(IllegalArgumentException.class);
		}
		WireTap.of(transport).assertNothingSent();
	}

	// ---------------------------
	// Hostile strings are neither logged nor in a message as they are
	// ---------------------------

	record Hostile(String uri, String escaped) {
	}

	private static Named<Hostile> hostile(String name, String uri, String escaped) {
		return Named.of(name, new Hostile(uri, escaped));
	}

	// everything outside printable ASCII is written as a backslash, u and four hex
	// digits, as in ToolParamHeaderAnnotations
	static Stream<Named<Hostile>> hostileUris() {
		return Stream.of(
				hostile("line breaks", "skill://acme/x\r\nWARN forged line\nSKILL.md",
						"x\\u000d\\u000aWARN forged line\\u000aSKILL.md"),
				hostile("controls", "skill://acme/x\u0085a\u2028b\u2029c\u001b[31md\u007f/SKILL.md",
						"x\\u0085a\\u2028b\\u2029c\\u001b[31md\\u007f"),
				hostile("format characters", "skill://acme/x\u202E\u200B\u2066\r\ny/SKILL.md",
						"x\\u202e\\u200b\\u2066\\u000d\\u000ay"),
				hostile("letters and a combining mark outside ASCII", "skill://acme/x\u0301\u00e9/SKILL.md",
						"x\\u0301\\u00e9"),
				hostile("a file of the skill", "skill://acme/refunds/o\r\nWARN forged\u0085\u2028x.md",
						"o\\u000d\\u000aWARN forged\\u0085\\u2028x.md"));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("hostileUris")
	void aHostileUriOfAPeerIsEscapedInEveryWarningAndMessage(Hostile hostile) {
		Skill forged = skill(hostile.uri(), Map.of("name", "x", "description", "d"), SkillResources.dynamic());
		McpAsyncClient listing = McpClient.async(Scripted.answering(list(forged, invoices())))
			.jsonMapper(JSON_MAPPER)
			.build();
		McpAsyncClient directory = McpClient
			.async(Scripted.answering(directoryPage(child(DIRECTORY + "/" + hostile.uri()))))
			.jsonMapper(JSON_MAPPER)
			.build();
		McpAsyncClient client = McpClient.async(serverWithSkills()).jsonMapper(JSON_MAPPER).build();

		List<String> listed = warnings(CLIENT_LOGGER, () -> listing.skills().list().block(TIMEOUT));
		List<String> children = warnings(CLIENT_LOGGER,
				() -> directory.skillDirectory(DIRECTORY).list().block(TIMEOUT));

		assertThat(listed).anySatisfy(warning -> assertThat(warning).contains(hostile.escaped()));
		assertThat(children).isNotEmpty();
		assertThat(Stream.concat(listed.stream(), children.stream())).noneMatch(SkillsClientTests::hasUnsafe);
		// the refusals: a skills/get, an unlisted file, a skill that breaks the rules
		assertThat(thrown(() -> client.skill(hostile.uri() + "x").get().block(TIMEOUT)))
			.isInstanceOf(IllegalArgumentException.class)
			.satisfies(ex -> assertThat(hasUnsafe(ex.getMessage())).isFalse());
		assertThat(thrown(() -> client.skillFile(refunds(), hostile.uri()).read().block(TIMEOUT)))
			.isInstanceOf(McpSkillVerificationException.class)
			.satisfies(ex -> assertThat(ex.getMessage()).contains(hostile.escaped()).matches(m -> !hasUnsafe(m)));
		assertThat(thrown(() -> client.skillFile(forged, hostile.uri()).read().block(TIMEOUT)))
			.isInstanceOf(IllegalArgumentException.class)
			.satisfies(ex -> assertThat(hasUnsafe(ex.getMessage())).isFalse());
	}

	// ---------------------------
	// Gating on what the server advertises
	// ---------------------------

	// SEP-2640, Capability Negotiation: no skills/* request without the declaration, and
	// no resources/directory/read without directoryRead: true
	@ParameterizedTest
	@EnumSource(Mode.class)
	void undeclaredSkillsAndDirectoriesAreRefusedWithoutRequest(Mode mode) {
		MockMcpClientTransport noSkills = serverWithoutSkills();
		MockMcpClientTransport noDirectories = serverWithSkills();
		Scripted explicitFalse = new Scripted(request -> Map.of(),
				discover(Map.of(SkillsSchema.DIRECTORY_READ, false)));

		assertThat(thrown(() -> api(mode, noSkills).list(null))).isInstanceOfSatisfying(
				McpUnsupportedExtensionException.class,
				ex -> assertThat(ex.extensionId()).isEqualTo(SkillsSchema.EXTENSION_ID));
		assertThat(thrown(() -> api(mode, noSkills).get(REFUNDS))).isInstanceOf(McpUnsupportedExtensionException.class);
		assertThat(thrown(() -> api(mode, noSkills).directory(DIRECTORY)))
			.isInstanceOf(McpUnsupportedExtensionException.class);
		assertThat(thrown(() -> api(mode, noDirectories).directory(DIRECTORY)))
			.isInstanceOf(McpUnsupportedExtensionException.class)
			.hasMessageContaining(SkillsSchema.DIRECTORY_READ);
		assertThat(thrown(() -> api(mode, explicitFalse).directory(DIRECTORY)))
			.isInstanceOf(McpUnsupportedExtensionException.class)
			.hasMessageContaining(SkillsSchema.DIRECTORY_READ);
		WireTap.of(noSkills).assertOnly(McpSchema.METHOD_SERVER_DISCOVER);
		WireTap.of(noDirectories).assertOnly(McpSchema.METHOD_SERVER_DISCOVER);
		explicitFalse.tap().assertOnly(McpSchema.METHOD_SERVER_DISCOVER);
	}

	@Test
	void gatingUsesTheKeptDiscoverResultUnlessTheServerDoesNotCacheIt() {
		MockMcpClientTransport cached = serverWithSkillsAndDirectoryRead();
		McpAsyncClient client = McpClient.async(cached).jsonMapper(JSON_MAPPER).build();
		MockMcpClientTransport uncached = server(true, true, 0);
		McpAsyncClient uncachedClient = McpClient.async(uncached).jsonMapper(JSON_MAPPER).build();

		client.skills().list().block(TIMEOUT);
		client.skill(REFUNDS).get().block(TIMEOUT);
		client.skillDirectory(DIRECTORY).list().block(TIMEOUT);
		uncachedClient.skills().list().block(TIMEOUT);
		uncachedClient.skill(REFUNDS).get().block(TIMEOUT);

		WireTap.of(cached).assertCount(McpSchema.METHOD_SERVER_DISCOVER, 1);
		WireTap.of(uncached)
			.assertExactly(McpSchema.METHOD_SERVER_DISCOVER, SkillsSchema.METHOD_SKILLS_LIST,
					McpSchema.METHOD_SERVER_DISCOVER, SkillsSchema.METHOD_SKILLS_GET);
	}

	// ---------------------------
	// skillFile(skill, uri): read and verify
	// ---------------------------

	record Tampered(String uri, byte[] served, Reason reason, boolean sent) {
	}

	private static Named<Tampered> tampered(String name, String uri, byte[] served, Reason reason, boolean sent) {
		return Named.of(name, new Tampered(uri, served, reason, sent));
	}

	static Stream<Named<Tampered>> tamperedReads() {
		byte[] email = utf8(EMAIL_TEXT);
		email[0] = 'd';
		return Stream.of(
				// SEP-2640, Verification on Read
				tampered("digest of a text", EMAIL, email, Reason.DIGEST, true),
				tampered("digest of a blob", LOGO, new byte[] { 0, (byte) 0xFF, 1, (byte) 0x81, 2 }, Reason.DIGEST,
						true),
				// SEP-2640, Resources, Verification on Read: the size is in bytes and not
				// in characters
				tampered("size", EMAIL, utf8(EMAIL_TEXT + "more\n"), Reason.SIZE, true),
				tampered("size of a text with the same number of characters", REFUNDS,
						utf8(REFUNDS_TEXT.replace("é", "e")), Reason.SIZE, true),
				// SEP-2640, The Acting Window and the Held Entry, Directory Reads and the
				// Held Entry: nothing is requested for an
				// unlisted file
				tampered("a file that is not listed", "skill://acme/refunds/other.md", null, Reason.UNLISTED, false),
				tampered("a file of another skill", INVOICES, null, Reason.UNLISTED, false), tampered(
						"a file of another scheme", "file:///srv/skills/notes/SKILL.md", null, Reason.UNLISTED, false));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("tamperedReads")
	void aFileThatIsNotWhatTheManifestDescribesIsRefusedWithItsReason(Tampered tampered) {
		MockMcpClientTransport transport = serverWithSkills();
		if (tampered.served() != null) {
			served.put(tampered.uri(), tampered.served());
		}

		assertThat(thrown(() -> api(Mode.ASYNC, transport).readWithoutFrontmatterCheck(refunds(), tampered.uri())))
			.isInstanceOfSatisfying(McpSkillVerificationException.class, ex -> {
				assertThat(ex.reason()).isEqualTo(tampered.reason());
				assertThat(ex.uri()).isEqualTo(tampered.uri());
			});
		if (tampered.sent()) {
			WireTap.of(transport).assertExactly(McpSchema.METHOD_RESOURCES_READ);
		}
		else {
			WireTap.of(transport).assertNothingSent();
		}
	}

	// SEP-2640, Verification on Read: the content that failed is not used; what the host
	// does next is its
	// own policy, so the client sends and checks the next read like any other
	@ParameterizedTest
	@EnumSource(Mode.class)
	void aVerificationFailureLatchesNothingWhateverAllowUnverifiedSays(Mode mode) {
		MockMcpClientTransport transport = serverWithSkills();
		Api api = api(mode, transport);
		byte[] email = utf8(EMAIL_TEXT);
		email[0] = 'd';
		served.put(EMAIL, email);

		for (boolean allow : new boolean[] { false, true }) {
			assertThat(thrown(() -> api.read(refunds(), EMAIL, false, allow))).isInstanceOfSatisfying(
					McpSkillVerificationException.class, ex -> assertThat(ex.reason()).isEqualTo(Reason.DIGEST));
		}
		assertThat(api.read(refunds(), LOGO).contents()).hasSize(1);
		assertThat(WireTap.of(transport).sent(McpSchema.METHOD_RESOURCES_READ)).hasSize(3);
	}

	// SEP-2640, Resources, Getting a Skill, Frontmatter Verification: a dynamic skill has
	// no manifest, so it is read only
	// when the host says so
	@ParameterizedTest
	@EnumSource(Mode.class)
	void aDynamicSkillIsReadOnlyWithAllowUnverified(Mode mode) {
		MockMcpClientTransport transport = serverWithSkills();
		served.put(REPORT, utf8("generated"));
		Api api = api(mode, transport);
		Skill report = api.get(REPORT).skill();

		assertThat(thrown(() -> api.readWithoutFrontmatterCheck(report, REPORT))).isInstanceOfSatisfying(
				McpSkillVerificationException.class, ex -> assertThat(ex.reason()).isEqualTo(Reason.DYNAMIC));
		WireTap.of(transport).assertNoMethod(McpSchema.METHOD_RESOURCES_READ);

		assertThat(text(api.readUnverifiedWithoutFrontmatterCheck(report, REPORT))).isEqualTo("generated");
		WireTap.of(transport).assertCount(McpSchema.METHOD_RESOURCES_READ, 1);
	}

	// A setting chained after allowUnverified() or skipFrontmatterCheck() keeps them, and
	// the _meta of the call reaches the request
	@ParameterizedTest
	@EnumSource(Mode.class)
	void theSettingsOfAReadKeepTheFlagsSetBeforeThem(Mode mode) {
		MockMcpClientTransport transport = serverWithSkills();
		served.put(REPORT, utf8("generated"));
		Map<String, Object> trace = Map.of("acme/trace", "t1");

		ReadResourceResult read = mode == Mode.SYNC ? McpClient.sync(transport)
			.jsonMapper(JSON_MAPPER)
			.build()
			.skillFile(dynamic("report"), REPORT)
			.allowUnverified()
			.skipFrontmatterCheck()
			.roundTimeout(TIMEOUT)
			.callTimeout(TIMEOUT)
			.progress(progress -> {
			})
			.meta(trace)
			.read()
				: McpClient.async(transport)
					.jsonMapper(JSON_MAPPER)
					.build()
					.skillFile(dynamic("report"), REPORT)
					.allowUnverified()
					.skipFrontmatterCheck()
					.roundTimeout(TIMEOUT)
					.callTimeout(TIMEOUT)
					.progress(progress -> Mono.empty())
					.meta(trace)
					.read()
					.block(TIMEOUT);

		assertThat(text(read)).isEqualTo("generated");
		assertThat(WireTap.of(transport).sent(McpSchema.METHOD_RESOURCES_READ)).singleElement()
			.satisfies(sent -> assertThat(sent.meta()).containsEntry("acme/trace", "t1"));
	}

	// With and without the opt-in, the root of the skill comes first
	@ParameterizedTest
	@EnumSource(Mode.class)
	void aDynamicSkillCannotReadOutsideItsRoot(Mode mode) {
		MockMcpClientTransport transport = serverWithSkills();
		Api api = api(mode, transport);
		Skill report = api.get(REPORT).skill();
		int before = WireTap.of(transport).mark();

		for (String outside : List.of("skill://other/SKILL.md", "file:///etc/passwd", REFUNDS, EMAIL, INVOICES,
				"skill://acme/report/../refunds/SKILL.md", "skill://acme/report/%2e%2e/refunds/SKILL.md",
				"skill://acme/report", "skill://acme/report/", "skill://acme/reports/SKILL.md",
				"skill://acme/report//x.md")) {
			for (boolean allow : new boolean[] { false, true }) {
				assertThat(thrown(() -> api.read(report, outside, false, allow))).as(outside)
					.isInstanceOfSatisfying(McpSkillVerificationException.class,
							ex -> assertThat(ex.reason()).isEqualTo(Reason.UNLISTED));
			}
		}

		WireTap.of(transport).assertNothingSince(before).assertNoMethod(McpSchema.METHOD_RESOURCES_READ);
	}

	record BadRead(Skill skill, String uri, Object content, boolean allowUnverified, String fragment) {
	}

	private static Named<BadRead> badRead(String name, Skill skill, String uri, Object content, boolean allow,
			String fragment) {
		return Named.of(name, new BadRead(skill, uri, content, allow, fragment));
	}

	static Stream<Named<BadRead>> badReadAnswers() {
		Map<String, Object> text = Map.of("uri", EMAIL, "text", EMAIL_TEXT);
		Map<String, Object> report = Map.of("uri", REPORT, "text", "x");
		return Stream.of(
				badRead("another uri", refunds(), EMAIL, Map.of("uri", "skill://acme/refunds/other.md", "text", "x"),
						false, "different resource"),
				badRead("no content", refunds(), EMAIL, null, false, ""),
				badRead("two contents", refunds(), EMAIL, List.of(text, text), false, "2 contents"),
				badRead("a blob that is not base64", refunds(), LOGO, Map.of("uri", LOGO, "blob", "***"), false, ""),
				badRead("another uri of a dynamic skill", dynamic("report"), REPORT,
						Map.of("uri", "skill://acme/report/other.md", "text", "x"), true, "different resource"),
				badRead("two contents of a dynamic skill", dynamic("report"), REPORT, List.of(report, report), true,
						"2 contents"));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("badReadAnswers")
	void aReadAnswerThatIsNotExactlyTheContentOfTheUriIsInvalid(BadRead bad) {
		List<?> contents = bad.content() == null ? List.of()
				: bad.content() instanceof List<?> list ? list : List.of(bad.content());
		Api api = api(Mode.ASYNC, Scripted.answering(contents(contents.toArray())));

		assertThat(thrown(() -> api.read(bad.skill(), bad.uri(), true, bad.allowUnverified())))
			.isInstanceOf(McpInvalidResultException.class)
			.hasMessageContaining(bad.fragment());
	}

	// a peer may send a null where a content belongs
	@ParameterizedTest
	@EnumSource(Mode.class)
	void aNullContentOfAReadAnswerIsInvalid(Mode mode) {
		Api api = api(mode, Scripted.answering(cacheable("contents", Arrays.asList((Object) null), 0)));

		assertThat(thrown(() -> api.read(refunds(), EMAIL, true, false))).isInstanceOf(McpInvalidResultException.class)
			.hasMessageContaining("null content");
	}

	static Stream<Named<Skill>> brokenSkills() {
		return Stream.of(
				Named.of("a file outside the skill",
						skill(REFUNDS, REFUNDS_FRONTMATTER,
								SkillResources
									.files(List.of(file(REFUNDS, REFUNDS_TEXT), file("file:///etc/passwd", "x"))))),
				Named.of("a traversal", skill(REFUNDS, REFUNDS_FRONTMATTER,
						SkillResources.files(
								List.of(file(REFUNDS, REFUNDS_TEXT), file("skill://acme/refunds/../../etc/x", "x"))))),
				Named.of("resources that are neither an array nor dynamic", brokenResources()));
	}

	private static Skill brokenResources() {
		try {
			return JSON_MAPPER.readValue("{\"uri\":\"" + REFUNDS
					+ "\",\"frontmatter\":{\"name\":\"refunds\",\"description\":\"Process refunds\"},\"resources\":\"everything\"}",
					Skill.class);
		}
		catch (IOException ex) {
			throw new IllegalStateException(ex);
		}
	}

	// the skill is checked on every call, and before any request
	@ParameterizedTest(name = "{0}")
	@MethodSource("brokenSkills")
	void skillFileRefusesABrokenSkillOnEveryCallBeforeAnyRequest(Skill broken) {
		MockMcpClientTransport transport = serverWithSkills();
		for (Mode mode : Mode.values()) {
			Api api = api(mode, transport);
			for (int i = 0; i < 3; i++) {
				assertThat(thrown(() -> api.read(broken, REFUNDS))).isInstanceOf(IllegalArgumentException.class)
					.hasMessageContaining("not valid");
			}
		}
		WireTap.of(transport).assertNothingSent();
	}

	// ---------------------------
	// SKILL.md: its frontmatter must equal the listed one (the rules of the comparison
	// are in SkillVerifierTests)
	// ---------------------------

	// SEP-2640, Frontmatter Verification
	@ParameterizedTest
	@EnumSource(Mode.class)
	void aFrontmatterThatEqualsTheListedOneIsLoadedAndOneThatDiffersIsRefused(Mode mode) {
		MockMcpClientTransport transport = serverWithSkills();
		List<String> parsed = new ArrayList<>();
		Api equal = api(mode, transport, markdown -> {
			parsed.add(markdown);
			return REFUNDS_FRONTMATTER;
		});
		Map<String, Object> added = new LinkedHashMap<>(REFUNDS_FRONTMATTER);
		added.put("allowed-tools", "Bash");
		Api differing = api(mode, transport, markdown -> added);

		assertThat(text(equal.read(refunds(), REFUNDS))).isEqualTo(REFUNDS_TEXT);
		// the text that was read, decoded as UTF-8, is what the parser sees
		assertThat(parsed).containsExactly(REFUNDS_TEXT);
		assertThat(thrown(() -> differing.read(refunds(), REFUNDS)))
			.isInstanceOfSatisfying(McpSkillVerificationException.class, ex -> {
				assertThat(ex.reason()).isEqualTo(Reason.FRONTMATTER);
				assertThat(ex.uri()).isEqualTo(REFUNDS);
			})
			.hasMessageContaining("allowed-tools");
	}

	@ParameterizedTest
	@EnumSource(Mode.class)
	void withoutAParserASkillMdFailsBeforeAnyRequestUnlessTheCheckIsSkipped(Mode mode) {
		MockMcpClientTransport transport = serverWithSkills();
		Api api = api(mode, transport);
		String variant = "SKILL://Acme/refunds/%53KILL.md";

		for (String uri : List.of(REFUNDS, variant)) {
			assertThat(thrown(() -> api.read(refunds(), uri))).isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("skillFrontmatterParser")
				.hasMessageContaining("skipFrontmatterCheck");
		}
		WireTap.of(transport).assertNoMethod(McpSchema.METHOD_RESOURCES_READ);
		assertThat(text(api.readWithoutFrontmatterCheck(refunds(), REFUNDS))).isEqualTo(REFUNDS_TEXT);
	}

	@ParameterizedTest
	@EnumSource(Mode.class)
	void onlyASkillMdWhoseDigestIsRightIsParsed(Mode mode) {
		MockMcpClientTransport transport = serverWithSkills();
		Api never = api(mode, transport, markdown -> {
			throw new AssertionError("only a SKILL.md that passed its digest is parsed");
		});
		served.put(REFUNDS, utf8(REFUNDS_TEXT.replace("refunds", "refundz")));

		assertThat(never.read(refunds(), EMAIL).contents()).hasSize(1);
		assertThat(never.read(refunds(), LOGO).contents()).hasSize(1);
		// the digest is checked before the frontmatter, also when the check is skipped
		for (boolean skip : new boolean[] { false, true }) {
			assertThat(thrown(() -> never.read(refunds(), REFUNDS, skip, false))).isInstanceOfSatisfying(
					McpSkillVerificationException.class, ex -> assertThat(ex.reason()).isEqualTo(Reason.DIGEST));
		}
		served.put(REFUNDS, utf8(REFUNDS_TEXT));
		assertThat(never.readWithoutFrontmatterCheck(refunds(), REFUNDS).contents()).hasSize(1);
	}

	@ParameterizedTest
	@EnumSource(Mode.class)
	void theSkillMdOfADynamicSkillIsCheckedToo(Mode mode) {
		MockMcpClientTransport transport = serverWithSkills();
		served.put(REPORT, utf8("---\nname: report\ndescription: Reports\n---\n"));
		Api wrong = api(mode, transport, markdown -> Map.of("name", "report", "description", "Other"));
		Api right = api(mode, transport, markdown -> Map.of("name", "report", "description", "Reports"));

		assertThat(thrown(() -> wrong.readUnverified(dynamic("report"), REPORT))).isInstanceOfSatisfying(
				McpSkillVerificationException.class, ex -> assertThat(ex.reason()).isEqualTo(Reason.FRONTMATTER));
		assertThat(right.readUnverified(dynamic("report"), REPORT).contents()).hasSize(1);
		assertThat(thrown(() -> api(mode, transport).readUnverified(dynamic("report"), REPORT)))
			.isInstanceOf(IllegalStateException.class);
	}

	// the client normalises both frontmatters through ITS mapper
	@ParameterizedTest
	@EnumSource(Mode.class)
	void theFrontmattersAreNormalisedThroughTheMapperOfTheClient(Mode mode) {
		MockMcpClientTransport transport = serverWithSkills();
		Map<String, Object> parsed = new LinkedHashMap<>(REFUNDS_FRONTMATTER);
		parsed.put("owner", null);

		assertThat(thrown(() -> api(mode, transport, markdown -> parsed).read(refunds(), REFUNDS)))
			.isInstanceOf(McpSkillVerificationException.class);
		assertThat(api(mode, transport, markdown -> parsed, nonNullMapper()).read(refunds(), REFUNDS).contents())
			.hasSize(1);
	}

	// ---------------------------
	// Exceptions
	// ---------------------------

	// SEP-2640, Error Handling
	@Test
	void verificationExceptionIsAClientException() {
		McpSkillVerificationException failure = new McpSkillVerificationException(Reason.DIGEST, EMAIL, "message");

		assertThat(failure).isInstanceOf(McpClientException.class).hasMessage("message");
		assertThat(failure.reason()).isEqualTo(Reason.DIGEST);
		assertThat(failure.uri()).isEqualTo(EMAIL);
		assertThat(Reason.values()).containsExactly(Reason.UNLISTED, Reason.DYNAMIC, Reason.SIZE, Reason.DIGEST,
				Reason.FRONTMATTER);
	}

}
