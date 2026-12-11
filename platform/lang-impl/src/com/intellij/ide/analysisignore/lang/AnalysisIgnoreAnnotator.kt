// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.analysisignore.lang

import com.intellij.codeInspection.util.InspectionMessage
import com.intellij.ide.analysisignore.ANALYSIS_IGNORE_ENABLED_KEY
import com.intellij.ide.analysisignore.AnalysisIgnorePattern
import com.intellij.ide.analysisignore.AnalysisIgnoreUnsupported
import com.intellij.ide.analysisignore.AnalysisIgnoreValidated
import com.intellij.lang.LangBundle
import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.PsiElement

/**
 * Marks each pattern that the reader skips, so that a line copied from a `.gitignore` file does not stop working without a sign.
 * The check is the one of the reader: [AnalysisIgnorePattern.validate].
 */
internal class AnalysisIgnoreAnnotator : Annotator, DumbAware {
  override fun annotate(element: PsiElement, holder: AnnotationHolder) {
    if (element.node.elementType != AnalysisIgnoreElementTypes.PATTERN) return
    // With the file turned off, the reader skips every line, not only this one.
    if (!Registry.`is`(ANALYSIS_IGNORE_ENABLED_KEY, true)) return
    val source = AnalysisIgnorePattern.patternSource(element.text) ?: return
    val validated = AnalysisIgnorePattern.validate(source) as? AnalysisIgnoreValidated.Unsupported ?: return
    holder.newAnnotation(HighlightSeverity.WARNING, unsupportedMessage(validated.reason)).create()
  }
}

internal fun unsupportedMessage(reason: AnalysisIgnoreUnsupported): @InspectionMessage String = when (reason) {
  AnalysisIgnoreUnsupported.Negation -> LangBundle.message("analysis.ignore.unsupported.negation")
  AnalysisIgnoreUnsupported.CharacterClass -> LangBundle.message("analysis.ignore.unsupported.character.class")
  AnalysisIgnoreUnsupported.Escape -> LangBundle.message("analysis.ignore.unsupported.escape")
  is AnalysisIgnoreUnsupported.AsteriskRun -> LangBundle.message("analysis.ignore.unsupported.asterisk.run")
  AnalysisIgnoreUnsupported.PartialDoubleAsterisk -> LangBundle.message("analysis.ignore.unsupported.partial.double.asterisk")
  AnalysisIgnoreUnsupported.SeparatorsOnly -> LangBundle.message("analysis.ignore.unsupported.separators.only")
}
