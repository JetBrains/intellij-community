// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.inheritorsSearch

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.psi.search.searches.DefinitionsScopedSearch
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.QueryExecutor
import org.jetbrains.kotlin.idea.searching.inheritors.KotlinFirDefinitionsSearcher
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtCallExpression
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicBoolean

@TestApplication
class KotlinSamImplementationSearchTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    @Test
    fun testExplicitJavaSamConstructors() {
        val predicate = fixture.addClass("package sample; public interface Predicate889 { boolean test(String value); }")
        fixture.addFileToProject("usage.kt", """
            import sample.Predicate889

            val predicate = Predicate889 { value -> value.isNotEmpty() }
            val qualified = sample.Predicate889({ value -> value.isBlank() })

            fun accept(predicate: Predicate889) {}
            fun implicit() = accept { true }
        """.trimIndent())
        fixture.addFileToProject("factory.kt", """
            package factory

            fun Predicate889(check: (String) -> Boolean): sample.Predicate889 = error("factory")
            val predicate = Predicate889 { value -> value.isEmpty() }
        """.trimIndent())

        val method = runReadActionBlocking { predicate.methods.single() }
        for (target in listOf(predicate, method)) {
            val implementations = runReadActionBlocking {
                DefinitionsScopedSearch.search(target).findAll()
            }
            val calls = runReadActionBlocking { implementations.filterIsInstance<KtCallExpression>().map { it.text } }
            assertEquals(
                setOf("Predicate889 { value -> value.isNotEmpty() }", "Predicate889({ value -> value.isBlank() })"),
                calls.toSet(),
            )
            assertEquals(2, calls.size, calls.toString())
        }
    }

    @Test
    fun testNonSamInterfaceSkipsReferenceSearch() {
        val target = fixture.addClass("package sample; public interface NonSam { void first(); void second(); }")
        val searched = AtomicBoolean()
        ExtensionTestUtil.addExtensions(
            ReferencesSearch.EP_NAME,
            listOf(QueryExecutor { parameters, _ ->
                if (parameters.elementToSearch == target) searched.set(true)
                true
            }),
            fixture.testRootDisposable
        )

        runReadActionBlocking {
            KotlinFirDefinitionsSearcher().execute(DefinitionsScopedSearch.SearchParameters(target)) { true }
        }

        assertFalse(searched.get(), "The Kotlin search must skip references for a non-SAM interface")
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
