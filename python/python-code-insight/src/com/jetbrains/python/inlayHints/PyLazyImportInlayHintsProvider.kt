// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inlayHints

import com.intellij.codeInsight.hints.declarative.HintFormat
import com.intellij.codeInsight.hints.declarative.InlayHintsCollector
import com.intellij.codeInsight.hints.declarative.InlayHintsProvider
import com.intellij.codeInsight.hints.declarative.InlayTreeSink
import com.intellij.codeInsight.hints.declarative.InlineInlayPosition
import com.intellij.codeInsight.hints.declarative.SharedBypassCollector
import com.intellij.openapi.editor.Editor
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.psi.PyImportStatementBase

/**
 * Renders a "lazy " prefix before `import`/`from` statements whose modules are listed in
 * the top-level `__lazy_modules__`, emulating the PEP 810 `lazy import` / `lazy from ... import ...`
 * syntax available starting with Python 3.15.
 */
class PyLazyImportInlayHintsProvider : InlayHintsProvider {
  override fun createCollector(file: PsiFile, editor: Editor): InlayHintsCollector = Collector()

  private class Collector : SharedBypassCollector {
    override fun collectFromElement(element: PsiElement, sink: InlayTreeSink) {
      if (element !is PyImportStatementBase) return
      if (element.isLazy) return
      if (!element.isEffectivelyLazy) return

      sink.addPresentation(
        position = InlineInlayPosition(element.textRange.startOffset, false),
        hintFormat = HintFormat.default,
        tooltip = PyPsiBundle.message("INLAY.lazy.import.tooltip"),
      ) {
        text("lazy ")
      }
    }
  }
}
