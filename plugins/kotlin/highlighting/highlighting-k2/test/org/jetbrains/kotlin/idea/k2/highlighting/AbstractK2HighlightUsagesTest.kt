// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.highlighting

import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.codeInsight.daemon.impl.HighlightInfoType
import com.intellij.codeInsight.highlighting.HighlightUsagesHandler
import com.intellij.codeInsight.highlighting.highlightUsages
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.editor.asTextRange
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.PsiElement
import com.intellij.testFramework.ExpectedHighlightingData
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.concurrency.AppExecutorUtil
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.extractMarkerOffset
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.BeforeEach
import java.io.File
import java.util.concurrent.Callable

/**
 * The base of the generated usage highlighting tests. Each test runs [doCustomHighlightUsageTest] on [fixture].
 */
abstract class AbstractK2HighlightUsagesTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture)

    @TestDisposable
    lateinit var disposable: Disposable

    @BeforeEach
    fun enableStdlibDslExitPoints() {
        Registry.get(STDLIB_DSL_EXIT_POINTS_KEY).setValue(true, disposable)
    }

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doCustomHighlightUsageTest(fixture, it) }, javaClass, testDataFilePath)
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}

internal const val STDLIB_DSL_EXIT_POINTS_KEY: String = "kotlin.highlight.stdlib.dsl.exit.points"

// Not standard <caret> to leave it in text after configureByFile and remove manually after collecting highlighting information
private const val CARET_TAG = "~"

/**
 * Configures the main file [testDataFilePath] in [fixture], highlights the usages at the `~` marker,
 * and compares the highlighted ranges with the markup of the file.
 * The `// IGNORE_K2` directive marks a test that must fail.
 */
internal fun doCustomHighlightUsageTest(fixture: CodeInsightTestFixture, testDataFilePath: String) {
    val mainFile = File(testDataFilePath)
    IgnoreTests.runTestIfNotDisabledByFileDirective(mainFile.toPath(), IgnoreTests.DIRECTIVES.IGNORE_K2) {
        val project = fixture.project
        fixture.configureByFile(mainFile.name)

        val editor = fixture.editor
        val file = fixture.file

        val document = editor.document
        val data = ExpectedHighlightingData(document, false, false, true, false)
        val caret = runInEdtAndGet {
            data.init()

            val caret = document.extractMarkerOffset(project, CARET_TAG)
            assert(caret != -1) { "Caret marker '${CARET_TAG}' expected" }
            editor.caretModel.moveToOffset(caret)
            caret
        }

        val customHandler = runInEdtAndGet { HighlightUsagesHandler.createCustomHandler<PsiElement>(editor, file) }

        if (customHandler != null) {
            ReadAction.nonBlocking(Callable {
                customHandler.highlightUsages()
            }).submit(AppExecutorUtil.getAppExecutorService())
                .get()
        } else {
            runInEdtAndWait {
                DumbService.getInstance(project).withAlternativeResolveEnabled(Runnable {
                    highlightUsages(project, editor, file)
                })
            }
        }

        val ranges = runInEdtAndGet {
            editor.markupModel.allHighlighters
                .filter { it.textAttributesKey == EditorColors.SEARCH_RESULT_ATTRIBUTES || it.textAttributesKey == EditorColors.WRITE_SEARCH_RESULT_ATTRIBUTES }
                .mapNotNull { it.asTextRange }
        }

        val infos = ranges.toHashSet()
            .map {
                var startOffset = it.startOffset
                var endOffset = it.endOffset

                if (startOffset > caret) startOffset += CARET_TAG.length
                if (endOffset > caret) endOffset += CARET_TAG.length

                HighlightInfo.newHighlightInfo(HighlightInfoType.INFORMATION)
                    .range(startOffset, endOffset)
                    .create()
            }

        runReadAction {
            data.checkResult(file, infos, StringBuilder(document.text).insert(caret, CARET_TAG).toString())
        }
    }
}
