// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.injection

import com.intellij.openapi.application.readAction
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.intellij.plugins.intelliLang.inject.InjectorUtils
import org.intellij.plugins.intelliLang.inject.java.InjectionCache
import org.jetbrains.kotlin.analysis.api.permissions.forbidAnalysis
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class KotlinInjectionAnnotationNamesTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    @Test
    fun testCallableNamesWithoutAnalysis(): Unit = timeoutRunBlocking {
        checkNames(
            """
                import org.intellij.lang.annotations.Language
                class Target(@Language("JAVA") text: String) {
                    fun consume(@Language("JAVA") text: String) {}
                    @Language("JAVA") fun produce(): String = ""
                    @get:Language("JAVA") val code: String = ""
                    @setparam:Language("JAVA") var isCode: String = ""
                }
                annotation class Query(@Language("JAVA") val value: String)
            """.trimIndent(),
            setOf("Target", "consume", "produce", "getCode", "isCode", "setCode", "value"),
            forbid = true
        )
    }

    @Test
    fun testJvmNamesWithoutAnalysis(): Unit = timeoutRunBlocking {
        checkNames(
            """
                import org.intellij.lang.annotations.Language as Lang
                import kotlin.jvm.JvmName as JavaName
                @JavaName("consumeJava") fun consume(@Lang("JAVA") text: String) {}
                @get:JavaName("readJava") @get:Lang("JAVA") val code: String = ""
                @set:JavaName("writeJava") @setparam:Lang("JAVA") var mutableCode: String = ""
                fun `escaped name`(@Lang("JAVA") text: String) {}
            """.trimIndent(),
            setOf("consumeJava", "readJava", "writeJava", "escaped name"),
            forbid = true
        )
    }

    @Test
    fun testMetaAnnotationNamesWithoutAnalysis(): Unit = timeoutRunBlocking {
        val annotations = checkNames(
            """
                import org.intellij.lang.annotations.Language
                @Language("JAVA") annotation class SourceCode
            """.trimIndent(),
            emptySet(),
            forbid = true
        )
        assertEquals(setOf("SourceCode"), annotations)
    }

    @Test
    fun testConstantJvmName(): Unit = timeoutRunBlocking {
        checkNames(
            """
                import org.intellij.lang.annotations.Language
                private const val JAVA_NAME = "constantJavaName"
                @JvmName(JAVA_NAME) fun consume(@Language("JAVA") text: String) {}
            """.trimIndent(),
            setOf("constantJavaName")
        )
    }

    @Test
    fun testInternalJvmName(): Unit = timeoutRunBlocking {
        checkNames(
            """
                import org.intellij.lang.annotations.Language
                class Target {
                    internal fun consume(@Language("JAVA") text: String) {}
                }
            """.trimIndent(),
            setOf("consume"),
            forbid = true,
            expectedJvmPrefix = "consume\$"
        )
    }

    @Test
    fun testCacheCollectsKotlinNamesWithoutAnalysis(): Unit = timeoutRunBlocking {
        fixture.addFileToProject(
            "CacheTarget.kt",
            """
                import org.intellij.lang.annotations.Language
                fun cacheConsumer(@Language("JAVA") text: String) {}
            """.trimIndent()
        )
        IndexingTestUtil.suspendUntilIndexesAreReady(fixture.project)
        val names = readAction {
            forbidAnalysis("Collect injection names") { InjectionCache.getInstance(fixture.project).annoIndex }
        }
        assertTrue("cacheConsumer" in names, names.toString())
    }

    @Test
    fun testSupportsCollectOnlyTheirLanguage(): Unit = timeoutRunBlocking {
        fixture.addFileToProject(
            "Target.kt",
            """
                import org.intellij.lang.annotations.Language
                fun kotlinConsumer(@Language("JAVA") text: String) {}
            """.trimIndent()
        )
        fixture.addClass("class Target { void javaConsumer(@org.intellij.lang.annotations.Language(\"JAVA\") String text) {} }")
        IndexingTestUtil.suspendUntilIndexesAreReady(fixture.project)
        readAction {
            forbidAnalysis("Collect injection names") {
                for ((id, expected) in mapOf("java" to "javaConsumer", "kotlin" to "kotlinConsumer")) {
                    val names = mutableSetOf<String>()
                    requireNotNull(InjectorUtils.findInjectionSupport(id)).collectTargetMethodNamesAndMetaAnnotations(
                        fixture.project, "org.intellij.lang.annotations.Language", GlobalSearchScope.projectScope(fixture.project),
                        names, mutableSetOf()
                    )
                    assertEquals(setOf(expected), names, id)
                }
            }
        }
    }

    @Test
    fun testCacheFollowsMetaAnnotationsAcrossLanguages(): Unit = timeoutRunBlocking {
        fixture.addFileToProject(
            "test/Code.kt",
            """
                package test
                import org.intellij.lang.annotations.Language
                @Language("JAVA") annotation class Code
                annotation class Query(@Code val value: String)
                fun kotlinConsumer(@Code text: String) {}
            """.trimIndent()
        )
        fixture.addClass("package test; @Code public @interface JavaCode {}")
        fixture.addClass("package test; class Target { void javaConsumer(@JavaCode String text) {} }")
        IndexingTestUtil.suspendUntilIndexesAreReady(fixture.project)
        val names = readAction {
            forbidAnalysis("Collect injection names") { InjectionCache.getInstance(fixture.project).annoIndex }
        }
        assertTrue(names.containsAll(setOf("kotlinConsumer", "javaConsumer", "value")), names.toString())
    }

    @Test
    fun testCacheUpdatesAfterKotlinChanges(): Unit = timeoutRunBlocking {
        fixture.addFileToProject(
            "First.kt",
            """
                import org.intellij.lang.annotations.Language
                fun firstConsumer(@Language("JAVA") text: String) {}
            """.trimIndent()
        )
        IndexingTestUtil.suspendUntilIndexesAreReady(fixture.project)
        assertFalse(readAction { "secondConsumer" in InjectionCache.getInstance(fixture.project).annoIndex })
        fixture.addFileToProject(
            "Second.kt",
            """
                import org.intellij.lang.annotations.Language
                fun secondConsumer(@Language("JAVA") text: String) {}
            """.trimIndent()
        )
        IndexingTestUtil.suspendUntilIndexesAreReady(fixture.project)
        assertTrue(readAction { "secondConsumer" in InjectionCache.getInstance(fixture.project).annoIndex })
    }

    private suspend fun checkNames(
        text: String,
        expected: Set<String>,
        forbid: Boolean = false,
        expectedJvmPrefix: String? = null
    ): Set<String> {
        val file = fixture.addFileToProject("Target.kt", text)
        IndexingTestUtil.suspendUntilIndexesAreReady(fixture.project)
        val names = mutableSetOf<String>()
        val annotations = mutableSetOf<String>()
        readAction {
            val scope = GlobalSearchScope.fileScope(fixture.project, file.virtualFile)
            val support = requireNotNull(InjectorUtils.findInjectionSupport("kotlin"))
            val collect = {
                support.collectTargetMethodNamesAndMetaAnnotations(
                    fixture.project, "org.intellij.lang.annotations.Language", scope, names, annotations
                )
            }
            if (forbid) {
                forbidAnalysis("Collect injection names", collect)
            } else {
                collect()
            }
        }
        assertTrue(names.containsAll(expected), "Expected $expected in $names")
        if (expectedJvmPrefix != null) assertTrue(names.any { it.startsWith(expectedJvmPrefix) }, names.toString())
        return annotations
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
