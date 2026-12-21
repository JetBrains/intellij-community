// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.completion

import com.intellij.ide.plugins.CurrentProductMode
import com.intellij.mock.MockVirtualFile
import com.intellij.openapi.application.readAction
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.platform.productMode.ProductMode
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiManager
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * [CompletionInitializationUtil.obtainFileCopy] reuses the copy of a physical file between completions.
 */
@TestApplication
internal class CompletionFileCopyCacheTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val project get() = projectFixture.get()

  @Test
  fun `the frontend reuses the copy of a physical file outside the local file system`(): Unit = timeoutRunBlocking {
    readAction {
      val original = physicalFileOutsideLocalFileSystem()
      CurrentProductMode.withProductMode(ProductMode.FRONTEND) {
        val first = CompletionInitializationUtil.obtainFileCopy(original)
        assertSame(first, CompletionInitializationUtil.obtainFileCopy(original))
      }
    }
  }

  @Test
  fun `the monolith makes a new copy of a physical file outside the local file system each time`(): Unit = timeoutRunBlocking {
    readAction {
      val original = physicalFileOutsideLocalFileSystem()
      CurrentProductMode.withProductMode(ProductMode.MONOLITH) {
        assertNotSame(CompletionInitializationUtil.obtainFileCopy(original), CompletionInitializationUtil.obtainFileCopy(original))
      }
    }
  }

  @Test
  fun `the frontend makes a new copy of a physical file in a light virtual file each time`(): Unit = timeoutRunBlocking {
    readAction {
      val original = PsiFileFactory.getInstance(project)
        .createFileFromText("fragment.txt", PlainTextFileType.INSTANCE, "class A {}", 0, true)
      assertInstanceOf(LightVirtualFile::class.java, original.viewProvider.virtualFile, "Precondition: a light virtual file holds the file")
      assertTrue(original.isPhysical, "Precondition: the file is physical")

      CurrentProductMode.withProductMode(ProductMode.FRONTEND) {
        assertNotSame(CompletionInitializationUtil.obtainFileCopy(original), CompletionInitializationUtil.obtainFileCopy(original))
      }
    }
  }

  private fun physicalFileOutsideLocalFileSystem(): PsiFile {
    val virtualFile = MockVirtualFile("a.txt", "class A {}")
    assertFalse(virtualFile.isInLocalFileSystem, "Precondition: the mock file system is not local")
    val file = PsiManager.getInstance(project).findFile(virtualFile)!!
    assertTrue(file.isPhysical, "Precondition: the file is physical")
    return file
  }
}
