package com.ezclassify.rest.client;

import static org.junit.jupiter.api.Assertions.*;

import com.ezclassify.rest.contract.AccessDecision;
import com.ezclassify.rest.contract.AccessRequirementsDescription;
import com.ezclassify.rest.contract.AccessRuleDescription;
import com.ezclassify.rest.contract.AccessRuleResult;
import com.ezclassify.rest.contract.AggregateResult;
import com.ezclassify.rest.contract.Assertion;
import com.ezclassify.rest.contract.AssertionConfidence;
import com.ezclassify.rest.contract.ChangeAction;
import com.ezclassify.rest.contract.CheckCoverageResult;
import com.ezclassify.rest.contract.ConceptDescription;
import com.ezclassify.rest.contract.ConceptNoticeType;
import com.ezclassify.rest.contract.ConceptSuggestion;
import com.ezclassify.rest.contract.ConceptView;
import com.ezclassify.rest.contract.ContextCrosswalkDescriptor;
import com.ezclassify.rest.contract.ContextCrosswalkTranslationResult;
import com.ezclassify.rest.contract.ContextDocumentAuditResult;
import com.ezclassify.rest.contract.CrosswalkCompletedTranslationResult;
import com.ezclassify.rest.contract.DiffResult;
import com.ezclassify.rest.contract.DocumentAuditReport;
import com.ezclassify.rest.contract.DocumentOverallVerdict;
import com.ezclassify.rest.contract.DocumentResponseProfile;
import com.ezclassify.rest.contract.EvaluationResult;
import com.ezclassify.rest.contract.ExplanationTrace;
import com.ezclassify.rest.contract.GuideBreakdownEntry;
import com.ezclassify.rest.contract.GuideScanResult;
import com.ezclassify.rest.contract.GuideSelection;
import com.ezclassify.rest.contract.GuideStructuralView;
import com.ezclassify.rest.contract.MarkingDocument;
import com.ezclassify.rest.contract.MarkingInput;
import com.ezclassify.rest.contract.Notice;
import com.ezclassify.rest.contract.ProcessResult;
import com.ezclassify.rest.contract.ProcessingRole;
import com.ezclassify.rest.contract.RecognitionCorrectionReason;
import com.ezclassify.rest.contract.RecognitionStatus;
import com.ezclassify.rest.contract.RenderPreservation;
import com.ezclassify.rest.contract.ScanDocumentMarkings;
import com.ezclassify.rest.contract.ScanOutcome;
import com.ezclassify.rest.contract.ScanResult;
import com.ezclassify.rest.contract.ScanStatus;
import com.ezclassify.rest.contract.SchemeStructuralView;
import com.ezclassify.rest.contract.SuggestResult;
import com.ezclassify.rest.contract.Term;
import com.ezclassify.rest.contract.ValidateResult;
import com.ezclassify.rest.contract.ValidationError;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Tests for the context-bound client surface: {@link EzClassifyClient#connect} and the {@code
 * ctx.scheme()/guide()/access()/document()} sub-surfaces.
 *
 * <p>A JDK {@code com.sun.net.httpserver} stub records every request and returns canned JSON keyed
 * by the op-path suffix, always stamping the {@code X-EzClassify-Resolved-Version} header so the
 * wrapper can surface it.
 */
@SuppressWarnings("restriction")
class ContextRemoteTest {

  private static HttpServer mockServer;
  private static java.util.concurrent.ExecutorService mockExecutor;
  private static String baseUrl;

  // Recorded last request, for path/body assertions.
  static volatile String lastMethod;
  static volatile String lastPath;
  static volatile String lastRawPath;
  static volatile String lastQuery;
  static volatile String lastBody;
  static volatile String lastAuthorization;
  static volatile String lastContextToken;

  private static final String ASSESSMENT_OF_H =
      "\"assessment\":{\"emitted\":[{\"conceptId\":\"L_H\",\"categoryId\":\"level\",\"value\":\"A&B\"}],"
          + "\"omitted\":[],\"collapsed\":[],\"conflicts\":[],\"unrepresentable\":[]}";

  private static final String ASSESSMENT_OF_NOTHING =
      "\"assessment\":{\"emitted\":[],\"omitted\":[],\"collapsed\":[],\"conflicts\":[],\"unrepresentable\":[]}";

  /** A complete suggestion for the HIGH level, as suggest and process both answer it. */
  private static final String SUGGEST_HIGH =
      "{\"kind\":\"concept\",\"conceptId\":\"L_H\",\"categoryId\":\"level\",\"label\":\"H\",\"description\":\"The high level\","
          + "\"name\":\"High\",\"views\":{\"default\":\"H\"},\"group\":\"Level\",\"selected\":%s,\"order\":0}";

  private static final Map<String, String> ROUTES = new HashMap<>();

