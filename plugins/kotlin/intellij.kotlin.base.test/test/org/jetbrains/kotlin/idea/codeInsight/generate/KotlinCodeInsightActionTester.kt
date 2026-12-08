// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeInsight.generate

import com.intellij.codeInsight.CodeInsightSettings
import com.intellij.codeInsight.actions.CodeInsightAction
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.util.io.FileUtil
import com.intellij.platform.testFramework.core.FileComparisonFailedError
import com.intellij.refactoring.util.CommonRefactoringUtil
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.platforms.forcedTargetPlatform
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.test.ConfigLibraryUtil
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.platform.CommonPlatforms
import org.jetbrains.kotlin.platform.js.JsPlatforms
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms
import org.jetbrains.kotlin.psi.KtFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File

/**
 * Runs a [CodeInsightAction] test on [fixture].
 *
 * The main file of a test holds `<caret>`. The tester also opens the files of the test data directory
 * whose names start with the name of the main file without its extension and end with `.kt` or `.java`.
 * [createAction] gets the text of the main file and creates the action. By default, it reads the `// ACTION_CLASS: ` directive.
 * [performAction] updates the action and performs it when it is enabled. It runs on the EDT.
 *
 * The tester reads these directives of the main file:
 * - `// CONFIGURE_LIBRARY: ` adds a library to the module for the test.
 * - `// PLATFORM: ` sets the target platform of the main file: `JVM`, `JavaScript` or `Common`.
 * - `// NOT_APPLICABLE` expects a disabled action.
 *
 * An enabled action must give the text of the `.k2.after` file, or of the `.after` file when the `.k2.after` file does not exist.
 * When the result differs, [KotlinTestUtils.assertEqualsToFile] compares it again.
 * When the action reports a [CommonRefactoringUtil.RefactoringErrorHintException], the message must be equal to the `.messages` file.
 *
 * The tester runs on a background thread. It runs the action and the result check in one EDT block.
 * Off the EDT, `checkResult` wraps the comparison failure in a `RuntimeException`, and the second comparison does not run.
 */
@TestOnly
class KotlinCodeInsightActionTester(
    private val fixture: JavaCodeInsightTestFixture,
    private val createAction: (fileText: String) -> CodeInsightAction = ::createActionFromDirective,
    private val performAction: (action: AnAction) -> Presentation = ::performAction,
) {
    /**
     * Runs the test of the main file [path].
     */
    fun doTest(path: String) {
        val mainFile = File(path)
        val fileText = FileUtil.loadFile(mainFile, true)

        val conflictFile = File("$path.messages")
        val afterFile = File("$path.k2.after").takeIf { it.exists() } ?: File("$path.after")
        val module = fixture.module

        var mainPsiFile: KtFile? = null

        try {
            runInEdtAndWait { ConfigLibraryUtil.configureLibrariesByDirective(module, fileText) }

            fixture.testDataPath = mainFile.parent
            val fileNameBase = mainFile.nameWithoutExtension + "."
            mainFile.parentFile
                .list { _, name ->
                    name.startsWith(fileNameBase) && name != mainFile.name && (name.endsWith(".kt") || name.endsWith(".java"))
                }
                .forEach {
                    fixture.configureByFile(it)
                }

            fixture.configureByFile(mainFile.name)
            val psiFile = fixture.file as KtFile
            mainPsiFile = psiFile

            val targetPlatformName = InTextDirectivesUtils.findStringWithPrefixes(fileText, "// PLATFORM: ")
            if (targetPlatformName != null) {
                psiFile.forcedTargetPlatform = when (targetPlatformName) {
                    "JVM" -> JvmPlatforms.unspecifiedJvmPlatform
                    "JavaScript" -> JsPlatforms.defaultJsPlatform
                    "Common" -> CommonPlatforms.defaultCommonPlatform
                    else -> error("Unexpected platform name: $targetPlatformName")
                }
            }

            val action = createAction(fileText)
            val isApplicableExpected = !InTextDirectivesUtils.isDirectiveDefined(fileText, "// NOT_APPLICABLE")

            runInEdtAndWait {
                try {
                    val presentation = performAction(action)
                    assertEquals(isApplicableExpected, presentation.isEnabled)

                    assertFalse(conflictFile.exists(), "Conflict file $conflictFile should not exist")

                    if (isApplicableExpected) {
                        assertTrue(afterFile.exists())
                        fixture.checkResult(FileUtil.loadFile(afterFile, true))
                    }
                } catch (_: FileComparisonFailedError) {
                    KotlinTestUtils.assertEqualsToFile(afterFile, fixture.editor)
                } catch (e: CommonRefactoringUtil.RefactoringErrorHintException) {
                    KotlinTestUtils.assertEqualsToFile(conflictFile, e.message!!)
                }
            }
        } finally {
            mainPsiFile?.forcedTargetPlatform = null
            runInEdtAndWait { ConfigLibraryUtil.unconfigureLibrariesByDirective(module, fileText) }
        }
    }

    /**
     * Runs the test of the main file [path] as [doTest] does, with the settings of a "Generate equals() and hashCode()" test.
     *
     * The `// USE_IS_CHECK` directive sets [CodeInsightSettings.USE_INSTANCEOF_ON_EQUALS_PARAMETER] for the test.
     * The compiler directives of the main file configure the module, as [withCustomCompilerOptions] reads them.
     */
    fun doHashCodeAndEqualsTest(path: String) {
        val fileText = FileUtil.loadFile(File(path), true)

        val codeInsightSettings = CodeInsightSettings.getInstance()
        val useInstanceOfOnEqualsParameterOld = codeInsightSettings.USE_INSTANCEOF_ON_EQUALS_PARAMETER

        try {
            codeInsightSettings.USE_INSTANCEOF_ON_EQUALS_PARAMETER = InTextDirectivesUtils.isDirectiveDefined(fileText, "// USE_IS_CHECK")
            withCustomCompilerOptions(fileText, fixture.project, fixture.module) {
                doTest(path)
            }
        } finally {
            codeInsightSettings.USE_INSTANCEOF_ON_EQUALS_PARAMETER = useInstanceOfOnEqualsParameterOld
        }
    }

    companion object {
        /**
         * Creates the action of the class that the `// ACTION_CLASS: ` directive of [fileText] names.
         */
        @JvmStatic
        fun createActionFromDirective(fileText: String): CodeInsightAction {
            val actionClassName = InTextDirectivesUtils.findStringWithPrefixes(fileText, "// ACTION_CLASS: ")
            return Class.forName(actionClassName).getDeclaredConstructor().newInstance() as CodeInsightAction
        }

        /**
         * Updates [action] in a test event and performs it when it is enabled. Call it on the EDT.
         * Returns the presentation of the event.
         */
        @JvmStatic
        fun performAction(action: AnAction): Presentation {
            val e = TestActionEvent.createTestEvent(action)
            ActionUtil.updateAction(action, e)
            if (e.presentation.isEnabled) {
                ActionUtil.performAction(action, e)
            }
            return e.presentation
        }
    }
}
