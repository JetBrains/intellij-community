// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.bindToElement

import com.intellij.openapi.application.runReadAction
import com.intellij.psi.PsiFile
import com.intellij.psi.util.parentOfTypes
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.core.util.toPsiFile
import org.jetbrains.kotlin.idea.test.Directives
import org.jetbrains.kotlin.idea.test.KotlinBaseTest.TestFile
import org.jetbrains.kotlin.idea.test.TestFiles
import org.jetbrains.kotlin.kdoc.psi.impl.KDocName
import org.jetbrains.kotlin.psi.KtArrayAccessExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDestructuringDeclarationEntry
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import java.io.File
import kotlin.io.path.Path

internal const val BIND_TO = "BIND_TO"
internal const val BIND_RESULT = "BIND_RESULT"

/**
 * Splits the main file [path] at the `// FILE:` directives, and adds each file to the project.
 * Then it configures the first file, and gives the reference element at the caret to [bindElement].
 * The `IGNORE_K2` directive disables the test.
 * A `<main file>.lib` library file is not supported, and it fails the test.
 *
 * The element search runs in a read action. [bindElement] selects its own threads.
 */
fun doK2BindToTest(fixture: JavaCodeInsightTestFixture, path: String, bindElement: (refElement: KtElement) -> Unit) {
    IgnoreTests.runTestIfNotDisabledByFileDirective(Path(path), IgnoreTests.DIRECTIVES.IGNORE_K2) {
        val mainFile = File(path)
        check(!File("$path.lib").exists()) { "The library file of $path is not supported" }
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
        val mainPsiFile = runReadAction { virtualFiles.mapNotNull { it.toPsiFile(fixture.project) } }.first()
        fixture.configureFromExistingVirtualFile(mainPsiFile.virtualFile)
        val refElement = runReadAction { findReferenceElementAtCaret(mainPsiFile, fixture.caretOffset) }
        bindElement(refElement)
    }
}

private fun findReferenceElementAtCaret(file: PsiFile, caretOffset: Int): KtElement {
    val elem = file.findElementAt(caretOffset) ?: error("Couldn't find element at caret")
    val supportedElementClasses = arrayOf(
        KtSimpleNameExpression::class,
        KDocName::class,
        KtCallExpression::class, // KtInvokeFunctionReference
        KtArrayAccessExpression::class, // KtArrayAccessReference
        KtDestructuringDeclarationEntry::class,
    )
    return elem.parentOfTypes(*supportedElementClasses, withSelf = true)
        ?: error("Unexpected element type at caret. Expected element types for reference binding: [${supportedElementClasses.joinToString { it.simpleName!! }}].")
}
