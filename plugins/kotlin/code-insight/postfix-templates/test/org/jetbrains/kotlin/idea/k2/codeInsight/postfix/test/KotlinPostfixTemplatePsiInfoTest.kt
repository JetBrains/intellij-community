// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeInsight.postfix.test

import com.intellij.codeInsight.CodeInsightUtilCore
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.psi.PsiElement
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.idea.artifacts.KotlinJvmLightProjectDescriptor
import org.jetbrains.kotlin.idea.codeInsight.postfix.KotlinPostfixTemplatePsiInfo
import org.jetbrains.kotlin.idea.util.application.executeWriteCommand
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class KotlinPostfixTemplatePsiInfoTest {
    companion object {
        private val projectFixture = lightJavaProjectFixture(KotlinJvmLightProjectDescriptor.DEFAULT)
    }

    private val myFixture by lightJavaCodeInsightFixture(projectFixture)

    @Test
    fun testNameReference(): Unit = test("foo", "!foo")

    @Test
    fun testNegatedNameReference(): Unit = test("!foo", "foo")

    @Test
    fun testIs(): Unit = test("foo is Foo", "foo !is Foo")

    @Test
    fun testNotIs(): Unit = test("foo !is Foo", "foo is Foo")

    @Test
    fun testAs(): Unit = test("foo as Foo", "!(foo as Foo)")

    @Test
    fun testSafeAs(): Unit = test("foo as? Foo", "!(foo as? Foo)")

    @Test
    fun testIn(): Unit = test("foo in bar", "foo !in bar")

    @Test
    fun testNotIn(): Unit = test("foo !in bar", "foo in bar")

    @Test
    fun testParenthesized(): Unit = test("(a in b)", "!(a in b)")

    @Test
    fun testLabeled(): Unit = test("(@label /*comment*/ <selection>foo</selection>)", "(@label /*comment*/ (!foo))")

    @Test
    fun testAnnotated(): Unit = test("(@Anno /*comment*/ <selection>foo</selection>)", "(@Anno /*comment*/ (!foo))")

    @Test
    fun testUnary(): Unit = test("+a", "!(+a)")

    @Test
    fun testBinary(): Unit = test("a + b", "!(a + b)")

    @Test
    fun testInfix(): Unit = test("a foo b", "!(a foo b)")

    @Test
    fun testTrue(): Unit = test("true", "false")

    @Test
    fun testFalse(): Unit = test("false", "true")

    @Test
    fun testNotTrue(): Unit = test("!true", "true")

    @Test
    fun testNotFalse(): Unit = test("!false", "false")

    @Test
    fun testNumber(): Unit = test("5", "!5")

    @Test
    fun testCharacter(): Unit = test("'c'", "!'c'")

    @Test
    fun testString(): Unit = test("\"foo\"", "!\"foo\"")

    @Test
    fun testStringInterpolation(): Unit = test("\"foo\${bar}\"", "!\"foo\${bar}\"")

    @Test
    fun testNull(): Unit = test("null", "!null")

    @Test
    fun testGt(): Unit = test("a > b", "a <= b")

    @Test
    fun testLe(): Unit = test("a <= b", "a > b")

    @Test
    fun testEquals(): Unit = test("a == b", "a != b")

    @Test
    fun testNotEquals(): Unit = test("a != b", "a == b")

    @Test
    fun testInstanceEquals(): Unit = test("a === b", "a !== b")

    @Test
    fun testInstanceNotEquals(): Unit = test("a !== b", "a === b")

    @Test
    fun testIf(): Unit = test("if (cond) a else b", "if (cond) b else a")

    @Test
    fun testIfIncomplete(): Unit = test("if (cond) a", "!(if (cond) a)")

    @Test
    fun testListIsEmpty(): Unit = test("listOf(1, 2, 3).<selection>isEmpty()</selection>", "listOf(1, 2, 3).isNotEmpty()")

    private fun test(text: String, expected: String): Unit = timeoutRunBlocking {
        myFixture.configureByText("test.kt", "fun foo() { return $text }")

        val ktFunctionReturnExpression = readAction {
            val ktFunction = (myFixture.file as KtFile).declarations.single() as KtNamedFunction
            ktFunction.bodyBlockExpression!!.statements.single() as KtReturnExpression
        }
        val (targetElement, negatedElement) = readAction {
            val ktFunctionReturnValue = ktFunctionReturnExpression.returnedExpression!!
            val targetElement = findSelectedElement() ?: ktFunctionReturnValue
            targetElement to KotlinPostfixTemplatePsiInfo.getNegatedExpression(targetElement)
        }

        withContext(Dispatchers.EDT) {
            myFixture.project.executeWriteCommand("Replace original element") {
                targetElement.replace(negatedElement)
            }
        }

        assertEquals(expected, readAction { ktFunctionReturnExpression.returnedExpression!!.text })
    }

    private fun findSelectedElement(): PsiElement? {
        val selectionModel = myFixture.editor.selectionModel

        if (selectionModel.hasSelection()) {
            return CodeInsightUtilCore.findElementInRange(
                myFixture.file,
                selectionModel.selectionStart,
                selectionModel.selectionEnd,
                KtExpression::class.java,
                KotlinLanguage.INSTANCE
            )
        }

        return null
    }
}
