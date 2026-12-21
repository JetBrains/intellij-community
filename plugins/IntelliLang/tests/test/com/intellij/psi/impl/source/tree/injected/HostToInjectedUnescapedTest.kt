// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.source.tree.injected

import com.intellij.extapi.psi.ASTWrapperPsiElement
import com.intellij.extapi.psi.PsiFileBase
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.lang.ASTNode
import com.intellij.lang.Language
import com.intellij.lang.LanguageParserDefinitions
import com.intellij.lang.ParserDefinition
import com.intellij.lang.PsiBuilder
import com.intellij.lang.PsiParser
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.lang.injection.MultiHostInjector
import com.intellij.lang.injection.MultiHostRegistrar
import com.intellij.lexer.LexerBase
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.fileTypes.ExtensionFileNameMatcher
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.LanguageFileType
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.openapi.fileTypes.impl.FileTypeManagerImpl
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.util.TextRange
import com.intellij.psi.FileViewProvider
import com.intellij.psi.LiteralTextEscaper
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiLanguageInjectionHost
import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.IFileElementType
import com.intellij.psi.tree.TokenSet
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.fixtures.DefaultLightProjectDescriptor
import com.intellij.testFramework.javaSharedModuleProjectFixture
import com.intellij.testFramework.javaSourceRootCodeInsightFixture
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import javax.swing.Icon

private const val PREFIX_LENGTH = 4

// A host text that starts with this marker gets an escaper that decodes the two-char sequence backslash-n.
private const val ESCAPE_AWARE_MARKER = "ESCX"

// The injector splits a host at this char into two injection places.
private const val PLACE_SEPARATOR = '|'

@TestApplication
class HostToInjectedUnescapedTest {
  companion object {
    private val projectFixture = javaSharedModuleProjectFixture { module ->
      ModuleRootModificationUtil.updateModel(module, DefaultLightProjectDescriptor::addJetBrainsAnnotations)
    }
  }

  private val myFixture by javaSourceRootCodeInsightFixture(projectFixture, PathManager.getHomePath())

  private val project get() = myFixture.project

  @Test
  fun testHostToInjectedUnescaped() {
    setUpFixedPrefixLanguage()

    // The escaper returns the offset in the host element, and it ignores the relevant range.
    assertHostToInjected("PRFXabc",
      4 to 0,
      5 to 1,
      6 to 2,
      7 to 3,
    )
    // Each escape shortens the decoded text. The host offset past the last decoded char must not
    // return an injected offset past the decoded text.
    assertHostToInjected("${ESCAPE_AWARE_MARKER}\\n\\n\\n\\n",
      4 to 0,
      6 to 1,
      8 to 2,
      10 to 3,
      12 to 4,
    )
    // Leading spaces put the host at a non-zero file offset. The host offset is a file offset.
    assertHostToInjected("  PRFXabc",
      6 to 0,
      7 to 1,
      9 to 3,
    )
    assertHostToInjected("  ${ESCAPE_AWARE_MARKER}\\n\\n",
      6 to 0,
      8 to 1,
      10 to 2,
    )
    // Two injection places in one host. Each place has its own range inside the host.
    assertHostToInjected("${ESCAPE_AWARE_MARKER}\\na${PLACE_SEPARATOR}b\\nc",
      4 to 0,
      6 to 1,
      7 to 2,
      8 to 2,
      9 to 3,
      11 to 4,
      12 to 5,
    )
  }

  private fun setUpFixedPrefixLanguage() {
    (FileTypeManager.getInstance() as FileTypeManagerImpl).registerFileType(
      FixedPrefixFileType.INSTANCE,
      listOf(ExtensionFileNameMatcher(FixedPrefixFileType.INSTANCE.defaultExtension)),
      myFixture.testRootDisposable,
      PluginManagerCore.getPlugin(PluginManagerCore.CORE_ID)!!
    )
    LanguageParserDefinitions.INSTANCE.addExplicitExtension(
      FixedPrefixLanguage, FixedPrefixParserDefinition(), myFixture.testRootDisposable
    )
    InjectedLanguageManager.getInstance(project)
      .registerMultiHostInjector(FixedPrefixInjector(), myFixture.testRootDisposable)
  }

