// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.completion.handlers

import com.intellij.codeInsight.completion.CompletionType
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.ex.EditorSettingsExternalizable
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.completion.test.handlers.KotlinCompletionHandlerTester
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import java.io.File
import kotlin.time.Duration.Companion.minutes

@Deprecated("All tests from here to be moved to the generated test")
@TestApplication
@TestRoot("completion/testData")
@TestMetadata("handlers")
class BasicCompletionHandlerTest12 {
    private val fixture: LightJavaCodeInsightTestFixture by kotlinLightCodeInsightFixture(projectFixture)

    private lateinit var fileName: String

    @BeforeEach
    fun setUpFileName(testInfo: TestInfo) {
        fileName = testInfo.testMethod.get().name.removePrefix("test") + ".kt"
    }

    private fun checkResult() {
        fixture.checkResultByFile("$fileName.after")
    }

    private fun doTest() {
        doTest(2, "*", null, null, '\n')
    }

    private fun doTest(time: Int, lookupString: String?, tailText: String?, completionChar: Char) {
        doTest(time, lookupString, null, tailText, completionChar)
    }

    private fun doTest(time: Int, lookupString: String?, itemText: String?, tailText: String?, completionChar: Char): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            val fileText = FileUtil.loadFile(File(fixture.testDataPath, fileName), true)

