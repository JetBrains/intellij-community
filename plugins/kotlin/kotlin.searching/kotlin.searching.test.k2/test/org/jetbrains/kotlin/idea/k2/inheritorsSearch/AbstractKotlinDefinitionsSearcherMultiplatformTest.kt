// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.inheritorsSearch

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.psi.search.searches.DefinitionsScopedSearch
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.configureMultiPlatformModuleStructure
import org.jetbrains.kotlin.idea.test.kotlinLightMultiplatformCodeInsightFixture
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.junit.jupiter.api.Assertions.assertNotNull
import kotlin.time.Duration.Companion.minutes

abstract class AbstractKotlinDefinitionsSearcherMultiplatformTest {
    private val fixture by kotlinLightMultiplatformCodeInsightFixture()

    /**
     * Runs [test] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it with [doTestKotlinClass] or [doTestCallable].
     */
    protected fun runTest(testDataFilePath: String, test: (String) -> Unit) {
        KotlinTestUtils.runTest({ test(it) }, javaClass, testDataFilePath)
    }

    protected fun doTestKotlinClass(path: String) {
        configureMainFile(path)

        val ktClass = declarationAtCaret<KtClassOrObject>(fixture)

        checkSearchResults(path, DefinitionsScopedSearch.search(ktClass).asIterable().toList())
    }

    protected fun doTestCallable(path: String) {
        configureMainFile(path)

        val ktFunction = declarationAtCaret<KtCallableDeclaration>(fixture)

        if (path.contains("withJava")) {
            fixture.configureByFile(path.replace("kt", "java"))
        }

        checkSearchResults(path, DefinitionsScopedSearch.search(ktFunction).asIterable().toList())
    }

    private fun configureMainFile(path: String) {
        timeoutRunBlocking(1.minutes) {
            withContext(Dispatchers.EDT) {
                val virtualFile = fixture.configureMultiPlatformModuleStructure(path).mainFile
                require(virtualFile != null)

                fixture.configureFromExistingVirtualFile(virtualFile)
            }
        }
        val element = runReadActionBlocking { fixture.file.findElementAt(fixture.editor.caretModel.offset) }
        assertNotNull(element, "Can't find element at caret in file: $path")
    }
}
