// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.debugger.evaluate

import com.intellij.debugger.engine.evaluation.CodeFragmentKind
import com.intellij.debugger.engine.evaluation.TextWithImportsImpl
import com.intellij.openapi.application.EDT
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.debugger.evaluate.KotlinK2CodeFragmentFactory
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.configureMultiPlatformModuleStructure
import org.jetbrains.kotlin.idea.test.kotlinLightMultiplatformCodeInsightFixture
import java.io.File

/**
 * Runs the tests of [AbstractK2CodeFragmentCompletionTest] in a code fragment on the light multiplatform project.
 * The test file holds the files of the modules. The context of the fragment is the element at the caret of the `// MAIN` file.
 */
abstract class AbstractK2MultiplatformCodeFragmentCompletionTest {
    private val myFixture by kotlinLightMultiplatformCodeInsightFixture()

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ path ->
            runK2CodeFragmentCompletionTest(myFixture, File(path)) {
                // The configuration creates the modules, reads the PSI of the main file, and then configures the code fragment.
                withContext(Dispatchers.EDT) {
                    configureFixture(path)
                }
            }
        }, javaClass, testDataFilePath)
    }

    private fun configureFixture(testPath: String): Unit = myFixture.run {
        val projectFiles = configureMultiPlatformModuleStructure(testPath)
        val mainFile = projectFiles.mainFile ?: error("Missing '// MAIN' file")
        configureFromExistingVirtualFile(mainFile)
        val elementAt = file?.findElementAt(caretOffset)
        val fragmentText = File("$testPath.fragment").readText()
        val textWithImports = TextWithImportsImpl(CodeFragmentKind.CODE_BLOCK, fragmentText)
        val file = KotlinK2CodeFragmentFactory().createPsiCodeFragment(textWithImports, elementAt, project)!!
        configureFromExistingVirtualFile(file.virtualFile!!)
    }
}
