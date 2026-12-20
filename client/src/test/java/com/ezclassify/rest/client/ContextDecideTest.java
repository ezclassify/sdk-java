package com.ezclassify.rest.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ezclassify.rest.contract.ContextDocumentDecisionResult;
import com.ezclassify.rest.contract.GuideActor;
import com.ezclassify.rest.contract.GuideFindingDecision;
import com.ezclassify.rest.contract.GuideFindingDetermination;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Recording a decision on a guide finding: what the call sends, what it answers, and that it is a
 * request the client never serves from a cache and never sends twice.
 */
@SuppressWarnings("restriction")
class ContextDecideTest {
  private static final String TEXT = "LOW\nThe launch date is in the handbook.";
  private static final GuideActor ACTOR = new GuideActor("reviewer-1", "A. Reviewer");

  private static WireCorpus.Case accepted;
  private static WireCorpus.Case unknownFinding;

  private final ExecutorService handlers = Executors.newCachedThreadPool();
  private final CountDownLatch release = new CountDownLatch(1);
  private HttpServer server;

  @BeforeAll
  static void loadRecordings() throws Exception {
    accepted = WireCorpus.vendored().cases.get("ctx-document-decision.accepted");
    unknownFinding = WireCorpus.vendored().cases.get("ctx-document-decision.unknown-finding");
  }

  @AfterEach
  void stop() {
    release.countDown();
    if (server != null) server.stop(0);
    handlers.shutdownNow();
  }

  private static GuideFindingDetermination decision() {
    return new GuideFindingDetermination(
        "sha256:11fc3f825270c7b48c6129be0191fe7a9be731a818a2a1840239cd026952f5e7",
        GuideFindingDecision.ACCEPTED,
        "The handbook item covers this passage.",
        null);
  }

  private static ClientStubServer answering(WireCorpus.Case recorded) throws IOException {
    ClientStubServer stub =
        new ClientStubServer(
            Map.of(recorded.target(), recorded.responseBody().toString()),
            recorded.responseHeaders().get("x-ezclassify-resolved-version").getAsString());
    stub.setStatus(recorded.target(), recorded.status());
    return stub;
  }

  /** The Context the recorded exchange was made against, read from its path. */
  private static EzClassifyContext context(String url, WireCorpus.Case recorded) {
    String[] pieces = recorded.target().split("/");
    return new EzClassifyContext(url, pieces[3], pieces[4], null);
  }

  private static EzClassifyContext context(String url) {
    return new EzClassifyContext(url, "ez-record", "1.0.0", null);
  }

  @Test
  void theDecisionAndTheActorGoToTheDecisionRouteAndTheRecordComesBack() throws Exception {
    try (ClientStubServer stub = answering(accepted)) {
      ContextDocumentDecisionResult answer =
          context(stub.url(), accepted)
              .document()
              .decide(
                  TEXT,
                  decision(),
                  ACTOR,
                  DocumentOptions.builder().documentDate("2026-12-05").build());

      assertEquals("POST", stub.lastRequest().method());
      assertEquals(accepted.target(), stub.lastRequest().path());
      JsonObject sent = JsonParser.parseString(stub.lastRequest().body()).getAsJsonObject();
      assertEquals(
          java.util.Set.of("text", "actor", "determination", "documentDate"), sent.keySet());
      assertEquals(TEXT, sent.get("text").getAsString());
      assertEquals("2026-12-05", sent.get("documentDate").getAsString());
      assertEquals("reviewer-1", sent.getAsJsonObject("actor").get("id").getAsString());
      assertEquals("A. Reviewer", sent.getAsJsonObject("actor").get("name").getAsString());
      JsonObject sentDecision = sent.getAsJsonObject("determination");
      assertEquals("accepted", sentDecision.get("decision").getAsString());
      assertEquals(decision().findingId(), sentDecision.get("findingId").getAsString());
      assertEquals(decision().reason(), sentDecision.get("reason").getAsString());

      JsonObject recorded = accepted.responseBody().getAsJsonObject().getAsJsonObject("result");
      assertEquals(recorded.get("recorded").getAsBoolean(), answer.result().recorded());
      assertEquals(
          recorded.getAsJsonObject("record").get("decisionDigest").getAsString(),
          answer.result().record().decisionDigest());
      assertEquals(decision().findingId(), answer.result().record().findingId());
      assertEquals(GuideFindingDecision.ACCEPTED, answer.result().record().decision());
      assertEquals(ACTOR, answer.result().record().actor());
    }
  }

