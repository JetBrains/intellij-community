// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.search

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralSearchFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSSTargetedTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val ssr by kotlinStructuralSearchFixture(codeInsightFixture)

    @Test
    fun testTargetAnyField() {
        ssr.doTest(
            """
                class '_Class {  
                    val 'Field+ = '_Init?
                }
            """.trimIndent()
        , """
            public class BaseClass : SuperClass() {
                val <warning descr="SSR">a</warning>: Int = 3

                val <warning descr="SSR">b</warning> = 45

                val <warning descr="SSR">y</warning>: Any = 34

                val <warning descr="SSR">str</warning>: String = "test"
            }

            open class SuperClass : SuperSuperClass() {
                val <warning descr="SSR">c</warning> = 30
            }

            abstract class SuperSuperClass {
                val <warning descr="SSR">d</warning> = 50
            }
        """.trimIndent())
    }

    @Test
    fun testTargetSpecificField() {
        ssr.doTest(
            """
                class '_Class {  
                    val 'Field+ = 45
                }
            """.trimIndent()
        , """
            public class BaseClass : SuperClass() {
                val a: Int = 3

                val <warning descr="SSR">b</warning>: Int = 45

                val y: Any = 34

                val str: String = "test"
            }

            open class SuperClass : SuperSuperClass() {
                val c = 30
            }

            abstract class SuperSuperClass {
                val <warning descr="SSR">d</warning> = 45
            }
        """.trimIndent())
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}
