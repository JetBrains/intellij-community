// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.quickDoc

import com.intellij.openapi.application.runReadAction
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.k2.codeinsight.quickDoc.KotlinInlineDocumentationProvider
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import java.io.File

abstract class AbstractFirRenderingKDocTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(path: String) {
        myFixture.configureByFile(File(path).name)
        val file = myFixture.file

        val kDocProvider = KotlinInlineDocumentationProvider()

        val comments = mutableListOf<String>()
        val expectedRenders = runReadAction {
            kDocProvider.inlineDocumentationItems(file).forEach {
                val rendered = it.renderText()
                if (rendered != null) {
                    comments.add(rendered.replace("\n", ""))
                }
            }

            InTextDirectivesUtils.findLinesWithPrefixesRemoved(file.text, "// RENDER: ")
        }
        assertEquals(expectedRenders, comments)
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}