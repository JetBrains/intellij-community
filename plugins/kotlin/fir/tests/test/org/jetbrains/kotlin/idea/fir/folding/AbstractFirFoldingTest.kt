// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.folding

import org.jetbrains.kotlin.idea.folding.doFoldingTest
import org.jetbrains.kotlin.idea.folding.doSettingsFoldingTest
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/**
 * Runs the folding tests of [doFoldingTest] and [doSettingsFoldingTest]. The directives of the test file select the descriptor.
 */
abstract class AbstractFirFoldingTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @TempDir
    lateinit var tempDir: Path

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        runTest(testDataFilePath, ::doTest)
    }

    /**
     * Runs [test] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it with [doSettingsFoldingTest].
     */
    protected fun runTest(testDataFilePath: String, test: (String) -> Unit) {
        KotlinTestUtils.runTest({ test(it) }, javaClass, testDataFilePath)
    }

    protected fun doTest(path: String) {
        doFoldingTest(myFixture, path)
    }

    protected fun doSettingsFoldingTest(path: String) {
        doSettingsFoldingTest(myFixture, path, tempDir)
    }

    private companion object {
        val projectFixture = kotlinProjectFixture()
    }
}
