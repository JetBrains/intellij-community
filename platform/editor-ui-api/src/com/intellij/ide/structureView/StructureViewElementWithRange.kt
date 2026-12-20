// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.structureView

import com.intellij.openapi.editor.Document
import com.intellij.openapi.util.TextRange
import org.jetbrains.annotations.ApiStatus

/** A structure element that can locate its declaration without PSI. */
@ApiStatus.Internal
interface StructureViewElementWithRange : StructureViewTreeElement {
  /** Returns the declaration range in [document], or null if the declaration is unavailable there. */
  fun getSourceRange(document: Document): TextRange?
}
