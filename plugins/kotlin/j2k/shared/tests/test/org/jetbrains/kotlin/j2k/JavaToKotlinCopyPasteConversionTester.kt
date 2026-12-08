// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.j2k

import com.intellij.codeInsight.CodeInsightSettings
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.util.io.FileUtil
import com.intellij.psi.PsiFile
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ui.UIUtil
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.editor.KotlinEditorOptions
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.runAll
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.j2k.copyPaste.ConvertJavaCopyPasteProcessor
import org.jetbrains.kotlin.j2k.copyPaste.ConvertTextJavaCopyPasteProcessor
import org.jetbrains.kotlin.psi.KtFile
import org.junit.jupiter.api.Assertions.assertEquals
import java.awt.datatransfer.StringSelection
import java.io.File

private const val DEFAULT_TO_FILE_TEXT = "package to\n\n<caret>"

/**
 * Creates a [JavaToKotlinCopyPasteConversionTester] on [codeInsightFixture] for one test.
 *
 * The fixture turns on the imports on paste, the conversion of pasted Java code, and the conversion without a dialog.
 * After the test, it restores these settings.
 */
@TestOnly
fun javaToKotlinCopyPasteConversionFixture(
    codeInsightFixture: TestFixture<JavaCodeInsightTestFixture>,
): TestFixture<JavaToKotlinCopyPasteConversionTester> = testFixture("javaToKotlinCopyPasteConversionFixture") {
    val fixture = codeInsightFixture.init()
    val savedImportsOnPasteSetting = CodeInsightSettings.getInstance().ADD_IMPORTS_ON_PASTE
    CodeInsightSettings.getInstance().ADD_IMPORTS_ON_PASTE = CodeInsightSettings.YES
    val oldEditorOptions = KotlinEditorOptions.getInstance().state
    KotlinEditorOptions.getInstance().isEnableJavaToKotlinConversion = true
    KotlinEditorOptions.getInstance().isDonTShowConversionDialog = true
    initialized(JavaToKotlinCopyPasteConversionTester(fixture)) {
        runAll(
            { oldEditorOptions?.let { KotlinEditorOptions.getInstance().loadState(it) } },
            { CodeInsightSettings.getInstance().ADD_IMPORTS_ON_PASTE = savedImportsOnPasteSetting },
        )
    }
}

/**
 * Runs a J2K copy-paste test on [fixture].
 *
 * The test copies Java code, pastes it into the `<name>.to.kt` file, and compares the result with the `.expected.kt` file.
 * Without the `.to.kt` file, the target is an empty file of the `to` package.
 * The `<name>.dependency.kt` and `<name>.dependency.java` files are added to the module before the paste.
 * The `// NO_CONVERSION_EXPECTED` directive expects a paste without a conversion.
 *
 * The tester runs on a background thread. The copy and the paste run on the EDT.
 */
@TestOnly
class JavaToKotlinCopyPasteConversionTester internal constructor(private val fixture: JavaCodeInsightTestFixture) {
    /**
     * Runs the test of the Java file [testDataFilePath]. The test copies the selection of the Java file in the editor.
     */
    fun doJavaTest(testDataFilePath: String) {
        val testFile = File(testDataFilePath)
        IgnoreTests.runTestIfNotDisabledByFileDirective(testFile.toPath(), IgnoreTests.DIRECTIVES.IGNORE_K2) {
            withCustomCompilerOptions(testFile.readText(), fixture.project, fixture.module) {
                doJavaTest(testFile)
            }
        }
    }

    /**
     * Runs the test of the text file [testDataFilePath]. The test copies the text of the file as plain text.
     */
    fun doPlainTextTest(testDataFilePath: String) {
        val testFile = File(testDataFilePath)
        IgnoreTests.runTestIfNotDisabledByFileDirective(testFile.toPath(), IgnoreTests.DIRECTIVES.IGNORE_K2) {
            withCustomCompilerOptions(testFile.readText(), fixture.project, fixture.module) {
                doPlainTextTest(testFile)
            }
        }
    }

