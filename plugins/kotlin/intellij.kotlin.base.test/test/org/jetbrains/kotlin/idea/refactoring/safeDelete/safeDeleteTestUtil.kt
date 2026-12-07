// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.refactoring.safeDelete

import com.intellij.codeInsight.TargetElementUtil
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.testFramework.core.FileComparisonFailedError
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.refactoring.BaseRefactoringProcessor
import com.intellij.refactoring.modplan.ModPlanOption
import com.intellij.refactoring.safeDelete.SafeDeleteHandler
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.SafeDeleteTestSupport
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import java.io.File
import java.io.IOException
import java.nio.file.Path

/**
 * The flow of a safe delete test. [InteractiveSafeDeleteFlow] is the default. All the flows read the same test data.
 */
interface SafeDeleteFlow {
    /**
     * Deletes [elements] in one request with [answers] to the questions. A conflict throws
     * [BaseRefactoringProcessor.ConflictsInTestsException] unless [ignoreConflicts].
     *
     * @param nonCodeUsagesRecorder gets the non-code usages of a deletion with no conflict
     */
    fun performSafeDelete(
        fixture: JavaCodeInsightTestFixture,
        elements: List<PsiElement>,
        answers: Map<ModPlanOption<*>, Any>,
        ignoreConflicts: Boolean,
        nonCodeUsagesRecorder: SafeDeleteTestSupport.NonCodeUsageRecorder,
    )

    /**
     * Deletes [elements], which the refactoring refuses with [expectedReason], a
     * [com.intellij.refactoring.modplan.ModPlanAnalysisResult.RefusedReason].
     */
    fun performRefusedSafeDelete(
        fixture: JavaCodeInsightTestFixture,
        elements: List<PsiElement>,
        answers: Map<ModPlanOption<*>, Any>,
        expectedReason: String,
    )
}

/**
 * The interactive flow of [SafeDeleteHandler]. The interactive flows ask nothing in a unit test, so
 * [SafeDeleteTestSupport.applyOptions] gives them the answers. The interactive flows report a refusal with an error, which a unit test
 * throws.
 */
object InteractiveSafeDeleteFlow : SafeDeleteFlow {
    override fun performSafeDelete(
        fixture: JavaCodeInsightTestFixture,
        elements: List<PsiElement>,
        answers: Map<ModPlanOption<*>, Any>,
        ignoreConflicts: Boolean,
        nonCodeUsagesRecorder: SafeDeleteTestSupport.NonCodeUsageRecorder,
    ) {
        SafeDeleteTestSupport.applyOptions(answers, nonCodeUsagesRecorder, fixture.testRootDisposable)
        val elementArray = elements.toTypedArray()
        runInEdtAndWait {
            if (ignoreConflicts) {
                BaseRefactoringProcessor.ConflictsInTestsException.withIgnoredConflicts<RuntimeException> {
                    SafeDeleteHandler.invoke(fixture.project, elementArray, null, true, null)
                }
            } else {
                SafeDeleteHandler.invoke(fixture.project, elementArray, null, true, null)
            }
        }
    }

    override fun performRefusedSafeDelete(
        fixture: JavaCodeInsightTestFixture,
        elements: List<PsiElement>,
        answers: Map<ModPlanOption<*>, Any>,
        expectedReason: String,
    ) {
        SafeDeleteTestSupport.applyOptions(answers, fixture.testRootDisposable)
        try {
            runInEdtAndWait {
                SafeDeleteHandler.invoke(fixture.project, elements.toTypedArray(), null, true, null)
            }
        } catch (e: BaseRefactoringProcessor.ConflictsInTestsException) {
            throw AssertionError("A refusal is expected, not conflicts: " + e.messages, e)
        } catch (_: RuntimeException) {
            return
        }
        fail<Unit>("The refusal $expectedReason is expected")
    }
}

private fun answersOf(dataFileText: String, knownOptions: List<ModPlanOption<*>>): Map<ModPlanOption<*>, Any> {
    val optionsById = LinkedHashMap<String, ModPlanOption<*>>()
    for (option in knownOptions) {
        optionsById[option.id] = option
    }
    val answers = LinkedHashMap<ModPlanOption<*>, Any>()
    for (rawOption in InTextDirectivesUtils.findListWithPrefixes(dataFileText, "// SAFE_DELETE_OPTIONS:")) {
        val keyAndValue = StringUtil.split(rawOption, "=")
        assertEquals(2, keyAndValue.size, "Bad option $rawOption")
        val id = keyAndValue.first().trim()
        val option = optionsById[id] ?: fail("Bad option " + id + ": the known ones are " + optionsById.keys)
        answers[option] = keyAndValue[1].trim().toBoolean()
    }
    return answers
}

