package dev.w0fv1.norm.truffle;

import static org.junit.jupiter.api.Assertions.*;

import dev.w0fv1.norm.execution.RuntimeErrorCode;
import java.util.List;
import org.junit.jupiter.api.Test;

final class RuntimeTextTest {
  @Test
  void distinguishesUnicodeCodePointsAndGraphemes() {
    String text = "A\uD83D\uDE00e\u0301";
    assertEquals(4, RuntimeText.codePointSize(text));
    assertEquals(3, RuntimeText.graphemeSize(text));
    assertEquals(List.of("A", "\uD83D\uDE00", "e\u0301"), RuntimeText.graphemes(text).values);
    assertEquals("e\u0301", RuntimeText.sliceGraphemes(text, 2, 3, null));
    assertEquals("\uD83D\uDE00e", RuntimeText.sliceCodePoints(text, 1, 3, null));
    assertThrows(NormGuestException.class, () -> RuntimeText.sliceGraphemes(text, 0, 4, null));
  }

  @Test
  void slicesAtEveryBoundaryOfMixedUnicodeGraphemes() {
    List<String> graphemes = List.of("A", "\r\n", "e\u0301", "👨‍👩‍👧‍👦", "🇸🇬", "\uD800", "B");
    String text = String.join("", graphemes);
    for (int start = 0; start <= graphemes.size(); start++) {
      for (int end = start; end <= graphemes.size(); end++) {
        assertEquals(
            String.join("", graphemes.subList(start, end)),
            RuntimeText.sliceGraphemes(text, start, end, null));
      }
    }
    assertEquals("", RuntimeText.sliceGraphemes("", 0, 0, null));
  }

  @Test
  void reportsInvalidStartThenInvalidEndThenReversedBounds() {
    String text = "Ae\u0301";

    var invalidStart =
        assertThrows(
            NormGuestException.class,
            () -> RuntimeText.sliceGraphemes(text, Integer.MIN_VALUE, 3, null));
    assertEquals(RuntimeErrorCode.INDEX_OUT_OF_BOUNDS, invalidStart.code());
    assertEquals("grapheme index -2147483648 is outside 0..2", invalidStart.getMessage());

    var afterEnd =
        assertThrows(
            NormGuestException.class,
            () -> RuntimeText.sliceGraphemes(text, Integer.MAX_VALUE, -1, null));
    assertEquals(RuntimeErrorCode.INDEX_OUT_OF_BOUNDS, afterEnd.code());
    assertEquals("grapheme index 2147483647 is outside 0..2", afterEnd.getMessage());

    var invalidEnd =
        assertThrows(NormGuestException.class, () -> RuntimeText.sliceGraphemes(text, 2, -1, null));
    assertEquals(RuntimeErrorCode.INDEX_OUT_OF_BOUNDS, invalidEnd.code());
    assertEquals("grapheme index -1 is outside 0..2", invalidEnd.getMessage());

    var oversizedEnd =
        assertThrows(NormGuestException.class, () -> RuntimeText.sliceGraphemes(text, 0, 3, null));
    assertEquals(RuntimeErrorCode.INDEX_OUT_OF_BOUNDS, oversizedEnd.code());
    assertEquals("grapheme index 3 is outside 0..2", oversizedEnd.getMessage());

    var reversed =
        assertThrows(NormGuestException.class, () -> RuntimeText.sliceGraphemes(text, 2, 1, null));
    assertEquals(RuntimeErrorCode.INDEX_OUT_OF_BOUNDS, reversed.code());
    assertEquals("grapheme slice start exceeds end", reversed.getMessage());
  }

  @Test
  void treatsSplitAndReplacementAsLiteralText() {
    assertEquals(List.of("a", "b", ""), RuntimeText.split("a.b.", ".", null).values);
    assertEquals("a$1b$1", RuntimeText.replace("a.b.", ".", "$1", null));
    assertThrows(NormGuestException.class, () -> RuntimeText.split("text", "", null));
  }
}
