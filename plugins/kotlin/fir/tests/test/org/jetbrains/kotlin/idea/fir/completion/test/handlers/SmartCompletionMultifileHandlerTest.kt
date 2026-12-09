// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.completion.test.handlers

import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.lookup.Lookup
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementPresentation
import com.intellij.codeInsight.lookup.LookupEvent
import com.intellij.codeInsight.lookup.LookupFocusDegree
import com.intellij.codeInsight.lookup.impl.LookupImpl
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.JavaLightProjectDescriptors
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.completion.test.COMPLETION_TEST_DATA_BASE
import org.jetbrains.kotlin.idea.completion.test.withCompletionExcludedPackages
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.test.util.slashedPath
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import java.io.File
import kotlin.time.Duration.Companion.minutes

@TestApplication
class SmartCompletionMultifileHandlerTest {
    private val myFixture: LightJavaCodeInsightTestFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    @BeforeEach
    fun setTestDataPath() {
        myFixture.testDataPath = TEST_DATA_DIRECTORY.slashedPath
    }

    @Test
    fun testImportExtensionFunction() {
        doTest()
    }

    @Test
    fun testImportExtensionProperty() {
        doTest()
    }

    @Test
    fun testAnonymousObjectGenericJava() {
        doTest()
    }

    @Test
    fun testImportAnonymousObject() {
        doTest()
    }

    @Test
    fun testNestedSamAdapter() {
        doTest(lookupString = "Nested")
    }

    @Test
    fun testJavaSamDefaultStatic() {
        doTest(lookupString = "Action")
    }

    @Test
    fun testJavaSamInheritedJava() {
        doTest(lookupString = "Sam")
    }

    @Test
    fun testJavaSamObjectMethod() {
        doTest(lookupString = "Action")
    }

    @Test
    fun testJavaSamVararg() {
        doTest(lookupString = "Action")
    }

    private fun doTest(lookupString: String? = null, itemText: String? = null): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        withCompletionExcludedPackages {
            val fileName = myFixture.getTestName(false)

            val fileNames = listOf("$fileName-1.kt", "$fileName-2.kt", "$fileName.java")

            myFixture.configureByFiles(*fileNames.filter { File(TEST_DATA_DIRECTORY, it).exists() }.toTypedArray())

            // The lookup is a popup that lives on the EDT, so the completion and the selection run in one EDT block.
            withContext(Dispatchers.EDT) {
                val items = myFixture.complete(CompletionType.SMART, 1)
                if (items != null) {
                    fun isMatching(lookupElement: LookupElement): Boolean {
                        if (lookupString != null && lookupElement.lookupString != lookupString) return false

                        val presentation = LookupElementPresentation()
                        lookupElement.renderElement(presentation)
                        if (itemText != null && presentation.itemText != itemText) return false

                        return true
                    }

                    val matchedItems = items.filter(::isMatching)
                    when (matchedItems.size) {
                        0 -> fail("No matching items found")
                        1 -> selectItem(items[0], Lookup.NORMAL_SELECT_CHAR)
                        else -> fail("Multiple matching items found")
                    }
                }
            }

            myFixture.checkResultByFile("$fileName.kt.after")
        }
    }

    private fun selectItem(item: LookupElement, completionChar: Char) {
        val lookup = myFixture.lookup as LookupImpl
        if (lookup.currentItem != item) { // do not touch selection if not changed - important for char filter tests
            lookup.currentItem = item
        }
        lookup.lookupFocusDegree = LookupFocusDegree.FOCUSED
        if (LookupEvent.isSpecialCompletionChar(completionChar)) {
            lookup.finishLookup(completionChar)
        } else {
            myFixture.type(completionChar.toString())
        }
    }

    companion object {
        private val TEST_DATA_DIRECTORY = COMPLETION_TEST_DATA_BASE.resolve("handlers/multifile/smart")
        private val DESCRIPTOR = JavaLightProjectDescriptors.JAVA_LATEST
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
