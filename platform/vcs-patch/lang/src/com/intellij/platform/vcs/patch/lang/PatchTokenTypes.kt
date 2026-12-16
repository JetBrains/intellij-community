// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang

import com.intellij.platform.vcs.patch.lang.lexer.PatchLexer
import com.intellij.platform.vcs.patch.lang.psi.PatchFileSection
import com.intellij.platform.vcs.patch.lang.psi.PatchHunk
import com.intellij.platform.vcs.patch.lang.psi.PatchPathLine
import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.IFileElementType
import org.jetbrains.annotations.ApiStatus

/**
 * The token types of [PatchLexer]. Each token covers one line without its line break.
 * A sequence of line breaks is a [com.intellij.psi.TokenType.WHITE_SPACE] token.
 * An empty line of a counted hunk is a [CONTEXT_LINE] token of its line break, see [PatchLexer].
 */
@ApiStatus.Internal
object PatchTokenTypes {
  @JvmField
  internal val FILE: IFileElementType = IFileElementType(PatchLanguage)

  /** A line outside a hunk that is not a header, for example a commit message or a Git extended header. */
  @JvmField
  val TEXT: IElementType = PatchTextTokenType()

  /** A `diff ...` line. */
  @JvmField
  val COMMAND: IElementType = PatchTokenType("COMMAND")

  /** A `--- `, `+++ ` or `*** ` line that names a file. */
  @JvmField
  val FILE_HEADER: IElementType = PatchTokenType("FILE_HEADER")

  /** The `Index: ` line of an IDEA patch, written by `UnifiedDiffWriter.INDEX_SIGNATURE`. */
  @JvmField
  val INDEX_LINE: IElementType = PatchTokenType("INDEX_LINE")

  /** A `@@ ... @@` line, a `***************` line, or a range line of a context hunk. */
  @JvmField
  val HUNK_HEADER: IElementType = PatchTokenType("HUNK_HEADER")

  /**
   * The field name at the start of a preface line, for example `Subject:` or `Index:`.
   * It is also the `<+>` prefix of an additional info line.
   * Only the highlighting lexers make it. [PatchLexer] does not.
   */
  @JvmField
  val FIELD_NAME: IElementType = PatchTokenType("FIELD_NAME")

  /**
   * A file path in a path line, by the path rules of [PatchPathLine]: a path of a `diff ...` command, of a `--- `,
   * `+++ ` or `*** ` file header, of an `Index: ` line, or of a diffstat line.
   * Only the highlighting lexers make it. [PatchLexer] does not.
   */
  @JvmField
  val FILE_PATH: IElementType = PatchTokenType("FILE_PATH")

  @JvmField
  val ADDED_LINE: IElementType = PatchTokenType("ADDED_LINE")

  @JvmField
  val REMOVED_LINE: IElementType = PatchTokenType("REMOVED_LINE")

  /** A `! ` line of a context hunk. */
  @JvmField
  val CHANGED_LINE: IElementType = PatchTokenType("CHANGED_LINE")

  @JvmField
  val CONTEXT_LINE: IElementType = PatchTokenType("CONTEXT_LINE")

  /** A `\ No newline at end of file` line. */
  @JvmField
  val NO_NEWLINE_MARKER: IElementType = PatchTokenType("NO_NEWLINE_MARKER")

  /**
   * A composite, not a token. It holds one [COMMAND], [FILE_HEADER] or [INDEX_LINE] leaf, or the [TEXT] leaf of a
   * diffstat line.
   * Its PSI element is [PatchPathLine].
   */
  @JvmField
  internal val PATH_LINE: IElementType = IElementType("PATH_LINE", PatchLanguage)

  /**
   * A lazy composite, not a token. It holds the [HUNK_HEADER] leaf and the line leaves of one hunk.
   * Its PSI element is [PatchHunk]. See [PatchHunkType].
   */
  @JvmField
  internal val HUNK: IElementType = PatchHunkType()

  /**
   * A composite, not a token. It holds the header lines and the [HUNK] composites of one file.
   * Its PSI element is [PatchFileSection].
   */
  @JvmField
  internal val FILE_SECTION: IElementType = PatchBlockType("FILE_SECTION")
}
