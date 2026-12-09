// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.junit

import com.intellij.execution.junit2.info.MethodLocation
import com.intellij.execution.testframework.JavaTestLocator
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.openapi.application.runReadAction
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMethod
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

@TestApplication
internal class JUnitNavigationFromTestsViewTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun testNavigationWithMethodWithTailingTraces() {
        myFixture.addFileToProject("ATest.kt",
            "class ATest: junit.framework.TestCase() {" +
                    "  fun `testMe with trailing space `() {}\n" +
                    "}"
        )

        val testProxy = SMTestProxy("testMe", false, "java:test://ATest/testMe with trailing space ")
        val project = myFixture.project
        val searchScope = GlobalSearchScope.projectScope(project)
        testProxy.setLocator(JavaTestLocator.INSTANCE)

        runReadAction {
            val location = testProxy.getLocation(project, searchScope)
            assertNotNull(location)
            assertInstanceOf(MethodLocation::class.java, location)

            val element: PsiElement = location!!.getPsiElement()
            assertInstanceOf(PsiMethod::class.java, element)
            assertEquals("testMe with trailing space ", (element as PsiMethod).getName())
            val containingClass = element.getContainingClass()
            assertNotNull(containingClass)
            assertEquals("ATest", containingClass!!.getQualifiedName())
        }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
