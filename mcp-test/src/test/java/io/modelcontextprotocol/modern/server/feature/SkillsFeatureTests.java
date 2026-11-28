/*
 * Copyright 2026-2026 the original author or authors.
 */

package io.modelcontextprotocol.modern.server.feature;

import ch.qos.logback.classic.Level;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Stream;

import ch.qos.logback.classic.spi.ILoggingEvent;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.modern.JsonRpc.JSONRPCRequest;
import io.modelcontextprotocol.modern.JsonRpc.JSONRPCResponse;
import io.modelcontextprotocol.modern.McpException;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.McpSchema.CacheScope;
import io.modelcontextprotocol.modern.McpSchema.ErrorCodes;
import io.modelcontextprotocol.modern.McpSchema.Resource;
import io.modelcontextprotocol.modern.McpSchema.Result;
import io.modelcontextprotocol.modern.SkillsSchema;
import io.modelcontextprotocol.modern.SkillsSchema.Skill;
import io.modelcontextprotocol.modern.SkillsSchema.SkillResource;
import io.modelcontextprotocol.modern.SkillsSchema.SkillResources;
import io.modelcontextprotocol.modern.server.McpAsyncResponse;
import io.modelcontextprotocol.modern.server.McpFeature;
import io.modelcontextprotocol.modern.server.McpRequestContext;
import io.modelcontextprotocol.modern.server.McpServer;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import reactor.core.publisher.Mono;

import static io.modelcontextprotocol.modern.SkillsTestFixtures.DIRECTORY;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.EMAIL;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.NOT_SKILL_MD_URIS;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.REFUNDS;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.REFUNDS_FRONTMATTER;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.REFUNDS_TEXT;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.UNSAFE_DIRECTORY_URIS;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.dynamic;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.file;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.logged;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.otherRefunds;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.refunds;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.skill;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.skillNamed;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.utf8;
import static io.modelcontextprotocol.modern.SkillsTestFixtures.warnings;
import static io.modelcontextprotocol.modern.server.ModernTestFixtures.SERVER_INFO;
import static io.modelcontextprotocol.modern.server.ModernTestFixtures.meta;
import static io.modelcontextprotocol.modern.server.ModernTestFixtures.respond;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

class SkillsFeatureTests {

	/** An empty ResourcesFeature, which every server with Skills registers. */
	private static McpAsyncResourceRepository noResources() {
		return new McpAsyncResourceRepository() {
			@Override
			public Mono<ResourcesPage> list(McpRequestContext ctx, String cursor) {
				return Mono.just(ResourcesPage.of(List.of()));
			}

			@Override
			public Mono<McpAsyncResource> find(McpRequestContext ctx, String uri) {
				return Mono.empty();
			}
		};
	}

	private static McpServer server(McpAsyncSkillRepository repository) {
		return server(SkillsFeature.ofAsync(repository, McpJsonDefaults.getMapper(), 0L, CacheScope.PRIVATE));
	}

	private static McpServer server(SkillsFeature feature) {
		return McpServer.builder()
			.serverInfo(SERVER_INFO)
			.feature(ResourcesFeature.ofAsync(noResources()))
			.feature(feature)
			.build();
	}

	/** Lists the pages that {@code list} makes and serves {@code skills} by URI. */
	private static McpAsyncSkillRepository repository(Function<String, SkillsPage> list, Map<String, Skill> skills) {
		return new McpAsyncSkillRepository() {
			@Override
			public Mono<SkillsPage> list(McpRequestContext ctx, String cursor) {
				return Mono.fromSupplier(() -> list.apply(cursor));
			}

			@Override
			public Mono<Skill> find(McpRequestContext ctx, String uri) {
				return Mono.justOrEmpty(skills.get(uri));
			}
		};
	}

	private static McpAsyncSkillRepository repository(Skill... listed) {
		Map<String, Skill> skills = new LinkedHashMap<>();
		Arrays.stream(listed).forEach(skill -> skills.put(skill.uri(), skill));
		return repository(cursor -> SkillsPage.of(List.copyOf(skills.values())), skills);
	}

	/** {@code delegate}, which reads directories through {@code readDirectory}. */
	private static McpAsyncSkillRepository withDirectories(McpAsyncSkillRepository delegate,
			Function<String, ResourcesPage> readDirectory) {
		return new McpAsyncSkillRepository() {
			@Override
			public Mono<SkillsPage> list(McpRequestContext ctx, String cursor) {
				return delegate.list(ctx, cursor);
			}

			@Override
			public Mono<Skill> find(McpRequestContext ctx, String uri) {
				return delegate.find(ctx, uri);
			}

			@Override
			public boolean supportsDirectoryRead() {
				return true;
			}

			@Override
			public Mono<ResourcesPage> readDirectory(McpRequestContext ctx, String uri, String cursor) {
				return Mono.justOrEmpty(readDirectory.apply(uri + (cursor != null ? "?" + cursor : "")));
			}
		};
	}

