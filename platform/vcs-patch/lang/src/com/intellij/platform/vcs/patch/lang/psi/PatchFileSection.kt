// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.psi

import com.intellij.lang.ASTNode
import com.intellij.psi.util.PsiTreeUtil

/**
 * A file section of a patch: the header lines and the [PatchHunk] elements of one file.
 * The preface of a mail, its trailer and the next mail of a mail series stay at the file level.
 *
 * The rules of the parser:
 * - A section starts at an `Index: ` line.
 * - A section starts at a `diff` line. A `diff` line after an `Index: ` line stays in its section when no file header
 *   and no hunk are between them, as in an IDEA patch.
 * - A section starts at a `--- ` or `*** ` file header when no section is open or the open section has a hunk, as in a
 *   plain `diff -u`. A file header in a section without a hunk stays in it.
 * - A text line before the first hunk is in the section. A text line after a hunk ends the section.
 * - A hunk outside a section is legal, as in the `apply_patch` format.
 *
 * The rules differ from `PatchReader`. `PatchReader` starts a file patch at a `diff --git`, `--- ` or `*** ` line and
 * skips the other lines. A [PatchFileSection] also holds the `Index: ` line and the text lines of its header.
 */
internal class PatchFileSection(node: ASTNode) : PatchElement(node)


/** Returns the [PatchPathLine] children of the section, in the text order. */
internal fun PatchFileSection.pathLines(): List<PatchPathLine> =
  PsiTreeUtil.getChildrenOfTypeAsList(this, PatchPathLine::class.java)