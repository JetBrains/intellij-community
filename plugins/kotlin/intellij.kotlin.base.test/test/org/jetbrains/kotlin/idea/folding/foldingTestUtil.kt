// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.folding

import com.intellij.codeInsight.folding.JavaCodeFoldingSettings
import com.intellij.codeInsight.folding.impl.JavaCodeFoldingSettingsImpl
import com.intellij.openapi.application.EDT
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.testFramework.core.FileComparisonFailedError
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.SettingsConfigurator
import org.junit.jupiter.api.Assertions.assertEquals
import org.opentest4j.AssertionFailedError
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.minutes

/**
 * Runs the folding test of [path] on [fixture] with [CodeInsightTestFixture.testFolding].
 * A failure gives the absolute path of the test data file.
 */
@TestOnly
fun doFoldingTest(fixture: CodeInsightTestFixture, path: String) {
    try {
        timeoutRunBlocking(timeout = 1.minutes) {
            withContext(Dispatchers.EDT) {
                fixture.testFolding(path)
            }
        }
    } catch (fcf: FileComparisonFailedError) {
        throw FileComparisonFailedError(
            fcf.message,
            fcf.expectedStringPresentation,
            fcf.actualStringPresentation,
            File(fcf.filePath!!).absolutePath
        )
    }
}

/**
 * Runs the folding test of [path] on [fixture] twice: with the folding settings of the [SettingsConfigurator] directives,
 * and with the inverted settings.
 * In the test data, `~true~` and `~false~` mark the expand state that depends on the settings.
 * The test writes each variant of the test data to a new file in [tempDir], so each variant gets its own file name and editor.
 */
@TestOnly
fun doSettingsFoldingTest(fixture: CodeInsightTestFixture, path: String, tempDir: Path) {
    val file = File(path)
    val fileText = FileUtil.loadFile(file, true)

    var directText = fileText.replace("~true~".toRegex(), "true").replace("~false~".toRegex(), "false")
    val suffix = "\n\n// Generated from: $path"
    directText += suffix

    val doExpandSettingsTestFunction: (String) -> Unit = { doExpandSettingsTest(fixture, it, tempDir) }

    try {
        doFoldingTestWithSettings(directText, doExpandSettingsTestFunction)
    } catch (e: AssertionFailedError) {
        KotlinTestUtils.assertEqualsToFile(
            file,
            (e.actual.value as String).replace(suffix, "")
        )
    }

    var invertedText = fileText
        .replace("~false~".toRegex(), "true").replace("~true~".toRegex(), "false")
        .replace(SettingsConfigurator.SET_TRUE_DIRECTIVE.toRegex(), "~TEMP_TRUE_DIRECTIVE~")
        .replace(SettingsConfigurator.SET_FALSE_DIRECTIVE.toRegex(), SettingsConfigurator.SET_TRUE_DIRECTIVE)
        .replace("~TEMP_TRUE_DIRECTIVE~".toRegex(), SettingsConfigurator.SET_FALSE_DIRECTIVE)
    val invertedSuffix = "\n\n// Generated from: $path with !INVERTED! settings"
    invertedText += invertedSuffix

    try {
        doFoldingTestWithSettings(invertedText, doExpandSettingsTestFunction)
    } catch (e: AssertionFailedError) {
        KotlinTestUtils.assertEqualsToFile(
            file,
            (e.actual.value as String)
                .replace(SettingsConfigurator.SET_FALSE_DIRECTIVE.toRegex(), "~TEMP_TRUE_DIRECTIVE~")
                .replace(SettingsConfigurator.SET_TRUE_DIRECTIVE.toRegex(), SettingsConfigurator.SET_FALSE_DIRECTIVE)
                .replace("~TEMP_TRUE_DIRECTIVE~".toRegex(), SettingsConfigurator.SET_TRUE_DIRECTIVE)
                .replace(invertedSuffix, "")
        )
    }
}

/**
 * Applies the folding settings of the [SettingsConfigurator] directives of [fileText], runs [runnable] with [fileText],
 * and restores the folding settings.
 */
@TestOnly
fun doFoldingTestWithSettings(fileText: String, runnable: (String) -> Unit) {
    val settings = JavaCodeFoldingSettings.getInstance()
    val restoreSettings = JavaCodeFoldingSettingsImpl()
    restoreSettings.loadState(settings as JavaCodeFoldingSettingsImpl)

    try {
        val configurator = SettingsConfigurator(fileText, settings)
        configurator.configureSettings()

        runnable(fileText)
    } finally {
        (JavaCodeFoldingSettings.getInstance() as JavaCodeFoldingSettingsImpl).loadState(restoreSettings)
    }
}

private fun doExpandSettingsTest(fixture: CodeInsightTestFixture, fileText: String, tempDir: Path) {
    val tempFile = Files.createTempFile(tempDir, "unitTest", ".kt")
    Files.writeString(tempFile, fileText)
    assertFoldingRegionsForFile(fixture, tempFile.toString())
}

// Rewritten version of CodeInsightTestFixtureImpl.testFoldingRegions(verificationFileName, true).
// Configure test with custom file name to force creating different editors for normal and inverted tests.
private fun assertFoldingRegionsForFile(fixture: CodeInsightTestFixture, verificationFileName: String) {
    val startFold = "<fold\\stext='[^']*'(\\sexpand='[^']*')*>"
    val endFold = "</fold>"

    val file = File(verificationFileName)
    var expectedContent = FileUtil.loadFile(file)

    expectedContent = StringUtil.replace(expectedContent, "\r", "")
    val cleanContent = expectedContent.replace(startFold.toRegex(), "").replace(endFold.toRegex(), "")

    val actual = timeoutRunBlocking(timeout = 1.minutes) {
        withContext(Dispatchers.EDT) {
            fixture.configureByText(file.name, cleanContent)
            (fixture as CodeInsightTestFixtureImpl).getFoldingDescription(true, false)
        }
    }

    assertEquals(expectedContent.replace("<caret>", ""), actual)
}
