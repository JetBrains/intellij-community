// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.psi.patternMatching

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.util.TextRange
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.test.KotlinLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.KtWhenCondition
import org.jetbrains.kotlin.psi.psiUtil.parentsWithSelf
import java.io.File

/**
 * Returns the descriptor of the PSI unifier test with the main file [mainFile].
 * A file name that ends with `runtime` gets the Kotlin runtime, and a name that ends with `stdlib` gets the stdlib sources.
 * The case of the name has no effect.
 */
fun psiUnifierProjectDescriptor(mainFile: File): LightProjectDescriptor {
    val testName = mainFile.nameWithoutExtension.lowercase()
    return when {
        testName.endsWith("runtime") -> KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        testName.endsWith("stdlib") -> ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources()
        else -> KotlinLightProjectDescriptor.INSTANCE
    }
}

/**
 * Finds the matches of the selected pattern in the main file [path] with [getMatches], and compares them with the `.match` file.
 * The pattern is the largest expression, type reference or `when` condition in the selection.
 * The `IGNORE_K2` directive disables the test. The test removes the directive line from the file text first.
 * The expected file is `<name>.fir.kt.match`, or `<name>.kt.match`, where `<name>` has a lowercase first letter.
 * The search runs in a read action.
 */
fun doPsiUnifierTest(
    fixture: JavaCodeInsightTestFixture,
    path: String,
    getMatches: KtElement.(file: KtFile) -> List<TextRange>,
) {
    fun findPattern(file: KtFile): KtElement {
        val selectionModel = fixture.editor.selectionModel
        val start = selectionModel.selectionStart
        val end = selectionModel.selectionEnd
        val selectionRange = TextRange(start, end)
        return file.findElementAt(start)?.parentsWithSelf?.last {
            (it is KtExpression || it is KtTypeReference || it is KtWhenCondition)
                    && selectionRange.contains(it.textRange ?: TextRange.EMPTY_RANGE)
        } as KtElement
    }

    val dataFile = File(path)
    val fileTextWithoutDirectives = dataFile.getTextWithoutDirectives() // contains markers
    val file = fixture.configureByText(dataFile.name, fileTextWithoutDirectives) as? KtFile ?: error("Failed to configure file")
    val fileText = runReadAction { file.text } // doesn't contain ignore-directives and markers

    IgnoreTests.runTestIfNotDisabledByFileDirective(dataFile.toPath(), IgnoreTests.DIRECTIVES.IGNORE_K2) {
        val actualText = runReadAction {
            findPattern(file)
                .getMatches(file)
                .joinToString(separator = "\n\n") { "$it\n${it.substring(fileText)}" }
        }
        val testName = PlatformTestUtil.lowercaseFirstLetter(dataFile.nameWithoutExtension, true)
        val testDataDirectory = dataFile.parentFile
        val matchFile = File(testDataDirectory, "$testName.fir.kt.match").takeIf { it.exists() }
            ?: File(testDataDirectory, "$testName.kt.match")
        KotlinTestUtils.assertEqualsToFile(matchFile, actualText)
    }
}

private fun File.getTextWithoutDirectives(): String {
    val directives = setOf(IgnoreTests.DIRECTIVES.IGNORE_K2)

    return readLines().filterNot { it.trim() in directives }.joinToString("\n")
}