  private fun assertHostToInjected(hostText: String, vararg mappings: Pair<Int, Int>) {
    val psiFile = myFixture.configureByText(FixedPrefixFileType.INSTANCE, hostText)
    val host = PsiTreeUtil.findChildOfType(psiFile, FixedPrefixHost::class.java)!!

    var injectedFile: PsiFile? = null
    InjectedLanguageManager.getInstance(project).enumerate(host) { psi, _ -> injectedFile = psi }
    assertNotNull(injectedFile, "Injection should be created")

    runReadActionBlocking {
      val documentWindow = InjectedLanguageUtil.getDocumentWindow(injectedFile!!)!!
      for ((hostOffset, expectedInjected) in mappings) {
        assertEquals(
          expectedInjected,
          InjectedLanguageUtil.hostToInjectedUnescaped(documentWindow, hostOffset),
          "hostOffset=$hostOffset"
        )
      }
    }
  }
}

private object FixedPrefixLanguage : Language("FixedPrefix")

private class FixedPrefixFileType private constructor() : LanguageFileType(FixedPrefixLanguage) {
  override fun getName(): String = "FixedPrefix"
  override fun getDescription(): String = "Fixed prefix test file type"
  override fun getDefaultExtension(): String = "fxpfx"
  override fun getIcon(): Icon? = null

  companion object {
    @JvmField
    val INSTANCE = FixedPrefixFileType()
  }
}

private class FixedPrefixFile(viewProvider: FileViewProvider) : PsiFileBase(viewProvider, FixedPrefixLanguage) {
  override fun getFileType() = FixedPrefixFileType.INSTANCE
}

private object FixedPrefixFileElementType : IFileElementType("FixedPrefixFile", FixedPrefixLanguage)
private val FIXED_PREFIX_PADDING = IElementType("FIXED_PREFIX_PADDING", FixedPrefixLanguage)
private val FIXED_PREFIX_TOKEN = IElementType("FIXED_PREFIX_TOKEN", FixedPrefixLanguage)
private val FIXED_PREFIX_CONTENT = IElementType("FIXED_PREFIX_CONTENT", FixedPrefixLanguage)

private class FixedPrefixLexer : LexerBase() {
  private var buffer: CharSequence = ""
  private var end = 0
  private var position = 0
  private var tokenEnd = 0

  override fun start(buffer: CharSequence, startOffset: Int, endOffset: Int, initialState: Int) {
    this.buffer = buffer
    this.end = endOffset
    this.position = startOffset
    locateTokenEnd()
  }

  // The leading spaces are one padding token, and the rest of the text is one token.
  private fun locateTokenEnd() {
    var spacesEnd = position
    while (spacesEnd < end && buffer[spacesEnd] == ' ') spacesEnd++
    tokenEnd = if (spacesEnd > position) spacesEnd else end
  }

  override fun getState() = 0
  override fun getTokenType(): IElementType? = when {
    position >= end -> null
    buffer[position] == ' ' -> FIXED_PREFIX_PADDING
    else -> FIXED_PREFIX_TOKEN
  }
  override fun getTokenStart() = position
  override fun getTokenEnd() = tokenEnd
  override fun advance() {
    position = tokenEnd
    locateTokenEnd()
  }
  override fun getBufferSequence() = buffer
  override fun getBufferEnd() = end
}

private class FixedPrefixParser : PsiParser {
  override fun parse(root: IElementType, builder: PsiBuilder): ASTNode {
    val fileMarker = builder.mark()
    if (builder.tokenType == FIXED_PREFIX_PADDING) builder.advanceLexer()
    if (!builder.eof()) {
      val contentMarker = builder.mark()
      builder.advanceLexer()
      contentMarker.done(FIXED_PREFIX_CONTENT)
    }
    fileMarker.done(root)
    return builder.treeBuilt
  }
}

