// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.inspections.tests

import com.intellij.testFramework.junit5.AnalysisHostTest
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.inspections.KotlinHostFixtures
import org.jetbrains.kotlin.idea.test.TestMetadataUtil
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode

@AnalysisHostTest
@Execution(ExecutionMode.SAME_THREAD)
@TestRoot("code-insight/inspections-k2/tests")
@TestMetadata("testData/inspectionsLocal/redundantSemicolon")
class KotlinInspectionFixtureTest {
    companion object {
        private val project = KotlinHostFixtures.current().projectFixture()
    }

    private val inspection by KotlinHostFixtures.current().inspectionFixture(project)

    @Test
    fun checksWarningAndNoWarningFromExistingData() {
        val directory = checkNotNull(TestMetadataUtil.getTestData(javaClass)).toPath()
        inspection.checkWarnings(directory.resolve("localClass.kt"))
        inspection.checkWarnings(directory.resolve("localClass2.kt"))
    }
}
