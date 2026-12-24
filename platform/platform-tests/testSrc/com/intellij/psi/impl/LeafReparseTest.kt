// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl

import com.intellij.extapi.psi.ASTWrapperPsiElement
import com.intellij.extapi.psi.PsiFileBase
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.lang.ASTFactory
import com.intellij.lang.ASTNode
import com.intellij.lang.Language
import com.intellij.lang.LanguageParserDefinitions
import com.intellij.lang.ParserDefinition
import com.intellij.lang.PsiBuilder
import com.intellij.lang.PsiParser
import com.intellij.lexer.Lexer
import com.intellij.lexer.LexerBase
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileTypes.ExtensionFileNameMatcher
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.LanguageFileType
import com.intellij.openapi.fileTypes.impl.FileTypeManagerImpl
import com.intellij.openapi.project.Project
import com.intellij.psi.FileViewProvider
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.TokenType
import com.intellij.psi.impl.source.tree.LeafElement
import com.intellij.psi.impl.source.tree.canReplaceLeafInNode
import com.intellij.psi.impl.source.tree.canReplaceToken
import com.intellij.psi.impl.source.tree.nextTokenText
import com.intellij.psi.impl.source.tree.previousTokenTexts
import com.intellij.psi.impl.source.tree.reparseLeafWithLexerCheck
import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.IFileElementType
import com.intellij.psi.tree.IReparseableLeafElementType
import com.intellij.psi.tree.TokenSet
import com.intellij.testFramework.ChildrenReparseTestSupport
import com.intellij.testFramework.ChildrenReparseTestSupport.Replacement
import com.intellij.testFramework.ChildrenReparseTestSupport.Companion.createFileWithDocument
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import javax.swing.Icon
import kotlin.time.Duration.Companion.seconds

/**
 * Tests the leaf reparse helpers of `LeafReparse.kt` and the leaf reparse of [BlockSupportImpl] with a small test language.
 * The language has words, numbers, strings, comments from `#` to the line end, groups in parentheses, and one-char punctuation.
 * A word and a number get a new text through [reparseLeafWithLexerCheck]. A comment gets it without a copy of the new text.
 */
@TestApplication
class LeafReparseTest {
  private val project: Project get() = projectFixture.get()

  @BeforeEach
  fun registerLanguage(@TestDisposable disposable: Disposable) {
    LanguageParserDefinitions.INSTANCE.addExplicitExtension(WordLanguage, WordParserDefinition(), disposable)
    // The structure check of a commit parses the text again by the file type of the file name.
    (FileTypeManager.getInstance() as FileTypeManagerImpl).registerFileType(
      WordFileType, listOf(ExtensionFileNameMatcher(WordFileType.defaultExtension)), disposable,
      PluginManagerCore.getPlugin(PluginManagerCore.CORE_ID)!!)
  }

  @Test
  fun canReplaceTokenAcceptsTheSameToken() {
    assertTrue(canReplaceToken(WordLexer(), WORD, listOf("("), "abc", ")"))
  }

  @Test
  fun canReplaceTokenRefusesAnotherTokenType() {
    assertFalse(canReplaceToken(WordLexer(), WORD, listOf("("), "1", ")"))
  }

  @Test
  fun canReplaceTokenRefusesAMergeWithThePreviousToken() {
    // In "12x", the lexer reads "12" as one number, so the new text does not start a token.
    assertFalse(canReplaceToken(WordLexer(), WORD, listOf("1"), "2x", ""))
  }

  @Test
  fun canReplaceTokenRefusesAMergeWithTheNextToken() {
    assertFalse(canReplaceToken(WordLexer(), WORD, listOf(" "), "ab", "c"))
  }

  @Test
  fun canReplaceTokenRefusesTwoTokens() {
    assertFalse(canReplaceToken(WordLexer(), WORD, emptyList(), "a b", ""))
  }