private class FixedPrefixParserDefinition : ParserDefinition {
  override fun createLexer(project: Project?) = FixedPrefixLexer()
  override fun createParser(project: Project?) = FixedPrefixParser()
  override fun getFileNodeType() = FixedPrefixFileElementType
  override fun getCommentTokens(): TokenSet = TokenSet.EMPTY
  override fun getStringLiteralElements(): TokenSet = TokenSet.EMPTY

  override fun createElement(node: ASTNode): PsiElement {
    if (node.elementType == FIXED_PREFIX_CONTENT) return FixedPrefixHost(node)
    return ASTWrapperPsiElement(node)
  }

  override fun createFile(viewProvider: FileViewProvider) = FixedPrefixFile(viewProvider)
}

private class FixedPrefixHost(node: ASTNode) : ASTWrapperPsiElement(node), PsiLanguageInjectionHost {
  override fun isValidHost() = true
  override fun updateText(text: String): PsiLanguageInjectionHost = throw UnsupportedOperationException()
  override fun createLiteralTextEscaper(): LiteralTextEscaper<FixedPrefixHost> = FixedPrefixEscaper(this)
}

private class FixedPrefixEscaper(host: FixedPrefixHost) : LiteralTextEscaper<FixedPrefixHost>(host) {
  private val escapeAware = host.text.startsWith(ESCAPE_AWARE_MARKER)

  override fun getRelevantTextRange(): TextRange =
    TextRange.create(PREFIX_LENGTH, myHost.textLength)

  override fun decode(rangeInsideHost: TextRange, outChars: StringBuilder): Boolean {
    val raw = rangeInsideHost.substring(myHost.text)
    outChars.append(if (escapeAware) unescape(raw).first else raw)
    return true
  }

  // The offset is relative to the host element. The escaper returns -1 past the last decoded char.
  override fun getOffsetInHost(offsetInDecoded: Int, rangeInsideHost: TextRange): Int {
    if (!escapeAware) return offsetInDecoded + PREFIX_LENGTH
    val rawStarts = unescape(rangeInsideHost.substring(myHost.text)).second
    return if (offsetInDecoded < rawStarts.size) rangeInsideHost.startOffset + rawStarts[offsetInDecoded] else -1
  }

  override fun isOneLine(): Boolean = true
}

// Returns the decoded text and the raw index of each decoded char. The last index is the raw length.
private fun unescape(raw: String): Pair<String, IntArray> {
  val decoded = StringBuilder()
  val rawStarts = ArrayList<Int>()
  var i = 0
  while (i < raw.length) {
    rawStarts.add(i)
    if (raw[i] == '\\' && i + 1 < raw.length && raw[i + 1] == 'n') {
      decoded.append('\n')
      i += 2
    }
    else {
      decoded.append(raw[i])
      i++
    }
  }
  rawStarts.add(raw.length)
  return decoded.toString() to rawStarts.toIntArray()
}

private class FixedPrefixInjector : MultiHostInjector {
  override fun getLanguagesToInject(registrar: MultiHostRegistrar, context: PsiElement) {
    if (context !is FixedPrefixHost) return
    if (context.textLength <= PREFIX_LENGTH) return
    registrar.startInjecting(PlainTextLanguage.INSTANCE)
    val separator = context.text.indexOf(PLACE_SEPARATOR)
    if (separator < 0) {
      registrar.addPlace(null, null, context, TextRange(PREFIX_LENGTH, context.textLength))
    }
    else {
      registrar.addPlace(null, null, context, TextRange(PREFIX_LENGTH, separator))
      registrar.addPlace(null, null, context, TextRange(separator + 1, context.textLength))
    }
    registrar.doneInjecting()
  }

  override fun elementsToInjectIn(): List<Class<out PsiElement>> = listOf(FixedPrefixHost::class.java)
}
