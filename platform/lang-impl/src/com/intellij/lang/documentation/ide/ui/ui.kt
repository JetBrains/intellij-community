// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lang.documentation.ide.ui

import com.intellij.codeInsight.documentation.CornerAwareScrollPaneLayout
import com.intellij.codeInsight.documentation.DocumentationHtmlUtil
import com.intellij.openapi.Disposable
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.platform.backend.documentation.LinkData
import com.intellij.ui.components.JBLayeredPane
import com.intellij.util.ui.UIUtil
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import java.awt.Dimension
import javax.swing.JComponent
import javax.swing.JLayeredPane
import javax.swing.JScrollPane

/**
 * @see com.intellij.find.actions.ShowUsagesAction.ourPopupDelayTimeout
 */
@ApiStatus.Internal
const val DEFAULT_UI_RESPONSE_TIMEOUT: Long = 300

@ApiStatus.Internal
interface UISnapshot {
  companion object {
    val EMPTY: UISnapshot = object : UISnapshot {}
  }
}

fun scrollPaneWithCorner(parent: Disposable, content: JComponent, corner: JComponent): JComponent {
  val scrollPane = content as? JScrollPane ?: UIUtil.findComponentOfType(content, JScrollPane::class.java)
  if (scrollPane != null) {
    val defaultLayout = scrollPane.layout
    scrollPane.layout = CornerAwareScrollPaneLayout(corner)
    Disposer.register(parent) {
      scrollPane.layout = defaultLayout
    }
  }
  val layeredPane: JLayeredPane = object : JBLayeredPane() {

    override fun doLayout() {
      val r = bounds
      for (component in components) {
        if (component === content) {
          component.setBounds(0, 0, r.width, r.height)
        }
        else if (component === corner) {
          val d = component.preferredSize
          component.setBounds(r.width - d.width - 2, r.height - d.height - 2, d.width, d.height)
        }
        else {
          error("can't layout unexpected component: $component")
        }
      }
    }

    override fun getPreferredSize(): Dimension {
      return content.preferredSize
    }
  }
  layeredPane.setLayer(content, JLayeredPane.DEFAULT_LAYER)
  layeredPane.add(content)
  layeredPane.setLayer(corner, JLayeredPane.PALETTE_LAYER)
  layeredPane.add(corner)
  return layeredPane
}

@ApiStatus.Internal
fun linkChunk(presentableText: @Nls String, links: LinkData): HtmlChunk? {
  val externalUrl = links.externalUrl
  if (externalUrl != null) {
    return DocumentationHtmlUtil.getLink(presentableText, externalUrl)
           ?: DocumentationHtmlUtil.getGenericExternalDocumentationLink(presentableText)
  }
  val linkUrls = links.linkUrls
  if (linkUrls.isNotEmpty()) {
    return DocumentationHtmlUtil.getExternalLinks(presentableText, linkUrls)
           ?: DocumentationHtmlUtil.getGenericExternalDocumentationLink(presentableText)
  }
  return null
}
