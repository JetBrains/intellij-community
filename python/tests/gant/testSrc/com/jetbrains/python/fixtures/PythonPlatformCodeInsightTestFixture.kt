// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.fixtures

import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import com.jetbrains.python.PythonFileType
import com.jetbrains.python.PythonTestUtil
import com.jetbrains.python.fixture.PythonCommonCodeInsightTestFixture
import com.jetbrains.python.psi.LanguageLevel
import java.io.File

/**
 * The [PythonCommonCodeInsightTestFixture] of the common Python tests over the [PyTestFixture] of one test. A subclass of
 * `PythonCommonTestCase` creates it in `getFixture()` from its `pyTestFixture`.
 *
 * A test runs off the EDT. The adapter runs [type], [finishLookup] and [completeBasicAllCarets] on the EDT, because they
 * change the editor. It reads [caretOffset] in a read action.
 */
class PythonPlatformCodeInsightTestFixture(private val py: PyTestFixture) : PythonCommonCodeInsightTestFixture {
  private val fixture: CodeInsightTestFixture
    get() = py.fixture

  override val project: Project
    get() = py.project
  override val module: Module
    get() = py.module
  override val pythonInterpreter: PythonInterpreter?
    get() = py.getPythonInterpreter()
  override val file: PsiFile?
    get() = fixture.file
  override val testDataRoot: VirtualFile?
    get() = StandardFileSystems.local().refreshAndFindFileByPath(File(PythonTestUtil.getTestDataPath()).absolutePath)
  override val psiManager: PsiManager
    get() = fixture.psiManager
  override val tempDirRoot: VirtualFile
    get() = requireNotNull(fixture.tempDirFixture.getFile("."))
  override val testRootDisposable: Disposable
    get() = py.testRootDisposable
  override val caretOffset: Int
    get() = runReadActionBlocking { fixture.caretOffset }

  override fun setTestDataPath(path: String) {
    fixture.testDataPath = path
  }

  override fun setLanguageLevel(languageLevel: LanguageLevel?) {
    py.setLanguageLevel(languageLevel)
  }

  override fun configureByFile(filePath: String): PsiFile? = fixture.configureByFile(filePath)

  override fun configureByText(fileType: PythonFileType, text: String): PsiFile? = fixture.configureByText(fileType, text)

  override fun configureByText(fileName: String, text: String): PsiFile? = fixture.configureByText(fileName, text)

  override fun copyDirectoryToProject(sourceFilePath: String, targetPath: String): VirtualFile =
    fixture.copyDirectoryToProject(sourceFilePath, targetPath)

  override fun addFileToProject(relativePath: String, fileText: String): PsiFile? = fixture.addFileToProject(relativePath, fileText)

  override fun configureByFiles(vararg filePaths: String): Array<PsiFile> = fixture.configureByFiles(*filePaths)

  override fun configureFromTempProjectFile(filePath: String): PsiFile? = fixture.configureFromTempProjectFile(filePath)

  override fun copyFileToProject(sourceFilePath: String): VirtualFile = fixture.copyFileToProject(sourceFilePath)

  override fun findFileInTempDir(filePath: String): VirtualFile? = fixture.findFileInTempDir(filePath)

  override fun completeBasic(): Array<LookupElement>? = fixture.completeBasic()

  override fun completeBasicAllCarets(charToTypeAfterCompletion: Char?): List<LookupElement> =
    runInEdtAndGet { fixture.completeBasicAllCarets(charToTypeAfterCompletion) }

  override fun complete(completionType: CompletionType): Array<LookupElement>? = fixture.complete(completionType)

  override fun complete(type: CompletionType, invocationCount: Int): Array<LookupElement>? = fixture.complete(type, invocationCount)

  override fun checkResultByFile(expectedFile: String) {
    fixture.checkResultByFile(expectedFile)
  }

  override fun getLookupElementStrings(): List<String>? = fixture.lookupElementStrings

  override fun type(c: Char) {
    runInEdtAndWait { fixture.type(c) }
  }

  override fun type(s: String) {
    runInEdtAndWait { fixture.type(s) }
  }

  override fun checkResult(text: String) {
    fixture.checkResult(text)
  }

  override fun finishLookup(completionChar: Char) {
    runInEdtAndWait { fixture.finishLookup(completionChar) }
  }

  override fun addExcludedRoot(rootPath: String) {
    py.addExcludedRoot(rootPath)
  }

  override fun getLookupElements(): Array<LookupElement>? = fixture.lookupElements

  override fun interpreterFactsChanged() {
    // Resolve reads the roots of the interpreter library, which follows the facts of the interpreter.
    syncPythonInterpreterLibraries()
    IndexingTestUtil.waitUntilIndexesAreReadyInAllOpenedProjects()
  }

  override fun runWithSourceRoots(sourceRoots: List<VirtualFile>, runnable: Runnable) {
    py.runWithSourceRoots(sourceRoots, runnable)
  }
}
