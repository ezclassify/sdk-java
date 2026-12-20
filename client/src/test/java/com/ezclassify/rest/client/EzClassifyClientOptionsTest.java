package com.ezclassify.rest.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Default request headers and the response listener, over loopback HTTP. */
class EzClassifyClientOptionsTest {
  private static final String CONTEXT = "/v1/ctx/sample/1.0.0";
  private static final String VALIDATE = CONTEXT + "/scheme/validate";
  private static final String SCHEME = CONTEXT + "/scheme";
  private static final String REQUEST_ID = "x-request-id";
  private static final long WAIT_SECONDS = 10;
  private static final String VALID =
      "{\"resolution\":{\"contextId\":\"sample\",\"resolvedVersion\":\"1.0.0\",\"artifacts\":[]},"
          + "\"result\":{\"assertions\":[],\"valid\":true,\"inputWasValid\":true,\"errors\":[],"
          + "\"warnings\":[],\"appliedFixes\":[],\"rendered\":\"TEXT\",\"assessment\":{"
          + "\"emitted\":[],\"omitted\":[],\"collapsed\":[],\"conflicts\":[],"
          + "\"unrepresentable\":[]},\"notices\":[]}}";
  private static final String SUMMARY =
      "{\"id\":\"sample\",\"version\":\"1.0.0\",\"name\":\"Sample\",\"description\":\"A scheme.\","
          + "\"defaultScope\":\"banner\",\"scopeLabel\":\"Scope\",\"defaultOutputFormat\":\"long\","
          + "\"roleAware\":true,\"hasParts\":true,\"hasWholeCategoryRequirements\":true,\"marking\":\"HIGH\","
          + "\"vocabulary\":{\"whole\":{\"singular\":\"banner\",\"plural\":\"banners\"}},"
          + "\"referenceSurfaceLabel\":{\"singular\":\"Handbook\",\"plural\":\"Handbooks\"},"
          + "\"roleFormats\":{\"whole\":[\"long\"],\"part\":[\"short\"]}}";

  private final ExecutorService callers = Executors.newCachedThreadPool();

  @AfterEach
  void stopCallers() {
    callers.shutdownNow();
  }

  private static ClientStubServer stub() throws Exception {
    Map<String, String> routes = new HashMap<>();
    routes.put("/v1/health", ClientStubServer.health("1.0.0"));
    routes.put("/v1/ctx", "{\"contexts\":[\"sample\"]}");
    routes.put(CONTEXT, ClientStubServer.description(CONTEXT));
    routes.put(VALIDATE, VALID);
    routes.put(SCHEME, SUMMARY);
    return new ClientStubServer(routes, "1.0.0");
  }

  private static String header(ClientStubServer stub, String name) {
    return stub.lastRequest().headers().entrySet().stream()
        .filter(entry -> entry.getKey().equalsIgnoreCase(name))
        .map(entry -> String.join(",", entry.getValue()))
        .findFirst()
        .orElse(null);
  }

  private static EzClassifyClientOptions listening(List<HttpResponse.ResponseInfo> seen) {
    return EzClassifyClientOptions.builder().responseListener(seen::add).build();
  }

  @Test
  void defaultHeaderReachesEveryRequest() throws Exception {
    var options = EzClassifyClientOptions.builder().header("X-Tenant", "north").build();
    try (var stub = stub();
        var client = new EzClassifyClient(stub.url(), null, options)) {
      client.ping();
      assertEquals("north", header(stub, "x-tenant"));
      client.listContexts();
      assertEquals("north", header(stub, "x-tenant"));
      var context = client.context("sample", "1.0.0", new ContextCacheOptions(true));
      assertEquals("north", header(stub, "x-tenant"));
      context.scheme().validate("text");
      assertEquals("POST", stub.lastRequest().method());
      assertEquals("north", header(stub, "x-tenant"));
      assertEquals("application/json", header(stub, "Content-Type"));
      assertEquals(4, stub.requestCount());
    }
  }

  @Test
  void laterValueForTheSameNameReplacesTheEarlierOne() throws Exception {
    var options =
        EzClassifyClientOptions.builder().header("X-Tenant", "north").header("x-tenant", "south");
    try (var stub = stub();
        var client = new EzClassifyClient(stub.url(), null, options.build())) {
      client.ping();
      assertEquals("south", header(stub, "x-tenant"));
    }
  }

  @Test
  void responseHeadersAreReadableForASuccess() throws Exception {
    List<HttpResponse.ResponseInfo> seen = new CopyOnWriteArrayList<>();
    try (var stub = stub();
        var client = new EzClassifyClient(stub.url(), null, listening(seen))) {
      stub.setHeader(VALIDATE, REQUEST_ID, "req-ok");
      var context = client.context("sample", "1.0.0", new ContextCacheOptions(true));
      seen.clear();
      context.scheme().validate("text");
      assertEquals(1, seen.size());
      assertEquals(200, seen.get(0).statusCode());
      assertEquals("req-ok", seen.get(0).headers().firstValue(REQUEST_ID).orElseThrow());
    }
  }

