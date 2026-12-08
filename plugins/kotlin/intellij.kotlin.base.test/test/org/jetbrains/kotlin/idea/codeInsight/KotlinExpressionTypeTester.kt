// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeInsight

import com.intellij.lang.LanguageExpressionTypes
import com.intellij.openapi.application.runReadAction
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndGet
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.test.Directives
import org.jetbrains.kotlin.idea.test.KotlinBaseTest.TestFile
import org.jetbrains.kotlin.idea.test.TestFiles
import org.junit.jupiter.api.Assertions.assertEquals
import java.io.File

/**
 * Runs a [KotlinExpressionTypeProvider] test on [fixture].
 *
 * The test file can hold several files. The tester creates them in the source root and opens the first one.
 * The first file holds `<caret>` and a `// K2_TYPE: ` line for each expected expression at the caret, in the order of the provider.
 *
 * The tester runs on a background thread. It finds the expressions on the EDT.
 */
@TestOnly
class KotlinExpressionTypeTester(private val fixture: CodeInsightTestFixture) {
    /**
     * Runs the test of the file [path].
     */
    fun doTest(path: String) {
        val mainFile = File(path)
        val testFiles = TestFiles.createTestFiles(
            /* testFileName = */ mainFile.name.takeIf { it.endsWith("kt") || it.endsWith("kts") } ?: "single.kt",
            /* expectedText = */ mainFile.readText(),
            object : TestFiles.TestFileFactoryNoModules<TestFile>() {
                override fun create(fileName: String, text: String, directives: Directives): TestFile {
                    return TestFile(fileName, text, directives)
                }
            },
        )
        val virtualFiles = testFiles.map { fixture.tempDirFixture.createFile(it.name, it.content) }

        fixture.configureFromExistingVirtualFile(virtualFiles.first())
        val expressionTypeProvider = findKotlinExpressionTypeProvider()
        val elementAtCaret = runReadAction { fixture.file.findElementAt(fixture.editor.caretModel.offset)!! }
        val expressions = runInEdtAndGet { expressionTypeProvider.getExpressionsAt(elementAtCaret) }
        runReadAction {
            val types = expressions.map { "${it.text.replace('\n', ' ')} -> ${expressionTypeProvider.getInformationHint(it)}" }
            val expectedTypes = InTextDirectivesUtils.findLinesWithPrefixesRemoved(fixture.file.text, EXPECTED_TYPE_DIRECTIVE)
            assertEquals(expectedTypes, types)
        }
    }

    private fun findKotlinExpressionTypeProvider(): KotlinExpressionTypeProvider {
        val providers = LanguageExpressionTypes.INSTANCE
            .allForLanguage(KotlinLanguage.INSTANCE)
            .filterIsInstance<KotlinExpressionTypeProvider>()
        assertEquals(1, providers.size, providers.toString())
        return providers.single()
    }

    private companion object {
        const val EXPECTED_TYPE_DIRECTIVE = "// K2_TYPE: "
    }
}
