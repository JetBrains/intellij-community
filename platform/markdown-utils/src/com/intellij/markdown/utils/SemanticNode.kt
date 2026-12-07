// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.markdown.utils

import org.jetbrains.annotations.ApiStatus
import javax.swing.text.html.HTML

/**
 * One node of the semantic structure of a rich text, in reading order. An Air transcript selection reads into it, and so
 * does the HTML flavor of a paste, see [ClipboardHtmlMarkdown]. [SemanticMarkdown] writes it as Markdown.
 */
@ApiStatus.Internal
sealed interface SemanticNode {

  /**
   * A block element with the [tag] it is written as. An ordered list has the [number] of its first item. [whole] tells
   * whether a range covers all the text of the element. A [HTML.Tag.DIV] block has no Markdown of its own: its text
   * runs are paragraphs, and its blocks stay blocks.
   */
  class Block(val tag: HTML.Tag, val children: List<SemanticNode>, val number: Int = 1, val whole: Boolean = true) : SemanticNode

  /** A run of [text] with its inline [marks], outermost first: a link wraps its emphasis, and emphasis wraps code. */
  class Text(val text: String, val marks: List<InlineMark>) : SemanticNode

  /** The check box of a task list item. */
  class TaskMarker(val checked: Boolean) : SemanticNode

  /** A hard line break. */
  data object LineBreak : SemanticNode

  /** A thematic break. */
  data object Rule : SemanticNode
}

/** An inline mark of a [SemanticNode.Text], by the one [name] it is written as. A link has its [href]. */
@ApiStatus.Internal
data class InlineMark(val name: String, val href: String? = null) {
  companion object {
    const val LINK: String = "a"
    const val STRONG: String = "strong"
    const val EMPHASIS: String = "em"
    const val STRIKETHROUGH: String = "s"
    const val CODE: String = "code"
  }
}

/** Whether [this] node or a node inside it holds text. */
@ApiStatus.Internal
fun SemanticNode.hasText(): Boolean = when (this) {
  is SemanticNode.Block -> children.any { it.hasText() }
  is SemanticNode.Text -> true
  is SemanticNode.TaskMarker, SemanticNode.LineBreak, SemanticNode.Rule -> false
}
