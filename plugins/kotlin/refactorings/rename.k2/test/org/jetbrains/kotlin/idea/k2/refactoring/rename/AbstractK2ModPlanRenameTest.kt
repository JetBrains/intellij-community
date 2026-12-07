// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.rename

import com.intellij.openapi.application.runReadAction
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.util.PsiUtilCore
import com.intellij.psi.util.parentOfTypes
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.testFramework.ModPlanRenameTestSupport
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.core.util.toPsiFile
import org.jetbrains.kotlin.idea.test.Directives
import org.jetbrains.kotlin.idea.test.KotlinBaseTest.TestFile
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.TestFiles
import org.jetbrains.kotlin.idea.test.extractMarkerOffset
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import java.io.File
import kotlin.io.path.Path

/**
 * The tests of the rename of Kotlin with no user, run on the ModPlan engine: the analysis on a background thread, as the MCP tool runs it,
 * and the write of one command on copies of the files.
 */
abstract class AbstractK2ModPlanRenameTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, defaultDescriptor = DESCRIPTOR)
    private val project get() = myFixture.project

    @AfterEach
    fun invalidateProjectCaches() {
        project.invalidateCaches()
    }

    /**
     * Runs the test for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(testDataPath: String) {
        IgnoreTests.runTestIfNotDisabledByFileDirective(
            Path(testDataPath),
            IgnoreTests.DIRECTIVES.IGNORE_K2,
            test = { doMultiFileTest(configureMultiFileTest(testDataPath), File(testDataPath)) }
        )
    }

    /**
     * Splits the main file [testDataPath] at the `// FILE:` directives, and adds each file to the project.
     * A `<main file>.lib` library file is not supported, and it fails the test.
     */
    private fun configureMultiFileTest(testDataPath: String): List<PsiFile> {
        val mainFile = File(testDataPath)
        check(!File("$testDataPath.lib").exists()) { "The library file of $testDataPath is not supported" }
        val testFiles = TestFiles.createTestFiles(
            /* testFileName = */ mainFile.name.takeIf { it.endsWith("kt") || it.endsWith("kts") } ?: "single.kt",
            /* expectedText = */ mainFile.readText(),
            object : TestFiles.TestFileFactoryNoModules<TestFile>() {
                override fun create(fileName: String, text: String, directives: Directives): TestFile {
                    return TestFile(fileName, text, directives)
                }
            },
        )
        val virtualFiles = testFiles.map { myFixture.tempDirFixture.createFile(it.name, it.content) }
        return runReadAction { virtualFiles.mapNotNull { it.toPsiFile(project) } }
    }

    /** The marker and the rename run on the EDT, with the analysis allowed there, as in the JUnit 3 test. The plan is made off the EDT. */
    @OptIn(KaAllowAnalysisOnEdt::class)
    private fun doMultiFileTest(files: List<PsiFile>, testDataFile: File) {
        val mainFile = files.first()
        myFixture.configureFromExistingVirtualFile(mainFile.virtualFile)

        val doc = runReadAction { PsiDocumentManager.getInstance(project).getDocument(mainFile) }
        val marker = runInEdtAndGet { doc?.extractMarkerOffset(project, "<caret>") } ?: -1

        val mainFileText = runReadAction { mainFile.text }
        val newName = InTextDirectivesUtils.findStringWithPrefixes(mainFileText, "// NEW_NAME: ")
            ?: InTextDirectivesUtils.findStringWithPrefixes(mainFileText, "// RENAME: ")
            ?: error("Directive // NEW_NAME: <name> is missing in ${mainFile.name}")

        val target = runReadAction { findTargetElement(mainFile, marker) }
        runInEdtAndWait {
            allowAnalysisOnEdt { ModPlanRenameTestSupport.renameOnModPlan(project, target, newName, ModPlanOptionValues.EMPTY) }
        }

        checkResults(files, testDataFile)
    }

    private fun findTargetElement(file: PsiFile, markerOffset: Int): PsiElement {
        val offset = if (markerOffset >= 0) markerOffset else myFixture.caretOffset
        val element = PsiUtilCore.getElementAtOffset(file, offset).takeIf { it !is PsiWhiteSpace && it !is PsiFile }
            ?: (if (offset > 0) PsiUtilCore.getElementAtOffset(file, offset - 1) else null)?.takeIf { it !is PsiFile }

        return element?.parentOfTypes(KtNamedDeclaration::class, PsiNamedElement::class, withSelf = true)
            ?: error("Target element to rename not found at caret in ${file.name}")
    }

    private fun checkResults(initialFiles: List<PsiFile>, testDataFile: File) {
        val afterFile = File("${testDataFile.path}.after")
        if (!afterFile.exists()) {
            return
        }

        val afterText = afterFile.readText()
        if (afterText.contains("// FILE:")) {
            val afterSubFiles = TestFiles.createTestFiles(
                /* testFileName = */ "single.kt",
                /* expectedText = */ afterText,
                object : TestFiles.TestFileFactoryNoModules<TestFile>() {
                    override fun create(fileName: String, text: String, directives: Directives): TestFile {
                        return TestFile(fileName, text, directives)
                    }
                }
            )

            val candidateDirs = (initialFiles.mapNotNull { it.virtualFile?.parent } +
                    listOfNotNull(myFixture.file?.virtualFile?.parent, myFixture.tempDirFixture.getFile(""))).distinct()

            for (expectedFile in afterSubFiles) {
                val actualVFile = candidateDirs.firstNotNullOfOrNull { it.findFileByRelativePath(expectedFile.name) }
                    ?: initialFiles.firstNotNullOfOrNull { if (it.virtualFile?.name == expectedFile.name) it.virtualFile else null }
                    ?: myFixture.findFileInTempDir(expectedFile.name)
                    ?: myFixture.tempDirFixture.getFile(expectedFile.name)
                    ?: error("Expected file ${expectedFile.name} was not found after rename. Available files: ${candidateDirs.flatMap { it.children.toList() }.map { it.name }}")
                val actualText = runReadAction { actualVFile.toPsiFile(project)?.text }
                    ?: error("PsiFile for ${expectedFile.name} not found")
                assertEquals(
                    expectedFile.content.withoutFileDirectives(),
                    actualText.withoutFileDirectives(),
                    "Content mismatch for file ${expectedFile.name}",
                )
            }
        } else {
            myFixture.checkResultByFile("${testDataFile.name}.after")
        }
    }

    private fun String.withoutFileDirectives(): String =
        lines().filterNot { it.startsWith("// FILE:") }.joinToString("\n").trim()

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