  @Test
  void aDecisionIsNeverServedFromTheCache() throws Exception {
    try (ClientStubServer stub = answering(accepted)) {
      EzClassifyContext ctx = context(stub.url(), accepted);
      ctx.document().decide(TEXT, decision(), ACTOR);
      ctx.document().decide(TEXT, decision(), ACTOR);

      assertEquals(2, stub.requestCount(accepted.target()));
    }
  }

  @Test
  void aFindingTheDocumentDoesNotHoldIsRefusedAsInvalidInputWithoutASecondRequest()
      throws Exception {
    try (ClientStubServer stub = answering(unknownFinding)) {
      InvalidInputException refused =
          assertThrows(
              InvalidInputException.class,
              () -> context(stub.url(), unknownFinding).document().decide(TEXT, decision(), ACTOR));

      assertEquals(400, refused.statusCode());
      assertEquals("INVALID_INPUT", refused.code());
      assertEquals("unknown-finding", refused.detail().reason());
      assertEquals(1, stub.requestCount(unknownFinding.target()));
    }
  }

  @Test
  void aTransportFailureIsReportedAndTheDecisionIsNotSentAgain() throws Exception {
    AtomicInteger arrivals = new AtomicInteger();
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.setExecutor(handlers);
    server.createContext(
        "/",
        exchange -> {
          arrivals.incrementAndGet();
          exchange.getRequestBody().readAllBytes();
          // The connection ends with no answer, after the request was read: the runtime may have
          // recorded the decision.
          exchange.close();
        });
    server.start();

    EzClassifyClientException failure =
        assertThrows(
            EzClassifyClientException.class,
            () -> context(url()).document().decide(TEXT, decision(), ACTOR));

    assertEquals(0, failure.statusCode());
    assertEquals(1, arrivals.get());
  }

  @Test
  void aDecisionTheServerNeverAnswersEndsAtTheDeadlineAfterOneRequest() throws Exception {
    AtomicInteger arrivals = new AtomicInteger();
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.setExecutor(handlers);
    server.createContext(
        "/",
        exchange -> {
          arrivals.incrementAndGet();
          holdUntilReleased(exchange);
        });
    server.start();
    EzClassifyContext ctx =
        new EzClassifyContext(
            url(),
            "ez-full",
            "1.0.0",
            null,
            EzClassifyContext.newHttpClient(),
            ContextCacheOptions.defaults(),
            new ResponseCache(),
            Duration.ofMillis(400));

    long started = System.nanoTime();
    EzClassifyClientException failure =
        assertThrows(
            EzClassifyClientException.class, () -> ctx.document().decide(TEXT, decision(), ACTOR));

    assertTrue(failure.getMessage().contains("timed out"), failure.getMessage());
    assertTrue(Duration.ofNanos(System.nanoTime() - started).compareTo(Duration.ofSeconds(3)) < 0);
    assertEquals(1, arrivals.get());
  }

  @Test
  void aCallThatCannotBeWellFormedIsRefusedBeforeAnythingIsSent() throws Exception {
    try (ClientStubServer stub = answering(accepted)) {
      EzClassifyContext ctx = context(stub.url());
      assertThrows(IllegalArgumentException.class, () -> ctx.document().decide(TEXT, null, ACTOR));
      assertThrows(
          IllegalArgumentException.class, () -> ctx.document().decide(TEXT, decision(), null));
      assertThrows(
          IllegalArgumentException.class,
          () -> ctx.document().decide(TEXT, decision(), ACTOR, null));
      assertThrows(
          IllegalArgumentException.class, () -> ctx.document().decide(null, decision(), ACTOR));
      assertThrows(
          InvalidInputException.class,
          () -> ctx.document().decide("bad \ud800 surrogate", decision(), ACTOR));
      assertEquals(0, stub.requestCount());
    }
  }