  @Test
  fun canReplaceTokenRefusesAMergeOfThePreviousTokens() {
    // The lexer reads "ab" as one word, so "a" and "b" are not the two previous tokens.
    assertFalse(canReplaceToken(WordLexer(), PUNCT, listOf("a", "b"), "+", ""))
  }

  @Test
  fun previousTokenTextsGivesTheTokensBeforeTheLeaf() = onEdt {
    val file = createFile("(foo) bar baz")
    val leaf = file.node.findLeafElementAt(10)!!
    assertEquals("baz", leaf.text)
    assertEquals(listOf("bar", " "), previousTokenTexts(leaf, 2))
    assertEquals(listOf(")", " ", "bar", " "), previousTokenTexts(leaf, 4))
  }

  @Test
  fun previousTokenTextsStopsAtTheFileStart() = onEdt {
    val file = createFile("a b")
    assertEquals(listOf("a", " "), previousTokenTexts(file.node.findLeafElementAt(2)!!, 5))
    assertEquals(emptyList<CharSequence>(), previousTokenTexts(file.node.findLeafElementAt(0)!!, 5))
  }

  @Test
  fun nextTokenTextGivesTheCharsOverTheNextTokens() = onEdt {
    val file = createFile("a b cd")
    val leaf = file.node.findLeafElementAt(0)!!
    // A lexer can read past the next token to find the end of a token, so the text holds more than the next token.
    assertEquals(" b c", nextTokenText(leaf, 4).toString())
    assertEquals(" b cd", nextTokenText(leaf, 64).toString())
    assertEquals("", nextTokenText(file.node.findLeafElementAt(5)!!, 64).toString())
  }

  @Test
  fun canReplaceLeafInNodeAcceptsTheSameTokens() = onEdt {
    val file = createFile("x (a 1 b)")
    val group = file.node.findLeafElementAt(3)!!.treeParent
    assertTrue(canReplaceLeafInNode(WordLexer(), group, file.node.findLeafElementAt(5)!!, "42"))
  }

  @Test
  fun canReplaceLeafInNodeRefusesOtherTokens() = onEdt {
    val file = createFile("x (a 1 b)")
    val group = file.node.findLeafElementAt(3)!!.treeParent
    assertFalse(canReplaceLeafInNode(WordLexer(), group, file.node.findLeafElementAt(5)!!, "4 2"))
    assertFalse(canReplaceLeafInNode(WordLexer(), group, file.node.findLeafElementAt(5)!!, "a"))
  }

  @Test
  fun canReplaceLeafInNodeRefusesAMergeWithTheTokenAfterTheNode() = onEdt {
    val file = createFile("(x\"a\")")
    val word = file.node.findLeafElementAt(1)!!
    assertEquals("x", word.text)
    // The word is the last leaf of the node. With "r", the lexer reads a raw string that starts at the word.
    assertFalse(canReplaceLeafInNode(WordLexer(), word, word, "r"))
    assertTrue(canReplaceLeafInNode(WordLexer(), word, word, "y"))
  }

  @Test
  fun canReplaceLeafInNodeSkipsTheLeavesThatTheCallerSkips() = onEdt {
    val file = createFile("(a 1)")
    val group = file.node.firstChildNode
    val number = file.node.findLeafElementAt(3)!!
    // The skip rule accepts a leaf of another type than the token of the lexer.
    val retyped = WordLexerWithRetypedSpace()
    assertFalse(canReplaceLeafInNode(retyped, group, number, "2"))
    assertTrue(canReplaceLeafInNode(retyped, group, number, "2") { it.elementType == TokenType.WHITE_SPACE })
  }

  @Test
  fun aLeafGetsACopyOfTheDocumentText() = onEdt {
    val file = createFile("x #c\ny")
    commit(file) { it.insertString(4, "d") }
    val comment = file.node.findLeafElementAt(3)!!
    assertEquals("#cd", comment.text)
    // A view of the document text keeps the whole document text reachable.
    assertInstanceOf(String::class.java, (comment as LeafElement).chars)
  }

