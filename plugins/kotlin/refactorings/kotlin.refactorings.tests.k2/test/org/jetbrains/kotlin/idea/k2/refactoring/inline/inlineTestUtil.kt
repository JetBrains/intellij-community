// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.inline

import com.intellij.codeInsight.TargetElementUtil
import com.intellij.lang.refactoring.InlineActionHandler
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.util.io.FileUtil
import com.intellij.refactoring.BaseRefactoringProcessor
import com.intellij.refactoring.util.CommonRefactoringUtil
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.refactoring.KotlinCommonRefactoringSettings
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.idea.util.ClassImportFilter
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import java.io.File
import kotlin.io.path.Path

/**
 * Inlines the element at the caret in the main file [path], and compares each file of the test with its `.after` file.
 * The `IGNORE_K2` directive on the last line of the main file disables the test.
 *
 * The extra files are the `.kt` and `.java` files of the main file directory whose names start with `<main file name>.`.
 * Exactly one file of the test must have a `<caret>`.
 * A `.k2.after` file replaces the `.after` file.
 * The `// ERROR_K2:` or `// ERROR:` directive gives the expected refactoring error or conflict.
 * The `// INLINE_PROPERTY_KEEP:` and `// INLINE_METHOD_THIS:` directives set the refactoring settings for the test.
 * The `// CLASS_IMPORT_FILTER_VETO_REGEX:` directive adds a [ClassImportFilter] that vetoes the matching classes.
 *
 * Only the inline refactoring runs on the EDT. The comparisons run in a read action.
 */
fun doKotlinInlineTest(fixture: JavaCodeInsightTestFixture, path: String) {
    IgnoreTests.runTestIfNotDisabledByFileDirective(
        Path(path),
        IgnoreTests.DIRECTIVES.IGNORE_K2,
        directivePosition = IgnoreTests.DirectivePosition.LAST_LINE_IN_FILE
    ) {
        doKotlinInlineTestInner(fixture, path)
    }
}

