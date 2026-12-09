// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("MultiPlatformCompletionTestUtil")

package org.jetbrains.kotlin.idea.completion.test

import com.intellij.codeInsight.completion.CodeCompletionHandlerBase
import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.codeInsight.lookup.impl.LookupImpl
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.impl.source.tree.injected.InjectedLanguageUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.multiplatform.setupMppProjectFromDirStructure
import org.jetbrains.kotlin.idea.test.KotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.extractMarkerOffset
import org.jetbrains.kotlin.idea.test.findFileWithCaret
import org.jetbrains.kotlin.psi.KtFile
import java.io.File

/**
 * Runs the multiplatform completion test of the directory [testDirectory] on [fixture].
 *
 * The directory holds a directory for each module, as [setupMppProjectFromDirStructure] reads it.
 * The test completes at the `<caret>` of the project, and checks the lookup with [testCompletion] for no specified platform.
 * A file with `IGNORE_K2` must fail, see [IgnoreTests.runTestIfNotDisabledByFileDirective].
 *
 * The project setup runs on the EDT. The editor, the completion and the check of its lookup run in one EDT block.
 */
@TestOnly
suspend fun doMultiPlatformCompletionTest(fixture: KotlinMultiModuleTestFixture, testDirectory: File) {
    val project = fixture.project
    withContext(Dispatchers.EDT) {
        fixture.setupMppProjectFromDirStructure(testDirectory)
    }
    val file = readAction { project.findFileWithCaret() as KtFile }
    val virtualFilePath = file.virtualFile!!.toNioPath()

    withContext(Dispatchers.EDT) {
        IgnoreTests.runTestIfNotDisabledByFileDirective(virtualFilePath, IgnoreTests.DIRECTIVES.IGNORE_K2) {
            val doc = PsiDocumentManager.getInstance(project).getDocument(file)!!
            val offset = doc.extractMarkerOffset(project)
            val editor = EditorFactory.getInstance().createEditor(doc, project)!!
            editor.caretModel.moveToOffset(offset)
            try {
                testMultiPlatformCompletion(file, editor)
            } finally {
                EditorFactory.getInstance().releaseEditor(editor)
            }
        }
    }
}

private fun testMultiPlatformCompletion(file: KtFile, editor: Editor) {
    testCompletion(file.text, null, { completionType, invocationCount ->
        CodeCompletionHandlerBase(completionType).invokeCompletion(
            file.project, InjectedLanguageUtil
                .getEditorForInjectedLanguageNoCommit(editor, file), invocationCount
        )

        val lookup = LookupManager.getActiveLookup(editor) as LookupImpl
        lookup.items?.toTypedArray()
    })
}
