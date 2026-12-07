// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.refactoring

import com.google.gson.JsonObject
import com.intellij.codeInsight.TargetElementUtil
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileVisitor
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.refactoring.BaseRefactoringProcessor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.caches.PerModulePackageCacheService
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.extractMultipleMarkerOffsets
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.util.prefixIfNot
import java.io.File

/**
 * The refactoring of a multi-file refactoring test. [runRefactoringTest] calls it.
 * A test off the EDT needs an implementation that runs the refactoring handler or processor on the EDT, and the reads in a read action.
 */
interface RefactoringAction {
    fun runRefactoring(rootDir: VirtualFile, mainFile: PsiFile, elementsAtCaret: List<PsiElement>, config: JsonObject)
}

/**
 * Runs the multi-file refactoring test of the JSON configuration file [path], and compares the project with the expected directory.
 *
 * The directory of [path] holds the `before` directory, the `after` directory and the configuration.
 * The test copies the `before` directory to the source root and calls [runRefactoring] with the source root.
 * Then it compares the source root with the `after` directory. [fileFilter] selects the expected files, and [fileNameMapper] gives
 * the name of an expected file in the project.
 * When [isEnabled] returns `false` for the configuration, the test does nothing.
 * The `customCompilerOpts` value of the configuration sets the compiler options for the refactoring.
 *
 * The test first clears the Kotlin package caches, as the roots change at the start of a JUnit 3 light test did.
 * The implicit package prefix of the source root can keep the files of an earlier test.
 *
 * Only the document commits, the saves and the directory comparison run on the EDT here.
 */
fun doMultifileRefactoringTest(
    fixture: JavaCodeInsightTestFixture,
    path: String,
    isEnabled: (JsonObject) -> Boolean,
    fileFilter: (VirtualFile) -> Boolean,
    fileNameMapper: (VirtualFile) -> String,
    runRefactoring: (path: String, config: JsonObject, rootDir: VirtualFile) -> Unit,
) {
    val testFile = File(path)
    val config = loadTestConfiguration(testFile)
    if (!isEnabled(config)) return

    val project = fixture.project
    PerModulePackageCacheService.getInstance(project).onTooComplexChange()
    fixture.testDataPath = testFile.parent
    val beforeVFile = fixture.copyDirectoryToProject("before", "")
    runInEdtAndWait { PsiDocumentManager.getInstance(project).commitAllDocuments() }

    val afterDir = File(testFile.parentFile, "after")
    val afterVFile = StandardFileSystems.local().findFileByPath(afterDir.absolutePath)?.apply {
        refreshRecursively(this)
    } ?: error("`after` directory not found")

    val opts = config["customCompilerOpts"]?.asString?.prefixIfNot("// ") ?: ""
    withCustomCompilerOptions(opts, project, fixture.module) {
        runRefactoring(path, config, beforeVFile)
    }

    runInEdtAndWait {
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        FileDocumentManager.getInstance().saveAllDocuments()
        PlatformTestUtil.assertDirectoriesEqual(afterVFile, beforeVFile, fileFilter, fileNameMapper)
    }
}

/** Loads the children of [file] recursively, and refreshes [file] and its children synchronously. */
internal fun refreshRecursively(file: VirtualFile) {
    VfsUtilCore.visitChildrenRecursively(file, object : VirtualFileVisitor<Void>() {
        override fun visitFile(file: VirtualFile): Boolean {
            file.children
            return true
        }
    })
    file.refresh(false, true)
}

/**
 * Runs [action] on the elements at the carets of the main file, and checks the conflicts.
 *
 * The `mainFile` value of [config] gives the main file in [rootDir]. Without it, the main file is the first of `filesToMove`.
 * The test removes the `<caret>` markers from the main file. Each marker gives an element at the caret.
 * A conflict is expected when the conflict file exists: [alternativeConflicts], `conflicts.k2.txt` or `conflicts.txt` next to [path].
 * After the expected conflicts, [action] runs again with the conflicts ignored.
 *
 * The editor of the main file and the marker removal need the EDT. The reads run in a read action.
 */
fun runRefactoringTest(
    path: String,
    config: JsonObject,
    rootDir: VirtualFile,
    project: Project,
    action: RefactoringAction,
    alternativeConflicts: String? = null
) {
    val mainFilePath = config["mainFile"]?.asString ?: config.getAsJsonArray("filesToMove").first().asString

    val conflictFile = (alternativeConflicts
        ?.let { File(File(path).parentFile, alternativeConflicts) }?.takeIf { it.exists() }
        ?: File(File(path).parentFile, "conflicts.k2.txt").takeIf { it.exists() }
        ?: File(File(path).parentFile, "conflicts.txt")).normalize()

    val mainFile = rootDir.findFileByRelativePath(mainFilePath)!!
    val (mainPsiFile, document) = runReadAction {
        PsiManager.getInstance(project).findFile(mainFile)!! to FileDocumentManager.getInstance().getDocument(mainFile)!!
    }
    val (editor, caretOffsets) = runInEdtAndGet {
        val editor = EditorFactory.getInstance()!!.createEditor(document, project)!!
        editor to document.extractMultipleMarkerOffsets(project)
    }

    val elementsAtCaret = runReadAction {
        caretOffsets.map {
            TargetElementUtil.getInstance().findTargetElement(
                editor,
                TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED or TargetElementUtil.ELEMENT_NAME_ACCEPTED,
                it
            )!!
        }
    }

    try {
        action.runRefactoring(rootDir, mainPsiFile, elementsAtCaret, config)

        assert(!conflictFile.exists()) { "Conflict file $conflictFile should not exist" }
    } catch (e: BaseRefactoringProcessor.ConflictsInTestsException) {
        KotlinTestUtils.assertEqualsToFile(conflictFile, e.messages.sorted().joinToString("\n"))
        runInEdtAndWait { PsiDocumentManager.getInstance(project).commitDocument(document) }

        BaseRefactoringProcessor.ConflictsInTestsException.withIgnoredConflicts<Throwable> {
            // Run refactoring again with ConflictsInTestsException suppressed
            action.runRefactoring(rootDir, mainPsiFile, elementsAtCaret, config)
        }
    } finally {
        runInEdtAndWait { EditorFactory.getInstance()!!.releaseEditor(editor) }
    }
}
