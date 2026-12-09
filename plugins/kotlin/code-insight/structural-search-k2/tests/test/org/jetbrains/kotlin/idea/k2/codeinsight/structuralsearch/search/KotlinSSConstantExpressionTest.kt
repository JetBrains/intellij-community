// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.search

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralSearchFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSSConstantExpressionTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val ssr by kotlinStructuralSearchFixture(codeInsightFixture)

    @Test
    fun testNull() { ssr.doTest("null", "val a = <warning descr=\"SSR\">null</warning>") }

    @Test
    fun testBoolean() { ssr.doTest("true", "val a = <warning descr=\"SSR\">true</warning>") }

    @Test
    fun testInteger() { ssr.doTest("1", "val a = <warning descr=\"SSR\">1</warning>") }

    @Test
    fun testFloat() { ssr.doTest("1.0f", "val a = <warning descr=\"SSR\">1.0f</warning>") }

    @Test
    fun testCharacter() { ssr.doTest("'a'", "val a = <warning descr=\"SSR\">'a'</warning>") }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}
