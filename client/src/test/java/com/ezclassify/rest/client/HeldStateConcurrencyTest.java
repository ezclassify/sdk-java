package com.ezclassify.rest.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;

import com.ezclassify.rest.contract.ContextDescription;
import com.ezclassify.rest.contract.SchemeSummary;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Held connection state under concurrency: a read in flight across a composition move, concurrent
 * first reads, repeated resolve calls, and a guide id the Context does not hold. Requests are held
 * at the stub until the test releases them, so each ordering is forced rather than hoped for.
 */
class HeldStateConcurrencyTest {
  private static final String CONTEXT = "/v1/ctx/district";
  private static final String PINNED = CONTEXT + "/1.0.0";
  private static final String NEXT = CONTEXT + "/1.0.1";
  private static final long WAIT_SECONDS = 10;

  private final ExecutorService callers = Executors.newCachedThreadPool();

  @AfterEach
  void stopCallers() {
    callers.shutdownNow();
  }

  private static String summary(String version) {
    return "{\"id\":\"district\",\"version\":\""
        + version
        + "\",\"name\":\"District\",\"description\":\"A district scheme.\","
        + "\"defaultScope\":\"banner\",\"scopeLabel\":\"Scope\",\"defaultRenderFormat\":\"long\","
        + "\"roleAware\":true,\"hasParts\":true,\"hasWholeCategoryRequirements\":true,\"marking\":\"HIGH\","
        + "\"vocabulary\":{\"whole\":{\"singular\":\"banner\",\"plural\":\"banners\"}},"
        + "\"referenceSurfaceLabel\":{\"singular\":\"Handbook\",\"plural\":\"Handbooks\"},"
        + "\"contextFormats\":{\"whole\":[\"long\"],\"part\":[\"short\"]}}";
  }

  private static final String SCOPES = "[{\"id\":\"banner\",\"label\":\"Banner\"}]";

  private static final String ACCESS_RULES =
      "{\"rules\":[{\"rule\":{\"artifact\":{\"kind\":\"access\",\"id\":\"a\",\"version\":\"1.0.0\"},"
          + "\"ruleId\":\"r1\",\"ruleDigest\":\"sha256:r1\"},"
          + "\"access\":{\"kind\":\"access\",\"id\":\"a\",\"version\":\"1.0.0\"},"
          + "\"scheme\":{\"kind\":\"scheme\",\"id\":\"district\",\"version\":\"1.0.0\"},"
          + "\"name\":\"Rule\",\"requirementText\":\"Staff only\",\"attributesNeeded\":[],"
          + "\"dependsOn\":[],\"overrides\":[]}]}";

  private static ClientStubServer stub() throws Exception {
    Map<String, String> routes = new HashMap<>();
    routes.put(CONTEXT + "/latest", ClientStubServer.description(PINNED));
    routes.put(PINNED, ClientStubServer.description(PINNED));
    routes.put(PINNED + "/scheme", summary("1.0.0"));
    routes.put(PINNED + "/scheme/scopes", SCOPES);
    routes.put(NEXT + "/scheme", summary("1.0.1"));
    routes.put(PINNED + "/access/rules", ACCESS_RULES);
    return new ClientStubServer(routes, "1.0.0");
  }

  private <T> CompletableFuture<T> start(Supplier<T> call) {
    return CompletableFuture.supplyAsync(call, callers);
  }

  private static <T> T settle(CompletableFuture<T> call) throws Exception {
    return call.get(WAIT_SECONDS, TimeUnit.SECONDS);
  }

