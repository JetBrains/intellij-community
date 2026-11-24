// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("PyResolveTestFixtures")

package com.jetbrains.python.fixtures

import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileFilter
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiPolyVariantReference
import com.intellij.psi.PsiReference
import com.intellij.psi.ResolveResult
import com.intellij.psi.impl.PsiManagerEx
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.runInEdtAndWait
import com.jetbrains.python.PythonFileType
import com.jetbrains.python.PythonTestUtil
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.psi.impl.PyBuiltinCache
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File
import java.util.function.Supplier

/**
 * The resolve test helpers on a [PyTestFixture]: a sub-fixture gives [doResolve], and the checks of this class
 * call it. The static helpers are in the companion.
 */
@TestOnly
abstract class PyResolveTestFixture(fixture: CodeInsightTestFixture, testMethodName: String) : PyTestFixture(fixture, testMethodName) {

  /** The resolve result of the test. */
  abstract fun doResolve(): PsiElement?

  /** Configures the test data file [filePath] without its [MARKER], and returns the reference at the marker. */
  fun configureByFile(filePath: String): PsiReference? {
    val testDataRoot = checkNotNull(StandardFileSystems.local().refreshAndFindFileByPath(File(testDataPath).absolutePath))
    val file = testDataRoot.findFileByRelativePath(filePath)
    assertNotNull(file)
    var fileText = StringUtil.convertLineSeparators(VfsUtilCore.loadText(file!!))
    val offset = fileText.indexOf(MARKER)
    assertTrue(offset >= 0)
    fileText = fileText.substring(0, offset) + fileText.substring(offset + MARKER.length)
    fixture.configureByText(File(filePath).name, fileText)
    // The reference lookup reads the PSI.
    return ReadAction.computeBlocking<PsiReference?, RuntimeException> { fixture.file.findReferenceAt(offset) }
  }

  fun <T : PsiElement> assertResolvesTo(langLevel: LanguageLevel, aClass: Class<T>, name: String): T {
    var result: T? = null
    runWithLanguageLevel(langLevel) { result = assertResolvesTo(aClass, name, null) }
    return result!!
  }

  @JvmOverloads
  fun <T : PsiElement> assertResolvesTo(aClass: Class<T>, name: String, containingFilePath: String? = null): T =
    assertResolveResult(doResolve(), aClass, name, containingFilePath)

  fun assertUnresolved() {
    assertNull(doResolve())
  }

  companion object {
    const val MARKER: String = "<ref>"

    /**
     * Checks that [element] is a [aClass] with the name [name] in the file [containingFilePath].
     *
     * @param containingFilePath the expected file that contains [element], or `null` to skip this check. A value that
     * starts with `/` is a path from the parent of the source root, for example `/src/pkg/mod.py`. Any other value is a
     * file name only.
     */
    @JvmStatic
    @JvmOverloads
    fun <T : PsiElement> assertResolveResult(element: PsiElement?, aClass: Class<T>, name: String?, containingFilePath: String? = null): T =
      // The checks read the PSI and the file index.
      ReadAction.computeBlocking<T, RuntimeException> { doAssertResolveResult(element, aClass, name, containingFilePath) }

    private fun <T : PsiElement> doAssertResolveResult(element: PsiElement?, aClass: Class<T>, name: String?, containingFilePath: String?): T {
      assertInstanceOf(aClass, element)
      assertEquals(name, (element as PsiNamedElement).name)
      if (containingFilePath != null) {
        val virtualFile = element.containingFile.virtualFile
        if (containingFilePath.startsWith("/")) {
          // The path starts at the parent of the source root: a temporary directory on the local file system.
          val sourceRoot = ProjectFileIndex.getInstance(element.project).getSourceRootForFile(virtualFile)
          assertNotNull(sourceRoot, "File is not under a source root: $virtualFile")
          assertEquals(containingFilePath, "/" + VfsUtilCore.getRelativePath(virtualFile, sourceRoot!!.parent))
        }
        else {
          assertEquals(containingFilePath, virtualFile.name)
        }
      }
      return aClass.cast(element)
    }

    @JvmStatic
    @JvmOverloads
    fun findMarkerOffset(psiFile: PsiFile, marker: String = MARKER): Int {
      val document = checkNotNull(ReadAction.computeBlocking<Document?, RuntimeException> {
        PsiDocumentManager.getInstance(psiFile.project).getDocument(psiFile)
      })
      var offset = -1
      for (i in 1 until document.lineCount) {
        val lineStart = document.getLineStartOffset(i)
        val lineEnd = document.getLineEndOffset(i)
        val index = document.charsSequence.subSequence(lineStart, lineEnd).toString().indexOf(marker)
        if (index > 0) {
          offset = document.getLineStartOffset(i - 1) + index
        }
      }
      assertTrue(offset >= 0, "$marker in test file not found")
      return offset
    }

    @JvmStatic
    fun findReferenceByMarker(psiFile: PsiFile): PsiReference {
      val offset = findMarkerOffset(psiFile)
      val ref = ReadAction.computeBlocking<PsiReference?, RuntimeException> { psiFile.findReferenceAt(offset) }
      assertNotNull(ref, "No reference found at <ref> position")
      return ref!!
    }

    @JvmStatic
    fun findReferenceByMarker(psiFile: PsiFile, marker: String): PsiReference {
      val offset = findMarkerOffset(psiFile, marker)
      val ref = ReadAction.computeBlocking<PsiReference?, RuntimeException> { psiFile.findReferenceAt(offset) }
      assertNotNull(ref, "No reference found at $marker position")
      return ref!!
    }

    @JvmStatic
    fun assertIsBuiltin(element: PsiElement?) {
      assertNotNull(element)
      assertTrue(ReadAction.computeBlocking<Boolean, RuntimeException> { PyBuiltinCache.getInstance(element).isBuiltin(element) })
    }
  }
}

