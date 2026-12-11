// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.highlighter

import com.intellij.codeInsight.daemon.impl.HighlightInfoType
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.editor.ex.EditorSettingsExternalizable
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiFile
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import it.unimi.dsi.fastutil.Hash
import it.unimi.dsi.fastutil.objects.ObjectOpenCustomHashSet
import org.jetbrains.kotlin.codeMetaInfo.model.CodeMetaInfo
import org.jetbrains.kotlin.codeMetaInfo.renderConfigurations.AbstractCodeMetaInfoRenderConfiguration
import org.jetbrains.kotlin.idea.codeMetaInfo.CodeMetaInfoTestCase
import org.jetbrains.kotlin.idea.codeMetaInfo.models.AbstractHighlightingCodeMetaInfo
import org.jetbrains.kotlin.idea.codeMetaInfo.renderConfigurations.FileLevelHighlightingConfiguration
import org.jetbrains.kotlin.idea.codeMetaInfo.renderConfigurations.HighlightingConfiguration
import org.jetbrains.kotlin.idea.test.Directives
import java.io.File
import java.util.Objects

const val CHECK_SYMBOL_NAMES = "CHECK_SYMBOL_NAMES"
const val HIGHLIGHT_SEVERITY = "HIGHLIGHT_SEVERITY"

const val ALLOW_ERRORS = "ALLOW_ERRORS"
private const val HIGHLIGHT_WARNINGS = "HIGHLIGHT_WARNINGS"
private const val HIGHLIGHTER_ATTRIBUTES_KEY = "HIGHLIGHTER_ATTRIBUTES_KEY"
private const val DUMB_MODE = "DUMB_MODE"

fun checkHighlighting(
    file: PsiFile,
    expectedHighlightingFile: File,
    globalDirectives: Directives,
    project: Project,
    highlightWarnings: Boolean? = false,
    severityOption: HighlightingConfiguration.SeverityRenderingOption = HighlightingConfiguration.SeverityRenderingOption.Companion.ONLY_NON_INFO
) {
    val highlightSeverity = globalDirectives.highlightSeverity()
    // compatibility mode
        ?: if (CHECK_SYMBOL_NAMES in globalDirectives) HighlightInfoType.SYMBOL_TYPE_SEVERITY else HighlightSeverity.INFORMATION

    val highlightingRenderConfiguration = HighlightingConfiguration(
        descriptionRenderingOption = HighlightingConfiguration.DescriptionRenderingOption.IF_NOT_NULL,
        renderSeverityOption = severityOption,
        renderHighlightingAttributesKey = HIGHLIGHTER_ATTRIBUTES_KEY in globalDirectives,
        severityLevel = highlightSeverity
    )

    val codeMetaInfoTestCase = HighlightingCodeMetaInfoChecker(
        codeMetaInfoTypes = listOf(highlightingRenderConfiguration, FileLevelHighlightingConfiguration(severityLevel = highlightSeverity)),
        filterMetaInfo = createMetaInfoFilter(
            allowErrorHighlighting = ALLOW_ERRORS in globalDirectives,
            highlightWarnings = highlightWarnings == true || HIGHLIGHT_WARNINGS in globalDirectives,
        ),
        dumbMode = DUMB_MODE in globalDirectives
    )

    val settings = EditorSettingsExternalizable.getInstance()
    val oldMode = runInEdtAndGet { settings.isFocusMode }
    try {
        runInEdtAndWait { settings.isFocusMode = expectedHighlightingFile.parentFile.name == "focusMode" }
        val virtualFile = runReadActionBlocking { file.virtualFile }
        codeMetaInfoTestCase.checkFile(virtualFile, expectedHighlightingFile, project)
    } finally {
        runInEdtAndWait { settings.isFocusMode = oldMode }
    }
}

private fun Directives.highlightSeverity(): HighlightSeverity? {
    return this[HIGHLIGHT_SEVERITY]?.let {
        when (it) {
            "INFORMATION" -> HighlightSeverity.INFORMATION
            "WARNING" -> HighlightSeverity.WARNING
            "ERROR" -> HighlightSeverity.ERROR
            "WEAK_WARNING" -> HighlightSeverity.WEAK_WARNING
            "TEXT_ATTRIBUTES" -> HighlightSeverity.TEXT_ATTRIBUTES
            "SYMBOL_TYPE_SEVERITY" -> HighlightInfoType.SYMBOL_TYPE_SEVERITY
            else -> error("$it is not supported as a value of HIGHLIGHT_SEVERITY")
        }
    }
}

/**
 * This filter serves two purposes:
 * - Fail the test on ERRORS, since we don't want to have ERRORS in the tests for a regular highlighting
 * - Filter WARNINGS, since they're provided by the compiler and (usually) aren't interesting to us in the context of highlighting
 * - Filter exact highlightings duplicates. It is a workaround about a bug in old FE10 highlighting, which sometimes highlights
 * something twice
 */
private fun createMetaInfoFilter(allowErrorHighlighting: Boolean, highlightWarnings: Boolean): (CodeMetaInfo) -> Boolean {
    val forbiddenSeverities = setOf(HighlightSeverity.ERROR)

    val ignoredSeverities = setOf(HighlightSeverity.WARNING, HighlightSeverity.WEAK_WARNING)

    val seenMetaInfos = ObjectOpenCustomHashSet(object : Hash.Strategy<AbstractHighlightingCodeMetaInfo> {
        override fun equals(left: AbstractHighlightingCodeMetaInfo?, right: AbstractHighlightingCodeMetaInfo?): Boolean {
            if (left === right) {
                return true
            }
            if (left == null || right == null) {
                return false
            }

            return left.start == right.start &&
                    left.end == right.end &&
                    left.tag == right.tag &&
                    left.highlightingInfo == right.highlightingInfo
        }

        override fun hashCode(metaInfo: AbstractHighlightingCodeMetaInfo?): Int {
            if (metaInfo == null) {
                return 0
            }
            return Objects.hash(metaInfo.start, metaInfo.end, metaInfo.tag)
        }
    })

    return filter@{ metaInfo ->
        require(metaInfo is AbstractHighlightingCodeMetaInfo)
        val highlightingInfo = metaInfo.highlightingInfo

        require(highlightingInfo.severity !in forbiddenSeverities || allowErrorHighlighting) {
            """
                    |Severity ${highlightingInfo.severity} should never appear in highlighting tests. Please, correct the testData.
                    |HighlightingInfo=$highlightingInfo
                """.trimMargin()
        }

        if (highlightingInfo.severity in ignoredSeverities && !highlightWarnings) return@filter false

        seenMetaInfos.add(metaInfo)
    }
}

private class HighlightingCodeMetaInfoChecker(
    codeMetaInfoTypes: Collection<AbstractCodeMetaInfoRenderConfiguration>,
    filterMetaInfo: (CodeMetaInfo) -> Boolean,
    dumbMode: Boolean,
) : CodeMetaInfoTestCase(codeMetaInfoTypes = codeMetaInfoTypes, filterMetaInfo = filterMetaInfo, dumbMode = dumbMode)
