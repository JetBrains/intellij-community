// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.highlighter

import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.JavaLightProjectDescriptors
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.MockLibraryFacility
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo

/**
 * Highlights Java code that passes a functional expression for a type parameter of a Kotlin library method.
 *
 * The Kotlin plugin shows a compiled Kotlin class as a light class. A light method delegates to a
 * `ClsMethodImpl`, so `PsiTypeParameter.getOwner()` returns the delegate and not the light method.
 * Java code insight must compare the two with [com.intellij.psi.PsiElement.isEquivalentTo].
 * Otherwise, it reports a false error on the call.
 *
 * This test needs the Kotlin plugin. Without the plugin the compiled class stays a `ClsClassImpl`,
 * and the problem does not occur.
 */
@TestRoot("idea/tests")
@TestMetadata("testData/highlighterJavaAgainstCompiledKotlin")
@TestApplication
class JavaAgainstCompiledKotlinHighlightingTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = JavaLightProjectDescriptors.JAVA_21)

    val mockLibraryFacility = MockLibraryFacility(IDEA_TEST_DATA_DIR.resolve("highlighterJavaAgainstCompiledKotlin/library"))

    private lateinit var testName: String

    @BeforeEach
    fun setUp(testInfo: TestInfo) {
        testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, false)
        mockLibraryFacility.setUp(myFixture.module)
    }

    @AfterEach
    fun tearDown() {
        mockLibraryFacility.tearDown(myFixture.module)
    }

    @Test
    fun testImplicitlyTypedLambda() {
        doTest()
    }

    @Test
    fun testExplicitlyTypedLambda() {
        doTest()
    }

    @Test
    fun testOverloadedLambda() {
        doTest()
    }

    @Test
    fun testOverloadedMethodReference() {
        doTest()
    }

    private fun doTest() {
        myFixture.configureByFile(testName + ".java")
        myFixture.checkHighlighting()
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(JavaLightProjectDescriptors.JAVA_21)
    }
}
