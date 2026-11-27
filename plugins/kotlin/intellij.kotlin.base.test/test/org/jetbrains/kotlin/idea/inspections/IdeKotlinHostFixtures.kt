// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.inspections

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.LightJavaProject
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.AnalysisHostTest
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.test.KotlinLightProjectDescriptor
import org.jetbrains.kotlin.test.util.invalidateCaches
import java.io.File

internal class IdeKotlinHostFixtures : KotlinHostFixtures {
    override val host: AnalysisHostTest.Host = AnalysisHostTest.Host.IDE

    private class IdeKotlinTestProject(val fixture: TestFixture<LightJavaProject>) : KotlinTestProject

    override fun projectFixture(descriptor: KotlinLightProjectDescriptor): TestFixture<KotlinTestProject> {
        val lightProject = lightJavaProjectFixture(descriptor)
        return testFixture("ideKotlinProject") {
            lightProject.init()
            initialized(IdeKotlinTestProject(lightProject)) {}
        }
    }

    override fun inspectionFixture(project: TestFixture<KotlinTestProject>): TestFixture<KotlinInspectionFixture> =
        testFixture("ideKotlinInspection") {
            val lightProject = (project.init() as IdeKotlinTestProject).fixture
            val fixture = lightJavaCodeInsightFixture(lightProject).init()

            initialized(object : KotlinInspectionFixture {
                override fun checkWarnings(testFile: File): Unit = timeoutRunBlocking {
                    val testPath = testFile.toPath()
                    val test = InspectionWarningTestData(testPath)
                    skipUnsupportedWarningTestData(testPath, test)

                    val expectedProblem = test.expectedProblem
                    val expectedHighlightType = test.expectedHighlightType
                    val inspectionClassName = LocalInspectionTestDataLoader.loadInspectionClassName(testFile)

                    val settings = LocalInspectionTestDataLoader.loadInspectionSettings(testFile)
                    val extraFileNames = LocalInspectionTestDataLoader.findExtraFileNames(testFile)

                    withContext(Dispatchers.EDT) {
                        val inspection = Class.forName(inspectionClassName).getDeclaredConstructor().newInstance() as LocalInspectionTool
                        fixture.testDataPath = testFile.parent
                        fixture.setCaresAboutInjection(!test.useHostEditor)
                        fixture.configureByFiles(testFile.name, *extraFileNames.toTypedArray())
                        fixture.configureLocalInspection(inspection, settings)

                        val highlightInfos = fixture.collectLocalInspectionHighlights(localInspectionPassesToIgnore())
                        checkLocalInspectionHighlights(highlightInfos, expectedProblem, expectedHighlightType)
                    }
                }
            }) {
                withContext(Dispatchers.EDT) { fixture.project.invalidateCaches() }
            }
        }
}
