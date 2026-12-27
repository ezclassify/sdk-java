package com.ezclassify.rest.client;

import static org.junit.jupiter.api.Assertions.*;

import com.ezclassify.rest.contract.Assertion;
import com.ezclassify.rest.contract.AssertionConfidence;
import com.ezclassify.rest.contract.MarkingDocument;
import com.ezclassify.rest.contract.MarkingInput;
import com.ezclassify.rest.contract.ProcessingRole;
import com.ezclassify.rest.contract.ScanDocumentMarkings;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class OperationOptionsTest {
  private static Assertion fact() {
    return new Assertion(
        "H", "level", AssertionConfidence.CERTAIN, "user", null, null, null, null, null);
  }

  @Test
  void builtListsRemainStableAfterCallerAndBuilderMutation() {
    List<String> outputs = new ArrayList<>(List.of("marking/short"));
    var builder =
        ProcessOptions.builder()
            .outputs(outputs)
            .document(new MarkingDocument(null, List.of()))
            .suggestFor(List.of("level"));
    var options = builder.build();
    outputs.add("marking/long");
    builder.outputs(List.of("marking/long"));
    assertEquals(List.of("marking/short"), options.outputs());
    assertEquals(List.of(), options.document().parts());
    assertThrows(UnsupportedOperationException.class, () -> options.outputs().add("other"));
  }

  @Test
  void assertionsAndWholeContextAreDefensiveSnapshots() {
    List<Assertion> assertions = new ArrayList<>(List.of(fact()));
    List<Assertion> whole = new ArrayList<>(List.of(fact()));
    var context = new MarkingDocument(new MarkingInput("H", whole), null);
    var options =
        ProcessOptions.builder()
            .assertions(assertions)
            .document(context)
            .role(ProcessingRole.PART)
            .build();
    assertions.clear();
    whole.clear();
    assertEquals(1, options.assertions().size());
    assertEquals(1, options.document().whole().assertions().size());
    assertThrows(UnsupportedOperationException.class, () -> options.assertions().clear());
    assertThrows(
        UnsupportedOperationException.class, () -> options.document().whole().assertions().clear());
  }

  @Test
  void scanDocumentPartsAreADefensiveSnapshot() {
    List<String> parts = new ArrayList<>(List.of("A"));
    var options =
        ScanOptions.builder()
            .document(new ScanDocumentMarkings(new MarkingInput("H", null), parts))
            .build();
    parts.add("B");
    assertEquals(List.of("A"), options.document().parts());
    assertThrows(UnsupportedOperationException.class, () -> options.document().parts().clear());
    assertNull(ScanOptions.defaults().document());
  }

  @Test
  void omittedEmptyAndFalseChoicesRemainDistinct() {
    assertNull(ProcessOptions.defaults().outputs());
    assertEquals(List.of(), ProcessOptions.builder().outputs(List.of()).build().outputs());
    assertNull(SuggestOptions.defaults().includeGated());
    assertEquals(
        Boolean.FALSE, SuggestOptions.builder().includeGated(false).build().includeGated());
  }

  @Test
  void optionListsRejectNullMembersAtTheBoundary() {
    List<String> outputs = new ArrayList<>();
    outputs.add(null);
    assertThrows(
        NullPointerException.class, () -> ProcessOptions.builder().outputs(outputs).build());
  }
}
