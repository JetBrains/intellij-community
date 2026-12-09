// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.documentation

import com.intellij.lang.documentation.ide.IdeDocumentationTargetProvider
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.backend.documentation.impl.computeDocumentationBlocking
import com.intellij.platform.testFramework.core.FileComparisonFailedError
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.editor.quickDoc.AbstractQuickDocProviderTest.wrapToFileComparisonFailure
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.configureMultiPlatformModuleStructure
import org.jetbrains.kotlin.idea.test.kotlinLightMultiplatformCodeInsightFixture
import org.junit.jupiter.api.Assertions.assertNotNull
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * Configures the multiplatform test file on the light multiplatform project,
 * and compares the quick documentation at the caret with the `// INFO:` directives of the file.
 */
abstract class AbstractFirQuickDocMultiplatformTest {
    private val myFixture by kotlinLightMultiplatformCodeInsightFixture()

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ timeoutRunBlocking(timeout = 1.minutes) { doTest(it) } }, javaClass, testDataFilePath)
    }

    private fun getDoc(): String? {
        val target = runReadAction {
            IdeDocumentationTargetProvider.getInstance(myFixture.project)
                .documentationTargets(myFixture.editor, myFixture.file, myFixture.editor.caretModel.offset).firstOrNull()
                ?.createPointer()
        } ?: return null
        return computeDocumentationBlocking(target)?.html
    }

    private suspend fun doTest(path: String) {
        withContext(Dispatchers.EDT) {
            val virtualFile = myFixture.configureMultiPlatformModuleStructure(path).mainFile
            require(virtualFile != null)

            myFixture.configureFromExistingVirtualFile(virtualFile)
        }
        val element = readAction { myFixture.file.findElementAt(myFixture.editor.caretModel.offset) }
        assertNotNull(element, "Can't find element at caret in file: $path")
        var info = getDoc()
        if (info != null) {
            info = StringUtil.convertLineSeparators(info)
        }

        val testDataFile = File(path)
        val textData = FileUtil.loadFile(testDataFile, true)
        val directives =
            InTextDirectivesUtils.findLinesWithPrefixesRemoved(textData, false, true, "INFO:")
        if (directives.isEmpty()) {
            throw FileComparisonFailedError(
                "'// INFO:' directive was expected",
                textData,
                "$textData\n\n//INFO: $info",
                testDataFile.absolutePath
            )
        }
        else {
            val expectedInfo = directives.joinToString("\n")
            if (expectedInfo != info) {
                wrapToFileComparisonFailure(info, path, textData)
            }
        }
    }
}