            fixture.configureByFile(fileName)
            withContext(Dispatchers.EDT) {
                KotlinCompletionHandlerTester(fixture, CompletionType.BASIC).completeAndCheck(
                    fileText,
                    CompletionType.BASIC,
                    time,
                    lookupString,
                    itemText,
                    tailText,
                    completionChar.toString(),
                    "$fileName.after"
                )
            }
        }

    @Test
    fun testClassCompletionImport(): Unit = doTest(2, "SortedSet", null, '\n')

    @Test
    fun testClassCompletionInMiddle(): Unit = doTest(1, "TimeZone", " (java.util)", '\t')

    @Test
    fun testClassCompletionInImport(): Unit = doTest(1, "TimeZone", " (java.util)", '\t')

    // IGNORE_K2
    fun _testClassCompletionInLambda() = doTest(1, "String", " (kotlin)", '\n')

    @Test
    fun testClassCompletionBeforeName(): Unit = doTest(1, "StringBuilder", " (kotlin.text)", '\n')

    @Test
    fun testDoNotInsertImportForAlreadyImported(): Unit = doTest()

    @Test
    fun testDoNotInsertDefaultJsImports(): Unit = doTest()

    @Test
    fun testDoNotInsertImportIfResolvedIntoJavaConstructor(): Unit = doTest()

    @Test
    fun testNonStandardArray(): Unit = doTest(2, "Array", " (java.lang.reflect)", '\n')

    @Test
    fun testNoParamsFunction(): Unit = doTest()

    @Test
    fun testParamsFunction(): Unit = doTest()

    @Test
    fun testNamedParametersCompletion(): Unit = doTest()

    @Test
    fun testNamedParametersAreNotProperlyOrdered(): Unit = doTest()

    @Test
    fun testAddNameToExistingArgument(): Unit = doTest()

    @Test
    fun testBasicCompletionWorksAfterLastAllowedArgument(): Unit = doTest()

    @Test
    fun testNamedParameterBeforeAnotherNamedParameter(): Unit = doTest() // The test checks parsing error

    @Test
    fun testNamedParameterCompletionWithLeadingSpace(): Unit = doTest()

    @Test
    fun testNamedParameterWithExistingComma(): Unit = doTest()

    @Test
    fun testNamedParameterManualRenameCompletion(): Unit = doTest()

    @Test
    fun testNamedParameterCompletionWithTrailingCommaAndSpace(): Unit = doTest()

    @Test
    fun testNamedParametersCompletionOnEqual(): Unit = doTest(0, "paramTest =", "paramTest =", null, '=')

    @Test
    fun testNamedParameterKeywordName(): Unit = doTest(1, "class =", "class =", null, '\n')

    @Test
    fun testInsertJavaClassImport(): Unit = doTest()

    @Test
    fun testInsertVoidJavaMethod(): Unit = doTest()

    @Test
    fun testPropertiesGetter(): Unit = doTest()

    @Test
    fun testExistingSingleBrackets(): Unit = doTest()

    @Test
    fun testExtFunction(): Unit = doTest()

    @Test
    fun testInsertImportOnTab(): Unit = doTest(2, "ArrayList", null, '\t')

    @Test
    fun testInsertFqnForJavaClass(): Unit = doTest(2, "SortedSet", "<E> (java.util)", '\n')

    @Test
    fun testTabInsertAtTheFileEnd(): Unit = doTest(0, "vvvvv", null, '\t')

    @Test
    fun testTabInsertBeforeBraces(): Unit = doTest(0, "vvvvv", null, '\t')

    @Test
    fun testTabInsertBeforeBrackets(): Unit = doTest(0, "vvvvv", null, '\t')

    @Test
    fun testTabInsertBeforeOperator(): Unit = doTest(0, "vvvvv", null, '\t')

    @Test
    fun testTabInsertBeforeParentheses(): Unit = doTest(0, "vvvvv", null, '\t')

    @Test
    fun testTabInsertInsideBraces(): Unit = doTest(1, "vvvvv", null, '\t')

    @Test
    fun testTabInsertInsideBrackets(): Unit = doTest(0, "vvvvv", null, '\t')

    @Test
    fun testTabInsertInsideEmptyParentheses(): Unit = doTest(0, "vvvvv", null, '\t')

    @Test
    fun testTabInsertInsideParentheses(): Unit = doTest(0, "vvvvv", null, '\t')

    @Test
    fun testTabInsertInSimpleName(): Unit = doTest(0, "vvvvv", null, '\t')

    @Test
    fun testTabReplaceIdentifier(): Unit = doTest(1, "sss", null, '\t')
    @Test
    fun testTabReplaceIdentifier2(): Unit = doTest(1, "sss", null, '\t')
    @Test
    fun testTabReplaceThis(): Unit = doTest(1, "sss", null, '\t')
    @Test
    fun testTabReplaceNull(): Unit = doTest(1, "sss", null, '\t')
    @Test
    fun testTabReplaceTrue(): Unit = doTest(1, "sss", null, '\t')
    @Test
    fun testTabReplaceNumber(): Unit = doTest(1, "sss", null, '\t')

    @Test
    fun testSingleBrackets(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        fixture.configureByFile(fileName)
        withContext(Dispatchers.EDT) {
            fixture.type('(')
        }
        checkResult()
    }

    @Test
    fun testInsertFunctionWithBothParentheses(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        fixture.configureByFile(fileName)
        withContext(Dispatchers.EDT) {
            fixture.type("test()")
        }
        checkResult()
    }

    @Test
    fun testObject(): Unit = doTest()

    @Test
    fun testEnumMember(): Unit = doTest(1, "A", null, '\n')
    @Test
    fun testEnumMember1(): Unit = doTest(1, "A", null, '\n')
    @Test
    fun testClassFromClassObject(): Unit = doTest(1, "Some", null, '\n')
    @Test
    fun testClassFromClassObjectInPackage(): Unit = doTest(1, "Some", null, '\n')

    @Test
    fun testParameterType(): Unit = doTest(1, "StringBuilder", " (kotlin.text)", '\n')

    @Test
    fun testLocalClassCompletion(): Unit = doTest(1, "LocalClass", null, '\n')
    @Test
    fun testNestedLocalClassCompletion(): Unit = doTest(1, "Nested", null, '\n')

    // IGNORE_K2
    fun  _testTypeArgOfSuper() = doTest(1, "X", null, '\n')

    @Test
    fun testKeywordClassName(): Unit = doTest(1, "class", null, '\n')
    @Test
    fun testKeywordFunctionName(): Unit = doTest(1, "fun", "fun", "() (test)", '\n')

    @Test
    fun testInfixCall(): Unit = doTest(1, "to", null, null, '\n')
    @Test
    fun testInfixCallOnSpace(): Unit = doTest(1, "to", null, null, ' ')

    @Test
    fun testImportedEnumMember() {
        doTest(1, "AAA", null, null, '\n')
    }

    @Test
    fun testInnerClass() {
        doTest(1, "Inner", null, null, '\n')
    }

    // IGNORE_K2: KTIJ-36105
    fun _testNoParentheses() {
        val settings = EditorSettingsExternalizable.getInstance()
        settings.setInsertParenthesesAutomatically(false)
        try {
            fixture.configureByText("test.kt", "fun myFunction() { myFun<caret> }")
            fixture.completeBasic()
            fixture.checkResult("fun myFunction() { myFunction<caret> }")
        }
        finally {
            settings.setInsertParenthesesAutomatically(true)
        }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
