// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.editor

import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.editor.LazyElementTypeTester
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.junit.jupiter.api.Test

@TestApplication
class LazyKtLambdaExpressionTest {
    private val myFixture by lightJavaCodeInsightFixture(projectFixture)
    private val tester get() = LazyElementTypeTester(myFixture, KtLambdaExpression::class.java)

    @Test
    fun testSplitArrow(): Unit = tester.reparse("val t = { a: Int -<caret>> }", ' ')

    @Test
    fun testDeleteArrow(): Unit = tester.reparse("val t = { a: Int -><caret> }", EditorTestUtil.BACKSPACE_FAKE_CHAR)

    @Test
    fun testReformatNearArrow(): Unit = tester.noReparse("val t = { a: Int<caret>-> }", ' ')

    @Test
    fun testChangeAfterArrow(): Unit = tester.noReparse("val t = { a: Int -> <caret> }", 'a')

    @Test
    fun testDeleteIrrelevantArrow(): Unit = tester.noReparse(
        "val t = { a: Int -> (1..3).filter { b -><caret> b > 2 } }",
        EditorTestUtil.BACKSPACE_FAKE_CHAR
    )

    @Test
    fun testReformatNearLambdaStart(): Unit = tester.noReparse("val t = {<caret>a: Int -> }", ' ')

    @Test
    fun testNoArrow(): Unit = tester.noReparse("val t = { <caret> }", 'a')

    @Test
    fun testAfterRemovingParameterComma(): Unit = tester.reparse(tester.inIf("{t,<caret>}"), EditorTestUtil.BACKSPACE_FAKE_CHAR)

    @Test
    fun testAfterRemovingNoParameterComma(): Unit = tester.noReparse(tester.inIf("{,<caret>}"), EditorTestUtil.BACKSPACE_FAKE_CHAR)

    @Test
    fun testAfterRemovingNotLastParameterComma(): Unit = tester.noReparse(tester.inIf("{a, b,<caret>}"), EditorTestUtil.BACKSPACE_FAKE_CHAR)

    @Test
    fun testAfterRemovingSecondParameter(): Unit = tester.noReparse(tester.inIf("{a,b<caret>}"), EditorTestUtil.BACKSPACE_FAKE_CHAR)

    @Test
    fun testAfterFirstParameterRenamed(): Unit = tester.noReparse(tester.inIf("{a<caret>,}"), 'b')

    @Test
    fun testAfterRemovingFirstParameterWithOther(): Unit = tester.reparse(tester.inIf("{a<caret>,b}"), EditorTestUtil.BACKSPACE_FAKE_CHAR)

    @Test
    fun testAfterRemovingFirstParameter(): Unit = tester.reparse(tester.inIf("{a<caret>,}"), EditorTestUtil.BACKSPACE_FAKE_CHAR)

    @Test
    fun testAfterTypeComma(): Unit = tester.reparse(tester.inIf("{a<caret>}"), ',')

    private companion object {
        val projectFixture = lightJavaProjectFixture(LightProjectDescriptor.EMPTY_PROJECT_DESCRIPTOR)
    }
}
