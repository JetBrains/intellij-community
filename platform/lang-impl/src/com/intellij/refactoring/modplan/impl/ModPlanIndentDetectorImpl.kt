// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan.impl

import com.intellij.application.options.CodeStyle
import com.intellij.formatting.FormattingContext
import com.intellij.ide.scratch.ScratchUtil
import com.intellij.lang.LanguageFormatting
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.util.ProgressIndicatorUtils
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.util.io.FileUtilRt
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.codeStyle.CommonCodeStyleSettings.IndentOptions
import com.intellij.psi.codeStyle.DetectableIndentOptionsProvider
import com.intellij.psi.codeStyle.autodetect.FormatterBasedLineIndentInfoBuilder
import com.intellij.psi.codeStyle.autodetect.IndentUsageStatistics
import com.intellij.psi.codeStyle.autodetect.IndentUsageStatisticsImpl
import com.intellij.refactoring.modplan.ModPlanIndentDetector
import com.intellij.testFramework.LightVirtualFile

/** The timeout of the detection, as in the background detection of [DetectableIndentOptionsProvider]. */
private const val INDENT_COMPUTATION_TIMEOUT_MS: Long = 5_000

/** The thresholds of `IndentOptionsAdjusterImpl`. */
private const val RATE_THRESHOLD: Double = 0.8
private const val MAX_INDENT_TO_DETECT: Int = 8

/**
 * The detection of [DetectableIndentOptionsProvider], run at once instead of in the background: a copy of the indent options of the file
 * type, adjusted to the indent of the text. See the example of [ModPlanIndentDetector].
 *
 * It repeats `IndentOptionsDetectorImpl` and `IndentOptionsAdjusterImpl`, but takes the settings with [CodeStyle.getSettings] of the
 * [PsiFile]: `IndentOptionsDetectorImpl` passes the project and the virtual file, which needs `CodeStyleCachingService`, and the language
 * server has no such service.
 */
internal class ModPlanIndentDetectorImpl : ModPlanIndentDetector {
  override fun detectIndentOptions(file: PsiFile): IndentOptions? {
    val virtualFile = file.virtualFile ?: return null
    val document = file.viewProvider.document ?: return null
    val settings = CodeStyle.getSettings(file)
    if (!settings.AUTODETECT_INDENTS) return null
    // the checks of DetectableIndentOptionsProvider.isApplicableForFile; the language server has no provider, and its files are not
    // writable; in tests of the IDE the detection is off, as the detection of the editor
    val isApplicable = !ScratchUtil.isScratch(virtualFile) && DetectableIndentOptionsProvider.hasFormattingModelBuilder(virtualFile) &&
                       (DetectableIndentOptionsProvider.getInstance() == null ||
                        !ApplicationManager.getApplication().isUnitTestMode &&
                        virtualFile.isValid && virtualFile.isWritable && virtualFile !is LightVirtualFile)
    if (!isApplicable) return null
    if (document.lineCount < 3 || virtualFile.length > FileUtilRt.MEGABYTE) return null
    if (!PsiDocumentManager.getInstance(file.project).isCommitted(document) || !file.isValid || file.textLength != document.textLength) {
      return null
    }
    val modelBuilder = LanguageFormatting.INSTANCE.forContext(file) ?: return null
    val statistics = ProgressIndicatorUtils.withTimeout(INDENT_COMPUTATION_TIMEOUT_MS) {
      try {
        val rootBlock = modelBuilder.createModel(FormattingContext.create(file, settings)).rootBlock
        IndentUsageStatisticsImpl(FormatterBasedLineIndentInfoBuilder(document, rootBlock, ProgressManager.getGlobalProgressIndicator()).build())
      }
      catch (_: IndexNotReadyException) {
        null
      }
    } ?: return null
    val indentOptions = settings.getIndentOptions(virtualFile.fileType).clone() as IndentOptions
    adjust(indentOptions, statistics)
    return indentOptions
  }

  /** `IndentOptionsAdjusterImpl.adjust`. */
  private fun adjust(indentOptions: IndentOptions, statistics: IndentUsageStatistics) {
    val tabLines = statistics.totalLinesWithLeadingTabs
    val spaceLines = statistics.totalLinesWithLeadingSpaces
    if (tabLines > spaceLines) {
      if (indentOptions.USE_TAB_CHARACTER) return
      val continuationRatio = if (indentOptions.INDENT_SIZE == 0) 1 else indentOptions.CONTINUATION_INDENT_SIZE / indentOptions.INDENT_SIZE
      indentOptions.USE_TAB_CHARACTER = true
      indentOptions.INDENT_SIZE = indentOptions.TAB_SIZE
      indentOptions.CONTINUATION_INDENT_SIZE = indentOptions.TAB_SIZE * continuationRatio
    }
    else if (spaceLines.toDouble() / (spaceLines + tabLines) > RATE_THRESHOLD) {
      indentOptions.USE_TAB_CHARACTER = false
      val indentSize = findMostUsedIndentSize(statistics)
      if (indentSize > 0) {
        indentOptions.INDENT_SIZE = indentSize
      }
    }
  }

  /** `IndentOptionsAdjusterImpl.getPositiveIndentSize`: the most used indent other than 0, or -1 when no indent is used enough. */
  private fun findMostUsedIndentSize(statistics: IndentUsageStatistics): Int {
    val sizeCount = statistics.totalIndentSizesDetected
    if (sizeCount == 0) return -1
    var mostUsed = statistics.getKMostUsedIndentInfo(0)
    if (mostUsed.indentSize == 0) {
      if (sizeCount < 2) return -1
      mostUsed = statistics.getKMostUsedIndentInfo(1)
    }
    val usageRate = mostUsed.timesUsed.toDouble() / statistics.totalLinesWithLeadingSpaces
    return if (mostUsed.indentSize <= MAX_INDENT_TO_DETECT && usageRate > RATE_THRESHOLD) mostUsed.indentSize else -1
  }
}
