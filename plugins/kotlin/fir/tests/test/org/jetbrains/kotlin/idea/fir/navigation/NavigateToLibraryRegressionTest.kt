// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.navigation

import com.intellij.openapi.application.runReadAction
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.fixtures.LightJavaProject
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.invalidateLibraryCache
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
open class NavigateToLibraryRegressionTest {
    private val myFixture by testFixture("navigateToLibraryCodeInsightFixture") {
        val fixture = lightJavaCodeInsightFixture(projectFixture()).init()
        initialized(fixture) {}
    }

    /**
     * Returns the project fixture of the test class. A subclass overrides it with the project fixture of its own companion object.
     */
    protected open fun projectFixture(): TestFixture<LightJavaProject> = libraryProjectFixture

    @BeforeEach
    fun setUp() {
        invalidateLibraryCache(myFixture.project)
    }

    @Test
    fun testRefToStdlib() {
        val navigationElement = configureAndResolve("fun foo() { <caret>println() }")
        runReadAction {
            assertSame(KotlinLanguage.INSTANCE, navigationElement.language)
        }
    }

    @Test
    fun testRefToJdk() {
        configureAndResolve("val x = java.util.HashMap<String, Int>().<caret>get(\"\")")
    }

    @Test
    fun testRefToClassesWithAltSignatureAnnotations() {
        val navigationElement = configureAndResolve("fun foo(e : java.util.Map.Entry<String, String>) { e.<caret>getKey(); }")
        runReadAction {
            val project = myFixture.project
            val expectedClass = JavaPsiFacade.getInstance(project).findClass("java.util.Map.Entry", GlobalSearchScope.allScope(project))
            assertSame(expectedClass, navigationElement.parent)
        }
    }

    @Test
    fun testRefToFunctionWithVararg() {
        val navigationElement = configureAndResolve("val x = <caret>arrayListOf(\"\", \"\")")
        runReadAction {
            assertSame(KotlinLanguage.INSTANCE, navigationElement.language)
        }
    }

    protected fun configureAndResolve(text: String): PsiElement {
        myFixture.configureByText(KotlinFileType.INSTANCE, text)
        return runReadAction {
            val ref = myFixture.file.findReferenceAt(myFixture.caretOffset)
            ref!!.resolve()!!.navigationElement
        }
    }

    companion object {
        private val libraryProjectFixture = lightJavaProjectFixture(KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance())
    }
}