  static {
    ROUTES.put(
        "/scheme/process",
        "{\"assertions\":[{\"conceptId\":\"L_H\",\"categoryId\":\"level\",\"confidence\":\"certain\",\"source\":\"parse\",\"value\":\"A&B\"}],"
            + "\"valid\":true,\"inputWasValid\":false,\"errors\":[],\"warnings\":[],"
            + "\"appliedFixes\":[{\"kind\":\"recognition-case\",\"action\":\"reorder\",\"message\":\"Read `h` as `H` (case).\"}],"
            + "\"rendered\":\"H\","
            + ASSESSMENT_OF_H
            + ",\"recognition\":{\"status\":\"complete\",\"inputFormat\":\"marking/long\",\"role\":\"whole\",\"scope\":\"marking\",\"unmatched\":[],"
            + "\"corrections\":[{\"span\":{\"start\":0,\"end\":1},\"original\":\"h\",\"replacement\":\"H\",\"reason\":\"case\"}]},"
            + "\"notices\":[{\"conceptId\":\"ORG\",\"conceptName\":\"Organization Only\",\"type\":\"warning\",\"text\":\"controlled\",\"required\":true}],"
            + "\"proposedFixes\":[],"
            + "\"renders\":{\"marking/long\":{\"rendered\":\"H\","
            + ASSESSMENT_OF_H
            + "},\"marking/short\":{\"rendered\":\"(H)\",\"assessment\":{\"emitted\":[],\"omitted\":[],\"collapsed\":[],\"conflicts\":[],\"unrepresentable\":[]}}},"
            + "\"suggestionsFor\":{\"level\":{\"suggestions\":["
            + SUGGEST_HIGH.formatted("true")
            + "],\"warnings\":[]}}}");
    ROUTES.put(
        "/scheme/apply-preset",
        "{\"valid\":true,\"rendered\":\"H\",\"inputWasValid\":true,\"assertions\":[],\"errors\":[],\"warnings\":[],\"appliedFixes\":[],"
            + ASSESSMENT_OF_NOTHING
            + ",\"notices\":[]}");
    ROUTES.put(
        "/scheme/validate",
        "{\"valid\":false,\"rendered\":\"H\",\"inputWasValid\":false,\"assertions\":[],\"warnings\":[],\"appliedFixes\":[],"
            + ASSESSMENT_OF_NOTHING
            + ",\"recognition\":{\"status\":\"partial\",\"inputFormat\":\"marking/short\",\"role\":\"part\",\"scope\":\"marking\",\"unmatched\":[{\"span\":{\"start\":2,\"end\":6},\"text\":\"HGIH\"}]},"
            + "\"errors\":[{\"id\":\"e1\",\"kind\":\"unmatched-token\",\"message\":\"bad\",\"didYouMean\":[{\"categoryId\":\"level\",\"conceptId\":\"L_H\"}]}],\"notices\":[]}");
    ROUTES.put(
        "/scheme/explain",
        "{\"input\":\"HIGH\",\"schemeId\":\"s\",\"entries\":[{\"stage\":\"infer\",\"action\":\"add\",\"detail\":\"Added STAFF: HIGH requires it.\",\"conceptId\":\"STAFF\",\"ruleId\":\"high-needs-staff\",\"triggerConceptIds\":[\"L_H\"]}],"
            + "\"repairs\":[],\"validationErrors\":[],\"inferences\":[{\"ruleId\":\"high-needs-staff\",\"conceptId\":\"STAFF\",\"explanation\":\"HIGH requires STAFF.\"}],"
            + "\"finalAssertions\":[{\"categoryId\":\"level\",\"conceptId\":\"L_H\",\"confidence\":\"certain\",\"source\":\"parse\"}],\"rendered\":\"HIGH//STAFF\"}");
    ROUTES.put(
        "/scheme/suggest",
        "{\"suggestions\":["
            + SUGGEST_HIGH.formatted("false")
            + "],\"warnings\":[{\"kind\":\"deprecation\",\"message\":\"retired\",\"conceptId\":\"L_X\"}]}");
    ROUTES.put(
        "/scheme/suggest-for-categories",
        "{\"level\":{\"suggestions\":["
            + SUGGEST_HIGH.formatted("true")
            + "],\"warnings\":[]},\"audience\":{\"suggestions\":[],\"warnings\":[]}}");
    ROUTES.put(
        "/scheme/aggregate",
        "{\"valid\":true,\"rendered\":\"H\",\"assertions\":[],\"errors\":[],\"warnings\":[],"
            + "\"appliedFixes\":[],"
            + "\"notices\":[{\"conceptId\":\"ORG\",\"conceptName\":\"Organization Only\",\"type\":\"warning\",\"text\":\"controlled\",\"required\":true}]}");
    ROUTES.put(
        "/scheme/scan",
        "{\"results\":[{\"marking\":\"H\",\"span\":{\"start\":5,\"end\":6},\"defaultOutputFormat\":\"marking/short\",\"wrapped\":true,\"role\":\"part\",\"proposedFixes\":[],\"validation\":{\"valid\":true,\"rendered\":\"H\",\"inputWasValid\":true,\"assertions\":[],\"errors\":[],\"warnings\":[],\"appliedFixes\":[],"
            + ASSESSMENT_OF_NOTHING
            + ",\"recognition\":{\"status\":\"complete\",\"inputFormat\":\"marking/short\",\"role\":\"part\",\"scope\":\"marking\",\"unmatched\":[]},\"notices\":[]}}],\"unread\":[],\"unmarked\":[{\"start\":0,\"end\":4}],\"limits\":{\"status\":\"complete\",\"regionsFound\":1}}");
    ROUTES.put(
        "/scheme/render",
        "{\"rendered\":\"LEVEL-HIGH\",\"assessment\":{\"emitted\":[{\"conceptId\":\"L_H\",\"categoryId\":\"level\",\"value\":\"A&B\"}],\"omitted\":[],\"collapsed\":[],\"conflicts\":[],\"unrepresentable\":[]}}");
    ROUTES.put(
        "/scheme/check-coverage",
        "{\"covered\":false,\"missing\":[],\"missingLabels\":[\"LEVEL-HIGH\"],\"excess\":[],\"excessLabels\":[],\"rendered\":\"LEVEL-HIGH\"}");
    ROUTES.put(
        "/scheme/describe-concept",
        "{\"conceptId\":\"L_H\",\"categoryId\":\"level\",\"name\":\"High\",\"marking\":\"(TEAM)\",\"viewsMarking\":\"(OPEN)\",\"membersMarking\":\"(STAFF)\",\"lines\":[\"High\"],\"definition\":\"the high level\"}");
    ROUTES.put(
        "/scheme/diff",
        "{\"added\":[{\"conceptId\":\"A\",\"categoryId\":\"c\",\"confidence\":\"certain\",\"source\":\"parse\"}],\"removed\":[],\"common\":[]}");
    ROUTES.put(
        "/scheme/notices",
        "[{\"conceptId\":\"ORG\",\"conceptName\":\"Organization Only\",\"type\":\"warning\",\"text\":\"controlled\",\"required\":true}]");
    ROUTES.put(
        "/scheme/view",
        "{\"id\":\"s\",\"name\":\"Scheme\",\"description\":\"d\",\"marking\":\"H\",\"categories\":[{\"id\":\"level\",\"label\":\"Level\",\"items\":[{\"id\":\"H\",\"name\":\"High\","
            + "\"views\":{\"default\":\"H\"},\"aliases\":[],\"categories\":[\"level\"],\"parents\":[],\"position\":2}]}],"
            + "\"uncategorized\":[]}");
    ROUTES.put(
        "/scheme/concepts",
        "[{\"id\":\"L_H\",\"name\":\"High\",\"views\":{\"default\":\"H\"},\"categories\":[\"level\"],\"parents\":[],\"position\":2,\"aliases\":[],\"citation\":\"Source register, row 42\"},"
            + "{\"id\":\"L_L\",\"name\":\"Low\",\"views\":{\"default\":\"L\"},\"categories\":[\"level\"],\"parents\":[],\"position\":1,\"aliases\":[]}]");
    ROUTES.put(
        "/guide/scan",
        "[{\"name\":\"Rule 1\",\"outcome\":{\"rendered\":\"H\"},\"rule\":{\"artifact\":{\"kind\":\"guide\",\"id\":\"g1\",\"version\":\"1.0.0\",\"digest\":\"sha256:g\"},\"ruleId\":\"r1\",\"ruleDigest\":\"sha256:r1\"},\"matchedKeywords\":[\"budget\"],\"spans\":[{\"span\":{\"start\":0,\"end\":6},\"label\":\"budget\"}],\"guideId\":\"g1\"}]");
    ROUTES.put(
        "/guide/evaluate",
        "{\"selectedRules\":[{\"name\":\"Rule 1\",\"outcome\":{\"rendered\":\"H\"},\"rule\":{\"artifact\":{\"kind\":\"guide\",\"id\":\"g1\",\"version\":\"1.0.0\",\"digest\":\"sha256:g\"},\"ruleId\":\"r1\",\"ruleDigest\":\"sha256:r1\"}}],\"activeComputedRules\":[],\"breakdown\":[{\"rule\":{\"artifact\":{\"kind\":\"guide\",\"id\":\"g1\",\"version\":\"1.0.0\",\"digest\":\"sha256:g\"},\"ruleId\":\"r1\",\"ruleDigest\":\"sha256:r1\"},\"outcome\":{\"rendered\":\"H\"},\"isComputed\":false,\"wasOverridden\":true,\"overriddenBy\":{\"artifact\":{\"kind\":\"guide\",\"id\":\"g1\",\"version\":\"1.0.0\",\"digest\":\"sha256:g\"},\"ruleId\":\"r2\",\"ruleDigest\":\"sha256:r2\"}}],\"contributingBreakdown\":[{\"rule\":{\"artifact\":{\"kind\":\"guide\",\"id\":\"g1\",\"version\":\"1.0.0\",\"digest\":\"sha256:g\"},\"ruleId\":\"r1\",\"ruleDigest\":\"sha256:r1\"},\"outcome\":{\"rendered\":\"H\"},\"isComputed\":true,\"wasOverridden\":false}],\"targets\":[{\"scheme\":{\"kind\":\"scheme\",\"id\":\"s\",\"version\":\"1.0.0\",\"digest\":\"sha256:s\"},\"rendered\":\"H\",\"effectiveMarkings\":[\"H\"],\"explanations\":[]}]}");
    ROUTES.put(
        "/guide/view",
        "{\"id\":\"g1\",\"name\":\"Guide\",\"description\":\"\",\"marking\":\"H\",\"categories\":[],\"uncategorized\":[{\"name\":\"Rule 1\",\"outcomeText\":\"marks H\",\"isComputed\":false,\"matcherLabels\":[],\"dependsOn\":[],\"overrides\":[],\"rule\":{\"artifact\":{\"kind\":\"guide\",\"id\":\"g1\",\"version\":\"1.0.0\",\"digest\":\"sha256:g\"},\"ruleId\":\"r1\",\"ruleDigest\":\"sha256:r1\"}}]}");
    ROUTES.put(
        "/access/check",
        "{\"granted\":true,\"rules\":[{\"outcome\":\"granted\",\"reason\":\"clearance matched\",\"name\":\"Clr\",\"rule\":{\"artifact\":{\"kind\":\"access\",\"id\":\"ap\",\"version\":\"1.0.0\",\"digest\":\"sha256:access\"},\"ruleId\":\"r1\",\"ruleDigest\":\"sha256:r1\"}}],\"warnings\":[]}");
    ROUTES.put(
        "/access/describe-requirements",
        "{\"marking\":\"RED//ORG\",\"assertions\":[],\"access\":{\"kind\":\"access\",\"id\":\"ap\",\"version\":\"1.0.0\",\"digest\":\"sha256:access\"},\"scheme\":{\"kind\":\"scheme\",\"id\":\"s\",\"version\":\"1.0.0\",\"digest\":\"sha256:scheme\"},\"appliedRules\":[{\"artifact\":{\"kind\":\"access\",\"id\":\"ap\",\"version\":\"1.0.0\",\"digest\":\"sha256:access\"},\"ruleId\":\"r1\",\"ruleDigest\":\"sha256:r1\",\"source\":null}],\"rules\":[],\"combinedAttributesNeeded\":[\"membership\"]}");
    ROUTES.put(
        "/access/rules",
        "{\"rules\":[{\"rule\":{\"artifact\":{\"kind\":\"access\",\"id\":\"ap\",\"version\":\"1.0.0\",\"digest\":\"sha256:access\"},\"ruleId\":\"r1\",\"ruleDigest\":\"sha256:r1\"},\"access\":{\"kind\":\"access\",\"id\":\"ap\",\"version\":\"1.0.0\",\"digest\":\"sha256:access\"},\"scheme\":{\"kind\":\"scheme\",\"id\":\"s\",\"version\":\"1.0.0\",\"digest\":\"sha256:scheme\"},\"name\":\"ORG\",\"description\":\"Org members only\",\"attributesNeeded\":[\"membership\"],\"dependsOn\":[],\"overrides\":[]}]}");
    ROUTES.put(
        "/crosswalk/describe",
        "{\"crosswalks\":[{\"id\":\"a-to-b\",\"version\":\"1.0.0\",\"name\":\"A to B\",\"source\":\"a\",\"target\":\"b\",\"mappings\":[{\"id\":\"open\",\"source\":\"Level: Open\",\"targets\":[\"Level: Green\"],\"disposition\":\"carry\",\"reason\":\"Equivalent.\"}],\"selections\":[{\"id\":\"shared\",\"strategy\":\"first-match\",\"candidates\":[{\"id\":\"otherwise\",\"disposition\":\"review\",\"trigger\":\"Otherwise\",\"reason\":\"Needs a reviewer.\"}]}]}]}");
    ROUTES.put(
        "/crosswalk/translate",
        "{\"crosswalk\":{\"kind\":\"crosswalk\",\"id\":\"state-to-district\",\"version\":\"1.0.0\",\"digest\":\"sha256:crosswalk\"},\"sourceScheme\":{\"kind\":\"scheme\",\"id\":\"state\",\"version\":\"1.0.0\",\"digest\":\"sha256:state\"},\"targetScheme\":{\"kind\":\"scheme\",\"id\":\"district\",\"version\":\"1.0.0\",\"digest\":\"sha256:district\"},\"source\":{\"valid\":true,\"inputWasValid\":true,\"rendered\":\"H\",\"assertions\":[],\"errors\":[],\"warnings\":[],\"appliedFixes\":[],\"assessment\":{\"emitted\":[],\"omitted\":[],\"collapsed\":[],\"conflicts\":[],\"unrepresentable\":[]},\"notices\":[]},\"outcomes\":[],\"selections\":[],\"target\":{\"valid\":true,\"inputWasValid\":false,\"rendered\":\"D-H\",\"assertions\":[],\"errors\":[],\"warnings\":[],\"appliedFixes\":[],\"assessment\":{\"emitted\":[],\"omitted\":[],\"collapsed\":[],\"conflicts\":[],\"unrepresentable\":[]},\"notices\":[]},\"status\":\"complete\"}");
    ROUTES.put("/document/audit", documentAuditJson());
  }

