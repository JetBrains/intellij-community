// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runReadAction
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.base.test.configureCodeStyleAndRun
import org.jetbrains.kotlin.idea.core.formatter.KotlinPackageEntry
import org.jetbrains.kotlin.idea.formatter.kotlinCustomSettings
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.idea.util.ClassImportFilter
import org.jetbrains.kotlin.idea.util.application.executeWriteCommand
import org.jetbrains.kotlin.psi.KtFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * The result of the import action of [doImportsTest].
 * [log] is the test log. When it is not `null`, the test compares it with the `<test file>.log` file.
 * [userNotificationInfo] is the text that the action shows to the user. The `// WITH_MESSAGE:` directive gives the expected text.
 */
@TestOnly
class ImportsTestResult(val log: String? = null, val userNotificationInfo: String? = null)

/**
 * Runs the import test of the test file [testPath] on [fixture].
 *
 * The test configures the `.dependency.kt`, `.dependency.java`, `.dependency1.kt` and `.dependency2.kt` files next to the test file,
 * and then the test file. The directives of the test file set the compiler options and the import code style:
 * `// NAME_COUNT_TO_USE_STAR_IMPORT:`, `// NAME_COUNT_TO_USE_STAR_IMPORT_FOR_MEMBERS:`, `// IMPORT_NESTED_CLASSES:`,
 * `// PACKAGE_TO_USE_STAR_IMPORTS:`, `// PACKAGES_TO_USE_STAR_IMPORTS:` and `// CLASS_IMPORT_FILTER_VETO_REGEX:`.
 * Without a directive, the star import counts are [nameCountToUseStarImportDefault] and [nameCountToUseStarImportForMembersDefault].
 *
 * [action] runs on the EDT, in a write command when [runInWriteCommand] is `true`.
 * Then the test compares the file text with the `.after` file, or with the `.k2.after` file when it exists, and checks the stubs.
 * A test file with the `// IGNORE_K2` directive must fail.
 */
@TestOnly
fun doImportsTest(
    fixture: JavaCodeInsightTestFixture,
    testPath: String,
    nameCountToUseStarImportDefault: Int = 1,
    nameCountToUseStarImportForMembersDefault: Int = 3,
    runInWriteCommand: Boolean = true,
    action: (KtFile) -> ImportsTestResult,
) {
    val testFile = File(testPath)
    IgnoreTests.runTestIfNotDisabledByFileDirective(testFile.toPath(), IgnoreTests.DIRECTIVES.IGNORE_K2, ".after") {
        val project = fixture.project
        configureCodeStyleAndRun(project) {
            withCustomCompilerOptions(testFile.readText(), project, fixture.module) {
                val fileName = testFile.name
                val dependencySuffixes = listOf(".dependency.kt", ".dependency.java", ".dependency1.kt", ".dependency2.kt")
                for (suffix in dependencySuffixes) {
                    val dependencyPath = fileName.replace(".kt", suffix)
                    if (File(fixture.testDataPath, dependencyPath).exists()) {
                        fixture.configureByFile(dependencyPath)
                    }
                }

                val file = fixture.configureByFile(fileName) as KtFile
                val fileText = testFile.readText()
                val codeStyleSettings = runReadAction { file.kotlinCustomSettings }
                codeStyleSettings.NAME_COUNT_TO_USE_STAR_IMPORT = InTextDirectivesUtils.getPrefixedInt(
                    fileText,
                    "// NAME_COUNT_TO_USE_STAR_IMPORT:"
                ) ?: nameCountToUseStarImportDefault

                codeStyleSettings.NAME_COUNT_TO_USE_STAR_IMPORT_FOR_MEMBERS = InTextDirectivesUtils.getPrefixedInt(
                    fileText,
                    "// NAME_COUNT_TO_USE_STAR_IMPORT_FOR_MEMBERS:"
                ) ?: nameCountToUseStarImportForMembersDefault

                codeStyleSettings.IMPORT_NESTED_CLASSES = InTextDirectivesUtils.getPrefixedBoolean(
                    fileText,
                    "// IMPORT_NESTED_CLASSES:"
                ) ?: false

                InTextDirectivesUtils.findLinesWithPrefixesRemoved(fileText, "// PACKAGE_TO_USE_STAR_IMPORTS:").forEach {
                    codeStyleSettings.PACKAGES_TO_USE_STAR_IMPORTS.addEntry(KotlinPackageEntry(it.trim(), false))
                }

                InTextDirectivesUtils.findLinesWithPrefixesRemoved(fileText, "// PACKAGES_TO_USE_STAR_IMPORTS:").forEach {
                    codeStyleSettings.PACKAGES_TO_USE_STAR_IMPORTS.addEntry(KotlinPackageEntry(it.trim(), true))
                }

                InTextDirectivesUtils.findLinesWithPrefixesRemoved(fileText, "// CLASS_IMPORT_FILTER_VETO_REGEX:").forEach {
                    val regex = Regex(".*${it.trim()}.*")
                    val filterExtension = ClassImportFilter { classInfo, _ -> !classInfo.fqName.asString().matches(regex) }
                    ClassImportFilter.EP_NAME.point.registerExtension(filterExtension, fixture.testRootDisposable)
                }

                val result = timeoutRunBlocking(timeout = 1.minutes) {
                    withContext(Dispatchers.EDT) {
                        if (runInWriteCommand) {
                            project.executeWriteCommand<ImportsTestResult>("") { action(file) }
                        } else {
                            action(file)
                        }
                    }
                }

                val (actualText, actualDirectiveText) = runReadAction { fixture.file.text to file.text }
                KotlinTestUtils.assertEqualsToFile(findAfterFile(testFile), actualText)
                val log = result.log
                if (log != null) {
                    val logFile = testFile.resolveSibling(testFile.name + ".log")
                    if (log.isNotEmpty()) {
                        KotlinTestUtils.assertEqualsToFile(logFile, log)
                    } else {
                        assertFalse(logFile.exists())
                    }
                }

                val message = InTextDirectivesUtils.findStringWithPrefixes(actualDirectiveText, "// WITH_MESSAGE: ")
                if (message != null) {
                    assertNotNull(result.userNotificationInfo, "No user notification info was provided")
                    assertEquals(message, result.userNotificationInfo)
                }

                // Make sure that PSI is modified
                // correctly and consistently during tests
                runReadAction { PsiTestUtil.checkStubsMatchText(file) }
            }
        }
    }
}

private fun findAfterFile(testPath: File): File {
    val regularAfterFile = testPath.resolveSibling(testPath.name + ".after")

    val k2AfterFileName = IgnoreTests.deriveK2FileName(regularAfterFile.name, IgnoreTests.FileExtension.K2)
    val k2AfterFile = testPath.resolveSibling(k2AfterFileName)

    if (k2AfterFile.exists()) return k2AfterFile

    return regularAfterFile
}
