// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.backend.navigation.impl

import com.intellij.ide.ui.UISettings
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.platform.backend.navigation.NavigationRequests
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

@TestApplication
internal class PsiNavigationRequestPreviewTabTest {
  companion object {
    private val project = projectFixture()
    private val file = project.moduleFixture().sourceRootFixture().psiFileFixture("target.txt", "hello world")
  }

  /**
   * IJPL-258865: the caller decides on the preview tab through the navigation options.
   */
  @Test
  fun `a PSI request leaves the preview tab choice to the caller`(): Unit = timeoutRunBlocking {
    val settings = UISettings.getInstance()
    val wasEnabled = withContext(Dispatchers.EDT) {
      settings.openInPreviewTabIfPossible.also { settings.openInPreviewTabIfPossible = true }
    }
    try {
      val request = readAction {
        @Suppress("DEPRECATION")
        NavigationRequests.getInstance().psiNavigationRequest(file.get())
      }
      assertInstanceOf(SourceNavigationRequest::class.java, request)
      assertFalse((request as SourceNavigationRequest).usePreviewTab)
    }
    finally {
      withContext(NonCancellable + Dispatchers.EDT) {
        settings.openInPreviewTabIfPossible = wasEnabled
      }
    }
  }
}
