// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.injection

import com.intellij.testFramework.junit5.TestApplication
import org.intellij.lang.annotations.Language
import org.intellij.lang.regexp.RegExpLanguage
import org.jetbrains.kotlin.idea.base.injection.kotlinInjectionTester
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

@TestApplication
class K2KotlinStdlibInjectionTest {
    private val injection by kotlinInjectionTester(kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR))

    @AfterEach
    fun invalidateProjectCaches() {
        injection.fixture.project.invalidateCaches()
    }

    @Test
    fun testOnRegex0(): Unit = assertInjectionPresent(
        """
            val test1 = Regex("<caret>some")
            """,
        RegExpLanguage.INSTANCE.id
    )

    @Test
    fun testOnRegex1(): Unit = assertInjectionPresent(
        """
            val test1 = Regex("<caret>some", RegexOption.COMMENTS)
            """,
        RegExpLanguage.INSTANCE.id
    )

    @Test
    fun testOnRegex2(): Unit = assertInjectionPresent(
        """
            val test1 = Regex("<caret>some", setOf(RegexOption.COMMENTS))
            """,
        RegExpLanguage.INSTANCE.id
    )

    @Test
    fun testToRegex0(): Unit = assertInjectionPresent(
        """
            val test = "hi<caret>".toRegex()
            """,
        RegExpLanguage.INSTANCE.id
    )

    @Test
    fun testToRegex1(): Unit = assertInjectionPresent(
        """
            val test = "hi<caret>".toRegex(RegexOption.CANON_EQ)
            """,
        RegExpLanguage.INSTANCE.id
    )

    @Test
    fun testToRegex2(): Unit = assertInjectionPresent(
        """
            val test = "hi<caret>".toRegex(setOf(RegexOption.LITERAL))
            """,
        RegExpLanguage.INSTANCE.id
    )

    @Test
    fun testToPattern0(): Unit = assertInjectionPresent(
        """
            val test = "a.*b<caret>".toPattern()
            """,
        RegExpLanguage.INSTANCE.id
    )

    @Test
    fun testToPattern1(): Unit = assertInjectionPresent(
        """
            val test = "a.*b<caret>".toPattern(java.util.regex.Pattern.CASE_INSENSITIVE)
            """,
        RegExpLanguage.INSTANCE.id
    )

    private fun assertInjectionPresent(@Language("kotlin") text: String, languageId: String) {
        injection.doInjectionPresentTest(text, languageId = languageId, unInjectShouldBePresent = false)
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}