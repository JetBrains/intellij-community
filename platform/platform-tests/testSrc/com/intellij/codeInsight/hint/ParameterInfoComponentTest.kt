// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.hint

import com.intellij.lang.parameterInfo.CreateParameterInfoContext
import com.intellij.lang.parameterInfo.ParameterInfoHandler
import com.intellij.lang.parameterInfo.ParameterInfoUIContext
import com.intellij.lang.parameterInfo.ParameterInfoUIContext.ParameterHtmlPresentation
import com.intellij.lang.parameterInfo.UpdateParameterInfoContext
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.util.registry.Registry
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.psi.PsiElement
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Component
import java.awt.Container
import javax.swing.JScrollPane

@TestApplication
class ParameterInfoComponentTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)

  /**
   * The popup limits its height to `parameter.info.max.visible.rows` rows.
   * The vertical scroll bar must then get its own width, so that the rows are not clipped.
   */
  @Test
  fun testNoHorizontalScrollBarWhenRowsExceedVisibleRows(): Unit = timeoutRunBlocking {
    myFixture.configureByText(PlainTextFileType.INSTANCE, "f()")
    withContext(Dispatchers.EDT) {
      val rowCount = Registry.intValue("parameter.info.max.visible.rows") + 5
      val data = ParameterInfoControllerData(SignatureRowsHandler)
      data.descriptors = Array(rowCount) { if (it == 0) "&lt;no parameters&gt;" else "x$it: T" }
      val component = ParameterInfoComponent(data, myFixture.editor, false, false)
      component.update(false)
      component.size = component.preferredSize
      component.layoutTree()

      val scrollPane = UIUtil.findComponentOfType(component, JScrollPane::class.java)
      assertNotNull(scrollPane)
      assertTrue(scrollPane!!.verticalScrollBar.isVisible, "The rows must not fit without the vertical scroll bar")
      assertFalse(scrollPane.horizontalScrollBar.isVisible, "The vertical scroll bar must not clip the rows")
    }
  }
}

private fun Component.layoutTree() {
  if (this !is Container) return
  doLayout()
  components.forEach { it.layoutTree() }
}

private object SignatureRowsHandler : ParameterInfoHandler<PsiElement, Any> {
  override fun findElementForParameterInfo(context: CreateParameterInfoContext): PsiElement? = null

  override fun showParameterInfo(element: PsiElement, context: CreateParameterInfoContext) {}

  override fun findElementForUpdatingParameterInfo(context: UpdateParameterInfoContext): PsiElement? = null

  override fun updateParameterInfo(parameterOwner: PsiElement, context: UpdateParameterInfoContext) {}

  override fun updateUI(p: Any, context: ParameterInfoUIContext) {
    context.setupSignatureHtmlPresentation(listOf(ParameterHtmlPresentation(p as String, null, false)), -1, ",", false)
  }
}
