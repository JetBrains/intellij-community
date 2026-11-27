// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.psi

import com.intellij.lang.ASTNode
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.annotations.ApiStatus

/**
 * A file section of a patch: the header lines and the [PatchHunk] elements of one file.
 * The preface of a mail, its trailer and the next mail of a mail series stay at the file level.
 *
 * The rules of the parser:
 * - The header pair of a section is its first two file header lines, as `--- ` and `+++ `, or `*** ` and `--- `.
 *   The format of a section is the format of its first file header, or else of its first hunk: a `*** ` header or a
 *   context hunk gives a context section, and another header or hunk a unified section.
 * - A section starts at an `Index: ` line, except in a section with a hunk or with a header pair.
 * - A section starts at a `diff` line. A `diff` line after an `Index: ` line stays in its section when no file header
 *   and no hunk are between them, as in an IDEA patch.
 * - A section starts at a `--- ` or `*** ` file header when no section is open. When the open section has a hunk or a
 *   header pair, the file start of its format ends it: a `--- ` line in a unified section, a `*** ` line in a context
 *   section, as in a plain `diff -u`. Another file header stays in the section, as `PatchReader` skips it.
 * - A text line before the first hunk is in the section. A run of text lines and `Index: ` lines after a hunk is in the
 *   section only when a hunk follows the run. Otherwise the section ends before the run.
 * - When an `Index: ` line stays in a section, and only text lines follow it up to the end of the section, the next
 *   section starts at that `Index: ` line, as in an IDEA patch with more files.
 * - A hunk outside a section is legal, as in the `apply_patch` format.
 *
 * The rules differ from `PatchReader`. `PatchReader` starts a file patch at a `diff --git`, `--- ` or `*** ` line and
 * skips the other lines. A [PatchFileSection] also holds the `Index: ` line and the text lines of its header.
 * As in `PatchReader`, a hunk after text lines or `Index: ` lines belongs to the file of the hunk before them.
 */
@ApiStatus.Internal
class PatchFileSection(node: ASTNode) : PatchElement(node)


/** Returns the [PatchPathLine] children of the section, in the text order. */
internal fun PatchFileSection.pathLines(): List<PatchPathLine> =
  PsiTreeUtil.getChildrenOfTypeAsList(this, PatchPathLine::class.java)