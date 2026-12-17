// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.inspections.tests

import com.intellij.testFramework.junit5.AnalysisHostTest
import org.jetbrains.kotlin.idea.inspections.KotlinHostFixtures
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import java.nio.file.Path

/** Checks LSP warnings for inspection data covered by the existing IDE tests. */
@AnalysisHostTest(hosts = [AnalysisHostTest.Host.LSP])
@Execution(ExecutionMode.SAME_THREAD)
abstract class AbstractKotlinInspectionWarningsTest {
    companion object {
        private val project = KotlinHostFixtures.current().projectFixture()
    }

    private val inspection by KotlinHostFixtures.current().inspectionFixture(project)

    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ inspection.checkWarnings(Path.of(it)) }, javaClass, testDataFilePath)
    }
}
