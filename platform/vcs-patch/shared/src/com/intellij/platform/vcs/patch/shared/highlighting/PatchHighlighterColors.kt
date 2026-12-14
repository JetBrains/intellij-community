// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting

import com.intellij.openapi.diff.DiffColors
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.colors.ColorKey
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.colors.TextAttributesKey.createTextAttributesKey
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.platform.vcs.patch.shared.highlighting.hunk.HunkLineKind
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.psi.tree.IElementType
import org.jetbrains.annotations.ApiStatus

/**
 * The text attributes keys of the lines of a patch file.
 * Each key falls back to a key that every color scheme defines, so a scheme needs no value for it.
 */
@ApiStatus.Internal
object PatchHighlighterColors {
  /** A `diff ...` line without its paths. Falls back to [DefaultLanguageHighlighterColors.KEYWORD]. */
  @JvmField
  val COMMAND: TextAttributesKey = createTextAttributesKey("PATCH_COMMAND", DefaultLanguageHighlighterColors.KEYWORD)

  /** A `--- `, `+++ ` or `*** ` line without its path. Falls back to [DefaultLanguageHighlighterColors.METADATA]. */
  @JvmField
  val FILE_HEADER: TextAttributesKey = createTextAttributesKey("PATCH_FILE_HEADER", DefaultLanguageHighlighterColors.METADATA)

  /**
   * A [PatchTokenTypes.FILE_PATH]: each file path of a path line gets the same key.
   * Falls back to [DefaultLanguageHighlighterColors.STRING].
   */
  @JvmField
  val FILE_PATH: TextAttributesKey = createTextAttributesKey("PATCH_FILE_PATH", DefaultLanguageHighlighterColors.STRING)

  /**
   * The field name of a preface line, for example `Subject:`, and the `<+>` prefix of an additional info line.
   * Falls back to [DefaultLanguageHighlighterColors.KEYWORD].
   */
  @JvmField
  val FIELD_NAME: TextAttributesKey = createTextAttributesKey("PATCH_FIELD_NAME", DefaultLanguageHighlighterColors.KEYWORD)

  /** A hunk header line. Falls back to [DefaultLanguageHighlighterColors.LINE_COMMENT]. */
  @JvmField
  val HUNK_HEADER: TextAttributesKey = createTextAttributesKey("PATCH_HUNK_HEADER", DefaultLanguageHighlighterColors.LINE_COMMENT)

  /** A `\ No newline at end of file` line. Falls back to [DefaultLanguageHighlighterColors.LINE_COMMENT]. */
  @JvmField
  val NO_NEWLINE_MARKER: TextAttributesKey =
    createTextAttributesKey("PATCH_NO_NEWLINE_MARKER", DefaultLanguageHighlighterColors.LINE_COMMENT)

  /** The background of an added line. Falls back to [DiffColors.DIFF_INSERTED]. */
  @JvmField
  val ADDED_LINE: TextAttributesKey = createTextAttributesKey("PATCH_ADDED_LINE", DiffColors.DIFF_INSERTED)

  /** The background of a removed line. Falls back to [DiffColors.DIFF_DELETED]. */
  @JvmField
  val REMOVED_LINE: TextAttributesKey = createTextAttributesKey("PATCH_REMOVED_LINE", DiffColors.DIFF_DELETED)

  /** The background of a changed line of a context hunk. Falls back to [DiffColors.DIFF_MODIFIED]. */
  @JvmField
  val CHANGED_LINE: TextAttributesKey = createTextAttributesKey("PATCH_CHANGED_LINE", DiffColors.DIFF_MODIFIED)

  /**
   * The background of a context line of a hunk in the editor of a patch file.
   * Falls back to the Markdown code fence key, so a hunk looks like a code fence of Markdown.
   * The Markdown plugin defines that key, so the key is found by its name.
   * Only the background of this key applies. The patch diff viewers and a Markdown fence do not use this key.
   */
  @JvmField
  val CONTEXT_LINE: TextAttributesKey = createTextAttributesKey("PATCH_CONTEXT_LINE", TextAttributesKey.find("MARKDOWN_CODE_FENCE"))

  /**
   * The outline of the hunk lines, in the editor of a patch file and in a fence.
   * Falls back to [EditorColors.INDENT_GUIDE_COLOR], a thin gray line in each scheme.
   */
  @JvmField
  val HUNK_FRAME: ColorKey = ColorKey.createColorKeyWithFallback("PATCH_HUNK_FRAME", EditorColors.INDENT_GUIDE_COLOR)

  /**
   * Returns the attributes of [CONTEXT_LINE] in [scheme] with the background only.
   * Thus the foreground of a code fence does not change the language colors.
   */
  internal fun contextLineAttributes(scheme: EditorColorsScheme): TextAttributes =
    TextAttributes().apply { backgroundColor = scheme.getAttributes(CONTEXT_LINE)?.backgroundColor }

  /**
   * Returns the key of a [PatchTokenTypes] token type.
   * Returns null for [PatchTokenTypes.TEXT], [PatchTokenTypes.CONTEXT_LINE], white space and an unknown type.
   */
  fun keyOf(tokenType: IElementType): TextAttributesKey? = when (tokenType) {
    PatchTokenTypes.COMMAND -> COMMAND
    PatchTokenTypes.FILE_HEADER, PatchTokenTypes.INDEX_LINE -> FILE_HEADER
    PatchTokenTypes.FILE_PATH -> FILE_PATH
    PatchTokenTypes.HUNK_HEADER -> HUNK_HEADER
    PatchTokenTypes.FIELD_NAME -> FIELD_NAME
    PatchTokenTypes.NO_NEWLINE_MARKER -> NO_NEWLINE_MARKER
    PatchTokenTypes.ADDED_LINE -> ADDED_LINE
    PatchTokenTypes.REMOVED_LINE -> REMOVED_LINE
    PatchTokenTypes.CHANGED_LINE -> CHANGED_LINE
    else -> null
  }

  /** Returns the background key of a hunk line kind in the editor of a patch file. */
  internal fun keyOf(kind: HunkLineKind): TextAttributesKey = when (kind) {
    HunkLineKind.CONTEXT -> CONTEXT_LINE
    HunkLineKind.ADDED -> ADDED_LINE
    HunkLineKind.REMOVED -> REMOVED_LINE
    HunkLineKind.CHANGED -> CHANGED_LINE
  }
}