	private static McpAsyncSkillRepository withDirectories() {
		return withDirectories(repository(refunds()), uri -> null);
	}

	private static McpSyncSkillRepository syncRepository(boolean directories) {
		return new McpSyncSkillRepository() {
			@Override
			public SkillsPage list(McpRequestContext ctx, String cursor) {
				return SkillsPage.of(List.of(refunds()));
			}

			@Override
			public Skill find(McpRequestContext ctx, String uri) {
				return REFUNDS.equals(uri) ? refunds() : null;
			}

			@Override
			public boolean supportsDirectoryRead() {
				return directories;
			}

			@Override
			public ResourcesPage readDirectory(McpRequestContext ctx, String uri, String cursor) {
				return DIRECTORY.equals(uri) ? ResourcesPage.of(List.of(Resource.builder(EMAIL, "email.md").build()))
						: null;
			}
		};
	}

	private static JSONRPCResponse call(McpServer server, String method, Object... params) {
		Map<String, Object> map = new LinkedHashMap<>();
		map.put("_meta", meta());
		for (int i = 0; i < params.length; i += 2) {
			map.put((String) params[i], params[i + 1]);
		}
		return respond(server, new JSONRPCRequest(method, 1, map)).block();
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> result(JSONRPCResponse response) {
		assertThat(response.error()).isNull();
		return (Map<String, Object>) response.result();
	}

	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> maps(Object list) {
		return (List<Map<String, Object>>) list;
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> extensions(McpServer server) {
		Map<String, Object> capabilities = (Map<String, Object>) result(call(server, McpSchema.METHOD_SERVER_DISCOVER))
			.get("capabilities");
		return (Map<String, Object>) capabilities.get("extensions");
	}

	// ---------------------------
	// Negotiation
	// ---------------------------

	record Negotiation(SkillsFeature feature, Map<String, Object> settings, Set<String> methods) {
	}

	private static Named<Negotiation> negotiation(String name, SkillsFeature feature, boolean directories) {
		Set<String> methods = directories
				? Set.of(SkillsSchema.METHOD_SKILLS_LIST, SkillsSchema.METHOD_SKILLS_GET,
						SkillsSchema.METHOD_RESOURCES_DIRECTORY_READ)
				: Set.of(SkillsSchema.METHOD_SKILLS_LIST, SkillsSchema.METHOD_SKILLS_GET);
		return Named.of(name,
				new Negotiation(feature, directories ? Map.of(SkillsSchema.DIRECTORY_READ, true) : Map.of(), methods));
	}

	static Stream<Named<Negotiation>> negotiations() {
		return Stream.of(negotiation("async", SkillsFeature.ofAsync(repository(refunds())), false),
				negotiation("async with directory read", SkillsFeature.ofAsync(withDirectories()), true),
				negotiation("sync", SkillsFeature.ofSync(syncRepository(false)), false),
				negotiation("sync with directory read", SkillsFeature.ofSync(syncRepository(true)), true));
	}

	// SEP-2640, Capability Negotiation: the settings and the methods come from one answer
	// of the repository, so they can't diverge
	@ParameterizedTest(name = "{0}")
	@MethodSource("negotiations")
	void discoverAdvertisesTheExtensionAndTheMethodsFollowTheDirectoryRead(Negotiation negotiation) {
		assertThat(extensions(server(negotiation.feature())))
			.isEqualTo(Map.of(SkillsSchema.EXTENSION_ID, negotiation.settings()));
		assertThat(negotiation.feature().methods()).isEqualTo(negotiation.methods());
	}

	// SEP-2640, Capability Negotiation: a server with Skills also declares resources
	static Stream<Named<SkillsFeature>> features() {
		return Stream.of(Named.of("async", SkillsFeature.ofAsync(repository(refunds()))),
				Named.of("sync", SkillsFeature.ofSync(syncRepository(false))));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("features")
	void skillsWithoutResourcesFailsBuildInEitherOrderOfRegistration(SkillsFeature feature) {
		McpSchema.ServerCapabilities without = McpSchema.ServerCapabilities.builder().build();
		McpSchema.ServerCapabilities with = McpSchema.ServerCapabilities.builder().resources(false, false).build();
		String message = "The Skills extension requires the resources capability: register a ResourcesFeature that "
				+ "serves the skill files";
		McpFeature resources = ResourcesFeature.ofAsync(noResources());

		assertThatThrownBy(() -> feature.validate(without)).isInstanceOf(IllegalStateException.class)
			.hasMessage(message);
		feature.validate(with);
		assertThatThrownBy(McpServer.builder().serverInfo(SERVER_INFO).feature(feature)::build)
			.isInstanceOf(IllegalStateException.class)
			.hasMessage(message);
		assertThat(extensions(McpServer.builder().serverInfo(SERVER_INFO).feature(feature).feature(resources).build()))
			.containsKey(SkillsSchema.EXTENSION_ID);
		assertThat(extensions(McpServer.builder().serverInfo(SERVER_INFO).feature(resources).feature(feature).build()))
			.containsKey(SkillsSchema.EXTENSION_ID);
	}

	@Test
	void featureClaimingResourcesDirectoryReadTwiceFailsBuild() {
		McpFeature other = new McpFeature() {
			@Override
			public Set<String> methods() {
				return Set.of(SkillsSchema.METHOD_RESOURCES_DIRECTORY_READ);
			}

			@Override
			public Mono<? extends McpAsyncResponse<? extends Result>> handle(McpRequestContext ctx, Object params) {
				return Mono.empty();
			}
		};

		assertThatThrownBy(() -> McpServer.builder()
			.serverInfo(SERVER_INFO)
			.feature(ResourcesFeature.ofAsync(noResources()))
			.feature(SkillsFeature.ofAsync(withDirectories()))
			.feature(other)
			.build()).isInstanceOf(IllegalStateException.class).hasMessageContaining("resources/directory/read");
	}

	// ---------------------------
	// skills/list
	// ---------------------------

	// SEP-2640, Listing Skills, Getting a Skill
	@Test
	void listReturnsSkillsWithFeatureCacheDefaults() {
		McpServer server = server(SkillsFeature.ofAsync(repository(refunds(), skillNamed("billing"), dynamic("daily")),
				McpJsonDefaults.getMapper(), 300_000L, CacheScope.PUBLIC));

		Map<String, Object> result = result(call(server, SkillsSchema.METHOD_SKILLS_LIST));

		assertThat(result).containsEntry("resultType", "complete")
			.containsEntry("ttlMs", 300_000L)
			.containsEntry("cacheScope", "public")
			.doesNotContainKey("nextCursor");
		List<Map<String, Object>> skills = maps(result.get("skills"));
		assertThat(skills).extracting(skill -> skill.get("uri"))
			.containsExactly(REFUNDS, "skill://acme/billing/SKILL.md", "skill://acme/daily/SKILL.md");
		assertThat(skills.get(0)).containsEntry("frontmatter", REFUNDS_FRONTMATTER);
		assertThat(maps(skills.get(0).get("resources"))).hasSize(3)
			.first()
			.satisfies(entry -> assertThat(entry).containsEntry("uri", REFUNDS)
				.containsEntry("size", (long) utf8(REFUNDS_TEXT).length)
				.containsEntry("digest", SkillResource.digest(utf8(REFUNDS_TEXT))));
		assertThat(skills.get(2)).containsEntry("resources", "dynamic");
	}

	// SEP-2640, Listing Skills
	@Test
	void listPassesTheCursorAndLetsThePageOverrideTheCacheHints() {
		List<String> cursors = new ArrayList<>();
		McpServer server = server(SkillsFeature.ofAsync(repository(cursor -> {
			cursors.add(cursor);
			return cursor == null ? new SkillsPage(List.of(refunds()), "page-2", 5L, CacheScope.PRIVATE)
					: SkillsPage.of(List.of(skillNamed("billing")));
		}, Map.of()), McpJsonDefaults.getMapper(), 300_000L, CacheScope.PUBLIC));

		Map<String, Object> first = result(call(server, SkillsSchema.METHOD_SKILLS_LIST));
		Map<String, Object> second = result(call(server, SkillsSchema.METHOD_SKILLS_LIST, "cursor", "page-2"));

		assertThat(first).containsEntry("nextCursor", "page-2")
			.containsEntry("ttlMs", 5L)
			.containsEntry("cacheScope", "private");
		assertThat(second).doesNotContainKey("nextCursor").containsEntry("ttlMs", 300_000L);
		assertThat(cursors).containsExactly(null, "page-2");
	}

	@Test
	void listFailureIsAnsweredWithItsError() {
		McpServer server = server(new McpAsyncSkillRepository() {
			@Override
			public Mono<SkillsPage> list(McpRequestContext ctx, String cursor) {
				return Mono.error(McpException.invalidParams("Unknown cursor: " + cursor));
			}

			@Override
			public Mono<Skill> find(McpRequestContext ctx, String uri) {
				return Mono.empty();
			}
		});

		JSONRPCResponse response = call(server, SkillsSchema.METHOD_SKILLS_LIST, "cursor", "bogus");

		assertThat(response.error().code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
		assertThat(response.error().message()).isEqualTo("Unknown cursor: bogus");
	}

	private static Skill bad(String uri) {
		return skill(uri, Map.of(), SkillResources.dynamic());
	}

	static Stream<Named<Skill>> invalidSkills() {
		Map<String, Object> frontmatter = REFUNDS_FRONTMATTER;
		return Stream.of(
				Named.of("bad digest format",
						skill(REFUNDS, frontmatter,
								SkillResources.files(List.of(new SkillResource(REFUNDS, "sha256:ABC", 1L))))),
				Named.of("SKILL.md missing from the manifest",
						skill(REFUNDS, frontmatter,
								SkillResources.files(List.of(file("skill://acme/refunds/other.md", "x"))))),
				Named.of("name differs from the last URI segment",
						skill(REFUNDS, Map.of("name", "returns", "description", "d"),
								SkillResources.files(List.of(file(REFUNDS, "x"))))),
				Named.of("file outside the skill",
						skill(REFUNDS, frontmatter,
								SkillResources
									.files(List.of(file(REFUNDS, "x"), file("skill://acme/other/x.md", "x"))))),
				Named.of("duplicate manifest entry",
						skill(REFUNDS, frontmatter,
								SkillResources.files(List.of(file(REFUNDS, "x"), file(REFUNDS, "x"))))),
				Named.of("no description",
						skill(REFUNDS, Map.of("name", "refunds"), SkillResources.files(List.of(file(REFUNDS, "x"))))));
	}

	// SEP-2640, Error Handling
	@ParameterizedTest(name = "{0}")
	@MethodSource("invalidSkills")
	void invalidRepositoryEntryIsSkippedInTheListingAndInternalErrorOnGet(Skill invalid) {
		McpServer server = server(repository(invalid));

		List<String> warnings = warnings(SkillsFeature.class,
				() -> assertThat(maps(result(call(server, SkillsSchema.METHOD_SKILLS_LIST)).get("skills"))).isEmpty());

		assertThat(warnings).singleElement().asString().contains("breaks SEP-2640").contains(invalid.uri());
		// skills/get has no other skill to protect, so it stays an internal error
		assertThat(call(server, SkillsSchema.METHOD_SKILLS_GET, "uri", invalid.uri()).error().code())
			.isEqualTo(ErrorCodes.INTERNAL_ERROR);
	}

	// SEP-2640, Names, Listing Skills: one bad entry must not fail the list; the first of
	// two entries with the same canonical URI is kept
	@Test
	void invalidNullAndDuplicateEntriesAreDroppedWithOneWarningEach() {
		Skill sameUri = Skill
			.builder(REFUNDS, Map.of("name", "refunds", "description", "The second"),
					SkillResources.files(List.of(file(REFUNDS, "two"))))
			.build();
		Skill escapeVariant = Skill
			.builder("SKILL://ACME/refunds/SKILL.md", REFUNDS_FRONTMATTER,
					SkillResources.files(List.of(file("SKILL://ACME/refunds/SKILL.md", REFUNDS_TEXT))))
			.build();
		Skill other = skillNamed("other");
		List<Skill> page = Arrays.asList(bad("skill://acme/bad-one/SKILL.md"), null, refunds(), sameUri, escapeVariant,
				other, bad("skill://acme/bad-two/SKILL.md"));
		McpServer server = server(repository(cursor -> new SkillsPage(page, "next", null, null), Map.of()));

		List<Map<String, Object>> listed = new ArrayList<>();
		List<String> warnings = warnings(SkillsFeature.class, () -> {
			Map<String, Object> result = result(call(server, SkillsSchema.METHOD_SKILLS_LIST));
			listed.addAll(maps(result.get("skills")));
			assertThat(result).containsEntry("nextCursor", "next");
		});

		assertThat(listed).extracting(entry -> entry.get("uri")).containsExactly(REFUNDS, other.uri());
		assertThat(listed.get(0)).containsEntry("frontmatter", REFUNDS_FRONTMATTER);
		assertThat(warnings).hasSize(5);
		assertThat(warnings).anySatisfy(warning -> assertThat(warning).contains("bad-one", "breaks SEP-2640"))
			.anySatisfy(warning -> assertThat(warning).contains("bad-two", "breaks SEP-2640"))
			.anySatisfy(warning -> assertThat(warning).contains("null"))
			.anySatisfy(warning -> assertThat(warning).contains("listed twice", REFUNDS));
		assertThat(warnings).filteredOn(warning -> warning.contains("listed twice")).hasSize(2);
	}

	// SEP-2640, Names: names are not unique across URIs, so two valid skills with one
	// name are both
	// listed and both served
	@Test
	void twoSkillsWithTheSameNameAreBothListedAndServed() {
		McpServer server = server(repository(refunds(), otherRefunds()));

		List<Map<String, Object>> listed = maps(result(call(server, SkillsSchema.METHOD_SKILLS_LIST)).get("skills"));

		assertThat(listed).extracting(entry -> entry.get("uri")).containsExactly(REFUNDS, otherRefunds().uri());
		for (Skill skill : List.of(refunds(), otherRefunds())) {
			assertThat(result(call(server, SkillsSchema.METHOD_SKILLS_GET, "uri", skill.uri())).get("skill"))
				.asInstanceOf(InstanceOfAssertFactories.MAP)
				.containsEntry("uri", skill.uri());
		}
	}

	// ---------------------------
	// skills/get
	// ---------------------------

	// SEP-2640, Resource Mapping, Getting a Skill
	@Test
	void getReturnsAnUnlistedSkillWithTheFeatureCacheDefaults() {
		McpServer server = server(
				SkillsFeature.ofAsync(repository(cursor -> SkillsPage.of(List.of()), Map.of(REFUNDS, refunds())),
						McpJsonDefaults.getMapper(), 60_000L, CacheScope.PUBLIC));

		Map<String, Object> result = result(call(server, SkillsSchema.METHOD_SKILLS_GET, "uri", REFUNDS));

		assertThat(result).containsEntry("resultType", "complete")
			.containsEntry("ttlMs", 60_000L)
			.containsEntry("cacheScope", "public");
		assertThat(result.get("skill")).asInstanceOf(InstanceOfAssertFactories.MAP).containsEntry("uri", REFUNDS);
	}

	@Test
	void getAnsweredWithAnEscapeVariantOfTheRequestedUriIsTheSameSkill() {
		Skill variant = Skill
			.builder("SKILL://ACME/refunds/SKILL.md", REFUNDS_FRONTMATTER,
					SkillResources.files(List.of(file("SKILL://ACME/refunds/SKILL.md", REFUNDS_TEXT))))
			.build();
		McpServer server = server(repository(cursor -> SkillsPage.of(List.of()), Map.of(REFUNDS, variant)));

		assertThat(result(call(server, SkillsSchema.METHOD_SKILLS_GET, "uri", REFUNDS))).containsKey("skill");
	}

	record Request(String method, String uri) {
	}

	private static Named<Request> request(String method, String uri) {
		return Named.of(method + " " + (uri.length() > 40 ? uri.substring(0, 40) + "..." : uri),
				new Request(method, uri));
	}

	// SEP-2640, Resource Mapping, Getting a Skill, Reading Directories, Error Handling:
	// an unknown skill or
	// directory is invalid params, with its URI in the data and never in the message
	static Stream<Named<Request>> unknownTargets() {
		String hostile = "skill://acme/x\u202E\u200B\r\n" + "y".repeat(1 << 20) + "/SKILL.md";
		return Stream.of(request(SkillsSchema.METHOD_SKILLS_GET, "skill://acme/missing/SKILL.md"),
				request(SkillsSchema.METHOD_SKILLS_GET, hostile),
				request(SkillsSchema.METHOD_RESOURCES_DIRECTORY_READ, "skill://acme/refunds/nope"),
				request(SkillsSchema.METHOD_RESOURCES_DIRECTORY_READ, hostile));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("unknownTargets")
	void anUnknownSkillOrDirectoryIsInvalidParamsWithTheUriInTheDataOnly(Request request) {
		McpServer server = server(withDirectories());

		JSONRPCResponse response = call(server, request.method(), "uri", request.uri());

		assertThat(response.error().code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
		assertThat(response.error().data()).isEqualTo(Map.of("uri", request.uri()));
		assertThat(response.error().message()).doesNotContain(request.uri(), "yyyy", "\r", "\n");
		assertThat(response.error().message().length()).isLessThan(100);
	}

	record ErrorCase(McpServer server, String method, Object[] params, int code) {
	}

	private static Named<ErrorCase> error(String name, McpServer server, String method, int code, Object... params) {
		return Named.of(name, new ErrorCase(server, method, params, code));
	}

	static Stream<Named<ErrorCase>> errorCases() {
		return Stream.of(
				// SEP-2640, Error Handling
				error("get without a uri", server(repository(refunds())), SkillsSchema.METHOD_SKILLS_GET,
						ErrorCodes.INVALID_PARAMS),
				error("directory read without a uri", server(withDirectories()),
						SkillsSchema.METHOD_RESOURCES_DIRECTORY_READ, ErrorCodes.INVALID_PARAMS),
				// SEP-2640, Error Handling
				error("directory read when unsupported", server(repository(refunds())),
						SkillsSchema.METHOD_RESOURCES_DIRECTORY_READ, ErrorCodes.METHOD_NOT_FOUND, "uri", DIRECTORY),
				// SEP-2640, Error Handling
				error("get answered with another skill",
						server(repository(cursor -> SkillsPage.of(List.of()),
								Map.of("skill://acme/billing/SKILL.md", refunds()))),
						SkillsSchema.METHOD_SKILLS_GET, ErrorCodes.INTERNAL_ERROR, "uri",
						"skill://acme/billing/SKILL.md"));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("errorCases")
	void aBadRequestOrAnswerIsTheErrorOfItsKind(ErrorCase error) {
		assertThat(call(error.server(), error.method(), error.params()).error().code()).isEqualTo(error.code());
	}

	// ---------------------------
	// resources/directory/read
	// ---------------------------

	// SEP-2640, Capability Negotiation, Reading Directories
	@Test
	void directoryReadReturnsChildrenWithCursorAndCacheDefaults() {
		McpServer server = server(
				SkillsFeature
					.ofAsync(
							withDirectories(repository(refunds()),
									key -> new ResourcesPage(List.of(
											Resource.builder(EMAIL, "email.md").mimeType("text/markdown").build(),
											Resource.builder(DIRECTORY + "/nested", "nested")
												.mimeType(SkillsSchema.DIRECTORY_MIME_TYPE)
												.build()),
											key.contains("?") ? null : "next", null, null)),
							McpJsonDefaults.getMapper(), 300_000L, CacheScope.PUBLIC));

		Map<String, Object> first = result(
				call(server, SkillsSchema.METHOD_RESOURCES_DIRECTORY_READ, "uri", DIRECTORY));
		Map<String, Object> second = result(
				call(server, SkillsSchema.METHOD_RESOURCES_DIRECTORY_READ, "uri", DIRECTORY, "cursor", "next"));

		assertThat(first).containsEntry("resultType", "complete")
			.containsEntry("nextCursor", "next")
			.containsEntry("ttlMs", 300_000L)
			.containsEntry("cacheScope", "public");
		assertThat(maps(first.get("resources"))).extracting(child -> child.get("name"), child -> child.get("mimeType"))
			.containsExactly(tuple("email.md", "text/markdown"), tuple("nested", "inode/directory"));
		assertThat(second).doesNotContainKey("nextCursor");
	}

	// SEP-2640, Reading Directories
	@Test
	void directoryReadLetsThePageOverrideTheCacheHints() {
		McpServer server = server(SkillsFeature.ofAsync(
				withDirectories(repository(refunds()),
						key -> new ResourcesPage(List.of(), null, 7L, CacheScope.PRIVATE)),
				McpJsonDefaults.getMapper(), 300_000L, CacheScope.PUBLIC));

		assertThat(result(call(server, SkillsSchema.METHOD_RESOURCES_DIRECTORY_READ, "uri", DIRECTORY)))
			.containsEntry("ttlMs", 7L)
			.containsEntry("cacheScope", "private");
	}

	// SEP-2640, Reading Directories
	@Test
	void directoryReadOfAnEmptyDirectoryIsAnEmptyResourcesArray() {
		McpServer server = server(
				withDirectories(repository(refunds()), key -> new ResourcesPage(List.of(), null, null, null)));

		assertThat(result(call(server, SkillsSchema.METHOD_RESOURCES_DIRECTORY_READ, "uri", DIRECTORY)))
			.containsEntry("resultType", "complete")
			.containsEntry("resources", List.of())
			.doesNotContainKey("nextCursor");
	}

	static Stream<Named<List<Resource>>> nonconformingChildren() {
		Resource email = Resource.builder(EMAIL, "email.md").mimeType("text/markdown").build();
		return Stream.of(
				Named.of("not within the directory",
						List.of(Resource.builder("skill://acme/refunds/other.md", "other.md")
							.mimeType("text/markdown")
							.build())),
				Named.of("a descendant and not a child", List
					.of(Resource.builder(DIRECTORY + "/a/deep.md", "deep.md").mimeType("text/markdown").build())),
				Named.of("the directory itself", List
					.of(Resource.builder(DIRECTORY, "examples").mimeType(SkillsSchema.DIRECTORY_MIME_TYPE).build())),
				Named.of("a dot segment", List
					.of(Resource.builder(DIRECTORY + "/..", "..").mimeType(SkillsSchema.DIRECTORY_MIME_TYPE).build())),
				Named.of("listed twice", List.of(email, email)));
	}

	// SEP-2640, Reading Directories, Error Handling
	@ParameterizedTest(name = "{0}")
	@MethodSource("nonconformingChildren")
	void directoryReadOfNonconformingChildrenIsInternalError(List<Resource> children) {
		McpServer server = server(
				withDirectories(repository(refunds()), key -> new ResourcesPage(children, null, null, null)));

		JSONRPCResponse response = call(server, SkillsSchema.METHOD_RESOURCES_DIRECTORY_READ, "uri", DIRECTORY);

		assertThat(response.error().code()).isEqualTo(ErrorCodes.INTERNAL_ERROR);
		assertThat(response.error().message()).isEqualTo("Internal error");
	}

	/**
	 * A repository that counts what it is asked and answers every directory and no skill.
	 */
	private static final class CountingRepository implements McpAsyncSkillRepository {

		final AtomicInteger finds = new AtomicInteger();

		final AtomicInteger directories = new AtomicInteger();

		@Override
		public Mono<SkillsPage> list(McpRequestContext ctx, String cursor) {
			return Mono.just(SkillsPage.of(List.of()));
		}

		@Override
		public Mono<Skill> find(McpRequestContext ctx, String uri) {
			this.finds.incrementAndGet();
			return Mono.empty();
		}

		@Override
		public boolean supportsDirectoryRead() {
			return true;
		}

		@Override
		public Mono<ResourcesPage> readDirectory(McpRequestContext ctx, String uri, String cursor) {
			this.directories.incrementAndGet();
			return Mono.just(ResourcesPage.of(List.of()));
		}

	}

	static Stream<Arguments> unsafeUris() {
		return Stream.concat(NOT_SKILL_MD_URIS.stream().map(uri -> Arguments.of(SkillsSchema.METHOD_SKILLS_GET, uri)),
				UNSAFE_DIRECTORY_URIS.stream()
					.map(uri -> Arguments.of(SkillsSchema.METHOD_RESOURCES_DIRECTORY_READ, uri)));
	}

	// SEP-2640, Getting a Skill, Directory Resources, Reading Directories: the URI is the
	// client's, so the repository, which may
	// map it onto a directory, is asked only about a URI that names a SKILL.md of a safe
	// skill root, or a safe directory; the answer would be judged against the very URI
	// that the client chose, so only the request can refuse it
	@ParameterizedTest(name = "{0} {1}")
	@MethodSource("unsafeUris")
	void anUnsafeUriIsInvalidParamsAndTheRepositoryIsNeverAsked(String method, String uri) {
		CountingRepository repository = new CountingRepository();

		JSONRPCResponse response = call(server(repository), method, "uri", uri);

		assertThat(response.error().code()).isEqualTo(ErrorCodes.INVALID_PARAMS);
		assertThat(response.error().data()).isEqualTo(Map.of("uri", uri));
		// AssertJ refuses an empty needle, and no message contains NUL
		assertThat(response.error().message()).doesNotContain(uri.isEmpty() ? "\0" : uri);
		assertThat(repository.finds).hasValue(0);
		assertThat(repository.directories).hasValue(0);
	}

	@Test
	void theRepositoryIsAskedAboutASafeSkillMdAndASafeDirectory() {
		CountingRepository repository = new CountingRepository();
		McpServer server = server(repository);

		assertThat(call(server, SkillsSchema.METHOD_SKILLS_GET, "uri", REFUNDS).error().code())
			.isEqualTo(ErrorCodes.INVALID_PARAMS);
		assertThat(result(call(server, SkillsSchema.METHOD_RESOURCES_DIRECTORY_READ, "uri", DIRECTORY)))
			.containsKey("resources");

		assertThat(repository.finds).hasValue(1);
		assertThat(repository.directories).hasValue(1);
	}

	// ---------------------------
	// Log hygiene
	// ---------------------------

	// What a peer sent is written with every character outside printable ASCII as a
	// backslash, u and four hex digits, as in ToolParamHeaderAnnotations
	@Test
	void theLoggedMessagesDoNotCarryAHostileUriRaw() {
		String hostile = "skill://acme/x\u202E\u200B\r\n" + "y" + "/SKILL.md";
		// skills/get only reaches the repository with the URI of a SKILL.md in a safe
		// root, which has no CR, LF or format character: the skill it answers is invalid
		// by its frontmatter
		String gettable = "skill://acme/x\u0301" + "y" + "/SKILL.md";
		McpServer server = server(repository(cursor -> SkillsPage.of(List.of(bad(hostile))),
				Map.of(hostile, bad(hostile), gettable, bad(gettable))));
		McpServer duplicate = server(repository(cursor -> SkillsPage.of(List.of(refunds(), refunds())), Map.of()));
		McpServer directory = server(withDirectories(repository(refunds()),
				uri -> ResourcesPage.of(List.of(Resource.builder(hostile, "n").build()))));

		List<ILoggingEvent> events = logged("io.modelcontextprotocol", () -> {
			call(server, SkillsSchema.METHOD_SKILLS_LIST);
			call(server, SkillsSchema.METHOD_SKILLS_GET, "uri", gettable);
			call(duplicate, SkillsSchema.METHOD_SKILLS_LIST);
			call(directory, SkillsSchema.METHOD_RESOURCES_DIRECTORY_READ, "uri", DIRECTORY);
		});

		// the listings log a warning, skills/get and the directory read throw
		List<String> messages = events.stream()
			.filter(event -> event.getLevel() == Level.WARN || event.getThrowableProxy() != null)
			.map(event -> event.getThrowableProxy() != null ? event.getThrowableProxy().getMessage()
					: event.getFormattedMessage())
			.toList();
		assertThat(messages).hasSize(4);
		assertThat(messages).anySatisfy(message -> assertThat(message).contains("x\\u202e\\u200b\\u000d\\u000ay"));
		assertThat(messages).anySatisfy(message -> assertThat(message).contains("x\\u0301y"));
		assertThat(messages)
			.allSatisfy(message -> assertThat(message.codePoints().noneMatch(cp -> cp < 0x20 || cp >= 0x7F)).isTrue());
	}

	// ---------------------------
	// The sync repository, and the skill files served by resources/read
	// ---------------------------

	@Test
	void syncRepositoryServesListGetAndDirectoryRead() {
		McpServer server = server(SkillsFeature.ofSync(syncRepository(true)));

		Map<String, Object> list = result(call(server, SkillsSchema.METHOD_SKILLS_LIST));
		Map<String, Object> get = result(call(server, SkillsSchema.METHOD_SKILLS_GET, "uri", REFUNDS));
		Map<String, Object> directory = result(
				call(server, SkillsSchema.METHOD_RESOURCES_DIRECTORY_READ, "uri", DIRECTORY));

		assertThat((List<?>) list.get("skills")).hasSize(1);
		assertThat(get.get("skill")).asInstanceOf(InstanceOfAssertFactories.MAP).containsEntry("uri", REFUNDS);
		assertThat((List<?>) directory.get("resources")).hasSize(1);
		assertThat(call(server, SkillsSchema.METHOD_SKILLS_GET, "uri", "skill://acme/x/SKILL.md").error().code())
			.isEqualTo(ErrorCodes.INVALID_PARAMS);
		assertThat(call(server, SkillsSchema.METHOD_RESOURCES_DIRECTORY_READ, "uri", "skill://acme/x").error().code())
			.isEqualTo(ErrorCodes.INVALID_PARAMS);
	}

	// ---------------------------
	// Construction
	// ---------------------------

	static Stream<Named<Runnable>> invalidArguments() {
		McpAsyncSkillRepository repository = repository(refunds());
		return Stream.of(Named.<Runnable>of("ofAsync(null)", () -> SkillsFeature.ofAsync(null)),
				Named.<Runnable>of("ofSync(null)", () -> SkillsFeature.ofSync(null)),
				Named.<Runnable>of("a negative ttl",
						() -> SkillsFeature.ofAsync(repository, McpJsonDefaults.getMapper(), -1L, CacheScope.PRIVATE)),
				Named.<Runnable>of("no cache scope",
						() -> SkillsFeature.ofAsync(repository, McpJsonDefaults.getMapper(), 0L, null)),
				Named.<Runnable>of("a page with a negative ttl", () -> new SkillsPage(List.of(), null, -1L, null)),
				Named.<Runnable>of("a page without skills", () -> SkillsPage.of(null)));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("invalidArguments")
	void invalidArgumentsAreRejected(Runnable construct) {
		assertThatIllegalArgumentException().isThrownBy(construct::run);
	}

}
