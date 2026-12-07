// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.lang.properties;

import com.intellij.lang.properties.parsing.PropertiesLexer;
import com.intellij.lexer.Lexer;
import com.intellij.testFramework.junit5.TestApplication;
import org.jetbrains.annotations.NonNls;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class PropertiesLexerTest {

  private static void doTest(@NonNls String text, @NonNls String[] expectedTokens) {
    Lexer lexer = new PropertiesLexer();
    doTest(text, expectedTokens, lexer);
  }

  private static void doTestHL(@NonNls String text, @NonNls String[] expectedTokens) {
    Lexer lexer = new PropertiesHighlightingLexer();
    doTest(text, expectedTokens, lexer);
  }

  private static void doTest(String text, String[] expectedTokens,Lexer lexer) {
    lexer.start(text);
    int idx = 0;
    while (lexer.getTokenType() != null) {
      if (idx >= expectedTokens.length) fail("Too many tokens");
      String tokenName = lexer.getTokenType().toString();
      String expectedTokenType = expectedTokens[idx++];
      String expectedTokenText = expectedTokens[idx++];
      String tokenText = lexer.getBufferSequence().subSequence(lexer.getTokenStart(), lexer.getTokenEnd()).toString();
      assertEquals(expectedTokenType, tokenName, tokenText);
      assertEquals(expectedTokenText, tokenText, "Token type: " + expectedTokenType);
      lexer.advance();
    }

    if (idx < expectedTokens.length) fail("Not enough tokens");
  }

  @Test
  public void testSimple() {
    doTest("xxx=yyy", new String[]{
      "Properties:KEY_CHARACTERS", "xxx",
      "Properties:KEY_VALUE_SEPARATOR", "=",
      "Properties:VALUE_CHARACTERS", "yyy",
    });
  }

  @Test
  public void testTwoWords() {
    doTest("xxx=yyy zzz", new String[]{
      "Properties:KEY_CHARACTERS", "xxx",
      "Properties:KEY_VALUE_SEPARATOR", "=",
      "Properties:VALUE_CHARACTERS", "yyy zzz",
    });
  }

  @Test
  public void testMulti() {
    doTest("a  b\n \nx\ty", new String[]{
      "Properties:KEY_CHARACTERS", "a",
      "WHITE_SPACE", "  ",
      "Properties:VALUE_CHARACTERS", "b",
      "WHITE_SPACE", "\n \n",
      "Properties:KEY_CHARACTERS", "x",
      "WHITE_SPACE", "\t",
      "Properties:VALUE_CHARACTERS", "y"
    });
  }

  @Test
  public void testIncompleteProperty() {
    doTest("a", new String[]{
      "Properties:KEY_CHARACTERS", "a"
    });
  }

  @Test
  public void testIncompleteProperty2() {
    doTest("a.2=", new String[]{
      "Properties:KEY_CHARACTERS", "a.2",
      "Properties:KEY_VALUE_SEPARATOR", "="
    });
  }

  @Test
  public void testEscaping() {
    doTest("sdlfkjsd\\l\\\\\\:\\=gk   =   s\\nsssd", new String[]{
      "Properties:KEY_CHARACTERS", "sdlfkjsd\\l\\\\\\:\\=gk",
      "WHITE_SPACE", "   ",
      "Properties:KEY_VALUE_SEPARATOR", "=",
      "WHITE_SPACE", "   ",
      "Properties:VALUE_CHARACTERS", "s\\nsssd"
    });
  }

  @Test
  public void testCRLFEscaping() {
    doTest("sdlfkjsdsssd:a\\\nb", new String[]{
      "Properties:KEY_CHARACTERS", "sdlfkjsdsssd",
      "Properties:KEY_VALUE_SEPARATOR", ":",
      "Properties:VALUE_CHARACTERS", "a\\\nb"
    });
  }

  @Test
  public void testCRLFEscapingKey() {
    doTest("x\\\ny:z", new String[]{
      "Properties:KEY_CHARACTERS", "x\\\ny",
      "Properties:KEY_VALUE_SEPARATOR", ":",
      "Properties:VALUE_CHARACTERS", "z"
    });
  }

  @Test
  public void testWhitespace() {
    doTest("x y", new String[]{
      "Properties:KEY_CHARACTERS", "x",
      "WHITE_SPACE", " ",
      "Properties:VALUE_CHARACTERS", "y"
    });
  }
  @Test
  public void testHashInValue() {
    doTest("x=# y", new String[]{
      "Properties:KEY_CHARACTERS", "x",
      "Properties:KEY_VALUE_SEPARATOR", "=",
      "Properties:VALUE_CHARACTERS", "# y"
    });
  }
  @Test
  public void testComments() {
    doTest("#hhhh kkkk \n\n", new String[]{
      "Properties:END_OF_LINE_COMMENT", "#hhhh kkkk ",
      "WHITE_SPACE", "\n\n",
    });
  }
  @Test
  public void testTabs() {
    doTest("install/htdocs/imcms/html/link_editor.jsp/1002 = URL\\n\\\n" +
           "\t\\t\\teller meta_id:", new String[]{
      "Properties:KEY_CHARACTERS", "install/htdocs/imcms/html/link_editor.jsp/1002",
      "WHITE_SPACE", " ",
      "Properties:KEY_VALUE_SEPARATOR", "=",
      "WHITE_SPACE", " ",
      "Properties:VALUE_CHARACTERS", "URL\\n\\\n" + "\t\\t\\teller meta_id:"
    });
  }
  @Test
  public void testIndentedComments() {
    doTest("   #comm1\n#comm2=n\n\t#comm3", new String[]{
      "WHITE_SPACE", "   ",
      "Properties:END_OF_LINE_COMMENT", "#comm1",
      "WHITE_SPACE", "\n",
      "Properties:END_OF_LINE_COMMENT", "#comm2=n",
      "WHITE_SPACE", "\n\t",
      "Properties:END_OF_LINE_COMMENT", "#comm3",
    });
  }

  @Test
  public void testHighlighting() {
    doTestHL("x y", new String[]{
      "Properties:KEY_CHARACTERS", "x",
      "WHITE_SPACE", " ",
      "Properties:VALUE_CHARACTERS", "y"
    });
  }

  @Test
  public void testHighlighting2() {
    doTestHL("x\\n\\kz y", new String[]{
      "Properties:KEY_CHARACTERS", "x",
      "VALID_STRING_ESCAPE_TOKEN", "\\n",
      "VALID_STRING_ESCAPE_TOKEN", "\\k",
      "Properties:KEY_CHARACTERS", "z",
      "WHITE_SPACE", " ",
      "Properties:VALUE_CHARACTERS", "y"
    });
  }

  @Test
  public void testHighlighting3() {
    doTestHL("x  \\uxyzt\\pz\\tp", new String[]{
      "Properties:KEY_CHARACTERS", "x",
      "WHITE_SPACE", "  ",
      "INVALID_UNICODE_ESCAPE_TOKEN", "\\uxyzt",
      "VALID_STRING_ESCAPE_TOKEN", "\\p",
      "Properties:VALUE_CHARACTERS", "z",
      "VALID_STRING_ESCAPE_TOKEN", "\\t",
      "Properties:VALUE_CHARACTERS", "p",
    });
  }
  @Test
  public void testFramingSpaces() {
    doTestHL("\\ x\\ y\\ =\\ z\\ t\\ \\ ", new String[]{
      "VALID_STRING_ESCAPE_TOKEN", "\\ ",
      "Properties:KEY_CHARACTERS", "x",
      "VALID_STRING_ESCAPE_TOKEN", "\\ ",
      "Properties:KEY_CHARACTERS", "y",
      "VALID_STRING_ESCAPE_TOKEN", "\\ ",
      "Properties:KEY_VALUE_SEPARATOR", "=",
      "VALID_STRING_ESCAPE_TOKEN", "\\ ",
      "Properties:VALUE_CHARACTERS", "z",
      "VALID_STRING_ESCAPE_TOKEN", "\\ ",
      "Properties:VALUE_CHARACTERS", "t",
      "VALID_STRING_ESCAPE_TOKEN", "\\ ",
      "VALID_STRING_ESCAPE_TOKEN", "\\ ",
    });
  }
  @Test
  public void testSpecialCharsInValue() {
    doTestHL("xxx=\\ x\\ y\\!\\=\\#\\:\\z", new String[]{
      "Properties:KEY_CHARACTERS", "xxx",
      "Properties:KEY_VALUE_SEPARATOR", "=",
      "VALID_STRING_ESCAPE_TOKEN", "\\ ",
      "Properties:VALUE_CHARACTERS", "x",
      "VALID_STRING_ESCAPE_TOKEN", "\\ ",
      "Properties:VALUE_CHARACTERS", "y",
      "VALID_STRING_ESCAPE_TOKEN", "\\!",
      "VALID_STRING_ESCAPE_TOKEN", "\\=",
      "VALID_STRING_ESCAPE_TOKEN", "\\#",
      "VALID_STRING_ESCAPE_TOKEN", "\\:",
      "VALID_STRING_ESCAPE_TOKEN", "\\z",
    });
  }

}