  @Test
  fun bruteForceGivesTheTreeOfAFullParse() = onEdt {
    val support = ChildrenReparseTestSupport(project, open = { text, _ -> createFile(text) }, editor = { error("no editor") },
                                             defaultFileName = "a.words")
    val result = support.bruteForce(listOf("ab (1 cd)#e\nf2 3", "a1(b)c #\n#d", "x\"a\" r\"b\""), chars = "a1r\" (#\n")
    result.assertNoProblem()
    assertTrue(result.count(ChildrenReparseTestSupport.LEAF) > 50) { "too few leaf reparses: ${result.kinds}" }
  }

  @Test
  fun randomReplacementsGiveTheTreeOfAFullParse() = onEdt {
    val support = ChildrenReparseTestSupport(project, open = { text, _ -> createFile(text) }, editor = { error("no editor") },
                                             defaultFileName = "a.words")
    val result = support.randomReplacements(listOf("ab (1 cd)#e\nf2 3", "a1(b)c #\n#d", "x\"a\" r\"b\""), chars = "a1r\" (#\n")
    assertTrue(result.count(ChildrenReparseTestSupport.LEAF) > 0) { "no leaf reparse: ${result.kinds}" }
  }

  @Test
  fun replayedReplacementsGiveTheTreeOfAFullParse() = onEdt {
    val support = ChildrenReparseTestSupport(project, open = { text, _ -> createFile(text) }, editor = { error("no editor") },
                                             defaultFileName = "a.words")
    support.checkReplacements("ab (1 cd)#e\nf2 3", "a.words",
                              listOf(Replacement(0, 2, "xyz")),
                              listOf(Replacement(4, 4, "(("), Replacement(0, 1, "")))
  }

  private fun createFile(text: String): PsiFile {
    val file = createFileWithDocument(project, "a.words", text)
    assertEquals(WordLanguage, file.language)
    return file
  }

  private fun commit(file: PsiFile, change: (Document) -> Unit) {
    val documentManager = PsiDocumentManager.getInstance(project)
    val document = documentManager.getDocument(file)!!
    WriteCommandAction.runWriteCommandAction(project) { change(document) }
    documentManager.commitDocument(document)
  }

  private fun onEdt(action: () -> Unit) {
    timeoutRunBlocking(60.seconds) {
      withContext(Dispatchers.EDT) { action() }
    }
  }

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }
}

private object WordLanguage : Language("LeafReparseTestWords")

/** A word or a number leaf. It gets a new text if the lexer reads the new text as the same token between the same neighbors. */
private class WordLeafType(debugName: String) : IElementType(debugName, WordLanguage), IReparseableLeafElementType<ASTNode> {
  override fun reparseLeaf(leaf: ASTNode, newText: CharSequence): ASTNode? =
    // The lexer reads one char after a word or a number to find its end.
    reparseLeafWithLexerCheck(leaf, newText, previousTokenCount = 1, suffixLookahead = 1) { previous, suffix ->
      canReplaceToken(WordLexer(), this, previous, newText, suffix)
    }
}

/** A comment leaf. It gets a new text without a copy, so the test sees the text that the platform gives. */
private class CommentLeafType : IElementType("COMMENT", WordLanguage), IReparseableLeafElementType<ASTNode> {
  override fun reparseLeaf(leaf: ASTNode, newText: CharSequence): ASTNode? =
    if (newText.startsWith("#") && newText.none { it == '\n' || it == '\r' }) ASTFactory.leaf(this, newText) else null
}

private val WORD = WordLeafType("WORD")
private val NUMBER = WordLeafType("NUMBER")
private val COMMENT = CommentLeafType()
private val STRING = IElementType("STRING", WordLanguage)
private val PUNCT = IElementType("PUNCT", WordLanguage)
private val SPACE = IElementType("SPACE", WordLanguage)
private val GROUP = IElementType("GROUP", WordLanguage)
private val WORD_FILE = IFileElementType("WORD_FILE", WordLanguage)

