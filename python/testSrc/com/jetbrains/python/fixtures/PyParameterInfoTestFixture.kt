// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("PyParameterInfoTestFixtures")

package com.jetbrains.python.fixtures

import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.module.Module
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.jetbrains.python.PyParameterInfoHandler
import com.jetbrains.python.PythonTestUtil
import com.jetbrains.python.codeInsight.parameterInfo.PyParameterInfoUtils
import com.jetbrains.python.psi.PyArgumentList
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import java.io.File

/**
 * The marked file helpers on a [PyTestFixture]: a test file has markers, for example `<arg1>`, and the
 * configure methods give the PSI element at each marker.
 */
@TestOnly
open class PyMarkedTestFixture(fixture: CodeInsightTestFixture, testMethodName: String) : PyTestFixture(fixture, testMethodName) {
  /** The file of the last configure call, `myFile` of the base. */
  var file: PsiFile? = null
    private set

  /** Configures the test data file [filePath] without its markers of [markerRegexp], see [configureByFileText]. */
  @JvmOverloads
  fun configureByFile(filePath: String, markerRegexp: String = MARKER): Map<String, PsiElement?> {
    val fullPath = testDataPath + filePath
    val vFile = getVirtualFileByName(fullPath)
    assertNotNull(vFile, "file $fullPath not found")
    val fileText = StringUtil.convertLineSeparators(VfsUtilCore.loadText(vFile!!), "\n")
    return configureByFileText(fileText, vFile.name, markerRegexp)
  }

  /**
   * Configures [fileText] without its markers of [markerRegexp] as the file [fileName], and returns the PSI element at
   * each marker. For a text `foo <ref1>bar() + <ref2>baz`, the result maps `<ref1>` to `bar` and `<ref2>` to `baz`.
   */
  fun configureByFileText(fileText: String, fileName: String, markerRegexp: String): Map<String, PsiElement?> {
    val matcher = Regex(markerRegexp)
    var restIndex = 0
    val offsets = HashMap<String, Int>()
    val text = StringBuilder()
    while (true) {
      val match = matcher.find(fileText, restIndex) ?: break
      text.append(fileText, restIndex, match.range.first)
      offsets[match.value] = text.length
      restIndex = match.range.last + 1
    }
    if (restIndex < fileText.length) text.append(fileText.substring(restIndex))

    val result = HashMap<String, PsiElement?>()
    val newFile = fixture.addFileToProject(fileName, text.toString())
    file = newFile
    fixture.configureFromExistingVirtualFile(newFile.virtualFile)
    // The leaves at the markers: a PSI read.
    ReadAction.runBlocking<RuntimeException> {
      for ((mark, offset) in offsets) {
        result[mark] = newFile.findElementAt(offset)
      }
    }
    return result
  }

  open fun loadTest(): Map<String, PsiElement?> = configureByFile(getTestName(false) + ".py")

  companion object {
    /** A marker: any alphanumeric string in angle brackets. */
    const val MARKER: String = "<[a-zA-Z0-9_]+>"
  }
}

/**
 * Creates a [PyMarkedTestFixture] on the module of [moduleFixture], which comes from [pyTestModuleFixture], with the
 * test data in [testDataPath].
 *
 * Declare it as an instance property, so that each test gets its own fixture.
 */
@JvmOverloads
@TestOnly
fun pyMarkedFixture(
  moduleFixture: TestFixture<Module>,
  testDataPath: String = PythonTestUtil.getTestDataPath(),
): TestFixture<PyMarkedTestFixture> = pyTestFixture("pyMarkedFixture", moduleFixture, testDataPath, ::PyMarkedTestFixture)

/**
 * Creates a [PyParameterInfoTestFixture] on the module of [moduleFixture], which comes from [pyTestModuleFixture], with
 * the test data in [testDataPath].
 *
 * Declare it as an instance property, so that each test gets its own fixture.
 */
@JvmOverloads
@TestOnly
fun pyParameterInfoFixture(
  moduleFixture: TestFixture<Module>,
  testDataPath: String = PythonTestUtil.getTestDataPath(),
): TestFixture<PyParameterInfoTestFixture> =
  pyTestFixture("pyParameterInfoFixture", moduleFixture, testDataPath, ::PyParameterInfoTestFixture)

/**
 * The parameter info helpers on a [PyMarkedTestFixture]: a test file is in `paramInfo/` of the test data,
 * and [feignCtrlP] imitates Ctrl+P at an offset. Create it with [pyParameterInfoFixture].
 */
@TestOnly
class PyParameterInfoTestFixture internal constructor(fixture: CodeInsightTestFixture, testMethodName: String) :
  PyMarkedTestFixture(fixture, testMethodName) {

  override fun loadTest(): Map<String, PsiElement?> = configureByFile("/paramInfo/" + getTestName(false) + ".py")

  fun loadTest(expectedMarks: Int): Map<String, PsiElement?> {
    val marks = loadTest()
    assertEquals(expectedMarks, marks.size, "Test data sanity")
    return marks
  }

  fun loadMultiFileTest(expectedMarks: Int): Map<String, PsiElement?> {
    val relativeDirectory = "/paramInfo/" + getTestName(false)
    val relativeMainFile = "$relativeDirectory/a.py"

    val marks = configureByFile(relativeMainFile)
    assertEquals(marks.size, expectedMarks, "Test data sanity")

    val absoluteDirectory = testDataPath + relativeDirectory
    val absoluteMainFile = testDataPath + relativeMainFile

    File(absoluteDirectory).listFiles()!!
      .filter { it != File(absoluteMainFile) }
      .forEach { fixture.copyFileToProject(it.path, it.name) }

    return marks
  }

  fun feignCtrlP(offset: Int): PyParameterInfoCollector = feignCtrlP(offset, fixture.file, true, fixture.editor)

  fun feignCtrlPWithHintsForHighlightedOnly(offset: Int): PyParameterInfoCollector = feignCtrlP(offset, fixture.file, false, fixture.editor)

  companion object {
    /**
     * Imitates a press of Ctrl+P at [offset], and returns the collected hints.
     */
    @JvmStatic
    fun feignCtrlP(offset: Int, file: PsiFile, showAllHints: Boolean, editor: Editor?): PyParameterInfoCollector {
      val key = Registry.get("python.parameter.info.show.all.hints")
      val oldKeyValue = key.asBoolean()
      try {
        key.setValue(showAllHints)
        val handler = PyParameterInfoHandler()
        val collector = PyParameterInfoCollector(file, offset, editor)
        // The handler reads the PSI of the call, so one read action holds the whole sequence.
        ReadAction.runBlocking<RuntimeException> {
          collector.parameterOwner = handler.findElementForParameterInfo(collector)

          if (collector.parameterOwner != null) {
            handler.updateParameterInfo(collector.parameterOwner as PyArgumentList, collector)

            for (itemToShow in collector.itemsToShow) {
              handler.updateUI(itemToShow as PyParameterInfoUtils.CallInfo, collector)
            }
          }
        }
        return collector
      }
      finally {
        key.setValue(oldKeyValue)
      }
    }

    @JvmStatic
    fun checkParameters(offset: Int, file: PsiFile, text: String, highlighted: Array<String>, editor: Editor?) {
      val collector = feignCtrlP(offset, file, true, editor)
      collector.check(text, highlighted)
    }
  }
}
