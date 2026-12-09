// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.search

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralSearchFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSSBinaryExpressionTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val ssr by kotlinStructuralSearchFixture(codeInsightFixture)

    @Test
    fun testNestedBinaryExpression() { ssr.doTest("1 + 2 - 3", """
        val a = <warning descr="SSR">1 + 2 - 3</warning>
    """.trimIndent()) }

    @Test
    fun testBinaryParExpression() { ssr.doTest("3 * (2 - 3)", """
        val a = <warning descr="SSR">3 * (2 - 3)</warning>
        val b = 3 * 2 - 3
    """.trimIndent()) }

    @Test
    fun testTwoBinaryExpressions() { ssr.doTest("""
        a = 1 
        b = 2
    """.trimIndent(), """
        fun a() {
            var a = 0
            var b = 0
            print(a + b)
            <warning descr="SSR">a = 1</warning>
            b = 2
            print(a + b)
            a = 1
            print(a + b)
        }
    """.trimIndent()) }

    @Test
    fun testBinarySameVariable() { ssr.doTest("'_x + '_x", """
        fun main() {
            val foo = 1
            val bar = 1
            print(foo + 1)
            print(<warning descr="SSR">foo + foo</warning>)
            print(foo + bar)
        }
    """.trimIndent()) }

    @Test
    fun testBinaryPlus() { ssr.doTest("1 + 2", """
        val a = <warning descr="SSR">1 + 2</warning>
        val b = 1.plus(2)
        val c = 1 + 3
        val d = 1.plus(3)
        val e = 1.minus(2)
    """.trimIndent()) }

    @Test
    fun testBinaryMinus() { ssr.doTest("1 - 2", """
        val a = <warning descr="SSR">1 - 2</warning>
        val b = 1.minus(2)
        val c = 1 - 3
        val d = 1.minus(3)
    """.trimIndent()) }

    @Test
    fun testBinaryTimes() { ssr.doTest("1 * 2", """
        val a = <warning descr="SSR">1 * 2</warning>
        val b = 1.times(2)
        val c = 1 * 3
        val d = 1.times(3)
    """.trimIndent()) }

    @Test
    fun testBinaryDiv() { ssr.doTest("1 / 2", """
        val a = <warning descr="SSR">1 / 2</warning>
        val b = 1.div(2)
        val c = 1 / 3
        val d = 1.div(3)
    """.trimIndent()) }

    @Test
    fun testBinaryRem() { ssr.doTest("1 % 2", """
        val a = <warning descr="SSR">1 % 2</warning>
        val b = 1.rem(2)
        val c = 1 % 3
        val d = 1.rem(3)
    """.trimIndent()) }

    @Test
    fun testBinaryRangeTo() { ssr.doTest("1..2", """
        val a = <warning descr="SSR">1..2</warning>
        val b = 1.rangeTo(2)
        val c = 1..3
        val d = 1.rangeTo(3)
    """.trimIndent()) }

    @Test
    fun testBinaryIn() { ssr.doTest("1 in 0..2", """
        val a = <warning descr="SSR">1 in 0..2</warning>
        val b = (0..2).contains(1)
        val c = (0..1).contains(1)
        val d = (0..2).contains(2)
        val e = 2 in 0..2
        val f = 1 in 1..2
        val g = 1 !in 0..2
        val h = !(0..2).contains(1)
    """.trimIndent()) }

    @Test
    fun testBinaryNotIn() { ssr.doTest("1 !in 0..2", """
        val a = <warning descr="SSR">1 !in 0..2</warning>
        val b = !(0..2).contains(1)
        val c = !(0..1).contains(1)
        val d = !(0..2).contains(2)
        val e = 2 !in 0..2
        val f = 1 !in 1..2
        val g = 1 in 0..2
        val h = (0..2).contains(1)
        val i = !((0..2).contains(1))
    """.trimIndent()) }

    @Test
    fun testBinaryBigThan() { ssr.doTest("1 > 2", """
        val a = <warning descr="SSR">1 > 2</warning>
        val b = 1.compareTo(2) > 0
        val c = 1 > 3
        val d = 1.compareTo(3) > 0
        val e = 1.compareTo(2) < 0
        val f = 2.compareTo(2) > 0
        val g = 1.compareTo(2) > 1
    """.trimIndent()) }

    @Test
    fun testBinaryLessThan() { ssr.doTest("1 < 2", """
        val a = <warning descr="SSR">1 < 2</warning>
        val b = 1.compareTo(2) < 0
        val c = 1 < 3
        val d = 1.compareTo(3) < 0
        val e = 1.compareTo(2) > 0
        val f = 2.compareTo(2) < 0
        val g = 1.compareTo(2) < 1
    """.trimIndent()) }

    @Test
    fun testBinaryBigEqThan() { ssr.doTest("1 >= 2", """
        val a = <warning descr="SSR">1 >= 2</warning>
        val b = 1.compareTo(2) >= 0
        val c = 1 >= 3
        val d = 1.compareTo(3) >= 0
        val e = 1.compareTo(2) <= 0
        val f = 2.compareTo(2) >= 0
        val g = 1.compareTo(2) >= 1
    """.trimIndent()) }

    @Test
    fun testBinaryLessEqThan() { ssr.doTest("1 <= 2", """
        val a = <warning descr="SSR">1 <= 2</warning>
        val b = 1.compareTo(2) <= 0
        val c = 1 <= 3
        val d = 1.compareTo(3) >= 0
        val e = 1.compareTo(2) >= 0
        val f = 2.compareTo(2) <= 0
        val g = 1.compareTo(2) <= 1
    """.trimIndent()) }

    @Test
    fun testBinaryEquality() { ssr.doTest("a == b", """
        var a: String? = "Hello world"
        var b: String? = "Hello world"
        var c: String? = "Hello world"
        val d = <warning descr="SSR">a == b</warning>
        val e = a?.equals(b) ?: (b === null)
        val f = a == c
        val g = c == b
        val h = a?.equals(c) ?: (b === null)
        val i = c?.equals(b) ?: (b === null)
        val j = a?.equals(b) ?: (c === null)
        val k = a?.equals(b)
        val l = a === b
        val m = a != b
    """.trimIndent()) }

    @Test
    fun testBinaryInEquality() { ssr.doTest("a != b", """
        var a: String? = "Hello world"
        var b: String? = "Hello world"
        var c: String? = "Hello world"
        val d = <warning descr="SSR">a != b</warning>
        val e = !(a?.equals(b) ?: (b === null))
        val f = a != c
        val g = c != b
        val h = !(a?.equals(c) ?: (b === null))
        val i = !(c?.equals(b) ?: (b === null))
        val j = !(a?.equals(b) ?: (c === null))
        val k = !(a?.equals(b)!!)
        val l = a !== b
        val m = a == b
    """.trimIndent()) }

    @Test
    fun testElvis() { ssr.doTest("'_ ?: '_", """
        fun main() {
            var a: Int? = 1
            val b = 2
            print(<warning descr="SSR">(<warning descr="SSR">a ?: 0</warning>)</warning> + b)
        }
    """.trimIndent()) }

    @Test
    fun testBinaryPlusAssign() { ssr.doTest("'_ += '_", """
        class Foo {
            operator fun plusAssign(other: Foo) { print(other) }
        }

        fun main() {
            var z = 1
            <warning descr="SSR">z += 2</warning>
            z = z + 2
            print(z)
            var x = Foo()
            val y = Foo()
            x.plusAssign(y)
        }
    """.trimIndent()) }

    @Test
    fun testBinaryAssignPlus() { ssr.doTest("'_ = '_ + '_", """
        class Foo {
            operator fun plusAssign(other: Foo) { print(other) }
        }

        fun main() {
            var z = 1
            z += 2
            <warning descr="SSR">z = z + 2</warning>
            print(z)
            var x = Foo()
            val y = Foo()
            x.plusAssign(y)
        }        
    """.trimIndent()) }

    @Test
    fun testBinaryMinusAssign() { ssr.doTest("'_ -= '_", """
        class Foo {
            operator fun minusAssign(other: Foo) { print(other) }
        }

        fun foo() {
            var z = 1
            <warning descr="SSR">z -= 2</warning>
            z = z - 2
            print(z)
            var x = Foo()
            val y = Foo()
            x.minusAssign(y)
        }
    """.trimIndent()) }

    @Test
    fun testBinaryAssignMinus() { ssr.doTest("'_ = '_ - '_", """
        class Foo {
            operator fun minusAssign(other: Foo) { print(other) }
        }

        fun foo() {
            var z = 1
            z -= 2
            <warning descr="SSR">z = z - 2</warning>
            print(z)
            var x = Foo()
            val y = Foo()
            x.minusAssign(y)
        }
    """.trimIndent()) }

    @Test
    fun testBinaryTimesAssign() { ssr.doTest("'_ *= '_", """
        class Foo {
            operator fun timesAssign(other: Foo) { print(other) }
        }

        fun foo() {
            var z = 1
            <warning descr="SSR">z *= 2</warning>
            z = z * 2
            print(z)
            var x = Foo()
            val y = Foo()
            x.timesAssign(y)
        }
    """.trimIndent()) }

    @Test
    fun testBinaryAssignTimes() { ssr.doTest("'_ = '_ * '_", """
        class Foo {
            operator fun timesAssign(other: Foo) { print(other) }
        }

        fun foo() {
            var z = 1
            z *= 2
            <warning descr="SSR">z = z * 2</warning>
            print(z)
            var x = Foo()
            val y = Foo()
            x.timesAssign(y)
        }
    """.trimIndent()) }

    @Test
    fun testBinaryDivAssign() { ssr.doTest("'_ /= '_", """
        class Foo {
            operator fun divAssign(other: Foo) { print(other) }
        }

        fun foo() {
            var z = 1
            <warning descr="SSR">z /= 2</warning>
            z = z / 2
            print(z)
            var x = Foo()
            val y = Foo()
            x.divAssign(y)
        }
    """.trimIndent()) }

    @Test
    fun testBinaryAssignDiv() { ssr.doTest("'_ = '_ / '_", """
        class Foo {
            operator fun divAssign(other: Foo) { print(other) }
        }

        fun foo() {
            var z = 1
            z /= 2
            <warning descr="SSR">z = z / 2</warning>
            print(z)
            var x = Foo()
            val y = Foo()
            x.divAssign(y)
        }
    """.trimIndent()) }

    @Test
    fun testBinaryRemAssign() { ssr.doTest("'_ %= '_", """
        class Foo {
            operator fun remAssign(other: Foo) { print(other) }
        }

        fun foo() {
            var z = 1
            <warning descr="SSR">z %= 2</warning>
            z = z % 2
            print(z)
            var x = Foo()
            val y = Foo()
            x.remAssign(y)
        }
    """.trimIndent()) }

    @Test
    fun testBinaryAssignRem() { ssr.doTest("'_ = '_ % '_", """
        class Foo {
            operator fun remAssign(other: Foo) { print(other) }
        }

        fun foo() {
            var z = 1
            z %= 2
            <warning descr="SSR">z = z % 2</warning>
            print(z)
            var x = Foo()
            val y = Foo()
            x.remAssign(y)
        }
    """.trimIndent()) }

    @Test
    fun testBinarySet() { ssr.doTest("a[0] = 1 + 2", """
        val a = intArrayOf(0, 1)

        fun b() {
            <warning descr="SSR">a[0] = 1 + 2</warning>
            a.set(0, 1 + 2)
            a.set(0, 1)
            a.set(1, 1 + 2)
            val c = intArrayOf(1, 1)
            c.set(0, 1 + 2)
            a[0] = 1
            a[1] = 1 + 2
        }
    """.trimIndent()) }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}
