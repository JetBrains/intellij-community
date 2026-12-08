// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea

import com.intellij.codeInsight.CodeInsightSettings
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.psi.PsiFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndWait
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.codeInsight.copyPaste.KotlinCopyPasteCoroutineScopeService
import org.jetbrains.kotlin.psi.KtFile
import java.io.File
import kotlin.time.Duration.Companion.seconds

/**
 * Helpers for the copy-paste tests of Kotlin code.
 *
 * Each helper takes the test data directory of the test. The test data path of the fixture must be this directory.
 */
@TestOnly
object KotlinCopyPasteTestUtil {
    private const val DEFAULT_TO_FILE_TEXT = "package to\n\n<caret>"

    /**
     * Adds the file [dependencyFileName] of [testDataDirectory] to the module of [fixture], when the file exists.
     * A `.java` file goes to the directory of its package. Another file opens in the editor.
     * Returns the added file, or `null` when the file does not exist.
     */
    @JvmStatic
    fun configureByDependencyIfExists(fixture: JavaCodeInsightTestFixture, testDataDirectory: File, dependencyFileName: String): PsiFile? {
        val file = File(testDataDirectory, dependencyFileName)
        if (!file.exists()) return null
        return if (dependencyFileName.endsWith(".java")) {
            //allow test framework to put it under right directory
            fixture.addClass(FileUtil.loadFile(file, true)).containingFile
        } else {
            fixture.configureByFile(dependencyFileName)
        }
    }

    /**
     * Opens the paste target [fileName] of [testDataDirectory] in the editor of [fixture].
     * When the file does not exist, the target is an empty file of the `to` package.
     */
    @JvmStatic
    fun configureTargetFile(fixture: JavaCodeInsightTestFixture, testDataDirectory: File, fileName: String): KtFile {
        return if (File(testDataDirectory, fileName).exists()) {
            fixture.configureByFile(fileName) as KtFile
        } else {
            fixture.configureByText(fileName, DEFAULT_TO_FILE_TEXT) as KtFile
        }
    }

    /**
     * Runs [action] with the "Add imports on paste" setting set to "Yes", and restores the setting after it.
     */
    @JvmStatic
    fun <T> withImportsOnPaste(action: () -> T): T {
        val settings = CodeInsightSettings.getInstance()
        val savedImportsOnPasteSetting = settings.ADD_IMPORTS_ON_PASTE
        settings.ADD_IMPORTS_ON_PASTE = CodeInsightSettings.YES
        try {
            return action()
        }
        finally {
            settings.ADD_IMPORTS_ON_PASTE = savedImportsOnPasteSetting
        }
    }

    /**
     * Waits up to 60 seconds for the jobs that a paste into [project] started to restore the references.
     * Then it dispatches the events of the EDT. Call it off the EDT after the paste.
     *
     * Without the wait, a job can outlive the test and fail on the deleted files of the test.
     */
    @JvmStatic
    fun waitForAsyncPasteCompletion(project: Project) {
        val coroutineScope = KotlinCopyPasteCoroutineScopeService.getCoroutineScope(project)
        runBlocking {
            withTimeoutOrNull(60.seconds) {
                coroutineScope.coroutineContext.job.children.toList().joinAll()
            }
        }
        runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }
    }
}
