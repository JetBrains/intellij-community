// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.move

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.psi.PsiManager
import com.intellij.refactoring.BaseRefactoringProcessor
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.k2.refactoring.move.ui.K2MoveModel
import org.jetbrains.kotlin.idea.k2.refactoring.move.ui.K2MoveTargetModel
import org.jetbrains.kotlin.idea.test.KotlinSingleFileSourceRootProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

@TestApplication
class K2MoveIntoSingleFileSourceRootTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, defaultDescriptor = DESCRIPTOR)

    @AfterEach
    fun resetSourceRootFile() {
        runInEdtAndWait {
            val rootFile = KotlinSingleFileSourceRootProjectDescriptor.sourceRootFile(fixture.module)
            WriteCommandAction.runWriteCommandAction(fixture.project) {
                val documentManager = FileDocumentManager.getInstance()
                val document = documentManager.getDocument(rootFile) ?: error("No document for $rootFile")
                document.setText("")
                documentManager.saveDocument(document)
                rootFile.parent.findChild("a")?.delete(this)
            }
            fixture.project.invalidateCaches()
        }
    }

    @Test
    fun `test declaration moves into the existing file of a single-file source root`() = runInEdtAndWait {
        val rootFile = KotlinSingleFileSourceRootProjectDescriptor.sourceRootFile(fixture.module)
        fixture.saveText(rootFile, "package a.b\n\nclass Target\n")
        val target = PsiManager.getInstance(fixture.project).findFile(rootFile) as KtFile
        val source = fixture.addFileToProject("x/y/Src.kt", "package x.y\n\nclass Moved\n\nclass Baz\n") as KtFile
        val moved = source.declarations.filterIsInstance<KtClass>().single { it.name == "Moved" }

        runMoveProcessor(K2MoveModel.create(arrayOf(moved), target) ?: error("No move model"))

        assertNull(rootFile.parent.findChild("a"))
        assertEquals(listOf("Target", "Moved"), target.declarations.map { it.name })
    }

    @Test
    fun `test declaration moved to another package into the file of a single-file source root reports a conflict`() = runInEdtAndWait {
        val rootFile = KotlinSingleFileSourceRootProjectDescriptor.sourceRootFile(fixture.module)
        fixture.saveText(rootFile, "package a.b\n\nclass Target\n")
        val target = PsiManager.getInstance(fixture.project).findFile(rootFile) as KtFile
        val source = fixture.addFileToProject("x/y/Src.kt", "package x.y\n\nclass Moved\n\nclass Baz\n") as KtFile
        val moved = source.declarations.filterIsInstance<KtClass>().single { it.name == "Moved" }
        val model = K2MoveModel.create(arrayOf(moved), target) ?: error("No move model")
        (model.target as K2MoveTargetModel.File).pkgName = FqName("different")

        val conflicts = assertThrows<BaseRefactoringProcessor.ConflictsInTestsException> { runMoveProcessor(model) }.messages.toList()

        assertEquals(
            listOf(
                "The destination already has the file '${rootFile.name}' with the package 'a.b'. " +
                        "To move the declarations to the package 'different', use another file name."
            ),
            conflicts,
        )
    }

    companion object {
        private val DESCRIPTOR = KotlinSingleFileSourceRootProjectDescriptor
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
