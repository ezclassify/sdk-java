package com.ezclassify.rest.client;

import com.ezclassify.rest.contract.Assertion;
import com.ezclassify.rest.contract.MarkingDocument;
import com.ezclassify.rest.contract.MarkingInput;
import com.ezclassify.rest.contract.ScanDocumentMarkings;
import java.util.List;

/** Immutable copies of the caller-owned collections an options value holds. */
final class OptionSnapshots {
  private OptionSnapshots() {}

  /** Copy a list of assertions. An assertion is an immutable record of strings, so it is shared. */
  static List<Assertion> assertions(List<Assertion> values) {
    return values == null ? null : List.copyOf(values);
  }

  static MarkingInput whole(MarkingInput value) {
    return value == null ? null : new MarkingInput(value.marking(), assertions(value.assertions()));
  }

  static MarkingDocument document(MarkingDocument value) {
    return value == null ? null : new MarkingDocument(whole(value.whole()), parts(value.parts()));
  }

  static ScanDocumentMarkings document(ScanDocumentMarkings value) {
    return value == null
        ? null
        : new ScanDocumentMarkings(whole(value.whole()), parts(value.parts()));
  }

  private static List<String> parts(List<String> value) {
    return value == null ? null : List.copyOf(value);
  }
}
