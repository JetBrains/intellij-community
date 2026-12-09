// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.editor

import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.editor.LazyElementTypeTester
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.junit.jupiter.api.Test

@TestApplication
class LazyKtBlockExpressionTest {
    private val myFixture by lightJavaCodeInsightFixture(projectFixture)
    private val tester get() = LazyElementTypeTester(myFixture, KtBlockExpression::class.java)

    @Test
    fun testSimpleReparse(): Unit = tester.noReparse(tester.inIf(" { a<caret>b }"), 'c')

    @Test
    fun testSimpleNotReparse(): Unit = tester.reparse(tester.inIf(" { a-<caret>b }"), '>')

    @Test
    fun testSplitArrow(): Unit = tester.reparse(tester.inIf("{ a: Int -<caret>> }"), ' ')

    @Test
    fun testDeleteArrow(): Unit = tester.reparse(tester.inIf("{ a: Int -<caret>> }"), EditorTestUtil.BACKSPACE_FAKE_CHAR)

    @Test
    fun testImbalance1(): Unit = tester.noReparse(tester.inIf(" { {}<caret> }"), EditorTestUtil.BACKSPACE_FAKE_CHAR)

    @Test
    fun testImbalance2(): Unit = tester.noReparse(tester.inIf(" { }<caret>"), EditorTestUtil.BACKSPACE_FAKE_CHAR)

    @Test
    fun testBlockWithArrowInside(): Unit = tester.noReparse(tester.inIf(" { { a: Int -<caret> a } }"), '>')

    @Test
    fun testBlockWithArrowInside2(): Unit = tester.noReparse(tester.inIf(" { } a: Int -<caret> a } }"), '>')

    @Test
    fun testBlockWithCommaAsLambdaArgument(): Unit = tester.reparse(tester.inIf(" { a<caret>  }"), ',')

    @Test
    fun testBlockWithCommaAsBlockContent(): Unit = tester.noReparse(tester.inIf(" { a.b<caret> c.d = 3  }"), ',')

    @Test
    fun testBlockWithCommaAsBlockContent2(): Unit = tester.noReparse(tester.inIf(" { a(b<caret> c)  }"), ',')

    private companion object {
        val projectFixture = lightJavaProjectFixture(LightProjectDescriptor.EMPTY_PROJECT_DESCRIPTOR)
    }
}
