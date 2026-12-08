// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2

import com.intellij.openapi.application.runReadAction
import com.intellij.psi.util.findParentOfType
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.idea.artifacts.KotlinJvmLightProjectDescriptor
import org.jetbrains.kotlin.idea.base.codeInsight.KotlinNameSuggester
import org.jetbrains.kotlin.psi.KtCallExpression
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class KotlinExpressionNameSuggesterTest {
    private val myFixture by lightJavaCodeInsightFixture(projectFixture)

    @Test
    fun testNumericLiteral(): Unit = test("5", "i", "n", "message")
    @Test
    fun testStringLiteral(): Unit = test("\"foo\"", "string", "str", "s", "text", "message")
    @Test
    fun testClassLiteral(): Unit = test("String::class", "klass", "clazz", "declaration", "message")
    @Test
    fun testIntArray(): Unit = test("intArrayOf(1, 2, 3)", "ints", "message", "intArrayOf", "arrayOf")
    @Test
    fun testGenericIntArray(): Unit = test("arrayOf(1, 2, 3)", "ints", "message", "arrayOf")
    @Test
    fun testGenericArray(): Unit = test("arrayOf(1, 'c')", "message", "arrayOf", "array")
    @Test
    fun testIntList(): Unit = test("listOf(1, 2, 3)", "ints", "message", "listOf")
    @Test
    fun testClassList(): Unit = test("listOf(String::class.java, Long::class.java)", "classes", "message", "listOf")
    @Test
    fun testStringList(): Unit = test("listOf(\"foo\", \"bar\")", "strings", "message", "listOf")
    @Test
    fun testGenericList(): Unit = test("listOf(1, 'c')", "message", "listOf", "list")
    @Test
    fun testLazy(): Unit = test("lazy { 5 }", "lazy", "message")
    @Test
    fun testJavaFile(): Unit = test("java.io.File(\".\")", "file", "message")
    @Test
    fun testAnonymousFunction(): Unit = test("fun(s: String): Boolean = s.isNotEmpty()", "function", "fn", "f", "message")
    @Test
    fun testLambda(): Unit = test("{ s: String -> s.isNotEmpty() }", "function", "fn", "f", "message")
    @Test
    fun testShortUnresolvedCall(): Unit = test("E()", "e", "value")
    @Test
    fun testShortUnresolvedCallWithPrefixIs(): Unit = test("isE()", "e", "value")
    @Test
    fun testShortUnresolvedCallWithPrefixGet(): Unit = test("getE()", "e", "value")

    private fun test(expressionText: String, vararg names: String) {
        val fileText = "fun test() { print<caret>($expressionText) }"
        val file = myFixture.configureByText("file.kt", fileText)

        runReadAction {
            val callExpression = file.findElementAt(myFixture.caretOffset)!!.findParentOfType<KtCallExpression>()!!
            val targetExpression = callExpression.valueArguments.single().getArgumentExpression()!!

            analyze(targetExpression) {
                val actualNames = with(KotlinNameSuggester()) {
                    suggestExpressionNames(targetExpression).toList().sorted()
                }

                assertEquals(names.sorted(), actualNames)
            }
        }
    }

    companion object {
        private val projectFixture = lightJavaProjectFixture(KotlinJvmLightProjectDescriptor.DEFAULT)
    }
}