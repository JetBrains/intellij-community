// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.search

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.filters.MatchCallSemanticsModifier
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.filters.OneStateFilter
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralSearchFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSSCallExpressionTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val ssr by kotlinStructuralSearchFixture(codeInsightFixture)

    @Test
    fun testConstrArgCall() { ssr.doTest("'_:[_${MatchCallSemanticsModifier.CONSTRAINT_NAME}(${OneStateFilter.ENABLED})](true, 0, 1)", """
        class A(val b: Boolean, val c: Int, val d: Int)

        fun b() {
            println(<warning descr="SSR">A(true, 0, 1)</warning>)
            println(A(false, 0, 1))
            println(A(true, 1, 1))
            println(<warning descr="SSR">A(b = true, c = 0, d = 1)</warning>)
            println(<warning descr="SSR">A(c = 0, d = 1, b = true)</warning>)
            println(<warning descr="SSR">A(true, d = 1, c = 0)</warning>)
        }
    """.trimIndent()) }

    @Test
    fun testConstrCall() { ssr.doTest("A()", """
        class A

        class B

        fun b() {
            println(<warning descr="SSR">A()</warning>)
            println(B())
        }
    """.trimIndent()) }

    @Test
    fun testConstrLambdaArgCall() { ssr.doTest("A { println() }", """
        class A(val b: () -> Unit)

        fun c() {
            println(<warning descr="SSR">A { println() }</warning>)
            println(
                A {
                    println()
                    println()
                }
            )
        }
    """.trimIndent()) }

    @Test
    fun testConstrMixedSpreadVarargCall() { ssr.doTest("'_:[_${MatchCallSemanticsModifier.CONSTRAINT_NAME}(${OneStateFilter.ENABLED})](0, 1, 2, 3, 4)", """
        class A(vararg val b: Int)

        fun b(): A {
            return <warning descr="SSR">A(0, *intArrayOf(1, 2, 3), 4)</warning>
        }
    """.trimIndent()) }

    @Test
    fun testConstrMixedVarargCall() { ssr.doTest("'_:[_${MatchCallSemanticsModifier.CONSTRAINT_NAME}(${OneStateFilter.ENABLED})](0, *intArrayOf(1, 2, 3), 4)", """
        class A(vararg val b: Int)

        fun c(): A {
            println(A(0, 1, 2, 3, 4, 5))
            println(A(1, 2, 3, 4, 5))
            println(A(0, 1, 3, 4))
            println(A(0, 2, 3, 4))
            println(A(0, 2, 3, 4))
            println(A(0))
            return <warning descr="SSR">A(0, 1, 2, 3, 4)</warning>
        }
    """.trimIndent()) }

    @Test
    fun testConstrNamedArgsCall() { ssr.doTest("'_:[_${MatchCallSemanticsModifier.CONSTRAINT_NAME}(${OneStateFilter.ENABLED})](b = true, c = 0, d = 1)", """
        class A(val b: Boolean, val c: Int, val d: Int)

        fun d() {
            println(<warning descr="SSR">A(true, 0, 1)</warning>)
            println(<warning descr="SSR">A(b = true, c = 0, d = 1)</warning>)
            println(<warning descr="SSR">A(c = 0, b = true, d = 1)</warning>)
            println(<warning descr="SSR">A(true, d = 1, c = 0)</warning>)
        }
    """.trimIndent()) }

    @Test
    fun testConstrSpreadVarargCall() { ssr.doTest("'_:[regex(A) && _${MatchCallSemanticsModifier.CONSTRAINT_NAME}(${OneStateFilter.ENABLED})](1, 2, 3)", """
        class A(vararg val b: Int)

        fun c(): A {
            return <warning descr="SSR">A(*intArrayOf(1, 2, 3))</warning>
        }
    """.trimIndent()) }

    @Test
    fun testConstrTypeArgCall() { ssr.doTest("A<Int, String>(0, \"a\")", """
        class A<T, R>(val b: T, val c: R)

        fun d(): A<Int, String> {
            return <warning descr="SSR">A<Int, String>(0, "a")</warning>
        }
    """.trimIndent()) }

    @Test
    fun testConstrVarargCall() { ssr.doTest("'_:[_${MatchCallSemanticsModifier.CONSTRAINT_NAME}(${OneStateFilter.ENABLED})](*intArrayOf(1, 2, 3))", """
        class A(vararg val b: Int)

        fun c(): A {
            return <warning descr="SSR">A(1, 2, 3)</warning>
        }
    """.trimIndent()) }

    @Test
    fun testFunArgCall() { ssr.doTest("a(true, 0)", """
        fun a(b: Boolean, c: Int): Boolean {
            return b && c == 0
        }

        fun d(e: Boolean, f: Int): Boolean {
            return e && f == 0
        }

        fun g(): Boolean {
            val h = <warning descr="SSR">a(true, 0)</warning>
            val i = d(true, 0)
            return h && i
        }
    """.trimIndent()) }

    @Test
    fun testFunArgCallVarRef() { ssr.doTest("'_('_)", """
        fun a(): List<Int> {
            val x = <warning descr="SSR">listOf(1)</warning>
            val y = listOf(1, 2)
            return if(x.size == 1) x else y
        }
    """.trimIndent()) }

    @Test
    fun testFunCall() { ssr.doTest("'_()", """
        fun a() { }

        fun b() {
            <warning descr="SSR">a()</warning>
        }
    """.trimIndent()) }

    @Test
    fun testFunCallDefaultArg() { ssr.doTest("'_:[regex(a) && _${MatchCallSemanticsModifier.CONSTRAINT_NAME}(${OneStateFilter.ENABLED})]('_)", """
        fun a(b: Int = 0) { println(b) }

        fun c() {
            <warning descr="SSR">a()</warning>
            <warning descr="SSR">a(0)</warning>
            <warning descr="SSR">a(10)</warning>
        }
    """.trimIndent()) }

    @Test
    fun testFunCallDefaultArgValue() { ssr.doTest("'_:[_${MatchCallSemanticsModifier.CONSTRAINT_NAME}(${OneStateFilter.ENABLED})](0)", """
        fun a(b: Int = 0) { println(b) }

        fun c() {
            <warning descr="SSR">a()</warning>
            <warning descr="SSR">a(0)</warning>
            a(1)
        }
    """.trimIndent()) }

    @Test
    fun testFunCallDefaultVararg() { ssr.doTest("a('_*)", """
        fun a(vararg b: Int = intArrayOf(0)) { println(b) }

        fun c() {
            <warning descr="SSR">a()</warning>
            <warning descr="SSR">a(0)</warning>
            <warning descr="SSR">a(10, 0, 3)</warning>
            <warning descr="SSR">a(*intArrayOf(1, 2, 3))</warning>
            <warning descr="SSR">a(0, *intArrayOf(1, 2, 3), 4)</warning>
        }
    """.trimIndent()) }

    @Test
    fun testFunCallDefaultArgMixed() { ssr.doTest("'_:[_${MatchCallSemanticsModifier.CONSTRAINT_NAME}(${OneStateFilter.ENABLED})]('_{5,5})", """
        fun a(k: Int, b: Int = 0, c: String = "Hello World!", d: Double, vararg t: String): String { return "${"$"}k ${"$"}b ${"$"}c ${"$"}d ${"$"}t" }

        fun c() {
            <warning descr="SSR">a(0, 0, "This is test!", 0.0, "Test")</warning>
            <warning descr="SSR">a(0, d = 0.0, t = <warning descr="[REDUNDANT_SPREAD_OPERATOR_IN_NAMED_FORM_IN_FUNCTION]">*</warning>arrayOf("Test"))</warning>
            <warning descr="SSR">a(b = 0, c = "This is a test!", k = 0, t = <warning descr="[REDUNDANT_SPREAD_OPERATOR_IN_NAMED_FORM_IN_FUNCTION]">*</warning>arrayOf("Test"), d = 0.0)</warning>
            <warning descr="SSR">a(k = 0, d = 0.0, t = <warning descr="[REDUNDANT_SPREAD_OPERATOR_IN_NAMED_FORM_IN_FUNCTION]">*</warning>arrayOf("Test"))</warning>
        }
    """.trimIndent()) }

    @Test
    fun testFunCallDefaultTrailingLambda() { ssr.doTest("'_:[regex(a) && _${MatchCallSemanticsModifier.CONSTRAINT_NAME}(${OneStateFilter.ENABLED})]('_)", """
        fun a(b: (Int) -> Int = { it }) { b(0) }

        fun c() {
            <warning descr="SSR">a()</warning>
            <warning descr="SSR">a() { i -> i }</warning>
            <warning descr="SSR">a { i -> i }</warning>
            <warning descr="SSR">a({ i -> i })</warning>
        }
    """.trimIndent()) }

    @Test
    fun testFunCallNamedDefaultArg() { ssr.doTest("'_:[_${MatchCallSemanticsModifier.CONSTRAINT_NAME}(${OneStateFilter.ENABLED})]('_, '_)", """
        fun a(b: Int, c: Int = 0) { println(b + c) }

        fun d() {
            <warning descr="SSR">a(0)</warning>
            <warning descr="SSR">a(1)</warning>
            <warning descr="SSR">a(1, 0)</warning>
            <warning descr="SSR">a(1, 1)</warning>
        }
    """.trimIndent()) }

    @Test
    fun testFunExtensionCall() { ssr.doTest("0.a()", """
        fun Int.a(): Int {
            return inv()
        }

        fun b(): Int {
            return <warning descr="SSR">0.a()</warning>
        }
    """.trimIndent()) }

    @Test
    fun testFunLambdaArgCall() { ssr.doTest("a { println() }", """
        fun a(b: () -> Unit) {
            b.invoke()
        }

        fun c() {
            <warning descr="SSR">a { println() }</warning>
        }
    """.trimIndent()) }

    @Test
    fun testFunMixedArgsCall() { ssr.doTest("a(c = 0, b = true)", """
        fun a(b: Boolean, c: Int): Boolean {
            return b && c == 0
        }

        fun d(): Boolean {
            return <warning descr="SSR">a(c = 0, b = true)</warning>
        }
    """.trimIndent()) }

    @Test
    fun testFunMixedSpreadVarargCall() { ssr.doTest("'_:[_${MatchCallSemanticsModifier.CONSTRAINT_NAME}(${OneStateFilter.ENABLED})](0, 1, 2, 3, 4)", """
        fun a(vararg b: Int): List<Int> {
            return b.toList()
        }

        fun c(): List<Int> {
            return <warning descr="SSR">a(0, *intArrayOf(1, 2, 3), 4)</warning>
        }
    """.trimIndent()) }

    @Test
    fun testFunMixedVarargCall() { ssr.doTest("'_:[_${MatchCallSemanticsModifier.CONSTRAINT_NAME}(${OneStateFilter.ENABLED})](0, *intArrayOf(1, 2, 3), 4)", """
        fun a(vararg b: Int): List<Int> {
            return b.toList()
        }

        fun c(): List<Int> {
            return <warning descr="SSR">a(0, 1, 2, 3, 4)</warning>
        }
    """.trimIndent()) }

    @Test
    fun testFunNamedArgsCall() { ssr.doTest("a(b = true, c = 0)", """
        fun a(b: Boolean, c: Int): Boolean {
            return b && c == 0
        }

        fun d(): Boolean {
            return <warning descr="SSR">a(b = true, c = 0)</warning>
        }
    """.trimIndent()) }

    @Test
    fun testFunSpreadVarargCall() { ssr.doTest("'_:[regex(a) && _${MatchCallSemanticsModifier.CONSTRAINT_NAME}(${OneStateFilter.ENABLED})](1, 2, 3)", """
        fun a(vararg b: Int): List<Int> {
            return b.toList()
        }

        fun c(): List<Int> {
            return <warning descr="SSR">a(*intArrayOf(1, 2, 3))</warning>
        }
    """.trimIndent()) }

    @Test
    fun testFunTypeArgCall() { ssr.doTest("a<Int, String>(0, \"a\")", """
        fun <T, R> a(b: T, c: R): T? {
            return if(c is String) b else null
        }

        fun d(): Int? {
            return <warning descr="SSR">a<Int, String>(0, "a")</warning>
        }
    """.trimIndent()) }

    @Test
    fun testFunVarargCall() { ssr.doTest("'_:[_${MatchCallSemanticsModifier.CONSTRAINT_NAME}(${OneStateFilter.ENABLED})](*intArrayOf(1, 2, 3))", """
        fun a(vararg b: Int): List<Int> {
            return b.toList()
        }

        fun c(): List<Int> {
            return <warning descr="SSR">a(1, 2, 3)</warning>
        }
    """.trimIndent()) }

    @Test
    fun testLambdaCallInvoke() { ssr.doTest("a()", """
        val a = { }

        fun b() {
            <warning descr="SSR">a()</warning>
            <warning descr="SSR">a.invoke()</warning>
        }

    """.trimIndent()) }

    @Test
    fun testLambdaCallInvokeArgs() { ssr.doTest("a(0, 0)", """
        val a: (Int, Int) -> Unit = { i, j -> }

        fun b() {
            <warning descr="SSR">a(0, 0)</warning>
            <warning descr="SSR">a.invoke(0, 0)</warning>
        }

    """.trimIndent()) }

    @Test
    fun testCallAnyParameter() { ssr.doTest("'_('_*)", """
        class FirstClass {
            fun firstClassFun() { }
            
            fun firstClassFunTwo(i: Int) { <warning descr="SSR">print(i)</warning> }

            fun testFoo() {
                <warning descr="SSR">firstClassFun()</warning>
                <warning descr="SSR">firstClassFunTwo(2)</warning>
            }
        }
    """.trimIndent()) }

    @Test
    fun testFunTrailingLambda() { ssr.doTest("'_:[_${MatchCallSemanticsModifier.CONSTRAINT_NAME}(${OneStateFilter.ENABLED})]('_+)", """
        fun a(b: () -> String) {
            b()
            <warning descr="SSR">a({"foo"})</warning>
            <warning descr="SSR">a{"foo"}</warning>
        }
    """.trimIndent()) }

    @Test
    fun testFunTrailingLambdaMultiArg() { ssr.doTest("'_:[_${MatchCallSemanticsModifier.CONSTRAINT_NAME}(${OneStateFilter.ENABLED})]('_{2,2})", """
        fun a(i: Int, b: () -> String) {
            println(i)
            b()
            <warning descr="SSR">a(2, {"foo"})</warning>
            <warning descr="SSR">a(2) {"foo"}</warning>
        }
    """.trimIndent()) }

    @Test
    fun testFqCallExpression() { ssr.doTest("A.B()", """
        class A {
            val x = B()
            val y = <warning descr="SSR">A.B()</warning>
            class B { }
        }
    """.trimIndent()) }

    @Test
    fun testInfixCall() { ssr.doTest("'_ foo true", """
        infix fun Int.foo(any: Any?): Any? { return any }

        infix fun Int.bar(any: Any?): Any? { return any }

        fun main() {
            val x = 0
            <warning descr="SSR">x foo true</warning>
            x bar true
            x foo false
        }
    """.trimIndent()) }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}
