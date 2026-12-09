// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.navigation

import com.intellij.openapi.application.runReadAction
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.resolution.resolveSuccessfulCall
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.MockLibraryFacility
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.resolution.KtResolvableCall
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class ResolveToDecompiledByAnalysisApiTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    private val mockLibraryFacility = MockLibraryFacility(
        source = IDEA_TEST_DATA_DIR.resolve("decompiler/navigation/resolveByAnalysisApi/library"),
        attachSources = false
    )

    @Test
    @TestMetadata("idea/tests/testData/decompiler/navigation/resolveByAnalysisApi/LambdaScope.kt")
    @OptIn(KaExperimentalApi::class)
    fun testLambdaScope() {
        myFixture.configureByFile("idea/tests/testData/decompiler/navigation/resolveByAnalysisApi/LambdaScope.kt")
        val reference = myFixture.getReferenceAtCaretPosition()!!
        runReadAction {
            analyze(reference.element as KtElement) {
                (reference.element as KtResolvableCall).resolveSuccessfulCall()
            }
        }
    }

    @BeforeEach
    fun setUp() {
        mockLibraryFacility.setUp(myFixture.module)
    }

    @AfterEach
    fun tearDown() {
        mockLibraryFacility.tearDown(myFixture.module)
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
