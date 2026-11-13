// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.completion

import com.intellij.codeInsight.CodeInsightSettings
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.openapi.Disposable
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.registry.Registry
import com.intellij.testFramework.junit5.RunInEdt
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.fir.completion.test.handlers.typeWithAnalysisAllowed
import org.jetbrains.kotlin.idea.test.KotlinLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * With `kotlin.k2.completion.index.min.prefix.length` at 2, a one-letter prefix finds in the index only the names of one letter.
 * The tests write their files in the test, so the test data directory only satisfies the fixture.
 */
@TestApplication
@RunInEdt(writeIntent = true)
@TestRoot("idea/tests")
@TestMetadata("testData/search/references")
class K2CompletionIndexMinPrefixLengthTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    @TestDisposable
    lateinit var disposable: Disposable

    @BeforeEach
    fun setUp() {
        Registry.get("kotlin.k2.completion.index.min.prefix.length").setValue(2, disposable)
        val settings = CodeInsightSettings.getInstance()
        val autocomplete = settings.AUTOCOMPLETE_ON_CODE_COMPLETION
        val caseSensitive = settings.COMPLETION_CASE_SENSITIVE
        Disposer.register(disposable) {
            settings.AUTOCOMPLETE_ON_CODE_COMPLETION = autocomplete
            settings.COMPLETION_CASE_SENSITIVE = caseSensitive
        }
        settings.AUTOCOMPLETE_ON_CODE_COMPLETION = false
        myFixture.addFileToProject(
            "bar/declarations.kt", """
            package bar

            class Q
            class Quokka
            object Quail
            enum class Tint { T, TEAL }
            object Holder {
                fun z() {}
                fun zeta() {}
            }
        """.trimIndent()
        )
    }

    /** The first pass finds nothing for `z`. The rerun reads the callables of objects, but only of the name `z`. */
    @Test
    fun testRerunFindsOnlyTheNameOfOneLetter() {
        myFixture.configureByText(
            "x.kt", """
            fun test() {
                z<caret>
            }
        """.trimIndent()
        )

        myFixture.completeBasic()
        val items = myFixture.lookupElementStrings.orEmpty()
        assertTrue("z" in items, "The rerun finds the object member z: $items")
        assertFalse("zeta" in items, "The rerun must not find the object member zeta: $items")
    }

    @Test
    fun testExplicitSecondInvocationFindsAllMatchingNames() {
        myFixture.configureByText(
            "x.kt", """
            fun test() {
                val Quick = 1
                val Quiet = 2
                Q<caret>
            }
        """.trimIndent()
        )

        myFixture.complete(CompletionType.BASIC, 2)
        val items = myFixture.lookupElementStrings.orEmpty()
        assertTrue("Quokka" in items, "The second invocation finds the class Quokka: $items")
    }

    @Test
    fun testOneLetterNameWithCaseInsensitiveCompletion() {
        CodeInsightSettings.getInstance().COMPLETION_CASE_SENSITIVE = CodeInsightSettings.NONE
        myFixture.configureByText(
            "x.kt", """
            fun test() {
                val quick = 1
                val quiet = 2
                q<caret>
            }
        """.trimIndent()
        )

        myFixture.completeBasic()
        val items = myFixture.lookupElementStrings.orEmpty()
        assertTrue("Q" in items, "The prefix q finds the class Q: $items")
        assertFalse("Quokka" in items, "The prefix q must not find the class Quokka: $items")
    }

    @Test
    fun testLongerPrefixRestartsCompletion() {
        myFixture.configureByText(
            "x.kt", """
            fun test() {
                val Quick = 1
                val Quiet = 2
                Q<caret>
            }
        """.trimIndent()
        )

        myFixture.completeBasic()
        val itemsBefore = myFixture.lookupElementStrings.orEmpty()
        assertFalse("Quokka" in itemsBefore, "The prefix Q must not find the class Quokka: $itemsBefore")

        typeWithAnalysisAllowed(myFixture, "u")
        val itemsAfter = myFixture.lookupElementStrings.orEmpty()
        assertTrue("Quokka" in itemsAfter, "The prefix Qu finds the class Quokka: $itemsAfter")
    }

    /**
     * A class in the condition of a `when` with a subject gets the lookup string `is` and the class name.
     * The prefix does not match this string.
     * An object gets its name, so the test uses an object.
     */
    @Test
    fun testWhenConditionFindsOnlyTheNameOfOneLetter() {
        myFixture.configureByText(
            "x.kt", """
            fun test(x: Any) {
                when (x) {
                    Q<caret>
                }
            }
        """.trimIndent()
        )

        myFixture.completeBasic()
        val items = myFixture.lookupElementStrings.orEmpty()
        assertTrue("Q" in items, "The prefix Q finds the class Q: $items")
        assertFalse("Quail" in items, "The prefix Q must not find the object Quail: $items")
    }

    /**
     * The index lookup of enum entries finds only the name `T`.
     * The entries of the expected enum type come also from its PSI, so the completion still shows `TEAL`.
     */
    @Test
    fun testEnumEntriesOfExpectedTypeStayWithOneLetter() {
        myFixture.configureByText(
            "x.kt", """
            fun test() {
                val tint: bar.Tint = T<caret>
            }
        """.trimIndent()
        )

        myFixture.completeBasic()
        val items = myFixture.lookupElementStrings.orEmpty()
        assertTrue("T" in items, "The prefix T finds the enum entry T: $items")
        assertTrue("TEAL" in items, "The prefix T finds the enum entry TEAL of the expected type: $items")
    }

    companion object {
        private val DESCRIPTOR = KotlinLightProjectDescriptor.INSTANCE
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