  @BeforeAll
  static void startMockServer() throws IOException {
    mockServer = HttpServer.create(new InetSocketAddress(0), 0);
    mockExecutor = Executors.newFixedThreadPool(4);
    mockServer.setExecutor(mockExecutor);
    mockServer.createContext("/", new DispatchHandler());
    mockServer.start();
    baseUrl = "http://localhost:" + mockServer.getAddress().getPort();
  }

  @AfterAll
  static void stopMockServer() {
    mockServer.stop(0);
    mockExecutor.shutdown();
  }

  private EzClassifyContext connect() {
    return EzClassifyClient.connect(baseUrl, "acme-ctx", "1.0.0");
  }

  @Test
  void factsSuggestionsSendOnlyAssertionsAndKeepExplicitFalse() {
    var fact =
        new Assertion(
            "L_H", "level", AssertionConfidence.CERTAIN, "user", null, null, null, null, null);
    connect()
        .scheme()
        .suggest(
            List.of(fact),
            FactsSuggestOptions.builder()
                .outputFormat("marking/long")
                .scope("marking")
                .filter("high")
                .includeGated(false)
                .build());
    var body = JsonParser.parseString(lastBody).getAsJsonObject();
    assertFalse(body.has("marking"));
    assertFalse(body.has("inputFormat"));
    assertEquals(ContextJson.assertionArray(List.of(fact)), body.getAsJsonArray("assertions"));
    assertEquals("marking/long", body.get("outputFormat").getAsString());
    assertEquals("marking", body.get("scope").getAsString());
    assertEquals("high", body.get("filter").getAsString());
    assertFalse(body.get("includeGated").getAsBoolean());
    assertEquals(
        java.util.Set.of("assertions", "outputFormat", "scope", "filter", "includeGated"),
        body.keySet());
  }

  @Test
  void textSuggestionsKeepExplicitFalseWithoutFactsAndScanSendsOnlyDeclaredFields() {
    connect().scheme().suggest("H", SuggestOptions.builder().includeGated(false).build());
    var suggestions = JsonParser.parseString(lastBody).getAsJsonObject();
    assertEquals(java.util.Set.of("marking", "includeGated"), suggestions.keySet());
    assertEquals("H", suggestions.get("marking").getAsString());
    assertFalse(suggestions.get("includeGated").getAsBoolean());
    connect()
        .scheme()
        .scan("doc H", ScanOptions.builder().inputFormat("banner").outputFormat("portion").build());
    var scan = JsonParser.parseString(lastBody).getAsJsonObject();
    assertEquals(java.util.Set.of("text", "inputFormat", "outputFormat"), scan.keySet());
    assertEquals("doc H", scan.get("text").getAsString());
  }

  @Test
  void scanSendsTheMarkingsTheDocumentCarriesOutsideTheText() {
    connect()
        .scheme()
        .scan(
            "doc H",
            ScanOptions.builder()
                .document(new ScanDocumentMarkings(new MarkingInput("H", null), List.of("A", "B")))
                .build());
    JsonObject document =
        JsonParser.parseString(lastBody).getAsJsonObject().getAsJsonObject("document");
    assertEquals("H", document.getAsJsonObject("whole").get("marking").getAsString());
    assertEquals(List.of("A", "B"), ContextJson.stringList(document.getAsJsonArray("parts")));

    // A document with only part markings outside the text sends no whole.
    connect()
        .scheme()
        .scan(
            "doc H",
            ScanOptions.builder().document(new ScanDocumentMarkings(null, List.of("A"))).build());
    document = JsonParser.parseString(lastBody).getAsJsonObject().getAsJsonObject("document");
    assertEquals(java.util.Set.of("parts"), document.keySet());
  }

  @Test
  void everyCannedMarkingAnswerIsOneTheContractAllows() {
    OpenApiSchemas spec = OpenApiSchemas.load();
    List<String> failures = new ArrayList<>();
    for (String route : new TreeSet<>(ROUTES.keySet())) {
      if (!route.startsWith("/scheme/") && !route.startsWith("/crosswalk/")) continue;
      for (String error :
          spec.validateContextResponse(route.substring(1), JsonParser.parseString(served(route)))) {
        failures.add(route + " " + error);
      }
    }
    assertTrue(failures.isEmpty(), String.join("\n", failures));
  }

  @Test
  void theResponseGateRefusesAnUndeclaredMemberAndAMissingRequiredOne() {
    // Canned fixtures must contain only declared members and include every required member.
    OpenApiSchemas spec = OpenApiSchemas.load();
    String validate = served("/scheme/validate");
    List<String> undeclared =
        spec.validateContextResponse(
            "scheme/validate",
            JsonParser.parseString(
                validate.replace("\"valid\":", "\"undeclaredFixtureMember\":{},\"valid\":")));
    assertTrue(
        undeclared.stream().anyMatch(e -> e.contains("'undeclaredFixtureMember'")),
        undeclared.toString());
    List<String> missing =
        spec.validateContextResponse(
            "scheme/validate",
            JsonParser.parseString(validate.replace("\"inputWasValid\":false,", "")));
    assertTrue(missing.stream().anyMatch(e -> e.contains("'inputWasValid'")), missing.toString());
  }

  @Test
  void connectToLatestSurfacesResolvedVersion() {
    EzClassifyContext ctx = EzClassifyClient.connect(baseUrl, "acme-ctx", "latest");
    assertEquals("latest", ctx.version());
    ctx.scheme().process("H");
    assertEquals("/v1/ctx/acme-ctx/latest/scheme/process", lastPath);
    assertEquals("9.9.9", ctx.resolvedVersion());
  }

