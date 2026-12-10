// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.injection

import com.intellij.openapi.application.EDT
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.highlighter.ALLOW_ERRORS
import org.jetbrains.kotlin.idea.highlighter.checkHighlighting
import org.jetbrains.kotlin.idea.test.Directives
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import java.nio.file.Paths

/**
 * The base of the generated tests that check the highlighting of the Kotlin code in Markdown files.
 * The generated `@Test` methods call [runTest].
 */
abstract class AbstractK2KotlinInMarkdownHighlightingTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    fun doTest(testdataPath: String): Unit = timeoutRunBlocking {
        val testDataFile = Paths.get(testdataPath).toFile()
        require(testDataFile.extension == "md") { "Only markdown files are supported" }
        myFixture.configureByFile(testDataFile.name)
        withContext(Dispatchers.EDT) {
            checkHighlighting(
                myFixture.file,
                expectedHighlightingFile = testDataFile.resolveSibling(testDataFile.name + ".highlighting"),
                Directives().apply { put(ALLOW_ERRORS, "")},
                myFixture.project
            )
        }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}