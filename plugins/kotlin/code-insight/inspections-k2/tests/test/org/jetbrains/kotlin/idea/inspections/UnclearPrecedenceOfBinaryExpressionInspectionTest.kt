// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.inspections

import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.codeInsight.inspections.UnclearPrecedenceOfBinaryExpressionInspection
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class UnclearPrecedenceOfBinaryExpressionInspectionTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    @Test
    fun `test elvis elvis`(): Unit = doTest("fun foo(i: Int?, j: Int?, k: Int?) = i ?: j <caret>?: k")

    @Test
    fun `test elvis as`(): Unit = doTest(
        "fun foo(i: Int?, j: Int?) = i ?: j<caret> <warning descr=\"[UNSAFE_CAST_RELYING_ON_NULL]\">as</warning> String?",
        "fun foo(i: Int?, j: Int?) = i ?: (j as String?)"
    )

    @Test
    fun `test elvis eqeq`(): Unit = doTest(
        "fun foo(a: Int?, b: Int?, c: Int?) = <warning>a ?: b<caret> == c</warning>",
        "fun foo(a: Int?, b: Int?, c: Int?) = (a ?: b) == c"
    )

    @Test
    fun `test comments`(): Unit = doTest(
        "fun test(i: Int?, b: Boolean?) = <warning>b /* a */ <caret>?: /* b */ i /* c */ == /* d */ null</warning>",
        "fun test(i: Int?, b: Boolean?) = (b /* a */ ?: /* b */ i) /* c */ == /* d */ null"
    )

    @Test
    fun `test quickfix is absent for same priority tokens`(): Unit = doTest("fun foo() = 1 + 2 <caret>+ 3")

    @Test
    fun `test put parentheses through already presented parentheses`(): Unit = doTest(
        "fun foo(a: Int?) = a ?<caret>: (1 + 2 * 4)",
        "fun foo(a: Int?) = a ?: (1 + (2 * 4))"
    )

    @Test
    fun `test obvious arithmetic is reported with reportEvenObviousCases flag is on`(): Unit = doTest(
        "fun foo() = <warning>1 + 2<caret> * 4</warning>",
        "fun foo() = 1 + (2 * 4)",
        reportEvenObviousCases = true
    )

    @Test
    fun `test parentheses should be everywhere if reportEvenObviousCases flag is on`(): Unit = doTest(
        "fun foo(a: Int?) = <warning>a ?: 1 + <caret>2 * 4</warning>",
        "fun foo(a: Int?) = a ?: (1 + (2 * 4))",
        reportEvenObviousCases = true
    )

    @Test
    fun `test only non obvious parentheses should be put if reportEvenObviousCases flag is off`(): Unit = doTest(
        "fun foo(a: Int?) = <warning>a ?: 1 + <caret>2 * 4</warning>",
        "fun foo(a: Int?) = a ?: (1 + 2 * 4)"
    )

    @Test
    fun `test elvis is`(): Unit = doTest(
        "fun foo(a: Boolean?, b: Any) = <warning>a ?: <caret>b is Int</warning>",
        "fun foo(a: Boolean?, b: Any) = (a ?: b) is Int"
    )

    @Test
    fun `test elvis plus`(): Unit = doTest(
        "fun foo(a: Int?) = <warning>a ?: <caret>1 + 2</warning>",
        "fun foo(a: Int?) = a ?: (1 + 2)"
    )

    @Test
    fun `test top level presented parentheses`(): Unit = doTest(
        "fun foo() = <warning>(if (true) 1 else null) ?: <caret>1 xor 2</warning>",
        "fun foo() = (if (true) 1 else null) ?: (1 xor 2)"
    )

    @Test
    fun `test eq elvis`(): Unit = doTest("fun test(i: Int?): Int { val y: Int; y = i <caret>?: 1; return y}")

    @Test
    fun `test already has parentheses`(): Unit = doTest("fun foo(i: Int?) = (i <caret>?: 0) + 1")

    @Test
    fun `test infixFun plus`(): Unit = doTest(
        "fun foo() = 1 xor 2 <caret>+ 8",
        "fun foo() = 1 xor (2 + 8)"
    )

    @Test
    fun `test plus range`(): Unit = doTest(
        "fun foo() = 1 + <caret>2..4",
        "fun foo() = (1 + 2)..4"
    )

    @Test
    fun `test braces inside braces`(): Unit = doTest(
        "fun foo() = ((1 + <caret>2))..4"
    )

    @Test
    fun `test infixFun elvis`(): Unit = doTest(
        "fun foo(a: Int?) = <warning>a ?: 1 <caret>xor 2</warning>",
        "fun foo(a: Int?) = a ?: (1 xor 2)"
    )

    @Test
    fun `test multiple infixFun`(): Unit = doTest(
        "fun foo() = 0 xor 10<caret> and 2"
    )

    @AfterEach
    fun invalidateK2Caches() {
        runInEdtAndWait { fixture.project.invalidateCaches() }
    }

    private fun doTest(before: String, after: String? = null, reportEvenObviousCases: Boolean = false) {
        require(before.contains("<caret>"))
        val unclearPrecedenceOfBinaryExpressionInspection = UnclearPrecedenceOfBinaryExpressionInspection()
        unclearPrecedenceOfBinaryExpressionInspection.reportEvenObviousCases = reportEvenObviousCases
        fixture.enableInspections(unclearPrecedenceOfBinaryExpressionInspection)
        try {
            fixture.configureByText("foo.kt", before)
            fixture.checkHighlighting(true, false, false)
            val intentionMsg = KotlinBundle.message("unclear.precedence.of.binary.expression.quickfix")
            if (after != null) {
                val intentionAction = fixture.findSingleIntention(intentionMsg)
                fixture.launchAction(intentionAction)
                fixture.checkResult(after)
            } else {
                assertTrue(fixture.filterAvailableIntentions(intentionMsg).isEmpty())
            }
        } finally {
            fixture.disableInspections(unclearPrecedenceOfBinaryExpressionInspection)
        }
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
