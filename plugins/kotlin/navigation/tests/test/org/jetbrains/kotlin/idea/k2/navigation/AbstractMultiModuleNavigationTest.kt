// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.navigation

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.psi.PsiFile
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.KotlinTestHelpers
import org.jetbrains.kotlin.idea.k2.navigation.AbstractKotlinNavigationToLibrarySourceTest.Companion.renderNavigationElement
import org.jetbrains.kotlin.idea.multiplatform.setupMppProjectFromDirStructure
import org.jetbrains.kotlin.idea.resolve.checkReferenceResolve
import org.jetbrains.kotlin.idea.resolve.getExpectedReferences as getExpectedReferencesWithMarker
import org.jetbrains.kotlin.idea.resolve.readResolveData
import org.jetbrains.kotlin.idea.test.KotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.TestMetadataUtil
import org.jetbrains.kotlin.idea.test.findFileWithCaret
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.jetbrains.kotlin.idea.test.runSkippingUnsupportedTarget
import org.jetbrains.kotlin.idea.test.util.slashedPath
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * Runs the reference resolve tests of a multiplatform project.
 * The test data directory of a test holds a directory for each module. One file holds the carets.
 * For each caret, the `// REF_K2:` lines give the expected targets. Without them, the `// REF:` lines give them.
 * A test with the `IGNORE_K2` directive must fail. The tests of a class share one project.
 */
abstract class AbstractMultiModuleNavigationTest {
    private val fixture: KotlinMultiModuleTestFixture by kotlinMultiModuleTestFixture(
        projectFixture,
        File(TestMetadataUtil.getTestDataPath(javaClass)).slashedPath,
    )

    /**
     * Runs the test of the directory [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ path -> runSkippingUnsupportedTarget { doTest(path) } }, javaClass, testDataFilePath)
    }

    private fun doTest(testDataDir: String) {
        val project = fixture.project
        timeoutRunBlocking(timeout = 2.minutes) {
            withContext(Dispatchers.EDT) { fixture.setupMppProjectFromDirStructure(File(testDataDir)) }
        }
        val actionFile = timeoutRunBlocking { readAction { project.findFileWithCaret() } }
        val virtualFilePath = actionFile.virtualFile!!.toNioPath()

        IgnoreTests.runTestIfNotDisabledByFileDirective(virtualFilePath, IgnoreTests.DIRECTIVES.IGNORE_K2) {
            val directiveFileText = timeoutRunBlocking { readAction { actionFile.text } }
            withCustomCompilerOptions(directiveFileText, project, fixture.module) {
                timeoutRunBlocking(timeout = 2.minutes) { doNavigationFixTest() }
            }
        }
    }

    private suspend fun doNavigationFixTest() {
        KotlinTestHelpers.registerChooserInterceptor(fixture.testRootDisposable)

        val project = fixture.project
        val actionFile = readAction { project.findFileWithCaret() }
        val virtualFile = actionFile.virtualFile!!
        fixture.configureByExistingFile(virtualFile)
        val actionFileText = readAction { actionFile.text }

        doSingleResolveTest(actionFileText, actionFile)
    }

    private suspend fun doSingleResolveTest(fileText: String, psiFile: PsiFile) {
        val offsets = readAction { fixture.editor!!.caretModel.allCarets.map { it.offset } }
        val singleCaret = offsets.size == 1
        for ((index, offset) in offsets.withIndex()) {
            val caretIndex = if (singleCaret) -1 else index + 1
            val expectedResolveData = readResolveData(fileText, getExpectedReferences(fileText, caretIndex))
            readAction {
                val psiReference = psiFile.findReferenceAt(offset)
                checkReferenceResolve(
                    expectedResolveData,
                    offset,
                    psiReference,
                    render = { renderNavigationElement(it) },
                    replacePlaceholders = false
                )
            }
        }
    }

    private fun getExpectedReferences(text: String, index: Int): List<String> {
        val additionalPrefix = "_K2"
        val prefix = "REF"
        return getExpectedReferencesWithMarker(text, index, prefix + additionalPrefix).ifEmpty {
            getExpectedReferencesWithMarker(text, index, prefix)
        }
    }

    private companion object {
        val projectFixture = kotlinMultiModuleTestProjectFixture()
    }
}
