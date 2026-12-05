package com.ezclassify.rest.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ezclassify.rest.contract.Assertion;
import com.ezclassify.rest.contract.AssertionConfidence;
import com.ezclassify.rest.contract.DocumentAuditReport;
import com.ezclassify.rest.contract.DocumentDecisionResult;
import com.ezclassify.rest.contract.GuideWhenNode;
import com.ezclassify.rest.contract.ProcessResult;
import com.ezclassify.rest.contract.ValidateResult;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Contract enum and required-member handling in the shared Gson configuration. */
class WireJsonTest {

  @Test
  void anUnknownTokenSurvivesDecodeAndReEncodeByteForByte() {
    String wire =
        "{\"categoryId\":\"c\",\"conceptId\":\"k\",\"confidence\":\"future-level\","
            + "\"source\":\"parse\"}";

    Assertion decoded = WireJson.fromTree(JsonParser.parseString(wire), Assertion.class);

    assertFalse(decoded.confidence().isKnown());
    assertEquals(wire, WireJson.toTree(decoded).toString());
  }

  @Test
  void aDeclaredTokenDecodesToTheCanonicalConstant() {
    // Negative control for the unknown case: a declared token is the shared constant.
    Assertion decoded =
        WireJson.fromTree(JsonParser.parseString("{\"confidence\":\"certain\"}"), Assertion.class);

    assertSame(AssertionConfidence.CERTAIN, decoded.confidence());
  }

  @Test
  void aNumberInsideAnUntypedValueKeepsItsLiteral() {
    // A guide condition value is untyped; an integer must not come back as a double.
    String wire = "{\"operator\":\"count_gt\",\"value\":3}";

    GuideWhenNode decoded = WireJson.fromTree(JsonParser.parseString(wire), GuideWhenNode.class);

    assertEquals(Integer.valueOf(3), decoded.value());
    assertEquals(wire, WireJson.toTree(decoded).toString());
  }

  @Test
  void aMemberNamedForAJavaKeywordTravelsUnderItsContractName() throws Exception {
    // The generated component is recordValue; the contract member is record, in both directions.
    JsonObject wire =
        WireCorpus.vendored()
            .cases
            .get("ctx-document-decision.accepted")
            .responseBody()
            .getAsJsonObject()
            .getAsJsonObject("result");

    DocumentDecisionResult decoded = WireJson.fromTree(wire, DocumentDecisionResult.class);

    assertEquals(
        wire.getAsJsonObject("record").get("recordId").getAsString(),
        decoded.recordValue().recordId());
    JsonObject encoded = WireJson.toTree(decoded).getAsJsonObject();
    assertTrue(encoded.has("record"), encoded.toString());
    assertFalse(encoded.has("recordValue"), encoded.toString());
  }

  @Test
  void aContractEnumTokenThatIsNotAStringIsMalformed() {
    // Gson's nextString() would turn 5 into the token "5"; a contract enum is always a string.
    assertThrows(
        JsonParseException.class,
        () -> WireJson.fromTree(JsonParser.parseString("{\"confidence\":5}"), Assertion.class));
  }

  @Test
  void aResultWithoutItsVerdictIsMalformedRatherThanReadAsFalse() {
    // valid and inputWasValid are required booleans. Java has no absent boolean, so without this a
    // response that left one out would read as not valid, or as wrong as written.
    String complete = "{\"rendered\":\"H\",\"valid\":true,\"inputWasValid\":false}";
    assertFalse(
        WireJson.fromTree(JsonParser.parseString(complete), ValidateResult.class).inputWasValid());
    assertTrue(WireJson.fromTree(JsonParser.parseString(complete), ProcessResult.class).valid());

    for (String verdict : List.of("valid", "inputWasValid")) {
      JsonObject missing = JsonParser.parseString(complete).getAsJsonObject();
      missing.remove(verdict);
      JsonObject nulled = JsonParser.parseString(complete).getAsJsonObject();
      nulled.add(verdict, JsonNull.INSTANCE);
      for (JsonObject result : List.of(missing, nulled)) {
        JsonParseException refused =
            assertThrows(
                JsonParseException.class, () -> WireJson.fromTree(result, ValidateResult.class));
        assertTrue(refused.getMessage().contains(verdict), refused.getMessage());
        assertThrows(
            JsonParseException.class, () -> WireJson.fromTree(result, ProcessResult.class));
      }
      // The check holds wherever the record appears, such as an audit entry inside a report.
      JsonObject audit = new JsonObject();
      audit.add("wholeValidation", missing);
      assertThrows(
          JsonParseException.class, () -> WireJson.fromTree(audit, DocumentAuditReport.class));
    }
  }
}
