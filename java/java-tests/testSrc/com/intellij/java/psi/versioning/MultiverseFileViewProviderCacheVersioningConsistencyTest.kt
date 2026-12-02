// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.psi.versioning

import com.intellij.codeInsight.multiverse.CodeInsightContext
import com.intellij.codeInsight.multiverse.CodeInsightContextManagerImpl
import com.intellij.codeInsight.multiverse.ProjectModelContextBridge
import com.intellij.openapi.application.backgroundWriteAction
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.rootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.util.TextRange
import com.intellij.platform.testFramework.junit5.projectStructure.fixture.withSharedSourceEnabled
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.impl.PsiManagerEx
import com.intellij.psi.impl.smartPointers.SmartPsiElementPointerImpl
import com.intellij.psi.util.PsiVersioningService
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.util.concurrency.ThreadingAssertions
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@TestApplication
internal class MultiverseFileViewProviderCacheVersioningConsistencyTest {
  private val tempDir = tempPathFixture()
  private val projectFixture = projectFixture(tempDir, openAfterCreation = true).withSharedSourceEnabled()
  private val module = projectFixture.moduleFixture("basic")
  private val sharedModule = projectFixture.moduleFixture("shared")
  private val sharedSourceRoot = sharedSourceRootFixture(module, sharedModule)
  private val sharedPsiFileFixture = sharedSourceRoot.psiFileFixture("Shared.java", """
    public class Shared {
    }
  """.trimIndent())

  private val project by projectFixture
  private val sharedPsiFile by sharedPsiFileFixture

  @Test
  fun `cached providers are not reassigned while reanimated in frozen PSI`(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    val psiManager = PsiManagerEx.getInstanceEx(project)
    val fileManager = psiManager.fileManagerEx
    val contextManager = CodeInsightContextManagerImpl.getInstanceImpl(project)
    val sharedVirtualFile = sharedPsiFile.virtualFile
    val context1 = moduleContext(module.get())
    val context2 = moduleContext(sharedModule.get())

    val (file1, file2) = readAction {
      val file1 = psiManager.findFile(sharedVirtualFile, context1)!!
      val file2 = psiManager.findFile(sharedVirtualFile, context2)!!
      Assertions.assertNotSame(file1.viewProvider, file2.viewProvider)
      file1 to file2
    }

    removeSharedSourceRootFromModule(sharedModule.get(), sharedSourceRoot.get())

    readAction {
      assertEquals(listOf(context1), contextManager.getCodeInsightContexts(sharedVirtualFile))
    }

    backgroundWriteAction {
      fileManager.possiblyInvalidatePhysicalPsi()
    }

    PsiVersioningService.freezePsiVersion {
      ThreadingAssertions.assertNoReadAccess()

      val providers = fileManager.findCachedViewProviders(sharedVirtualFile)
      assertTrue(file1.viewProvider in providers)
      assertTrue(file2.viewProvider in providers)
      assertEquals(context2, contextManager.getCodeInsightContextRaw(file2.viewProvider))
    }

    readAction {
      val providers = fileManager.findCachedViewProviders(sharedVirtualFile)
      assertTrue(file1.viewProvider in providers)
      Assertions.assertFalse(file2.viewProvider in providers)
    }
  }

  /**
   * Smart pointer restoration inside a frozen snapshot must preserve the pointer's `CodeInsightContext`
   * for both file pointers and element pointers in a shared-source project.
   */
  @Test
  fun `frozen smart pointer restoration preserves the code insight context`(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    val psiManager = PsiManagerEx.getInstanceEx(project)
    val sharedVirtualFile = sharedPsiFile.virtualFile
    val context1 = moduleContext(module.get())
    val context2 = moduleContext(sharedModule.get())

    val (files, filePointers, classPointers) = readAction {
      val file1 = psiManager.findFile(sharedVirtualFile, context1) as PsiJavaFile
      val file2 = psiManager.findFile(sharedVirtualFile, context2) as PsiJavaFile
      Assertions.assertNotSame(file1, file2)
      val class1 = file1.classes.single()
      val class2 = file2.classes.single()
      Assertions.assertNotSame(class1, class2)

      val filePointer1 = SmartPointerManager.createPointer(file1) as SmartPsiElementPointerImpl<PsiJavaFile>
      val filePointer2 = SmartPointerManager.createPointer(file2) as SmartPsiElementPointerImpl<PsiJavaFile>
      val classPointer1 = SmartPointerManager.createPointer(class1) as SmartPsiElementPointerImpl<*>
      val classPointer2 = SmartPointerManager.createPointer(class2) as SmartPsiElementPointerImpl<*>
      Assertions.assertNotNull(classPointer1.range)
      Assertions.assertNotNull(classPointer2.range)

      filePointer1.cacheElement(null)
      filePointer2.cacheElement(null)
      classPointer1.cacheElement(null)
      classPointer2.cacheElement(null)
      Triple(file1 to file2, filePointer1 to filePointer2, classPointer1 to classPointer2)
    }
    val (file1, file2) = files
    val (fp1, fp2) = filePointers
    val (cp1, cp2) = classPointers

    PsiVersioningService.freezePsiVersion {
      ThreadingAssertions.assertNoReadAccess()
      Assertions.assertAll(
        { Assertions.assertSame(file1, fp1.element, "FileElementInfo must restore the file for context1") },
        { Assertions.assertSame(file2, fp2.element, "FileElementInfo must restore the file for context2") },
        { Assertions.assertSame(file1, cp1.containingFile, "SelfElementInfo must restore the containing file for context1") },
        { Assertions.assertSame(file2, cp2.containingFile, "SelfElementInfo must restore the containing file for context2") },
      )
    }
  }

