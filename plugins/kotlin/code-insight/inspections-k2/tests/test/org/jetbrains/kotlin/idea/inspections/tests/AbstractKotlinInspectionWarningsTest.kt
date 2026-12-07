// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.inspections.tests

import com.intellij.openapi.application.PathManager
import com.intellij.testFramework.common.BazelTestUtil
import com.intellij.testFramework.junit5.AnalysisHostTest
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.inspections.KotlinHostFixtures
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import java.nio.file.Path

/** Checks LSP warnings for inspection data covered by the existing IDE tests. */
@AnalysisHostTest(hosts = [AnalysisHostTest.Host.LSP])
@Execution(ExecutionMode.SAME_THREAD)
abstract class AbstractKotlinInspectionWarningsTest {
    companion object {
        private val project = KotlinHostFixtures.current().projectFixture()
        private val moduleRoot = testFixture("kotlinInspectionModuleRoot") { context ->
            var testClass = context.extensionContext.requiredTestClass
            while (true) {
                testClass = testClass.enclosingClass ?: break
            }
            val testRoot = checkNotNull(testClass.getAnnotation(TestRoot::class.java)) {
                "@TestRoot must be defined on ${testClass.name}"
            }
            val path = "plugins/kotlin/${testRoot.value}"
            val root = if (BazelTestUtil.isUnderBazelTest) {
                BazelTestUtil.findRunfilesDirectoryUnderCommunityOrUltimate(path)
            } else {
                Path.of(PathManager.getCommunityHomePath(), path)
            }
            initialized(root) {}
        }
    }

    private val inspection by KotlinHostFixtures.current().inspectionFixture(project)

    protected fun runTest(testDataFilePath: String) {
        inspection.checkWarnings(moduleRoot.get().resolve(testDataFilePath))
    }
}
