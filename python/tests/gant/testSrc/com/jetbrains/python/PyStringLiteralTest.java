// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.idea.TestFor;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.LiteralTextEscaper;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFileFactory;
import com.intellij.psi.PsiLanguageInjectionHost;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Components;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyStringLiteralExpression;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Components.Parsing
@Layers.Functional
public class PyStringLiteralTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @Test
  public void testEscaperDecode() {
    final PyStringLiteralExpression expr = createLiteralFromText("'\\nfoo'");
    assertNotNull(expr);
    assertEquals("fo", decodeRange(expr, TextRange.create(3, 5)));
    assertEquals("\n", decodeRange(expr, TextRange.create(1, 3)));
  }

  @Test
  public void testEscaperOffsetInHost() {
    final PyStringLiteralExpression expr = createLiteralFromText("'\\nfoo'");
    assertNotNull(expr);
    final LiteralTextEscaper<? extends PsiLanguageInjectionHost> escaper = expr.createLiteralTextEscaper();
    final TextRange newLineFoo = TextRange.create(1, 6);
    ReadAction.runBlocking(() -> assertEquals(1, escaper.getOffsetInHost(0, newLineFoo)));
    assertEquals(3, escaper.getOffsetInHost(1, newLineFoo));
    assertEquals(4, escaper.getOffsetInHost(2, newLineFoo));
    assertEquals(5, escaper.getOffsetInHost(3, newLineFoo));
    assertEquals(6, escaper.getOffsetInHost(4, newLineFoo));
    assertEquals(-1, escaper.getOffsetInHost(5, newLineFoo));
  }

  @Test
  public void testEscaperOffsetInHostSubString() {
    final PyStringLiteralExpression expr = createLiteralFromText("'\\nfoo'");
    assertNotNull(expr);
    final LiteralTextEscaper<? extends PsiLanguageInjectionHost> escaper = expr.createLiteralTextEscaper();
    final TextRange fooOnly = TextRange.create(3, 6);
    ReadAction.runBlocking(() -> assertEquals(3, escaper.getOffsetInHost(0, fooOnly)));
    assertEquals(4, escaper.getOffsetInHost(1, fooOnly));
    assertEquals(5, escaper.getOffsetInHost(2, fooOnly));
    assertEquals(6, escaper.getOffsetInHost(3, fooOnly));
    assertEquals(-1, escaper.getOffsetInHost(4, fooOnly));
  }

  @Test
  public void testEscaperOffsetInSingleCharString() {
    final PyStringLiteralExpression expr = createLiteralFromText("'c'");
    assertNotNull(expr);
    final LiteralTextEscaper<? extends PsiLanguageInjectionHost> escaper = expr.createLiteralTextEscaper();
    final TextRange range = TextRange.create(1, 2);
    ReadAction.runBlocking(() -> assertEquals(1, escaper.getOffsetInHost(0, range)));
    assertEquals(2, escaper.getOffsetInHost(1, range));
    assertEquals(-1, escaper.getOffsetInHost(2, range));
  }

  @Test
  public void testEscaperOffsetInSingleEscapedCharString() {
    final PyStringLiteralExpression expr = createLiteralFromText("'\\n'");
    assertNotNull(expr);
    final LiteralTextEscaper<? extends PsiLanguageInjectionHost> escaper = expr.createLiteralTextEscaper();
    final TextRange range = TextRange.create(1, 3);
    ReadAction.runBlocking(() -> assertEquals(1, escaper.getOffsetInHost(0, range)));
    assertEquals(3, escaper.getOffsetInHost(1, range));
    assertEquals(-1, escaper.getOffsetInHost(2, range));
  }

  @Test
  public void testIterateCharacterRanges() {
    assertThat(getCharacterRanges("'\\nfoo'  'bar'")).containsExactlyInAnyOrderElementsOf(Arrays.asList("\n", "foo", "bar"));
  }

  @Test
  public void testIterateEscapedBackslash() {
    assertThat(getCharacterRanges("""
                                            '''
                                            foo.\\\\
                                            bar
                                            '''
                                            """)).containsExactlyInAnyOrderElementsOf(Arrays.asList("\nfoo.", "\\", "\nbar\n"));
  }

  @Test
  public void testEscaperOffsetInEscapedBackslash() {
    final PyStringLiteralExpression expr = createLiteralFromText("'XXX foo.\\\\bar YYY'");
    assertNotNull(expr);
    final LiteralTextEscaper<? extends PsiLanguageInjectionHost> escaper = expr.createLiteralTextEscaper();
    final TextRange range = TextRange.create(5, 14);
    ReadAction.runBlocking(() -> assertEquals(5, escaper.getOffsetInHost(0, range)));
    assertEquals(6, escaper.getOffsetInHost(1, range));
    assertEquals(7, escaper.getOffsetInHost(2, range));
    assertEquals(8, escaper.getOffsetInHost(3, range));
    assertEquals(9, escaper.getOffsetInHost(4, range));
    assertEquals(11, escaper.getOffsetInHost(5, range));
    assertEquals(12, escaper.getOffsetInHost(6, range));
    assertEquals(13, escaper.getOffsetInHost(7, range));
    assertEquals(14, escaper.getOffsetInHost(8, range));
    assertEquals(-1, escaper.getOffsetInHost(9, range));
  }

  @Test
  public void testEscaperOffsetInLongUnicodeEscape() {
    final PyStringLiteralExpression expr = createLiteralFromText("u'XXX a\\U0001F600\\U0001F600b YYY'");
    final LiteralTextEscaper<? extends PsiLanguageInjectionHost> escaper = expr.createLiteralTextEscaper();
    final TextRange range = TextRange.create(6, 28);
    ReadAction.runBlocking(() -> assertEquals(6, escaper.getOffsetInHost(0, range)));
    assertEquals(7, escaper.getOffsetInHost(1, range));
    // Each \\U0001F600 is represented as a surrogate pair, hence 2 characters-wide step in decoded text
    assertEquals(17, escaper.getOffsetInHost(3, range));
    assertEquals(27, escaper.getOffsetInHost(5, range));
    assertEquals(28, escaper.getOffsetInHost(6, range));
    assertEquals(-1, escaper.getOffsetInHost(7, range));
  }

  @Test
  public void testEscaperOffsetInGluedStringElements() {
    final PyStringLiteralExpression expr = createLiteralFromText("'ab' u'cd'");
    final LiteralTextEscaper<? extends PsiLanguageInjectionHost> escaper = expr.createLiteralTextEscaper();
    // The whole value of both elements: the quotes, the space and the prefix between them are not a part of it
    final TextRange range = TextRange.create(1, 9);
    ReadAction.runBlocking(() -> assertEquals(1, escaper.getOffsetInHost(0, range)));
    assertEquals(2, escaper.getOffsetInHost(1, range));
    // An offset on the seam belongs to the element before it: a literal fragment is matched with
    // offset + intersectionLength >= offsetInDecoded, so 'c' resolves to the position right after 'b'
    assertEquals(3, escaper.getOffsetInHost(2, range));
    assertEquals(8, escaper.getOffsetInHost(3, range));
    assertEquals(9, escaper.getOffsetInHost(4, range));
    assertEquals(-1, escaper.getOffsetInHost(5, range));
  }

  @Test
  public void testValueOffsetToTextOffset() {
    ReadAction.runBlocking(() -> {
      final PyStringLiteralExpression prefixed = createLiteralFromText("u'abc'");
      // The offset of 'a' in the value is 0, and the prefix and the quote put it at 2 in the text
      assertEquals(2, prefixed.valueOffsetToTextOffset(0));
      assertEquals(4, prefixed.valueOffsetToTextOffset(2));

      final PyStringLiteralExpression escaped = createLiteralFromText("'a\\nb'");
      // The escape sequence is one character of the value and two of the text
      assertEquals(4, escaped.valueOffsetToTextOffset(2));

      final PyStringLiteralExpression glued = createLiteralFromText("'ab' u'cd'");
      assertEquals(8, glued.valueOffsetToTextOffset(3));
    });
  }

  @Test
  public void testStringValue() {
    ReadAction.runBlocking(() -> {
      assertEquals("foo", createLiteralFromText("\"\"\"foo\"\"\"").getStringValue());
      assertEquals("foo", createLiteralFromText("u\"foo\"").getStringValue());
      assertEquals("foo", createLiteralFromText("b\"foo\"").getStringValue());
      assertEquals("\\b", createLiteralFromText("r'\\b'").getStringValue());
      assertEquals("b\\n", createLiteralFromText("ur'\\u0062\\n'").getStringValue());
      assertEquals("\\8", createLiteralFromText("'\\8'").getStringValue());
    });
  }

  @Test
  public void testEscapedUnicodeInLiterals() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> {
      ReadAction.runBlocking(() -> {
        assertEquals("\\u0041", createLiteralFromText("'\\u0041'").getStringValue());
        assertEquals("A", createLiteralFromText("u'\\u0041'").getStringValue());
        assertEquals("\\u0041", createLiteralFromText("b'\\u0041'").getStringValue());
      });
    });
  }

  @TestFor(issues = "PY-94130")
  @Test
  public void testBytesHaveNoUnicodeEscapes() {
    ReadAction.runBlocking(() -> {
      assertEquals("\\u0041", createLiteralFromText("b'\\u0041'").getStringValue());
      assertEquals("\\U00000041", createLiteralFromText("b'\\U00000041'").getStringValue());
      assertEquals("A", createLiteralFromText("b'\\x41'").getStringValue());
    });
  }

  @TestFor(issues = "PY-94130")
  @Test
  public void testLineContinuation() {
    ReadAction.runBlocking(() -> {
      assertEquals("ab", createLiteralFromText("'a\\\nb'").getStringValue());
      assertEquals("a\\\nb", createLiteralFromText("r'a\\\nb'").getStringValue());
    });
  }

  @TestFor(issues = "PY-94130")
  @Test
  public void testEscaperOffsetAfterLineContinuation() {
    final PyStringLiteralExpression expr = createLiteralFromText("'a\\\nbc'");
    final LiteralTextEscaper<? extends PsiLanguageInjectionHost> escaper = expr.createLiteralTextEscaper();
    final TextRange range = TextRange.create(1, 6);
    assertEquals("abc", decodeRange(expr, range));
    assertEquals(1, escaper.getOffsetInHost(0, range));
    assertEquals(4, escaper.getOffsetInHost(1, range));
    assertEquals(5, escaper.getOffsetInHost(2, range));
    assertEquals(6, escaper.getOffsetInHost(3, range));
    assertEquals(-1, escaper.getOffsetInHost(4, range));
  }

  @Test
  public void testNonUnicodeCodePointValue() {
    ReadAction.runBlocking(() -> assertEquals("\\U12345678", createLiteralFromText("u'\\U12345678'").getStringValue()));
  }

  @Test
  public void testFStringEscapes() {
    ReadAction.runBlocking(() -> {
      assertEquals("{", createLiteralFromText("f'{{'").getStringValue());
      assertEquals("}", createLiteralFromText("f'}}'").getStringValue());
      assertEquals("{{foo}}", createLiteralFromText("f'{{{foo}}}'").getStringValue());
      assertEquals("\n{foo}\r\"", createLiteralFromText("f'\\n{foo}\\r\"'").getStringValue());
    });
  }

  @Test
  public void testFStringDecodedRanges() {
    assertThat(getCharacterRanges("f'foo\"bar'")).containsSubsequence("foo\"bar");
    assertThat(getCharacterRanges("f'foo\\'bar'")).containsSubsequence("foo", "'", "bar");
    assertThat(getCharacterRanges("f'foo\\{bar}'")).containsSubsequence("foo\\", "{bar}");
    assertThat(getCharacterRanges("f'''foo\nbar'''")).containsSubsequence("foo\nbar");
  }

  @NotNull
  private static String decodeRange(@NotNull PyStringLiteralExpression expr, @NotNull TextRange range) {
    final StringBuilder builder = new StringBuilder();
    ReadAction.runBlocking(() -> expr.createLiteralTextEscaper().decode(range, builder));
    return builder.toString();
  }

  @NotNull
  private PyStringLiteralExpression createLiteralFromText(@NotNull String text) {
    final PsiFile file = ReadAction.computeBlocking(() -> PsiFileFactory.getInstance(py.get().getFixture().getProject()).createFileFromText("test.py", PythonFileType.INSTANCE, "a = (" + text + ")"));
    final PyStringLiteralExpression expr = ReadAction.computeBlocking(() -> PsiTreeUtil.getParentOfType(file.findElementAt(6), PyStringLiteralExpression.class));
    assert expr != null;
    return expr;
  }

  @NotNull
  private List<String> getCharacterRanges(@NotNull String text) {
    final PyStringLiteralExpression expr = createLiteralFromText(text);
    assertNotNull(expr);
    return ReadAction.computeBlocking(() -> {
      final List<String> characters = new ArrayList<>();
      for (Pair<TextRange, String> fragment : expr.getDecodedFragments()) {
        characters.add(fragment.getSecond());
      }
      return characters;
    });
  }

  @Test
  public void testRichStringNodes() {
    final PyStringLiteralExpression string = createLiteralFromText("'foo' 'bar' 'baz'");
    assertEquals(3, string.getStringElements().size());
  }

  @Test
  public void testInterpolationDetection() {
    assertFalse(createLiteralFromText("'''foo'''").isInterpolated());
    assertFalse(createLiteralFromText("f'foo'").isInterpolated());
    assertTrue(createLiteralFromText("f'foo{}'").isInterpolated());
    assertTrue(createLiteralFromText("f'foo{42}' 'bar'").isInterpolated());
    assertTrue(createLiteralFromText("f'foo{42}'").isInterpolated());
  }
}
