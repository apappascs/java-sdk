---
title: MCP Client (2026-07-28)
description: Call stateless MCP servers of the 2026-07-28 specification revision with the modern client API
---

# MCP Client (2026-07-28)

!!! note
    The modern client is available since 2.2.0. Its API, in the `io.modelcontextprotocol.modern` packages,
    may change in minor releases until 3.0, and [some parts of the revision](#not-yet-supported) are not
    implemented. For servers of earlier revisions, use the [legacy client](client.md).

## Overview

The modern client talks to servers of the stateless
[2026-07-28 MCP specification revision](https://modelcontextprotocol.io/specification/2026-07-28).
It lives in `io.modelcontextprotocol.modern.client`, next to the legacy client, and shares no types with it:
it has its own `McpClient`, its own `McpSchema`, and its own transports. Both ship in `mcp-core`, so no extra
dependency is needed.

The 2026-07-28 revision removes sessions and the `initialize` handshake. Every request carries the protocol
version and the client's capabilities in its `_meta`. The modern client is built around that:

- **Nothing to initialize.** Building a client does no I/O. The first request goes out when the first call
  starts.
- **One client per user.** A client stands for one identity. It is cheap to create, so an application that
  serves several users creates one client per user. See [Identity and Authorization](#identity-and-authorization).
- **Shared transports.** A transport keeps no state about calls. Many clients can share one transport, and so
  one connection pool. A client does not own its transport; whoever created the transport closes it.
- **Immutable request specs.** Each operation starts from a spec, for example
  `client.tool("echo").arguments(args).call()`. Every setter returns a new spec, so a configured spec can be
  kept and reused.
- **The protocol details are handled for you.** The client adds the `_meta` block, negotiates the protocol
  version, answers the server's input requests, and sets the `Mcp-*` headers.

### Modern or legacy?

| | Modern client | [Legacy client](client.md) |
|---|---|---|
| Package | `io.modelcontextprotocol.modern.client` | `io.modelcontextprotocol.client` |
| Spec revision | 2026-07-28 | 2025-11-25 and earlier |
| Startup | None | `initialize()` handshake |
| Sessions | No | Yes |
| Elicitation | Input request answered in a retry of the call | Server-to-client request |
| Sampling, roots | Not supported | Supported |
| Logging | Not supported (deprecated by the revision) | Supported |

The modern client only speaks the 2026-07-28 protocol version. It cannot call servers that expect an
`initialize` handshake.

## Quick Start

A client that lists the server's tools and calls one over HTTP:

=== "Sync"

    ```java
    import java.util.Map;

    import io.modelcontextprotocol.modern.McpSchema.CallToolResult;
    import io.modelcontextprotocol.modern.McpSchema.Implementation;
    import io.modelcontextprotocol.modern.McpSchema.Tool;
    import io.modelcontextprotocol.modern.client.McpClient;
    import io.modelcontextprotocol.modern.client.McpSyncClient;
    import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;

    HttpClientMcpTransport transport = HttpClientMcpTransport.builder("http://localhost:8080/mcp").build();

    McpSyncClient client = McpClient.sync(transport)
        .clientInfo(Implementation.builder("my-client", "1.0.0").build())
        .build();

    for (Tool tool : client.listTools().list().tools()) {
        System.out.println(tool.name());
    }

    CallToolResult result = client.tool("echo")
        .arguments(Map.of("text", "Hello"))
        .call();
    System.out.println(result.content());
    ```

=== "Async"

    ```java
    import java.util.Map;

    import io.modelcontextprotocol.modern.McpSchema.CallToolResult;
    import io.modelcontextprotocol.modern.McpSchema.Implementation;
    import io.modelcontextprotocol.modern.client.McpAsyncClient;
    import io.modelcontextprotocol.modern.client.McpClient;
    import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;

    HttpClientMcpTransport transport = HttpClientMcpTransport.builder("http://localhost:8080/mcp").build();

    McpAsyncClient client = McpClient.async(transport)
        .clientInfo(Implementation.builder("my-client", "1.0.0").build())
        .build();

    CallToolResult result = client.listTools().list()
        .doOnNext(tools -> tools.tools().forEach(tool -> System.out.println(tool.name())))
        .then(client.tool("echo")
            .arguments(Map.of("text", "Hello"))
            .call())
        .block(); // block() only to keep the example short
    System.out.println(result.content());
    ```

Clients are immutable and thread-safe. There is nothing to start and nothing to close on the client.

Builder options:

| Method | Purpose |
|---|---|
| `clientInfo(Implementation)` | The client's name and version, sent in `_meta` of every request. Optional, but recommended. |
| `roundTimeout(Duration)` | Timeout of one network exchange. Defaults to 20 seconds. See [Timeouts](#timeouts). |
| `callTimeout(Duration)` | Bound on a whole call. None by default. See [Timeouts](#timeouts). |
| `formElicitation(...)` / `urlElicitation(...)` | Handlers that answer the server's input requests. See [Elicitation](#elicitation). |
| `progress(...)` | Listener for progress notifications. See [Progress](#progress). |
| `transportContextProvider(Supplier)` | Sync only. The identity of each call. See [Identity and Authorization](#identity-and-authorization). |
| `maxInputRounds(int)` | How many times a call answers input requests before it fails. Defaults to 10. |
| `maxListPages(int)` | How many pages a listing of all pages reads before it fails. Defaults to 100. |
| `skillFrontmatterParser(SkillFrontmatterParser)` | Parses the YAML frontmatter of a `SKILL.md`, so that the client can compare it with the listed one. Without it, reading a `SKILL.md` needs `skipFrontmatterCheck()`. See [Comparing the Frontmatter](#comparing-the-frontmatter). |
| `jsonMapper(McpJsonMapper)` | JSON mapper. Defaults to `McpJsonDefaults.getMapper()`. |

## Transports

### Streamable HTTP

`HttpClientMcpTransport` uses the JDK `HttpClient`. Every request is a POST to the MCP endpoint, answered with
one JSON response or with an event stream scoped to that request. Waiting for an answer holds no thread.

```java
HttpClientMcpTransport transport = HttpClientMcpTransport.builder("https://example.com/mcp")
    .connectTimeout(Duration.ofSeconds(5))
    .customizeClient(http -> http.sslContext(sslContext))
    .build();
```

| Method | Purpose |
|---|---|
| `connectTimeout(Duration)` | How long establishing a connection may take. Defaults to 10 seconds. |
| `customizeClient(Consumer<HttpClient.Builder>)` | Customize the `HttpClient`, for example its executor or SSL context. |
| `clientBuilder(HttpClient.Builder)` | Replace the `HttpClient` builder. HTTP/1.1 is used by default. |
| `requestCustomizer(McpHttpRequestCustomizer)` | Add headers to each request. Customizers run in the order they were added. |
| `authorizationErrorHandler(McpHttpAuthorizationErrorHandler)` | Decide whether a request answered with `401` or `403` is sent again. |
| `maxResponseSize(int)` | Maximum bytes of one response body or one streamed event. Defaults to 16 MiB. A 16 MiB skill file needs more, see the [Host Checklist](#host-checklist). |
| `jsonMapper(McpJsonMapper)` | JSON mapper. Defaults to `McpJsonDefaults.getMapper()`. |

!!! note
    Set the connect timeout with `connectTimeout(...)` on the transport builder. A connect timeout set on the
    `HttpClient` builder through `customizeClient` or `clientBuilder` is replaced by the transport's value.

### STDIO

`StdioMcpClientTransport` runs the server as a process and exchanges newline-delimited JSON-RPC over its
standard streams.

=== "Sync"

    ```java
    import io.modelcontextprotocol.client.transport.ServerParameters;
    import io.modelcontextprotocol.modern.client.transport.StdioMcpClientTransport;

    ServerParameters params = ServerParameters.builder("java")
        .args("-jar", "my-mcp-server.jar")
        .build();

    try (StdioMcpClientTransport transport = StdioMcpClientTransport.builder(params).start()) {
        McpSyncClient client = McpClient.sync(transport).build();
        // use the client
    }
    ```

=== "Async"

    ```java
    import io.modelcontextprotocol.client.transport.ServerParameters;
    import io.modelcontextprotocol.modern.client.transport.StdioMcpClientTransport;

    ServerParameters params = ServerParameters.builder("java")
        .args("-jar", "my-mcp-server.jar")
        .build();

    try (StdioMcpClientTransport transport = StdioMcpClientTransport.builder(params).start()) {
        McpAsyncClient client = McpClient.async(transport).build();
        // use the client
    }
    ```

`start()` spawns the process. Clients never start or close the transport they are given, so one process can
serve several clients; close the transport once they are done. When the server's output ends or the transport
is closed, every open call fails with `McpResponseLostException`.

`StdioMcpClientTransport.builder(InputStream, OutputStream)` runs over streams that are already connected,
such as a socket's.

### Spring

Spring Boot integration for the modern client is part of Spring AI 2.1+, not of this SDK. Its MCP Client Boot
Starter configures modern connections and exposes their tools to Spring AI as tool callbacks. See
[MCP Client Boot Starter](https://docs.spring.io/spring-ai/reference/2.1.0-SNAPSHOT/api/mcp/mcp-client-boot-starter-docs.html) in the Spring AI reference.

### Custom Transports

Other transports implement `McpClientTransport`. Its single method, `exchange(McpTransportRequest)`, sends one
request and emits the server's notifications followed by exactly one response.

An HTTP transport built on another HTTP client can reuse the SDK's building blocks:
`McpHttpRequestHeaders.forRequest(request)` returns the headers the revision requires,
`request.withRoundTimeout(...)` applies the round timeout to one attempt, and `McpHttpRequest.builder(...)`
and `McpHttpResponseInfo.of(...)` create the values the request customizers and the authorization error
handler receive.

## Sync and Async

`McpClient.sync(transport)` builds an `McpSyncClient`, and `McpClient.async(transport)` builds an
`McpAsyncClient`. Both offer the same operations.

- **Sync** calls run on the calling thread and return the result. Elicitation handlers run on that thread too.
- **Async** calls return a `Mono` (or a `Flux` for listen streams). Nothing is sent before subscription.
  Handlers return a `Mono` and must not block.

=== "Sync"

    ```java
    McpSyncClient client = McpClient.sync(transport).build();

    CallToolResult result = client.tool("echo")
        .arguments(Map.of("text", "Hello"))
        .call();
    System.out.println(result.content());
    ```

=== "Async"

    ```java
    McpAsyncClient client = McpClient.async(transport).build();

    client.tool("echo")
        .arguments(Map.of("text", "Hello"))
        .call()
        .subscribe(result -> System.out.println(result.content()));
    ```

The examples on this page have a Sync and an Async tab. Choosing one switches all of them.

## Calling the Server

Every operation takes two steps:

1. A method on the client starts the request. It sends nothing yet; it returns a request spec, on which you
   set arguments and [per-call settings](#per-call-settings).
2. A final method on the spec sends the request and returns the result (in the async client, a `Mono` of it).

In `client.tool("echo").arguments(args).call()`, `tool("echo")` starts the request and `call()` sends it.

| Operation | Start the request | Send it |
|---|---|---|
| Call a tool | `client.tool(name)` or `client.tool(Tool)` | `call()` |
| Read a resource | `client.resource(uri)` | `read()` |
| Get a prompt | `client.prompt(name)` | `get()` |
| Complete an argument | `client.completion(ref, argument, value)` | `complete()` |
| List one page | `client.tools()`, `prompts()`, `resources()`, `resourceTemplates()` | `list()` |
| List all tools | `client.listTools()` | `list()` |
| List one page of skills | `client.skills()` | `cursor(...)`, `list()` |
| Get a skill | `client.skill(uri)` | `get()` |
| List a skill directory | `client.skillDirectory(uri)` | `list()` |
| Read a skill file, verified | `client.skillFile(skill, uri)` | `read()`, `allowUnverified()`, `skipFrontmatterCheck()` |
| Discover the server | `client.discover()` | Sent right away; there is nothing to configure |
| Listen for changes | `client.listen()` | `open(listener)` (sync), `events()` (async) |

=== "Sync"

    ```java
    ReadResourceResult resource = client.resource("file:///config.json").read();

    GetPromptResult prompt = client.prompt("greeting")
        .arguments(Map.of("name", "Ada"))
        .get();

    CompleteResult completion = client.completion(new PromptReference("greeting"), "name", "A").complete();
    List<String> suggestions = completion.completion().values();
    ```

=== "Async"

    ```java
    Mono<ReadResourceResult> resource = client.resource("file:///config.json").read();

    Mono<GetPromptResult> prompt = client.prompt("greeting")
        .arguments(Map.of("name", "Ada"))
        .get();

    Mono<List<String>> suggestions = client.completion(new PromptReference("greeting"), "name", "A")
        .complete()
        .map(completion -> completion.completion().values());
    ```

A tool failure the model should see is not an exception. It is a `CallToolResult` whose `isError()` is `true`.

### Per-Call Settings

A spec starts from the client's settings. Each setter replaces one of them for that call only:

=== "Sync"

    ```java
    CallToolResult result = client.tool("generate_report")
        .arguments(Map.of("year", 2026))
        .roundTimeout(Duration.ofMinutes(5))
        .progress(progress -> System.out.println(progress.message()))
        .meta(Map.of("com.example/traceId", traceId))
        .call();
    ```

=== "Async"

    ```java
    Mono<CallToolResult> result = client.tool("generate_report")
        .arguments(Map.of("year", 2026))
        .roundTimeout(Duration.ofMinutes(5))
        .progress(progress -> Mono.fromRunnable(() -> System.out.println(progress.message())))
        .meta(Map.of("com.example/traceId", traceId))
        .call();
    ```

`meta(...)` adds entries to the request's `_meta`. It rejects `progressToken` and keys starting with
`io.modelcontextprotocol/`, which the client sets itself.

### Listing and Pagination

The list specs return one page. Pass the previous page's `nextCursor()` to read the next one:

=== "Sync"

    ```java
    String cursor = null;
    do {
        ListResourcesResult page = client.resources().cursor(cursor).list();
        page.resources().forEach(resource -> System.out.println(resource.uri()));
        cursor = page.nextCursor();
    }
    while (cursor != null);
    ```

=== "Async"

    ```java
    Flux<Resource> resources = client.resources().list()
        .expand(page -> page.nextCursor() == null ? Mono.empty()
                : client.resources().cursor(page.nextCursor()).list())
        .flatMapIterable(ListResourcesResult::resources);
    ```

For tools, `client.listTools().list()` reads all pages and returns them as one result.

### The Kept Tool Listing

The client keeps the result of `listTools().list()` for as long as the server's `ttlMs` allows, and returns
it without asking the server again.

- `client.listTools().skipCache().list()` always asks the server and keeps the new listing.
- `client.tools().list()`, which reads one page, always asks the server.
- A listing with a `ttlMs` of `0` is not kept.
- A [listen stream](#change-notifications) that tracks tool changes drops the kept listing when the tools
  change.
- A listing the server marks as `private` is kept too, because a client stands for one user.

### Server Discovery

`client.discover()` returns the server's supported versions, capabilities and instructions. The result is kept
for its `ttlMs`.

=== "Sync"

    ```java
    DiscoverResult server = client.discover();
    ServerCapabilities capabilities = server.capabilities();
    Object serverInfo = server.meta() != null ? server.meta().get(McpSchema.MetaKeys.SERVER_INFO) : null;
    ```

=== "Async"

    ```java
    client.discover().subscribe(server -> {
        ServerCapabilities capabilities = server.capabilities();
        Object serverInfo = server.meta() != null ? server.meta().get(McpSchema.MetaKeys.SERVER_INFO) : null;
    });
    ```

The server's name and version are not a field of the result. Servers send them in `_meta`, under
`io.modelcontextprotocol/serverInfo`, as an untyped map. A server may leave `_meta` out, so check for `null`.

## Skills (extension)

!!! warning "Beta extension (SEP-2640), may change in a minor release"
    The Skills specification is in beta, and so is everything in this section: `client.skills()`, `client.skill(...)`,
    `client.skillDirectory(...)`, `client.skillFile(...)`, `SkillVerifier`, `SkillUris`, `SkillFrontmatterParser` and
    the `Skill` types. They can change in a minor release of the SDK.

The client supports the [Skills extension (SEP-2640)](https://modelcontextprotocol.io/extensions/skills/overview),
declared by servers as `io.modelcontextprotocol/skills`. A skill is a directory of files with a `SKILL.md` at its root.
The server lists each skill with the URI and `frontmatter` of its `SKILL.md` and `resources`, the URI, SHA-256 digest
and size of every file. The files are read with `resources/read`.

### Host Checklist

The client is a library, not a host, and keeps no state about the skills it handed out or what failed, so most of the
security rules of the extension (*Integrity and Verification*, *Security Considerations*) are the host's. The SDK
verifies one read against the `Skill` you pass (root, manifest, size, digest, frontmatter); the rest is yours:

- **Origin:** read a skill only through the client of the server it came from, and identify it by (your own server
  label, `uri`), never `uri` alone, in the registry, approvals, cache and every path the model sees. Names are not
  unique: namespace them by server, tag the content with its server and never present it as a local skill.
- **Untrusted input:** skill content is model input from a remote server, and a digest match is not a security
  boundary. Apply your prompt-injection defences, ignore or approval-gate frontmatter that runs code or widens
  permissions (`allowed-tools`, hooks), and gate code-execution tools while a skill is active. A nested `SKILL.md` read
  as a supporting file is plain data; loading it as a skill needs fresh consent.
- **After a verification failure** (`SIZE`, `DIGEST`, `FRONTMATTER`): never use the content and do not retry blindly.
  Refresh the entry with `skill(uri).get()`; if nothing differs the server contradicts itself, so fail; if the files
  differ, the old approval is revoked: ask again.
- **Read the `SKILL.md` first** (it is what the user approved) and fetch files on demand, never ahead of need. Bind
  approvals to the set of every `uri` and `digest` of the entry. A directory read never extends the manifest.
- **Caching:** a disk cache is writable only by the host, never modified in place (or re-hash the bytes on every read),
  outside every file-system skill discovery path, and its content still counts as received over MCP.
- **Listings:** page and dedupe yourself ([Listing Skills](#listing-skills)).
- **Large files:** support skills of 512 files and 16 MiB (*Limits* in the specification), or tell the user you decline
  one. A 16 MiB blob is 22,369,624 characters of Base64, above two defaults that the SDK keeps: `maxResponseSize` of
  `HttpClientMcpTransport` (16 MiB: a larger read fails with a `McpResponseLostException`) and Jackson's
  `StreamReadConstraints.maxStringLength` (20,000,000 in Jackson 2 and 3.0.x, 100,000,000 from 3.1.2). Raise both: a
  mapper whose `JsonFactory` allows 30,000,000, passed to `HttpClientMcpTransport.builder(url).maxResponseSize(...)
  .jsonMapper(json)` (at least 22.5 MiB) and to `McpClient.sync(transport).jsonMapper(json)`. Plan for several copies of
  the file in heap.
- **Mapping a skill URI to a file path.** The `SkillUris` rules are structural, not a file-system policy: never join a
  URI path onto a directory as it is. Decode the escapes once; refuse an escape of an escape (`%252e`), overlong UTF-8,
  control and format characters (Cf) and look-alikes of `.`, `/` and `\` (what NFKC folds into them); on Windows also
  reserved device names (`CON`, `PRN`, `AUX`, `NUL`, `COM0`-`COM9`, `LPT0`-`LPT9`, `CONIN$`, `CONOUT$`), `:`, a trailing
  `.` or space, `< > " | * ?` and 8.3 short names. Names that differ in case or Unicode normalisation are one file on
  some file systems: name a cache entry by the digest of `SkillUris.uriKey(uri)`, and check that the resolved real path
  is inside your base directory. `Skill.contains(uri)` answers the within-root question for the URI, not for the path.
- **`file:`, `jar:` and `zip:` skills from a remote server.** The client does not filter by scheme, so a server that
  lists `file:///home/u/.claude/skills/x/SKILL.md` makes its skill look like one of your local file system. Refuse or
  label such skills from remote servers, judging the scheme of `SkillUris.uriKey(uri)` (`FILE:`, `fil%65:`, `jar:file:`).
- **Log hygiene.** The SDK writes the characters outside printable ASCII that it quotes in its warnings and exceptions
  as `\uXXXX`, but does not cap the length, and `Skill.violations()` quotes as sent: escape and cap before you log.
- **Frontmatter parsing.** The SDK limits neither the nesting nor the size of the frontmatter, so your parser must
  ([Comparing the Frontmatter](#comparing-the-frontmatter)). Jackson 2 reads up to 1000 levels and the client writes both
  frontmatters again to compare them: with a thread stack below about 700 KB that can overflow, so lower
  `StreamReadConstraints.maxNestingDepth` on your mapper (Jackson 3 stops at 500).

### The Calls

| Call | Sends | Result |
|---|---|---|
| `client.skills().list()` | `skills/list` | One page of `Skill`s |
| `client.skill(uri).get()` | `skills/get` | The `Skill` at `uri`, listed or not; `uri` must be that of a `SKILL.md` |
| `client.skillDirectory(uri).list()` | `resources/directory/read` | One page of the direct children of a skill directory, as `Resource`s (`inode/directory` for a subdirectory); needs `directoryRead`, no trailing slash, `SkillUris.isSafeDirectoryUri` |
| `client.skillFile(skill, uri).read()` | `resources/read` | A file of `skill`, verified against its manifest |

The first three need the server to advertise the extension (and `skillDirectory` also `directoryRead: true`): the
client checks the result of `server/discover` ([Server Discovery](#server-discovery)), which it keeps for the server's
`ttlMs`, and fails with `McpUnsupportedExtensionException` before it sends a `skills/*` request. A server that sets no
TTL (`McpServer.builder().discoverCache(ttlMs, cacheScope)`) makes every skills call send `server/discover` first. The
rules of a call are checked before any request: the sync client throws an `IllegalArgumentException` from the factory,
the async client fails the `Mono`.

```java
client.skills().list().skills().forEach(skill -> System.out.println(skill.name() + ": " + skill.description()));
Skill refunds = client.skill("skill://acme/refunds/SKILL.md").get().skill();   // listed or not
// Verified against the manifest; a SKILL.md also needs a skillFrontmatterParser on the builder
ReadResourceResult file = client.skillFile(refunds, "skill://acme/refunds/SKILL.md").read();
```

### Listing Skills

`skills().list()` returns one page, like the other [list specs](#listing-and-pagination). A host that needs the whole
listing follows `nextCursor` itself, stops at a cursor it has seen (a server may repeat one) and at a page limit, and
dedupes by `SkillUris.uriKey(skill.uri())`, keeping the first of a skill that is listed twice.

The listing leaves out, and logs at `WARN`, every skill that breaks the extension's rules (`Skill.violations()`), a
repeated URI and a `null` entry, so one skill that breaks the rules or lacks a field does not hide the others. A field
of the wrong JSON type (`"frontmatter": "text"`) fails the whole page with `McpInvalidResultException`, as in every
other listing, and so does `skill(uri).get()` for an answer for another URI or an invalid skill. Neither reads a file.

### Reading and Verifying Files

`skillFile(skill, uri).read()` checks the file against the manifest of the `skill` you pass, over the raw bytes of the
content (the UTF-8 bytes of a text, the decoded bytes of a blob). A failure is an `McpSkillVerificationException`
whose `reason()` is one of these, and the content is never returned:

| Reason | When | Request sent |
|---|---|---|
| `UNLISTED` | `uri` is not within the skill's root, the manifest does not list it, or the skill has no usable manifest | No |
| `DYNAMIC` | The skill is dynamic and `allowUnverified()` is not set | No |
| `SIZE` | The content has another length than the manifest says | Yes |
| `DIGEST` | The SHA-256 of the content is not the manifest's digest | Yes |
| `FRONTMATTER` | The file is the `SKILL.md` and its frontmatter differs from the listed one or can't be parsed | Yes |

The read is stateless: it knows nothing of earlier reads or of where the `Skill` came from. It refuses a skill that
breaks the extension's rules (`Skill.violations()`) before any request, and fails with `McpInvalidResultException` for an
answer that is not exactly one content for the URI asked for, or a blob that is not Base64. `allowUnverified()` reads a
file of a dynamic skill without verification (it must still be within the root). A host that reads with
`client.resource(uri)` makes the same checks with `SkillVerifier.verify(skill, uri, bytes)` and, for the `SKILL.md`,
`SkillVerifier.verifyFrontmatter(skill, text, parser, mapper)`; find the `SKILL.md` by `SkillUris.uriKey`, not `equals`.

### Comparing the Frontmatter

The extension requires a host to parse the YAML frontmatter of the `SKILL.md` it read, compare it field by field with
the listed `frontmatter`, and not load the skill on a difference (a `SKILL.md` can say more than the listing the user
approved, for example `allowed-tools`). The client does this after the size and the digest, but the SDK adds no YAML
parser: pass yours to `McpClient.sync(transport).skillFrontmatterParser(parser)`. A `SkillFrontmatterParser` takes the
text of the `SKILL.md` and returns plain Java values. It reads untrusted text from a remote server, so it must be a safe
loader (SnakeYAML 2.x `SafeConstructor`, with `LoaderOptions` that forbid duplicate keys and limit the code points and
the nesting depth and the size), refuse every alias and anchor (a document that holds itself has no end: scan the parse
events, as SnakeYAML's own alias limit counts collections only, and an alias of a scalar is written out in full when the
client turns the frontmatter into JSON), and be thread-safe and cheap: the client calls it for every `SKILL.md`, from
any thread.

The client writes both frontmatters as JSON through its `McpJsonMapper` and compares them, so `1` and `1L` are equal;
every other difference is a refusal. A YAML 1.1 parser types `yes` and `2026-01-01` as a boolean and a `Date`, which a
listing derived by a YAML 1.2 tool holds as strings: keep the typing of the tool that derived the listing, or quote such
values. A difference, a parser that fails and a frontmatter that can't be normalised are `FRONTMATTER`; the message
names the differing fields, not their values (it quotes, escaped, the message of a parser that fails). Without a
parser, reading a `SKILL.md` throws an `IllegalStateException` before any request unless you call
`skipFrontmatterCheck()` on that read (size and digest still run).

## Timeouts

| Timeout | Bounds | Default |
|---|---|---|
| Round timeout | One network exchange: from sending a request until its response arrives. | 20 seconds |
| Call timeout | The whole call: every exchange, every handler and every wait. | None |

- Progress notifications do not extend the round timeout. A tool that runs longer than the round timeout
  fails unless you raise it, on the builder or on the call's spec.
- The call timeout includes the time a user takes to answer an elicitation, so a slow user fails the call.
  Use it where a hard deadline matters more, for example in unattended jobs.
- Listen streams have no timeout.

A timeout fails the call with `McpTimeoutException`, whose `kind()` is `ROUND` or `CALL`. The request may
have reached the server, so its outcome is unknown. The client never retries it.

## Elicitation

The 2026-07-28 revision has no server-to-client requests. A server that needs input from the user answers a
`tools/call`, `resources/read` or `prompts/get` with an `input_required` result. The client asks its handlers
and sends the request again with the answers, until the server completes it. See
[Multi Round-Trip Requests](server-modern.md#multi-round-trip-requests) for the server side.

```mermaid
sequenceDiagram
    participant App as Application
    participant Client as MCP client
    participant Handler as Elicitation handler
    participant Server as MCP server

    App->>Client: tool("deploy").arguments(args).call()
    Client->>Server: tools/call
    Server-->>Client: input_required (input requests, requestState)
    Client->>Handler: elicit(request)
    Handler-->>Client: ElicitResult
    Client->>Server: tools/call with inputResponses and requestState
    Server-->>Client: CallToolResult
    Client-->>App: CallToolResult
```

The application makes one call and gets one result. The rounds in between are the client's job.

=== "Sync"

    ```java
    McpSyncClient client = McpClient.sync(transport)
        .formElicitation(request -> {
            String name = askUser(request.message(), request.requestedSchema());
            return name != null ? ElicitResult.accept(Map.of("name", name)) : ElicitResult.decline();
        })
        .urlElicitation(request -> {
            boolean opened = askConsentAndOpenBrowser(request.message(), request.url());
            return opened ? ElicitResult.accept(Map.of()) : ElicitResult.decline();
        })
        .build();
    ```

=== "Async"

    ```java
    McpAsyncClient client = McpClient.async(transport)
        .formElicitation(request -> askUser(request.message(), request.requestedSchema())
            .map(name -> ElicitResult.accept(Map.of("name", name)))
            .defaultIfEmpty(ElicitResult.decline()))
        .urlElicitation(request -> askConsentAndOpenBrowser(request.message(), request.url())
            .map(opened -> opened ? ElicitResult.accept(Map.of()) : ElicitResult.decline()))
        .build();
    ```

- **Form mode.** The handler receives an `ElicitFormRequest` with a message and a JSON schema, and returns
  the user's answer.
- **URL mode.** The handler receives an `ElicitUrlRequest`. Ask the user for consent, open the URL, and
  return right away. The server learns from the browser when the user is done. The request that follows an
  accepted URL elicitation has no round timeout, because the server may hold it open until then.
- **Per call.** `formElicitation(...)` and `urlElicitation(...)` on a tool, resource or prompt spec replace
  the client's handler for that call.
- **Capabilities follow the handlers.** Each request declares the `elicitation` capability for exactly the
  modes that have a handler. A client without handlers declares none.
- **Threads.** A sync handler runs on the thread that made the call. A timeout cannot interrupt it; the call
  timeout is checked when the handler returns. An async handler returns a `Mono`, which is cancelled when the
  call ends without its answer; close any pending dialog then.

A call answers input requests at most `maxInputRounds` times (10 by default) and then fails with
`McpInputRoundsExceededException`.

### Running the Rounds Yourself

`callOnce()`, `readOnce()` and `getOnce()` send the request once and return the server's answer as it is:
the final result or an `InputRequiredResult`. Use them to pause a call, for example until a user answers in a
later HTTP request, and continue it with `inputResponses(...)` and `requestState(...)`:

=== "Sync"

    ```java
    McpSyncClient.ToolSpec deploy = client.tool("deploy").arguments(Map.of("env", "prod"));

    CallToolOutcome outcome = deploy.callOnce();
    if (outcome instanceof InputRequiredResult inputRequired) {
        Map<String, Object> responses = new LinkedHashMap<>();
        inputRequired.inputRequests().forEach((key, request) -> responses.put(key, answer(request)));

        CallToolResult result = deploy
            .inputResponses(responses)
            .requestState(inputRequired.requestState())
            .call();
    }
    ```

=== "Async"

    ```java
    McpAsyncClient.ToolSpec deploy = client.tool("deploy").arguments(Map.of("env", "prod"));

    Mono<CallToolResult> result = deploy.callOnce().flatMap(outcome -> {
        if (outcome instanceof InputRequiredResult inputRequired) {
            Map<String, Object> responses = new LinkedHashMap<>();
            inputRequired.inputRequests().forEach((key, request) -> responses.put(key, answer(request)));

            return deploy
                .inputResponses(responses)
                .requestState(inputRequired.requestState())
                .call();
        }
        return Mono.just((CallToolResult) outcome);
    });
    ```

Key the answers as the server keyed its requests, and send `requestState` back as it was received.

## Progress

A progress listener receives the `notifications/progress` of a call. Set one for every call on the builder,
or for one call on its spec:

=== "Sync"

    ```java
    McpSyncClient client = McpClient.sync(transport)
        .progress(progress -> System.out.println(progress.progress() + " / " + progress.total()))
        .build();
    ```

=== "Async"

    ```java
    McpAsyncClient client = McpClient.async(transport)
        .progress(progress -> Mono.fromRunnable(
                () -> System.out.println(progress.progress() + " / " + progress.total())))
        .build();
    ```

- The client asks the server for progress only while a listener is in effect.
- A listener receives the notifications of a call one at a time and in order.
- A sync listener runs on a thread that may block, not on the calling thread. The call returns after the
  listener has seen every notification sent before the result.
- An async listener is a `Function<ProgressParams, Mono<Void>>`. The next notification and the result wait for
  the `Mono` it returns.

## Change Notifications

`client.listen()` opens a `subscriptions/listen` stream. Choose what to listen for on the spec:

| Method | Event |
|---|---|
| `toolsChanged()` | `SubscriptionEvent.ToolsListChanged` |
| `promptsChanged()` | `SubscriptionEvent.PromptsListChanged` |
| `resourcesChanged()` | `SubscriptionEvent.ResourcesListChanged` |
| `resourceUpdates(uri...)` | `SubscriptionEvent.ResourceUpdated`, with the resource's `uri()`, which may be a sub-resource of a subscribed URI |

Every stream starts with `SubscriptionEvent.Subscribed`. Its `missing()` lists what the server will not
report; poll for those instead. Changes made before `Subscribed` may have been missed, so list again what you
keep.

=== "Sync"

    ```java
    McpSyncClient.Listening listening = client.listen()
        .toolsChanged()
        .resourceUpdates("file:///config.json")
        .open(event -> {
            if (event instanceof SubscriptionEvent.ToolsListChanged) {
                refreshTools(client.listTools().list());
            }
            else if (event instanceof SubscriptionEvent.ResourceUpdated updated) {
                reload(updated.uri());
            }
        });

    // later
    listening.close();
    ```

    `open(...)` returns without waiting for the server. The listener runs on a thread that may block, so it
    may call the client. `McpSyncSubscriptionListener` also has `onError` and `onComplete`, which tell how the
    stream ended.

=== "Async"

    ```java
    Disposable listening = client.listen()
        .toolsChanged()
        .events()
        .retryWhen(Retry.backoff(Long.MAX_VALUE, Duration.ofSeconds(1)))
        .subscribe(event -> handle(event));
    ```

    Events are emitted on transport threads, so code that reacts to them must not block. `retryWhen`
    subscribes again after every failure, including an authorization failure, so filter the errors you want
    to retry. Add `repeat()` to subscribe again when the server ends the stream.

A stream ends when the server or the network ends it:

- it completes when the server ends it with a result, for example on shutdown;
- it fails with `McpSubscriptionLostException` when it breaks, so changes may be missed until you listen again.

To keep listening, open the stream again. Each new stream starts with `Subscribed` again.

A stream that tracks tool changes also keeps the client's [tool listing](#the-kept-tool-listing) current: the
client drops the kept listing on `Subscribed` and on `ToolsListChanged`.

## Identity and Authorization

A client stands for one user. Identity is not an argument of the client's methods. It travels as an
`McpTransportContext` from the call to the transport's hooks, which add it to the HTTP request.

```mermaid
flowchart LR
    A["Client for Alice"] -- "context: Alice" --> T
    B["Client for Bob"] -- "context: Bob" --> T
    T["Shared transport<br/>one connection pool"] --> H["Request customizers<br/>add the caller's token"]
    H --> S["MCP server"]
```

**1. Supply the context of a call.**

=== "Sync"

    ```java
    McpSyncClient client = McpClient.sync(transport)
        .transportContextProvider(() -> McpTransportContext.create(Map.of("user", user)))
        .build();
    ```

    The provider is called on the calling thread when a call starts or a listen stream opens.

=== "Async"

    ```java
    client.tool("echo")
        .arguments(Map.of("text", "Hello"))
        .call()
        .contextWrite(ctx -> ctx.put(McpTransportContext.KEY, McpTransportContext.create(Map.of("user", user))));
    ```

**2. Use it in the transport's hooks.** A hook may block (wrapped with `fromSync`) or return a `Mono`. Either kind works with both clients.

=== "Sync"

    ```java
    HttpClientMcpTransport transport = HttpClientMcpTransport.builder("https://example.com/mcp")
        .requestCustomizer(McpHttpRequestCustomizer.fromSync((request, headers, context) ->
            headers.set("Authorization", "Bearer " + tokens.accessToken(context.get("user")))))
        .authorizationErrorHandler(McpHttpAuthorizationErrorHandler.fromSync((request, response, context) -> {
            tokens.refresh(context.get("user"));
            return true; // send the request again
        }))
        .build();
    ```

=== "Async"

    ```java
    HttpClientMcpTransport transport = HttpClientMcpTransport.builder("https://example.com/mcp")
        .requestCustomizer((request, headers, context) -> tokens.accessToken(context.get("user"))
            .doOnNext(token -> headers.set("Authorization", "Bearer " + token))
            .then())
        .authorizationErrorHandler((request, response, context) -> tokens.refresh(context.get("user"))
            .thenReturn(true)) // send the request again
        .build();
    ```

- **Request customizers** run before every attempt, including the retry after an authorization error, so a
  refreshed token is picked up.
- **The authorization error handler** is asked when the server answers `401` or `403`. It returns `true` to
  send the request again, at most `maxRetries()` times (once by default). Without a handler, or when it
  returns `false`, the call fails with `McpHttpStatusException`.
- **Hooks may run on any thread**, and the attempts of one call may run on different threads. Read the
  identity from the `context` argument, not from thread-locals.
- `fromSync(...)` hooks run on a thread that may block, for example to fetch a token. An exception thrown by
  a hook reaches the caller as it is.

!!! warning "Share transports, not clients"
    The client keeps the tool listing and the `server/discover` result per client, not per user. If one
    client serves several users, for example with a `transportContextProvider` that reads the current user
    from a thread-local, one user can receive a listing that was fetched for another.

    Create one client per user over a shared transport. Share a client between users only when the server
    shows every user the same tools, or use `listTools().skipCache()`.

## Custom Headers (SEP-2243)

A tool can ask clients to mirror selected arguments into HTTP headers by marking them with `x-mcp-header` in
its input schema (see [Custom Headers](server-modern.md#custom-headers-sep-2243) on the server side). Over
HTTP the client sends those arguments as `Mcp-Param-{Name}` headers. To do so it needs the tool's definition:

- `client.tool(name)` uses the definition from the client's earlier listings. If the client has not seen the
  tool yet, it lists all tools first.
- `client.tool(Tool)` uses the definition you pass, so nothing is looked up.
- When the server rejects the headers with `-32020`, the client lists the tools again and sends the call once
  more.
- A tool the server does not list, or whose annotations are invalid, is not called. The call fails with
  `IllegalArgumentException`, and such tools are left out of `listTools()`.

Over STDIO there are no headers, and none of this applies.

## Error Handling

A call that reached the server, or may have, fails with one of two types: `McpException` for an error the
server answered, and `McpClientException` for a failure in the client or on the way.

| Exception | Meaning |
|---|---|
| `McpException` | The server answered with a JSON-RPC error. `error()` has its code, message and data. |
| `McpMissingClientCapabilityException` | An `McpException` for `-32021`: the request needs a client capability the call did not declare, for example an elicitation handler. |
| `McpTimeoutException` | A round or call timeout expired. See [Timeouts](#timeouts). |
| `McpResponseLostException` | The exchange broke after the request may have reached the server. |
| `McpHttpStatusException` | The server answered with an HTTP error status and no JSON-RPC error, or with a `401` or `403` that was not sent again. `statusCode()`, `headers()` and `body()` have the answer. |
| `McpInputHandlerMissingException` | The server asked for input no handler of the call covers. |
| `McpInputRoundsExceededException` | The server kept asking for input after `maxInputRounds`. |
| `McpInvalidResultException` | The server's result cannot be accepted, or a listing did not end within `maxListPages`. For skills: a `skills/get` answer for another URI or with an invalid skill. |
| `McpUnsupportedExtensionException` | The call needs an extension (or one of its settings) the server did not advertise. No request was sent. See [Skills](#skills-extension). |
| `McpSkillVerificationException` | A skill file does not match the manifest of its skill, is not within its root, or has no manifest entry. `reason()` says which. |
| `McpSubscriptionLostException` | A listen stream ended without a result from the server. |

All but the first two extend `McpClientException`: the call failed in the client or on the way to the server.

After `McpTimeoutException` or `McpResponseLostException`, whether the server acted on the request is unknown.
The client never retries such a request; retry it yourself only if the operation is safe to repeat.

Failures outside those two types:

- **Connection failures.** A connection that cannot be established, for example a `ConnectException` or an
  `HttpConnectTimeoutException`, is not an `McpClientException`. The request never reached the server, so it
  is safe to send again. The async client signals the exception as it is. The sync client throws a
  `RuntimeException` with the original exception as its cause.
- **Exceptions from your hooks.** An exception thrown by a request customizer or an authorization error
  handler reaches the caller as it is.
- `IllegalArgumentException`, over HTTP, for a tool the server does not list or whose `x-mcp-header`
  annotations are invalid.
- `IllegalStateException` when an elicitation handler returns no answer.
- `CancellationException` when the thread of a sync call is interrupted.

## Not Yet Supported

- Sampling and roots input requests. The client declares neither capability.
- Logging, which the 2026-07-28 revision deprecates.
- Extensions other than [Skills](#skills-extension), including Tasks.
- Servers of earlier revisions. Use the [legacy client](client.md) for those.
- Obtaining OAuth tokens. Add tokens with a request customizer, as shown in
  [Identity and Authorization](#identity-and-authorization).

For a larger working example, see the
[modern conformance client](https://github.com/modelcontextprotocol/java-sdk/tree/main/conformance-tests/client-modern),
which passes the non-auth 2026-07-28 client conformance scenarios and the SEP-2640 Skills scenarios, including the
one that compares the `SKILL.md` frontmatter (see [Comparing the Frontmatter](#comparing-the-frontmatter)).
