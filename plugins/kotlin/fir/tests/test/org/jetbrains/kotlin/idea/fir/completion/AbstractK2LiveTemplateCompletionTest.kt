// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.completion

import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.lookup.LookupFocusDegree
import com.intellij.codeInsight.lookup.impl.LookupImpl
import com.intellij.codeInsight.template.impl.TemplateManagerImpl
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.JavaLightProjectDescriptors
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.completion.test.handlers.CompletionHandlerTestBase
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * Completes the `// ELEMENT:` item of the test file, which starts a live template.
 * Then it types the `// TABS:` tabs and the `// ESCAPES:` escapes, and compares the result with the `.after` file.
 */
abstract class AbstractK2LiveTemplateCompletionTest {
    private val myFixture by lightJavaCodeInsightFixture(projectFixture)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ timeoutRunBlocking(timeout = 1.minutes) { doTest(it) } }, javaClass, testDataFilePath)
    }

    private suspend fun doTest(testPath: String) {
        TemplateManagerImpl.setTemplateTesting(myFixture.testRootDisposable)
        val testFile = File(testPath)
        myFixture.testDataPath = testFile.parent
        myFixture.configureByFile(testFile.name)

        val fileText = readAction { myFixture.file.text }

        val lookupString = InTextDirectivesUtils.findStringWithPrefixes(fileText, ELEMENT_PREFIX)
            ?: error("Missing // $ELEMENT_PREFIX directive")
        val itemText = InTextDirectivesUtils.findStringWithPrefixes(fileText, ITEM_TEXT_PREFIX)
        val tailText = InTextDirectivesUtils.findStringWithPrefixes(fileText, TAIL_TEXT_PREFIX)
        val tabCount = InTextDirectivesUtils.getPrefixedInt(fileText, TABS_PREFIX) ?: 0
        val escapeCount = InTextDirectivesUtils.getPrefixedInt(fileText, ESCAPES_DIRECTIVE) ?: 0

        withContext(Dispatchers.EDT) {
            myFixture.complete(CompletionType.BASIC)

            val item = CompletionHandlerTestBase.getExistentLookupElement(myFixture.project, lookupString, itemText, tailText)
            val lookup = myFixture.lookup as? LookupImpl
            if (item != null && lookup != null) {
                lookup.currentItem = item
                lookup.lookupFocusDegree = LookupFocusDegree.FOCUSED
                lookup.finishLookup('\n')
            }

            repeat(tabCount) {
                myFixture.type("\t")
            }
            repeat(escapeCount) {
                myFixture.performEditorAction(IdeActions.ACTION_EDITOR_ESCAPE)
            }
        }

        myFixture.checkResultByFile(testFile.name + ".after", true)
    }

    private companion object {
        const val ELEMENT_PREFIX = "ELEMENT:"
        const val ITEM_TEXT_PREFIX = "ITEM_TEXT:"
        const val TAIL_TEXT_PREFIX = "TAIL_TEXT:"
        const val TABS_PREFIX = "TABS:"
        const val ESCAPES_DIRECTIVE = "ESCAPES:"

        private val projectFixture = lightJavaProjectFixture(JavaLightProjectDescriptors.JAVA_LATEST)
    }
}