  @Test
  @Disabled("IJPL-255134: smart pointers do not store the context for each PSI version")
  fun `a fork keeps a pointer to a context removed on the main timeline`(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    val psiManager = PsiManagerEx.getInstanceEx(project)
    val virtualFile = sharedPsiFile.virtualFile
    val retained = moduleContext(module.get())
    val removed = moduleContext(sharedModule.get())
    val (retainedFile, removedFile, pointer) = readAction {
      val retainedFile = requireNotNull(psiManager.findFile(virtualFile, retained))
      val removedFile = requireNotNull(psiManager.findFile(virtualFile, removed))
      val pointer = SmartPointerManager.getInstance(project).createSmartPsiFileRangePointer(removedFile, TextRange(0, 1))
      Triple(retainedFile, removedFile, pointer)
    }
    val timeline = PsiVersioningService.forkTimeline()
    try {
      PsiVersioningService.executeWithTimeline(timeline) { Assertions.assertSame(removedFile, pointer.containingFile) }
      removeSharedSourceRootFromModule(sharedModule.get(), sharedSourceRoot.get())
      backgroundWriteAction { psiManager.fileManagerEx.possiblyInvalidatePhysicalPsi() }
      readAction {
        Assertions.assertSame(retainedFile, psiManager.findFile(virtualFile, retained))
        Assertions.assertNull(pointer.containingFile)
      }
      PsiVersioningService.executeWithTimeline(timeline) { Assertions.assertSame(removedFile, pointer.containingFile) }
    }
    finally {
      PsiVersioningService.forgetForkedTimeline(timeline)
    }
  }

  private suspend fun moduleContext(module: Module): CodeInsightContext {
    val contextBridge = ProjectModelContextBridge.getInstance(project)
    return readAction {
      requireNotNull(contextBridge.getContext(module))
    }
  }

  private suspend fun removeSharedSourceRootFromModule(module: Module, sharedSourceRoot: PsiDirectory) {
    edtWriteAction {
      ModuleRootModificationUtil.updateModel(module) { model ->
        val contentRoot = model.contentEntries.firstOrNull { it.file == sharedSourceRoot.virtualFile }
        if (contentRoot != null) {
          model.removeContentEntry(contentRoot)
        }
      }
    }
  }
}

private fun sharedSourceRootFixture(vararg moduleFixtures: TestFixture<Module>): TestFixture<PsiDirectory> = testFixture("shared-source-root-fixture") {
  require(moduleFixtures.isNotEmpty())

  for (fixture in moduleFixtures) {
    fixture.init()
  }
  val firstFixture = moduleFixtures.first()
  val sharedSourceRoot = firstFixture.sourceRootFixture()
  val directory = sharedSourceRoot.init()
  val root = directory.virtualFile

  edtWriteAction {
    for (fixture in moduleFixtures.drop(1)) {
      val module = fixture.get()
      val modifiableModel = module.rootManager.modifiableModel
      val contentRoot = modifiableModel.addContentEntry(root)
      contentRoot.addSourceFolder(root, false)
      modifiableModel.commit()
    }
  }

  initialized(directory) {
    edtWriteAction {
      for (fixture in moduleFixtures.drop(1)) {
        val module = fixture.get()
        if (!module.isDisposed) {
          ModuleRootModificationUtil.updateModel(module) { model ->
            val contentRoot = model.contentEntries.firstOrNull { it.file == root }
            if (contentRoot != null) {
              model.removeContentEntry(contentRoot)
            }
          }
        }
      }
    }
  }
}
