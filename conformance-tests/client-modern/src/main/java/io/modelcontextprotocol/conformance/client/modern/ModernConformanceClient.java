/*
 * Copyright 2026-2026 the original author or authors.
 */

package io.modelcontextprotocol.conformance.client.modern;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.TypeRef;
import io.modelcontextprotocol.modern.McpSchema.CallToolOutcome;
import io.modelcontextprotocol.modern.McpSchema.CallToolResult;
import io.modelcontextprotocol.modern.McpSchema.ElicitFormRequest;
import io.modelcontextprotocol.modern.McpSchema.ElicitResult;
import io.modelcontextprotocol.modern.McpSchema.Implementation;
import io.modelcontextprotocol.modern.McpSchema.InputRequiredResult;
import io.modelcontextprotocol.modern.McpSchema.Prompt;
import io.modelcontextprotocol.modern.McpSchema.Resource;
import io.modelcontextprotocol.modern.McpSchema.Tool;
import io.modelcontextprotocol.modern.SkillUris;
import io.modelcontextprotocol.modern.SkillsSchema.Skill;
import io.modelcontextprotocol.modern.SkillsSchema.SkillResource;
import io.modelcontextprotocol.modern.SkillsSchema.SkillResources;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSkillVerificationException;
import io.modelcontextprotocol.modern.client.McpSkillVerificationException.Reason;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;

/**
 * A conformance client for MCP 2026-07-28, built on the synchronous modern client.
 * <p>
 * The conformance suite starts it once per scenario, with the scenario's name in
 * {@code MCP_CONFORMANCE_SCENARIO}, optional scenario data as JSON in
 * {@code MCP_CONFORMANCE_CONTEXT}, and the server URL as the last argument. Each scenario
 * uses the client the way an application would; the protocol details the suite checks
 * (the {@code _meta} block, version negotiation, headers, multi round-trip requests) are
 * the client's job.
 * <p>
 * Usage: {@code ModernConformanceClient <server-url>}
 *
 * @author Dariusz Jędrzejczyk
 * @see <a href="https://github.com/modelcontextprotocol/conformance">MCP Conformance Test
 * Framework</a>
 */
public final class ModernConformanceClient {

	private static final List<String> SCENARIOS = List.of("tools_call", "request-metadata",
			"sep-2322-client-request-state", "http-standard-headers", "http-custom-headers",
			"http-invalid-tool-headers", "json-schema-ref-no-deref", "json-schema-2020-12-preservation",
			"sep-2640-client-no-prefetch", "sep-2640-client-verify-digest", "sep-2640-client-verify-size",
			"sep-2640-client-verify-frontmatter");

	private ModernConformanceClient() {
	}

	public static void main(String[] args) {
		String scenario = System.getenv("MCP_CONFORMANCE_SCENARIO");
		if (args.length == 0 || scenario == null || scenario.isEmpty()) {
			System.err.println("Usage: MCP_CONFORMANCE_SCENARIO=<scenario> ModernConformanceClient <server-url>");
			System.err.println("Scenarios: " + String.join(", ", SCENARIOS));
			System.exit(1);
		}
		McpSyncClient client = client(args[args.length - 1]);
		try {
			switch (scenario) {
				case "tools_call" -> toolsCall(client);
				case "request-metadata" -> requestMetadata(client);
				case "sep-2322-client-request-state" -> multiRoundTrip(client);
				case "http-standard-headers" -> standardHeaders(client);
				case "http-custom-headers" -> customHeaders(client);
				case "http-invalid-tool-headers" -> invalidToolHeaders(client);
				case "json-schema-ref-no-deref" -> client.listTools().list();
				case "json-schema-2020-12-preservation" -> schemaPreservation(client);
				case "sep-2640-client-no-prefetch" -> client.skills().list();
				case "sep-2640-client-verify-digest" -> loadSkills(client, Reason.DIGEST);
				case "sep-2640-client-verify-size" -> loadSkills(client, Reason.SIZE);
				case "sep-2640-client-verify-frontmatter" -> loadSkills(client, Reason.FRONTMATTER);
				default -> {
					System.err.println("Unknown scenario: " + scenario);
					System.err.println("Scenarios: " + String.join(", ", SCENARIOS));
					System.exit(1);
				}
			}
			System.exit(0);
		}
		catch (Exception ex) {
			System.err.println("Scenario " + scenario + " failed: " + ex);
			ex.printStackTrace();
			System.exit(1);
		}
	}

