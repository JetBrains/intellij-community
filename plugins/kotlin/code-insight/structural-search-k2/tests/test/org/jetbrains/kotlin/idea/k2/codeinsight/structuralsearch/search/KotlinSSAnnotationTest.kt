// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.search

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralSearchFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test


@TestApplication
class KotlinSSAnnotationTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val ssr by kotlinStructuralSearchFixture(codeInsightFixture)

    @Test
    fun testAnnotation() { ssr.doTest("@Foo", """
        annotation class Foo
        annotation class Bar

        <warning descr="SSR">@Foo</warning> val foo1 = 1

        @Bar val bar1 = 1

        <warning descr="SSR">@Foo</warning> fun foo2(): Int = 1

        @Bar fun bar2(): Int = 2
    """.trimIndent()) }

    @Test
    fun testAnnotationArrayParameter() { ssr.doTest("@Foo(['_*])", """
        annotation class Foo(val bar: IntArray)

        <warning descr="SSR">@Foo([1, 2, 3, 4])</warning>
        fun a() { }

        <warning descr="SSR">@Foo(intArrayOf(1, 2, 3, 4))</warning>
        fun b() { }
    """.trimIndent()) }

    @Test
    fun testClassAnnotation() { ssr.doTest("@A class '_", """
        annotation class A

        annotation class B

        <warning descr="SSR">@A class C() { }</warning>

        @B class D() { }
    """.trimIndent()) }

    @Test
    fun testClass2Annotations() { ssr.doTest("@'_Annotation{2,100} class '_Name", """
        annotation class FirstAnnotation
        annotation class SecondAnnotation
        annotation class ThirdAnnotation

        class ZeroClass

        @FirstAnnotation
        class FirstClass

        <warning descr="SSR">@FirstAnnotation
        @SecondAnnotation
        class SecondClass</warning>

        <warning descr="SSR">@FirstAnnotation
        @SecondAnnotation
        @ThirdAnnotation
        class ThirdClass</warning>
    """.trimIndent()) }

    @Test
    fun testFunAnnotation() { ssr.doTest("@A fun '_() { println(0) }", """
        annotation class A

        annotation class B

        <warning descr="SSR">@A fun c() { println(0) }</warning>

        @B fun d() { println(0) }
    """.trimIndent()) }

    @Test
    fun testClassAnnotationArgs() { ssr.doTest("@A(0) class '_()", """
        annotation class A(val x: Int)

        <warning descr="SSR">@A(0) class C() { }</warning>

        @A(1) class D() { }
    """.trimIndent()) }

    @Test
    fun testUseSiteTarget() { ssr.doTest("class '_(@get:'_ val '_ : '_)", """
        @Target(AnnotationTarget.PROPERTY, AnnotationTarget.PROPERTY_GETTER, AnnotationTarget.FIELD)
        annotation class Ann

        <warning descr="SSR">class One(@get:Ann val prop: String)</warning>

        class Two(@field:Ann val prop: String)

        class Three(@Ann val prop: String)
    """.trimIndent()) }

    @Test
    fun testAnnotatedExpression() { ssr.doTest("@'_{0,1} { println() }", """
        @Target(AnnotationTarget.FUNCTION)
        annotation class Ann

        fun annotatedLambda() = <warning descr="SSR"><warning descr="[RUNTIME_ANNOTATION_ON_LAMBDA_IS_NOT_RETAINED]">@Ann</warning> <warning descr="SSR">{ println() }</warning></warning>
        fun notAnnotatedLambda() = <warning descr="SSR">{ println() }</warning>
    """.trimIndent()) }

    @Test
    fun testAnnotatedExpressionZero() { ssr.doTest("fun '_() = @'_{0,0} { println() }", """
        @Target(AnnotationTarget.FUNCTION)
        annotation class Ann

        fun annotatedLambda() = <warning descr="[RUNTIME_ANNOTATION_ON_LAMBDA_IS_NOT_RETAINED]">@Ann</warning> { println() }
        <warning descr="SSR">fun notAnnotatedLambda() = { println() }</warning>
    """.trimIndent()) }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}
