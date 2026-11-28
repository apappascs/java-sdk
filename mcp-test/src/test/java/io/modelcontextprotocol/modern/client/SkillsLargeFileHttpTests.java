/*
 * Copyright 2026-2026 the original author or authors.
 */

package io.modelcontextprotocol.modern.client;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Random;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.McpSchema.BlobResourceContents;
import io.modelcontextprotocol.modern.McpSchema.Implementation;
import io.modelcontextprotocol.modern.McpSchema.ReadResourceResult;
import io.modelcontextprotocol.modern.McpSchema.TextResourceContents;
import io.modelcontextprotocol.modern.SkillsSchema.Skill;
import io.modelcontextprotocol.modern.SkillsSchema.SkillResource;
import io.modelcontextprotocol.modern.SkillsSchema.SkillResources;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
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
import io.modelcontextprotocol.modern.server.transport.HttpServletMcpTransport;
import io.modelcontextprotocol.server.transport.TomcatTestUtil;
import org.apache.catalina.LifecycleException;
import org.apache.catalina.startup.Tomcat;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static io.modelcontextprotocol.modern.SkillsTestFixtures.utf8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assumptions.assumeThat;

/**
 * A skill file of 16 MiB, the size that SEP-2640 (Limits) tells a host to support, read
 * over the real HTTP transport. The text is Base64, so a blob of 16 MiB is about 21.4 MiB
 * on the wire, more than the 16 MiB that the transport reads of a response by default
 * ({@code maxResponseSize}), and under Jackson 2 more than its default string length. The
 * documentation tells a host how to configure both; the first test reads and verifies the
 * file with that configuration, the second checks the claim about Jackson 2.
 */
class SkillsLargeFileHttpTests {

	private static final McpJsonMapper JSON_MAPPER = McpJsonDefaults.getMapper();

	private static final int SIXTEEN_MIB = 16 * 1024 * 1024;

	/**
	 * What the documentation tells a host to configure: 16 MiB of Base64 and the
	 * envelope.
	 */
	private static final int CONFIGURED = 22 * 1024 * 1024 + 512 * 1024;

	private static final String SKILL_MD = "skill://acme/archive/SKILL.md";

	private static final String BLOB = "skill://acme/archive/data/archive.bin";

	private static final byte[] SKILL_MD_BYTES = utf8("---\nname: archive\ndescription: A big file\n---\n");

	private static byte[] blob;

	private static Tomcat tomcat;

	private static String endpoint;

	@BeforeAll
	static void startServer() throws LifecycleException {
		blob = new byte[SIXTEEN_MIB];
		new Random(2640).nextBytes(blob);
		String base64 = Base64.getEncoder().encodeToString(blob);
		Skill skill = Skill
			.builder(SKILL_MD, Map.of("name", "archive", "description", "A big file"),
					SkillResources
						.files(List.of(SkillResource.of(SKILL_MD, SKILL_MD_BYTES), SkillResource.of(BLOB, blob))))
			.build();
		McpSyncResourceRepository resources = new McpSyncResourceRepository() {
			@Override
			public ResourcesPage list(McpRequestContext ctx, String cursor) {
				return ResourcesPage.of(List.of());
			}

			@Override
			public McpSyncResource find(McpRequestContext ctx, String uri) {
				if (!SKILL_MD.equals(uri) && !BLOB.equals(uri)) {
					return null;
				}
				return McpSyncResource.of((c,
						request) -> McpSyncResponse.result(ReadResourceResult.builder(List.of(SKILL_MD.equals(uri)
								? TextResourceContents.builder(uri, new String(SKILL_MD_BYTES, StandardCharsets.UTF_8))
									.build()
								: BlobResourceContents.builder(uri, base64).build()))
							.build()));
			}
		};
		McpServer server = McpServer.builder()
			.serverInfo(Implementation.builder("archive-server", "1.0.0").build())
			.jsonMapper(JSON_MAPPER)
			.discoverCache(60_000, McpSchema.CacheScope.PUBLIC)
			.feature(ResourcesFeature.ofSync(resources))
			.feature(SkillsFeature.ofSync(new McpSyncSkillRepository() {
				@Override
				public SkillsPage list(McpRequestContext ctx, String cursor) {
					return SkillsPage.of(List.of(skill));
				}

				@Override
				public Skill find(McpRequestContext ctx, String uri) {
					return skill.uri().equals(uri) ? skill : null;
				}
			}))
			.build();
		HttpServletMcpTransport servlet = HttpServletMcpTransport.builder(server)
			.jsonMapper(JSON_MAPPER)
			.endpoint("/mcp")
			.build();
		int port = TomcatTestUtil.findAvailablePort();
		endpoint = "http://localhost:" + port + "/mcp";
		tomcat = TomcatTestUtil.createTomcatServer("", port, servlet);
		tomcat.start();
	}