    private fun doJavaTest(testFile: File) {
        val baseName = testFile.name.replace(".java", "")
        fixture.configureByFiles("$baseName.java")

        val fileText = runReadAction { fixture.editor.document.text }
        val noConversionExpected = InTextDirectivesUtils.findListWithPrefixes(fileText, "// NO_CONVERSION_EXPECTED").isNotEmpty()

        runInEdtAndWait { fixture.performEditorAction(IdeActions.ACTION_COPY) }

        configureByDependencyIfExists(testFile, "$baseName.dependency.kt")
        configureByDependencyIfExists(testFile, "$baseName.dependency.java")

        configureTargetFile(testFile, "$baseName.to.kt")

        ConvertJavaCopyPasteProcessor.Util.conversionPerformed = false

        runInEdtAndWait {
            fixture.performEditorAction(IdeActions.ACTION_PASTE)
            UIUtil.dispatchAllInvocationEvents()
        }

        assertEquals(
            noConversionExpected, !ConvertJavaCopyPasteProcessor.Util.conversionPerformed,
            if (noConversionExpected) "Conversion to Kotlin should not be suggested" else "No conversion to Kotlin suggested"
        )

        val expectedFile = getExpectedFile(testFile, isCopyPaste = true)
        val actualText = runReadAction { fixture.file.text }
        KotlinTestUtils.assertEqualsToFile(expectedFile, actualText)
    }

    private fun doPlainTextTest(testFile: File) {
        val baseName = testFile.name.replace(".txt", "")

        fixture.configureByFile("$baseName.txt")

        val fileText = testFile.readText()
        val noConversionExpected = InTextDirectivesUtils.findListWithPrefixes(fileText, "// NO_CONVERSION_EXPECTED").isNotEmpty()

        // copy a file content directly to a buffer to keep it as is (keep original line endings etc)
        // TODO remove `getTextWithoutDirectives` call after we drop IGNORE_K2 directives in copy-paste tests (see KTIJ-15711)
        runInEdtAndWait { CopyPasteManager.getInstance().setContents(StringSelection(fileText.getTextWithoutDirectives())) }

        configureByDependencyIfExists(testFile, "$baseName.dependency.kt")
        configureByDependencyIfExists(testFile, "$baseName.dependency.java")

        configureTargetFile(testFile, "$baseName.to.kt")

        ConvertTextJavaCopyPasteProcessor.Util.conversionPerformed = false
        runInEdtAndWait { fixture.performEditorAction(IdeActions.ACTION_PASTE) }

        assertEquals(
            noConversionExpected, !ConvertTextJavaCopyPasteProcessor.Util.conversionPerformed,
            if (noConversionExpected) "Conversion to Kotlin should not be suggested" else "No conversion to Kotlin suggested"
        )

        val expectedFile = getExpectedFile(testFile, isCopyPaste = true)
        val actualText = runReadAction { fixture.file.text }
        KotlinTestUtils.assertEqualsToFile(expectedFile, actualText)
    }

    private fun configureByDependencyIfExists(testFile: File, dependencyFileName: String): PsiFile? {
        val file = File(testFile.parentFile, dependencyFileName)
        if (!file.exists()) return null
        return if (dependencyFileName.endsWith(".java")) {
            //allow test framework to put it under right directory
            fixture.addClass(FileUtil.loadFile(file, true)).containingFile
        } else {
            fixture.configureByFile(dependencyFileName)
        }
    }

    private fun configureTargetFile(testFile: File, fileName: String): KtFile {
        return if (File(testFile.parentFile, fileName).exists()) {
            fixture.configureByFile(fileName) as KtFile
        } else {
            fixture.configureByText(fileName, DEFAULT_TO_FILE_TEXT) as KtFile
        }
    }
}
