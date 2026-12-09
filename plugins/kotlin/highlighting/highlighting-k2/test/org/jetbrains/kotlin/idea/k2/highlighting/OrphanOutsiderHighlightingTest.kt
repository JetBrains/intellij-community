// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.highlighting

import com.intellij.diff.DiffContentFactory
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.ExpectedHighlightingData
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.artifacts.KotlinJvmLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class OrphanOutsiderHighlightingTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = KotlinJvmLightProjectDescriptor.DEFAULT)

    @Test
    fun testDiff(): Unit = timeoutRunBlocking(1.minutes) {
        // Orphan outsider files are analyzed as out-of-content-root
        // Error/warning highlighting is unavailable

        val documentText = """
            package test
            <symbolName>abstract</symbolName> <symbolName>sealed</symbolName> class <symbolName>Foo</symbolName>
        """.trimIndent()

        val project = myFixture.project
        val diffContentFactory = DiffContentFactory.getInstance()
        val document = diffContentFactory.create(project, documentText, KotlinFileType.INSTANCE).document
        document.setReadOnly(false) // For 'ExpectedHighlightingData'

        val psiFile = readAction { PsiDocumentManager.getInstance(project).getPsiFile(document)!! }
        withContext(Dispatchers.EDT) {
            myFixture.openFileInEditor(psiFile.virtualFile)
            val data = ExpectedHighlightingData(
                myFixture.editor.getDocument(), true, false, false, false)
            data.checkSymbolNames()
            data.init()
            (myFixture as CodeInsightTestFixtureImpl).collectAndCheckHighlighting(data)
        }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(KotlinJvmLightProjectDescriptor.DEFAULT)
    }
}
