/*
 * Copyright 2026-2026 the original author or authors.
 */

package io.modelcontextprotocol.modern;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.modern.SkillsSchema.Skill;
import io.modelcontextprotocol.modern.SkillsSchema.SkillResource;
import io.modelcontextprotocol.modern.SkillsSchema.SkillResources;
import org.slf4j.LoggerFactory;

/**
 * Shared helpers for the Skills (SEP-2640) tests.
 */
public final class SkillsTestFixtures {

	public static final String REFUNDS = "skill://acme/refunds/SKILL.md";

	public static final String EMAIL = "skill://acme/refunds/examples/email.md";

	public static final String LOGO = "skill://acme/refunds/assets/logo.bin";

	public static final String DIRECTORY = "skill://acme/refunds/examples";

	/** Non-ASCII, so that the size of the text differs from its length in characters. */
	public static final String REFUNDS_TEXT = "---\nname: refunds\ndescription: Process refunds\n---\n# Erstattungen é\n";

	public static final String EMAIL_TEXT = "Dear customer\n";

	public static final byte[] LOGO_BYTES = { 0, (byte) 0xFF, 1, (byte) 0x80, 2 };

	public static final Map<String, Object> REFUNDS_FRONTMATTER = Map.of("name", "refunds", "description",
			"Process refunds");

	/**
	 * Strings that are not the URI of a SKILL.md in a safe skill root (SEP-2640, Skill
	 * URIs and Getting a Skill): what the schema reports, the client refuses to send and
	 * the server refuses to hand to its repository.
	 */
	public static final List<String> NOT_SKILL_MD_URIS = List.of("", "SKILL.md", "/SKILL.md", "skill:///SKILL.md",
			"skill://SKILL.md", "skill://acme//SKILL.md", "skill://acme/refunds", "skill://acme/refunds/",
			"skill://acme/refunds/skill.md", "skill://acme/refunds/examples/email.md", "skill://acme/refunds/SKILL.md/",
			"skill://acme/refunds/SKILL.md/x", "skill://acme/refunds/SKILL.md?x=1", "skill://acme/refunds/SKILL.md#top",
			"skill://acme/..", "skill://acme/../SKILL.md", "skill://acme/%2E%2E/SKILL.md",
			"skill://acme/../../x/SKILL.md", "skill://acme/%2e%2e/%2e%2e/x/SKILL.md", "skill://a/../SKILL.md",
			"skill://acme\\x/SKILL.md", "skill://acme/x?q/SKILL.md", "skill://acme/x/..%2F..%2Fy/SKILL.md",
			"skill://acme/a%5Cb/SKILL.md", "skill://acme/a%00b/SKILL.md", "x:/SKILL.md", "C:/SKILL.md",
			"file:///SKILL.md", "file://../SKILL.md", "https://../x/SKILL.md", "https://./SKILL.md",
			"https://../SKILL.md",
			// no scheme
			"x/SKILL.md", "refunds/SKILL.md", "a/b/SKILL.md", "%78/SKILL.md");

	/**
	 * Strings that are not a safe skill directory (SEP-2640, Directory Resources, Reading
	 * Directories): one with a trailing slash, a dot or empty segment, an escaped
	 * separator and so on.
	 */
	public static final List<String> UNSAFE_DIRECTORY_URIS = List.of("", "/", "skill://", "skill:///", "skill://acme/",
			"skill://acme/..", "skill://acme/../..", "skill://acme/%2e%2e", "skill://acme/refunds/..",
			"skill://acme//refunds", "skill://acme/refunds\\x", "skill://acme/refunds?x", "skill://acme/refunds#x",
			"skill://acme/refunds/", "skill://acme/refunds/examples/", "skill://acme/..%2F..%2Fy", "skill://acme/a%5Cb",
			"skill://acme/a%00", "skill:acme", "file:///", "file:///srv/../etc", "../etc", "jar:file:/srv/x/../y",
			"refunds", "a/b",
			// a dot segment as the authority of another scheme
			"file://..", "file://.", "https://../x", "https://./x", "urn:skills:x/../y");

	private SkillsTestFixtures() {
	}

	public static byte[] utf8(String text) {
		return text.getBytes(StandardCharsets.UTF_8);
	}

	public static SkillResource file(String uri, String content) {
		return SkillResource.of(uri, utf8(content));
	}

