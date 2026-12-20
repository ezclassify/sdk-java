package com.ezclassify.rest.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/**
 * Codec contract for {@link ChangeAction}: the wire tokens are the four lowercase strings, strict
 * decoding throws on an undeclared token, and {@code toWire}/{@code fromWire} round-trip every
 * declared value. {@link WireEnumContractTest} covers the lenient decoding every contract enum
 * shares.
 */
class ChangeActionTest {

  @Test
  void wireTokensMatchTheDeclaredValues() {
    assertEquals("add", ChangeAction.ADD.toWire());
    assertEquals("remove", ChangeAction.REMOVE.toWire());
    assertEquals("replace", ChangeAction.REPLACE.toWire());
    assertEquals("reorder", ChangeAction.REORDER.toWire());
  }

  @Test
  void fromWireRoundTripsEveryValue() {
    assertEquals(4, ChangeAction.values().size());
    for (ChangeAction a : ChangeAction.values()) {
      assertSame(a, ChangeAction.fromWire(a.toWire()));
    }
  }

  @Test
  void fromWireIsNullSafe() {
    assertNull(ChangeAction.fromWire(null));
  }

  @Test
  void fromWireRejectsUnknownToken() {
    assertThrows(IllegalArgumentException.class, () -> ChangeAction.fromWire("frobnicate"));
    // Wire is the lowercase token; the SCREAMING_CASE Java name is not a valid wire token.
    assertThrows(IllegalArgumentException.class, () -> ChangeAction.fromWire("ADD"));
  }
}
