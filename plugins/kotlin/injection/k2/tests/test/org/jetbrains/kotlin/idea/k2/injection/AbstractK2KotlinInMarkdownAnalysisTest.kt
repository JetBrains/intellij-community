// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.injection

import com.intellij.openapi.application.runReadAction
import com.intellij.psi.util.childrenOfType
import com.intellij.testFramework.fixtures.InjectionTestFixture
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.rendering.KaRenderer
import org.jetbrains.kotlin.analysis.api.rendering.KaRenderingOutput
import org.jetbrains.kotlin.analysis.api.rendering.render
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.util.withShortNames
import org.jetbrains.kotlin.psi.KtBlockCodeFragment
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtScript
import org.junit.jupiter.api.Assertions.assertInstanceOf
import java.nio.file.Paths

/**
 * The base of the generated tests that render the declarations of the Kotlin code in Markdown files.
 * The generated `@Test` methods call [runTest].
 */
abstract class AbstractK2KotlinInMarkdownAnalysisTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    fun doTest(testdataPath: String) {
        val testDataFile = Paths.get(testdataPath).toFile()
        require(testDataFile.extension == "md") { "Only markdown files are supported" }
        myFixture.configureByFile(testDataFile.name)

        val rendered = runReadAction {
            InjectionTestFixture(myFixture).getAllInjections().mapNotNull { (host, injected) ->
                if (injected !is KtFile) return@mapNotNull null
                assertInstanceOf(KtFile::class.java, injected)
                buildString {
                    analyze(injected) {
                        appendLine("// INJECTED AT: ${host.textRange}")
                        val block = injected.children.filterIsInstance<KtScript>().single().children.single()
                        block.childrenOfType<KtDeclaration>().forEach { declaration ->
                            val output = KaRenderingOutput.plainString(indentationUnit = "  ")
                            KaRenderer.withShortNames.render(declaration.symbol, output)
                            appendLine(output.toString())
                        }
                    }
                }
            }.sorted().joinToString("\n\n")
        }
        KotlinTestUtils.assertEqualsToFile(testDataFile.resolveSibling(testDataFile.name + ".analyzed"), rendered)
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}