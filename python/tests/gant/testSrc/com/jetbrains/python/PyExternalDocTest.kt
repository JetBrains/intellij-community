// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python

import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems

import com.intellij.codeInsight.documentation.DocumentationManager
import com.intellij.idea.IJIgnore
import com.intellij.lang.documentation.CompositeDocumentationProvider
import com.intellij.psi.PsiElement
import com.intellij.psi.util.QualifiedName
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.codeInsight.stdlib.PyStdlibDocumentationLinkProvider
import com.jetbrains.python.fixtures.findPythonInterpreterForTests
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.psi.LanguageLevel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test



private fun getDocUrl(element: PsiElement, originalElement: PsiElement): String? {
  val provider = DocumentationManager.getProviderFromElement(element)

  val urls = provider.getUrlFor(element, originalElement)

  assertEquals(1, urls!!.size)
  return urls[0]
}

private fun configureByText(text: String, fixture: CodeInsightTestFixture): Pair<PsiElement?, PsiElement?> {
  fixture.configureByText("doc_url_test.py", text)

  val originalElement = fixture.file.findElementAt(fixture.caretOffset)

  var element: PsiElement?
  val ref = fixture.getReferenceAtCaretPosition()
  if (ref != null) {
    element = ref.resolve()

    if (element == null) {
      element = ref.element
    }
  }
  else {
    element = originalElement
  }
  return Pair(originalElement, element)
}

fun doTestDocumentationUrl(text: String,
                           expectedUrl: String,
                           fixture: CodeInsightTestFixture) {
  val pair = configureByText(text, fixture)

  val originalElement = pair.first
  val element: PsiElement? = pair.second

  assertEquals(expectedUrl, getDocUrl(element!!, originalElement!!))
}

private fun doQuickDocTest(text: String, expectedHtml: String, fixture: CodeInsightTestFixture) {
  val pair = configureByText(text, fixture)

  val originalElement = pair.first
  val element: PsiElement? = pair.second


  val provider = DocumentationManager.getProviderFromElement(element)
  var urls = provider.getUrlFor(element, originalElement)

  urls = listOf(urls!![0].replace("3.7 Mock SDK", "3.7"))

  assertTrue(
    (provider as CompositeDocumentationProvider)
      .fetchExternalDocumentation(fixture.project, element, urls, false)!!.contains(expectedHtml))
}

@Suppress("DEPRECATION") // The link provider takes an SDK.
private fun doUrl(qname: String, expectedUrl: String, fixture: CodeInsightTestFixture) {
  val ind = qname.lastIndexOf(".")
  val moduleName = qname.substring(0, ind)
  val elementName = qname.substring(ind+1)
  val p = PyStdlibDocumentationLinkProvider()
  assertEquals(expectedUrl,
               "${p.webPageName(QualifiedName.fromDottedString(moduleName), checkNotNull(findPythonInterpreterForTests(fixture.module)))}.html#${p.fragmentName(
                 moduleName)}.$elementName")
}

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
@Subsystems.QuickDocumentation
@Layers.Functional
@Disabled("AT-3959")
class PyExternalDocPy3Test {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture)
  private val pythonDocsLibrary = "https://docs.python.org/3.7 Mock SDK/library"

  @Test
  fun testBuiltins() { // PY-9061
    val pythonBuiltinsHelp = "$pythonDocsLibrary/functions.html"
    doTestDocumentationUrl("x = su<caret>m([1, 2, 3,])", "${pythonBuiltinsHelp}#sum", py.fixture)
    doTestDocumentationUrl("f = ope<caret>n())", "${pythonBuiltinsHelp}#open", py.fixture)
  }

  @Test
  fun testUnittestMock() { // PY-29887
    doTestDocumentationUrl("from unittest.mock import Moc<caret>k", "$pythonDocsLibrary/unittest.mock.html#unittest.mock.Mock",
                           py.fixture)
  }

  @Test
  fun testOsPath() { // PY-31223
    doTestDocumentationUrl("import os.path\n" +
                           "print(os.path.is<caret>link)", "https://docs.python.org/3.7 Mock SDK/library/os.path.html#os.path.islink",
                           py.fixture)

    doTestDocumentationUrl("import os\n" +
                           "print(os.path.isfil<caret>e)", "https://docs.python.org/3.7 Mock SDK/library/os.path.html#os.path.isfile",
                           py.fixture)
  }

  @Test
  fun testOsPathQuickDoc() { // PY-31223
    doQuickDocTest("""
import os

print(os.path.islink)
print(os.path.isf<caret>ile)
    """.trimIndent(), """<dt id="os.path.isfile">""".trimIndent(), py.fixture)
  }

  @Test
  fun testNumpyNdarray() {
    py.fixture.copyDirectoryToProject("/inspections/PyNumpyType/numpy", "numpy")

    doTestDocumentationUrl("""import numpy
      a = numpy.multiarray.ndarr<caret>ay()
    """.trimMargin(), "https://docs.scipy.org/doc/numpy/reference/generated/numpy.ndarray.html", py.fixture)
  }

}


@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
@Subsystems.QuickDocumentation
@Layers.Functional
class PyExternalDocPy2Test {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture(LanguageLevel.PYTHON27)
  }

  private val py by pyTestFixture(moduleFixture)
  private val pythonDocsLibrary = "https://docs.python.org/2.7 Mock SDK/library"

  @IJIgnore(issue = "AT-3959")
  @Test
  fun testCPickle() {
    doTestDocumentationUrl("import cPick<caret>le", "$pythonDocsLibrary/pickle.html", py.fixture)
  }

  @IJIgnore(issue = "AT-3959")
  @Test
  fun testCPickleDump() {
    doTestDocumentationUrl("import cPickle\n" +
                           "cPickle.du<caret>mp()", "$pythonDocsLibrary/pickle.html#pickle.dump", py.fixture)

  }

  @Test
  fun testUrls() {
    doUrl("cPickle.dump", "pickle.html#pickle.dump", py.fixture)
    doUrl("pyexpat.ErrorString", "pyexpat.html#xml.parsers.expat.ErrorString", py.fixture)
  }
}