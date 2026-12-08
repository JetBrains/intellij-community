// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.inspections.tests

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndWait
import kotlinx.coroutines.runBlocking
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.core.script.alwaysVirtualFile
import org.jetbrains.kotlin.idea.core.script.configurations.KotlinScriptService
import org.jetbrains.kotlin.idea.fir.K2DirectiveBasedActionUtils
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import java.io.File

abstract class AbstractK2LocalInspectionTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, defaultDescriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance())

    /**
     * Runs the K2 local inspection test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doK2LocalInspectionTest(fixture, k2LocalInspectionTester(fixture), it) }, javaClass, testDataFilePath)
    }

    @AfterEach
    fun invalidateK2Caches() {
        runInEdtAndWait { fixture.project.invalidateCaches() }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance())
    }
}

/**
 * Creates a [LocalInspectionTester] that checks the K2 errors before and after the fix, and skips the highlighting [passesToIgnore].
 */
internal fun k2LocalInspectionTester(
    fixture: JavaCodeInsightTestFixture,
    passesToIgnore: IntArray = LocalInspectionTester.DEFAULT_PASSES_TO_IGNORE,
): LocalInspectionTester = LocalInspectionTester(
    fixture,
    skipErrorsBeforeCheckDirectives =
        LocalInspectionTester.DEFAULT_SKIP_ERRORS_BEFORE_CHECK_DIRECTIVES + K2DirectiveBasedActionUtils.DISABLE_K2_ERRORS_DIRECTIVE,
    skipErrorsAfterCheckDirectives =
        LocalInspectionTester.DEFAULT_SKIP_ERRORS_AFTER_CHECK_DIRECTIVES + K2DirectiveBasedActionUtils.DISABLE_K2_ERRORS_DIRECTIVE,
    checkForErrorsBefore = K2DirectiveBasedActionUtils::checkForErrorsBefore,
    checkForErrorsAfter = K2DirectiveBasedActionUtils::checkForErrorsAfter,
    passesToIgnore = passesToIgnore,
)

/**
 * Runs the K2 local inspection test of the main file [path] with [tester].
 * The `// HOST_EDITOR` directive makes [fixture] ignore the injections. The fixture loads the script configuration of a script main file first.
 */
internal fun doK2LocalInspectionTest(fixture: JavaCodeInsightTestFixture, tester: LocalInspectionTester, path: String) {
    val mainFile = File(path)

    if (InTextDirectivesUtils.findLinesWithPrefixesRemoved(FileUtil.loadFile(mainFile), "// HOST_EDITOR").isNotEmpty()) {
        fixture.setCaresAboutInjection(false)
    }

    val extraFileNames = LocalInspectionTester.findExtraFilesForTest(mainFile)

    fixture.configureByFiles(*(arrayOf(mainFile.name) + extraFileNames))

    processKotlinScriptIfNeeded(fixture)

    tester.doTest(path)
}

private fun processKotlinScriptIfNeeded(fixture: JavaCodeInsightTestFixture) {
    val file = fixture.file
    if (file !is KtFile || !runReadAction { file.isScript() }) return

    runBlocking {
        KotlinScriptService.getInstance(fixture.project).load(file.alwaysVirtualFile)
    }
}
