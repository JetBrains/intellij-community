// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.collaboration.ui

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.StringReader
import javax.swing.text.Element
import javax.swing.text.View
import javax.swing.text.html.HTML
import javax.swing.text.html.HTMLDocument
import javax.swing.text.html.HTMLEditorKit

class HtmlEditorPaneUtilTest {
  @Test
  fun `content tooltip keeps the forced line break of br`() {
    val kit = HTMLEditorKit()
    val document = kit.createDefaultDocument() as HTMLDocument
    kit.read(StringReader("<html><body>title<br>description</body></html>"), document, 0)
    val brElement = findElement(document.defaultRootElement, HTML.Tag.BR.toString())!!
    val defaultView = kit.viewFactory.create(brElement)

    val view = HtmlEditorPaneUtil.CONTENT_TOOLTIP(brElement, defaultView) ?: defaultView

    assertThat(view.getBreakWeight(View.X_AXIS, 0f, 100f)).isEqualTo(View.ForcedBreakWeight)
  }

  private fun findElement(element: Element, name: String): Element? {
    if (element.name == name) return element
    return (0 until element.elementCount).firstNotNullOfOrNull { findElement(element.getElement(it), name) }
  }
}
