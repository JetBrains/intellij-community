// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.

package org.jetbrains.kotlin.tools.projectWizard.wizard

import com.intellij.codeInspection.ex.LocalInspectionToolWrapper
import com.intellij.idea.IJIgnore
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.enableInspectionTool
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.jetbrains.kotlin.idea.codeInsight.inspections.ReplaceUntilWithRangeUntilInspection
import org.jetbrains.kotlin.tools.projectWizard.cli.BuildSystem
import org.jetbrains.plugins.gradle.settings.DistributionType
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Paths

@TestApplication
class ScriptHighlightingGradleDistributionTypeTest {
    // Each test gets a new project: the wizard links a Gradle project to the project and imports its modules.
    private val projectFixture = projectFixture(openAfterCreation = true)
    private val wizardImport by newWizardProjectImportFixture(projectFixture)

    @Test
    @IJIgnore(issue = "KTIJ-35263")
    fun testScriptHighlightingGradleWrapped() {
        doTest(DistributionType.WRAPPED)
    }

    @Test
    @IJIgnore(issue = "KTIJ-35263")
    fun testScriptHighlightingGradleDefaultWrapped() {
        doTest(DistributionType.DEFAULT_WRAPPED)
    }

    @Test
    @IJIgnore(issue = "KTIJ-35263")
    fun testScriptHighlightingGradleBundled() {
        doTest(DistributionType.BUNDLED)
    }

    private fun doTest(distributionType: DistributionType) {
        // Enable inspection to avoid "Can't find tools" exception (only reproducible on TeamCity)
        val wrapper = LocalInspectionToolWrapper(ReplaceUntilWithRangeUntilInspection())
        enableInspectionTool(wizardImport.project, wrapper, wizardImport.testDisposable)

        val directory = Paths.get("consoleApplication")
        val tempDirectory = Files.createTempDirectory(null)

        wizardImport.prepareGradleBuildSystem(tempDirectory, distributionType)

        wizardImport.runWizard(directory, BuildSystem.GRADLE_KOTLIN_DSL, tempDirectory)

        // we need code inside invokeLater in org.jetbrains.kotlin.idea.core.script.ucache.ScriptClassRootsUpdater.notifyRootsChanged
        // to be executed
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

        wizardImport.checkScriptConfigurationsIfAny()
    }
}
