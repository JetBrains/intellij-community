// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.inspections

import com.intellij.analysis.AnalysisScope
import com.intellij.codeHighlighting.HighlightDisplayLevel
import com.intellij.codeHighlighting.Pass
import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.codeInspection.GlobalInspectionTool
import com.intellij.codeInspection.InspectionProfileEntry
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.ex.LocalInspectionToolWrapper
import com.intellij.codeInspection.ui.InspectionToolPresentation
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.profile.codeInspection.ProjectInspectionProfileManager
import com.intellij.testFramework.InspectionTestUtil
import com.intellij.testFramework.createGlobalContextForTool
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import junit.framework.TestCase.fail
import org.jdom.Element
import org.jetbrains.kotlin.idea.highlighter.AbstractHighlightingPassBase
import org.jetbrains.kotlin.psi.KtFile

fun runInspection(
    inspection: LocalInspectionTool, project: Project, files: List<VirtualFile>? = null, withTestDir: String? = null
): InspectionToolPresentation {
    val wrapper = LocalInspectionToolWrapper(inspection)

    val scope = if (files != null) AnalysisScope(project, files) else AnalysisScope(project)
    scope.invalidate()
    val globalContext = createGlobalContextForTool(scope, project, listOf(wrapper))
    InspectionTestUtil.runTool(wrapper, scope, globalContext)
    if (withTestDir != null) {
        InspectionTestUtil.compareToolResults(globalContext, wrapper, false, withTestDir)
    }
    return globalContext.getPresentation(wrapper)
}

fun runInspection(
    inspectionClass: Class<*>, project: Project,
    settings: Element? = null, files: List<VirtualFile>? = null, withTestDir: String? = null
): InspectionToolPresentation {
    @Suppress("UNCHECKED_CAST")
    val profileEntryClass = inspectionClass as Class<InspectionProfileEntry>

    val inspection = InspectionTestUtil.instantiateTools(listOf(profileEntryClass)).singleOrNull()
        ?: error("Can't create `$inspectionClass` inspection")

    if (settings != null) {
        inspection.readSettings(settings)
    }

    val localInspection = when (inspection) {
        is LocalInspectionTool -> inspection
        is GlobalInspectionTool -> inspection.sharedLocalInspectionTool
            ?: error("Global inspection ${inspection::class} without local counterpart")
        else -> error("Unknown class for inspection instance")
    }

    return runInspection(localInspection, project, files, withTestDir)
}

fun CodeInsightTestFixture.configureLocalInspection(
    inspection: LocalInspectionTool,
    inspectionSettings: Element?
) {
    enableInspections(inspection::class.java)

    // Use WARNING to support DO_NOT_SHOW.
    val inspectionProfile = ProjectInspectionProfileManager.getInstance(project).currentProfile
    val state = inspectionProfile.getToolDefaultState(inspection.shortName, project)
    state.level = HighlightDisplayLevel.WARNING
    inspectionSettings?.let { state.tool.tool.readSettings(it) }
}

fun checkLocalInspectionHighlights(
    highlightInfos: List<HighlightInfo>,
    expectedProblemString: String?,
    expectedHighlightString: String?
) {
    LocalInspectionExpectation(expectedProblemString).check(highlightInfos) { it.description }
    if (highlightInfos.isEmpty()) return

    val expectedHighlightType = when (expectedHighlightString) {
        null -> null
        ProblemHighlightType.GENERIC_ERROR_OR_WARNING.name -> HighlightDisplayLevel.WARNING.name
        else -> expectedHighlightString
    }

    if (expectedHighlightType != null && highlightInfos.any { expectedHighlightType !in it.type.toString() }) {
        fail(
            "Expected the following problem highlight type: $expectedHighlightType\n" +
                    "Actual type: ${highlightInfos.joinToString { it.type.toString() }}"
        )
    }
}

fun CodeInsightTestFixture.collectLocalInspectionHighlights(passIdsToIgnore: IntArray): List<HighlightInfo> {
    val psiFile = file
    val (caretOffset, isScript) = runReadActionBlocking {
        this.caretOffset to ((psiFile as? KtFile)?.isScript() == true)
    }
    return AbstractHighlightingPassBase.ignoreThesePassesInTests {
        CodeInsightTestFixtureImpl.instantiateAndRun(psiFile, editor, passIdsToIgnore, isScript)
            .filter { it.description != null && caretOffset in it.startOffset..it.endOffset }
    }
}

fun localInspectionPassesToIgnore(): IntArray = intArrayOf(
    Pass.LINE_MARKERS,
    Pass.SLOW_LINE_MARKERS,
    Pass.EXTERNAL_TOOLS,
    Pass.POPUP_HINTS,
    Pass.UPDATE_ALL,
    Pass.UPDATE_FOLDING,
    Pass.WOLF
)