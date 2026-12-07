// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.refactoring.introduce

import com.intellij.codeInsight.template.impl.TemplateManagerImpl
import com.intellij.java.refactoring.ExtractMethodInplaceTestUtil
import com.intellij.java.refactoring.ExtractMethodInplaceTestUtil.nextTemplateVariable
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.application.runReadAction
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ui.UIUtil
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.base.test.KotlinTestHelpers
import org.jetbrains.kotlin.idea.refactoring.introduce.extractFunction.AbstractExtractKotlinFunctionHandler
import java.io.File
import kotlin.io.path.Path

/**
 * Extracts a function in place from the selection in the main file [path], and compares the result with the `.after` file.
 * The `IGNORE_K2` directive on the last line of the main file disables the test.
 *
 * The test name is the name of the main file without the extension.
 * When the test name starts with `CustomCodeStyle`, [runWithEditorConfig] runs the test.
 * [handlerFactory] creates the handler. It gets `true` when the test name with a lowercase first letter contains `Local`.
 * The `// CHANGED_NAME:` directive gives the new name of the function.
 * The `// IGNORE_RESULT` directive disables the comparison with the `<name>.kt.after` or `<name>.kt.fir.after` file.
 *
 * The handler call and the template steps run in one EDT block, because the template state continues on the EDT.
 */
fun doInplaceIntroduceFunctionTest(
    fixture: JavaCodeInsightTestFixture,
    path: String,
    runWithEditorConfig: (test: () -> Unit) -> Unit,
    handlerFactory: (allContainersEnabled: Boolean) -> AbstractExtractKotlinFunctionHandler,
) {
    IgnoreTests.runTestIfNotDisabledByFileDirective(
        Path(path),
        IgnoreTests.DIRECTIVES.IGNORE_K2,
        directivePosition = IgnoreTests.DirectivePosition.LAST_LINE_IN_FILE
    ) {
        val testName = File(path).nameWithoutExtension
        val test = { doInplaceIntroduceFunctionTestWithConfiguredStyle(fixture, path, testName, handlerFactory) }
        if (testName.startsWith("CustomCodeStyle")) {
            runWithEditorConfig(test)
        } else {
            test()
        }
    }
}

private fun doInplaceIntroduceFunctionTestWithConfiguredStyle(
    fixture: JavaCodeInsightTestFixture,
    path: String,
    testName: String,
    handlerFactory: (allContainersEnabled: Boolean) -> AbstractExtractKotlinFunctionHandler,
) {
    TemplateManagerImpl.setTemplateTesting(fixture.testRootDisposable)
    val mainFile = File(path)
    fixture.testDataPath = mainFile.parent
    val file = fixture.configureByFile(mainFile.name)

    val fileText = runReadAction { file.text }
    val changedName: String? = InTextDirectivesUtils.findListWithPrefixes(fileText, "// CHANGED_NAME: ").firstOrNull()
    val checkResult: Boolean = !InTextDirectivesUtils.isDirectiveDefined(fileText, "// IGNORE_RESULT")

    val handler = handlerFactory(PlatformTestUtil.lowercaseFirstLetter(testName, true).contains("Local"))

    runInEdtAndWait {
        val editor = fixture.editor
        handler.invoke(fixture.project, editor, fixture.file, null)
        KotlinTestHelpers.registerChooserInterceptor(fixture.testRootDisposable)
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
        val template = TemplateManagerImpl.getTemplateState(editor)
        require(template != null) { "Failed to start refactoring" }

        if (changedName != null) {
            ExtractMethodInplaceTestUtil.renameTemplate(template, changedName)
        }
        nextTemplateVariable(template)
        UIUtil.dispatchAllInvocationEvents()
    }

    if (checkResult) {
        var expectedFile = "$testName.kt.after"
        if (File(mainFile.parent, "$testName.kt.fir.after").exists()) {
            expectedFile = "$testName.kt.fir.after"
        }

        fixture.checkResultByFile(expectedFile)
    }
}
