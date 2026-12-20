package com.ezclassify.rest.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ezclassify.rest.contract.ContextDocumentDecisionResult;
import com.ezclassify.rest.contract.GuideActor;
import com.ezclassify.rest.contract.GuideCompiledResult;
import com.ezclassify.rest.contract.GuideDecisionRecord;
import com.ezclassify.rest.contract.GuideFindingDecision;
import com.ezclassify.rest.contract.GuideFindingDetermination;
import com.ezclassify.rest.contract.Health;
import com.ezclassify.rest.contract.ProcessResult;
import com.ezclassify.rest.contract.RecognitionStatus;
import com.ezclassify.rest.contract.RenderPreservation;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Live acceptance against a caller-provided licensed and content-configured REST deployment. */
@Tag("live")
class LiveServerSmokeTest {
  private static final String CONTEXT_ID = "cedar-valley-protection";

  /** A Context whose guide nominates a finding in {@link #GUIDE_TEXT}. */
  private static final String GUIDE_CONTEXT_ID = "capco-demo";

  private static final String GUIDE_TEXT = "A test is scheduled for 12 March.";

  private static EzClassifyClient liveClient() {
    String preset = firstNonBlank(env("EZC_SMOKE_URL"), System.getProperty("ezc.smoke.url"));
    assertNotNull(preset, "make smoke requires URL=<licensed-rest-deployment>");
    assertTrue(!preset.isBlank(), "live deployment URL must not be blank");
    String baseUrl = preset.replaceAll("/+$", "");
    RestClientCredentials credentials =
        new RestClientCredentials(env("EZC_SMOKE_ACCESS_TOKEN"), env("EZC_SMOKE_CONTEXT_TOKEN"));
    return new EzClassifyClient(baseUrl, credentials);
  }

  @Test
  void processAndHealthAgainstLiveV1Server() throws Exception {
    EzClassifyClient client = liveClient();
    // 1. /v1/health through the SDK's own ping(): proves the GET path and
    //    the engine-version contract.
    Health ping = client.ping();
    assertNotNull(ping.engineVersion(), "ping returned null engineVersion");
    assertTrue(
        ping.engineVersion().startsWith("1."),
        "expected a 1.x server, got " + ping.engineVersion());

    // 2. Context discovery and process prove the public Context-only routes
    //    and request/response shape end to end.
    assertTrue(
        client.listContexts().contains(smokeContextId()),
        "live server must expose the smoke Context");
    EzClassifyContext context = client.context(smokeContextId(), "latest");
    List<String> outputs = smokeOutputs();
    ProcessResult result =
        context
            .scheme()
            .process(smokeInput(), ProcessOptions.builder().outputs(outputs).build())
            .result();
    assertTrue(result.valid(), "process result should be valid; got " + result);
    assertEquals(
        smokeExpected(), result.rendered(), "input should normalize to the expected rendering");
    assertEquals(RecognitionStatus.COMPLETE, result.recognition().status());
    assertEquals(
        outputs,
        List.copyOf(result.renders().keySet()),
        "live server must return exactly the outputs the request named");
    assertTrue(
        result.renders().values().stream().allMatch(render -> render.assessment() != null),
        "every named render must carry its preservation assessment");
    // 3. The scheme resource reads answer the bare views the contract declares.
    ContextScheme scheme = context.scheme();
    assertTrue(!scheme.summary().id().isBlank(), "summary must name the scheme");
    assertTrue(!scheme.categories().isEmpty(), "a scheme declares categories");
    assertTrue(!scheme.formats().isEmpty(), "a scheme writes at least one format");
    assertNotNull(scheme.scopes());
    assertNotNull(scheme.labelPresets());
    EzClassifyClientException refusal =
        assertThrows(
            EzClassifyClientException.class,
            () ->
                context
                    .scheme()
                    .render(
                        result.assertions(),
                        RenderOptions.builder()
                            .outputFormat("authority_block")
                            .preservation(RenderPreservation.FULL)
                            .build()));
    assertEquals(400, refusal.statusCode());
    assertEquals("INVALID_INPUT", refusal.code());
  }

  @Test
  void decisionOnANominatedFindingAgainstLiveV1Server() {
    EzClassifyContext context =
        liveClient()
            .context(firstNonBlank(env("EZC_SMOKE_GUIDE_CONTEXT_ID"), GUIDE_CONTEXT_ID), "latest");
    String text = firstNonBlank(env("EZC_SMOKE_GUIDE_TEXT"), GUIDE_TEXT);
    GuideActor actor = new GuideActor("smoke-reviewer", "Smoke Reviewer");

    var nominations =
        context.document().audit(text).result().guideAssessment().evaluation().nominations();
    assertTrue(!nominations.isEmpty(), "the guide must nominate a finding in the smoke text");
    String findingId = nominations.get(0).findingId();

    ContextDocumentDecisionResult decided =
        context
            .document()
            .decide(
                text,
                new GuideFindingDetermination(findingId, GuideFindingDecision.ACCEPTED, null, null),
                actor);
    GuideDecisionRecord record = decided.result().record();
    assertEquals(findingId, record.findingId());
    assertEquals(actor, record.actor());
    assertEquals(GuideFindingDecision.ACCEPTED, record.decision());
    GuideCompiledResult determined =
        decided.result().report().guideAssessment().determinedRequiredWhole();
    assertNotNull(determined, "the decision must lead to a determined result");
    assertNotNull(determined.rendered());
    assertTrue(!determined.rendered().isBlank(), "the determined result must carry a marking");
    assertNotNull(determined.surfaces());

    InvalidInputException refusal =
        assertThrows(
            InvalidInputException.class,
            () ->
                context
                    .document()
                    .decide(
                        text,
                        new GuideFindingDetermination(
                            "sha256:" + "a".repeat(64), GuideFindingDecision.ACCEPTED, null, null),
                        actor));
    assertEquals(400, refusal.statusCode());
    assertEquals("INVALID_INPUT", refusal.code());
    assertEquals("unknown-finding", refusal.detail().reason());
  }

  private static String smokeContextId() {
    return firstNonBlank(env("EZC_SMOKE_CONTEXT_ID"), CONTEXT_ID);
  }

  private static String smokeInput() {
    return firstNonBlank(env("EZC_SMOKE_INPUT"), "confidential");
  }

  private static String smokeExpected() {
    return firstNonBlank(env("EZC_SMOKE_EXPECTED"), "CONFIDENTIAL");
  }

  /** Outputs the smoke Context declares; process writes into {@code renders} only these. */
  private static List<String> smokeOutputs() {
    return List.of(firstNonBlank(env("EZC_SMOKE_OUTPUTS"), "default,short").split(","));
  }

  private static String env(String name) {
    return System.getenv(name);
  }

  private static String firstNonBlank(String first, String second) {
    return first != null && !first.isBlank() ? first : second;
  }
}
