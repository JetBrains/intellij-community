// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.

package org.jetbrains.kotlin.idea.fir.completion.test.handlers

import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.lookup.LookupElementPresentation
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.completion.test.COMPLETION_TEST_DATA_BASE
import org.jetbrains.kotlin.idea.completion.test.handlers.selectLookupItem
import org.jetbrains.kotlin.idea.completion.test.testWithAutoCompleteSetting
import org.jetbrains.kotlin.idea.completion.test.withCompletionExcludedPackages
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.test.util.slashedPath
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * Completes in the `<name>-1.kt` file of a test with the `<name>-2.kt` file and extra files of the test, finishes the lookup
 * with the completion char of the test, and compares the result with the `<name>.kt.after` file.
 * A test with `IGNORE_K2` in the `<name>-1.kt` file must fail.
 */
@TestApplication
class K2CompletionMultiFileHandlerTest {
    private val myFixture: LightJavaCodeInsightTestFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    @BeforeEach
    fun setTestDataPath() {
        myFixture.testDataPath = TEST_DATA_DIRECTORY.slashedPath
    }

    @Test
    fun testAddImportsChainedCompletionClassCompanionFun(): Unit = doTest()

    @Test
    fun testAddImportsChainedCompletionClassCompanionProperty(): Unit = doTest()

    @Test
    fun testAddImportsChainedCompletionExtension(): Unit = doTest()

    @Test
    fun testAddImportsChainedCompletionObjectFunction(): Unit = doTest()

    @Test
    fun testAddImportsChainedCompletionObjectProperty(): Unit = doTest()

    @Test
    fun testExtensionFunctionImport(): Unit = doTest()

    @Test
    fun testExtensionPropertyImport(): Unit = doTest()

    @Test
    fun testImportAlreadyImportedObject(): Unit = doTest()

    @Test
    fun testJetClassCompletionImport(): Unit = doTest()

    @Test
    fun testStaticMethodFromGrandParent(): Unit = doTest('\n', "StaticMethodFromGrandParent-1.java", "StaticMethodFromGrandParent-2.java")

    @Test
    fun testTopLevelFunctionImport(): Unit = doTest()

    @Test
    fun testTopLevelFunctionInQualifiedExpr(): Unit = doTest()

    @Test
    fun testTopLevelPropertyImport(): Unit = doTest()

    @Test
    fun testTopLevelValImportInStringTemplate(): Unit = doTest()

    @Test
    fun testNoParenthesisInImports(): Unit = doTest()

    @Test
    fun testKeywordExtensionFunctionName(): Unit = doTest()

    @Test
    fun testInfixExtensionCallImport(): Unit = doTest()

    @Test
    fun testClassWithClassObject(): Unit = doTest()

    @Test
    fun testGlobalFunctionImportInLambda(): Unit = doTest()

    @Test
    fun testObjectInStringTemplate(): Unit = doTest()

    @Test
    fun testPropertyFunctionConflict(): Unit = doTest { tailText == "(i: Int) (a.b)" }

    @Test
    fun testPropertyFunctionConflict2(): Unit = doTest { tailText == " { Int, Int -> ... } (i: (Int, Int) -> Unit) (a.b)" }

    @Test
    fun testExclCharInsertImport(): Unit = doTest('!')

    @Test
    fun testPropertyKeysWithPrefixEnter(): Unit = doTest('\n', "TestBundle.properties")

    @Test
    fun testPropertyKeysWithPrefixTab(): Unit = doTest('\t', "TestBundle.properties")

    @Test
    fun testFileRefInStringLiteralEnter(): Unit = doTest('\n', "foo.txt", "bar.txt")

    @Test
    fun testFileRefInStringLiteralTab(): Unit = doTest('\t', "foo.txt", "bar.txt")

    @Test
    fun testNotImportedExtension(): Unit = doTest()

    @Test
    fun testNotImportedTypeAlias(): Unit = doTest()

    @Test
    fun testKT12077(): Unit = doTest()

    @Test
    fun testClassInRootPackage(): Unit = doTest()

    @Test
    fun testInImportEscaped(): Unit = doTest { tailText == " (`foo bar`)" }

    @Test
    fun testPackageDirective(): Unit = doTest()

    @Test
    fun testPackageInImportDirective(): Unit = doTest()

    @Test
    fun testJavaEnumCompletionEntry(): Unit = doTest(extraFileNames = arrayOf("JavaEnum.java"))

    @Test
    fun testKTIJ_32792(): Unit = doTest { tailText == " -> " && typeText == "(Int, String)" }

    @Test
    fun testExplicitReceiverCast(): Unit = doTest()

    @Test
    fun testCovariantExtensionFunction(): Unit = doTest()

    @Test
    fun testKDocClassifier(): Unit = doTest { tailText == " (bar)" }

    /**
     * Runs the test with [completionChar], [extraFileNames] and the item that [predicate] selects.
     * This is a temporary solution! This test should be rewritten to be generated!
     */
    private fun doTest(
        completionChar: Char = '\n',
        vararg extraFileNames: String,
        predicate: LookupElementPresentation.() -> Boolean = { true },
    ) {
        val testName = myFixture.getTestName(false)
        val testFileName = "$testName-1.kt"
        val dependencyFileName = "$testName-2.kt"
        IgnoreTests.runTestIfNotDisabledByFileDirective(File(TEST_DATA_DIRECTORY, testFileName).toPath(), IgnoreTests.DIRECTIVES.IGNORE_K2) {
            timeoutRunBlocking(timeout = 1.minutes) {
                withCompletionExcludedPackages {
                    val defaultFiles = listOf(testFileName, dependencyFileName)
                    val filteredFiles = defaultFiles.filter { File(TEST_DATA_DIRECTORY, it).exists() }

                    require(filteredFiles.isNotEmpty()) { "At least one of $defaultFiles should exist!" }

                    myFixture.configureByFiles(*extraFileNames)
                    myFixture.configureByFiles(*filteredFiles.toTypedArray())

                    val fileText = File(TEST_DATA_DIRECTORY, testFileName).readText()
                    // The lookup is a popup that lives on the EDT, so the completion, the selection and the check run in one EDT block.
                    withContext(Dispatchers.EDT) {
                        testWithAutoCompleteSetting(fileText) {
                            val items = myFixture.complete(CompletionType.BASIC, 2)
                            if (items != null) {
                                val item = try {
                                    items.single { element ->
                                        val presentation = LookupElementPresentation.renderElement(element)
                                        predicate(presentation)
                                    }
                                } catch (_: NoSuchElementException) {
                                    error("Multiple items in completion")
                                }

                                selectLookupItem(myFixture, item, completionChar)
                            }

                            myFixture.checkResultByFile("$testName.kt.after")
                        }
                    }
                }
            }
        }
    }

    companion object {
        private val TEST_DATA_DIRECTORY = COMPLETION_TEST_DATA_BASE.resolve("handlers/multifile")
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
