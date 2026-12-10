// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.injection

import com.intellij.lang.Language
import com.intellij.lang.html.HTMLLanguage
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.psi.injection.Injectable
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.intellij.plugins.intelliLang.inject.InjectLanguageAction
import org.jetbrains.kotlin.idea.base.injection.KotlinInjectionTester.Companion.range
import org.jetbrains.kotlin.idea.base.injection.KotlinInjectionTester.ShredInfo
import org.jetbrains.kotlin.idea.base.injection.kotlinInjectionTester
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

@TestApplication
class K2KotlinConcatenationInjectionTest {
    private val codeInsightFixture = kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)
    private val myFixture by codeInsightFixture
    private val injection by kotlinInjectionTester(codeInsightFixture)

    @AfterEach
    fun invalidateProjectCaches() {
        myFixture.project.invalidateCaches()
    }


    private val TEST_FOO_TEXT = """
                import org.intellij.lang.annotations.Language;
                
                public class Test {
                    public static void foo(@Language("HTML") String str) {}
                }
                """.trimIndent()

    @Test
    fun testConcatenationInjectionWithAnnotation(): Unit = injection.doInjectionPresentTest(
        """
            fun bar(a: Int) { Test.foo("<caret>some" + a + "bar" + "foo") }
            """,
        javaText = TEST_FOO_TEXT,
        languageId = HTMLLanguage.INSTANCE.id,
        unInjectShouldBePresent = false,
        shreds = listOf(
            ShredInfo(range(0, 4), range(1, 5), prefix = "", suffix = ""),
            ShredInfo(range(4, 8), range(1, 4), prefix = "a", suffix = ""),
            ShredInfo(range(8, 11), range(1, 4), prefix = "", suffix = "")
        ),
        injectedText = "someabarfoo"
    )

    @Test
    fun testConcatenationWithVariableInTheEnd(): Unit = injection.doInjectionPresentTest(
        """
            fun bar(a: Int) { Test.foo("<caret>some" + a) }
            """,
        javaText = TEST_FOO_TEXT,
        languageId = HTMLLanguage.INSTANCE.id,
        unInjectShouldBePresent = false,
        shreds = listOf(
            ShredInfo(range(0, 4), range(1, 5), prefix = "", suffix = ""),
            ShredInfo(range(4, 5), range(5, 5), prefix = "", suffix = "a")
        ),
        injectedText = "somea"
    )

    @Test
    fun testConcatenationWithVariableInTheBeggining(): Unit = injection.doInjectionPresentTest(
        """
            fun bar(a: Int) { Test.foo(a + "<caret>some") }
            """,
        javaText = TEST_FOO_TEXT,
        languageId = HTMLLanguage.INSTANCE.id,
        unInjectShouldBePresent = false,
        shreds = listOf(
            ShredInfo(range(0, 5), range(1, 5), prefix = "a", suffix = ""),
        ),
        injectedText = "asome"
    )


    @Test
    fun testComplexInterpolationConcantenationInjection(): Unit = injection.doInjectionPresentTest(
        """
            fun bar(a: Int) { Test.foo(1 + "${'$'}{s} <caret>text" + " ${'$'}{s}${'$'}s${'$'}{s} " + s + " text ${'$'}{s}") }
            """,
        javaText = TEST_FOO_TEXT,
        languageId = HTMLLanguage.INSTANCE.id,
        unInjectShouldBePresent = false,
        shreds = listOf(
            ShredInfo(range(0, 1), range(1, 1), prefix = "1", suffix = ""),
            ShredInfo(range(1, 18), range(5, 10), prefix = "missingValue", suffix = ""),
            ShredInfo(range(18, 19), range(1, 2), prefix = "", suffix = ""),
            ShredInfo(range(19, 31), range(6, 6), prefix = "missingValue", suffix = ""),
            ShredInfo(range(31, 32), range(8, 8), prefix = "s", suffix = ""),
            ShredInfo(range(32, 45), range(12, 13), prefix = "missingValue", suffix = ""),
            ShredInfo(range(45, 52), range(1, 7), prefix = "s", suffix = ""),
            ShredInfo(range(52, 64), range(11, 11), prefix = "missingValue", suffix = "")
        ),
        injectedText = "1missingValue text missingValuesmissingValue s text missingValue"
    )

    @Test
    fun testTempInjection(): Unit = timeoutRunBlocking {
        myFixture.configureByText(
            "${injection.testName}.kt", """
            fun bar(){ val reg = "\\d<caret>\\d" + "\\w\\w" }
        """.trimIndent()
        )

        withContext(Dispatchers.EDT) {
            InjectLanguageAction.invokeImpl(myFixture.project, myFixture.editor, myFixture.file, Injectable.fromLanguage(Language.findLanguageByID("RegExp")))
        }

        val files = readAction {
            injection.injectionFixture.assertInjectedLangAtCaret("RegExp")
            injection.injectionFixture.getAllInjections().mapTo(mutableSetOf()) { it.second }.map { it.text }
        }

        assertThat(files).containsExactlyInAnyOrder("\\\\d\\\\d\\\\w\\\\w")
    }

    @Test
    fun testConcatenationInEmpty(): Unit = timeoutRunBlocking {
        myFixture.configureByText("Test.java", TEST_FOO_TEXT)
        myFixture.configureByText(
            "${injection.testName}.kt", """
            fun test() {
                for (c in 'a'..'z') {
                    val regex = Test.foo("" + c + c)
                }
            }
        """.trimIndent()
        )
        val files = readAction { injection.injectionFixture.getAllInjections().mapTo(mutableSetOf()) { it.second }.map { it.text } }
        assertThat(files).containsExactlyInAnyOrder("cc")
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}