  @Test
  void aContextTokenCanSupplyTheVersionSoPathsCarryNone() {
    EzClassifyContext ctx =
        EzClassifyClient.connect(
            baseUrl, "acme-ctx", null, new RestClientCredentials(null, "signed-context"));
    // The version-less URL lists a Context's versions, so only the description asks for latest.
    assertEquals("/v1/ctx/acme-ctx/latest", lastPath);
    assertNull(ctx.version());
    ctx.scheme().process("H");
    assertEquals("/v1/ctx/acme-ctx/scheme/process", lastPath);
    assertEquals("signed-context", lastContextToken);
    assertEquals("9.9.9", ctx.resolvedVersion());
  }

  @Test
  void anOmittedVersionLetsTheServerChooseWithoutAContextToken() {
    EzClassifyContext ctx = EzClassifyClient.connect(baseUrl, "acme-ctx");
    // The runtime answers latest with the newest published version, the same as no segment.
    assertEquals("GET", lastMethod);
    assertEquals("/v1/ctx/acme-ctx/latest", lastPath);
    assertNull(lastContextToken);
    assertNull(ctx.version());
    ctx.scheme().process("H");
    assertEquals("/v1/ctx/acme-ctx/scheme/process", lastPath);
    assertEquals("9.9.9", ctx.resolvedVersion());

    new EzClassifyClient(baseUrl).context("acme-ctx").scheme().validate("H");
    assertEquals("/v1/ctx/acme-ctx/scheme/validate", lastPath);
  }

  @Test
  void literalNullVersionsCompileAndKeepServerChosenBindings() {
    try (EzClassifyClient client = new EzClassifyClient(baseUrl)) {
      EzClassifyContext context = client.context("acme-ctx", null);
      assertNull(context.version());
      context.scheme().process("H");
      assertEquals("/v1/ctx/acme-ctx/scheme/process", lastPath);

      EzClassifyContext withOptions =
          client.context("acme-ctx", null, new ContextCacheOptions(true));
      assertNull(withOptions.version());
      withOptions.scheme().process("H");
      assertEquals("/v1/ctx/acme-ctx/scheme/process", lastPath);
    }

    EzClassifyContext connected = EzClassifyClient.connect(baseUrl, "acme-ctx", null);
    assertNull(connected.version());
    assertEquals("/v1/ctx/acme-ctx/latest", lastPath);

    EzClassifyContext withoutCredentials =
        EzClassifyClient.connect(baseUrl, "acme-ctx", null, null);
    assertNull(withoutCredentials.version());
    assertNull(lastContextToken);

    var credentials = new RestClientCredentials(null, "signed-context");
    EzClassifyContext withCredentials =
        EzClassifyClient.connect(baseUrl, "acme-ctx", null, credentials);
    assertNull(withCredentials.version());
    assertEquals("signed-context", lastContextToken);

    EzClassifyContext withBoth =
        EzClassifyClient.connect(
            baseUrl, "acme-ctx", null, credentials, new ContextCacheOptions(true));
    assertNull(withBoth.version());
    withBoth.scheme().process("H");
    assertEquals("/v1/ctx/acme-ctx/scheme/process", lastPath);
    assertEquals("signed-context", lastContextToken);
  }

  @Test
  void aNullOrBlankVersionIsTheSameAsOmittingIt() {
    for (String version : java.util.Arrays.asList(null, "", " ")) {
      EzClassifyContext ctx = EzClassifyClient.connect(baseUrl, "acme-ctx", version);
      assertNull(ctx.version(), String.valueOf(version));
      ctx.scheme().process("H");
      assertEquals("/v1/ctx/acme-ctx/scheme/process", lastPath, String.valueOf(version));
    }
  }

  @Test
  void connectResolvesViaDescribeEndpoint() {
    EzClassifyContext ctx = EzClassifyClient.connect(baseUrl, "acme-ctx", "1.0.0");
    // connect() calls resolve() -> GET /v1/ctx/acme-ctx/1.0.0
    assertEquals("GET", lastMethod);
    assertEquals("/v1/ctx/acme-ctx/1.0.0", lastPath);
    assertEquals("9.9.9", ctx.resolvedVersion());
  }

  @Test
  void credentialsKeepCallerIdentityAndContextAuthorizationIndependent() {
    RestClientCredentials credentials =
        new RestClientCredentials("caller-access", "signed-context");
    EzClassifyClient client = new EzClassifyClient(baseUrl, credentials);

    client.context("acme-ctx", "1.0.0").resolve();
    assertEquals("Bearer caller-access", lastAuthorization);
    assertEquals("signed-context", lastContextToken);

    client.ping();
    assertEquals("Bearer caller-access", lastAuthorization);
    assertNull(lastContextToken);
  }

  @Test
  void connectEncodesSpecialCharsInPath() {
    EzClassifyClient.connect(baseUrl, "tenant a/marking", "1.0.0+gov");
    assertEquals("/v1/ctx/tenant%20a%2Fmarking/1.0.0%2Bgov", lastRawPath);
  }

  @Test
  void schemeProcess() {
    ProcessResult r =
        connect()
            .scheme()
            .process(
                "h",
                ProcessOptions.builder()
                    .outputs(List.of("marking/long", "marking/short"))
                    .suggestFor(List.of("level"))
                    .build())
            .result();
    assertTrue(r.valid());
    assertFalse(r.inputWasValid());
    assertEquals("H", r.rendered());
    assertEquals(1, r.assertions().size());
    assertEquals("A&B", r.assessment().emitted().get(0).value());
    assertEquals(ChangeAction.REORDER, r.appliedFixes().get(0).action());
    // For a scheme that declares surfaces, recognition reports the view the text was read as, by
    // its output address, and the role that view states.
    assertEquals("marking/long", r.recognition().inputFormat());
    assertEquals(ProcessingRole.WHOLE, r.recognition().role());
    assertEquals(RecognitionStatus.COMPLETE, r.recognition().status());
    assertEquals(RecognitionCorrectionReason.CASE, r.recognition().corrections().get(0).reason());
    assertEquals(List.of("marking/long", "marking/short"), List.copyOf(r.renders().keySet()));
    assertEquals("(H)", r.renders().get("marking/short").rendered());
    assertEquals("A&B", r.renders().get("marking/long").assessment().emitted().get(0).value());
    SuggestResult level = r.suggestionsFor().get("level");
    assertEquals("L_H", ((ConceptSuggestion) level.suggestions().get(0)).conceptId());
    assertTrue(((ConceptSuggestion) level.suggestions().get(0)).selected());
    // The process result carries the notices for its own assertions, so a caller that needs them
    // does not follow up with the standalone notices call.
    assertEquals(1, r.notices().size());
    assertEquals("ORG", r.notices().get(0).conceptId());
    assertTrue(r.notices().get(0).required());
    assertEquals("/v1/ctx/acme-ctx/1.0.0/scheme/process", lastPath);
    assertEquals(
        JsonParser.parseString(
            "{\"marking\":\"h\",\"outputs\":[\"marking/long\",\"marking/short\"],"
                + "\"suggestFor\":[\"level\"]}"),
        JsonParser.parseString(lastBody));
  }

  @Test
  void schemeProcessSendsOutputsAndSuggestForOnlyWhenNamed() {
    connect().scheme().process("H");
    assertEquals(JsonParser.parseString("{\"marking\":\"H\"}"), JsonParser.parseString(lastBody));

    // An empty list is a choice the caller made, so it reaches the server as one.
    connect()
        .scheme()
        .process("H", ProcessOptions.builder().outputs(List.of()).suggestFor(List.of()).build());
    assertEquals(
        JsonParser.parseString("{\"marking\":\"H\",\"outputs\":[],\"suggestFor\":[]}"),
        JsonParser.parseString(lastBody));
  }

  @Test
  void schemeProcessSendsTypedTextAndChosenFactsTogether() {
    Assertion chosen =
        new Assertion(
            "L_H", "level", AssertionConfidence.CERTAIN, "user", null, null, null, null, null);
    connect()
        .scheme()
        .process(
            "h//",
            ProcessOptions.builder()
                .inputFormat("marking/long")
                .outputFormat("marking/short")
                .scope("marking")
                .assertions(List.of(chosen))
                .build());
    assertEquals(
        JsonParser.parseString(
            "{\"marking\":\"h//\",\"inputFormat\":\"marking/long\","
                + "\"outputFormat\":\"marking/short\",\"scope\":\"marking\","
                + "\"assertions\":[{\"categoryId\":\"level\",\"conceptId\":\"L_H\","
                + "\"confidence\":\"certain\",\"source\":\"user\"}]}"),
        JsonParser.parseString(lastBody));
  }

