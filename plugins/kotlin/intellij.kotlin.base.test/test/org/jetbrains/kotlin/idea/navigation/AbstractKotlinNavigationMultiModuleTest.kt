// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.navigation

import com.intellij.codeInsight.navigation.GotoTargetHandler
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.multiplatform.setupMppProjectFromDirStructure
import org.jetbrains.kotlin.idea.test.KotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.TestMetadataUtil
import org.jetbrains.kotlin.idea.test.extractMarkerOffset
import org.jetbrains.kotlin.idea.test.findFileWithCaret
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.jetbrains.kotlin.idea.test.runSkippingUnsupportedTarget
import org.jetbrains.kotlin.idea.test.util.slashedPath
import java.io.File

/**
 * Runs the navigation tests of a multiplatform project.
 * The test data directory of a test holds a directory for each module. One file holds the caret.
 * The `// K2_REF:` lines of that file give the expected targets. Without them, the `// REF:` lines give them.
 * The tests of a class share one project.
 */
abstract class AbstractKotlinNavigationMultiModuleTest {
    protected val fixture: KotlinMultiModuleTestFixture by kotlinMultiModuleTestFixture(
        projectFixture,
        File(TestMetadataUtil.getTestDataPath(javaClass)).slashedPath,
    )

    /**
     * Finds the targets of the navigation from the caret of [editor] in [file]. It runs on the EDT.
     */
    protected abstract fun doNavigate(editor: Editor, file: PsiFile): GotoTargetHandler.GotoData

    /**
     * Runs the test of the directory [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ path -> runSkippingUnsupportedTarget { doTest(path) } }, javaClass, testDataFilePath)
    }

    private fun doTest(testDataDir: String) {
        val project = fixture.project
        runInEdtAndWait { fixture.setupMppProjectFromDirStructure(File(testDataDir)) }
        val file = ReadAction.computeBlocking<PsiFile, RuntimeException> { project.findFileWithCaret() }

        runInEdtAndWait {
            val doc = PsiDocumentManager.getInstance(project).getDocument(file)!!
            val offset = doc.extractMarkerOffset(project, "<caret>")
            val editor = EditorFactory.getInstance().createEditor(doc, project)
            editor.caretModel.moveToOffset(offset)
            try {
                val gotoData = doNavigate(editor, file)
                val documentText = editor.document.text
                val expectedReferences = if (documentText.contains("// K2_REF:")) {
                    NavigationTestUtils.getExpectedReferences(documentText, "// K2_REF:")
                } else {
                    NavigationTestUtils.getExpectedReferences(documentText, "// REF:")
                }
                NavigationTestUtils.assertGotoDataMatching(editor, gotoData, true, expectedReferences)
            } finally {
                EditorFactory.getInstance().releaseEditor(editor)
            }
        }
    }

    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }
}