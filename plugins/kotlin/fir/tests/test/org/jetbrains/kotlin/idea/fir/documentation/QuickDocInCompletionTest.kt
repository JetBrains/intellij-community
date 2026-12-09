// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.documentation

import com.intellij.lang.documentation.ide.IdeDocumentationTargetProvider
import com.intellij.openapi.application.runReadAction
import com.intellij.psi.PsiElement
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo

@TestApplication
@TestRoot("idea/tests")
@TestMetadata("testData/kdoc/inCompletion")
class QuickDocInCompletionTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = descriptor)

    @Test
    fun testSimple(testInfo: TestInfo) {
        val element = getElementFromLookup(testInfo)
        assertTrue(element is KtClass)
    }

    @Test
    fun testProp(testInfo: TestInfo) {
        val element = getElementFromLookup(testInfo)
        assertTrue(element is KtProperty)
    }

    private fun getElementFromLookup(testInfo: TestInfo): PsiElement? {
        myFixture.configureByFile(PlatformTestUtil.getTestName(testInfo.testMethod.get().name, true) + ".kt")
        val lookupElements = myFixture.completeBasic()
        val lookupElement = lookupElements.first()
        return runReadAction {
            val target = IdeDocumentationTargetProvider.getInstance(myFixture.project)
                .documentationTargets(myFixture.editor, myFixture.file, lookupElement)
                .firstOrNull() ?: return@runReadAction null
            target.navigatable as? PsiElement
        }
    }

    companion object {
        private val descriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(descriptor)
    }
}
