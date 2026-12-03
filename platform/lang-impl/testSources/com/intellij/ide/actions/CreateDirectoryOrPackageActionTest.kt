// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.actions

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.psi.PsiDirectory
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.testFramework.registerExtension
import org.jetbrains.annotations.Nls
import org.jetbrains.jps.model.java.JavaSourceRootType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class CreateDirectoryOrPackageActionTest {
  companion object {
    private val projectFixture = projectFixture()
    private val sourceRootFixture = projectFixture.moduleFixture().sourceRootFixture()
  }

  @TestDisposable
  lateinit var disposable: Disposable

  @Test
  fun `test no duplicates in suggested directories`() {
    ApplicationManager.getApplication().registerExtension(CreateDirectoryOrPackageAction.EP, object : CreateDirectoryCompletionContributor {
      override fun getDescription(): @Nls(capitalization = Nls.Capitalization.Sentence) String {
        return "Mock Source Directories"
      }

      override fun getVariants(directory: PsiDirectory): Collection<CreateDirectoryCompletionContributor.Variant> {
        return listOf(CreateDirectoryCompletionContributor.Variant("src\\main\\resources", JavaSourceRootType.SOURCE),
                      CreateDirectoryCompletionContributor.Variant("src\\main\\resources", JavaSourceRootType.SOURCE))
      }
    }, disposable)
    val action = CreateDirectoryOrPackageAction()
    val directory = sourceRootFixture.get()
    val items = runReadActionBlocking { action.collectSuggestedDirectoriesTestAccessor(directory) }
    assertEquals(1, items.size)
  }
}