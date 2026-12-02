// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lang.documentation.ide.ui

import com.intellij.lang.documentation.ide.impl.DocumentationBrowser
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import org.jetbrains.annotations.ApiStatus
import javax.swing.JComponent

@ApiStatus.Internal
fun interface DocumentationBrowserHost {
  fun uiSnapshot(): UISnapshot
}

@ApiStatus.Internal
interface DocumentationViewFactory {
  fun createToolWindowComponent(
    project: Project,
    browser: DocumentationBrowser,
    parentDisposable: Disposable,
  ): JComponent

  fun createComponent(
    project: Project,
    browser: DocumentationBrowser,
    parentDisposable: Disposable,
  ): DocumentationComponent

  companion object {
    @JvmStatic
    fun getInstance(): DocumentationViewFactory = ApplicationManager.getApplication().service()
  }
}
