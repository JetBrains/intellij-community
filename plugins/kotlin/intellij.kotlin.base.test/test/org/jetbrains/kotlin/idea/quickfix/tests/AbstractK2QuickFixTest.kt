// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.quickfix.tests

import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.core.script.alwaysVirtualFile
import org.jetbrains.kotlin.idea.core.script.configurations.KotlinScriptService
import org.jetbrains.kotlin.idea.fir.K2DirectiveBasedActionUtils
import org.jetbrains.kotlin.idea.quickfix.KotlinQuickFixTester
import org.jetbrains.kotlin.idea.test.DirectiveBasedActionUtils
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import java.io.File

/**
 * Runs the K2 quick fix tests of [k2QuickFixTester].
 */
abstract class AbstractK2QuickFixTest {
    private val fixture by kotlinLightCodeInsightFixture(
        projectFixture,
        descriptorForMainFile = { KotlinQuickFixTester.quickFixProjectDescriptor(it, K2_QUICK_FIX_DEFAULT_DESCRIPTOR) },
    )

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        val tester = k2QuickFixTester(fixture)
        KotlinTestUtils.runTest({ tester.doTest(it) }, javaClass, testDataFilePath)
    }

    @AfterEach
    fun invalidateK2Caches() {
        runInEdtAndWait { fixture.project.invalidateCaches() }
    }

    companion object {
        // TODO: We added the following list because there are some missing K2 actions. Remove this list when they are ready.
        val ACTIONS_NOT_IMPLEMENTED: List<String> = listOf("Rename reference")
        val ACTIONS_DIFFERENT_FROM_K1: List<String> = listOf("Make 'open'") // This look like a bug. See KTIJ-27687.

        private val projectFixture = kotlinProjectFixture(K2_QUICK_FIX_DEFAULT_DESCRIPTOR)
    }
}

/**
 * The default descriptor of the K2 quick fix tests. The file directives can select another descriptor.
 */
val K2_QUICK_FIX_DEFAULT_DESCRIPTOR: KotlinWithJdkAndRuntimeLightProjectDescriptor
    get() = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()

/**
 * Creates the [KotlinQuickFixTester] of the K2 quick fix tests on [fixture].
 * It reads the `K2_ACTION:` hints, checks the K2 errors and warnings, loads the configuration of a script main file,
 * and prefers a `.k2.kt.after` file to the `.kt.after` file.
 * [configExtra] gets the main file text after the configuration of the main file.
 */
fun k2QuickFixTester(fixture: JavaCodeInsightTestFixture, configExtra: (options: String) -> Unit = {}): KotlinQuickFixTester =
    KotlinQuickFixTester(
        fixture,
        actionPrefix = "K2_ACTION:",
        checkForWarningsBefore = K2DirectiveBasedActionUtils::checkForWarningsBefore,
        checkForErrorsBefore = K2DirectiveBasedActionUtils::checkForErrorsBefore,
        checkForWarningsAfter = K2DirectiveBasedActionUtils::checkForWarningsAfter,
        checkForErrorsAfter = K2DirectiveBasedActionUtils::checkForErrorsAfter,
        checkAvailableActionsAreExpected = { file, mainFile, actions ->
            DirectiveBasedActionUtils.checkAvailableActionsAreExpected(
                file,
                mainFile, actions,
                actionsToExclude = AbstractK2QuickFixTest.ACTIONS_NOT_IMPLEMENTED + AbstractK2QuickFixTest.ACTIONS_DIFFERENT_FROM_K1,
                actionsListDirectives = arrayOf(
                    DirectiveBasedActionUtils.K2_ACTIONS_LIST_DIRECTIVE,
                    DirectiveBasedActionUtils.K1_ACTIONS_LIST_DIRECTIVE
                )
            )
        },
        afterFileName = { beforeFileName -> k2AfterFileName(fixture, beforeFileName) },
        configExtra = configExtra,
        loadScriptConfiguration = { file -> loadK2ScriptConfiguration(fixture, file) },
    )

/**
 * Returns the `.k2.kt.after` file name of [beforeFileName] when the test data directory of [fixture] holds it,
 * or else the `.kt.after` file name.
 */
fun k2AfterFileName(fixture: JavaCodeInsightTestFixture, beforeFileName: String): String {
    val afterFile = File(fixture.testDataPath, beforeFileName.replace(".kt", ".k2.kt.after"))
    return if (afterFile.exists()) {
        afterFile.name
    } else {
        KotlinQuickFixTester.defaultAfterFileName(beforeFileName)
    }
}

private fun loadK2ScriptConfiguration(fixture: JavaCodeInsightTestFixture, file: KtFile) {
    if (!file.isScript()) return

    runWithModalProgressBlocking(fixture.project, "AbstractK2QuickFixTest") {
        KotlinScriptService.getInstance(fixture.project).load(file.alwaysVirtualFile)
    }
}
