// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.documentation

import com.intellij.codeInsight.TargetElementUtil
import com.intellij.openapi.application.runReadAction
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo

@TestApplication
@TestRoot("idea/tests")
@TestMetadata("testData/kdoc/finder")
class FirKDocFinderTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun testInFunctionalParam(testInfo: TestInfo) {
        myFixture.configureByFile(PlatformTestUtil.getTestName(testInfo.testMethod.get().name, false) + ".kt")
        assertNull(runReadAction { TargetElementUtil.findTargetElement(myFixture.editor, TargetElementUtil.ELEMENT_NAME_ACCEPTED) })
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