  @Test
  void schemeProcessSendsTheRoleAndContainingWhole() {
    MarkingDocument part = new MarkingDocument(new MarkingInput("H//A", null), null);
    connect()
        .scheme()
        .process("H", ProcessOptions.builder().role(ProcessingRole.PART).document(part).build());
    assertEquals(
        JsonParser.parseString(
            "{\"marking\":\"H\",\"role\":\"part\",\"document\":{\"whole\":{\"marking\":\"H//A\"}}}"),
        JsonParser.parseString(lastBody));

    ProcessingRole whole = ProcessingRole.WHOLE;
    connect().scheme().process("H", ProcessOptions.builder().role(whole).build());
    assertEquals(
        JsonParser.parseString("{\"marking\":\"H\",\"role\":\"whole\"}"),
        JsonParser.parseString(lastBody));
  }

  @Test
  void schemeProcessSendsWholeAssertionsWithWholeText() {
    Assertion carried =
        new Assertion(
            "HIGH", "level", AssertionConfidence.CERTAIN, "parse", null, null, "H", null, null);
    MarkingDocument part = new MarkingDocument(new MarkingInput("H//A", List.of(carried)), null);
    connect()
        .scheme()
        .process("H", ProcessOptions.builder().role(ProcessingRole.PART).document(part).build());
    assertEquals(
        JsonParser.parseString(
            "{\"marking\":\"H\",\"role\":\"part\",\"document\":{\"whole\":{\"marking\":\"H//A\","
                + "\"assertions\":[{\"categoryId\":\"level\",\"conceptId\":\"HIGH\","
                + "\"confidence\":\"certain\",\"source\":\"parse\",\"value\":\"H\"}]}}}"),
        JsonParser.parseString(lastBody));
  }

  @Test
  void schemeProcessSendsPartsAndOmitsThemWhenNull() {
    connect()
        .scheme()
        .process(
            "H//A",
            ProcessOptions.builder().document(new MarkingDocument(null, List.of("H//B"))).build());
    assertEquals(
        JsonParser.parseString("{\"marking\":\"H//A\",\"document\":{\"parts\":[\"H//B\"]}}"),
        JsonParser.parseString(lastBody));

    connect().scheme().process("H//A", ProcessOptions.builder().build());
    assertEquals(
        JsonParser.parseString("{\"marking\":\"H//A\"}"), JsonParser.parseString(lastBody));
  }

  @Test
  void schemeValidate() {
    ValidateResult r = connect().scheme().validate("H HGIH").result();
    assertFalse(r.valid());
    assertFalse(r.inputWasValid());
    assertEquals("marking/short", r.recognition().inputFormat());
    assertEquals(ProcessingRole.PART, r.recognition().role());
    assertEquals("HGIH", r.recognition().unmatched().get(0).text());
    List<ValidationError> errs = r.errors();
    assertEquals(1, errs.size());
    assertEquals("unmatched-token", errs.get(0).kind());
    // The ids an unread token may have been meant as reach a caller as data, apart from the
    // words in the message. Only their presence means anything: an error without them says
    // nothing about whether the token was stray text.
    assertEquals("L_H", errs.get(0).didYouMean().get(0).conceptId());
    assertEquals("/v1/ctx/acme-ctx/1.0.0/scheme/validate", lastPath);
    assertEquals(
        JsonParser.parseString("{\"marking\":\"H HGIH\"}"), JsonParser.parseString(lastBody));
  }

  @Test
  void schemeValidateSendsFactsWithNoInputBesideThem() {
    Assertion stated =
        new Assertion(
            "L_H", "level", AssertionConfidence.CERTAIN, "user", null, null, null, null, null);
    ProcessingRole whole = ProcessingRole.WHOLE;
    connect()
        .scheme()
        .validate(
            List.of(stated),
            FactsValidateOptions.builder()
                .outputFormat("marking/long")
                .scope("marking")
                .role(whole)
                .document(new MarkingDocument(null, List.of("(H)")))
                .build());
    assertEquals(
        JsonParser.parseString(
            "{\"assertions\":[{\"categoryId\":\"level\",\"conceptId\":\"L_H\","
                + "\"confidence\":\"certain\",\"source\":\"user\"}],"
                + "\"outputFormat\":\"marking/long\",\"scope\":\"marking\","
                + "\"role\":\"whole\",\"document\":{\"parts\":[\"(H)\"]}}"),
        JsonParser.parseString(lastBody));

    connect().scheme().validate(List.of(stated));
    assertFalse(JsonParser.parseString(lastBody).getAsJsonObject().has("marking"));
  }

  @Test
  void schemeValidateSendsContextAndPartsAndOmitsThemWhenNull() {
    ProcessingRole part = ProcessingRole.PART;
    connect()
        .scheme()
        .validate(
            "H//A",
            ValidateOptions.builder()
                .inputFormat("short")
                .role(part)
                .document(new MarkingDocument(null, List.of("H//B")))
                .build());
    assertEquals(
        JsonParser.parseString(
            "{\"marking\":\"H//A\",\"inputFormat\":\"short\","
                + "\"role\":\"part\",\"document\":{\"parts\":[\"H//B\"]}}"),
        JsonParser.parseString(lastBody));

    connect().scheme().validate("H//A", ValidateOptions.builder().build());
    assertEquals(
        JsonParser.parseString("{\"marking\":\"H//A\"}"), JsonParser.parseString(lastBody));
  }

  @Test
  void schemeExplainPostsToItsOwnRouteAndAnswersWithTheTrace() {
    ExplanationTrace trace = connect().scheme().explain("HIGH").result();
    assertEquals("/v1/ctx/acme-ctx/1.0.0/scheme/explain", lastPath);
    assertEquals("HIGH//STAFF", trace.rendered());
    assertEquals("infer", trace.entries().get(0).stage());
    assertEquals(List.of("L_H"), trace.entries().get(0).triggerConceptIds());
    assertEquals("HIGH requires STAFF.", trace.inferences().get(0).explanation());
    assertEquals("L_H", trace.finalAssertions().get(0).conceptId());

    ProcessingRole whole = ProcessingRole.WHOLE;
    connect()
        .scheme()
        .explain(
            "HIGH",
            ExplainOptions.builder()
                .inputFormat("long")
                .outputFormat("marking/long")
                .scope("marking")
                .assertions(List.of())
                .role(whole)
                .document(new MarkingDocument(null, List.of("(H)")))
                .build());
    assertEquals(
        JsonParser.parseString(
            "{\"marking\":\"HIGH\",\"inputFormat\":\"long\",\"outputFormat\":\"marking/long\","
                + "\"scope\":\"marking\",\"assertions\":[],"
                + "\"role\":\"whole\",\"document\":{\"parts\":[\"(H)\"]}}"),
        JsonParser.parseString(lastBody));
  }

  @Test
  void schemeSuggest() {
    SuggestResult s = connect().scheme().suggest("L").result();
    assertEquals(1, s.suggestions().size());
    assertEquals("L_H", ((ConceptSuggestion) s.suggestions().get(0)).conceptId());
    assertEquals(1, s.warnings().size());
    assertEquals("L_X", s.warnings().get(0).conceptId());
    assertEquals("/v1/ctx/acme-ctx/1.0.0/scheme/suggest", lastPath);
  }

  @Test
  void schemeSuggestForCategories() {
    Map<String, SuggestResult> byCategory =
        connect().scheme().suggestForCategories(List.of(), List.of("level", "audience")).result();
    assertEquals(List.of("level", "audience"), List.copyOf(byCategory.keySet()));
    assertEquals(
        "L_H", ((ConceptSuggestion) byCategory.get("level").suggestions().get(0)).conceptId());
    assertTrue(byCategory.get("audience").suggestions().isEmpty());
    assertEquals("/v1/ctx/acme-ctx/1.0.0/scheme/suggest-for-categories", lastPath);
    assertEquals(
        JsonParser.parseString("{\"assertions\":[],\"categoryIds\":[\"level\",\"audience\"]}"),
        JsonParser.parseString(lastBody));
  }

  @Test
  void schemeSuggestForCategoriesRefusesAnAnswerMissingARequestedCategory() {
    EzClassifyClientException failure =
        assertThrows(
            EzClassifyClientException.class,
            () -> connect().scheme().suggestForCategories(List.of(), List.of("level", "origin")));
    assertTrue(failure.getMessage().contains("origin"), failure.getMessage());
  }

  @Test
  void schemeAggregate() {
    AggregateResult a = connect().scheme().aggregate(List.of("L", "H")).result();
    assertEquals("H", a.rendered());
    assertEquals(1, a.notices().size());
    assertEquals(ConceptNoticeType.WARNING, a.notices().get(0).type());
    assertEquals("/v1/ctx/acme-ctx/1.0.0/scheme/aggregate", lastPath);
    assertTrue(lastBody.contains("\"markings\""));
  }