	private static McpSyncClient client(String serverUrl) {
		return McpClient.sync(HttpClientMcpTransport.builder(serverUrl).build())
			.clientInfo(Implementation.builder("modern-conformance-client", "1.0.0").build())
			.formElicitation(ModernConformanceClient::acceptWithDefaults)
			.skillFrontmatterParser(ModernConformanceClient::frontmatter)
			.build();
	}

	/**
	 * Parses the frontmatter of a {@code SKILL.md}: the lines between the opening
	 * {@code ---} on the first line and the next {@code ---}, each a {@code key: value}
	 * pair whose value is a scalar, read as a string with one pair of quotes removed.
	 * This is the smallest parser for the frontmatter of the conformance scenarios, not a
	 * YAML parser: it fails on anything else (nested values, lists, a block scalar, a
	 * line that is not a pair, a repeated key), which the client then refuses as a
	 * frontmatter mismatch. A host should use a real YAML parser.
	 */
	static Map<String, Object> frontmatter(String markdown) {
		List<String> lines = markdown.lines().toList();
		if (lines.isEmpty() || !lines.get(0).stripTrailing().equals("---")) {
			throw new IllegalArgumentException("The document doesn't start with a frontmatter block");
		}
		Map<String, Object> fields = new LinkedHashMap<>();
		for (String line : lines.subList(1, lines.size())) {
			if (line.stripTrailing().equals("---")) {
				return fields;
			}
			if (line.isBlank()) {
				continue;
			}
			int colon = line.indexOf(':');
			if (colon <= 0 || Character.isWhitespace(line.charAt(0)) || line.charAt(0) == '#') {
				throw new IllegalArgumentException("Not a key: value line of the frontmatter: " + line);
			}
			String key = line.substring(0, colon).strip();
			String value = line.substring(colon + 1).strip();
			if (value.isEmpty() || value.startsWith("|") || value.startsWith(">") || value.startsWith("[")
					|| value.startsWith("{")) {
				throw new IllegalArgumentException("The value of '" + key + "' is not a scalar this parser reads");
			}
			if (value.length() >= 2 && (value.charAt(0) == '"' || value.charAt(0) == '\'')
					&& value.charAt(value.length() - 1) == value.charAt(0)) {
				value = value.substring(1, value.length() - 1);
			}
			if (fields.put(key, value) != null) {
				throw new IllegalArgumentException("The key '" + key + "' is repeated in the frontmatter");
			}
		}
		throw new IllegalArgumentException("The frontmatter block is not closed");
	}

	/**
	 * Answers a form with the defaults its schema declares.
	 */
	private static ElicitResult acceptWithDefaults(ElicitFormRequest request) {
		Map<String, Object> content = new LinkedHashMap<>();
		if (request.requestedSchema().get("properties") instanceof Map<?, ?> properties) {
			properties.forEach((name, property) -> {
				if (property instanceof Map<?, ?> definition && definition.containsKey("default")) {
					content.put(String.valueOf(name), definition.get("default"));
				}
			});
		}
		return ElicitResult.accept(content);
	}

	private static void toolsCall(McpSyncClient client) {
		Tool tool = client.listTools().list().tools().get(0);
		CallToolResult result = client.tool(tool.name()).arguments(Map.of("a", 5, "b", 3)).call();
		System.out.println(tool.name() + ": " + result.content());
	}

	/**
	 * Every request carries the {@code _meta} block and the version header; the server
	 * rejects the first one with {@code -32022}, and the client retries with a version
	 * the server lists.
	 */
	private static void requestMetadata(McpSyncClient client) {
		System.out.println("Server: " + client.discover().supportedVersions());
		client.listTools().list();
	}

	/**
	 * Runs the server's input requests both ways: step by step, continuing the call with
	 * the answers and the server's {@code requestState} (and calling another tool in
	 * between), and in one call that answers them with the client's elicitation handler.
	 */
	private static void multiRoundTrip(McpSyncClient client) {
		client.listTools().list();

		McpSyncClient.ToolSpec echoState = client.tool("test_mrtr_echo_state").arguments(Map.of());
		CallToolOutcome first = echoState.callOnce();
		if (first instanceof InputRequiredResult inputRequired) {
			Map<String, Object> responses = new LinkedHashMap<>();
			inputRequired.inputRequests().forEach((key, input) -> responses.put(key, ElicitResult.accept(Map.of())));
			client.tool("test_mrtr_unrelated").arguments(Map.of()).call();
			echoState.inputResponses(responses).requestState(inputRequired.requestState()).call();
		}

		client.tool("test_mrtr_no_state").arguments(Map.of()).call();
		client.tool("test_mrtr_no_result_type").arguments(Map.of()).call();
	}

