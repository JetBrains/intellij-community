// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.search

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralSearchFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSSArrayAccessExpressionTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val ssr by kotlinStructuralSearchFixture(codeInsightFixture)

    @Test
    fun testConstAccess() { ssr.doTest("a[0]", """
        val a = arrayOf(0, 1)
        val b = <warning descr="SSR">a[0]</warning>
        val c = <warning descr="SSR">a[(0)]</warning>
        val d = <warning descr="SSR">(a)[0]</warning>
        val e = <warning descr="SSR">(a)[(0)]</warning>
        val f = <warning descr="SSR">(((a)))[(((0)))]</warning>
        val g = a[1]
    """.trimIndent()) }

    @Test
    fun testConstAccessGet() { ssr.doTest("a[0]", """
        val a = arrayOf(0, 1)

        val b = <warning descr="SSR">a[0]</warning>

        val c = <warning descr="SSR">a.get(0)</warning>

        val d = a.get(1)

        val e = arrayOf(1, 1)

        val f = e.get(0)

        val g = a.set(0, 0)
    """.trimIndent()) }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}
