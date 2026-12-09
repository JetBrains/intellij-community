// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.search

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralSearchFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSSDestructuringDeclarationTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val ssr by kotlinStructuralSearchFixture(codeInsightFixture)

    @Test
    fun testDataClass() { ssr.doTest("val ('_, '_, '_) = '_", """
        data class Foo(val foo1: Int, val foo2: Int)
        data class Bar(val bar1: String, val bar2: String, val bar3: String)

        fun foo() = Foo(1, 2)
        fun bar() = Bar("a", "b", "c")

        fun main() {
            val (f1, f2) = foo()
            <warning descr="SSR">val (b1, b2, b3) = bar()</warning>
            print(f1 + f2)
            print(b1 + b2 + b3)

            val l = listOf(1, 3, 5)
            for ((l1, l2) in l.withIndex()) { print(l1 + l2) }
        }
    """.trimIndent()) }

    @Test
    fun testLoop() { ssr.doTest("for (('_, '_) in '_) { '_* }", """
        data class Foo(val foo1: Int, val foo2: Int)
        data class Bar(val bar1: String, val bar2: String, val bar3: String)

        fun foo() = Foo(1, 2)
        fun bar() = Bar("a", "b", "c")

        fun main() {
            val (f1, f2) = foo()
            val (b1, b2, b3) = bar()
            print(f1 + f2)
            print(b1 + b2 + b3)

            val l = listOf(1, 3, 5)
            <warning descr="SSR">for ((l1, l2) in l.withIndex()) { print(l1 + l2) }</warning>
        }
    """.trimIndent()) }

    @Test
    fun testVariable() { ssr.doTest("{ '_ -> '_* }", """
        fun eat(vararg elements: Any) { elements.hashCode() }

        data class Person(val name: String, val age: Int)

        fun checkLambda(block: (Person) -> Unit) { block(Person("a", 1)) }

        fun main() {
            val person = Person("Bob", 2)
            val (name, age) = person
            eat(name, age)
            checkLambda <warning descr="SSR">{ (n, a) -> eat(n, a) }</warning>
            val personList = listOf(person)
            for ((n, a) in personList) { eat(n, a) }
        }
    """.trimIndent()) }

    @Test
    fun testVariableFor() { ssr.doTest("for ('_ in '_) { '_* }", """
        fun eat(vararg elements: Any) { elements.hashCode() }

        data class Person(val name: String, val age: Int)

        fun checkLambda(block: (Person) -> Unit) { block(Person("a", 1)) }

        fun main() {
            val person = Person("Bob", 2)
            val (name, age) = person
            eat(name, age)
            checkLambda { (n, a) -> eat(n, a) }
            val personList = Array(1, { person })
            <warning descr="SSR">for ((n, a) in personList) { eat(n, a) }</warning>
        }
    """.trimIndent()) }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}