private open class WordLexer : LexerBase() {
  private var buffer: CharSequence = ""
  private var end = 0
  private var tokenStart = 0
  private var tokenEnd = 0
  private var type: IElementType? = null

  override fun start(buffer: CharSequence, startOffset: Int, endOffset: Int, initialState: Int) {
    this.buffer = buffer
    end = endOffset
    tokenEnd = startOffset
    advance()
  }

  override fun advance() {
    tokenStart = tokenEnd
    if (tokenStart >= end) {
      type = null
      return
    }
    val char = buffer[tokenStart]
    type = when {
      char == '"' || char == 'r' && tokenStart + 1 < end && buffer[tokenStart + 1] == '"' -> scanString()
      char.isLetter() || char == '_' -> scan(WORD) { it.isLetterOrDigit() || it == '_' }
      char.isDigit() -> scan(NUMBER) { it.isDigit() }
      char.isWhitespace() -> scan(whiteSpaceType()) { it.isWhitespace() }
      char == '#' -> scan(COMMENT) { it != '\n' && it != '\r' }
      else -> {
        tokenEnd = tokenStart + 1
        PUNCT
      }
    }
  }

  protected open fun whiteSpaceType(): IElementType = TokenType.WHITE_SPACE

  /** Reads a string up to its closing quote. A raw string starts with `r`, as in Python. */
  private fun scanString(): IElementType {
    tokenEnd = buffer.indexOf('"', buffer.indexOf('"', tokenStart) + 1).let { if (it < 0 || it >= end) end else it + 1 }
    return STRING
  }

  private inline fun scan(type: IElementType, continues: (Char) -> Boolean): IElementType {
    tokenEnd = tokenStart + 1
    while (tokenEnd < end && continues(buffer[tokenEnd])) tokenEnd++
    return type
  }

  override fun getState(): Int = 0
  override fun getTokenType(): IElementType? = type
  override fun getTokenStart(): Int = tokenStart
  override fun getTokenEnd(): Int = tokenEnd
  override fun getBufferSequence(): CharSequence = buffer
  override fun getBufferEnd(): Int = end
}

/** Gives whitespace another token type than the leaf of the tree has. */
private class WordLexerWithRetypedSpace : WordLexer() {
  override fun whiteSpaceType(): IElementType = SPACE
}

private class WordParserDefinition : ParserDefinition {
  override fun createLexer(project: Project?): Lexer = WordLexer()
  override fun createParser(project: Project?): PsiParser = WordParser()
  override fun getFileNodeType(): IFileElementType = WORD_FILE
  override fun getCommentTokens(): TokenSet = TokenSet.create(COMMENT)
  override fun getStringLiteralElements(): TokenSet = TokenSet.EMPTY
  override fun createElement(node: ASTNode): PsiElement = ASTWrapperPsiElement(node)
  override fun createFile(viewProvider: FileViewProvider): PsiFile = WordFile(viewProvider)
}

/** Parses each `(` up to its `)` as a group, and each other token as a leaf of the file. */
private class WordParser : PsiParser {
  override fun parse(root: IElementType, builder: PsiBuilder): ASTNode {
    val file = builder.mark()
    val groups = ArrayList<PsiBuilder.Marker>()
    while (!builder.eof()) {
      val text = builder.tokenText
      if (text == "(") groups.add(builder.mark())
      builder.advanceLexer()
      if (text == ")" && groups.isNotEmpty()) groups.removeLast().done(GROUP)
    }
    groups.asReversed().forEach { it.done(GROUP) }
    file.done(root)
    return builder.treeBuilt
  }
}

private class WordFile(viewProvider: FileViewProvider) : PsiFileBase(viewProvider, WordLanguage) {
  override fun getFileType(): FileType = WordFileType
}

private object WordFileType : LanguageFileType(WordLanguage) {
  override fun getName(): String = "LeafReparseTestWords"
  override fun getDescription(): String = "Words of LeafReparseTest"
  override fun getDefaultExtension(): String = "words"
  override fun getIcon(): Icon? = null
}
