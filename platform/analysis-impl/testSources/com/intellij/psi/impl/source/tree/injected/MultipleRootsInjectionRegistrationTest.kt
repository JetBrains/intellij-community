// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.source.tree.injected

import com.intellij.extapi.psi.ASTWrapperPsiElement
import com.intellij.extapi.psi.PsiFileBase
import com.intellij.lang.ASTNode
import com.intellij.lang.Language
import com.intellij.lang.LanguageExtensionPoint
import com.intellij.lang.LanguageParserDefinitions
import com.intellij.lang.ParserDefinition
import com.intellij.lang.PsiParser
import com.intellij.lang.injection.InjectedFileCustomizer
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.lang.injection.MultiHostInjector
import com.intellij.lang.injection.MultiHostRegistrar
import com.intellij.lexer.DummyLexer
import com.intellij.lexer.Lexer
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.AbstractFileViewProvider
import com.intellij.psi.FileViewProvider
import com.intellij.psi.FileViewProviderFactory
import com.intellij.psi.LanguageFileViewProviders
import com.intellij.psi.MultiplePsiFilesPerDocumentFileViewProvider
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiLanguageInjectionHost
import com.intellij.psi.PsiManager
import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.IFileElementType
import com.intellij.psi.tree.TokenSet
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.containers.ContainerUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class MultipleRootsInjectionRegistrationTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  @Test
  fun `the host publishes a multi-root injected file only with all its roots`(@TestDisposable disposable: Disposable) {
    val project = projectFixture.get()
    registerTemplateInjection(project, disposable)

    val hostFile = PsiFileFactory.getInstance(project).createFileFromText("host.txt", HostLanguage, "template text", true, false)
    val customizer = PublishedRootsRecorder(project, hostFile)
    for (language in listOf(TemplateLanguage, DataLanguage)) {
      val bean = LanguageExtensionPoint<InjectedFileCustomizer>(language.id, customizer)
      bean.pluginDescriptor = DefaultPluginDescriptor("IJPL263808")
      INJECTED_FILE_CUSTOMIZER_EP.point.registerExtension(bean, disposable)
    }

    runReadActionBlocking {
      val host = PsiTreeUtil.findChildOfType(hostFile, PsiComment::class.java) as PsiLanguageInjectionHost
      InjectedLanguageManager.getInstance(project).enumerate(host) { _, _ -> }
    }

    assertEquals(TemplateLanguage, customizer.firstProviderLanguage, "The view provider must give the template language first")
    assertEquals(listOf(setOf(TemplateLanguage, DataLanguage)), customizer.publishedRoots.distinct(),
                 "The host must publish the injected file only with all its roots")
  }

  @Test
  fun `a commit reparses each root of a multi-root injected file into its own tree`(@TestDisposable disposable: Disposable) {
    val project = projectFixture.get()
    registerTemplateInjection(project, disposable)
    val original = PsiFileFactory.getInstance(project).createFileFromText("host.txt", HostLanguage, "template text", true, false)

    runReadActionBlocking {
      val hostFile = original.copy() as PsiFile
      val host = PsiTreeUtil.findChildOfType(hostFile, PsiComment::class.java) as PsiLanguageInjectionHost
      var enumerated: PsiFile? = null
      InjectedLanguageManager.getInstance(project).enumerate(host) { file, _ -> enumerated = file }
      val injectedFile = enumerated!!
      val roots = (injectedFile.viewProvider as AbstractFileViewProvider).cachedPsiFiles
      assertEquals(listOf(TemplateLanguage, DataLanguage), injectedFile.viewProvider.languages.toList(),
                   "The view provider must give the template language first")
      assertEquals(listOf(DataLanguage, TemplateLanguage), roots.map { it.language },
                   "The view provider must keep the template root after the data root")

      val document = hostFile.viewProvider.document
      document.insertString("template".length, " new")
      PsiDocumentManager.getInstance(project).commitDocument(document)

      assertTrue(injectedFile.isValid, "The commit must reparse the injected file and keep it")
      assertEquals(roots.map { Triple(it.language, it.language, "template new text") },
                   roots.map { Triple(it.language, it.node.firstChildNode.elementType.language, it.text) },
                   "Each root must get the tree of its own language")
    }
  }

  private fun registerTemplateInjection(project: Project, disposable: Disposable) {
    registerParserDefinition(HostLanguage, commentToken = true, disposable)
    registerParserDefinition(TemplateLanguage, commentToken = false, disposable)
    registerParserDefinition(DataLanguage, commentToken = false, disposable)
    LanguageFileViewProviders.INSTANCE.addExplicitExtension(TemplateLanguage, TemplateViewProviderFactory(), disposable)
    InjectedLanguageManager.getInstance(project).registerMultiHostInjector(TemplateInjector(), disposable)
  }

  private fun registerParserDefinition(language: Language, commentToken: Boolean, disposable: Disposable) {
    LanguageParserDefinitions.INSTANCE.addExplicitExtension(language, OneTokenParserDefinition(language, commentToken), disposable)
  }

  /**
   * Records the roots of each injected file that the host publishes at the time when the registrar customizes a root.
   */
  private class PublishedRootsRecorder(private val project: Project, private val hostFile: PsiFile) : InjectedFileCustomizer {
    val publishedRoots: MutableList<Set<Language>> = ContainerUtil.createConcurrentList()

    @Volatile
    var firstProviderLanguage: Language? = null

    override fun customize(file: PsiFile) {
      firstProviderLanguage = file.viewProvider.languages.first()
      for (window in InjectedLanguageUtilBase.getCachedInjectedDocumentsIfAny(hostFile)) {
        val published = PsiDocumentManager.getInstance(project).getCachedPsiFile(window) ?: continue
        publishedRoots += (published.viewProvider as AbstractFileViewProvider).cachedPsiFiles.mapTo(HashSet()) { it.language }
      }
    }
  }

  private class TemplateInjector : MultiHostInjector, DumbAware {
    override fun getLanguagesToInject(registrar: MultiHostRegistrar, context: PsiElement) {
      if (context.containingFile.language != HostLanguage) return
      registrar.startInjecting(TemplateLanguage)
        .addPlace(null, null, context as PsiLanguageInjectionHost, TextRange(0, context.textLength))
        .doneInjecting()
    }

    override fun elementsToInjectIn(): List<Class<out PsiElement>> = listOf(PsiComment::class.java)
  }

  private class TemplateViewProviderFactory : FileViewProviderFactory {
    override fun createFileViewProvider(file: VirtualFile, language: Language?, manager: PsiManager, eventSystemEnabled: Boolean) =
      TemplateViewProvider(manager, file, eventSystemEnabled)
  }

  private class TemplateViewProvider(manager: PsiManager, file: VirtualFile, eventSystemEnabled: Boolean)
    : MultiplePsiFilesPerDocumentFileViewProvider(manager, file, eventSystemEnabled) {
    override fun getBaseLanguage(): Language = TemplateLanguage

    override fun getLanguages(): Set<Language> = linkedSetOf(TemplateLanguage, DataLanguage)

    override fun cloneInner(fileCopy: VirtualFile) = TemplateViewProvider(manager, fileCopy, false)
  }

  private class OneTokenParserDefinition(private val language: Language, commentToken: Boolean) : ParserDefinition {
    private val fileElementType = IFileElementType(language)
    private val token = IElementType("TOKEN", language)
    private val commentTokens = if (commentToken) TokenSet.create(token) else TokenSet.EMPTY

    override fun createLexer(project: Project?): Lexer = DummyLexer(token)

    override fun createParser(project: Project?): PsiParser = PsiParser { root, builder ->
      val marker = builder.mark()
      while (!builder.eof()) builder.advanceLexer()
      marker.done(root)
      builder.treeBuilt
    }

    override fun getFileNodeType(): IFileElementType = fileElementType

    override fun getCommentTokens(): TokenSet = commentTokens

    override fun getStringLiteralElements(): TokenSet = TokenSet.EMPTY

    override fun createElement(node: ASTNode): PsiElement = ASTWrapperPsiElement(node)

    override fun createFile(viewProvider: FileViewProvider): PsiFile = OneTokenFile(viewProvider, language)
  }

  private class OneTokenFile(viewProvider: FileViewProvider, language: Language) : PsiFileBase(viewProvider, language) {
    override fun getFileType(): FileType = PlainTextFileType.INSTANCE
  }

  private object HostLanguage : Language("IJPL263808Host")

  /**
   * The view provider gives its languages in the order of a hash set, and it keeps its roots in a hash map.
   * The fixed hash codes put the base root first in the hash set.
   * They also put both languages into one bucket of a small table, so the hash map keeps the roots in the order of registration.
   */
  private object TemplateLanguage : Language("IJPL263808Template") {
    override fun hashCode(): Int = 1
  }

  private object DataLanguage : Language("IJPL263808Data") {
    override fun hashCode(): Int = 5
  }
}

private val INJECTED_FILE_CUSTOMIZER_EP =
  ExtensionPointName<LanguageExtensionPoint<InjectedFileCustomizer>>("com.intellij.injectedFileCustomizer")
