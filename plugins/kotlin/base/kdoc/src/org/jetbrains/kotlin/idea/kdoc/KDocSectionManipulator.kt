// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.kdoc

import com.intellij.openapi.util.TextRange
import com.intellij.psi.AbstractElementManipulator
import org.jetbrains.kotlin.kdoc.psi.impl.KDocSection
import org.jetbrains.kotlin.psi.KtPsiFactory

internal class KDocSectionManipulator : AbstractElementManipulator<KDocSection>() {
    override fun handleContentChange(element: KDocSection, range: TextRange, newContent: String): KDocSection {
        val text = element.text
        val lineStart = text.lastIndexOf('\n', range.startOffset - 1) + 1
        val prefix = linePrefix.find(text.substring(lineStart, range.startOffset))?.value.orEmpty()
        var content = newContent.replace("\n", "\n$prefix")
        if (newContent.endsWith('\n') && text.startsWith(prefix, range.endOffset)) {
            content = content.removeSuffix(prefix)
        }

        val comment = element.parent
        val sectionIndex = comment.children.filterIsInstance<KDocSection>().indexOf(element)
        val newText = range.shiftRight(element.startOffsetInParent).replace(comment.text, content)
        val newComment = KtPsiFactory(element.project).createComment(newText)
        val newSection = newComment.children.filterIsInstance<KDocSection>()[sectionIndex]
        return element.replace(newSection) as KDocSection
    }

}

private val linePrefix = Regex("^[ \\t]*\\*[ \\t]?")