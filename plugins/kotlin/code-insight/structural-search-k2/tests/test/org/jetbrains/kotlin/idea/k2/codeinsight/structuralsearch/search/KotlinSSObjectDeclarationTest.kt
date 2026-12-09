// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.search

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.filters.AlsoMatchCompanionObjectModifier
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.filters.OneStateFilter
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralSearchFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSSObjectDeclarationTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val ssr by kotlinStructuralSearchFixture(codeInsightFixture)

    @Test
    fun testObject() {
        ssr.doTest("object '_", """
            <warning descr="SSR">object A { }</warning>
            class B { 
                companion object { }
            }
            fun main() {
                val x = object { }
                println(x)
            }            
        """.trimIndent())
    }

    @Test
    fun testNestedObject() {
        ssr.doTest("object B", """
            object A {
                <warning descr="SSR">object B { }</warning>
            }
            class C {
               companion object B { }
           }           
        """.trimIndent())
    }

    @Test
    fun testObjectAlsoMatchCompanionObject() {
        ssr.doTest("object '_:[_${AlsoMatchCompanionObjectModifier.CONSTRAINT_NAME}(${OneStateFilter.ENABLED})]", """
           class A {
                companion object { }
            }
            class B {
                <warning descr="SSR">companion object Factory { }</warning>
            }
            <warning descr="SSR">object C { }</warning>
    """.trimIndent())
    }

    @Test
    fun testObjectCountModifier() {
        ssr.doTest("object '_{0,1}", """
           class A {
                companion object { }
            }
            class B {
                companion object Factory { }
            }
            <warning descr="SSR">object C { }</warning>
            fun main() {
                val x = <warning descr="SSR">object { }</warning>
                println(x)
            }
    """.trimIndent())
    }

    @Test
    fun testObjectAlsoMatchCompanionObjectCountModifier() {
        ssr.doTest("object '_{0,1}:[_${AlsoMatchCompanionObjectModifier.CONSTRAINT_NAME}(${OneStateFilter.ENABLED})]", """
           class A {
                <warning descr="SSR">companion object { }</warning>
            }
            class B {
                <warning descr="SSR">companion object Factory { }</warning>
            }
            <warning descr="SSR">object C { }</warning>
    """.trimIndent())
    }

    @Test
    fun testCompanionObject() { ssr.doTest("""
        class '_ {
            companion object '_ { }
        }
    """.trimIndent(), """
       class A {
            companion object { }
        }
        <warning descr="SSR">class B {
            companion object Factory { }
        }</warning>
        object C { }
    """.trimIndent())
    }

    @Test
    fun testNamelessCompanionObject() { ssr.doTest("""
        class '_ {
            companion object { }
        }
    """.trimIndent(), """
        <warning descr="SSR">class A {
            companion object { }
        }</warning>
        class B {
            companion object Factory { }
        }
        object C { }
    """.trimIndent())
    }

    @Test
    fun testCompanionObjectCountModifier() { ssr.doTest("""
        class '_ {
            companion object '_{0,1} { }
        }
    """.trimIndent(), """
       <warning descr="SSR">class A {
            companion object { }
        }</warning>
        <warning descr="SSR">class B {
            companion object Factory { }
        }</warning>
        object C { }
    """.trimIndent())
    }

    @Test
    fun testNamedCompanionObject() {
        ssr.doTest("""
            class '_ {
                companion object Foo { }
            }
        """.trimIndent(), """
            <warning descr="SSR">class A {
                companion object Foo { }
            }</warning>
        """.trimIndent()
        )
    }

    @Test
    fun testNestedNamedCompanionObject() {
        ssr.doTest("""
            class '_ {
                companion object Foo { }
            }
            """.trimIndent(), """
                <warning descr="SSR">class ContainerForCompanion {
                    companion object Foo { }
                }</warning>
            """.trimIndent()
        )
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}