/**
 * Safe deletes the elements of [elementClass] at the carets of the test data file [path] and compares the result with the expected files.
 * The [flow] does the deletion.
 *
 * The elements: each caret of the first file with a target marks an element. Several carets delete their elements in one request. A
 * `*WithJava` test ([withJava]) also opens the file with the same name and the other extension, `.java` or `.kt`.
 *
 * The options: the directive `// SAFE_DELETE_OPTIONS: id=value` gives the answer to the question of an option. The `id` is
 * [ModPlanOption.getId] of an option from [knownOptions], and the `value` is `true` or `false`. Separate
 * more options with commas:
 * ```
 * // SAFE_DELETE_OPTIONS: searchInComments=true, kotlinDeleteSuperDeclarations=true
 * ```
 * An unknown id fails the test. The common options of [com.intellij.refactoring.modplan.safeDelete.ModPlanSafeDeleteOptions] work in
 * the legacy flow and in the ModPlan flows. A search option that the directive does not set is false in all the flows. The answers go to
 * each flow explicitly: [InteractiveSafeDeleteFlow] gives them to the interactive flows through
 * [SafeDeleteTestSupport.applyOptions], and a headless flow puts them into the options of its request.
 *
 * The other directives:
 * - `// IGNORE_CONFLICTS` writes the deletion also with conflicts.
 * - `// REFUSAL: <reason>` expects that the refactoring refuses the deletion with a
 *   [com.intellij.refactoring.modplan.ModPlanAnalysisResult.RefusedReason], such as `NOT_APPLICABLE`.
 * - `// IGNORE_K2` on the last line disables the test.
 *
 * The files next to `<test>.kt`:
 * - `<test>.kt.after` holds the expected text after the deletion. `<test>.kt.fir.after` replaces it if it exists.
 * - `<test>.kt.messages` holds the expected conflicts, sorted, one on each line. Without it, a conflict fails the test.
 * - `<test>.kt.nonCodeUsages` holds the expected non-code usages of a deletion with no conflict. A search option that is
 *   true makes the file necessary, see [SafeDeleteTestSupport.checkNonCodeUsages].
 * - `<test>.txt`, `<test>.xml` and `<test>.properties` go into the project as non-code files.
 *
 * The checks of the result run off the EDT. The [flow] uses the EDT only for the calls that need it.
 */
fun doSafeDeleteTest(
    fixture: JavaCodeInsightTestFixture,
    path: String,
    elementClass: Class<out PsiElement>,
    withJava: Boolean,
    knownOptions: List<ModPlanOption<*>> = emptyList(),
    flow: SafeDeleteFlow = InteractiveSafeDeleteFlow,
) {
    val filePaths = if (withJava) {
        arrayOf(path, if (path.endsWith(".java")) path.replace(".java", ".kt") else path.replace(".kt", ".java"))
    } else {
        arrayOf(path)
    }

    val dataFileText = FileUtil.loadFile(File(path))
    val answers = answersOf(dataFileText, knownOptions)
    val ignoreConflicts = InTextDirectivesUtils.isDirectiveDefined(dataFileText, "// IGNORE_CONFLICTS")
    val expectedRefusal = InTextDirectivesUtils.findStringWithPrefixes(dataFileText, "// REFUSAL:")
    val nonCodeUsagesRecorder = SafeDeleteTestSupport.NonCodeUsageRecorder()

    // A file with the name of the test and the extension of a non-code file holds the non-code usages in such a file.
    val pathWithoutExtension = FileUtil.getNameWithoutExtension(path)
    for (nonCodeExtension in listOf("txt", "xml", "properties")) {
        val nonCodePath = "$pathWithoutExtension.$nonCodeExtension"
        if (File(nonCodePath).exists()) {
            fixture.copyFileToProject(nonCodePath)
        }
    }

    val editors = arrayOfNulls<Editor>(filePaths.size)
    var i = 0
    for (filePath in filePaths) {
        fixture.configureByFile(filePath)
        editors[i++] = fixture.editor
    }

    // Each caret of the first file with a target marks an element; several carets delete their elements in one request.
    val elements = ArrayList<PsiElement>()
    runReadAction {
        for (editor in editors) {
            for (caret in editor!!.caretModel.allCarets) {
                val elementAtCaret = TargetElementUtil.getInstance().findTargetElement(
                    editor, TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED or TargetElementUtil.ELEMENT_NAME_ACCEPTED, caret.offset
                )
                val element = PsiTreeUtil.getParentOfType(elementAtCaret, elementClass, false)
                if (element != null && !elements.contains(element)) {
                    elements.add(element)
                }
            }
            if (!elements.isEmpty()) break
        }
    }

    assertFalse(elements.isEmpty(), "Couldn't find element at caret position")

    IgnoreTests.runTestIfNotDisabledByFileDirective(
        Path.of(path),
        IgnoreTests.DIRECTIVES.IGNORE_K2,
        { emptyList() },
        IgnoreTests.DirectivePosition.LAST_LINE_IN_FILE,
    ) {
        withCustomCompilerOptions(runReadAction { fixture.file.text }, fixture.project, fixture.module) {
            try {
                if (expectedRefusal != null) {
                    flow.performRefusedSafeDelete(fixture, elements, answers, expectedRefusal)
                } else {
                    flow.performSafeDelete(fixture, elements, answers, ignoreConflicts, nonCodeUsagesRecorder)
                }
                if (File("$path.messages").exists()) {
                    throw AssertionError("Expected conflicts are not found.")
                }
                if (!ignoreConflicts) {
                    SafeDeleteTestSupport.checkNonCodeUsages(nonCodeUsagesRecorder, answers, Path.of("$path.nonCodeUsages"))
                }
                for (j in filePaths.indices) {
                    var file = File(filePaths[j] + ".after")
                    val firSpecific = File(filePaths[j] + ".fir.after")
                    if (firSpecific.exists()) {
                        file = firSpecific
                    }
                    assertTrue(file.exists(), "After file is expected to be present")
                    val actualText = runReadAction { editors[j]!!.document.text }
                    val expectedText = FileUtil.loadFile(file)
                    if (!StringUtil.equals(expectedText, actualText)) {
                        //do not create missed files
                        val message = "Text mismatch in file: " + file.name
                        throw FileComparisonFailedError(message, expectedText, actualText, FileUtil.toSystemIndependentName(file.path))
                    }
                }
            } catch (e: BaseRefactoringProcessor.ConflictsInTestsException) {
                val messages = ArrayList(e.messages)
                messages.sort()

                val messageFile = File("$path.messages")
                PlatformTestUtil.assertSameLinesWithFile(messageFile.absolutePath, StringUtil.join(messages, "\n"))
            } catch (e: IOException) {
                throw AssertionError(e)
            }
        }
    }
}