  @Test
  void inputsTheRuntimeJudgesReachTheWireAsGivenAndItsRefusalSurfaces() throws Exception {
    GuideActor oddActor = new GuideActor("   ", "A.\nReviewer");
    GuideFindingDetermination oddReason =
        new GuideFindingDetermination(
            decision().findingId(), GuideFindingDecision.ACCEPTED, "x\u0000y", null);
    String route = accepted.target();
    for (String detail :
        new String[] {"invalid-actor", "invalid-document-date", "invalid-reason"}) {
      try (ClientStubServer stub =
          new ClientStubServer(
              Map.of(
                  route,
                  "{\"message\":\"refused\",\"code\":\"INVALID_INPUT\",\"detail\":{\"reason\":\""
                      + detail
                      + "\"}}"),
              "1.0.0")) {
        stub.setStatus(route, 400);

        InvalidInputException refused =
            assertThrows(
                InvalidInputException.class,
                () ->
                    context(stub.url(), accepted)
                        .document()
                        .decide(
                            TEXT,
                            oddReason,
                            oddActor,
                            DocumentOptions.builder().documentDate("2026-02-30").build()));

        assertEquals(detail, refused.detail().reason());
        assertEquals(1, stub.requestCount(route));
        JsonObject sent = JsonParser.parseString(stub.lastRequest().body()).getAsJsonObject();
        assertEquals("   ", sent.getAsJsonObject("actor").get("id").getAsString());
        assertEquals("A.\nReviewer", sent.getAsJsonObject("actor").get("name").getAsString());
        assertEquals("2026-02-30", sent.get("documentDate").getAsString());
        assertEquals("x\u0000y", sent.getAsJsonObject("determination").get("reason").getAsString());
      }
    }
  }

  @Test
  void anAuditCarriesTheDocumentDateAndTheActorOnlyWhenGiven() throws Exception {
    try (ClientStubServer stub =
        new ClientStubServer(Map.of("/v1/ctx/ez-record/1.0.0/document/audit", "{}"), "1.0.0")) {
      EzClassifyContext ctx = context(stub.url());
      assertThrows(
          EzClassifyClientException.class,
          () ->
              ctx.document()
                  .audit(
                      TEXT,
                      DocumentOptions.builder().documentDate("2026-12-05").actor(ACTOR).build()));
      JsonObject sent = JsonParser.parseString(stub.lastRequest().body()).getAsJsonObject();
      assertEquals("2026-12-05", sent.get("documentDate").getAsString());
      assertEquals(ACTOR.id(), sent.getAsJsonObject("actor").get("id").getAsString());

      assertThrows(EzClassifyClientException.class, () -> ctx.document().audit(TEXT));
      sent = JsonParser.parseString(stub.lastRequest().body()).getAsJsonObject();
      assertEquals(java.util.Set.of("text"), sent.keySet());
    }
  }

  @Test
  void aDecisionTakesItsActorAsAnArgumentOnly() throws Exception {
    try (ClientStubServer stub = answering(accepted)) {
      EzClassifyContext ctx = context(stub.url(), accepted);
      assertThrows(
          IllegalArgumentException.class,
          () ->
              ctx.document()
                  .decide(TEXT, decision(), ACTOR, DocumentOptions.builder().actor(ACTOR).build()));
      assertEquals(0, stub.requestCount());
    }
  }

  private String url() {
    return "http://127.0.0.1:" + server.getAddress().getPort();
  }

  private void holdUntilReleased(HttpExchange exchange) throws IOException {
    try {
      release.await(20, TimeUnit.SECONDS);
    } catch (InterruptedException stopped) {
      Thread.currentThread().interrupt();
    } finally {
      exchange.close();
    }
  }
}