  @Test
  void schemeAggregateAssertionsSendsAssertionSets() {
    Assertion high =
        new Assertion(
            "L_H", "level", AssertionConfidence.CERTAIN, "parse", null, null, null, null, null);
    Assertion orig =
        new Assertion(
            "ORIG",
            "origin",
            AssertionConfidence.CERTAIN,
            "parse",
            null,
            null,
            "ABCXYZ",
            null,
            null);
    AggregateResult a =
        connect().scheme().aggregateAssertions(List.of(List.of(high), List.of(orig))).result();
    assertEquals("H", a.rendered());
    assertEquals("/v1/ctx/acme-ctx/1.0.0/scheme/aggregate", lastPath);
    // The mutually-exclusive assertionSets field carries the parsed sets, not inputs. The nested
    // array shape and the capture value must both survive to the wire.
    assertTrue(lastBody.contains("\"assertionSets\""));
    assertFalse(lastBody.contains("\"markings\""));
    assertTrue(lastBody.contains("[[{"));
    assertTrue(lastBody.contains("\"value\":\"ABCXYZ\""));
  }

  @Test
  void schemeScan() {
    ScanOutcome scan = connect().scheme().scan("doc H").result();
    List<ScanResult> m = scan.results();
    assertEquals(1, m.size());
    assertEquals("H", m.get(0).marking());
    assertEquals(ProcessingRole.PART, m.get(0).role());
    // Each region carries what validate answers for it, read in the role it was found in.
    assertEquals("marking/short", m.get(0).defaultOutputFormat());
    assertEquals("marking/short", m.get(0).validation().recognition().inputFormat());
    assertEquals(ProcessingRole.PART, m.get(0).validation().recognition().role());
    // The distinction the object exists to carry: this document was read to
    // the end, so an empty list would have meant it was clean.
    assertEquals(ScanStatus.COMPLETE, scan.limits().status());
    // Text no part marking governs, where the scheme requires one, comes back as spans.
    assertEquals(1, scan.unmarked().size());
    assertEquals(0, scan.unmarked().get(0).start());
    assertEquals(4, scan.unmarked().get(0).end());
    assertEquals("/v1/ctx/acme-ctx/1.0.0/scheme/scan", lastPath);
  }

  @Test
  void schemeRenderReturnsBareString() {
    List<Assertion> a =
        List.of(
            new Assertion(
                "L_H",
                "level",
                AssertionConfidence.CERTAIN,
                "parse",
                null,
                null,
                null,
                null,
                null));
    String rendered = connect().scheme().render(a).result().rendered();
    assertEquals("LEVEL-HIGH", rendered);
    assertEquals("/v1/ctx/acme-ctx/1.0.0/scheme/render", lastPath);
    assertTrue(lastBody.contains("\"conceptId\":\"L_H\""));
    assertEquals(java.util.Set.of("assertions"), Json.parseObject(lastBody).keySet());
  }

  @Test
  void schemeRenderThreadsFormat() {
    List<Assertion> a =
        List.of(
            new Assertion(
                "L_H",
                "level",
                AssertionConfidence.CERTAIN,
                "parse",
                null,
                null,
                null,
                null,
                null));
    var response =
        connect()
            .scheme()
            .render(
                a,
                RenderOptions.builder()
                    .outputFormat("full")
                    .preservation(RenderPreservation.FULL)
                    .build())
            .result();
    String rendered = response.rendered();
    assertEquals("LEVEL-HIGH", rendered);
    assertEquals("/v1/ctx/acme-ctx/1.0.0/scheme/render", lastPath);
    assertTrue(lastBody.contains("\"outputFormat\":\"full\""));
    assertTrue(lastBody.contains("\"preservation\":\"full\""));
    assertEquals("A&B", response.assessment().emitted().get(0).value());
  }

  @Test
  void schemeRenderFullPreservationRefusalStaysTyped() {
    Assertion assertion =
        new Assertion(
            "REFUSE",
            "authority",
            AssertionConfidence.CERTAIN,
            "parse",
            null,
            null,
            "A&B",
            null,
            null);
    EzClassifyClientException failure =
        assertThrows(
            EzClassifyClientException.class,
            () ->
                connect()
                    .scheme()
                    .render(
                        List.of(assertion),
                        RenderOptions.builder()
                            .outputFormat("banner")
                            .preservation(RenderPreservation.FULL)
                            .build()));
    assertEquals(400, failure.statusCode());
    assertEquals("INVALID_INPUT", failure.code());
    assertEquals(
        "The selected output cannot preserve the whole assertion state.", failure.getMessage());
  }

  @Test
  void schemeCheckCoverage() {
    CheckCoverageResult c = connect().scheme().checkCoverage("RED//ORG", List.of("RED")).result();
    assertFalse(c.covered());
    assertEquals(1, c.missingLabels().size());
    assertEquals(List.of(), c.excess());
    assertEquals(List.of(), c.excessLabels());
    assertEquals("/v1/ctx/acme-ctx/1.0.0/scheme/check-coverage", lastPath);
  }

  @Test
  void schemeDescribeConceptUsesGetWithQuery() {
    ConceptDescription d = connect().scheme().describeConcept("L_H", "level").result();
    assertEquals("High", d.name());
    assertEquals("(TEAM)", d.marking());
    assertEquals("(OPEN)", d.viewsMarking());
    assertEquals("(STAFF)", d.membersMarking());
    assertEquals(1, d.lines().size());
    assertEquals("GET", lastMethod);
    assertEquals("/v1/ctx/acme-ctx/1.0.0/scheme/describe-concept", lastPath);
    assertTrue(lastQuery.contains("conceptId=L_H"));
    assertTrue(lastQuery.contains("categoryId=level"));
  }

  @Test
  void schemeDescribeConceptRejectsBlankIds() {
    EzClassifyContext ctx = connect();
    for (String blank : new String[] {null, "", "   "}) {
      lastPath = null;
      assertThrows(
          IllegalArgumentException.class,
          () -> ctx.scheme().describeConcept(blank, "level"),
          "conceptId: " + blank);
      assertNull(lastPath, "a blank conceptId must be refused before sending a request");

      lastPath = null;
      assertThrows(
          IllegalArgumentException.class,
          () -> ctx.scheme().describeConcept("L_H", blank),
          "categoryId: " + blank);
      assertNull(lastPath, "a blank categoryId must be refused before sending a request");
    }
  }

  @Test
  void schemeDiff() {
    DiffResult d = connect().scheme().diff("A", "B").result();
    assertEquals(1, d.added().size());
    assertEquals("/v1/ctx/acme-ctx/1.0.0/scheme/diff", lastPath);
  }

  @Test
  void schemeNotices() {
    List<Notice> n = connect().scheme().notices(List.of()).result();
    assertEquals(1, n.size());
    assertTrue(n.get(0).required());
    assertEquals(ConceptNoticeType.WARNING, n.get(0).type());
    assertEquals("/v1/ctx/acme-ctx/1.0.0/scheme/notices", lastPath);
  }

  @Test
  void schemeView() {
    SchemeStructuralView v = connect().scheme().view().result();
    assertEquals("Scheme", v.name());
    assertEquals("H", v.marking());
    assertEquals(1, v.categories().size());
    assertEquals("Level", v.categories().get(0).label());
    assertEquals(1, v.categories().get(0).items().size());
    assertEquals("/v1/ctx/acme-ctx/1.0.0/scheme/view", lastPath);
    assertEquals("GET", lastMethod);
  }

  @Test
  void schemeConceptsPreserveCitationFromTheFlatResource() {
    List<ConceptView> concepts = connect().schemes().get("source/a").concepts();
    assertEquals(2, concepts.size());
    ConceptView concept = concepts.get(0);
    assertEquals("L_H", concept.id());
    assertEquals("Source register, row 42", concept.citation());
    assertNull(concepts.get(1).citation());
    assertEquals("GET", lastMethod);
    assertEquals("/v1/ctx/acme-ctx/1.0.0/scheme/concepts", lastPath);
    assertEquals("scheme=source%2Fa", lastQuery);

    assertEquals(2, connect().scheme().concepts().size());
    assertEquals("", lastQuery);
  }

  @Test
  void schemeApplyPresetPostsThePresetAndAnswersWithAValidateResult() {
    ValidateResult r = connect().scheme().applyPreset("default-label").result();
    assertTrue(r.valid());
    assertEquals("H", r.rendered());
    assertEquals("POST", lastMethod);
    assertEquals("/v1/ctx/acme-ctx/1.0.0/scheme/apply-preset", lastPath);
    assertEquals("", lastQuery);
    assertEquals("{\"presetId\":\"default-label\"}", lastBody);
  }

