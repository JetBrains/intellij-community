// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.parameterInfo

import com.intellij.codeInsight.hint.ShowParameterInfoContext
import com.intellij.codeInsight.hint.ShowParameterInfoHandler
import com.intellij.lang.java.JavaLanguage
import com.intellij.lang.parameterInfo.ParameterInfoHandler
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readActionBlocking
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.util.io.FileUtil
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.util.PathUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.MockLibraryFacility
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.idea.test.withRegistry
import org.jetbrains.kotlin.psi.KtFile
import java.io.File
import java.nio.file.Paths
import kotlin.time.Duration.Companion.minutes

/**
 * Returns the mock library of the parameter info tests of [testClass], or `null`.
 * When the name of the test data root of [testClass] contains `Lib`, the library is compiled from its `sharedLib` directory.
 * The check reads only the name, because the absolute path can contain `Lib` too, as in `~/Library` on macOS.
 */
@TestOnly
fun parameterInfoMockLibraryFacility(testClass: Class<*>): MockLibraryFacility? {
    val root = KotlinTestUtils.getTestsRoot(testClass)
    return if (File(root).name.contains("Lib")) MockLibraryFacility(source = File("$root/sharedLib")) else null
}

/**
 * Runs the parameter info test of [fileName] on [fixture].
 *
 * The test configures the Java and Kotlin files of the same name prefix, then the main file.
 * It finds the parameter info handler at the caret, types the text of the `// TYPE:` directive, and updates the parameter info.
 * Then it compares the parameter info text with the `.txt` file, or with the `.multiline.txt` file for [isMultiline].
 * [isMultiline] sets the `kotlin.multiline.function.parameters.info` registry value until [disposable] is disposed.
 * A test with the `IGNORE_K2` directive must fail.
 *
 * Call it off the EDT.
 */
@TestOnly
fun doParameterInfoTest(fixture: JavaCodeInsightTestFixture, fileName: String, isMultiline: Boolean, disposable: Disposable) {
    IgnoreTests.runTestIfNotDisabledByFileDirective(
        Paths.get(fileName),
        IgnoreTests.DIRECTIVES.IGNORE_K2
    ) {
        doActualTest(fixture, fileName, isMultiline, disposable)
    }
}

private fun doActualTest(fixture: JavaCodeInsightTestFixture, fileName: String, isMultiline: Boolean, disposable: Disposable) {
    val prefix = FileUtil.getNameWithoutExtension(PathUtil.getFileName(fileName))
    val mainFile = File(FileUtil.toSystemDependentName(fileName))
    mainFile.parentFile
        .listFiles { _, name ->
            name.startsWith("$prefix.") &&
                    name != mainFile.name &&
                    name.substringAfterLast(".") in setOf("java", "kt")
        }!!
        .forEach { fixture.configureByFile(it.canonicalPath) }

    fixture.configureByFile(File(fileName).canonicalPath)

    val project = fixture.project
    val file = fixture.file
    val editor = fixture.editor

    val originalFileText = runReadAction { file.text }
    withCustomCompilerOptions(originalFileText, project, fixture.module) {
        withRegistry("kotlin.multiline.function.parameters.info", isMultiline, disposable) {
            timeoutRunBlocking(timeout = 1.minutes) {
                // No handler finds the parameter owner when the call has no candidates.
                var handler: ParameterInfoHandler<PsiElement, Any>? = null
                lateinit var mockCreateParameterInfoContext: MockCreateParameterInfoContext
                lateinit var parameterOwner: PsiElement
                readActionBlocking {
                    val context = ShowParameterInfoContext(editor, project, file, editor.caretModel.offset, -1, true)
                    if (file is KtFile) {
                        val handlers =
                            ShowParameterInfoHandler.getHandlers(project, KotlinLanguage.INSTANCE)
                        @Suppress("UNCHECKED_CAST")
                        handler =
                            handlers.firstOrNull { it.findElementForParameterInfo(context) != null } as? ParameterInfoHandler<PsiElement, Any>
                    } else {
                        val handlers =
                            ShowParameterInfoHandler.getHandlers(project, JavaLanguage.INSTANCE)
                        @Suppress("UNCHECKED_CAST")
                        handler =
                            handlers.firstOrNull { it.findElementForParameterInfo(context) != null } as? ParameterInfoHandler<PsiElement, Any>
                    }

                    mockCreateParameterInfoContext = MockCreateParameterInfoContext(file, fixture)
                    handler?.let { parameterOwner = it.findElementForParameterInfo(mockCreateParameterInfoContext) as PsiElement }
                }

                val textToType = InTextDirectivesUtils.findStringWithPrefixes(originalFileText, "// TYPE:")
                if (textToType != null) {
                    withContext(Dispatchers.EDT) {
                        fixture.type(textToType)
                        PsiDocumentManager.getInstance(project).commitAllDocuments()
                    }
                }

                val actual = handler?.let { foundHandler -> readActionBlocking {
                    //to update current parameter index
                    val updateContext = MockUpdateParameterInfoContext(file, fixture, mockCreateParameterInfoContext)
                    val elementForUpdating = foundHandler.findElementForUpdatingParameterInfo(updateContext)
                    if (elementForUpdating != null) {
                        foundHandler.updateParameterInfo(elementForUpdating, updateContext)
                    }
                    val parameterInfoUIContext = MockParameterInfoUIContext(parameterOwner, updateContext.currentParameter)

                    mockCreateParameterInfoContext.itemsToShow?.forEachIndexed { index, item ->
                        parameterInfoUIContext.setItemState(updateContext.isUIComponentEnabled(index), updateContext.highlightedParameter === item)
                        foundHandler.updateUI(item, parameterInfoUIContext)
                    }

                    parameterInfoUIContext.resultText
                } } ?: "NO_CANDIDATES"

                val expectedFile = run {
                    val extension = when {
                        isMultiline -> "multiline.txt"
                        else -> "txt"
                    }
                    mainFile.toPath().resolveSibling("${mainFile.nameWithoutExtension}.${extension}")
                }

                KotlinTestUtils.assertEqualsToFile(expectedFile, actual)
            }
        }
    }
}
