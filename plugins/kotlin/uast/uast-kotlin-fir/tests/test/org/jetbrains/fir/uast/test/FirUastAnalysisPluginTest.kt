// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.fir.uast.test

import com.intellij.openapi.application.runReadAction
import com.intellij.testFramework.junit5.TestApplication
import org.intellij.lang.annotations.Language
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.uast.UExpression
import org.jetbrains.uast.UField
import org.jetbrains.uast.UastLanguagePlugin
import org.jetbrains.uast.analysis.UExpressionFact
import org.jetbrains.uast.analysis.UNullability
import org.jetbrains.uast.kotlin.FirKotlinUastAnalysisPlugin
import org.jetbrains.uast.test.common.kotlin.orFail
import org.jetbrains.uast.toUElement
import org.jetbrains.uast.visitor.AbstractUastVisitor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class FirUastAnalysisPluginTest {
    companion object {
        private val projectFixture = kotlinProjectFixture()
    }

    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun `test dataflow not null`(): Unit = doTest("""
        fun dataFlowNotNull(b: Boolean) {
            val a = if (b) null else "hello"
        
            if (a != null) {
                println(/*NOT_NULL*/a)
            }
        }
    """.trimIndent())

    @Test
    fun `test not null declaration`(): Unit = doTest("""
        fun notNullDeclaration() {
            val a = "hello"
            println(/*NOT_NULL*/a)
        }
    """.trimIndent())

    @Test
    fun `test nullable declaration`(): Unit = doTest("""
        fun nullableDeclaration(b: Boolean) {
            val a = if (b) null else "hello"
            println(/*NULLABLE*/ a)
        }
    """.trimIndent())

    @Test
    fun `test platform types`(): Unit = doTest("""
        fun platformTypes() {
            println(/*UNKNOWN*/ java.lang.StringBuilder().append("a"))
        }
    """.trimIndent())

    @Test
    fun `test kotlin type not null`(): Unit = doTest("""
        fun kotlinTypeNotNull(builder: kotlin.text.StringBuilder) {
            println(/*NOT_NULL*/builder)
        }
    """.trimIndent())

    @Test
    fun `test kotlin type nullable`(): Unit = doTest("""
        fun kotlinTypeNullable(builder: kotlin.text.StringBuilder?) {
            println(/*NULLABLE*/builder)
        }
    """.trimIndent())

    @Test
    fun `test elvis nullability`(): Unit = doTest("""
        fun elvis(b: Boolean) {
            val a = if (b) null else "hello"
            println(/*NOT_NULL*/ (a ?: return))
        }
    """.trimIndent())

    @Test
    fun `test null expression`(): Unit = doTest("""
        fun nullExpression() {
            println(/*NULLABLE*/ null)
        }
    """.trimIndent())

    @Test
    fun `test nullability of parameter with dfa`(): Unit = doTest("""
        fun nullableParamWithDfa(p: Int?) {
            if (p != null) {
                println(/*NOT_NULL*/p)
            }
        }
    """.trimIndent())

    @Test
    fun `test nullability of if expression`(): Unit = doTest("""
        fun notNullIfExpression(d: Int?): Int = run {
            /*NOT_NULL*/ if (d != null) {
                return@run d
            } else {
                1
            }
        }
    """.trimIndent())

    @Test
    fun `test nullability with platform type and if`(): Unit = doTest("""
        fun platformWithIf(): String = run {
            val a = java.lang.StringBuilder().append("a").toString()
            if (a != null) {
                return@run /*NOT_NULL*/ a
            } else {
                "a"
            }
        }
    """.trimIndent())

    @Test
    fun `test if and elvis`(): Unit = doTest("""
        fun notNullIfWIthElvis(a: String?): String = run {
            if (a != null) {
                return@run /*NOT_NULL*/ a
            } else {
                return@run /*NOT_NULL*/ (a ?: "a")
            }
        }
    """.trimIndent())

    @Test
    fun `test complex if condition`(): Unit = doTest("""
        fun twoNotNull(a: String?, b: String?) {
            if (a != null && b != null) {
                println(/*NOT_NULL*/a)
            }
        }
    """.trimIndent())

    @Test
    fun `test class val property nullability`(): Unit = doTest("""
        class SomeClass {
            private val a: String? = if (kotlin.random.Random.nextBoolean()) null else "a"
            private fun notNullIfWithElvisStrangeType() = java.util.stream.Stream.of(1, 2).map {
                if (a != null) {
                    return@map (/*NOT_NULL*/ a)
                } else {
                    return@map (/*NULL*/ a)
                }
            }
        }
    """.trimIndent())

    @Test
    fun `test class mutable var property nullability`(): Unit = doTest("""
        class SomeClass {
            var a: String? = if (kotlin.random.Random.nextBoolean()) null else "a"
            private fun notNullIfWithElvisStrangeType() = java.util.stream.Stream.of(1, 2).map {
                if (a != null) {
                    return@map (/*NULLABLE*/ a)
                } else {
                    return@map (/*NULLABLE*/ a)
                }
            }
        }
    """.trimIndent())

    @Test
    fun `test another class mutable var property nullability`(): Unit = doTest("""
        class Other {
          var a: String? = if (kotlin.random.Random.nextBoolean()) null else "a"  
        }
        class SomeClass(val other: Other) {
            private fun notNullIfWithElvisStrangeType() = java.util.stream.Stream.of(1, 2).map {
                if (other.a != null) {
                    return@map (/*NULLABLE*/ other.a)
                } else {
                    return@map (/*NULLABLE*/ other.a)
                }
            }
        }
    """.trimIndent())

    @Test
    fun `test nullable properties with primitive types`(): Unit = doTest("""
        data class SomeClass(val a:/*NULLABLE*/String?, var b:/*NULLABLE*/Int? = null, val c:/*NULLABLE*/Int? = 1)
    """.trimIndent())

    @Test
    fun `test non nullable properties with primitive types`(): Unit = doTest("""
        data class SomeClass(val a:/*NOT_NULL*/String, var b:/*NOT_NULL*/Int = 1)
    """.trimIndent())

    @Test
    fun `test complex properties`(): Unit = doTest("""
        data class SomeClass(
            val a:/*NOT_NULL*/String, 
            var b:/*NULLABLE*/Int? = null,
            val c:/*NULLABLE*/D?,
            val d:/*NOT_NULL*/D
        )
        
        class D
    """.trimIndent())

    private fun doTest(@Language("kotlin") source: String) {
        val uastAnalysisPlugin = UastLanguagePlugin.byLanguage(KotlinLanguage.INSTANCE)?.analysisPlugin.orFail("Can not find analysis plugin for Kotlin")
        assertInstanceOf(FirKotlinUastAnalysisPlugin::class.java, uastAnalysisPlugin)
        val psiFile = myFixture.configureByText("file.kt", source)
        var visitAny = false
        runReadAction {
            val file = psiFile.toUElement().orFail("Cannot create UFile")
            file.accept(object : AbstractUastVisitor() {
                override fun visitField(node: UField): Boolean {
                    val typeReference = node.typeReference ?: return super.visitField(node)
                    return visitExpression(typeReference)
                }

                override fun visitExpression(node: UExpression): Boolean {
                    val uNullability = node.comments.firstOrNull()?.text
                        ?.removePrefix("/*")
                        ?.removeSuffix("*/")
                        ?.trim()
                        ?.let { UNullability.valueOf(it) } ?: return super.visitExpression(node)
                    visitAny = true

                    with(uastAnalysisPlugin) {
                        assertEquals(
                            uNullability,
                            node.getExpressionFact(UExpressionFact.UNullabilityFact),
                            "Failed for ${node.asRenderString()}",
                        )
                    }

                    return super.visitExpression(node)
                }
            })
        }

        assertTrue(visitAny)
    }
}