  @Test
  void schemeApplyPresetSendsOutputFormatInTheBodyAndNothingInTheQuery() {
    connect().scheme().applyPreset("default-label", "banner");
    assertEquals("/v1/ctx/acme-ctx/1.0.0/scheme/apply-preset", lastPath);
    assertEquals("", lastQuery);
    assertEquals("{\"presetId\":\"default-label\",\"outputFormat\":\"banner\"}", lastBody);
  }

  @Test
  void schemeApplyPresetRejectsBlankIdentifiers() {
    ContextScheme scheme = connect().scheme();
    assertThrows(IllegalArgumentException.class, () -> scheme.applyPreset(null));
    assertThrows(IllegalArgumentException.class, () -> scheme.applyPreset(" "));
    assertThrows(IllegalArgumentException.class, () -> scheme.applyPreset(" ", "banner"));
  }

  @Test
  void guideScan() {
    List<GuideScanResult> g = connect().guide().scan("budget", "g1").result();
    assertEquals(1, g.size());
    assertEquals("r1", g.get(0).rule().ruleId());
    assertEquals("/v1/ctx/acme-ctx/1.0.0/guide/scan", lastPath);
    assertFalse(lastBody.contains("schemeId"));
  }

  @Test
  void guideEvaluate() {
    EvaluationResult e =
        connect().guide().evaluate(new GuideSelection("g1", List.of("r1"))).result();
    assertEquals("H", e.targets().get(0).rendered());
    assertEquals("/v1/ctx/acme-ctx/1.0.0/guide/evaluate", lastPath);
    assertTrue(lastBody.contains("\"guideId\":\"g1\""));
    assertFalse(lastBody.contains("schemeId"));
  }

  @Test
  void guideEvaluateMany() {
    EvaluationResult e =
        connect()
            .guide()
            .evaluate(
                new GuideSelection("g1", List.of("r1")), new GuideSelection("g2", List.of("r1")))
            .result();
    assertEquals("H", e.targets().get(0).rendered());
    assertEquals("/v1/ctx/acme-ctx/1.0.0/guide/evaluate", lastPath);
    assertTrue(
        lastBody.contains(
            "\"selections\":[{\"guideId\":\"g1\",\"ruleIds\":[\"r1\"]},"
                + "{\"guideId\":\"g2\",\"ruleIds\":[\"r1\"]}]"),
        lastBody);
  }

  /** breakdown and contributingBreakdown carry the entries the server returned. */
  @Test
  void guideEvaluateMaterializesBreakdowns() {
    EvaluationResult e =
        connect().guide().evaluate(new GuideSelection("g1", List.of("r1"))).result();
    assertEquals(1, e.breakdown().size());
    GuideBreakdownEntry entry = e.breakdown().get(0);
    assertEquals("r1", entry.rule().ruleId());
    assertEquals("H", entry.outcome().rendered());
    assertFalse(entry.isComputed());
    assertTrue(entry.wasOverridden());
    assertEquals("r2", entry.overriddenBy().ruleId());
    assertEquals(1, e.contributingBreakdown().size());
    GuideBreakdownEntry contributing = e.contributingBreakdown().get(0);
    assertTrue(contributing.isComputed());
    assertFalse(contributing.wasOverridden());
  }

  @Test
  void guideView() {
    GuideStructuralView v = connect().guide().view("g1").result();
    assertEquals("Guide", v.name());
    assertEquals("H", v.marking());
    assertEquals(1, v.uncategorized().size());
    assertEquals("/v1/ctx/acme-ctx/1.0.0/guide/view", lastPath);
    assertEquals("GET", lastMethod);
    assertEquals("guideId=g1", lastQuery);
  }

  @Test
  void accessCheckEvaluatesAssertionsAgainstUserAttributes() {
    List<Assertion> a =
        List.of(
            new Assertion(
                "L_H",
                "level",
                AssertionConfidence.CERTAIN,
                "parse",
                null,
                null,
                null,
                null,
                null));
    AccessDecision d = connect().access().check(a, Map.of("clearance", "HIGH")).result();
    assertTrue(d.granted());
    assertEquals(1, d.rules().size());
    assertEquals("/v1/ctx/acme-ctx/1.0.0/access/check", lastPath);
    assertEquals(
        java.util.Set.of("userAttributes", "assertions"), Json.parseObject(lastBody).keySet());
    assertEquals(AccessRuleResult.Outcome.GRANTED, d.rules().get(0).outcome());
    assertEquals("clearance matched", d.rules().get(0).reason());
    assertEquals("sha256:r1", d.rules().get(0).rule().ruleDigest());
  }

  @Test
  void accessCheckAcceptsSubjectAttributesAsAMap() {
    AccessDecision d =
        connect().access().checkByMarking("RED//ORG", Map.of("clearance", "AMBER")).result();
    assertTrue(d.granted());
    assertTrue(lastBody.contains("\"marking\":\"RED//ORG\""));
    assertTrue(lastBody.contains("\"clearance\":\"AMBER\""));
    assertEquals("/v1/ctx/acme-ctx/1.0.0/access/check", lastPath);
  }

  @Test
  void accessCheckSendsEnvironmentAttributesOnlyWhenGiven() {
    connect()
        .access()
        .checkByMarking("RED//ORG", Map.of("clearance", "AMBER"), Map.of("project", "p1"));
    assertEquals(
        JsonParser.parseString("{\"project\":\"p1\"}"),
        JsonParser.parseString(lastBody).getAsJsonObject().get("environment"));

    connect().access().checkByMarking("RED//ORG", Map.of("clearance", "AMBER"), null);
    assertFalse(JsonParser.parseString(lastBody).getAsJsonObject().has("environment"));
  }

  @Test
  void accessCheckByMarking() {
    AccessDecision d =
        connect().access().checkByMarking("RED//ORG", Map.of("clearance", "AMBER")).result();
    assertTrue(d.granted());
    assertTrue(lastBody.contains("\"marking\":\"RED//ORG\""));
    assertFalse(lastBody.contains("schemeId"));
  }

  @Test
  void accessDescribeRequirements() {
    AccessRequirementsDescription r = connect().access().describeRequirements("RED//ORG").result();
    assertEquals(List.of("membership"), r.combinedAttributesNeeded());
    assertEquals("/v1/ctx/acme-ctx/1.0.0/access/describe-requirements", lastPath);
  }

  @Test
  void describeCrosswalksReadsTheFlatInventory() {
    List<ContextCrosswalkDescriptor> crosswalks = connect().describeCrosswalks();
    assertEquals("/v1/ctx/acme-ctx/1.0.0/crosswalk/describe", lastPath);
    assertEquals(1, crosswalks.size());
    ContextCrosswalkDescriptor crosswalk = crosswalks.get(0);
    assertEquals("a-to-b", crosswalk.id());
    assertEquals("a", crosswalk.source());
    assertEquals("b", crosswalk.target());
    // Each side of a mapping reads as the schemes' own names, not as ids to load back in.
    assertEquals("Level: Open", crosswalk.mappings().get(0).source());
    assertEquals(List.of("Level: Green"), crosswalk.mappings().get(0).targets());
    // What picks a candidate is one sentence, not a condition tree.
    assertEquals("Otherwise", crosswalk.selections().get(0).candidates().get(0).trigger());
  }

  @Test
  void accessListsRulesAndDerivesIds() {
    List<AccessRuleDescription> rules = connect().access().rules();
    assertEquals(1, rules.size());
    assertEquals("ORG", rules.get(0).name());
    assertEquals("Org members only", rules.get(0).description());
    assertEquals(List.of("membership"), rules.get(0).attributesNeeded());
    assertEquals("/v1/ctx/acme-ctx/1.0.0/access/rules", lastPath);
    assertEquals("GET", lastMethod);
    assertEquals(List.of("r1"), connect().access().ruleIds());
  }

  @Test
  void crosswalkTranslatesMarking() {
    ContextCrosswalkTranslationResult response =
        connect().crosswalk().translate("state-to-district", "H");
    var translated = (CrosswalkCompletedTranslationResult) response.result();
    assertEquals("complete", translated.status().toWire());
    assertEquals("D-H", translated.target().rendered());
    // Source and target carry what validate answers for each side, not an author's result.
    assertTrue(response.result().source().inputWasValid());
    assertFalse(translated.target().inputWasValid());
    assertEquals("/v1/ctx/acme-ctx/1.0.0/crosswalk/translate", lastPath);
    assertTrue(lastBody.contains("\"crosswalkId\":\"state-to-district\""));
    assertTrue(lastBody.contains("\"marking\":\"H\""));
    assertFalse(lastBody.contains("schemeId"));
  }

