// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("MultiModuleFindUsagesTestSupport")

package org.jetbrains.kotlin.findUsages

import com.intellij.codeInsight.TargetElementUtil
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.multiplatform.setupMppProjectFromDirStructure
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.KotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.allKotlinFiles
import org.jetbrains.kotlin.psi.KtDeclaration
import org.junit.jupiter.api.Assertions.assertInstanceOf
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * The test data directory of the multi-module find usages tests. Give it to [org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture].
 */
@TestOnly
val MULTI_MODULE_FIND_USAGES_TEST_DATA_DIR: File = IDEA_TEST_DATA_DIR.resolve("multiModuleFindUsages")

/**
 * Runs the multi-module find usages test of the directory [testDirectory] on [fixture].
 *
 * The directory holds a directory for each module, as [setupMppProjectFromDirStructure] reads it.
 * The main file is the only Kotlin file of the project with a `// ` comment. The test finds the usages of the declaration at its caret,
 * and compares them with the `results.txt` file next to the main file. Each usage has the name of its file.
 * With the `IGNORE_K2` directive on the last line of `directives.txt`, the test must fail, see [IgnoreTests.runTestIfNotDisabledByFileDirective].
 *
 * The project setup runs on the EDT. The search runs off the EDT.
 */
@TestOnly
fun runMultiModuleFindUsagesTest(fixture: KotlinMultiModuleTestFixture, testDirectory: File, testType: FindUsageTestType, ignoreLog: Boolean) {
    IgnoreTests.runTestIfNotDisabledByFileDirective(
        testDirectory.toPath().resolve("directives.txt"),
        IgnoreTests.DIRECTIVES.IGNORE_K2,
        directivePosition = IgnoreTests.DirectivePosition.LAST_LINE_IN_FILE
    ) {
        timeoutRunBlocking(timeout = 2.minutes) {
            doMultiModuleFindUsagesTest(fixture, testDirectory, testType, ignoreLog)
        }
    }
}

private suspend fun doMultiModuleFindUsagesTest(
    fixture: KotlinMultiModuleTestFixture,
    testDirectory: File,
    testType: FindUsageTestType,
    ignoreLog: Boolean,
) {
    withContext(Dispatchers.EDT) {
        fixture.setupMppProjectFromDirStructure(testDirectory)
    }

    val project = fixture.project
    val mainFile = readAction { project.allKotlinFiles().single { file -> file.text.contains("// ") } }
    val virtualFile = mainFile.virtualFile!!
    fixture.configureByExistingFile(virtualFile)

    val mainFileText = readAction { mainFile.text }
    val prefix = mainFile.name.substringBefore(".") + "."

    val caretElementClassNames = InTextDirectivesUtils.findLinesWithPrefixesRemoved(mainFileText, "// PSI_ELEMENT: ")

    @Suppress("UNCHECKED_CAST")
    val caretElementClass = Class.forName(caretElementClassNames.single()) as Class<out KtDeclaration>

    val parser = OptionsParser.getParserByPsiElementClass(caretElementClass)

    val rootPath = virtualFile.path.substringBeforeLast("/") + "/"

    val caretElement = readAction {
        TargetElementUtil.findTargetElement(fixture.editor, TargetElementUtil.ELEMENT_NAME_ACCEPTED)
    }
    assertInstanceOf(caretElementClass, caretElement!!)

    val options = readAction { parser?.parse(mainFileText, project) }

    findUsagesAndCheckResults(
        mainFileText,
        prefix,
        rootPath,
        caretElement,
        options,
        project,
        alwaysAppendFileName = true,
        testType = testType,
        ignoreLog = ignoreLog
    )
}
