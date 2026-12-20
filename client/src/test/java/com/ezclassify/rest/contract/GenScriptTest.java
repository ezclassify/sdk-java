package com.ezclassify.rest.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class GenScriptTest {

  @Test
  void mavenLifecycleInstallsPinnedGeneratorDependenciesBeforeGeneration() throws Exception {
    Path moduleDir = Path.of(System.getProperty("user.dir"));
    String pom = Files.readString(moduleDir.resolve("pom.xml"));

    int install = pom.indexOf("<id>install-java-regen-tools</id>");
    int generate = pom.indexOf("<id>generate-java-model</id>");
    assertTrue(install >= 0, "Maven must install the lockfile-pinned generator toolchain");
    assertTrue(generate > install, "toolchain installation must precede model generation");
    assertTrue(
        pom.substring(install, generate).contains("<phase>initialize</phase>"),
        "generator dependencies must be installed during Maven initialization");
    assertTrue(
        pom.substring(install, generate).contains("<argument>ci</argument>"),
        "Maven must use npm ci so package-lock.json remains authoritative");
  }

  @Test
  void generatedGuideScanResultDoesNotKeepRawLinkTags() throws Exception {
    Path moduleDir = Path.of(System.getProperty("user.dir"));
    Path script = moduleDir.resolve("scripts/gen.mjs");
    // The committed vendor schemas are the generator's real input.
    Path outputDir = Files.createTempDirectory("java-types-gen");
    Path openapi = moduleDir.resolveSibling("vendor/spec/openapi.yaml");

    Process process =
        new ProcessBuilder(
                List.of(
                    "node",
                    script.toString(),
                    outputDir.toString(),
                    "com.ezclassify.rest.contract",
                    openapi.toString()))
            .directory(moduleDir.toFile())
            .redirectErrorStream(true)
            .start();

    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    int exitCode = process.waitFor();
    assertEquals(0, exitCode, () -> "generator failed:\n" + output);

    String generated = Files.readString(outputDir.resolve("GuideScanResult.java"));
    assertFalse(generated.contains("{@link"), "generated Javadoc should not contain raw link tags");
  }

  @Test
  void generatedRecordsDocumentEveryComponentFromTheContractDescriptions() throws Exception {
    Path moduleDir = Path.of(System.getProperty("user.dir"));
    Path outputDir = Files.createTempDirectory("java-types-javadoc");
    Process process =
        new ProcessBuilder(
                "node",
                moduleDir.resolve("scripts/gen.mjs").toString(),
                outputDir.toString(),
                "com.ezclassify.rest.contract",
                moduleDir.resolveSibling("vendor/spec/openapi.yaml").toString())
            .directory(moduleDir.toFile())
            .redirectErrorStream(true)
            .start();
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertEquals(0, process.waitFor(), () -> "generator failed:\n" + output);

    String concept = Files.readString(outputDir.resolve("ConceptSuggestion.java"));
    assertTrue(concept.contains("@param order Zero-based dense ordinal"), concept);
    assertTrue(concept.contains("{@code requires}"), concept);
    assertFalse(concept.contains("`"), concept);
    String detail = Files.readString(outputDir.resolve("ErrorDetail.java"));
    assertTrue(detail.contains("@param kind "), detail);
    // Schema text never reaches the comment as raw markup.
    String audit = Files.readString(outputDir.resolve("ContextDocumentAuditRequest.java"));
    assertTrue(audit.contains("&#123;ctxId&#125;"), audit);
  }

  @Test
  void generatedSchemaCatalogAvoidsHandwrittenCollisionsAndResolvesLocalEnums() throws Exception {
    Path moduleDir = Path.of(System.getProperty("user.dir"));
    Path outputDir = Files.createTempDirectory("java-types-catalog");
    Files.writeString(outputDir.resolve("EngineResult.java"), "stale generated source");
    Process process =
        new ProcessBuilder(
                "node",
                moduleDir.resolve("scripts/gen.mjs").toString(),
                outputDir.toString(),
                "com.ezclassify.rest.contract",
                moduleDir.resolveSibling("vendor/spec/openapi.yaml").toString())
            .directory(moduleDir.toFile())
            .redirectErrorStream(true)
            .start();
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertEquals(0, process.waitFor(), () -> "generator failed:\n" + output);

    // A type the contract no longer declares does not survive a run.
    assertFalse(Files.exists(outputDir.resolve("EngineResult.java")));
    // Records with no handwritten seam come from the reviewed OpenAPI graph, in its field order.
    String suggestResult = Files.readString(outputDir.resolve("SuggestResult.java"));
    assertTrue(
        suggestResult.contains(
            "java.util.List<Suggestion> suggestions,\n    java.util.List<Warning> warnings\n"),
        suggestResult);
    String explanationTrace = Files.readString(outputDir.resolve("ExplanationTrace.java"));
    assertTrue(
        explanationTrace.contains(
            "java.util.List<TraceValidationIssue> validationErrors,\n"
                + "    java.util.List<TraceInference> inferences,"),
        explanationTrace);
    assertTrue(explanationTrace.contains("java.util.List<TraceEntry> entries"), explanationTrace);
    String compilationStatus = Files.readString(outputDir.resolve("GuideCompilationStatus.java"));
    assertTrue(
        compilationStatus.contains(
            "PENDING_DETERMINATION = new GuideCompilationStatus(\"pending-determination\""));
    assertTrue(
        compilationStatus.contains("NO_FINDINGS = new GuideCompilationStatus(\"no-findings\""));
    assertTrue(
        compilationStatus.contains(
            "DETERMINED_SUFFICIENT = new GuideCompilationStatus(\"determined-sufficient\""));
    assertTrue(
        compilationStatus.contains(
            "DETERMINED_INSUFFICIENT = new GuideCompilationStatus(\"determined-insufficient\""));

    String evaluation = Files.readString(outputDir.resolve("EvaluationResult.java"));
    assertTrue(evaluation.contains("java.util.List<GuideRule> selectedRules"));
    String guideRule = Files.readString(outputDir.resolve("GuideRule.java"));
    assertTrue(guideRule.contains("RuleReference rule"));
    assertTrue(guideRule.contains("GuideRuleOutcome outcome"));

    assertTrue(
        Files.readString(outputDir.resolve("Assertion.java"))
            .contains("AssertionConfidence confidence"));
    assertTrue(
        Files.readString(outputDir.resolve("DocumentAuditReport.java")).contains("String whole"));
    assertTrue(
        Files.readString(outputDir.resolve("Fix.java"))
            .contains("java.util.List<AssertionReference> keeps"));
    assertTrue(Files.readString(outputDir.resolve("Change.java")).contains("ChangeAction action"));
    String schemeScope = Files.readString(outputDir.resolve("SchemeScope.java"));
    assertTrue(schemeScope.contains("String id"), schemeScope);
    assertTrue(schemeScope.contains("String label"), schemeScope);
    String crosswalkOutcome = Files.readString(outputDir.resolve("CrosswalkOutcome.java"));
    assertTrue(crosswalkOutcome.contains("Disposition disposition"));
    assertTrue(crosswalkOutcome.contains("CARRY = new Disposition(\"carry\""));
    assertTrue(crosswalkOutcome.contains("REVIEW = new Disposition(\"review\""));
    assertTrue(crosswalkOutcome.contains("OMIT = new Disposition(\"omit\""));
    assertTrue(crosswalkOutcome.contains("FORBID = new Disposition(\"forbid\""));
    assertTrue(crosswalkOutcome.contains("UNMAPPED = new Disposition(\"unmapped\""));
    assertTrue(
        crosswalkOutcome.contains(
            "public static final class Disposition extends ExpandableStringEnum<Disposition.Value>"));
    assertTrue(crosswalkOutcome.contains("static Disposition fromWire(String token)"));
    String crosswalkTranslation =
        Files.readString(outputDir.resolve("CrosswalkTranslationResult.java"));
    assertTrue(crosswalkTranslation.contains("sealed interface CrosswalkTranslationResult"));
    assertTrue(crosswalkTranslation.contains("ValidateResult source()"));
    assertTrue(
        Files.readString(outputDir.resolve("CrosswalkCompletedTranslationResult.java"))
            .contains("ValidateResult target"));
    assertTrue(
        Files.readString(outputDir.resolve("CrosswalkForbiddenTranslationResult.java"))
            .contains("java.util.List<CrosswalkForbidMatch> forbiddenBy"));
    assertTrue(
        Files.readString(outputDir.resolve("UnrepresentableFact.java"))
            .contains("UnrepresentableFactReason reason"));
    assertTrue(
        Files.readString(outputDir.resolve("UnrepresentableOutput.java"))
            .contains("UnrepresentableOutputReason reason"));
  }

  @Test
  void schemeResourceViewsAreGeneratedWithUnionsReadAsTheContractSpellsThem() throws Exception {
    Path moduleDir = Path.of(System.getProperty("user.dir"));
    Path outputDir = Files.createTempDirectory("java-scheme-resources");
    Process process =
        new ProcessBuilder(
                "node",
                moduleDir.resolve("scripts/gen.mjs").toString(),
                outputDir.toString(),
                "com.ezclassify.rest.contract",
                moduleDir.resolveSibling("vendor/spec/openapi.yaml").toString())
            .directory(moduleDir.toFile())
            .redirectErrorStream(true)
            .start();
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertEquals(0, process.waitFor(), () -> "generator failed:\n" + output);

    for (String view :
        new String[] {"CategoryView", "FormatView", "LabelPresetView", "SchemeSummary"}) {
      assertTrue(Files.exists(outputDir.resolve(view + ".java")), view);
    }
    // A union of string constants is a closed string enum, so it is as open to a newer server as
    // every other contract enum.
    String syntaxType = Files.readString(outputDir.resolve("FormatSyntaxType.java"));
    assertTrue(
        syntaxType.contains("extends ExpandableStringEnum<FormatSyntaxType.Value>"), syntaxType);
    assertTrue(syntaxType.contains("\"xml-attributes\""), syntaxType);
    String category = Files.readString(outputDir.resolve("CategoryView.java"));
    assertTrue(category.contains("java.util.List<SortType> sort"), category);
    assertTrue(category.contains("String defaultConcept"), category);
  }

  @Test
  void ambiguousPublicUnionStillFailsGeneration() throws Exception {
    Path moduleDir = Path.of(System.getProperty("user.dir"));
    Path openapi = moduleDir.resolveSibling("vendor/spec/openapi.yaml");
    String source = Files.readString(openapi);
    String nullableTarget =
        "        wholeValidation:\n"
            + "          anyOf:\n"
            + "            - $ref: \"#/components/schemas/MarkingValidation\"\n"
            + "            - type: \"null\"\n";
    assertTrue(source.contains(nullableTarget), "the reviewed nullable target must be present");
    Path ambiguousOpenapi = Files.createTempFile("java-ambiguous-openapi", ".yaml");
    Files.writeString(
        ambiguousOpenapi,
        source.replace(nullableTarget, nullableTarget + "            - type: boolean\n"));
    Path outputDir = Files.createTempDirectory("java-ambiguous-union-output");

    Process process =
        new ProcessBuilder(
                "node",
                moduleDir.resolve("scripts/gen.mjs").toString(),
                outputDir.toString(),
                "com.ezclassify.rest.contract",
                ambiguousOpenapi.toString())
            .directory(moduleDir.toFile())
            .redirectErrorStream(true)
            .start();
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertFalse(process.waitFor() == 0, "ambiguous public union must be rejected");
    assertTrue(output.contains("unsupported public union at DocumentAuditReport.wholeValidation"));
  }

  @Test
  void aWireValueCollidingWithAMemberEveryContractEnumDeclaresFailsGeneration() throws Exception {
    // Every generated enum declares Value.UNKNOWN and the BY_TOKEN and IN_ORDER indexes, so a
    // token that would become one of those names must stop generation instead of miscompiling.
    Path moduleDir = Path.of(System.getProperty("user.dir"));
    String source = Files.readString(moduleDir.resolveSibling("vendor/spec/openapi.yaml"));
    String scanStatus = "        - complete\n        - resource-limit\n";
    assertTrue(source.contains(scanStatus), "the reviewed ScanStatus values must be present");
    for (String token : List.of("unknown", "by-token", "in-order")) {
      Path openapi = Files.createTempFile("java-reserved-enum-openapi", ".yaml");
      Files.writeString(
          openapi, source.replace(scanStatus, scanStatus + "        - " + token + "\n"));
      Process process =
          new ProcessBuilder(
                  "node",
                  moduleDir.resolve("scripts/gen.mjs").toString(),
                  Files.createTempDirectory("java-reserved-enum-output").toString(),
                  "com.ezclassify.rest.contract",
                  openapi.toString())
              .directory(moduleDir.toFile())
              .redirectErrorStream(true)
              .start();
      String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      assertFalse(process.waitFor() == 0, token + " must be rejected");
      assertTrue(output.contains("ScanStatus declares the wire value \"" + token + "\""), output);
    }
  }

  @Test
  void twoWireValuesThatBecomeOneConstantFailGeneration() throws Exception {
    // resource-limit and resourceLimit both become RESOURCE_LIMIT, which would not compile.
    Path moduleDir = Path.of(System.getProperty("user.dir"));
    String source = Files.readString(moduleDir.resolveSibling("vendor/spec/openapi.yaml"));
    String scanStatus = "        - complete\n        - resource-limit\n";
    assertTrue(source.contains(scanStatus), "the reviewed ScanStatus values must be present");
    Path openapi = Files.createTempFile("java-colliding-enum-openapi", ".yaml");
    Files.writeString(
        openapi, source.replace(scanStatus, scanStatus + "        - resourceLimit\n"));
    Process process =
        new ProcessBuilder(
                "node",
                moduleDir.resolve("scripts/gen.mjs").toString(),
                Files.createTempDirectory("java-colliding-enum-output").toString(),
                "com.ezclassify.rest.contract",
                openapi.toString())
            .directory(moduleDir.toFile())
            .redirectErrorStream(true)
            .start();
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertFalse(process.waitFor() == 0, "two values sharing one constant must be rejected");
    assertTrue(
        output.contains(
            "ScanStatus declares the wire values \"resource-limit\" and \"resourceLimit\", which"
                + " both become the constant RESOURCE_LIMIT"),
        output);
  }

  @Test
  void aTagThatSelectsTheWrongRecordFailsGeneration() throws Exception {
    Path moduleDir = Path.of(System.getProperty("user.dir"));
    String source = Files.readString(moduleDir.resolveSibling("vendor/spec/openapi.yaml"));
    Path openapi = Files.createTempFile("java-inconsistent-tag", ".yaml");
    Files.writeString(
        openapi,
        source.replace(
            "preset: \"#/components/schemas/PresetSuggestion\"",
            "preset: \"#/components/schemas/ConceptSuggestion\""));
    Process process =
        new ProcessBuilder(
                "node",
                moduleDir.resolve("scripts/gen.mjs").toString(),
                Files.createTempDirectory("java-inconsistent-tag").toString(),
                "com.ezclassify.rest.contract",
                openapi.toString())
            .directory(moduleDir.toFile())
            .redirectErrorStream(true)
            .start();
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertFalse(process.waitFor() == 0, "a tag must name its own branch");
    assertTrue(output.contains("inconsistent discriminator mapping for Suggestion.preset"), output);
  }
}