  /** Wait, bounded, until the client has seen this many calls arrive at its held state. */
  private static void awaitArrivals(EzClassifyContext context, long count) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
    while (context.arrivals() < count) {
      if (System.nanoTime() > deadline) fail(context.arrivals() + " of " + count + " arrived");
      Thread.sleep(2);
    }
  }

  @Test
  void aReadInFlightAcrossACompositionMoveAnswersItsCallerAndIsNotHeld() throws Exception {
    try (ClientStubServer stub = stub()) {
      stub.setCompositionHeader("composition-a");
      EzClassifyContext context = new EzClassifyContext(stub.url(), "district", "latest", null);

      // The first summary read goes out at 1.0.0, the version composition a's description names.
      stub.hold(PINNED + "/scheme");
      CompletableFuture<SchemeSummary> late = start(() -> context.scheme().summary());
      stub.awaitRequests(PINNED + "/scheme", 1);

      // While it is held the Context moves to 1.0.1, and another answer reports the move.
      stub.setCompositionHeader("composition-b");
      stub.setResponse(CONTEXT + "/latest", ClientStubServer.description(NEXT));
      context.scheme().scopes();

      // The late answer reaches its caller, and names the composition the binding now records.
      stub.release(PINNED + "/scheme");
      assertEquals("1.0.0", settle(late).version());

      // It was sent before the move, so nothing of it is held: the next read goes back to the
      // server, at the version the new description names.
      assertEquals("1.0.1", context.scheme().summary().version());
      assertEquals(1, stub.requestCount(NEXT + "/scheme"));
      assertEquals(2, stub.requestCount(CONTEXT + "/latest"));
    }
  }

  @Test
  void concurrentFirstReadsOfOneResourceShareOneRequest() throws Exception {
    try (ClientStubServer stub = stub()) {
      EzClassifyContext context = new EzClassifyContext(stub.url(), "district", "1.0.0", null);
      stub.hold(PINNED + "/scheme");
      List<CompletableFuture<SchemeSummary>> reads = new ArrayList<>();
      for (int i = 0; i < 3; i++) reads.add(start(() -> context.scheme().summary()));
      stub.awaitRequests(PINNED + "/scheme", 1);
      awaitArrivals(context, 3);
      stub.release(PINNED + "/scheme");
      for (CompletableFuture<SchemeSummary> read : reads)
        assertEquals("1.0.0", settle(read).version());
      assertEquals(1, stub.requestCount(PINNED + "/scheme"));
      assertEquals(0, stub.requestCount(PINNED), "a pinned read sends no description request");
    }
  }

  @Test
  void concurrentFirstReadsOfTheDescriptionShareOneRequest() throws Exception {
    try (ClientStubServer stub = stub()) {
      EzClassifyContext context = new EzClassifyContext(stub.url(), "district", "1.0.0", null);
      stub.hold(PINNED);
      List<CompletableFuture<ContextDescription>> reads = new ArrayList<>();
      for (int i = 0; i < 3; i++) reads.add(start(context::describeContext));
      stub.awaitRequests(PINNED, 1);
      awaitArrivals(context, 3);
      stub.release(PINNED);
      for (CompletableFuture<ContextDescription> read : reads)
        assertEquals("district", settle(read).id());
      assertEquals(1, stub.requestCount(PINNED));
    }
  }

  @Test
  void resolvingAgainOnceTheDescriptionIsHeldCostsNoRequest() throws Exception {
    try (ClientStubServer stub = stub()) {
      EzClassifyContext context = new EzClassifyContext(stub.url(), "district", "1.0.0", null);
      context.resolve();
      context.resolve();
      context.describeContext();
      assertEquals(1, stub.requestCount());
    }
  }

  @Test
  void anUnknownOrBlankGuideIdGoesOutAsGivenAndLeavesTheCacheInPlace() throws Exception {
    try (ClientStubServer stub = stub()) {
      String view = PINNED + "/guide/view";
      stub.setResponse(
          view,
          "{\"message\":\"Guide not found in context: \",\"code\":\"NOT_FOUND\",\"detail\":{\"resource\":{\"kind\":\"guide\",\"id\":\"missing\"}}}");
      stub.setStatus(view, 404);
      EzClassifyContext context = new EzClassifyContext(stub.url(), "district", "1.0.0", null);
      context.access().rules();
      for (String guideId : new String[] {"no-such-guide", "", "no-such-guide", ""}) {
        GuideNotFoundException refused =
            assertThrows(GuideNotFoundException.class, () -> context.guide().view(guideId));
        assertEquals(404, refused.statusCode());
        assertEquals("guideId=" + guideId, stub.lastRequest().query());
      }
      assertEquals(4, stub.requestCount(view), "a refusal is never cached");
      context.access().rules();
      assertEquals(1, stub.requestCount(PINNED + "/access/rules"), "the cache stays in place");
    }
  }
}
