// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.navigationToolbar

import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.platform.navbar.testFramework.contextNavBarPathStrings
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.junit.jupiter.api.Assertions.assertEquals
import java.io.File

/**
 * Runs the navigation bar tests. The `// NAV_BAR_ITEMS:` lines of the file give the expected items at the caret.
 */
abstract class AbstractKotlinNavBarTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    // inspired by: com.intellij.ide.navigationToolbar.JavaNavBarTest#assertNavBarModel
    private fun doTest(testPath: String) {
        val dataFile = File(testPath)
        withCustomCompilerOptions(dataFile.readText(), fixture.project, fixture.module) {
            val psiFile = fixture.configureByFile(dataFile.name)
            ReadAction.computeBlocking<Unit, RuntimeException> {
                val actualItems = contextNavBarPathStrings((fixture.editor as EditorEx).dataContext)
                val expectedItems = InTextDirectivesUtils.findListWithPrefixes(psiFile.text, "// NAV_BAR_ITEMS:")
                assertEquals(expectedItems, actualItems)
            }
        }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}