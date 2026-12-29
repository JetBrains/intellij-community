// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections

import com.intellij.codeInsight.multiverse.CodeInsightContextManager
import com.intellij.idea.TestFor
import com.intellij.openapi.application.readAction
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.junit5.fixture.virtualFileFixture
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.psi.PyFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Two modules share one source root, so a file has one `PsiFile` for each module, and both have the same `PsiDirectory`. */
@TestApplication
@TestFor(issues = ["PY-95357"], classes = [PySuppressionUtil::class])
@Subsystems.Inspections
@Layers.Functional
class PySuppressionInSharedSourceRootTest {
  companion object {
    private val projectFixture = projectFixture()
    private val firstModule = projectFixture.moduleFixture("first")
    private val sourceRootFixture = firstModule.sourceRootFixture()

    @Suppress("unused")
    private val secondModule = testFixture("moduleWithSharedSourceRoot") {
      val sourceRoot = sourceRootFixture.init().virtualFile
      val module = projectFixture.moduleFixture("second").init()
      ModuleRootModificationUtil.updateModel(module) { it.addContentEntry(sourceRoot).addSourceFolder(sourceRoot, false) }
      initialized(module) {}
    }
  }

  private val unsuppressedFile by sourceRootFixture.virtualFileFixture("unsuppressed.py", "print(missing)")
  private val suppressedFile by sourceRootFixture.virtualFileFixture(
    "suppressed.py",
    """
    # noinspection PyUnresolvedReferences
    print(missing)
    """.trimIndent(),
  )

  @Test
  fun `first statement of a file is not suppressed`() {
    assertEquals(listOf(false, false), isFirstStatementSuppressedInEachModule(unsuppressedFile))
  }

  @Test
  fun `first statement of a file is suppressed by the comment above it`() {
    assertEquals(listOf(true, true), isFirstStatementSuppressedInEachModule(suppressedFile))
  }

  private fun isFirstStatementSuppressedInEachModule(virtualFile: VirtualFile): List<Boolean> = timeoutRunBlocking {
    readAction {
      val project = projectFixture.get()
      val files = CodeInsightContextManager.getInstance(project).getCodeInsightContexts(virtualFile)
        .map { PsiManager.getInstance(project).findFile(virtualFile, it) as PyFile }
      assertEquals(2, files.distinct().size) { "Each module must have its own PsiFile" }
      files.map { PyInspectionsSuppressor().isSuppressedFor(it.statements.first(), "PyUnresolvedReferences") }
    }
  }
}
