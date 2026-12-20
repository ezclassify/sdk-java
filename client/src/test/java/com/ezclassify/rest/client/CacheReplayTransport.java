package com.ezclassify.rest.client;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The counting replay transport the cache contract asks a port's harness to supply.
 *
 * <p>It answers each request with the recorded response of the corpus case the request matches and
 * counts requests per case. Matching takes the method, the path and the canonical body as recorded,
 * with the allowances CACHE-SEMANTICS.md gives, and query parameters match as a set. The {@code
 * {version}} segment of an operation or of the Context description may carry the binding's version
 * or the resolved version. A scheme resource read matches only at the resolved version: the one the
 * recordings name, or the one a scripted composition move names. A binding that names no version
 * sends no segment on its operations, and one that carries any matches nothing; it reads the
 * description at {@code latest} and its resources at the resolved version. It can hold a case's
 * requests in flight until released, and can script the three responses a recording cannot provide,
 * each derived from recorded bytes.
 */
final class CacheReplayTransport implements AutoCloseable {
  /** What the transport sends back for one request. */
  record Response(int status, Map<String, String> headers, String body) {}

  private static final Pattern CTX_PATH = Pattern.compile("^(/v1/ctx/[^/?]+)/([^/?]+)(.*)$");
  private static final Pattern DESCRIBE_PATH = Pattern.compile("^/v1/ctx/[^/?]+/[^/?]+$");
  private static final Pattern UNVERSIONED_CTX_PATH = Pattern.compile("^(/v1/ctx/[^/?]+)/(.*)$");
  private static final String RESOLVED_HEADER = "x-ezclassify-resolved-version";
  private static final String COMPOSITION_HEADER = "x-ezclassify-resolved-composition";
  private static final long WAIT_MILLIS = 10_000;

  /** How a request is matched: the treatment CACHE-SEMANTICS.md gives its route. */
  private enum Kind {
    DESCRIPTION,
    RESOURCE,
    OPERATION
  }

  private static final class Held {
    boolean released;
  }

  private final Map<WireCorpus.Key, List<WireCorpus.Case>> byRequest = new HashMap<>();
  private final Map<String, WireCorpus.Case> byId;
  private final HttpServer server;
  private final ExecutorService executor;
  private final Object lock = new Object();
  private final Map<String, Integer> counts = new HashMap<>();
  private final Set<String> gated = new HashSet<>();
  private final Map<String, List<Held>> held = new HashMap<>();
  private final Map<String, Deque<Function<WireCorpus.Case, Response>>> scripted = new HashMap<>();
  private final List<String> unmatched = new ArrayList<>();
  private final Set<String> resourceRoutes;
  private final String denialCase;
  private final String bindingVersion;
  private String movedVersion;
  private String movedComposition;
  private boolean closed;

  /**
   * Start a transport over the corpus.
   *
   * @param corpus the recorded exchanges to replay
   * @param denialCase corpus case whose response a scripted denial replays
   * @param bindingVersion the version segment the client under test puts in its paths, or {@code
   *     null} when it names none
   * @param resourceRoutes the routes, relative to the binding, of the scheme resource reads
   */
  CacheReplayTransport(
      WireCorpus corpus, String denialCase, String bindingVersion, Set<String> resourceRoutes)
      throws IOException {
    this.byId = corpus.cases;
    this.denialCase = denialCase;
    this.bindingVersion = bindingVersion;
    this.resourceRoutes = Set.copyOf(resourceRoutes);
    for (WireCorpus.Case recorded : corpus.cases.values()) {
      var key = key(recorded.method(), recorded.target(), recorded.body(), recorded.hasBody());
      // Cases that differ only in the credential they were recorded with share one request.
      byRequest.computeIfAbsent(key, k -> new ArrayList<>()).add(recorded);
    }
    this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    this.executor =
        Executors.newCachedThreadPool(
            task -> {
              Thread thread = new Thread(task, "cache-replay");
              thread.setDaemon(true);
              return thread;
            });
    server.setExecutor(executor);
    server.createContext("/", this::handle);
    server.start();
  }

  String baseUrl() {
    return "http://127.0.0.1:" + server.getAddress().getPort();
  }