	/**
	 * Lists and uses every tool, resource and prompt, so each request type carries its
	 * standard headers.
	 */
	private static void standardHeaders(McpSyncClient client) {
		for (Tool tool : client.listTools().list().tools()) {
			client.tool(tool.name()).arguments(Map.of()).call();
		}
		for (Resource resource : client.resources().list().resources()) {
			client.resource(resource.uri()).read();
		}
		for (Prompt prompt : client.prompts().list().prompts()) {
			client.prompt(prompt.name()).arguments(Map.of()).get();
		}
	}

	/**
	 * Calls the tools the scenario names with its arguments; the client mirrors the
	 * annotated ones into {@code Mcp-Param-*} headers.
	 */
	private static void customHeaders(McpSyncClient client) throws IOException {
		for (Map<String, Object> call : context().toolCalls()) {
			@SuppressWarnings("unchecked")
			Map<String, Object> arguments = (Map<String, Object>) call.get("arguments");
			client.tool((String) call.get("name")).arguments(arguments).call();
		}
	}

	/**
	 * Calls every tool the server lists. Tools with invalid {@code x-mcp-header}
	 * annotations are left out of the listing.
	 */
	private static void invalidToolHeaders(McpSyncClient client) {
		for (Tool tool : client.listTools().list().tools()) {
			client.tool(tool).arguments(sampleArguments(tool)).call();
		}
	}

	/**
	 * Sends the focal tool's input schema back as it was listed.
	 */
	private static void schemaPreservation(McpSyncClient client) {
		Tool focal = client.listTools()
			.list()
			.tools()
			.stream()
			.filter(tool -> tool.name().equals("json_schema_2020_12_tool"))
			.findFirst()
			.orElseThrow(() -> new IllegalStateException("json_schema_2020_12_tool isn't listed"));
		client.tool("json_schema_echo").arguments(Map.of("schema", focal.inputSchema())).call();
	}

	/**
	 * Lists the skills and loads each one: its {@code SKILL.md} first, then its
	 * supporting files. The client verifies every file against the manifest of its skill
	 * and fails the read of one that doesn't match, which ends the load: the server of
	 * the verification scenarios tampers with {@code SKILL.md}, and the suite checks that
	 * the client doesn't go on to the supporting files.
	 * <p>
	 * The suite doesn't look at the exit code, so the scenario checks the reason itself:
	 * only a rejection for {@code expected} ends it successfully. Any other exception, a
	 * rejection for another reason included, and a load that rejects nothing, fail it.
	 * <p>
	 * The client compares the frontmatter of {@code SKILL.md} with the listed one, with
	 * the parser {@link #frontmatter(String)}; {@code sep-2640-client-verify-frontmatter}
	 * expects {@link Reason#FRONTMATTER}. The digest and the size of that file are
	 * honest, so only the frontmatter can fail.
	 * @param expected the reason for which the client must reject a file
	 */
	private static void loadSkills(McpSyncClient client, Reason expected) {
		try {
			for (Skill skill : client.skills().list().skills()) {
				client.skillFile(skill, skill.uri()).read();
				if (skill.resources() instanceof SkillResources.Files files) {
					for (SkillResource file : files.entries()) {
						// by canonical key: the same file may be spelled in another way
						if (!SkillUris.uriKey(file.uri()).equals(SkillUris.uriKey(skill.uri()))) {
							client.skillFile(skill, file.uri()).read();
						}
					}
				}
			}
		}
		catch (McpSkillVerificationException ex) {
			if (ex.reason() != expected) {
				throw new IllegalStateException(
						"The client rejected " + ex.uri() + " for " + ex.reason() + ", not for " + expected, ex);
			}
			System.out.println("Rejected " + ex.uri() + " for " + ex.reason() + ": " + ex.getMessage());
			return;
		}
		throw new IllegalStateException("The client rejected no file, though one was tampered with");
	}

	/**
	 * A value for each required string argument of {@code tool}.
	 */
	private static Map<String, Object> sampleArguments(Tool tool) {
		Map<String, Object> arguments = new LinkedHashMap<>();
		if (tool.inputSchema().get("required") instanceof List<?> required) {
			required.forEach(name -> arguments.put(String.valueOf(name), "sample"));
		}
		return arguments;
	}

	private static Context context() throws IOException {
		String json = System.getenv("MCP_CONFORMANCE_CONTEXT");
		if (json == null) {
			throw new IllegalStateException("MCP_CONFORMANCE_CONTEXT is not set");
		}
		return McpJsonDefaults.getMapper().readValue(json, new TypeRef<Context>() {
		});
	}

	/**
	 * The scenario data the suite passes in {@code MCP_CONFORMANCE_CONTEXT}.
	 */
	record Context(List<Map<String, Object>> toolCalls) {
	}

}
