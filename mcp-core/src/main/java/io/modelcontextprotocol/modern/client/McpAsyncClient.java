/*
 * Copyright 2026-2026 the original author or authors.
 */

package io.modelcontextprotocol.modern.client;

import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.modern.McpException;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.McpSchema.CacheableResult;
import io.modelcontextprotocol.modern.McpSchema.CallToolOutcome;
import io.modelcontextprotocol.modern.McpSchema.CallToolRequest;
import io.modelcontextprotocol.modern.McpSchema.CallToolResult;
import io.modelcontextprotocol.modern.McpSchema.CompleteReference;
import io.modelcontextprotocol.modern.McpSchema.CompleteRequest;
import io.modelcontextprotocol.modern.McpSchema.CompleteRequest.CompleteArgument;
import io.modelcontextprotocol.modern.McpSchema.CompleteRequest.CompleteContext;
import io.modelcontextprotocol.modern.McpSchema.CompleteResult;
import io.modelcontextprotocol.modern.McpSchema.DiscoverResult;
import io.modelcontextprotocol.modern.McpSchema.ElicitFormRequest;
import io.modelcontextprotocol.modern.McpSchema.ElicitUrlRequest;
import io.modelcontextprotocol.modern.McpSchema.GetPromptOutcome;
import io.modelcontextprotocol.modern.McpSchema.GetPromptRequest;
import io.modelcontextprotocol.modern.McpSchema.GetPromptResult;
import io.modelcontextprotocol.modern.McpSchema.InputRequiredResult;
import io.modelcontextprotocol.modern.McpSchema.ListPromptsResult;
import io.modelcontextprotocol.modern.McpSchema.ListResourceTemplatesResult;
import io.modelcontextprotocol.modern.McpSchema.ListResourcesResult;
import io.modelcontextprotocol.modern.McpSchema.ListToolsResult;
import io.modelcontextprotocol.modern.McpSchema.PaginatedRequest;
import io.modelcontextprotocol.modern.McpSchema.ProgressParams;
import io.modelcontextprotocol.modern.McpSchema.ReadResourceOutcome;
import io.modelcontextprotocol.modern.McpSchema.ReadResourceRequest;
import io.modelcontextprotocol.modern.McpSchema.ReadResourceResult;
import io.modelcontextprotocol.modern.McpSchema.SubscriptionFilter;
import io.modelcontextprotocol.modern.McpSchema.Tool;
import io.modelcontextprotocol.modern.SkillUris;
import io.modelcontextprotocol.modern.SkillsSchema;
import io.modelcontextprotocol.modern.SkillsSchema.GetSkillRequest;
import io.modelcontextprotocol.modern.SkillsSchema.GetSkillResult;
import io.modelcontextprotocol.modern.SkillsSchema.ListSkillsResult;
import io.modelcontextprotocol.modern.SkillsSchema.ReadResourceDirectoryRequest;
import io.modelcontextprotocol.modern.SkillsSchema.ReadResourceDirectoryResult;
import io.modelcontextprotocol.modern.SkillsSchema.Skill;
import io.modelcontextprotocol.modern.SkillsSchema.SkillResource;
import io.modelcontextprotocol.util.Assert;
import org.jspecify.annotations.Nullable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * A client for MCP {@value McpSchema#LATEST_PROTOCOL_VERSION} servers, built with
 * {@link McpClient#async}. Immutable and thread-safe.
 * <p>
 * Each operation starts from a request spec, such as {@link #tool(String)}, on which the
 * call is configured. Specs are immutable: every setting returns a new spec, so a
 * configured spec can be kept and reused. Their terminals return cold publishers; each
 * subscription is a new call, sent for the {@link McpTransportContext} found under
 * {@link McpTransportContext#KEY} in the subscriber's context. Every request, retry and
 * input handler of the call runs in that context.
 * <p>
 * When a tool call, resource read or prompt get is answered with input requests, the
 * client answers them with the handlers in effect for the call and sends the request
 * again, until the server completes it. The capabilities each request declares are the
 * ones those handlers cover.
 * <p>
 * Results are emitted on transport threads, so code that reacts to them must not block.
 * <p>
 * A call fails with {@link McpException} when the server answers with an error,
 * {@link McpTimeoutException} when a timeout expires, {@link McpResponseLostException}
 * when an exchange breaks before its response arrives, and
 * {@link McpInvalidResultException} when a result can't be accepted. The skills
 * operations of the Skills extension also fail with
 * {@link McpUnsupportedExtensionException} when the server doesn't advertise the
 * extension, and reading a skill file with {@link McpSkillVerificationException} when the
 * file doesn't match its skill's manifest.
 *
 * @author Dariusz Jędrzejczyk
 */
public final class McpAsyncClient {

	private final AsyncClientRequester requester;

	private final DiscoverCache discoverCache = new DiscoverCache();

	@Nullable private final SkillFrontmatterParser frontmatterParser;

	McpAsyncClient(AsyncClientRequester requester, @Nullable SkillFrontmatterParser frontmatterParser) {
		this.requester = requester;
		this.frontmatterParser = frontmatterParser;
	}

	/**
	 * Lists the server's tools ({@code tools/list}).
	 */
	public ListSpec<ListToolsResult> tools() {
		return new ListSpec<>(this.requester, McpSchema.METHOD_TOOLS_LIST, ListToolsResult.class,
				this.requester::listedTools, null, this.requester.settings());
	}

	/**
	 * Lists the server's prompts ({@code prompts/list}).
	 */
	public ListSpec<ListPromptsResult> prompts() {
		return new ListSpec<>(this.requester, McpSchema.METHOD_PROMPTS_LIST, ListPromptsResult.class,
				UnaryOperator.identity(), null, this.requester.settings());
	}

	/**
	 * Lists the server's resources ({@code resources/list}).
	 */
	public ListSpec<ListResourcesResult> resources() {
		return new ListSpec<>(this.requester, McpSchema.METHOD_RESOURCES_LIST, ListResourcesResult.class,
				UnaryOperator.identity(), null, this.requester.settings());
	}

	/**
	 * Lists the server's resource templates ({@code resources/templates/list}).
	 */
	public ListSpec<ListResourceTemplatesResult> resourceTemplates() {
		return new ListSpec<>(this.requester, McpSchema.METHOD_RESOURCES_TEMPLATES_LIST,
				ListResourceTemplatesResult.class, UnaryOperator.identity(), null, this.requester.settings());
	}

	/**
	 * Calls the tool named {@code name} ({@code tools/call}).
	 * <p>
	 * When the transport mirrors tool arguments into headers, the arguments the tool's
	 * definition annotates with {@code x-mcp-header} are sent as {@code Mcp-Param-{Name}}
	 * headers. The definition comes from the client's earlier listings of the tools, or
	 * from listing all tools when the client hasn't seen the tool yet. A call the server
	 * rejects for its headers is sent once more after listing the tools again. A tool the
	 * server doesn't list, or whose annotations are invalid, isn't called; the call fails
	 * with {@link IllegalArgumentException}.
	 */
	public ToolSpec tool(String name) {
		Assert.hasText(name, "name must not be empty");
		return new ToolSpec(this.requester, name, null, null, null, null, this.requester.settings());
	}

	/**
	 * Calls a tool whose definition the caller already has ({@code tools/call}), as
	 * {@link #tool(String)} but with {@code tool} as the tool's definition.
	 */
	public ToolSpec tool(Tool tool) {
		Assert.notNull(tool, "tool must not be null");
		Assert.hasText(tool.name(), "tool name must not be empty");
		return new ToolSpec(this.requester, tool.name(), tool, null, null, null, this.requester.settings());
	}

	/**
	 * Reads the resource at {@code uri} ({@code resources/read}).
	 */
	public ResourceSpec resource(String uri) {
		Assert.hasText(uri, "uri must not be empty");
		return new ResourceSpec(this.requester, uri, null, null, this.requester.settings());
	}

	/**
	 * Lists one page of the server's skills ({@code skills/list}) when it advertises the
	 * Skills extension (SEP-2640); see {@link ListSkillsSpec}. The call fails with
	 * {@link McpUnsupportedExtensionException}, and sends no request, if the server
	 * doesn't advertise the extension.
	 */
	public ListSkillsSpec skills() {
		return new ListSkillsSpec(this.requester, this::discover, null, this.requester.settings());
	}

	/**
	 * Gets the skill at {@code uri} ({@code skills/get}), listed or not, when the server
	 * advertises the Skills extension. Like every call of this client, the {@code Mono}
	 * of the spec's call fails when subscribed, and sends no request, with an
	 * {@link IllegalArgumentException} if {@code uri} is not that of a {@code SKILL.md}
	 * and with {@link McpUnsupportedExtensionException} if the extension is not
	 * advertised.
	 * @throws IllegalArgumentException if {@code uri} is empty
	 */
	public SkillSpec skill(String uri) {
		Assert.hasText(uri, "uri must not be empty");
		return new SkillSpec(this.requester, this::discover, uri, this.requester.settings());
	}

	/**
	 * Lists one page of the direct children of the directory at {@code uri}
	 * ({@code resources/directory/read}) when the server advertises {@code directoryRead}
	 * for the Skills extension; see {@link SkillDirectorySpec}. The {@code Mono} of the
	 * spec's call fails when subscribed, and sends no request, with an
	 * {@link IllegalArgumentException} if {@code uri} ends with a slash or is not a safe
	 * skill directory ({@link SkillUris#isSafeDirectoryUri}), and with
	 * {@link McpUnsupportedExtensionException} if {@code directoryRead} is not
	 * advertised.
	 * @throws IllegalArgumentException if {@code uri} is empty
	 */
	public SkillDirectorySpec skillDirectory(String uri) {
		Assert.hasText(uri, "uri must not be empty");
		return new SkillDirectorySpec(this.requester, this::discover, uri, null, this.requester.settings());
	}

	/**
	 * Reads the file at {@code uri} of {@code skill} ({@code resources/read}) and
	 * verifies it against the manifest of the skill, as {@link SkillFileSpec} says.
	 * Nothing is read until the spec's {@code read()} is called, whose {@code Mono} fails
	 * with an {@link IllegalArgumentException}, and sends no request, if {@code skill}
	 * breaks SEP-2640 ({@link Skill#violations()}).
	 * @throws IllegalArgumentException if {@code skill} or {@code uri} is missing or
	 * empty
	 */
	public SkillFileSpec skillFile(Skill skill, String uri) {
		Assert.notNull(skill, "skill must not be null");
		Assert.hasText(uri, "uri must not be empty");
		return new SkillFileSpec(this.requester, skill, uri, this.frontmatterParser, false, false,
				this.requester.settings());
	}

	/**
	 * Gets the prompt named {@code name} ({@code prompts/get}).
	 */
	public PromptSpec prompt(String name) {
		Assert.hasText(name, "name must not be empty");
		return new PromptSpec(this.requester, name, null, null, null, this.requester.settings());
	}

	/**
	 * Asks for completions of the argument {@code argument} of a prompt or resource
	 * template ({@code completion/complete}), whose value so far is {@code value}.
	 */
	public CompletionSpec completion(CompleteReference ref, String argument, String value) {
		Assert.notNull(ref, "ref must not be null");
		return new CompletionSpec(this.requester, ref, new CompleteArgument(argument, value), null,
				this.requester.settings());
	}

	/**
	 * Listens for changes on the server ({@code subscriptions/listen}). The changes to
	 * listen for are set on the returned spec.
	 */
	public ListenSpec listen() {
		return new ListenSpec(this.requester, SubscriptionFilter.EMPTY, Map.of());
	}

	/**
	 * Asks the server for its versions, capabilities, instructions and info
	 * ({@code server/discover}). The result is kept for its {@code ttlMs}, during which
	 * it is emitted without asking the server again.
	 */
	public Mono<DiscoverResult> discover() {
		return Mono.defer(() -> {
			DiscoverResult fresh = this.discoverCache.fresh();
			if (fresh != null) {
				return Mono.just(fresh);
			}
			return this.requester
				.call(McpSchema.METHOD_SERVER_DISCOVER, null, Map.of(), this.requester.settings(), DiscoverResult.class)
				.map(this.discoverCache::keep);
		});
	}

	/**
	 * All the server's tools, as one result: the listing the client keeps, or every page
	 * of {@code tools().list()} when it keeps none; see {@link ListToolsSpec}.
	 */
	public ListToolsSpec listTools() {
		return new ListToolsSpec(this.requester, false, this.requester.settings());
	}

	@Nullable private static <V> Map<String, V> copy(@Nullable Map<String, V> map) {
		return map == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(map));
	}

	private static <H> H requireHandler(H handler) {
		Assert.notNull(handler, "handler must not be null");
		return handler;
	}

	/**
	 * Lists one page of a kind of primitive. Immutable.
	 *
	 * @param <R> the list result
	 */
	public static final class ListSpec<R extends CacheableResult> {

		private final AsyncClientRequester requester;

		private final String method;

		private final Class<R> resultType;

		// What the client does with each page it lists before returning it.
		private final UnaryOperator<R> listed;

		@Nullable private final String cursor;

		private final CallSettings<Mono<?>> settings;

		private ListSpec(AsyncClientRequester requester, String method, Class<R> resultType, UnaryOperator<R> listed,
				@Nullable String cursor, CallSettings<Mono<?>> settings) {
			this.requester = requester;
			this.method = method;
			this.resultType = resultType;
			this.listed = listed;
			this.cursor = cursor;
			this.settings = settings;
		}

		/**
		 * The page to list: the {@code nextCursor} of the previous page, or {@code null}
		 * for the first page.
		 */
		public ListSpec<R> cursor(@Nullable String cursor) {
			return new ListSpec<>(this.requester, this.method, this.resultType, this.listed, cursor, this.settings);
		}

		/**
		 * The timeout of each exchange, instead of the client's.
		 */
		public ListSpec<R> roundTimeout(Duration roundTimeout) {
			return with(this.settings.withRoundTimeout(roundTimeout));
		}

		/**
		 * The bound on the whole call, instead of the client's.
		 */
		public ListSpec<R> callTimeout(Duration callTimeout) {
			return with(this.settings.withCallTimeout(callTimeout));
		}

		/**
		 * Receives the call's progress, instead of the client's listener. The next
		 * notification, and the result, wait for the {@code Mono} it returns.
		 */
		public ListSpec<R> progress(Function<ProgressParams, Mono<Void>> listener) {
			return with(this.settings.withProgress(listener));
		}

		/**
		 * Entries added to the {@code _meta} of the request and of each of its retries,
		 * replacing those set before.
		 * @throws IllegalArgumentException for {@code progressToken} and keys with the
		 * {@code io.modelcontextprotocol/} prefix, which the client sets itself
		 */
		public ListSpec<R> meta(Map<String, ?> meta) {
			return with(this.settings.withMeta(meta));
		}

		/**
		 * Lists the page.
		 */
		public Mono<R> list() {
			return this.requester
				.call(this.method, null, new PaginatedRequest(this.cursor, null), this.settings, this.resultType)
				.map(this.listed);
		}

		private ListSpec<R> with(CallSettings<Mono<?>> settings) {
			return new ListSpec<>(this.requester, this.method, this.resultType, this.listed, this.cursor, settings);
		}

	}

	/**
	 * Lists all the server's tools as one result, kept for the shortest {@code ttlMs} of
	 * its pages and private if any page is. Immutable.
	 * <p>
	 * The client keeps the last such listing until its {@code ttlMs} has passed, and
	 * returns it instead of asking the server again. A client stands for one identity, so
	 * a private listing is kept as well. The kept listing is replaced by every listing of
	 * all tools, including the one a call by name makes, and dropped when a listen stream
	 * reports that the tools may have changed. A listing with a {@code ttlMs} of
	 * {@code 0} isn't kept.
	 * <p>
	 * A listing longer than {@link McpClient.Builder#maxListPages maxListPages} fails
	 * with {@link McpInvalidResultException}. When the transport mirrors tool arguments
	 * into headers, tools whose {@code x-mcp-header} annotations are invalid are left
	 * out, and logged.
	 */
	public static final class ListToolsSpec {

		private final AsyncClientRequester requester;

		private final boolean skipCache;

		private final CallSettings<Mono<?>> settings;

		private ListToolsSpec(AsyncClientRequester requester, boolean skipCache, CallSettings<Mono<?>> settings) {
			this.requester = requester;
			this.skipCache = skipCache;
			this.settings = settings;
		}

		/**
		 * Asks the server even when the client keeps a listing, and keeps the new one.
		 */
		public ListToolsSpec skipCache() {
			return new ListToolsSpec(this.requester, true, this.settings);
		}

		/**
		 * The timeout of each exchange, instead of the client's.
		 */
		public ListToolsSpec roundTimeout(Duration roundTimeout) {
			return with(this.settings.withRoundTimeout(roundTimeout));
		}

		/**
		 * The bound on each page's call, instead of the client's.
		 */
		public ListToolsSpec callTimeout(Duration callTimeout) {
			return with(this.settings.withCallTimeout(callTimeout));
		}

		/**
		 * Receives the progress of each page's call, instead of the client's listener.
		 * The next notification, and the result, wait for the {@code Mono} it returns.
		 */
		public ListToolsSpec progress(Function<ProgressParams, Mono<Void>> listener) {
			return with(this.settings.withProgress(listener));
		}

		/**
		 * Entries added to the {@code _meta} of each page's request, replacing those set
		 * before.
		 * @throws IllegalArgumentException for {@code progressToken} and keys with the
		 * {@code io.modelcontextprotocol/} prefix, which the client sets itself
		 */
		public ListToolsSpec meta(Map<String, ?> meta) {
			return with(this.settings.withMeta(meta));
		}

		/**
		 * Lists the tools, or returns the kept listing.
		 */
		public Mono<ListToolsResult> list() {
			return Mono.defer(() -> {
				ListToolsResult kept = this.skipCache ? null : this.requester.keptTools();
				if (kept != null) {
					return Mono.just(kept);
				}
				ListSpec<ListToolsResult> pages = new ListSpec<>(this.requester, McpSchema.METHOD_TOOLS_LIST,
						ListToolsResult.class, UnaryOperator.identity(), null, this.settings);
				return this.requester.listAllTools(cursor -> pages.cursor(cursor).list());
			});
		}

		private ListToolsSpec with(CallSettings<Mono<?>> settings) {
			return new ListToolsSpec(this.requester, this.skipCache, settings);
		}

	}

	/**
	 * A call of one tool. Immutable.
	 */
	@SuppressWarnings("deprecation")
	public static final class ToolSpec {

		private final AsyncClientRequester requester;

		private final String name;

		@Nullable private final Tool definition;

		@Nullable private final Map<String, Object> arguments;

		@Nullable private final Map<String, Object> inputResponses;

		@Nullable private final String requestState;

		private final CallSettings<Mono<?>> settings;

		private ToolSpec(AsyncClientRequester requester, String name, @Nullable Tool definition,
				@Nullable Map<String, Object> arguments, @Nullable Map<String, Object> inputResponses,
				@Nullable String requestState, CallSettings<Mono<?>> settings) {
			this.requester = requester;
			this.name = name;
			this.definition = definition;
			this.arguments = arguments;
			this.inputResponses = inputResponses;
			this.requestState = requestState;
			this.settings = settings;
		}

		/**
		 * The tool's arguments.
		 */
		public ToolSpec arguments(@Nullable Map<String, Object> arguments) {
			return new ToolSpec(this.requester, this.name, this.definition, copy(arguments), this.inputResponses,
					this.requestState, this.settings);
		}

		/**
		 * The answers to the input requests of an earlier round of this call, keyed as
		 * the server keyed the requests.
		 */
		public ToolSpec inputResponses(@Nullable Map<String, Object> inputResponses) {
			return new ToolSpec(this.requester, this.name, this.definition, this.arguments, copy(inputResponses),
					this.requestState, this.settings);
		}

		/**
		 * The {@code requestState} of an earlier round of this call, sent back as it was
		 * received.
		 */
		public ToolSpec requestState(@Nullable String requestState) {
			return new ToolSpec(this.requester, this.name, this.definition, this.arguments, this.inputResponses,
					requestState, this.settings);
		}

		/**
		 * The timeout of each exchange, instead of the client's.
		 */
		public ToolSpec roundTimeout(Duration roundTimeout) {
			return with(this.settings.withRoundTimeout(roundTimeout));
		}

		/**
		 * The bound on the whole call, including the time spent answering input, instead
		 * of the client's.
		 */
		public ToolSpec callTimeout(Duration callTimeout) {
			return with(this.settings.withCallTimeout(callTimeout));
		}

		/**
		 * Receives the call's progress, instead of the client's listener. The next
		 * notification, and the result, wait for the {@code Mono} it returns.
		 */
		public ToolSpec progress(Function<ProgressParams, Mono<Void>> listener) {
			return with(this.settings.withProgress(listener));
		}

		/**
		 * Entries added to the {@code _meta} of the request and of each of its retries,
		 * replacing those set before.
		 * @throws IllegalArgumentException for {@code progressToken} and keys with the
		 * {@code io.modelcontextprotocol/} prefix, which the client sets itself
		 */
		public ToolSpec meta(Map<String, ?> meta) {
			return with(this.settings.withMeta(meta));
		}

		/**
		 * Answers the form-mode elicitations of this call, instead of the client's form
		 * handler.
		 */
		public ToolSpec formElicitation(McpAsyncElicitationHandler<ElicitFormRequest> handler) {
			return with(this.settings.withFormElicitation(requireHandler(handler)::elicit));
		}

		/**
		 * Answers the URL-mode elicitations of this call, instead of the client's URL
		 * handler.
		 */
		public ToolSpec urlElicitation(McpAsyncElicitationHandler<ElicitUrlRequest> handler) {
			return with(this.settings.withUrlElicitation(requireHandler(handler)::elicit));
		}

		/**
		 * Calls the tool and emits its result, answering the server's input requests
		 * along the way.
		 */
		public Mono<CallToolResult> call() {
			return this.requester.callTool(this.name, request(), this.settings, this.definition);
		}

		/**
		 * Sends the call once and emits the server's answer: a {@link CallToolResult} or
		 * an {@link InputRequiredResult}.
		 */
		public Mono<CallToolOutcome> callOnce() {
			return this.requester.onceTool(this.name, request(), this.settings, this.definition)
				.cast(CallToolOutcome.class);
		}

		private CallToolRequest request() {
			return new CallToolRequest(this.name, this.arguments, this.inputResponses, this.requestState, null);
		}

		private ToolSpec with(CallSettings<Mono<?>> settings) {
			return new ToolSpec(this.requester, this.name, this.definition, this.arguments, this.inputResponses,
					this.requestState, settings);
		}

	}

	/**
	 * A read of one resource. Immutable.
	 */
	@SuppressWarnings("deprecation")
	public static final class ResourceSpec {

		private final AsyncClientRequester requester;

		private final String uri;

		@Nullable private final Map<String, Object> inputResponses;

		@Nullable private final String requestState;

		private final CallSettings<Mono<?>> settings;

		private ResourceSpec(AsyncClientRequester requester, String uri, @Nullable Map<String, Object> inputResponses,
				@Nullable String requestState, CallSettings<Mono<?>> settings) {
			this.requester = requester;
			this.uri = uri;
			this.inputResponses = inputResponses;
			this.requestState = requestState;
			this.settings = settings;
		}

		/**
		 * The answers to the input requests of an earlier round of this read, keyed as
		 * the server keyed the requests.
		 */
		public ResourceSpec inputResponses(@Nullable Map<String, Object> inputResponses) {
			return new ResourceSpec(this.requester, this.uri, copy(inputResponses), this.requestState, this.settings);
		}

		/**
		 * The {@code requestState} of an earlier round of this read, sent back as it was
		 * received.
		 */
		public ResourceSpec requestState(@Nullable String requestState) {
			return new ResourceSpec(this.requester, this.uri, this.inputResponses, requestState, this.settings);
		}

		/**
		 * The timeout of each exchange, instead of the client's.
		 */
		public ResourceSpec roundTimeout(Duration roundTimeout) {
			return with(this.settings.withRoundTimeout(roundTimeout));
		}

		/**
		 * The bound on the whole read, including the time spent answering input, instead
		 * of the client's.
		 */
		public ResourceSpec callTimeout(Duration callTimeout) {
			return with(this.settings.withCallTimeout(callTimeout));
		}

		/**
		 * Receives the read's progress, instead of the client's listener. The next
		 * notification, and the result, wait for the {@code Mono} it returns.
		 */
		public ResourceSpec progress(Function<ProgressParams, Mono<Void>> listener) {
			return with(this.settings.withProgress(listener));
		}

		/**
		 * Entries added to the {@code _meta} of the request and of each of its retries,
		 * replacing those set before.
		 * @throws IllegalArgumentException for {@code progressToken} and keys with the
		 * {@code io.modelcontextprotocol/} prefix, which the client sets itself
		 */
		public ResourceSpec meta(Map<String, ?> meta) {
			return with(this.settings.withMeta(meta));
		}

		/**
		 * Answers the form-mode elicitations of this read, instead of the client's form
		 * handler.
		 */
		public ResourceSpec formElicitation(McpAsyncElicitationHandler<ElicitFormRequest> handler) {
			return with(this.settings.withFormElicitation(requireHandler(handler)::elicit));
		}

		/**
		 * Answers the URL-mode elicitations of this read, instead of the client's URL
		 * handler.
		 */
		public ResourceSpec urlElicitation(McpAsyncElicitationHandler<ElicitUrlRequest> handler) {
			return with(this.settings.withUrlElicitation(requireHandler(handler)::elicit));
		}

		/**
		 * Reads the resource and emits its contents, answering the server's input
		 * requests along the way.
		 */
		public Mono<ReadResourceResult> read() {
			return this.requester.call(McpSchema.METHOD_RESOURCES_READ, this.uri, request(), this.settings,
					ReadResourceResult.class);
		}

		/**
		 * Sends the read once and emits the server's answer: a {@link ReadResourceResult}
		 * or an {@link InputRequiredResult}.
		 */
		public Mono<ReadResourceOutcome> readOnce() {
			return this.requester
				.once(McpSchema.METHOD_RESOURCES_READ, this.uri, request(), this.settings, ReadResourceResult.class)
				.cast(ReadResourceOutcome.class);
		}

		private ReadResourceRequest request() {
			return new ReadResourceRequest(this.uri, this.inputResponses, this.requestState, null);
		}

		private ResourceSpec with(CallSettings<Mono<?>> settings) {
			return new ResourceSpec(this.requester, this.uri, this.inputResponses, this.requestState, settings);
		}

	}

	/**
	 * Lists one page of the server's skills. Immutable.
	 * <p>
	 * The page leaves out, with a {@code WARN} each, a skill that breaks SEP-2640
	 * ({@link Skill#violations()}), a {@code null} skill and every repeat of a URI within
	 * the page, so that one bad skill doesn't hide the others. A skill repeated on
	 * another page is not detected, and a skill may be listed on none:
	 * {@link #cursor(String)} walks the pages, and {@link McpAsyncClient#skill} gets any
	 * skill by URI. A caller that walks the pages stops at a cursor it has already used
	 * and dedupes the skills. Listing reads no skill file.
	 */
	public static final class ListSkillsSpec {

		private final AsyncClientRequester requester;

		private final Supplier<Mono<DiscoverResult>> discover;

		@Nullable private final String cursor;

		private final CallSettings<Mono<?>> settings;

		private ListSkillsSpec(AsyncClientRequester requester, Supplier<Mono<DiscoverResult>> discover,
				@Nullable String cursor, CallSettings<Mono<?>> settings) {
			this.requester = requester;
			this.discover = discover;
			this.cursor = cursor;
			this.settings = settings;
		}

		/**
		 * The page to list: the {@code nextCursor} of the previous page, or {@code null}
		 * for the first page.
		 */
		public ListSkillsSpec cursor(@Nullable String cursor) {
			return new ListSkillsSpec(this.requester, this.discover, cursor, this.settings);
		}

		/**
		 * The timeout of each exchange, instead of the client's.
		 */
		public ListSkillsSpec roundTimeout(Duration roundTimeout) {
			return with(this.settings.withRoundTimeout(roundTimeout));
		}

		/**
		 * The bound on the whole call, instead of the client's.
		 */
		public ListSkillsSpec callTimeout(Duration callTimeout) {
			return with(this.settings.withCallTimeout(callTimeout));
		}

		/**
		 * Receives the call's progress, instead of the client's listener. The next
		 * notification, and the result, wait for the {@code Mono} it returns.
		 */
		public ListSkillsSpec progress(Function<ProgressParams, Mono<Void>> listener) {
			return with(this.settings.withProgress(listener));
		}

		/**
		 * Entries added to the {@code _meta} of the request, replacing those set before.
		 * @throws IllegalArgumentException for {@code progressToken} and keys with the
		 * {@code io.modelcontextprotocol/} prefix, which the client sets itself
		 */
		public ListSkillsSpec meta(Map<String, ?> meta) {
			return with(this.settings.withMeta(meta));
		}

		/**
		 * Lists the page.
		 */
		public Mono<ListSkillsResult> list() {
			return this.discover.get().flatMap(discovered -> {
				SkillChecks.requireExtension(discovered);
				return this.requester.call(SkillsSchema.METHOD_SKILLS_LIST, null,
						new PaginatedRequest(this.cursor, null), this.settings, ListSkillsResult.class);
			}).map(SkillChecks::listed);
		}

		private ListSkillsSpec with(CallSettings<Mono<?>> settings) {
			return new ListSkillsSpec(this.requester, this.discover, this.cursor, settings);
		}

	}

	/**
	 * A get of one skill. Immutable.
	 */
	public static final class SkillSpec {

		private final AsyncClientRequester requester;

		private final Supplier<Mono<DiscoverResult>> discover;

		private final String uri;

		private final CallSettings<Mono<?>> settings;

		private SkillSpec(AsyncClientRequester requester, Supplier<Mono<DiscoverResult>> discover, String uri,
				CallSettings<Mono<?>> settings) {
			this.requester = requester;
			this.discover = discover;
			this.uri = uri;
			this.settings = settings;
		}

		/**
		 * The timeout of each exchange, instead of the client's.
		 */
		public SkillSpec roundTimeout(Duration roundTimeout) {
			return with(this.settings.withRoundTimeout(roundTimeout));
		}

		/**
		 * The bound on the whole call, instead of the client's.
		 */
		public SkillSpec callTimeout(Duration callTimeout) {
			return with(this.settings.withCallTimeout(callTimeout));
		}

		/**
		 * Receives the call's progress, instead of the client's listener. The next
		 * notification, and the result, wait for the {@code Mono} it returns.
		 */
		public SkillSpec progress(Function<ProgressParams, Mono<Void>> listener) {
			return with(this.settings.withProgress(listener));
		}

		/**
		 * Entries added to the {@code _meta} of the request, replacing those set before.
		 * @throws IllegalArgumentException for {@code progressToken} and keys with the
		 * {@code io.modelcontextprotocol/} prefix, which the client sets itself
		 */
		public SkillSpec meta(Map<String, ?> meta) {
			return with(this.settings.withMeta(meta));
		}

		/**
		 * Gets the skill.
		 * @throws IllegalArgumentException when the URI is not that of a
		 * {@code SKILL.md}, before any request
		 * @throws McpInvalidResultException when the server answers another skill than
		 * the one asked for, or one that breaks SEP-2640
		 */
		public Mono<GetSkillResult> get() {
			return Mono.defer(() -> {
				SkillChecks.requireSkillMdUri(this.uri);
				return this.discover.get();
			}).flatMap(discovered -> {
				SkillChecks.requireExtension(discovered);
				return this.requester.call(SkillsSchema.METHOD_SKILLS_GET, null, new GetSkillRequest(this.uri, null),
						this.settings, GetSkillResult.class);
			}).map(result -> SkillChecks.got(this.uri, result));
		}

		private SkillSpec with(CallSettings<Mono<?>> settings) {
			return new SkillSpec(this.requester, this.discover, this.uri, settings);
		}

	}

	/**
	 * Lists one page of the direct children of a directory of a skill. Immutable.
	 * <p>
	 * The children are not read: the page is their metadata. It leaves out, with a
	 * {@code WARN} each, the children that are not direct children of the directory,
	 * repeat a URI or have no name. A caller that walks the pages with
	 * {@link #cursor(String)} stops at a cursor it has already used.
	 */
	public static final class SkillDirectorySpec {

		private final AsyncClientRequester requester;

		private final Supplier<Mono<DiscoverResult>> discover;

		private final String uri;

		@Nullable private final String cursor;

		private final CallSettings<Mono<?>> settings;

		private SkillDirectorySpec(AsyncClientRequester requester, Supplier<Mono<DiscoverResult>> discover, String uri,
				@Nullable String cursor, CallSettings<Mono<?>> settings) {
			this.requester = requester;
			this.discover = discover;
			this.uri = uri;
			this.cursor = cursor;
			this.settings = settings;
		}

		/**
		 * The page to list: the {@code nextCursor} of the previous page, or {@code null}
		 * for the first page.
		 */
		public SkillDirectorySpec cursor(@Nullable String cursor) {
			return new SkillDirectorySpec(this.requester, this.discover, this.uri, cursor, this.settings);
		}

		/**
		 * The timeout of each exchange, instead of the client's.
		 */
		public SkillDirectorySpec roundTimeout(Duration roundTimeout) {
			return with(this.settings.withRoundTimeout(roundTimeout));
		}

		/**
		 * The bound on the whole call, instead of the client's.
		 */
		public SkillDirectorySpec callTimeout(Duration callTimeout) {
			return with(this.settings.withCallTimeout(callTimeout));
		}

		/**
		 * Receives the call's progress, instead of the client's listener. The next
		 * notification, and the result, wait for the {@code Mono} it returns.
		 */
		public SkillDirectorySpec progress(Function<ProgressParams, Mono<Void>> listener) {
			return with(this.settings.withProgress(listener));
		}

		/**
		 * Entries added to the {@code _meta} of the request, replacing those set before.
		 * @throws IllegalArgumentException for {@code progressToken} and keys with the
		 * {@code io.modelcontextprotocol/} prefix, which the client sets itself
		 */
		public SkillDirectorySpec meta(Map<String, ?> meta) {
			return with(this.settings.withMeta(meta));
		}

		/**
		 * Lists the page.
		 * @throws IllegalArgumentException when the URI ends with a slash or is not a
		 * safe skill directory, before any request
		 */
		public Mono<ReadResourceDirectoryResult> list() {
			return Mono.defer(() -> {
				SkillChecks.requireNoTrailingSlash(this.uri);
				SkillChecks.requireSafeDirectoryUri(this.uri);
				return this.discover.get();
			}).flatMap(discovered -> {
				SkillChecks.requireDirectoryRead(discovered);
				return this.requester.call(SkillsSchema.METHOD_RESOURCES_DIRECTORY_READ, null,
						new ReadResourceDirectoryRequest(this.uri, this.cursor, null), this.settings,
						ReadResourceDirectoryResult.class);
			}).map(result -> SkillChecks.directoryListed(this.uri, result));
		}

		private SkillDirectorySpec with(CallSettings<Mono<?>> settings) {
			return new SkillDirectorySpec(this.requester, this.discover, this.uri, this.cursor, settings);
		}

	}

	/**
	 * A read of one file of a skill, verified against the manifest of the skill.
	 * Immutable.
	 * <p>
	 * The file must be within the root of the skill and listed in its manifest, or the
	 * read fails with {@link McpSkillVerificationException.Reason#UNLISTED} before any
	 * request. A dynamic skill has no manifest, so its files fail with
	 * {@link McpSkillVerificationException.Reason#DYNAMIC} unless
	 * {@link #allowUnverified()} is set. Once read, the raw bytes of the content (the
	 * UTF-8 bytes of a text, the decoded bytes of a blob) must have the manifest's size
	 * and SHA-256, or the read fails with
	 * {@link McpSkillVerificationException.Reason#SIZE} or
	 * {@link McpSkillVerificationException.Reason#DIGEST}, and the content must not be
	 * used. To read a file without verifying it, use {@link McpAsyncClient#resource}.
	 * <p>
	 * A {@code SKILL.md} is also checked after that: the frontmatter that the client's
	 * {@link SkillFrontmatterParser} finds in its text must equal the listed one once
	 * both are normalised through the client's {@code McpJsonMapper}, or the read fails
	 * with {@link McpSkillVerificationException.Reason#FRONTMATTER}. Without a parser the
	 * read fails with an {@code IllegalStateException} before any request, unless
	 * {@link #skipFrontmatterCheck()} is set.
	 * <p>
	 * The read is stateless: the host passes only a skill it obtained from this client's
	 * own server, stops using a skill's files after a failure, and refreshes the skill
	 * with {@code skill(uri).get()} instead of retrying the same read. See the client
	 * documentation; the checks are those of {@link SkillVerifier}. They run on the
	 * thread that received the response, so a host that does heavy work with the result
	 * should {@code publishOn} its own scheduler.
	 */
	public static final class SkillFileSpec {

		private final AsyncClientRequester requester;

		private final Skill skill;

		private final String uri;

		@Nullable private final SkillFrontmatterParser frontmatterParser;

		private final boolean allowUnverified;

		private final boolean skipFrontmatterCheck;

		private final CallSettings<Mono<?>> settings;

		private SkillFileSpec(AsyncClientRequester requester, Skill skill, String uri,
				@Nullable SkillFrontmatterParser frontmatterParser, boolean allowUnverified,
				boolean skipFrontmatterCheck, CallSettings<Mono<?>> settings) {
			this.requester = requester;
			this.skill = skill;
			this.uri = uri;
			this.frontmatterParser = frontmatterParser;
			this.allowUnverified = allowUnverified;
			this.skipFrontmatterCheck = skipFrontmatterCheck;
			this.settings = settings;
		}

		/**
		 * Reads a file of a dynamic skill, which has no manifest to verify it against,
		 * instead of failing with {@link McpSkillVerificationException.Reason#DYNAMIC}.
		 * What is read is not verified: the file must still be within the skill's root,
		 * and the answer must be for that one file, but its content is whatever the
		 * server says. It changes nothing for a skill with a manifest.
		 */
		public SkillFileSpec allowUnverified() {
			return new SkillFileSpec(this.requester, this.skill, this.uri, this.frontmatterParser, true,
					this.skipFrontmatterCheck, this.settings);
		}

		/**
		 * Loads the {@code SKILL.md} without comparing its frontmatter with the one the
		 * server listed, which the specification requires of a host before it loads a
		 * skill. Only for a caller that compares them itself, or that accepts the risk
		 * for this read (a {@code SKILL.md} whose frontmatter says more than the listing,
		 * for instance {@code allowed-tools}, is not what the user was shown). Without a
		 * client {@code skillFrontmatterParser}, reading a {@code SKILL.md} fails with an
		 * {@code IllegalStateException} unless this is set. It changes nothing for
		 * another file, and the size and digest are still verified.
		 */
		public SkillFileSpec skipFrontmatterCheck() {
			return new SkillFileSpec(this.requester, this.skill, this.uri, this.frontmatterParser, this.allowUnverified,
					true, this.settings);
		}

		/**
		 * The timeout of each exchange, instead of the client's.
		 */
		public SkillFileSpec roundTimeout(Duration roundTimeout) {
			return with(this.settings.withRoundTimeout(roundTimeout));
		}

		/**
		 * The bound on the whole read, including the time spent answering input, instead
		 * of the client's.
		 */
		public SkillFileSpec callTimeout(Duration callTimeout) {
			return with(this.settings.withCallTimeout(callTimeout));
		}

		/**
		 * Receives the read's progress, instead of the client's listener. The next
		 * notification, and the result, wait for the {@code Mono} it returns.
		 */
		public SkillFileSpec progress(Function<ProgressParams, Mono<Void>> listener) {
			return with(this.settings.withProgress(listener));
		}

		/**
		 * Entries added to the {@code _meta} of the request, replacing those set before.
		 * @throws IllegalArgumentException for {@code progressToken} and keys with the
		 * {@code io.modelcontextprotocol/} prefix, which the client sets itself
		 */
		public SkillFileSpec meta(Map<String, ?> meta) {
			return with(this.settings.withMeta(meta));
		}

		/**
		 * Reads the file and emits its contents once they are verified.
		 * @throws IllegalArgumentException when the skill breaks SEP-2640, before any
		 * request
		 * @throws McpSkillVerificationException when the file is not within the skill's
		 * root or not listed in its manifest (before any request), the skill is dynamic
		 * and unverified reads are not allowed (before any request), or the content
		 * doesn't match the manifest
		 * @throws McpInvalidResultException when the answer doesn't have exactly one
		 * content to verify, or the content of a blob is not Base64
		 * @throws IllegalStateException for a {@code SKILL.md} when the client has no
		 * frontmatter parser and {@link #skipFrontmatterCheck()} is not set, before any
		 * request
		 */
		public Mono<ReadResourceResult> read() {
			return Mono.defer(() -> {
				SkillVerifier.requireValid(this.skill);
				SkillResource entry = SkillVerifier.entry(this.skill, SkillVerifier.index(this.skill), this.uri,
						this.allowUnverified);
				SkillChecks.requireFrontmatterCheck(this.skill, this.uri, this.skipFrontmatterCheck,
						this.frontmatterParser);
				return this.requester
					.call(McpSchema.METHOD_RESOURCES_READ, this.uri, ReadResourceRequest.builder(this.uri).build(),
							this.settings, ReadResourceResult.class)
					.map(result -> SkillChecks.fileRead(this.skill, this.uri, entry, this.skipFrontmatterCheck,
							this.frontmatterParser, this.requester.jsonMapper(), result));
			});
		}

		private SkillFileSpec with(CallSettings<Mono<?>> settings) {
			return new SkillFileSpec(this.requester, this.skill, this.uri, this.frontmatterParser, this.allowUnverified,
					this.skipFrontmatterCheck, settings);
		}

	}

	/**
	 * A get of one prompt. Immutable.
	 */
	@SuppressWarnings("deprecation")
	public static final class PromptSpec {

		private final AsyncClientRequester requester;

		private final String name;

		@Nullable private final Map<String, String> arguments;

		@Nullable private final Map<String, Object> inputResponses;

		@Nullable private final String requestState;

		private final CallSettings<Mono<?>> settings;

		private PromptSpec(AsyncClientRequester requester, String name, @Nullable Map<String, String> arguments,
				@Nullable Map<String, Object> inputResponses, @Nullable String requestState,
				CallSettings<Mono<?>> settings) {
			this.requester = requester;
			this.name = name;
			this.arguments = arguments;
			this.inputResponses = inputResponses;
			this.requestState = requestState;
			this.settings = settings;
		}

		/**
		 * The prompt's arguments.
		 */
		public PromptSpec arguments(@Nullable Map<String, String> arguments) {
			return new PromptSpec(this.requester, this.name, copy(arguments), this.inputResponses, this.requestState,
					this.settings);
		}

		/**
		 * The answers to the input requests of an earlier round of this get, keyed as the
		 * server keyed the requests.
		 */
		public PromptSpec inputResponses(@Nullable Map<String, Object> inputResponses) {
			return new PromptSpec(this.requester, this.name, this.arguments, copy(inputResponses), this.requestState,
					this.settings);
		}

		/**
		 * The {@code requestState} of an earlier round of this get, sent back as it was
		 * received.
		 */
		public PromptSpec requestState(@Nullable String requestState) {
			return new PromptSpec(this.requester, this.name, this.arguments, this.inputResponses, requestState,
					this.settings);
		}

		/**
		 * The timeout of each exchange, instead of the client's.
		 */
		public PromptSpec roundTimeout(Duration roundTimeout) {
			return with(this.settings.withRoundTimeout(roundTimeout));
		}

		/**
		 * The bound on the whole get, including the time spent answering input, instead
		 * of the client's.
		 */
		public PromptSpec callTimeout(Duration callTimeout) {
			return with(this.settings.withCallTimeout(callTimeout));
		}

		/**
		 * Receives the get's progress, instead of the client's listener. The next
		 * notification, and the result, wait for the {@code Mono} it returns.
		 */
		public PromptSpec progress(Function<ProgressParams, Mono<Void>> listener) {
			return with(this.settings.withProgress(listener));
		}

		/**
		 * Entries added to the {@code _meta} of the request and of each of its retries,
		 * replacing those set before.
		 * @throws IllegalArgumentException for {@code progressToken} and keys with the
		 * {@code io.modelcontextprotocol/} prefix, which the client sets itself
		 */
		public PromptSpec meta(Map<String, ?> meta) {
			return with(this.settings.withMeta(meta));
		}

		/**
		 * Answers the form-mode elicitations of this get, instead of the client's form
		 * handler.
		 */
		public PromptSpec formElicitation(McpAsyncElicitationHandler<ElicitFormRequest> handler) {
			return with(this.settings.withFormElicitation(requireHandler(handler)::elicit));
		}

		/**
		 * Answers the URL-mode elicitations of this get, instead of the client's URL
		 * handler.
		 */
		public PromptSpec urlElicitation(McpAsyncElicitationHandler<ElicitUrlRequest> handler) {
			return with(this.settings.withUrlElicitation(requireHandler(handler)::elicit));
		}

		/**
		 * Gets the prompt and emits its messages, answering the server's input requests
		 * along the way.
		 */
		public Mono<GetPromptResult> get() {
			return this.requester.call(McpSchema.METHOD_PROMPTS_GET, this.name, request(), this.settings,
					GetPromptResult.class);
		}

		/**
		 * Sends the get once and emits the server's answer: a {@link GetPromptResult} or
		 * an {@link InputRequiredResult}.
		 */
		public Mono<GetPromptOutcome> getOnce() {
			return this.requester
				.once(McpSchema.METHOD_PROMPTS_GET, this.name, request(), this.settings, GetPromptResult.class)
				.cast(GetPromptOutcome.class);
		}

		private GetPromptRequest request() {
			return new GetPromptRequest(this.name, this.arguments, this.inputResponses, this.requestState, null);
		}

		private PromptSpec with(CallSettings<Mono<?>> settings) {
			return new PromptSpec(this.requester, this.name, this.arguments, this.inputResponses, this.requestState,
					settings);
		}

	}

	/**
	 * A request for completions of one argument. Immutable.
	 */
	public static final class CompletionSpec {

		private final AsyncClientRequester requester;

		private final CompleteReference ref;

		private final CompleteArgument argument;

		@Nullable private final Map<String, String> context;

		private final CallSettings<Mono<?>> settings;

		private CompletionSpec(AsyncClientRequester requester, CompleteReference ref, CompleteArgument argument,
				@Nullable Map<String, String> context, CallSettings<Mono<?>> settings) {
			this.requester = requester;
			this.ref = ref;
			this.argument = argument;
			this.context = context;
			this.settings = settings;
		}

		/**
		 * The values of the other arguments, already resolved.
		 */
		public CompletionSpec context(@Nullable Map<String, String> arguments) {
			return new CompletionSpec(this.requester, this.ref, this.argument, copy(arguments), this.settings);
		}

		/**
		 * The timeout of each exchange, instead of the client's.
		 */
		public CompletionSpec roundTimeout(Duration roundTimeout) {
			return with(this.settings.withRoundTimeout(roundTimeout));
		}

		/**
		 * The bound on the whole call, instead of the client's.
		 */
		public CompletionSpec callTimeout(Duration callTimeout) {
			return with(this.settings.withCallTimeout(callTimeout));
		}

		/**
		 * Receives the call's progress, instead of the client's listener. The next
		 * notification, and the result, wait for the {@code Mono} it returns.
		 */
		public CompletionSpec progress(Function<ProgressParams, Mono<Void>> listener) {
			return with(this.settings.withProgress(listener));
		}

		/**
		 * Entries added to the {@code _meta} of the request and of each of its retries,
		 * replacing those set before.
		 * @throws IllegalArgumentException for {@code progressToken} and keys with the
		 * {@code io.modelcontextprotocol/} prefix, which the client sets itself
		 */
		public CompletionSpec meta(Map<String, ?> meta) {
			return with(this.settings.withMeta(meta));
		}

		/**
		 * Asks for the completions.
		 */
		public Mono<CompleteResult> complete() {
			CompleteContext completeContext = this.context == null ? null : new CompleteContext(this.context);
			return this.requester.call(McpSchema.METHOD_COMPLETION_COMPLETE, null,
					new CompleteRequest(this.ref, this.argument, null, completeContext), this.settings,
					CompleteResult.class);
		}

		private CompletionSpec with(CallSettings<Mono<?>> settings) {
			return new CompletionSpec(this.requester, this.ref, this.argument, this.context, settings);
		}

	}

	/**
	 * A listen stream: the changes to listen for, and the stream's events. Immutable.
	 */
	public static final class ListenSpec {

		private final AsyncClientRequester requester;

		private final SubscriptionFilter filter;

		private final Map<String, Object> meta;

		private ListenSpec(AsyncClientRequester requester, SubscriptionFilter filter, Map<String, Object> meta) {
			this.requester = requester;
			this.filter = filter;
			this.meta = meta;
		}

		/**
		 * Listens for changes of the server's tools.
		 */
		public ListenSpec toolsChanged() {
			return withFilter(SubscriptionFilter.TOOLS_LIST_CHANGED, true);
		}

		/**
		 * Listens for changes of the server's prompts.
		 */
		public ListenSpec promptsChanged() {
			return withFilter(SubscriptionFilter.PROMPTS_LIST_CHANGED, true);
		}

		/**
		 * Listens for changes of the server's list of resources.
		 */
		public ListenSpec resourcesChanged() {
			return withFilter(SubscriptionFilter.RESOURCES_LIST_CHANGED, true);
		}

		/**
		 * Listens for updates of the resources at {@code uris}, in addition to those
		 * already set.
		 */
		public ListenSpec resourceUpdates(String... uris) {
			Assert.notNull(uris, "uris must not be null");
			Set<String> merged = new LinkedHashSet<>();
			merged.addAll(this.filter.resourceSubscriptionsOrEmpty());
			for (String uri : uris) {
				Assert.hasText(uri, "uri must not be empty");
				merged.add(uri);
			}
			return withFilter(SubscriptionFilter.RESOURCE_SUBSCRIPTIONS, List.copyOf(merged));
		}

		/**
		 * Entries added to the {@code _meta} of the stream's request, replacing those set
		 * before.
		 * @throws IllegalArgumentException for {@code progressToken} and keys with the
		 * {@code io.modelcontextprotocol/} prefix, which the client sets itself
		 */
		public ListenSpec meta(Map<String, ?> meta) {
			return new ListenSpec(this.requester, this.filter, RequestMeta.applicationEntries(meta));
		}

		/**
		 * The stream's events. Each subscription sends one request, for the
		 * {@link McpTransportContext} in the subscriber's context, and receives
		 * {@link SubscriptionEvent.Subscribed} first, then the changes the server agreed
		 * to report. Changes the server reports beyond those are dropped and logged.
		 * <p>
		 * No timeout applies. The {@code Flux} completes when the server ends the stream
		 * with a result, fails with {@link McpSubscriptionLostException} when the stream
		 * breaks or ends without one, with {@link McpException} when the server answers
		 * with an error, and with the exception of the transport otherwise, such as an
		 * authorization failure. Cancelling the subscription closes the stream. To keep
		 * listening, subscribe again, for example with {@code retryWhen}; each new
		 * connection starts with {@code Subscribed} again.
		 * <p>
		 * Events are emitted on transport threads, so code that reacts to them must not
		 * block, and a slow subscriber holds up its stream.
		 */
		public Flux<SubscriptionEvent> events() {
			return this.requester.listen(this.filter, this.meta);
		}

		/**
		 * Listens for what an extension defines: {@code value} under {@code field} in the
		 * request's filter, replacing a value set before for that field.
		 * {@link SubscriptionEvent.Subscribed#missing()} reports it like the core fields
		 * when the server doesn't agree to it.
		 * @param value a JSON value: a boolean, number, string, list or map
		 */
		public ListenSpec filter(String field, Object value) {
			Assert.hasText(field, "field must not be empty");
			Assert.notNull(value, "value must not be null");
			return withFilter(field, value);
		}

		private ListenSpec withFilter(String field, Object value) {
			return new ListenSpec(this.requester, this.filter.with(field, value), this.meta);
		}

	}

}
