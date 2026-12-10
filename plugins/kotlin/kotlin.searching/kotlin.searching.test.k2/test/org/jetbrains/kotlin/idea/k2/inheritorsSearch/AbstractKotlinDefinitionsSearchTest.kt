// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.inheritorsSearch

import com.intellij.psi.search.searches.DefinitionsScopedSearch
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture

abstract class AbstractKotlinDefinitionsSearchTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, defaultDescriptor = DESCRIPTOR)

    private val tester
        get() = KotlinSearchersTester(
            fixture,
            searchClass = { DefinitionsScopedSearch.search(it) },
            searchCallable = { DefinitionsScopedSearch.search(it) },
            searchJavaClass = { DefinitionsScopedSearch.search(it) },
            searchJavaMethod = { DefinitionsScopedSearch.search(it) },
        )

    /**
     * Runs [test] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it with one of the `doTest*` methods.
     */
    protected fun runTest(testDataFilePath: String, test: (String) -> Unit) {
        KotlinTestUtils.runTest({ test(it) }, javaClass, testDataFilePath)
    }

    protected fun doTestKotlinClass(testFilePath: String): Unit = tester.doTestKotlinClass(testFilePath)

    protected fun doTestCallable(testFilePath: String): Unit = tester.doTestCallable(testFilePath)

    protected fun doTestJavaClass(testFilePath: String): Unit = tester.doTestJavaClass(testFilePath)

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
