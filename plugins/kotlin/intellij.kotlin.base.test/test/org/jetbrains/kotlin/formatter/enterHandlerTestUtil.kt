// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.formatter

import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.util.io.FileUtil
import com.intellij.psi.codeStyle.CodeStyleSettings
import com.intellij.psi.impl.source.tree.injected.InjectedLanguageEditorUtil
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.base.test.configureCodeStyleAndRun
import org.jetbrains.kotlin.idea.base.test.formatter.FormatSettingsUtil
import org.jetbrains.kotlin.idea.formatter.KotlinLineIndentProvider
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * Runs the enter handler test of the expected file [afterFilePath] on [fixture].
 *
 * The test file has the name of the expected file up to the first dot, with the last extension, for example `Foo.kt` for `Foo.after.kt`.
 * The test types Enter at the caret of the test file and compares the text with the carets with the expected file.
 * It does this once with the formatter-based line indent provider and once with [KotlinLineIndentProvider].
 * Then it checks that [KotlinLineIndentProvider] gives an indent at the caret.
 * With [inverted], the test applies the inverted settings of the [FormatSettingsUtil] directives.
 *
 * The test file can hold these directives: `// WITHOUT_CUSTOM_LINE_INDENT_PROVIDER`, `// IGNORE_FORMATTER`,
 * `// IGNORE_INV_FORMATTER`, `// NORMAL_INDENT_SIZE:`, and the compiler option directives.
 */
@TestOnly
fun doEnterHandlerTest(fixture: CodeInsightTestFixture, afterFilePath: String, inverted: Boolean = false) {
    val afterFile = File(afterFilePath)
    val testFileName = afterFile.name.substring(0, afterFile.name.indexOf("."))
    val testFileExtension = afterFile.name.substring(afterFile.name.lastIndexOf("."))
    val originFileName = testFileName + testFileExtension
    val originalFile = File(afterFile.parent, originFileName)
    val originalFileText = FileUtil.loadFile(originalFile, true)

    val withoutCustomLineIndentProvider = InTextDirectivesUtils.findStringWithPrefixes(
        originalFileText,
        "// WITHOUT_CUSTOM_LINE_INDENT_PROVIDER"
    ) != null

    val ignoreFormatter = InTextDirectivesUtils.findStringWithPrefixes(
        originalFileText,
        "// IGNORE_FORMATTER"
    ) != null

    val ignoreInvFormatter = InTextDirectivesUtils.findStringWithPrefixes(
        originalFileText,
        "// IGNORE_INV_FORMATTER"
    ) != null

    val normalIndentSizePrefix = "// NORMAL_INDENT_SIZE:"
    val normalIndentSize =
        InTextDirectivesUtils
            .findStringWithPrefixes(
                originalFileText,
                normalIndentSizePrefix
            )
            ?.replace(normalIndentSizePrefix, "")
            ?.trim()
            ?.toInt()

    assertFalse(
        withoutCustomLineIndentProvider && ignoreFormatter,
        "Only one option of 'WITHOUT_CUSTOM_LINE_INDENT_PROVIDER' and 'IGNORE_FORMATTER' is available at the same time",
    )

    withCustomCompilerOptions(originalFileText, fixture.project, fixture.module) {
        configureCodeStyleAndRun(
            project = fixture.project,
            configurator = { it: CodeStyleSettings ->
                val configurator = FormatSettingsUtil.createConfigurator(originalFileText, it)
                if (!inverted) {
                    configurator.configureSettings()
                } else {
                    configurator.configureInvertedSettings()
                }
                if (normalIndentSize != null) {
                    val kotlinSettings = it.getCommonSettings(KotlinLanguage.INSTANCE)
                    if (kotlinSettings.indentOptions == null) {
                        kotlinSettings.initIndentOptions()
                    }
                    kotlinSettings.indentOptions?.INDENT_SIZE = normalIndentSize
                }
            },
            body = {
                EnterHandlerTester(fixture).doNewlineTest(
                    beforeFile = originalFile,
                    afterFilePath = afterFilePath,
                    withoutCustomLineIndentProvider = withoutCustomLineIndentProvider,
                    ignoreFormatter = ignoreFormatter,
                    ignoreInvFormatter = ignoreInvFormatter,
                    isInvertedTest = inverted,
                )
            }
        )
    }
}

