// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.navigation

import com.intellij.openapi.application.runReadAction
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.decompiler.navigation.setUpMockLibraries
import org.jetbrains.kotlin.idea.decompiler.navigation.tearDownMockLibraries
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.MockLibraryFacility
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.test.navigation.navigationElementForReferenceInLibrarySource
import org.jetbrains.kotlin.psi.KtClass
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class NavigateFromLibrarySourcesTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    private val mockLibraryFacility = MockLibraryFacility(IDEA_TEST_DATA_DIR.resolve("decompiler/navigation/fromLibSource"))

    @BeforeEach
    fun setUpLibrary() {
        setUpMockLibraries(myFixture.module, mockLibraryFacility)
    }

    @AfterEach
    fun tearDownLibrary() {
        tearDownMockLibraries(myFixture.module, mockLibraryFacility)
    }

    @Test
    fun testJdkClass() {
        checkNavigationFromLibrarySource("Thread", "java.lang.Thread")
    }

    @Test
    fun testOurKotlinClass() {
        checkNavigationFromLibrarySource("Foo", "a.Foo")
    }

    @Test
    fun testBuiltinClass() {
        checkNavigationFromLibrarySource("String", "kotlin.String")
    }

    private fun checkNavigationFromLibrarySource(referenceText: String, targetFqName: String) {
        val element = navigationElementForReferenceInLibrarySource(myFixture.module, "usage.kt", referenceText)
        runReadAction { checkNavigationElement(element, targetFqName) }
    }

    private fun checkNavigationElement(element: PsiElement, expectedFqName: String) {
        when (element) {
            is PsiClass -> assertEquals(expectedFqName, element.qualifiedName)
            is KtClass -> assertEquals(expectedFqName, element.fqName!!.asString())
            else -> fail("Navigation element should be JetClass or PsiClass: " + element::class.java + ", " + element.text)
        }
    }

    private companion object {
        val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
