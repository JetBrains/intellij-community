// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.syntax

import com.intellij.lexer.Lexer
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.fileTypes.SyntaxHighlighterBase
import com.intellij.openapi.fileTypes.SyntaxHighlighterFactory
import com.intellij.openapi.project.Project
import com.intellij.platform.vcs.patch.shared.highlighting.PatchColorSettingsPage
import com.intellij.platform.vcs.patch.shared.highlighting.PatchHighlighterColors
import com.intellij.platform.vcs.patch.shared.highlighting.editor.PatchEditorHighlighter
import com.intellij.psi.tree.IElementType
import org.jetbrains.annotations.ApiStatus

/**
 * Colors the lines of a patch with the keys of [PatchHighlighterColors], and the code in the hunks with the language of the changed file.
 * Its lexer gives the pieces of the walk of [PatchEditorHighlighter], see [PatchHighlightingLexer].
 * The consumers of [SyntaxHighlighterFactory] for the Patch language use it:
 * a Markdown fence, a Jewel fence, an AI Assistant snippet and [PatchColorSettingsPage].
 * An Air fence editor has the patch file type, so it gets [PatchEditorHighlighter].
 */
@ApiStatus.Internal
class PatchSyntaxHighlighter(private val project: Project? = null) : SyntaxHighlighterBase() {
  override fun getHighlightingLexer(): Lexer = PatchHighlightingLexer(project)

  override fun getTokenHighlights(tokenType: IElementType): Array<TextAttributesKey> =
    if (tokenType is PatchStyledTokenType) tokenType.keys else pack(PatchHighlighterColors.keyOf(tokenType))
}