	@AfterAll
	static void stopServer() throws LifecycleException {
		if (tomcat != null) {
			tomcat.stop();
			tomcat.destroy();
		}
	}

	private static boolean isJackson2() {
		return JSON_MAPPER.getClass().getName().contains("jackson2");
	}

	/**
	 * The mapper of a client that reads a 16 MiB blob. Jackson 3.1.2 and later accept a
	 * string of that length by default; Jackson 2 refuses one over 20,000,000 characters
	 * ({@code StreamReadConstraints}), and 16 MiB in Base64 is 22,369,624, so a host on
	 * Jackson 2 has to raise that limit as well as {@code maxResponseSize}. Built by
	 * reflection because these tests compile against either Jackson.
	 */
	private static McpJsonMapper mapperForLargeStrings() {
		if (!isJackson2()) {
			return JSON_MAPPER;
		}
		try {
			Class<?> constraintsType = Class.forName("com.fasterxml.jackson.core.StreamReadConstraints");
			Object builder = constraintsType.getMethod("builder").invoke(null);
			builder.getClass().getMethod("maxStringLength", int.class).invoke(builder, 30_000_000);
			Object constraints = builder.getClass().getMethod("build").invoke(builder);
			Class<?> factoryType = Class.forName("com.fasterxml.jackson.core.JsonFactory");
			Object factory = factoryType.getConstructor().newInstance();
			factoryType.getMethod("setStreamReadConstraints", constraintsType).invoke(factory, constraints);
			Class<?> mapperType = Class.forName("com.fasterxml.jackson.databind.ObjectMapper");
			Object mapper = mapperType.getConstructor(factoryType).newInstance(factory);
			return (McpJsonMapper) Class.forName("io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper")
				.getConstructor(mapperType)
				.newInstance(mapper);
		}
		catch (ReflectiveOperationException ex) {
			throw new IllegalStateException(ex);
		}
	}

	/**
	 * A client that has listed the skill and read its SKILL.md; returns what it needs to
	 * read the blob.
	 */
	private static Skill listedAndReady(McpSyncClient client) {
		Skill skill = client.skills().list().skills().get(0);
		client.skillFile(skill, SKILL_MD).skipFrontmatterCheck().read();
		return skill;
	}

	private static McpSyncClient client(HttpClientMcpTransport.Builder transport, McpJsonMapper mapper) {
		return McpClient.sync(transport.jsonMapper(mapper).build())
			.jsonMapper(mapper)
			.roundTimeout(Duration.ofSeconds(60))
			.build();
	}

	// SEP-2640, Limits
	@Test
	void aSkillFileOfSixteenMibIsReadAndVerifiedWithMaxResponseSizeConfigured() {
		McpSyncClient client = client(HttpClientMcpTransport.builder(endpoint).maxResponseSize(CONFIGURED),
				mapperForLargeStrings());
		Skill skill = listedAndReady(client);

		ReadResourceResult read = client.skillFile(skill, BLOB).read();

		assertThat(read.contents()).singleElement().satisfies(contents -> {
			assertThat(contents).isInstanceOf(BlobResourceContents.class);
			assertThat(Base64.getDecoder().decode(((BlobResourceContents) contents).blob())).isEqualTo(blob);
		});
	}

	// Only under Jackson 2 (the jackson2 profile): the client docs say that
	// maxResponseSize alone is not enough
	@Test
	void underJackson2TheMapperAlsoRefusesAStringOfThatLengthByDefault() {
		assumeThat(isJackson2()).as("Jackson 2 is on the class path").isTrue();
		McpSyncClient client = client(HttpClientMcpTransport.builder(endpoint).maxResponseSize(CONFIGURED),
				JSON_MAPPER);
		Skill skill = listedAndReady(client);

		assertThatThrownBy(() -> client.skillFile(skill, BLOB).read()).isInstanceOf(McpResponseLostException.class)
			.rootCause()
			.hasMessageContaining("exceeds the maximum allowed (20000000");
	}

}