  @Test
  void documentAudit() {
    ContextDocumentAuditResult envelope = connect().document().audit("a doc");
    DocumentAuditReport rep = envelope.result();
    assertEquals("RED//ORG", rep.whole());
    assertEquals(1, rep.wholes().size());
    assertEquals(0, rep.wholes().get(0).start());
    assertEquals(8, rep.wholes().get(0).end());
    assertEquals(1, rep.parts().size());
    assertEquals(10, rep.parts().get(0).start());
    assertEquals(14, rep.parts().get(0).end());
    assertEquals("part-1", rep.parts().get(0).unitId());
    assertTrue(rep.parts().get(0).validation().valid());
    // An audit entry carries the marking's facts and how recognition read it, so a caller that
    // rolls markings up or checks access does not read each marking a second time. valid says the
    // marking stands once settled; inputWasValid says whether it was right as the author wrote it.
    assertFalse(rep.parts().get(0).validation().inputWasValid());
    assertEquals(1, rep.parts().get(0).validation().appliedFixes().size());
    assertEquals("AMBER", rep.parts().get(0).validation().assertions().get(0).conceptId());
    assertEquals(ProcessingRole.PART, rep.parts().get(0).validation().recognition().role());
    assertTrue(rep.wholeValidation().inputWasValid());
    assertEquals("marking/banner", rep.wholeValidation().recognition().inputFormat());
    assertEquals(2, rep.wholeValidation().assertions().size());
    assertNotNull(rep.wholeCoversParts());
    assertEquals(1, rep.unmarkedSpans().size());
    assertEquals("unmarked-1", rep.unmarkedSpans().get(0).unitId());
    assertEquals(20, rep.unmarkedSpans().get(0).start());
    assertEquals(25, rep.unmarkedSpans().get(0).end());
    assertEquals(DocumentOverallVerdict.MIXED, rep.overallVerdict());
    assertEquals("sha256:document", rep.documentDigest());
    assertEquals(DocumentResponseProfile.STANDARD, envelope.responseProjection().profile());
    assertFalse(envelope.responseProjection().detailsComplete());
    assertEquals(
        List.of("result.guideAssessment.nominations"),
        envelope.responseProjection().omittedFields());
    assertEquals("/v1/ctx/acme-ctx/1.0.0/document/audit", lastPath);
    assertTrue(lastBody.contains("\"text\":\"a doc\""));
  }

  /** The audit report keeps the scheme vocabulary the wire carries. */
  @Test
  void documentAuditSurfacesVocabulary() {
    DocumentAuditReport rep = connect().document().audit("a doc").result();
    java.util.Map<String, Term> vocabulary = rep.vocabulary();
    assertNotNull(vocabulary, "vocabulary must be parsed, not dropped");
    assertEquals("banner", vocabulary.get("whole").singular());
    assertEquals("banners", vocabulary.get("whole").plural());
    assertEquals("portion", vocabulary.get("part").singular());
    assertEquals("portions", vocabulary.get("part").plural());
  }

  @Test
  void ctxOpPropagatesServerError() {
    EzClassifyContext ctx = EzClassifyClient.connect(baseUrl, "acme-ctx", "1.0.0");
    EzClassifyClientException ex =
        assertThrows(EzClassifyClientException.class, () -> ctx.scheme().process("__error__"));
    assertEquals(404, ex.statusCode());
  }

  private static class DispatchHandler implements HttpHandler {
    @Override
    public void handle(HttpExchange exchange) throws IOException {
      String path = exchange.getRequestURI().getPath();
      String query = exchange.getRequestURI().getRawQuery();
      byte[] reqBytes = exchange.getRequestBody().readAllBytes();
      lastMethod = exchange.getRequestMethod();
      lastPath = path;
      lastRawPath = exchange.getRequestURI().getRawPath();
      lastQuery = query == null ? "" : query;
      lastBody = new String(reqBytes, StandardCharsets.UTF_8);
      lastAuthorization = exchange.getRequestHeaders().getFirst("Authorization");
      lastContextToken = exchange.getRequestHeaders().getFirst("x-ezclassify-context-token");

      exchange.getResponseHeaders().set("Content-Type", "application/json");
      exchange.getResponseHeaders().set("X-EzClassify-Resolved-Version", "9.9.9");

      String body = null;
      int status = 200;
      if (lastBody.contains("\"conceptId\":\"REFUSE\"")
          && lastBody.contains("\"preservation\":\"full\"")) {
        status = 400;
        body =
            "{\"message\":\"The selected output cannot preserve the whole assertion state.\",\"code\":\"INVALID_INPUT\"}";
      } else if (lastBody.contains("__error__")) {
        status = 404;
        body = "{\"message\":\"context not found\"}";
      } else {
        for (String route : ROUTES.keySet()) {
          if (path.endsWith(route)) {
            body = served(route);
            break;
          }
        }
        if (body == null) {
          // Health, or the describe endpoint (no op suffix): /v1/ctx/{id}/{version}
          body =
              path.equals("/v1/health")
                  ? ClientStubServer.health(SpecVersion.CLIENT_SPEC_VERSION)
                  : ClientStubServer.description(path);
        }
      }

      byte[] out = body.getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(status, out.length);
      try (OutputStream os = exchange.getResponseBody()) {
        os.write(out);
      }
    }
  }

  /**
   * What the stub answers for {@code route}: the canned result in its Context envelope, except for
   * the three routes whose answer is not enveloped.
   */
  private static String served(String route) {
    String result = ROUTES.get(route);
    if (route.equals("/access/rules")
        || route.equals("/crosswalk/describe")
        || route.equals("/scheme/concepts")) return result;
    return contextEnvelope(result, route.startsWith("/document/"));
  }

  private static String contextEnvelope(String result, boolean documentOperation) {
    String projection =
        documentOperation
            ? ",\"responseProjection\":{\"profile\":\"standard\",\"detailsComplete\":false,\"omittedFields\":[\"result.guideAssessment.nominations\"],\"counts\":{\"nominations\":2,\"evidenceSpans\":3,\"guideUnits\":1,\"accessRuleResults\":3,\"contentRequirements\":0,\"contextRequirements\":0}}"
            : "";
    return "{\"resolution\":{\"contextId\":\"acme-ctx\",\"requestedVersion\":\"1.0.0\",\"resolvedVersion\":\"9.9.9\",\"artifacts\":[]},\"result\":"
        + result
        + ""
        + projection
        + "}";
  }

  private static String documentAuditJson() {
    return "{\"markingRequirements\":{\"whole\":true,\"part\":true},\"whole\":\"RED//ORG\",\"wholes\":[{\"marking\":\"RED//ORG\",\"start\":0,\"end\":8}],\"wholeValidation\":{\"assertions\":[{\"categoryId\":\"level\",\"conceptId\":\"RED\",\"confidence\":\"certain\",\"source\":\"parse\"},{\"categoryId\":\"org\",\"conceptId\":\"ORG\",\"confidence\":\"certain\",\"source\":\"parse\"}],\"recognition\":{\"status\":\"complete\",\"inputFormat\":\"marking/banner\",\"role\":\"whole\",\"scope\":\"marking\",\"unmatched\":[]},\"valid\":true,\"inputWasValid\":true,\"errors\":[],\"proposedFixes\":[],\"appliedFixes\":[],\"rendered\":\"RED//ORG\"},\"parts\":[{\"marking\":\"AMBER\",\"text\":\"para\",\"start\":10,\"end\":14,\"unitId\":\"part-1\",\"validation\":{\"assertions\":[{\"categoryId\":\"level\",\"conceptId\":\"AMBER\",\"confidence\":\"certain\",\"source\":\"parse\"}],\"recognition\":{\"status\":\"complete\",\"inputFormat\":\"marking/portion\",\"role\":\"part\",\"scope\":\"marking\",\"unmatched\":[]},\"valid\":true,\"inputWasValid\":false,\"errors\":[],\"proposedFixes\":[],\"appliedFixes\":[{\"kind\":\"recognition-case\",\"action\":\"reorder\",\"message\":\"Read `amber` as `AMBER` (case).\"}],\"rendered\":\"AMBER\"}}],\"wholeCoversParts\":{\"covered\":true,\"missing\":[],\"missingLabels\":[],\"excess\":[],\"excessLabels\":[],\"rendered\":\"RED//ORG\"},\"unmarkedSpans\":[{\"unitId\":\"unmarked-1\",\"start\":20,\"end\":25,\"text\":\"extra\"}],\"proceduralFlags\":[\"unmarked-content\"],\"overallVerdict\":\"mixed\",\"vocabulary\":{\"whole\":{\"singular\":\"banner\",\"plural\":\"banners\"},\"part\":{\"singular\":\"portion\",\"plural\":\"portions\"}},\"documentDigest\":\"sha256:document\",\"guideAssessment\":null,\"limitations\":[]}";
  }
}
