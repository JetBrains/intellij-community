// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir

import com.intellij.psi.NonClasspathClassFinder
import com.intellij.psi.PsiElementFinder
import com.intellij.testFramework.fixtures.JavaLightProjectDescriptors
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class RegisteredFindersTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = JavaLightProjectDescriptors.JAVA_LATEST)

    @Test
    fun testKnownNonClasspathFinder() {
        val expectedFindersNames = setOf(
            "GantClassFinder"
        ).toMutableSet()

        val optionalFindersNames = setOf(
            "GradleClassFinder",
            "AlternativeJreClassFinder",
            "IdeaOpenApiClassFinder",
            "BundledGroovyClassFinder"
        )

        PsiElementFinder.EP.getExtensions(myFixture.project).forEach { finder ->
            if (finder is NonClasspathClassFinder) {
                val name = finder::class.java.simpleName
                val isKnown = expectedFindersNames.remove(name) || optionalFindersNames.contains(name)
                assertTrue(
                    isKnown,
                    "Unknown finder found: $finder, class name: $name, search in $expectedFindersNames.\n" +
                            "Consider updating KotlinJavaPsiFacade"
                )
            }
        }

        expectedFindersNames.removeAll(optionalFindersNames)

        assertTrue(expectedFindersNames.isEmpty(), "Some finders wasn't found: $expectedFindersNames")
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(JavaLightProjectDescriptors.JAVA_LATEST)
    }
}