	/** A skill as given, without the checks of the builder. */
	public static Skill skill(String uri, Map<String, Object> frontmatter, SkillResources resources) {
		return new Skill(uri, frontmatter, resources, null);
	}

	/** A valid skill with a manifest: its SKILL.md, a text file and a binary file. */
	public static Skill refunds() {
		return Skill
			.builder(REFUNDS, REFUNDS_FRONTMATTER, SkillResources.files(
					List.of(file(REFUNDS, REFUNDS_TEXT), file(EMAIL, EMAIL_TEXT), SkillResource.of(LOGO, LOGO_BYTES))))
			.build();
	}

	/** A valid skill named {@code name} whose manifest lists its SKILL.md only. */
	public static Skill skillNamed(String name) {
		String uri = "skill://acme/" + name + "/SKILL.md";
		return Skill
			.builder(uri, Map.of("name", name, "description", "Process " + name),
					SkillResources.files(List.of(file(uri, name))))
			.build();
	}

	/**
	 * A valid skill named {@code refunds} on another authority: two skills with one name.
	 */
	public static Skill otherRefunds() {
		String uri = "skill://other/refunds/SKILL.md";
		return Skill.builder(uri, REFUNDS_FRONTMATTER, SkillResources.files(List.of(file(uri, REFUNDS_TEXT)))).build();
	}

	/** A valid skill without a manifest. */
	public static Skill dynamic(String name) {
		return Skill
			.builder("skill://acme/" + name + "/SKILL.md", Map.of("name", name, "description", "Reports"),
					SkillResources.dynamic())
			.build();
	}

	@FunctionalInterface
	public interface ThrowingRunnable {

		void run() throws Exception;

	}

	/**
	 * The events that {@code loggerName} (and the loggers below it) logs while the action
	 * runs.
	 */
	public static List<ILoggingEvent> logged(String loggerName, ThrowingRunnable action) {
		Logger logger = (Logger) LoggerFactory.getLogger(loggerName);
		ListAppender<ILoggingEvent> appender = new ListAppender<>();
		appender.start();
		logger.addAppender(appender);
		try {
			action.run();
		}
		catch (Exception ex) {
			throw new IllegalStateException(ex);
		}
		finally {
			logger.detachAppender(appender);
		}
		return List.copyOf(appender.list);
	}

	/** The WARN messages that {@code source} logs while the action runs. */
	public static List<String> warnings(Class<?> source, ThrowingRunnable action) {
		return warnings(source.getName(), action);
	}

	public static List<String> warnings(String loggerName, ThrowingRunnable action) {
		return logged(loggerName, action).stream()
			.filter(event -> event.getLevel() == Level.WARN)
			.map(ILoggingEvent::getFormattedMessage)
			.toList();
	}

	/**
	 * A mapper that omits {@code null} values of properties and of map entries, built by
	 * reflection because these tests compile against either Jackson.
	 */
	public static McpJsonMapper nonNullMapper() {
		JsonInclude.Value nonNull = JsonInclude.Value.construct(JsonInclude.Include.NON_NULL,
				JsonInclude.Include.NON_NULL);
		try {
			if (McpJsonDefaults.getMapper().getClass().getName().contains("jackson2")) {
				Class<?> mapperType = Class.forName("com.fasterxml.jackson.databind.ObjectMapper");
				Object mapper = mapperType.getConstructor().newInstance();
				mapperType.getMethod("setDefaultPropertyInclusion", JsonInclude.Value.class).invoke(mapper, nonNull);
				return (McpJsonMapper) Class.forName("io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper")
					.getConstructor(mapperType)
					.newInstance(mapper);
			}
			Class<?> jsonMapper = Class.forName("tools.jackson.databind.json.JsonMapper");
			Object builder = jsonMapper.getMethod("builder").invoke(null);
			builder.getClass()
				.getMethod("changeDefaultPropertyInclusion", UnaryOperator.class)
				.invoke(builder, (UnaryOperator<JsonInclude.Value>) current -> nonNull);
			Object mapper = builder.getClass().getMethod("build").invoke(builder);
			return (McpJsonMapper) Class.forName("io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper")
				.getConstructor(jsonMapper)
				.newInstance(mapper);
		}
		catch (ReflectiveOperationException ex) {
			throw new IllegalStateException(ex);
		}
	}

}