private fun doKotlinInlineTestInner(fixture: JavaCodeInsightTestFixture, path: String) {
    val testDataFile = File(path)
    val mainFileName = testDataFile.name
    val testDataDirectory = testDataFile.parentFile
    val afterFile = File(testDataDirectory, "$mainFileName.k2.after").takeIf { it.exists() } ?: File(testDataDirectory, "$mainFileName.after")

    val mainFileBaseName = FileUtil.getNameWithoutExtension(mainFileName)
    val extraFiles = testDataDirectory.listFiles { _, name ->
        name != mainFileName && name.startsWith("$mainFileBaseName.") && (name.endsWith(".kt") || name.endsWith(".java"))
    } ?: emptyArray()

    val allFiles = (extraFiles + testDataFile).associateBy { fixture.configureByFile(it.name) }
    val fileWithCaret = allFiles.values.singleOrNull { "<caret>" in it.readText() } ?: error("Must have one <caret>")
    val file = fixture.configureByFile(fileWithCaret.name)

    val project = fixture.project
    val fileText = runReadAction { file.text }
    withCustomCompilerOptions(fileText, project, fixture.module) {
        var vetoedClassInfo: ClassImportFilter.ClassInfo? = null
        InTextDirectivesUtils.findLinesWithPrefixesRemoved(fileText, "// CLASS_IMPORT_FILTER_VETO_REGEX:").forEach {
            val regex = Regex(".*${it.trim()}.*")
            val filterExtension = ClassImportFilter { classInfo, _ ->
                val vetoed = classInfo.fqName.asString().matches(regex)
                if (vetoed) vetoedClassInfo = classInfo
                !vetoed
            }
            ClassImportFilter.EP_NAME.point.registerExtension(filterExtension, fixture.testRootDisposable)
        }

        val afterFileExists = afterFile.exists()
        val editor = fixture.editor
        val (targetElement, handler) = runReadAction {
            val targetElement = TargetElementUtil.findTargetElement(
                editor,
                TargetElementUtil.ELEMENT_NAME_ACCEPTED or TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED
            )
            val handler = if (targetElement != null)
                InlineActionHandler.EP_NAME.extensions.firstOrNull { it.canInlineElement(targetElement) }
            else
                null
            targetElement to handler
        }

        val expectedErrors = InTextDirectivesUtils.findLinesWithPrefixesRemoved(fileText, "// ERROR_K2: ").takeIf { it.isNotEmpty() }
            ?: InTextDirectivesUtils.findLinesWithPrefixesRemoved(fileText, "// ERROR: ")
        val inlinePropertyKeepValue = InTextDirectivesUtils.getPrefixedBoolean(fileText, "// INLINE_PROPERTY_KEEP: ")
        val inlineMethodThis = InTextDirectivesUtils.getPrefixedBoolean(fileText, "// INLINE_METHOD_THIS: ")
        val settings = KotlinCommonRefactoringSettings.getInstance()
        val oldInlinePropertyKeepValue = settings.INLINE_PROPERTY_KEEP
        val oldInlineMethodThis = settings.INLINE_METHOD_THIS
        if (handler != null) {
            try {
                inlinePropertyKeepValue?.let { settings.INLINE_PROPERTY_KEEP = it }
                inlineMethodThis?.let { settings.INLINE_METHOD_THIS = it }
                runInEdtAndWait {
                    handler.inlineElement(project, editor, targetElement)
                }
                if (InTextDirectivesUtils.isDirectiveDefined(fileText, "ASSERT_LIBRARY_ALIAS_SURVIVES")) {
                    assertTrue(runReadAction { targetElement?.isValid == true }, "The library alias was removed")
                }
                for ((extraPsiFile, extraFile) in allFiles) {
                    if (!afterFileExists && InTextDirectivesUtils.isDirectiveDefined(runReadAction { fixture.file.text }, IgnoreTests.DIRECTIVES.IGNORE_K2)) {
                        fail<Nothing>("K1 is unable to inline property")
                    }
                    KotlinTestUtils.assertEqualsToFile(
                        File("${extraFile.path}.k2.after").takeIf { it.exists() } ?: File("${extraFile.path}.after"),
                        runReadAction { extraPsiFile.text },
                    )
                }
            } catch (e: CommonRefactoringUtil.RefactoringErrorHintException) {
                assertFalse(afterFileExists, "Refactoring not available: ${e.message}")
                assertEquals(1, expectedErrors.size, "Expected errors")
                assertEquals(expectedErrors[0].replace("\\n", "\n"), e.message, "Error message")
            } catch (e: BaseRefactoringProcessor.ConflictsInTestsException) {
                assertFalse(afterFileExists, "Conflicts: ${e.message}")
                assertEquals(1, expectedErrors.size, "Expected errors")
                assertEquals(expectedErrors[0].replace("\\n", "\n"), e.message, "Error message")
            } finally {
                settings.INLINE_PROPERTY_KEEP = oldInlinePropertyKeepValue
                settings.INLINE_METHOD_THIS = oldInlineMethodThis
            }
        } else {
            assertFalse(afterFileExists, "No refactoring handler available")
        }
        if (InTextDirectivesUtils.isDirectiveDefined(fileText, "CLASS_IMPORT_FILTER_ASSERT_VETO")) {
            assertNotNull(vetoedClassInfo, "The class import filter did not veto a class")
        }
        InTextDirectivesUtils.getPrefixedBoolean(fileText, "// CLASS_IMPORT_FILTER_EXPECTED_IS_NESTED: ")?.let {
            assertEquals(it, vetoedClassInfo?.isNested)
        }
        InTextDirectivesUtils.findLinesWithPrefixesRemoved(fileText, "// CLASS_IMPORT_FILTER_EXPECTED_CLASS_KIND: ").singleOrNull()?.let {
            assertEquals(ClassKind.valueOf(it.trim()), vetoedClassInfo?.classKind)
        }
    }
}
