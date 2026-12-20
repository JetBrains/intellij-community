// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan.impl

import com.intellij.application.options.CodeStyle
import com.intellij.ide.scratch.ScratchUtil
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.util.ProgressIndicatorUtils
import com.intellij.psi.PsiFile
import com.intellij.psi.codeStyle.CommonCodeStyleSettings.IndentOptions
import com.intellij.psi.codeStyle.DetectAndAdjustIndentOptionsTask
import com.intellij.psi.codeStyle.DetectableIndentOptionsProvider
import com.intellij.psi.codeStyle.autodetect.IndentOptionsDetectorImpl
import com.intellij.refactoring.modplan.ModPlanIndentDetector

/**
 * The detection of [DetectableIndentOptionsProvider], run at once instead of in the background: a copy of the indent options of the file
 * type, adjusted to the indent of the text. See the example of [ModPlanIndentDetector].
 */
internal class ModPlanIndentDetectorImpl : ModPlanIndentDetector {
  override fun detectIndentOptions(file: PsiFile): IndentOptions? {
    val virtualFile = file.virtualFile ?: return null
    val document = file.viewProvider.document ?: return null
    val settings = CodeStyle.getSettings(file)
    if (!settings.AUTODETECT_INDENTS) return null
    val provider = DetectableIndentOptionsProvider.getInstance()
    // the language server has no provider, and its files are not writable
    val isApplicable = provider?.isApplicableForFile(virtualFile)
                       ?: (!ScratchUtil.isScratch(virtualFile) && DetectableIndentOptionsProvider.hasFormattingModelBuilder(virtualFile))
    if (!isApplicable) return null
    val adjuster = ProgressIndicatorUtils.withTimeout(DetectAndAdjustIndentOptionsTask.INDENT_COMPUTATION_TIMEOUT.toLong()) {
      IndentOptionsDetectorImpl(file.project, virtualFile, document, ProgressManager.getGlobalProgressIndicator()!!).indentOptionsAdjuster
    } ?: return null
    val indentOptions = settings.getIndentOptions(virtualFile.fileType).clone() as IndentOptions
    adjuster.adjust(indentOptions)
    return indentOptions
  }
}