  @Test
  void responseHeadersAreReadableForAnErrorStatus() throws Exception {
    List<HttpResponse.ResponseInfo> seen = new CopyOnWriteArrayList<>();
    try (var stub = stub();
        var client = new EzClassifyClient(stub.url(), null, listening(seen))) {
      var context = client.context("sample", "1.0.0", new ContextCacheOptions(true));
      stub.setResponse(VALIDATE, "{\"code\":\"INVALID_INPUT\",\"message\":\"Invalid input.\"}");
      stub.setStatus(VALIDATE, 400);
      stub.setHeader(VALIDATE, REQUEST_ID, "req-bad");
      seen.clear();
      var error =
          assertThrows(InvalidInputException.class, () -> context.scheme().validate("text"));
      assertEquals(400, error.statusCode());
      assertEquals("req-bad", error.requestId());
      assertEquals(1, seen.size());
      assertEquals(400, seen.get(0).statusCode());
      assertEquals("req-bad", seen.get(0).headers().firstValue(REQUEST_ID).orElseThrow());

      stub.setResponse(
          "/v1/health", "{\"code\":\"UNAVAILABLE\",\"message\":\"Service unavailable.\"}");
      stub.setStatus("/v1/health", 503);
      stub.setHeader("/v1/health", REQUEST_ID, "req-down");
      seen.clear();
      assertThrows(ServiceUnavailableException.class, client::ping);
      assertEquals(503, seen.get(0).statusCode());
      assertEquals("req-down", seen.get(0).headers().firstValue(REQUEST_ID).orElseThrow());
    }
  }

  @Test
  void listenerRunsOnTheCallingThreadBeforeTheCallReturns() throws Exception {
    List<Thread> threads = new CopyOnWriteArrayList<>();
    var options =
        EzClassifyClientOptions.builder()
            .responseListener(r -> threads.add(Thread.currentThread()))
            .build();
    try (var stub = stub();
        var client = new EzClassifyClient(stub.url(), null, options)) {
      client.ping();
      assertEquals(List.of(Thread.currentThread()), threads);
    }
  }

  @Test
  void aCachedAnswerReachesNoListener() throws Exception {
    List<HttpResponse.ResponseInfo> seen = new CopyOnWriteArrayList<>();
    try (var stub = stub();
        var client = new EzClassifyClient(stub.url(), null, listening(seen))) {
      var context = client.context("sample", "1.0.0");
      assertEquals("long", context.scheme().summary().defaultOutputFormat());
      seen.clear();
      assertEquals(List.of("short"), context.scheme().summary().roleFormats().part());
      assertTrue(seen.isEmpty());
    }
  }

  @Test
  void aListenerExceptionReachesTheCaller() throws Exception {
    var thrown = new IllegalStateException("listener");
    var options =
        EzClassifyClientOptions.builder()
            .responseListener(
                r -> {
                  throw thrown;
                })
            .build();
    try (var stub = stub();
        var client = new EzClassifyClient(stub.url(), null, options)) {
      assertSame(thrown, assertThrows(IllegalStateException.class, client::ping));

      stub.setResponse(
          "/v1/health", "{\"code\":\"UNAVAILABLE\",\"message\":\"Service unavailable.\"}");
      stub.setStatus("/v1/health", 503);
      var failure = assertThrows(ServiceUnavailableException.class, client::ping);
      assertEquals(List.of(thrown), List.of(failure.getSuppressed()));
    }
  }