private class EnterHandlerTester(private val fixture: CodeInsightTestFixture) {
    private val customLineIndentProvider = KotlinLineIndentProvider()

    fun doNewlineTest(
        beforeFile: File,
        afterFilePath: String,
        withoutCustomLineIndentProvider: Boolean,
        ignoreFormatter: Boolean,
        ignoreInvFormatter: Boolean,
        isInvertedTest: Boolean,
    ) {
        KotlinLineIndentProvider.useFormatter = true
        typeAndCheck(
            beforeFile = beforeFile,
            afterFilePath = afterFilePath,
            errorMessage = "with FormatterBasedLineIndentProvider",
            ignoreInvertedFormatter = ignoreInvFormatter,
            ignoreFormatter = ignoreFormatter,
            isInvertedTest = isInvertedTest,
        )

        KotlinLineIndentProvider.useFormatter = false

        if (!withoutCustomLineIndentProvider) {
            typeAndCheck(beforeFile, afterFilePath, "with ${customLineIndentProvider.javaClass.simpleName}")
        }

        configureByBeforeFile(beforeFile)
        assertCustomIndentExist(withoutCustomLineIndentProvider)
    }

    // The JUnit 3 `configureByFile` of `LightPlatformCodeInsightTestCase`: a file with the name of the before file.
    private fun configureByBeforeFile(beforeFile: File) {
        fixture.configureByText(beforeFile.name, FileUtil.loadFile(beforeFile, true))
    }

    private fun assertCustomIndentExist(withoutCustomLineIndentProvider: Boolean) {
        val customIndent = timeoutRunBlocking(timeout = 1.minutes) {
            withContext(Dispatchers.EDT) {
                val editor = fixture.editor
                val offset = editor.caretModel.offset
                // The JUnit 3 base ran each test in a command. The document change needs one.
                WriteCommandAction.runWriteCommandAction(fixture.project) {
                    editor.document.insertString(offset, "\n")
                }

                customLineIndentProvider.getLineIndent(fixture.project, editor, KotlinLanguage.INSTANCE, offset + 1)
            }
        }
        val condition = customIndent == null
        assertTrue(
            if (withoutCustomLineIndentProvider) condition else !condition,
            "${if (withoutCustomLineIndentProvider) "Remove" else "Add"} \"// WITHOUT_CUSTOM_LINE_INDENT_PROVIDER\" or fix ${customLineIndentProvider.javaClass.simpleName}",
        )
    }

    private fun typeAndCheck(
        beforeFile: File,
        afterFilePath: String,
        errorMessage: String,
        ignoreInvertedFormatter: Boolean = false,
        ignoreFormatter: Boolean = false,
        isInvertedTest: Boolean = false,
    ) {
        configureByBeforeFile(beforeFile)
        val actualTextWithCaret = timeoutRunBlocking(timeout = 1.minutes) {
            withContext(Dispatchers.EDT) {
                // The JUnit 3 `executeAction` of `LightPlatformCodeInsightTestCase`: the action in a command.
                val actionEditor = fixture.editor
                CommandProcessor.getInstance().executeCommand(
                    fixture.project,
                    { EditorTestUtil.executeAction(actionEditor, IdeActions.ACTION_EDITOR_ENTER, true) },
                    "",
                    null,
                    actionEditor.document,
                )
                val editor = InjectedLanguageEditorUtil.getTopLevelEditor(actionEditor)
                var actualTextWithCaret = StringBuilder(editor.document.text)
                for (caret in editor.caretModel.allCarets.asReversed()) {
                    actualTextWithCaret = actualTextWithCaret.insert(
                        caret.offset,
                        EditorTestUtil.CARET_TAG
                    )
                }
                actualTextWithCaret.toString()
            }
        }

        val result = runCatching {
            KotlinTestUtils.assertEqualsToFile(errorMessage, File(afterFilePath), actualTextWithCaret)
        }

        when {
            ignoreFormatter -> assertTrue(isInvertedTest || result.isFailure, "Remove // IGNORE_FORMATTER")
            isInvertedTest && ignoreInvertedFormatter -> assertTrue(result.isFailure, "Remove // IGNORE_INV_FORMATTER")
            else -> result.getOrThrow()
        }
    }
}
