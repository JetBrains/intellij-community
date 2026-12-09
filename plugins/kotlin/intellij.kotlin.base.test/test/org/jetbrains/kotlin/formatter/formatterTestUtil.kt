// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.formatter

import com.intellij.application.options.CodeStyle
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.util.io.FileUtil
import com.intellij.psi.codeStyle.CodeStyleManager
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.base.test.configureCodeStyleAndRun
import org.jetbrains.kotlin.idea.base.test.formatter.FormatSettingsUtil
import org.jetbrains.kotlin.idea.formatter.kotlinCustomSettings
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.util.application.executeWriteCommand
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * Runs the formatter test of the expected file [expectedFileNameWithExtension] on [fixture].
 *
 * The test file has the name of the expected file up to the first dot, for example `Foo.kt` for `Foo.after.kt`.
 * The directives of the test file set the code style: `// RIGHT_MARGIN:`, `// TRAILING_COMMA:` and the [FormatSettingsUtil] directives.
 * With [inverted], the test applies the inverted settings of the [FormatSettingsUtil] directives.
 * [callSite] sets `ALLOW_TRAILING_COMMA_ON_CALL_SITE`.
 * The test reformats the file and compares its text with the expected file.
 */
@TestOnly
fun doFormatterTest(
    fixture: CodeInsightTestFixture,
    expectedFileNameWithExtension: String,
    inverted: Boolean = false,
    callSite: Boolean = false,
) {
    val file = File(expectedFileNameWithExtension)
    val fileName = file.name
    val testFileName = fileName.substring(0, fileName.indexOf("."))
    val testFileExtension = ".${file.extension}"
    val originalFile = File(file.parent, testFileName + testFileExtension)
    val originalFileText = FileUtil.loadFile(originalFile, true)
    val project = fixture.project
    val psiFile = fixture.configureByText("A$testFileExtension", originalFileText)

    configureCodeStyleAndRun(project) {
        val codeStyleSettings = CodeStyle.getSettings(project)
        val customSettings = codeStyleSettings.kotlinCustomSettings
        val rightMargin = InTextDirectivesUtils.getPrefixedInt(originalFileText, "// RIGHT_MARGIN: ")
        if (rightMargin != null) {
            codeStyleSettings.setRightMargin(KotlinLanguage.INSTANCE, rightMargin)
        }

        val trailingComma = InTextDirectivesUtils.getPrefixedBoolean(originalFileText, "// TRAILING_COMMA: ")
        if (trailingComma != null) {
            customSettings.ALLOW_TRAILING_COMMA = trailingComma
        }

        val configurator = FormatSettingsUtil.createConfigurator(originalFileText, codeStyleSettings)
        if (!inverted) {
            configurator.configureSettings()
        } else {
            configurator.configureInvertedSettings()
        }

        customSettings.ALLOW_TRAILING_COMMA_ON_CALL_SITE = callSite
        val actualText = timeoutRunBlocking(timeout = 1.minutes) {
            withContext(Dispatchers.EDT) {
                project.executeWriteCommand("reformat") {
                    CodeStyleManager.getInstance(project).reformat(psiFile)
                }
            }
            readAction { psiFile.text }
        }

        KotlinTestUtils.assertEqualsToFile(file, actualText)
    }
}
