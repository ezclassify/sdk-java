package com.ezclassify.rest.client;

import com.ezclassify.rest.contract.AccessRuleDescription;
import com.ezclassify.rest.contract.ContextCrosswalkDescriptor;
import com.ezclassify.rest.contract.ContextOperationResult;
import com.ezclassify.rest.contract.ContextResolution;
import com.ezclassify.rest.contract.CtxComponentDescriptor;
import com.ezclassify.rest.contract.CtxDescribeResponseBody;
import com.ezclassify.rest.contract.DocumentResponseProjection;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonPrimitive;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * A handle bound to one named, versioned EzClassify {@code Context}. Every operation routes through
 * {@code /v1/ctx/{contextId}/{version}/*}: the path selects the composed bundle (scheme + layers +
 * guides + access policy), so request bodies carry payload only (no {@code schemeId}/{@code
 * guideId} selectors). A binding that names no version routes through {@code /v1/ctx/{contextId}/*}
 * instead and the server chooses: the Context token's default version when one is configured,
 * otherwise the newest published version. Like {@code latest}, that binding is unpinned.
 *
 * <p>Obtain one with {@link EzClassifyClient#connect(String, String, String)}, then reach the
 * operations through {@link #scheme()}, {@link #guide()}, {@link #access()}, {@link #crosswalk()},
 * and {@link #document()}. Another scheme the Context holds is reached by its key through {@link
 * #schemes()}:
 *
 * <pre>{@code
 * EzClassifyContext ctx = EzClassifyClient.connect("http://localhost:8080", "my-ctx", "1.0");
 * var response = ctx.scheme().process("MARKING");
 * ProcessResult r = response.result();
 * String resolved = ctx.resolvedVersion(); // concrete version the server resolved
 * var source = ctx.schemes().get("source").validate("MARKING"); // another scheme it holds
 * }</pre>
 */
public final class EzClassifyContext {

  /** Response header carrying the concrete version the server resolved a ctx request to. */
  static final String RESOLVED_VERSION_HEADER = "X-EzClassify-Resolved-Version";

  /**
   * Response header naming the composition that answered: every component the Context resolves to,
   * at its resolved version and content. Opaque; the client compares it for equality only.
   */
  static final String RESOLVED_COMPOSITION_HEADER = "X-EzClassify-Resolved-Composition";

  /** Ceiling on establishing the TCP and TLS connection, separate from the per-request ceiling. */
  static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(30);

  /**
   * Ceiling on a single Context call, from sending the request to reading the last byte of the
   * response. The JDK bounds none of that by default, so without it an unresponsive endpoint, or
   * one that stalls partway through a body, would hang a Context call forever.
   */
  static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);

  private static final Set<String> CACHED_POST_OPERATIONS =
      Set.of(
          "scheme/process",
          "scheme/validate",
          "scheme/explain",
          "scheme/render",
          "scheme/diff",
          "scheme/aggregate",
          "scheme/apply-preset",
          "scheme/suggest",
          "scheme/suggest-for-categories",
          "scheme/scan");

  /** The cached GET operations, by route; their queries take part in the key. */
  private static final Set<String> CACHED_GET_OPERATIONS =
      Set.of(
          "scheme/describe-concept",
          "scheme/view",
          "guide/view",
          "access/rules",
          "crosswalk/describe");

  /**
   * Whether an operation's result may be an empty JSON object. Almost every operation answers with
   * a populated object, so an empty one means a truncated or non-conforming response and is
   * refused. An operation whose answer is a map keyed by what the request named legitimately
   * answers {@code {}} when the request named nothing.
   */
  enum EmptyResult {
    REFUSED,
    ALLOWED
  }

  private final String baseUrl;
  private final String contextId;
  private final String version;
  private final HttpClient httpClient;
  private final RestClientCredentials credentials;
  private final ContextCacheOptions cacheOptions;
  private final EzClassifyClientOptions options;
  private final ResponseCache responseCache;
  private final Duration requestTimeout;
  private final ContextScheme primaryScheme = new ContextScheme(this, null);
  private final ContextSchemes schemes = new ContextSchemes(this);
  private volatile String resolvedVersion;

  /**
   * Guards the connection state below. The state belongs to one composition, and a response naming
   * another drops all of it at once, so it is read and written as a unit.
   */
  private final Object stateLock = new Object();

  /** The composition the answers this binding holds came from, or null before any response. */
  private String composition;

  /**
   * The generation of the binding's state. Every composition move starts a new one. Apart from the
   * answer that reports a move, an answer is installed only into the generation its request was
   * sent in, so a read still in flight across a move never leaves the earlier state held.
   */
  private long generation;

  /**
   * The first reads of connection state still in flight, by key: {@link #DESCRIPTION_KEY} for the
   * description, otherwise the resource's request path. A concurrent first read joins the one in
   * flight instead of sending its own.
   */
  private final Map<String, CompletableFuture<Reply>> pendingReads = new HashMap<>();

  /** Calls that reached held connection state, served, joined or sent. Tests read it. */
  private long heldArrivals;

  /** The held Context description, or null until it is read or after the composition moves. */
  private CtxDescribeResponseBody description;

  /**
   * The held scheme resource answers, by request path (route plus scheme selector), as the raw body
   * the server sent. Each read decodes its own copy, so no caller can change what another holds.
   */
  private final Map<String, String> resources = new HashMap<>();

  /** The pending-read key of the description; a resource path is never empty. */
  private static final String DESCRIPTION_KEY = "";

  EzClassifyContext(
      String baseUrl, String contextId, String version, RestClientCredentials credentials) {
    this(baseUrl, contextId, version, credentials, newHttpClient(), ContextCacheOptions.defaults());
  }

  /**
   * Bind a handle that reuses an existing HTTP client. A JDK {@code HttpClient} owns a connection
   * pool and its own executor threads, so a host that holds one server client and many Context
   * handles must not end up with one pool per handle.
   */
  EzClassifyContext(
      String baseUrl,
      String contextId,
      String version,
      RestClientCredentials credentials,
      HttpClient httpClient) {
    this(baseUrl, contextId, version, credentials, httpClient, ContextCacheOptions.defaults());
  }

  EzClassifyContext(
      String baseUrl,
      String contextId,
      String version,
      RestClientCredentials credentials,
      HttpClient httpClient,
      ContextCacheOptions cacheOptions) {
    this(
        baseUrl,
        contextId,
        version,
        credentials,
        httpClient,
        cacheOptions,
        EzClassifyClientOptions.defaults());
  }

  /** As above, with the server client's HTTP options, which it has already checked. */
  EzClassifyContext(
      String baseUrl,
      String contextId,
      String version,
      RestClientCredentials credentials,
      HttpClient httpClient,
      ContextCacheOptions cacheOptions,
      EzClassifyClientOptions options) {
    this(
        baseUrl,
        contextId,
        version,
        credentials,
        httpClient,
        cacheOptions,
        new ResponseCache(),
        REQUEST_TIMEOUT,
        options);
  }

  /**
   * As above, over a response cache and request deadline the caller supplies. Tests use it to move
   * the clock and to reach a deadline without waiting the full {@link #REQUEST_TIMEOUT}.
   */
  EzClassifyContext(
      String baseUrl,
      String contextId,
      String version,
      RestClientCredentials credentials,
      HttpClient httpClient,
      ContextCacheOptions cacheOptions,
      ResponseCache responseCache,
      Duration requestTimeout) {
    this(
        baseUrl,
        contextId,
        version,
        credentials,
        httpClient,
        cacheOptions,
        responseCache,
        requestTimeout,
        EzClassifyClientOptions.defaults());
  }

  private EzClassifyContext(
      String baseUrl,
      String contextId,
      String version,
      RestClientCredentials credentials,
      HttpClient httpClient,
      ContextCacheOptions cacheOptions,
      ResponseCache responseCache,
      Duration requestTimeout,
      EzClassifyClientOptions options) {
    this.requestTimeout = ClientHttp.requireTimeout(requestTimeout);
    this.responseCache = responseCache;
    this.credentials = credentials == null ? RestClientCredentials.none() : credentials;
    this.options = options;
    this.baseUrl =
        Endpoints.requireTransport(
            baseUrl, this.credentials.present() || options.carriesCredential());
    this.contextId = contextId;
    // An empty version is how a configuration says it names none, the same as null.
    this.version = version == null || version.isBlank() ? null : version;
    this.cacheOptions = cacheOptions == null ? ContextCacheOptions.defaults() : cacheOptions;
    this.httpClient = httpClient;
  }

  /**
   * The client shape every EzClassify transport uses: a bounded connect phase, JDK defaults else.
   */
  static HttpClient newHttpClient() {
    return HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();
  }

  /** The HTTP client this handle sends through. Package-private: pool sharing is an internal. */
  HttpClient transport() {
    return httpClient;
  }

  /**
   * The context identifier this handle is bound to.
   *
   * @return the context id
   */
  public String contextId() {
    return contextId;
  }

  /**
   * The version segment used in request paths: a concrete version, {@code "latest"}, or {@code
   * null} when the binding names none, request paths carry no version segment, and the server
   * chooses.
   *
   * @return the version segment used in request paths, or {@code null} when the server chooses
   */
  public String version() {
    return version;
  }

  /**
   * Whether the binding names a published, immutable Context version. {@code latest} and a version
   * the server chooses can move under the client.
   */
  private boolean pinned() {
    return version != null && !"latest".equals(version);
  }

  /**
   * The concrete version the rest-api last resolved this context to, read from the {@value
   * #RESOLVED_VERSION_HEADER} response header. Populated by {@link #resolve()} (which {@link
   * EzClassifyClient#connect} runs) and refreshed when a subsequent server response supplies the
   * header. Answers served from the cache or from held state do not contact the server. It is
   * information only: what the client holds follows the composition, not this version. {@code null}
   * until a response supplies it.
   *
   * @return the concrete version the server last resolved this context to, or {@code null} while no
   *     response has supplied the header
   */
  public String resolvedVersion() {
    return resolvedVersion;
  }

  /**
   * Discard every cached operation answer. Connection state stays: the held Context description and
   * the held scheme resources are not operation answers, and the next read of them still costs no
   * request.
   */
  public void clearCache() {
    responseCache.clear();
  }

  /**
   * Scheme-domain operations bound to this Context's primary scheme.
   *
   * @return the view of the primary scheme, which sends no scheme selector
   */
  public ContextScheme scheme() {
    return primaryScheme;
  }

  /**
   * The schemes this Context holds, each reached by its key with {@link
   * ContextSchemes#get(String)}. {@link #describeContext()} lists the key of every one.
   *
   * @return this Context's schemes, the same instance on every call
   */
  public ContextSchemes schemes() {
    return schemes;
  }

  /**
   * Guide operations bound to this context.
   *
   * @return a handle for the guide-domain operations on this context
   */
  public ContextGuide guide() {
    return new ContextGuide(this);
  }

  /**
   * Access-control operations bound to this context.
   *
   * @return a handle for the access-control operations on this context
   */
  public ContextAccess access() {
    return new ContextAccess(this);
  }

  /**
   * Document-level operations bound to this context.
   *
   * @return a handle for the document-level operations on this context
   */
  public ContextDocument document() {
    return new ContextDocument(this);
  }

  /**
   * Directional crosswalk operations bound to this context.
   *
   * @return a handle for crosswalk operations declared by this context
   */
  public ContextCrosswalk crosswalk() {
    return new ContextCrosswalk(this);
  }

  /**
   * Validate the context binding against the server and populate {@link #resolvedVersion()}. Reads
   * the Context description and holds it for {@link #describeContext()}. Once the description is
   * held, calling it again sends nothing.
   *
   * @throws IllegalArgumentException when a Context id or version is a literal dot segment
   * @throws EzClassifyClientException if the server refuses the binding or cannot be reached
   * @throws MalformedResponseException if the description lacks a member the contract requires
   */
  public void resolve() {
    describeContext();
  }

  /**
   * Describe what this Context is made of: its scheme and layers, guides, access policy, and
   * crosswalks, each with the version the Context declares and the concrete version that answered,
   * plus every scheme it holds and the selector that addresses it. Record these versions with a
   * decision to show later which artifacts produced it.
   *
   * <p>The description is connection state, read once when the handle connects and held. It is not
   * a response-cache entry: {@link #clearCache()} leaves it in place and it has no lifetime. Every
   * answer names the composition that produced it, and when one names a different composition than
   * the answers already held, the description is dropped along with the cached answers and the held
   * scheme resources, pinned binding or not. It is read again the next time it is asked for, and
   * callers that ask for it at once share that one request.
   *
   * <p>Optional components the Context does not declare ({@code guides}, {@code crosswalks}, and
   * nested {@code layers}) read as empty lists, and an undeclared {@code access} policy as {@code
   * null}.
   *
   * @return the Context description at the version this handle last resolved
   * @throws EzClassifyClientException if the server refuses the request, cannot be reached, or
   *     answers a description missing a required member
   */
  public CtxDescribeResponseBody describeContext() {
    return options.notifying(this::describeContextNow);
  }

  private CtxDescribeResponseBody describeContextNow() {
    SharedRead shared;
    synchronized (stateLock) {
      heldArrivals++;
      if (description != null) return description;
      shared = shareRead(DESCRIPTION_KEY);
    }
    return parseDescription(
        settleRead(
                DESCRIPTION_KEY,
                shared,
                () -> {
                  Reply reply = exchange("GET", "", null, null, null);
                  CtxDescribeResponseBody fetched = parseDescription(reply.body());
                  synchronized (stateLock) {
                    if (installable(reply)) description = fetched;
                  }
                  return reply;
                })
            .body());
  }

  /**
   * Every crosswalk this Context holds, in declaration order, empty when it declares none. Each one
   * names its source and target by the scheme selectors {@link #describeContext()} lists under
   * {@code schemes}, and carries the mappings and selections a translation applies.
   *
   * <p>The inventory goes through the response cache like the access rule list: an hour on an
   * unpinned binding, and for the handle's life under a concrete version.
   *
   * @return every crosswalk in the Context
   * @throws EzClassifyClientException if the server refuses the request, cannot be reached, or
   *     answers an inventory missing a required member
   */
  public List<ContextCrosswalkDescriptor> describeCrosswalks() {
    return parseCrosswalks(cachedGet("crosswalk/describe", EzClassifyContext::parseCrosswalks));
  }

  private static List<ContextCrosswalkDescriptor> parseCrosswalks(String raw) {
    JsonObject response = Json.parseObject(raw);
    if (!response.has("crosswalks") || !response.get("crosswalks").isJsonArray()) {
      throw new MalformedResponseException(
          "Context crosswalk/describe response is missing required crosswalks array");
    }
    try {
      return List.copyOf(
          WireJson.listFromTree(response.get("crosswalks"), ContextCrosswalkDescriptor.class));
    } catch (JsonParseException e) {
      throw malformed(e);
    }
  }

  private static CtxDescribeResponseBody parseDescription(String raw) {
    CtxDescribeResponseBody wire;
    try {
      wire = WireJson.fromTree(Json.parseObject(raw), CtxDescribeResponseBody.class);
    } catch (JsonParseException e) {
      throw malformed(e);
    }
    return new CtxDescribeResponseBody(
        wire.id(),
        wire.version(),
        wire.description(),
        withLayers(wire.scheme()),
        List.copyOf(wire.schemes()),
        componentList(wire.guides()),
        wire.access() == null ? null : withLayers(wire.access()),
        componentList(wire.crosswalks()));
  }

  private static List<CtxComponentDescriptor> componentList(List<CtxComponentDescriptor> wire) {
    return wire == null ? List.of() : wire.stream().map(EzClassifyContext::withLayers).toList();
  }

  private static CtxComponentDescriptor withLayers(CtxComponentDescriptor component) {
    return new CtxComponentDescriptor(
        component.id(),
        component.version(),
        component.resolvedVersion(),
        componentList(component.layers()));
  }

  // --- transport ---------------------------------------------------------

  JsonObject postJson(String op, JsonObject body) {
    return Json.parseObject(sendCtx("POST", op, body.toString()));
  }

  <T> ContextOperationResult<T> postResult(
      String op, JsonObject body, Function<JsonElement, T> resultParser) {
    return postResult(op, body, resultParser, EmptyResult.REFUSED);
  }

  <T> ContextOperationResult<T> postResult(
      String op, JsonObject body, Function<JsonElement, T> resultParser, EmptyResult empty) {
    if (cacheOptions.disableCache() || !cacheablePost(op)) {
      return parseResult(postJson(op, body), resultParser, empty);
    }
    String key = cacheKey("POST", op, body);
    // The listener scope encloses the cache so a caller joined to this request never waits on it.
    String response =
        options.notifying(
            () ->
                responseCache.get(
                    key,
                    ttlNanos(op),
                    () -> {
                      String raw = sendCtx("POST", op, body.toString(), key);
                      parseResult(Json.parseObject(raw), resultParser, empty);
                      return raw;
                    }));
    return parseResult(Json.parseObject(response), resultParser, empty);
  }

  <T> ContextOperationResult<T> getResult(
      String opWithQuery, Function<JsonElement, T> resultParser) {
    Function<String, ContextOperationResult<T>> parse =
        raw -> parseResult(Json.parseObject(raw), resultParser, EmptyResult.REFUSED);
    return parse.apply(cachedGet(opWithQuery, parse));
  }

  /**
   * Send a cached GET operation through the response cache and return its raw body. The body is
   * decoded inside the cached call, so a malformed answer fails it and is never filed.
   */
  private String cachedGet(String opWithQuery, Function<String, ?> check) {
    if (!CACHED_GET_OPERATIONS.contains(route(opWithQuery))) {
      throw new IllegalStateException("not a cached GET operation: " + route(opWithQuery));
    }
    if (cacheOptions.disableCache()) return sendCtx("GET", opWithQuery, null);
    String key = cacheKey("GET", opWithQuery, null);
    return options.notifying(
        () ->
            responseCache.get(
                key,
                ttlNanos(opWithQuery),
                () -> {
                  String raw = sendCtx("GET", opWithQuery, null, key);
                  check.apply(raw);
                  return raw;
                }));
  }

  private static <T> ContextOperationResult<T> parseResult(
      JsonObject envelope, Function<JsonElement, T> resultParser, EmptyResult empty) {
    try {
      ContextResolution resolution =
          WireJson.fromTree(requiredObject(envelope, "resolution"), ContextResolution.class);
      DocumentResponseProjection projection =
          envelope.has("responseProjection") && !envelope.get("responseProjection").isJsonNull()
              ? WireJson.fromTree(
                  envelope.get("responseProjection"), DocumentResponseProjection.class)
              : null;
      return new ContextOperationResult<>(
          resolution, resultParser.apply(requiredResult(envelope, empty)), projection);
    } catch (JsonParseException e) {
      throw malformed(e);
    }
  }

  /**
   * Gson reports a response that does not match the contract as a {@link JsonParseException}. A
   * caller sees one exception type for every malformed response, and the cache keeps none of them.
   */
  private static MalformedResponseException malformed(JsonParseException cause) {
    return new MalformedResponseException(
        "Context response is malformed: " + cause.getMessage(), cause);
  }

  /** The access policy as {@code access/rules} answers it: its rules and its own marking. */
  record AccessPolicy(List<AccessRuleDescription> rules, String marking) {}

  /** Read {@code access/rules}, the one cache entry every read of the policy shares. */
  AccessPolicy accessPolicy() {
    return parseAccessPolicy(cachedGet("access/rules", EzClassifyContext::parseAccessPolicy));
  }

  private static AccessPolicy parseAccessPolicy(String raw) {
    JsonObject response = Json.parseObject(raw);
    if (!response.has("rules") || !response.get("rules").isJsonArray()) {
      throw new MalformedResponseException(
          "Context access/rules response is missing required rules array");
    }
    JsonElement marking = response.get("marking");
    if (marking != null
        && !marking.isJsonNull()
        && !(marking.isJsonPrimitive() && marking.getAsJsonPrimitive().isString())) {
      throw new MalformedResponseException("Context access/rules response marking is not a string");
    }
    try {
      return new AccessPolicy(
          List.copyOf(WireJson.listFromTree(response.get("rules"), AccessRuleDescription.class)),
          marking == null || marking.isJsonNull() ? null : marking.getAsString());
    } catch (JsonParseException e) {
      throw malformed(e);
    }
  }

  JsonObject getJson(String opWithQuery) {
    return Json.parseObject(sendCtx("GET", opWithQuery, null));
  }

  JsonArray getArray(String opWithQuery) {
    return Json.parseArray(sendCtx("GET", opWithQuery, null));
  }

  /**
   * Read a bare scheme resource that answers a JSON object, with no result envelope. The answer is
   * held as connection state: see {@link #heldResource(String, Function)}.
   */
  <T> T getResource(String opWithQuery, Class<T> type) {
    return heldResource(
        opWithQuery,
        raw -> {
          try {
            return WireJson.fromTree(Json.parseObject(raw), type);
          } catch (JsonParseException e) {
            throw malformed(e);
          }
        });
  }

  /**
   * Read a scheme resource once and hold it. The first read reaches the server; later reads, a read
   * after {@link #clearCache()} and a read any time later are answered from the held body, which
   * has no lifetime. A move to another composition drops it, and the next read goes to the server
   * again.
   *
   * <p>A resource is always read at a concrete version, never at {@code latest}: the binding's own
   * version when it names one, with no description request, otherwise the version of the held
   * Context description, which is read first when the binding holds none. Concurrent first reads of
   * one resource share one request. An answer is held only in the generation its request was sent
   * in, or when it is the one that reports a move, so held resources never mix two compositions.
   */
  private <T> T heldResource(String opWithQuery, Function<String, T> decode) {
    return options.notifying(() -> heldResourceNow(opWithQuery, decode));
  }

  private <T> T heldResourceNow(String opWithQuery, Function<String, T> decode) {
    String held;
    SharedRead shared;
    synchronized (stateLock) {
      heldArrivals++;
      held = resources.get(opWithQuery);
      shared = held == null ? shareRead(opWithQuery) : null;
    }
    if (held != null) return decode.apply(held);
    return decode.apply(
        settleRead(
                opWithQuery,
                shared,
                () -> {
                  String concrete = pinned() ? version : describeContext().version();
                  Reply reply = exchange("GET", opWithQuery, null, null, concrete);
                  decode.apply(reply.body());
                  synchronized (stateLock) {
                    if (installable(reply)) resources.putIfAbsent(opWithQuery, reply.body());
                  }
                  return reply;
                })
            .body());
  }

  /**
   * The first read in flight for a piece of connection state, or a new one this caller registers
   * and must send. Call under the state lock, in the same hold as the check that nothing is held,
   * so a read cannot settle between the two and be sent twice.
   */
  private SharedRead shareRead(String key) {
    CompletableFuture<Reply> pending = pendingReads.get(key);
    if (pending != null) return new SharedRead(pending, false);
    CompletableFuture<Reply> mine = new CompletableFuture<>();
    pendingReads.put(key, mine);
    return new SharedRead(mine, true);
  }

  /** A first read of connection state, and whether this caller is the one that sends it. */
  private record SharedRead(CompletableFuture<Reply> read, boolean sender) {}

  /**
   * Send the shared read this caller registered, or wait for the one it joined. The sender decodes
   * and installs the answer before it settles the read, so a malformed answer fails every caller
   * and is never held.
   */
  private Reply settleRead(String key, SharedRead shared, Supplier<Reply> send) {
    if (!shared.sender()) return join(shared.read());
    CompletableFuture<Reply> mine = shared.read();
    try {
      Reply reply = send.get();
      mine.complete(reply);
      return reply;
    } catch (RuntimeException | Error failure) {
      mine.completeExceptionally(failure);
      throw failure;
    } finally {
      synchronized (stateLock) {
        pendingReads.remove(key, mine);
      }
    }
  }

  /**
   * Wait for a shared read. The sender's requests each carry the request deadline and the sender
   * settles the read however they end, so this wait is bounded by them.
   */
  private static Reply join(CompletableFuture<Reply> pending) {
    try {
      return pending.get();
    } catch (InterruptedException interrupted) {
      // Stop waiting, but leave the shared read running for the callers still joined to it.
      Thread.currentThread().interrupt();
      throw new EzClassifyClientException("waiting for a shared read was interrupted", interrupted);
    } catch (ExecutionException failure) {
      Throwable cause = failure.getCause();
      if (cause instanceof RuntimeException runtime) throw runtime;
      if (cause instanceof Error error) throw error;
      throw new IllegalStateException(cause);
    }
  }

  /**
   * How many calls have reached the response cache or held connection state, whether they were
   * served, joined a request in flight or sent one. A test that starts several callers at once
   * reads it to know all of them have arrived before it lets the request finish.
   */
  long arrivals() {
    synchronized (stateLock) {
      return responseCache.arrivals() + heldArrivals;
    }
  }

  /**
   * Send an uncached operation whose answer is one contract record, decoded whole. A body the
   * record cannot hold is a malformed response, like every other decode failure.
   */
  <T> T postTyped(String op, JsonObject body, Class<T> type) {
    JsonObject answer = postJson(op, body);
    try {
      return WireJson.fromTree(answer, type);
    } catch (JsonParseException e) {
      throw malformed(e);
    }
  }

  /** Read a bare scheme resource that answers a JSON array, held like {@link #getResource}. */
  <T> List<T> getResourceList(String opWithQuery, Class<T> elementType) {
    return heldResource(
        opWithQuery,
        raw -> {
          try {
            return WireJson.listFromTree(Json.parseArray(raw), elementType);
          } catch (JsonParseException e) {
            throw malformed(e);
          }
        });
  }

  private boolean cacheablePost(String op) {
    String route = route(op);
    return CACHED_POST_OPERATIONS.contains(route);
  }

  private long ttlNanos(String opWithQuery) {
    if (pinned()) return Long.MAX_VALUE;
    String op = route(opWithQuery);
    if ("scheme/scan".equals(op)) return Duration.ofMinutes(2).toNanos();
    if ("scheme/describe-concept".equals(op)
        || "access/rules".equals(op)
        || "crosswalk/describe".equals(op)) {
      return Duration.ofHours(1).toNanos();
    }
    return Duration.ofMinutes(5).toNanos();
  }

  private String cacheKey(String method, String op, JsonElement body) {
    // A version is never empty, so the empty segment of a binding that names none is its own key.
    String binding = version == null ? "" : version;
    return method + "|" + contextId + "|" + binding + "|" + op + "|" + canonicalJson(body);
  }

  private static String canonicalJson(JsonElement value) {
    if (value == null || value.isJsonNull()) return "null";
    if (value.isJsonArray()) {
      StringBuilder result = new StringBuilder("[");
      for (JsonElement child : value.getAsJsonArray()) {
        if (result.length() > 1) result.append(',');
        result.append(canonicalJson(child));
      }
      return result.append(']').toString();
    }
    if (value.isJsonObject()) {
      StringBuilder result = new StringBuilder("{");
      JsonObject object = value.getAsJsonObject();
      for (String name : new TreeSet<>(object.keySet())) {
        if (result.length() > 1) result.append(',');
        result.append(new JsonPrimitive(name)).append(':').append(canonicalJson(object.get(name)));
      }
      return result.append('}').toString();
    }
    return value.toString();
  }

  private static JsonElement requiredResult(JsonObject envelope, EmptyResult empty) {
    JsonElement result = envelope.get("result");
    if (result == null
        || result.isJsonNull()
        || (empty == EmptyResult.REFUSED
            && result.isJsonObject()
            && result.getAsJsonObject().size() == 0)) {
      throw new MalformedResponseException("Context response is missing required result envelope");
    }
    return result;
  }

  private static JsonObject requiredObject(JsonObject envelope, String name) {
    JsonElement value = envelope.get(name);
    if (value == null || value.isJsonNull() || !value.isJsonObject()) {
      throw new MalformedResponseException(
          "Context response is missing required " + name + " envelope");
    }
    return value.getAsJsonObject();
  }

  /**
   * Build the request path for an operation, or for the Context itself. A binding that names no
   * version sends no version segment, so the server chooses. The Context description is the
   * exception: without a version segment that URL lists the Context's versions instead, so the
   * description is asked for at {@code latest}, which the server answers the same way.
   */
  private String opPath(String op, String concreteVersion) {
    String base = "/v1/ctx/" + segment(contextId);
    String selector =
        concreteVersion != null
            ? concreteVersion
            : version == null && op.isEmpty() ? "latest" : version;
    if (selector != null) base += "/" + segment(selector);
    return op.isEmpty() ? base : base + "/" + op;
  }

  /**
   * Percent-encode a single path segment. Uses form encoding with {@code +} rewritten to {@code
   * %20}, so unlike {@code encodeURIComponent} the unreserved marks {@code ! ' ( ) * ~} are escaped
   * too. Over-escaping is safe here: the server decodes the segment before matching.
   */
  static String segment(String s) {
    // Refuse literal dot segments instead of relying on URI processors to preserve their spelling.
    if (".".equals(s) || "..".equals(s)) {
      throw new IllegalArgumentException("A Context path segment cannot be a literal dot segment");
    }
    return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
  }

  private String sendCtx(String method, String op, String jsonBody) {
    return sendCtx(method, op, jsonBody, null);
  }

  private String sendCtx(String method, String op, String jsonBody, String cacheKey) {
    return options.notifying(() -> exchange(method, op, jsonBody, cacheKey, null).body());
  }

  /**
   * A success body and the generation of the binding's state it may be installed into: the one its
   * request was sent in, or the one it started when its own answer reported a move.
   */
  private record Reply(String body, long generation) {}

  /** Whether a reply may be installed as held state. Call under the state lock. */
  private boolean installable(Reply reply) {
    return reply.generation() == generation;
  }

  /**
   * Send one Context request and return its success body. The body is held to the operation's
   * contract shape here, before any reader or the response cache sees it, so a success that lacks a
   * required member fails the call and is never kept.
   *
   * @param cacheKey the response-cache entry this request fills, kept when its own answer is the
   *     one that reports a new composition, or {@code null}
   * @param concreteVersion the version segment to send in place of the binding's, or {@code null}
   */
  private Reply exchange(
      String method, String op, String jsonBody, String cacheKey, String concreteVersion) {
    String path = opPath(op, concreteVersion);
    HttpRequest.Builder builder = HttpRequest.newBuilder().uri(URI.create(baseUrl + path));
    options.apply(builder);
    builder.header("Accept", "application/json");
    if ("GET".equals(method)) {
      builder.GET();
    } else {
      builder
          .header("Content-Type", "application/json")
          .POST(HttpRequest.BodyPublishers.ofString(jsonBody == null ? "" : jsonBody));
    }
    credentials.apply(builder, true);
    long sentIn;
    synchronized (stateLock) {
      sentIn = generation;
    }
    HttpResponse<String> response =
        ClientHttp.send(httpClient, builder.build(), path, requestTimeout);
    options.received(response);
    // Both headers are read before the body or the status is judged: every response the server sent
    // after resolving the Context names the composition, an error or a malformed success included.
    response
        .headers()
        .firstValue(RESOLVED_VERSION_HEADER)
        .filter(v -> !v.isEmpty())
        .ifPresent(value -> resolvedVersion = value);
    String named =
        response
            .headers()
            .firstValue(RESOLVED_COMPOSITION_HEADER)
            .filter(v -> !v.isEmpty())
            .orElse(null);
    long installInto = named == null ? sentIn : recordComposition(named, cacheKey, sentIn);
    int status = response.statusCode();
    if (status >= 200 && status < 300) {
      ResponseCheck.require(operation(method, op), Json.parse(response.body()));
    }
    // A held answer must not outlive the server refusing this caller. The denial 404 is the
    // runtime's refusal of a caller it will not name a route to; a 404 that names a missing
    // resource is an answer about that resource and leaves the cache alone.
    if (response.statusCode() == 401 || ClientHttp.isDenial(response)) responseCache.clear();
    ClientHttp.requireSuccess(response);
    return new Reply(response.body(), installInto);
  }

  /**
   * Record the composition a response named and return the generation its answer may be installed
   * into. Any composition other than the recorded one moves the binding, an earlier one included:
   * everything held under the binding came from another composition, so the cached answers, the
   * description and the scheme resources are dropped at once and a new generation starts. The
   * answer that reported the move is the new composition's, so it installs into the new generation
   * and the cache entry it is filling is kept. Reads still in flight stay in the generation they
   * were sent in, and later callers no longer join them.
   */
  private long recordComposition(String named, String keepKey, long sentIn) {
    synchronized (stateLock) {
      if (composition == null) {
        composition = named;
        return sentIn;
      }
      if (composition.equals(named)) return sentIn;
      composition = named;
      generation++;
      responseCache.clearExcept(keepKey);
      description = null;
      resources.clear();
      pendingReads.clear();
      return generation;
    }
  }

  /**
   * The contract operation a request is, as {@code "METHOD /path/template"}. A binding that names
   * no version leaves the version segment out of the URL, but it is the same operation.
   */
  private static String operation(String method, String op) {
    String route = route(op);
    return method + " /v1/ctx/{ctxId}/{version}" + (route.isEmpty() ? "" : "/" + route);
  }

  /**
   * The route an operation path names, without its query. A scheme view's selector travels in the
   * query, so the route is what picks the operation's caching rules and contract shape, and the
   * full path, query included, is what keys its cached answer.
   */
  private static String route(String opWithQuery) {
    int query = opWithQuery.indexOf('?');
    return query < 0 ? opWithQuery : opWithQuery.substring(0, query);
  }
}
