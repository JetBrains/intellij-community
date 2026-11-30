// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.file.impl

import com.intellij.codeInsight.multiverse.CodeInsightContext
import com.intellij.codeInsight.multiverse.CodeInsightContextManager
import com.intellij.codeInsight.multiverse.CodeInsightContextProvider
import com.intellij.codeInsight.multiverse.CodeInsightContextProvider.Answer
import com.intellij.lang.Language
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.writeAction
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.testFramework.junit5.projectStructure.fixture.multiverseProjectFixture
import com.intellij.psi.LanguageSubstitutor
import com.intellij.psi.LanguageSubstitutors
import com.intellij.psi.PsiManager
import com.intellij.psi.impl.DebugUtil
import com.intellij.psi.impl.PsiManagerEx
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PsiRevalidationTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.testFramework.junit5.fixture.virtualFileFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import java.lang.ref.Reference

/**
 * [ViewProviderRevalidator] in a project with shared sources, where one file has a view provider for each context.
 */
@TestApplication
internal class EagerViewProviderRevalidationMultiverseTest {
  private val projectFixture = multiverseProjectFixture(withSharedSourceEnabled = true) {}
  private val sourceRoot = projectFixture.moduleFixture("EagerViewProviderRevalidationMultiverseTest").sourceRootFixture()
  private val sharedFile by sourceRoot.virtualFileFixture(FILE_NAME, "text")
  private val disposable by disposableFixture()

  private val project get() = projectFixture.get()
  private val fileManager get() = PsiManagerEx.getInstanceEx(project).fileManagerEx as FileManagerImpl

  /**
   * A lookup does not evaluate, so a lookup in a new context adds a new view provider beside the old one.
   * The pass must then reload the old view provider of the other context.
   * The pass evaluates only the first entry of the file, and here the first entry is the new view provider.
   */
  @Test
  fun `a new view provider in one context does not hide the old view provider of another context`() = timeoutRunBlocking {
    EagerViewProviderRevalidation.setEnabledInTests(true, disposable)
    val substitutor = TogglingSubstitutor(FILE_NAME)
    LanguageSubstitutors.getInstance().addExplicitExtension(PlainTextLanguage.INSTANCE, substitutor, disposable)
    // FileProviderMap keeps its entries in a hash map, so the context with the smaller hash code comes first
    val firstContext = HashedContext("first", hash = 1)
    val secondContext = HashedContext("second", hash = 2)
    edtWriteAction {
      CodeInsightContextManager.getInstance(project)
        .registerTestOnlyCodeInsightContextProvider(FileContextProvider(sharedFile, listOf(firstContext, secondContext)), disposable)
    }
    IndexingTestUtil.waitUntilIndexesAreReady(project)
    PsiRevalidationTestUtil.awaitRevalidation(project)
    assertEquals(listOf(firstContext, secondContext),
                 readAction { CodeInsightContextManager.getInstance(project).getCodeInsightContexts(sharedFile) })

    val oldPsiFile = readAction { PsiManager.getInstance(project).findFile(sharedFile, secondContext)!! }
    assertEquals(PlainTextLanguage.INSTANCE, oldPsiFile.viewProvider.baseLanguage)
    assertEquals(listOf(oldPsiFile.viewProvider), fileManager.getRawCachedViewProvidersForTests(sharedFile),
                 "Precondition: only the second context has a view provider")

    substitutor.substitute = true
    val newViewProvider = writeAction {
      DebugUtil.performPsiModification<Throwable>("change the language of the file") {
        fileManager.possiblyInvalidatePhysicalPsi()
      }
      val newViewProvider = fileManager.findViewProvider(sharedFile, firstContext)
      assertSame(newViewProvider, fileManager.getRawCachedViewProvidersForTests(sharedFile).first(),
                 "Precondition: the new view provider is the first entry of the file")
      newViewProvider
    }
    assertEquals(RevalidationTestLanguage, newViewProvider.baseLanguage, "Precondition: the new view provider has the new language")

    PsiRevalidationTestUtil.awaitRevalidation(project)

    readAction {
      val viewProvider = fileManager.findViewProvider(sharedFile, secondContext)
      assertEquals(RevalidationTestLanguage, viewProvider.baseLanguage,
                   "The view provider of the second context keeps the old language after the pass")
      assertFalse(oldPsiFile.isValid, "The pass did not reload the old PSI file")
    }
    Reference.reachabilityFence(newViewProvider) // the cache holds the view providers weakly
  }

  private class HashedContext(private val name: String, private val hash: Int) : CodeInsightContext {
    override fun hashCode(): Int = hash
    override fun toString(): String = "HashedContext($name)"
  }

  /**
   * Answers [contexts] for [targetFile] and claims no other file.
   */
  private class FileContextProvider(
    private val targetFile: VirtualFile,
    private val contexts: List<CodeInsightContext>,
  ) : CodeInsightContextProvider {
    override fun isOwnerOf(context: CodeInsightContext): Boolean = context is HashedContext

    override fun getContexts(file: VirtualFile, project: Project): Answer =
      if (file == targetFile) Answer.Contexts(contexts) else Answer.NotOwned

    override fun subscribeToChanges(project: Project, invalidator: CodeInsightContextProvider.Invalidator) {}
  }

  /**
   * When [substitute] is set, the file [fileName] gets [RevalidationTestLanguage].
   */
  private class TogglingSubstitutor(private val fileName: String) : LanguageSubstitutor() {
    @Volatile
    var substitute: Boolean = false

    override fun getLanguage(file: VirtualFile, project: Project): Language? {
      if (file.name != fileName || !substitute) return null
      return RevalidationTestLanguage
    }
  }

  private object RevalidationTestLanguage : Language("EagerViewProviderRevalidationMultiverseTestLanguage")

  private companion object {
    const val FILE_NAME = "shared.txt"
  }
}