  /**
   * A held scheme read and a cached operation each share one request among concurrent callers. The
   * callers that joined it must not wait while the sender's listener runs.
   */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void callersSharingARequestDoNotWaitForTheSendersListener(boolean heldRead) throws Exception {
    String path = heldRead ? SCHEME : VALIDATE;
    CountDownLatch listenerEntered = new CountDownLatch(1);
    CountDownLatch listenerMayReturn = new CountDownLatch(1);
    AtomicBoolean armed = new AtomicBoolean(false);
    var options =
        EzClassifyClientOptions.builder()
            .responseListener(
                r -> {
                  if (!armed.getAndSet(false)) return;
                  listenerEntered.countDown();
                  try {
                    listenerMayReturn.await(WAIT_SECONDS, TimeUnit.SECONDS);
                  } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                  }
                })
            .build();
    try (var stub = stub();
        var client = new EzClassifyClient(stub.url(), null, options)) {
      var context = client.context("sample", "1.0.0");
      long before = context.arrivals();
      armed.set(true);
      stub.hold(path);
      List<CompletableFuture<String>> calls = new ArrayList<>();
      for (int i = 0; i < 3; i++) {
        calls.add(
            CompletableFuture.supplyAsync(
                () ->
                    heldRead
                        ? context.scheme().summary().version()
                        : context.scheme().validate("text").result().rendered(),
                callers));
      }
      stub.awaitRequests(path, 1);
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
      while (context.arrivals() < before + 3 && System.nanoTime() < deadline) Thread.sleep(2);
      stub.release(path);
      assertTrue(listenerEntered.await(WAIT_SECONDS, TimeUnit.SECONDS));

      // The sender is held in its listener; the two callers that joined its request still finish.
      deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
      while (calls.stream().filter(CompletableFuture::isDone).count() < 2
          && System.nanoTime() < deadline) {
        Thread.sleep(2);
      }
      assertEquals(2, calls.stream().filter(CompletableFuture::isDone).count());
      listenerMayReturn.countDown();
      for (var call : calls) {
        assertEquals(heldRead ? "1.0.0" : "TEXT", call.get(WAIT_SECONDS, TimeUnit.SECONDS));
      }
      assertEquals(1, stub.requestCount(path));
    }
  }

  @Test
  void concurrentCallsEachSeeTheirOwnResponse() throws Exception {
    Map<Thread, Integer> perThread = new ConcurrentHashMap<>();
    var options =
        EzClassifyClientOptions.builder()
            .header("x-tenant", "north")
            .responseListener(r -> perThread.merge(Thread.currentThread(), 1, Integer::sum))
            .build();
    try (var stub = stub();
        var client = new EzClassifyClient(stub.url(), null, options)) {
      var context = client.context("sample", "1.0.0", new ContextCacheOptions(true));
      perThread.clear();
      int calls = 16;
      CountDownLatch start = new CountDownLatch(1);
      Set<Thread> callerThreads = ConcurrentHashMap.newKeySet();
      List<CompletableFuture<String>> results = new ArrayList<>();
      for (int i = 0; i < calls; i++) {
        results.add(
            CompletableFuture.supplyAsync(
                () -> {
                  callerThreads.add(Thread.currentThread());
                  try {
                    start.await(WAIT_SECONDS, TimeUnit.SECONDS);
                  } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                  }
                  return context.scheme().validate("text").result().rendered();
                },
                callers));
      }
      start.countDown();
      for (var result : results) assertEquals("TEXT", result.get(WAIT_SECONDS, TimeUnit.SECONDS));
      assertEquals(calls, perThread.values().stream().mapToInt(Integer::intValue).sum());
      assertTrue(callerThreads.containsAll(perThread.keySet()));
      assertEquals(calls + 1, stub.requestCount());
    }
  }

  @Test
  void callerAuthorizationIsSentWhenTheCredentialsCarryNoAccessToken() throws Exception {
    var options = EzClassifyClientOptions.builder().header("Authorization", "Basic abc").build();
    try (var stub = stub();
        var client =
            new EzClassifyClient(stub.url(), new RestClientCredentials(null, "ctx"), options)) {
      client.context("sample", "1.0.0");
      assertEquals("Basic abc", header(stub, "Authorization"));
      assertEquals("ctx", header(stub, "x-ezclassify-context-token"));
    }
  }

  @Test
  void callerAuthorizationAlongsideAnAccessTokenIsRefused() {
    var options = EzClassifyClientOptions.builder().header("authorization", "Basic abc").build();
    var refused =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                new EzClassifyClient(
                    "http://localhost:1", new RestClientCredentials("token", null), options));
    assertFalse(refused.getMessage().contains("Basic abc"));
  }

  @Test
  void callerAuthorizationTriggersThePlaintextGuard() {
    var options = EzClassifyClientOptions.builder().header("Authorization", "Basic abc").build();
    assertThrows(
        IllegalArgumentException.class,
        () -> new EzClassifyClient("http://remote.example", null, options));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "Accept",
        "content-type",
        "X-EzClassify-Context-Token",
        "x-ezclassify-application-id",
        "Host",
        "Content-Length",
        "bad name",
        ""
      })
  void headersTheClientOrTransportOwnAreRefused(String name) {
    assertThrows(
        IllegalArgumentException.class,
        () -> EzClassifyClientOptions.builder().header(name, "value"));
  }

  @Test
  void aRefusedValueIsNeverRepeated() {
    var secret = "secret\r\nInjected: 1";
    var refused =
        assertThrows(
            IllegalArgumentException.class,
            () -> EzClassifyClientOptions.builder().header("X-Tenant", secret));
    assertFalse(refused.getMessage().contains("secret"));
    assertNull(refused.getCause());
  }

  @Test
  void toStringShowsNamesNotValues() {
    var options =
        EzClassifyClientOptions.builder()
            .header("Authorization", "Basic abc")
            .responseListener(r -> {})
            .build();
    assertFalse(options.toString().contains("abc"));
    assertTrue(options.toString().contains("authorization"));
    assertEquals(
        "EzClassifyClientOptions[headers=[], responseListener=none]",
        EzClassifyClientOptions.defaults().toString());
  }
}