/**
 * Creates a [PyMultiFileResolveTestFixture] on the module of [moduleFixture], which comes from [pyTestModuleFixture]. The
 * default [testDataPath] is `resolve/multiFile/` in the Python test data.
 *
 * Declare it as an instance property, so that each test gets its own fixture.
 */
@JvmOverloads
@TestOnly
fun pyMultiFileResolveFixture(
  moduleFixture: TestFixture<Module>,
  testDataPath: String = PythonTestUtil.getTestDataPath() + "/resolve/multiFile/",
): TestFixture<PyMultiFileResolveTestFixture> =
  pyTestFixture("pyMultiFileResolveFixture", moduleFixture, testDataPath, ::PyMultiFileResolveTestFixture)

/**
 * The multi-file resolve test helpers on a [PyTestFixture]. Create it with [pyMultiFileResolveFixture].
 *
 * The resolve copies the test directory of the test to the module, and it resolves the reference at the [MARKER] of the
 * test file. During the resolve, a load of the text of a file that is not a Python file fails the test. A subclass can
 * give another test file with [prepareFile].
 */
@TestOnly
open class PyMultiFileResolveTestFixture(fixture: CodeInsightTestFixture, testMethodName: String) :
  PyResolveTestFixture(fixture, testMethodName) {

  /** The path of the test file in the module. `null` selects `<test name>.py`, `.pyx` or `.pyi`. */
  var testFileName: String? = null

  fun doResolve(psiFile: PsiFile): PsiElement? {
    val ref = findReferenceByMarker(psiFile)
    val psiManager = fixture.psiManager as PsiManagerEx
    psiManager.setAssertOnFileLoadingFilter({ file ->
      val fileType: FileType = file.fileType
      fileType === PythonFileType.INSTANCE
    }, testRootDisposable)
    val result = ReadAction.computeBlocking<PsiElement?, RuntimeException> {
      if (ref is PsiPolyVariantReference) {
        val resolveResults = ref.multiResolve(false)
        if (resolveResults.isEmpty() || !resolveResults[0].isValidResult) null else resolveResults[0].element
      }
      else {
        ref.resolve()
      }
    }
    psiManager.setAssertOnFileLoadingFilter(VirtualFileFilter.NONE, testRootDisposable)
    return result
  }

  /** Copies the test directory of the test to the module. [prepareFile] calls it, and a subclass can change it. */
  open fun prepareTestDirectory() {
    fixture.copyDirectoryToProject(getTestName(true), "")
    // A commit of all documents needs the EDT.
    runInEdtAndWait { PsiDocumentManager.getInstance(project).commitAllDocuments() }
  }

  open fun prepareFile(): PsiFile? {
    prepareTestDirectory()
    var sourceFile: VirtualFile? = null
    for (ext in arrayOf(".py", ".pyx", ".pyi")) {
      val fileName = testFileName ?: (getTestName(false) + ext)
      sourceFile = StandardFileSystems.local().refreshAndFindFileByPath(fixture.tempDirPath + "/" + fileName)
        ?.takeIf { it.path.endsWith(fileName) }
      if (sourceFile != null) {
        break
      }
    }
    assertNotNull(sourceFile, "Could not find test file")
    return ReadAction.computeBlocking<PsiFile?, RuntimeException> { fixture.psiManager.findFile(sourceFile!!) }
  }

  override fun doResolve(): PsiElement? = doResolve(prepareFile()!!)

  fun doMultiResolve(): List<PsiElement?> {
    val psiFile = prepareFile()!!
    val ref = findReferenceByMarker(psiFile)
    return ReadAction.computeBlocking<List<PsiElement?>, RuntimeException> {
      if (ref is PsiPolyVariantReference) ref.multiResolve(false).map(ResolveResult::getElement) else listOf(ref.resolve())
    }
  }
}

/**
 * Creates a [PySingleFileResolveTestFixture] on the module of [moduleFixture], which comes from [pyTestModuleFixture].
 * [resolver] gives the resolve result of the test: the test class keeps it as a private method that reads the fixture,
 * and passes `this::doResolve`.
 *
 * Declare it as an instance property, so that each test gets its own fixture.
 */
@JvmOverloads
@TestOnly
fun pyResolveFixture(
  moduleFixture: TestFixture<Module>,
  resolver: Supplier<PsiElement?>,
  testDataPath: String = PythonTestUtil.getTestDataPath(),
): TestFixture<PySingleFileResolveTestFixture> = pyTestFixture("pyResolveFixture", moduleFixture, testDataPath) { fixture, testMethodName ->
  PySingleFileResolveTestFixture(fixture, testMethodName, resolver)
}

/**
 * The resolve test helpers on a [PyTestFixture], with the resolve of the test class. Create it with
 * [pyResolveFixture].
 */
@TestOnly
class PySingleFileResolveTestFixture internal constructor(
  fixture: CodeInsightTestFixture,
  testMethodName: String,
  private val resolver: Supplier<PsiElement?>,
) : PyResolveTestFixture(fixture, testMethodName) {
  override fun doResolve(): PsiElement? = resolver.get()
}
