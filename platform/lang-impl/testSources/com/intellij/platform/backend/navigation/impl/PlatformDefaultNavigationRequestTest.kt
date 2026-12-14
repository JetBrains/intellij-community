// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.backend.navigation.impl

import com.intellij.openapi.application.readAction
import com.intellij.openapi.fileTypes.UnknownFileType
import com.intellij.platform.backend.navigation.NavigationRequests
import com.intellij.psi.impl.source.PsiPlainTextFileImpl
import com.intellij.psi.impl.source.tree.CompositePsiElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

@TestApplication
internal class PlatformDefaultNavigationRequestTest {
  companion object {
    private val project = projectFixture()
    private val sourceRoot = project.moduleFixture().sourceRootFixture()
    private val file = sourceRoot.psiFileFixture("target.txt", "hello world")
    private val javaFile = sourceRoot.psiFileFixture("A.java", "class A { int f() { return 1; } }")
    private val unknownFile = sourceRoot.psiFileFixture("target.unknown_extension", "\u0000\u0001\u0002")
  }

  /**
   * IJPL-259863: the navigation service applies the navigation options to a source request only.
   */
  @Test
  fun `a file gives a source request that keeps the caret`(): Unit = timeoutRunBlocking {
    val psiFile = file.get()
    val request = readAction {
      psiFile.navigationRequest()
    }
    val sourceRequest = assertInstanceOf(SourceNavigationRequest::class.java, request)
    assertEquals(psiFile.virtualFile, sourceRequest.file)
    assertNull(sourceRequest.offsetMarker)
  }

  @Test
  fun `an element that keeps the platform navigate gives a source request`(): Unit = timeoutRunBlocking {
    val psiFile = javaFile.get()
    val (request, offset) = readAction {
      val element = PsiTreeUtil.findChildOfType(psiFile, CompositePsiElement::class.java)!!
      element.navigationRequest() to element.textOffset
    }
    val sourceRequest = assertInstanceOf(SourceNavigationRequest::class.java, request)
    assertEquals(psiFile.virtualFile, sourceRequest.file)
    assertEquals(offset, sourceRequest.offsetMarker?.startOffset)
  }

  @Test
  fun `a file that opens in a native application gives a raw request`(): Unit = timeoutRunBlocking {
    val psiFile = unknownFile.get()
    val request = readAction {
      assertInstanceOf(UnknownFileType::class.java, psiFile.virtualFile.fileType)
      psiFile.navigationRequest()
    }
    assertInstanceOf(RawNavigationRequest::class.java, request)
  }

  @Test
  fun `a file that does not navigate to source gives a raw request`(): Unit = timeoutRunBlocking {
    val psiFile = object : PsiPlainTextFileImpl(file.get().viewProvider) {
      override fun canNavigateToSource(): Boolean = false
    }
    val request = readAction {
      psiFile.navigationRequest()
    }
    val rawRequest = assertInstanceOf(RawNavigationRequest::class.java, request)
    assertFalse(rawRequest.canNavigateToSource)
  }

  @Test
  fun `an explicit raw request of a file stays raw`(): Unit = timeoutRunBlocking {
    val psiFile = file.get()
    val request = readAction {
      @Suppress("DEPRECATION")
      NavigationRequests.getInstance().rawNavigationRequest(psiFile)
    }
    val rawRequest = assertInstanceOf(RawNavigationRequest::class.java, request)
    assertSame(psiFile, rawRequest.navigatable)
  }

  @Test
  fun `a file with its own navigate gives a raw request`(): Unit = timeoutRunBlocking {
    val psiFile = object : PsiPlainTextFileImpl(file.get().viewProvider) {
      override fun navigate(requestFocus: Boolean) {
      }
    }
    val request = readAction {
      psiFile.navigationRequest()
    }
    val rawRequest = assertInstanceOf(RawNavigationRequest::class.java, request)
    assertSame(psiFile, rawRequest.navigatable)
  }
}
