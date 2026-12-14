// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.psi

import com.intellij.lang.ASTNode
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.psi.PsiElement
import org.jetbrains.annotations.ApiStatus

/**
 * A hunk of a patch: a [PatchTokenTypes.HUNK_HEADER] leaf and the hunk lines after it, or hunk lines without a header
 * line.
 *
 * The rules of the parser:
 * - A hunk starts at a `@@` line, at a `***************` line, or at a hunk line that opens a hunk without a header.
 * - The `*** n ****` and `--- n ----` range lines of a context hunk are in the hunk.
 * - The line break sequences between two hunk lines are in the hunk. The line breaks after the last hunk line are not.
 *
 * The rules differ from `PatchReader`. `PatchReader` skips a hunk without a full `@@ -a,b +c,d @@` header and stops
 * a hunk at its counts. A [PatchHunk] keeps each hunk line, also the lines that `PatchReader` drops.
 *
 * The class is public, because the shared module does not see an `internal` declaration of this module.
 */
@ApiStatus.Internal
class PatchHunk internal constructor(node: ASTNode) : PatchElement(node) {
  /** The [PatchTokenTypes.HUNK_HEADER] leaf that opens the hunk, or null for a hunk without a header line. */
  internal val header: PsiElement?
    get() = firstChild?.takeIf { it.node.elementType == PatchTokenTypes.HUNK_HEADER }
}
