// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.inspections.tests

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.base.util.getString
import org.jetbrains.kotlin.idea.refactoring.refreshRecursively
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File
import kotlin.io.path.Path

/**
 * Runs a local inspection on a project that the `before` directory of the test holds, and compares the project with the `after` directory.
 * The `.test` JSON file of the test names the main file, the `k2InspectionClass`, the expected `problem` and the `fix`.
 */
abstract class AbstractK2MultiFileLocalInspectionTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the test of the `.test` file [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    @AfterEach
    fun invalidateK2Caches() {
        runInEdtAndWait { fixture.project.invalidateCaches() }
    }

    private fun doTest(pathInString: String) {
        IgnoreTests.runTestIfNotDisabledByFileDirective(Path(pathInString), IgnoreTests.DIRECTIVES.IGNORE_K2, "after") {
            doMultiFileTest(pathInString)
        }
    }

    private fun doMultiFileTest(path: String) {
        val testFile = File(path)
        val config = JsonParser.parseString(FileUtil.loadFile(testFile, true)) as JsonObject

        val mainFilePath = config.getString("mainFile")
        val mainFile = File(testFile.parent, "before/$mainFilePath")
        val mainFileText = FileUtil.loadFile(mainFile, true)
        assertTrue(mainFileText.contains("<caret>"), "\"<caret>\" is missing in file \"$mainFilePath\"")

        val inspection = Class.forName(config.getString("k2InspectionClass")).getDeclaredConstructor().newInstance() as LocalInspectionTool
        val problemExpectedString = config["problem"]?.asString // null means "some problem", "none" means no problem
        val localFixTextString = config["fix"]?.asString // null means "some single fix" or "none" if no problem expected
        val inspectionSettings = LocalInspectionTester.loadInspectionSettings(testFile)

        val expectedHighlightString = InTextDirectivesUtils.findStringWithPrefixes(
            mainFileText, "// ${LocalInspectionTester.EXPECTED_PROBLEM_HIGHLIGHT_TYPE}: "
        )

        val testDataDirectory = File(fixture.testDataPath)
        val beforeDir = FileUtil.toSystemIndependentName(FileUtil.getRelativePath(testDataDirectory, testFile.parentFile)!!) + "/before"
        val beforeVFile = fixture.copyDirectoryToProject(beforeDir, "")
        runInEdtAndWait { PsiDocumentManager.getInstance(fixture.project).commitAllDocuments() }

        val afterDir = beforeDir.substringBeforeLast("/") + "/after"
        val afterDirIOFile = File(testDataDirectory, afterDir)
        val afterVFile = StandardFileSystems.local().findFileByPath(afterDirIOFile.absolutePath)!!
        refreshRecursively(afterVFile)

        fixture.configureFromTempProjectFile(mainFilePath)
        LocalInspectionTester(fixture)
            .runInspectionWithFixesAndCheck(inspection, problemExpectedString, expectedHighlightString, localFixTextString, inspectionSettings)

        runInEdtAndWait {
            PsiDocumentManager.getInstance(fixture.project).commitAllDocuments()
            FileDocumentManager.getInstance().saveAllDocuments()
            PlatformTestUtil.assertDirectoriesEqual(afterVFile, beforeVFile)
        }
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
