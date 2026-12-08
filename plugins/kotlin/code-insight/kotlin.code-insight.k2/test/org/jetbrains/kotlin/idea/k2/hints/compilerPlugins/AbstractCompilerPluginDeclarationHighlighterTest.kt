// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.hints.compilerPlugins

import com.intellij.openapi.application.runReadAction
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.utils.printer.prettyPrint
import org.jetbrains.kotlin.idea.base.psi.kotlinFqName
import org.jetbrains.kotlin.idea.fir.extensions.KotlinK2BundledCompilerPlugins
import org.jetbrains.kotlin.idea.k2.codeinsight.hints.compilerPlugins.declaration.CompilerPluginDeclarationHighlighter
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.psi.KtFile
import java.nio.file.Paths
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readText

abstract class AbstractCompilerPluginDeclarationHighlighterTest {
    private val myFixture by lightJavaCodeInsightFixture(projectFixture)

    /**
     * Runs [doTest] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(testPath: String) {
        myFixture.module.addPluginLibraryToClassPath(KotlinK2BundledCompilerPlugins.KOTLINX_SERIALIZATION_COMPILER_PLUGIN)

        val testFile = Paths.get(testPath)
        val testFileCode = testFile.readText()

        val ktFile = myFixture.configureByText("test.kt", testFileCode) as KtFile
        val rendered = runReadAction {
            val lines = CompilerPluginDeclarationHighlighter.highlightCode(testFileCode, ktFile, myFixture.editor.colorsScheme)
            renderLines(lines)
        }

        KotlinTestUtils.assertEqualsToFile(testFile.resolveSibling(testFile.nameWithoutExtension + ".res"), rendered)
    }

    @OptIn(KaExperimentalApi::class)
    private fun renderLines(lines: List<CompilerPluginDeclarationHighlighter.CodeLine>): String = prettyPrint {
        printCollection(lines, separator = "\n") { line ->
            printCollection(line.tokens, separator = " ") { token ->
                append("[${token.text}]")
                if (token.tags.isNotEmpty()) {
                    append("{${token.tags.joinToString(", ") { it.render() }}")
                }
            }
        }
    }

    private fun CompilerPluginDeclarationHighlighter.TokenTag.render(): String = when (this) {
        is CompilerPluginDeclarationHighlighter.TokenTag.Target -> {
            val element = targetPointer.element ?: return "T(CANNOT_DEREFFERENCE_POINTER)"
            "T(${element.kotlinFqName?.asString() ?: "NO_FQ_NAME"})"
        }
    }

    companion object {
        private val projectFixture = lightJavaProjectFixture(KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance())
    }
}