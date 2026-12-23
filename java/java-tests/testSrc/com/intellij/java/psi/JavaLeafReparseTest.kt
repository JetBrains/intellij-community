// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.psi

import com.intellij.lang.ASTNode
import com.intellij.lang.java.JavaLanguage
import com.intellij.openapi.application.EDT
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.impl.BlockSupportImpl
import com.intellij.psi.impl.ChangedPsiRangeUtil
import com.intellij.psi.impl.DebugUtil
import com.intellij.psi.impl.source.PsiFileImpl
import com.intellij.psi.impl.source.tree.LeafElement
import com.intellij.psi.tree.IReparseableLeafElementType
import com.intellij.testFramework.ChildrenReparseTestSupport
import com.intellij.testFramework.ChildrenReparseTestSupport.Companion.createFileWithDocument
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds

/**
 * An identifier, literal or comment leaf of a Java file gets a new text without a reparse of the file.
 * The condition is that the lexer reads the new text as the same token, see [com.intellij.java.syntax.lexer.canReplaceJavaToken].
 * The direct tests call the check on a leaf. The typing tests compare the tree after each edit with a new parse.
 */
@TestApplication
class JavaLeafReparseTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)

  @Test
  fun testIdentifierAcceptsAChar() = onEdt {
    assertAccepts("class A { int fi<caret>eld; }", "fixeld")
  }

  @Test
  fun testIdentifierRefusesAKeyword() = onEdt {
    assertRefuses("class A { void m() { in<caret> x; } }", "int")
  }

  @Test
  fun testIdentifierRefusesAContextualKeyword() = onEdt {
    // The parser reads "record" before an identifier as the start of a record.
    assertRefuses("class A { recor<caret> R() {} }", "record")
  }

  @Test
  fun testIdentifierRefusesTheChangeOfAContextualKeyword() = onEdt {
    // In an expression, "var" is an identifier leaf. In a declaration, the parser makes it a keyword.
    assertRefuses("class A { int m(int var) { return var<caret> + 1; } }", "vars")
  }

  @Test
  fun testIdentifierRefusesTheStartOfNonSealed() = onEdt {
    assertRefuses("class A { no<caret> x; }", "non")
  }

  @Test
  fun testIdentifierRefusesAMergeWithTheNextToken() = onEdt {
    // "a" and "1" are two tokens only after a space; without the space, "a1" is one identifier.
    assertRefuses("class A { int a<caret> = 1; }", "a1 ")
  }

  @Test
  fun testIdentifierInADocCommentIsRefused() = onEdt {
    assertRefuses("/** {@link Fo<caret>o} */ class A {}", "Foxo")
  }

  @Test
  fun testIdentifierInAModuleInfoIsRefused() = onEdt {
    assertRefuses("module a.b<caret> {}", "bc", "module-info.java")
  }

  @Test
  fun testIntegerAcceptsADigit() = onEdt {
    assertAccepts("class A { int x = 1<caret>; }", "12")
  }

  @Test
  fun testIntegerRefusesATypeChange() = onEdt {
    assertRefuses("class A { long x = 1<caret>; }", "1L")
  }

  @Test
  fun testIntegerRefusesAMergeWithTheNextChars() = onEdt {
    // "1" and "+" are two tokens, but "1e+5" is one number.
    assertRefuses("class A { double x = 1<caret>+5; }", "1e")
  }

  @Test
  fun testStringAcceptsAChar() = onEdt {
    assertAccepts("class A { String s = \"val<caret>ue\"; }", "\"valxue\"")
  }

  @Test
  fun testStringRefusesAQuote() = onEdt {
    assertRefuses("class A { String s = \"val<caret>ue\"; }", "\"val\"ue\"")
  }

  @Test
  fun testStringRefusesABackslashBeforeTheQuote() = onEdt {
    assertRefuses("class A { String s = \"value<caret>\"; }", "\"value\\\"")
  }

  @Test
  fun testStringRefusesATemplateStart() = onEdt {
    assertRefuses("class A { String s = \"a<caret>b\"; }", "\"a\\{b\"")
  }

  @Test
  fun testTextBlockAcceptsALineBreak() = onEdt {
    assertAccepts("class A { String s = \"\"\"\n  ab<caret>c\"\"\"; }", "\"\"\"\n  ab\n  c\"\"\"")
  }

  @Test
  fun testLineCommentAcceptsAChar() = onEdt {
    assertAccepts("class A { // c<caret>\n}", "// cx")
  }

  @Test
  fun testLineCommentRefusesADocCommentStart() = onEdt {
    assertRefuses("class A { //<caret> c\n}", "/// c")
  }

  @Test
  fun testLineCommentRefusesABackslashAtTheEnd() = onEdt {
    // A backslash before a unicode escape after the leaf makes the escape a plain backslash and a 'u'.
    assertRefuses("class A { // c<caret>\n}", "// c\\")
  }

  @Test
  fun testBlockCommentAcceptsAChar() = onEdt {
    assertAccepts("class A { /* c<caret> */ }", "/* cx */")
  }

  @Test
  fun testBlockCommentRefusesAnOpenEnd() = onEdt {
    assertRefuses("class A { /* c<caret> */ }", "/* c *")
  }

  @Test
  fun testBlockCommentRefusesADocCommentStart() = onEdt {
    assertRefuses("class A { /*<caret> c */ }", "/** c */")
  }

  @Test
  fun testBlockCommentRefusesItsFirstLineBreak() = onEdt {
    // A declaration without ';' is parsed again up to its last line break, also one inside a comment.
    assertRefuses("class A { /* c<caret> */ }", "/* c\n */")
  }

  @Test
  fun testBlockCommentRefusesTheRemovalOfItsLastLineBreak() = onEdt {
    assertRefuses("class A { /* c\n<caret> */ }", "/* c */")
  }

  @Test
  fun testTypingALineBreakInACommentOfADeclarationWithoutSemicolon() = onEdt {
    checkTyping("class A {\n  String /* c<caret> */ s t;\n}", "\n", leafReparse = false)
  }

  @Test
  fun testTypingALineBreakInAMultiLineCommentOfADeclarationWithoutSemicolon() = onEdt {
    checkTyping("class A {\n  String /* b\n c<caret> */ s t;\n}", "\n", leafReparse = true)
  }

  @Test
  fun testTokenAfterAnUnparsedCodeBlockAcceptsAChar() = onEdt {
    assertAccepts("class A { void m() { int x = 1; }int fi<caret>eld; }", "fixeld")
  }

  @Test
  fun testTokenBeforeAnUnparsedCodeBlockAcceptsAChar() = onEdt {
    assertAccepts("class A { void m<caret>(){ int x = 1; } }", "mx")
  }

  @Test
  fun testTypingInAFieldName() = onEdt {
    checkTyping("class A { int fi<caret>eld = 1; void m() {} }", "xyz", leafReparse = true)
  }

  @Test
  fun testTypingInAString() = onEdt {
    checkTyping("class A { void m() { String s = \"val<caret>ue\"; } }", "x y", leafReparse = true)
  }

  @Test
  fun testTypingAQuoteInAString() = onEdt {
    checkTyping("class A { void m() { String s = \"val<caret>ue\"; } }", "\"", leafReparse = false)
  }

  @Test
  fun testTypingInANumber() = onEdt {
    checkTyping("class A { double x = 2<caret>; }", "5", leafReparse = true)
  }

  @Test
  fun testTypingAnExponentInANumber() = onEdt {
    // "2e" is a double literal, not an integer literal.
    checkTyping("class A { double x = 2<caret>; }", "e", leafReparse = false)
  }

  @Test
  fun testTypingInAComment() = onEdt {
    checkTyping("class A {\n  // c<caret>\n  int x;\n}", " more", leafReparse = true)
  }

  @Test
  fun testTypingAContextualKeyword() = onEdt {
    checkTyping("class A { void m() { yiel<caret> x; } }", "d", leafReparse = false)
  }

  /**
   * Makes random scenarios of replacements of many chars and commits in the samples, and compares each tree with a new parse.
   * The samples have each leaf type of the leaf reparse, lazy code blocks and an error.
   */
  @Test
  fun testRandomReplacementsGiveTheTreeOfAFullParse() = onEdt {
    val project = myFixture.project
    val support = ChildrenReparseTestSupport(project, open = { text, fileName -> createFileWithDocument(project, fileName, text) },
                                             editor = { error("no editor") }, defaultFileName = "A.java")
    val samples = listOf(
      "class A {\n  int f = 12;\n  void m(String s) {\n    s = \"ab\" + 'c';\n  }\n  // one\n  /* two */ void n() { m(\"x\"); }\n}\n",
      "class B extends A {\n  int[] a = {1, 2};\n  void m() { if (a.length > 0) { return; } else { a = null; } }\n}\n",
      "class C {\n  void m() { int x = ; foo(1 2); }\n  int g\n}\n",
    )
    val result = support.randomReplacements(samples, chars = "a1 ;{}()\"'/*\n=")
    assertTrue(result.count(ChildrenReparseTestSupport.LEAF) > 0, "no leaf reparse: ${result.kinds}")
    assertTrue(result.count(ChildrenReparseTestSupport.NODE) > 0, "no code block reparse: ${result.kinds}")
  }

  private fun assertAccepts(text: String, newText: String, fileName: String = "A.java") {
    val leaf = leafAtCaret(text, fileName)
    val newLeaf = reparse(leaf, newText)
    assertNotNull(newLeaf, "the leaf must get the text $newText")
    assertEquals(newText, newLeaf!!.text)
    assertEquals(leaf.elementType, newLeaf.elementType)
  }

  private fun assertRefuses(text: String, newText: String, fileName: String = "A.java") {
    assertNull(reparse(leafAtCaret(text, fileName), newText), "the leaf must not get the text $newText")
  }

  private fun reparse(leaf: ASTNode, newText: String): ASTNode? {
    @Suppress("UNCHECKED_CAST")
    val type = leaf.elementType as IReparseableLeafElementType<ASTNode>
    return type.reparseLeaf(leaf, newText)
  }

  private fun leafAtCaret(text: String, fileName: String): ASTNode {
    myFixture.configureByText(fileName, text)
    // The caret is after a char of the leaf, so the leaf holds the char before the caret.
    return myFixture.file.findElementAt(myFixture.caretOffset - 1)!!.node
  }

  /**
   * Types [typedText] at the caret, one char at a time.
   * Before each char, it checks that the platform reparses only the leaf at the caret, if [leafReparse] is true.
   * After each char, it compares the tree with a new parse of the text.
   */
  private fun checkTyping(text: String, typedText: String, leafReparse: Boolean) {
    myFixture.configureByText("A.java", text)
    val file = myFixture.file
    for (char in typedText) {
      assertEquals(leafReparse, reparsesLeaf(file, char), "the leaf reparse of '$char'")
      myFixture.type(char)
      PsiDocumentManager.getInstance(myFixture.project).commitDocument(myFixture.editor.document)
      PsiTestUtil.checkFileStructure(file)
      val fresh = PsiFileFactory.getInstance(myFixture.project).createFileFromText("Fresh.java", JavaLanguage.INSTANCE, file.text)
      assertEquals(treeText(fresh), treeText(file), "the tree after typing '$char'")
    }
  }

  /** Returns true if the platform reparses only a leaf when [char] is inserted at the caret. */
  private fun reparsesLeaf(file: PsiFile, char: Char): Boolean {
    val offset = myFixture.caretOffset
    val newText = StringBuilder(file.text).insert(offset, char)
    val fileImpl = file as PsiFileImpl
    val changedRange = ChangedPsiRangeUtil.getChangedPsiRange(file, fileImpl.treeElement!!, newText)
    assertNotNull(changedRange, "the text must change")
    val replaced = BlockSupportImpl.reparseIncrementally(fileImpl, file.node, changedRange!!, newText)
    return replaced?.oldNode is LeafElement
  }

  /** The tree of [file] without its first line, which holds the file name. */
  private fun treeText(file: PsiFile): String = DebugUtil.psiToString(file, false).substringAfter('\n')

  /** Runs [action] on the EDT. The first typing test of a run warms up the typing path, which can take more than 10 s. */
  private fun onEdt(action: () -> Unit) {
    timeoutRunBlocking(60.seconds) {
      withContext(Dispatchers.EDT) { action() }
    }
  }
}