  /** Forget the traffic so far, so a plan counts only what follows its client's connect. */
  void resetCounts() {
    synchronized (lock) {
      counts.clear();
    }
  }

  int count(String caseId) {
    synchronized (lock) {
      return counts.getOrDefault(caseId, 0);
    }
  }

  /** Every request counted so far, by case. */
  Map<String, Integer> counts() {
    synchronized (lock) {
      return Map.copyOf(counts);
    }
  }

  /** Requests no recorded case matched; a plan with any has measured something else. */
  List<String> unmatched() {
    synchronized (lock) {
      return List.copyOf(unmatched);
    }
  }

  /** Hold every later request matching the case in flight until {@link #release}. */
  void gate(String caseId) {
    synchronized (lock) {
      gated.add(caseId);
    }
  }

  /** Whether a request for the case has reached the transport and is being held. */
  void awaitHeld(String caseId) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(WAIT_MILLIS);
    synchronized (lock) {
      while (held.getOrDefault(caseId, List.of()).isEmpty()) {
        long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
        if (remaining <= 0) throw new AssertionError("no request for " + caseId + " was held");
        lock.wait(remaining);
      }
    }
  }

  /** Answer the held requests for the case, and stop holding later ones. */
  void release(String caseId) {
    synchronized (lock) {
      gated.remove(caseId);
      for (Held request : held.getOrDefault(caseId, List.of())) request.released = true;
      held.remove(caseId);
      lock.notifyAll();
    }
  }

  /**
   * Answer the next request matching the case with its recorded response, the JSON pointers
   * removed. Each pointer names a member the contract requires.
   */
  void scriptMalformedSuccess(String caseId, List<String> removeMembers) {
    script(
        caseId,
        recorded -> {
          JsonElement body = JsonParser.parseString(recorded.responseBody().toString());
          for (String pointer : removeMembers) remove(body, pointer);
          return new Response(recorded.status(), headers(recorded), body.toString());
        });
  }

  /** Answer the next request matching the case with the denial case's recorded response. */
  void scriptDenial(String caseId) {
    script(
        caseId,
        recorded -> {
          WireCorpus.Case denial = byId.get(denialCase);
          return new Response(denial.status(), headers(denial), denial.responseBody().toString());
        });
  }

  /**
   * Move the composition: every later response that carries the resolved-version header names
   * {@code composition} in the resolved-composition header instead of the recorded value. With a
   * version, those responses also name it wherever the recorded bytes name the resolved Context
   * version: the resolved-version header, the resolution's {@code resolvedVersion}, and the version
   * of a Context description. Without one, the composition moves at the same version.
   */
  void scriptResolvedComposition(String composition, String version) {
    synchronized (lock) {
      movedComposition = composition;
      if (version != null) movedVersion = version;
    }
  }

  private void script(String caseId, Function<WireCorpus.Case, Response> response) {
    synchronized (lock) {
      scripted.computeIfAbsent(caseId, id -> new ArrayDeque<>()).add(response);
    }
  }

  @Override
  public void close() {
    synchronized (lock) {
      closed = true;
      lock.notifyAll();
    }
    server.stop(0);
    executor.shutdownNow();
  }

  private void handle(HttpExchange exchange) throws IOException {
    try {
      String raw = exchange.getRequestURI().getRawPath();
      if (exchange.getRequestURI().getRawQuery() != null)
        raw += "?" + exchange.getRequestURI().getRawQuery();
      byte[] content = exchange.getRequestBody().readAllBytes();
      boolean hasBody = content.length != 0;
      JsonElement body =
          hasBody ? JsonParser.parseString(new String(content, StandardCharsets.UTF_8)) : null;
      WireCorpus.Case recorded =
          match(exchange.getRequestMethod(), raw, body, hasBody, exchange.getRequestHeaders());
      if (recorded == null) {
        synchronized (lock) {
          unmatched.add(exchange.getRequestMethod() + " " + raw + " " + body);
        }
        send(exchange, new Response(500, Map.of(), "{\"message\":\"unrecorded request\"}"));
        return;
      }
      holdIfGated(recorded.id());
      send(exchange, answer(recorded));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } finally {
      exchange.close();
    }
  }

  /** The credential class the corpus records requests under, read off the request's headers. */
  private static String credentialClass(Headers headers) {
    boolean bearer = headers.getFirst("Authorization") != null;
    boolean carrier = headers.getFirst("X-EzClassify-Context-Token") != null;
    return bearer ? "invalid-bearer" : carrier ? "context-token" : "none";
  }

  /**
   * The case a request matches, counted, or null. The path is read two ways, because a segment
   * after the Context id may be a version or the first segment of a route: as carrying a version
   * segment, and, for a binding that names no version, as carrying none. Each reading is held to
   * the version rules for the kind of request it names.
   */
  private WireCorpus.Case match(
      String method, String rawTarget, JsonElement body, boolean hasBody, Headers headers) {
    synchronized (lock) {
      Matcher versioned = CTX_PATH.matcher(rawTarget);
      if (versioned.matches()) {
        String masked = versioned.group(1) + "/{version}" + versioned.group(3);
        WireCorpus.Case recorded = find(method, masked, body, hasBody, headers);
        if (recorded != null && allowsSegment(recorded, versioned.group(2)))
          return counted(recorded);
      }
      Matcher bare = UNVERSIONED_CTX_PATH.matcher(rawTarget);
      if (bindingVersion == null && bare.matches()) {
        String masked = bare.group(1) + "/{version}/" + bare.group(2);
        WireCorpus.Case recorded = find(method, masked, body, hasBody, headers);
        if (recorded != null && kind(recorded) == Kind.OPERATION) return counted(recorded);
      }
      if (!rawTarget.startsWith("/v1/ctx/")) {
        WireCorpus.Case recorded = find(method, rawTarget, body, hasBody, headers);
        if (recorded != null) return counted(recorded);
      }
      return null;
    }
  }

  /**
   * The case recorded for this request under the request's credential class. A case recorded with
   * request headers of its own, such as a conditional read's {@code If-None-Match}, matches only a
   * request that carries them.
   */
  private WireCorpus.Case find(
      String method, String target, JsonElement body, boolean hasBody, Headers headers) {
    String credential = credentialClass(headers);
    WireCorpus.Case found = null;
    for (WireCorpus.Case candidate :
        byRequest.getOrDefault(WireCorpus.key(method, target, body, hasBody), List.of())) {
      if (candidate.credential().equals(credential) && carries(headers, candidate))
        found = candidate;
    }
    return found;
  }

  private static boolean carries(Headers headers, WireCorpus.Case candidate) {
    for (var header : candidate.requestHeaders().entrySet()) {
      if (!header.getValue().getAsString().equals(headers.getFirst(header.getKey()))) return false;
    }
    return true;
  }

  private WireCorpus.Case counted(WireCorpus.Case recorded) {
    counts.merge(recorded.id(), 1, Integer::sum);
    return recorded;
  }

  /** Whether a request for the case may carry this version segment. Call under the lock. */
  private boolean allowsSegment(WireCorpus.Case recorded, String segment) {
    String resolved = movedVersion != null ? movedVersion : versionSegment(recorded.target());
    return switch (kind(recorded)) {
      case RESOURCE -> segment.equals(resolved);
      case DESCRIPTION ->
          bindingVersion == null
              ? segment.equals("latest")
              : segment.equals(bindingVersion) || segment.equals(resolved);
      case OPERATION ->
          bindingVersion != null && (segment.equals(bindingVersion) || segment.equals(resolved));
    };
  }

  private Kind kind(WireCorpus.Case recorded) {
    Matcher matcher = CTX_PATH.matcher(recorded.target());
    if (!matcher.matches()) return Kind.OPERATION;
    String rest = matcher.group(3);
    int query = rest.indexOf('?');
    String route = (query < 0 ? rest : rest.substring(0, query)).replaceFirst("^/", "");
    if (route.isEmpty()) return Kind.DESCRIPTION;
    return resourceRoutes.contains(route) ? Kind.RESOURCE : Kind.OPERATION;
  }

  private void holdIfGated(String caseId) throws InterruptedException {
    synchronized (lock) {
      if (!gated.contains(caseId)) return;
      Held request = new Held();
      held.computeIfAbsent(caseId, id -> new ArrayList<>()).add(request);
      lock.notifyAll();
      long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(3 * WAIT_MILLIS);
      while (!request.released && !closed) {
        long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
        if (remaining <= 0) throw new AssertionError("held request for " + caseId + " expired");
        lock.wait(remaining);
      }
    }
  }

  private Response answer(WireCorpus.Case recorded) {
    Function<WireCorpus.Case, Response> next = null;
    String version;
    String composition;
    synchronized (lock) {
      Deque<Function<WireCorpus.Case, Response>> queue = scripted.get(recorded.id());
      if (queue != null) next = queue.poll();
      version = movedVersion;
      composition = movedComposition;
    }
    Response response =
        next != null
            ? next.apply(recorded)
            : new Response(
                recorded.status(), headers(recorded), recorded.responseBody().toString());
    boolean resolved =
        response.headers().keySet().stream().anyMatch(RESOLVED_HEADER::equalsIgnoreCase);
    return composition == null || !resolved
        ? response
        : moved(response, recorded, composition, version);
  }

  private static Response moved(
      Response response, WireCorpus.Case recorded, String composition, String version) {
    Map<String, String> headers = new LinkedHashMap<>();
    for (var header : response.headers().entrySet()) {
      String value = header.getValue();
      if (COMPOSITION_HEADER.equalsIgnoreCase(header.getKey())) value = composition;
      if (version != null && RESOLVED_HEADER.equalsIgnoreCase(header.getKey())) value = version;
      headers.put(header.getKey(), value);
    }
    if (headers.keySet().stream().noneMatch(COMPOSITION_HEADER::equalsIgnoreCase))
      headers.put(COMPOSITION_HEADER, composition);
    if (version == null) return new Response(response.status(), headers, response.body());
    JsonElement body = JsonParser.parseString(response.body());
    if (body.isJsonObject()) {
      JsonObject object = body.getAsJsonObject();
      JsonElement resolution = object.get("resolution");
      if (resolution != null
          && resolution.isJsonObject()
          && resolution.getAsJsonObject().has("resolvedVersion"))
        resolution.getAsJsonObject().addProperty("resolvedVersion", version);
      if ("GET".equals(recorded.method()) && DESCRIBE_PATH.matcher(recorded.target()).matches())
        object.addProperty("version", version);
    }
    return new Response(response.status(), headers, body.toString());
  }

  private static Map<String, String> headers(WireCorpus.Case recorded) {
    Map<String, String> headers = new LinkedHashMap<>();
    for (var header : recorded.responseHeaders().entrySet())
      headers.put(header.getKey(), header.getValue().getAsString());
    return headers;
  }

  private static void send(HttpExchange exchange, Response response) throws IOException {
    for (var header : response.headers().entrySet())
      exchange.getResponseHeaders().set(header.getKey(), header.getValue());
    byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
    exchange.sendResponseHeaders(response.status(), bytes.length);
    exchange.getResponseBody().write(bytes);
  }

  /** Drop the member a JSON pointer names; the member must exist, or the plan removes nothing. */
  private static void remove(JsonElement root, String pointer) {
    String[] path = pointer.substring(1).split("/");
    JsonElement at = root;
    for (int i = 0; i < path.length - 1; i++) at = at.getAsJsonObject().get(path[i]);
    WireCorpus.require(
        at.getAsJsonObject().remove(path[path.length - 1]) != null,
        "recorded response has no " + pointer);
  }

  /** The request's identity with the {@code {version}} segment masked. */
  private static WireCorpus.Key key(
      String method, String target, JsonElement body, boolean hasBody) {
    return WireCorpus.key(method, maskVersion(target), body, hasBody);
  }

  private static String maskVersion(String target) {
    Matcher matcher = CTX_PATH.matcher(target);
    return matcher.matches() ? matcher.group(1) + "/{version}" + matcher.group(3) : target;
  }

  private static String versionSegment(String target) {
    Matcher matcher = CTX_PATH.matcher(target);
    return matcher.matches() ? matcher.group(2) : null;
  }
}
