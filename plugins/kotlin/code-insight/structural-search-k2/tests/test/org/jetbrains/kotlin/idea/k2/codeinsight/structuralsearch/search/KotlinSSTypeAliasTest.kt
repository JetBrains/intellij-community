// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.search

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralSearchFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSSTypeAliasTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val ssr by kotlinStructuralSearchFixture(codeInsightFixture)

    @Test
    fun testTypeAlias() { ssr.doTest("typealias '_ = Int", """
        package typeAlias
        
        <warning descr="SSR">typealias A = Int</warning>
        
        typealias B = String
    """.trimIndent()) }

    @Test
    fun testAnnotated() { ssr.doTest("@Ann typealias '_ = '_", """
        @Target(AnnotationTarget.TYPEALIAS)
        annotation class Ann

        <warning descr="SSR">@Ann typealias aliasOne = List<String></warning>
        typealias aliasTwo = List<Int>
    """.trimIndent()) }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}
