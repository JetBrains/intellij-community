// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.documentation

import com.intellij.codeInsight.hint.PopupLayoutConstraints
import com.intellij.lang.documentation.ide.impl.DocumentationBrowser
import com.intellij.lang.documentation.ide.impl.DocumentationBrowser.Companion.waitForContent
import com.intellij.lang.documentation.ide.ui.DocumentationViewFactory
import com.intellij.model.Pointer
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.util.Disposer
import com.intellij.platform.backend.documentation.DocumentationResult
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.backend.documentation.impl.documentationRequest
import com.intellij.platform.backend.presentation.TargetPresentation
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.ui.WidthBasedLayout
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@TestApplication
internal class DocumentationPaneWidthTest {
  private val project = projectFixture()

  @Test
  fun `wrapped documentation drops the unused width and keeps its height`(): Unit = timeoutRunBlocking {
    val project = project.get()
    val request = readAction { WrappedTarget.documentationRequest() }
    val browser = DocumentationBrowser.createBrowser(project, listOf(request))
    browser.waitForContent()

    withContext(Dispatchers.EDT) {
      try {
        val component = DocumentationViewFactory.getInstance().createComponent(project, browser, browser).getComponent()
        val pane = UIUtil.findComponentOfType(component, DocumentationEditorPane::class.java)!!
        val maxWidth = JBUIScale.scale(PopupLayoutConstraints.MAX_WIDTH)
        val width = WidthBasedLayout.getPreferredWidth(pane)

        assertThat(width).isLessThan(maxWidth)
        assertThat(pane.getPackedHeight(width)).isEqualTo(pane.getPackedHeight(maxWidth))
      }
      finally {
        Disposer.dispose(browser)
      }
    }
  }
}

private object WrappedTarget : DocumentationTarget {
  override fun createPointer(): Pointer<out DocumentationTarget> = Pointer.hardPointer(this)

  override fun computePresentation(): TargetPresentation = TargetPresentation.builder("target").presentation()

  override fun computeDocumentation(): DocumentationResult {
    val word = "x".repeat(60)
    return DocumentationResult.documentation("<div class='definition'><pre>$word $word</pre></div>")
  }
}
