// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python

import com.intellij.idea.TestFor
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiReference
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.documentation.docstrings.SphinxReferences
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyStringLiteralExpression
import com.jetbrains.python.psi.types.TaintTrackingCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val TQ = "\"\"\""

/**
 * Tests for Sphinx Python-domain cross-references inside docstrings and line comments.
 */
@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Layers.Functional
@TestFor(issues = ["PY-27635"])
class PySphinxReferenceTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture)

  @Test
  fun testResolveClassRole(): Unit = timeoutRunBlocking {
    configure(
      """
      class MyClass:
          pass

      def f():
          $TQ:py:class:`MyClass`$TQ
      """
    )
    assertResolvesTo("MyClass`", PyClass::class.java, "MyClass")
  }

  @Test
  fun testResolveFunctionRole(): Unit = timeoutRunBlocking {
    configure(
      """
      def my_function():
          pass

      def f():
          $TQ:py:func:`my_function`$TQ
      """
    )
    assertResolvesTo("my_function`", PyFunction::class.java, "my_function")
  }

  @Test // junit5-skill
  fun testResolveCacheHitAcrossNewReferenceInstances(): Unit = timeoutRunBlocking {
    configure(
      """
      class MyClass:
          pass

      def f():
          $TQ:py:class:`MyClass`$TQ
      """
    )
    val references = readAction {
      val host = PsiTreeUtil.findChildOfType(py.fixture.file, PyStringLiteralExpression::class.java)!!
      List(2) { SphinxReferences.findReferences(host).single() }
    }
    val outcomes = mutableListOf<TaintTrackingCache.Outcome>()
    val previousProbe = TaintTrackingCache.probe
    try {
      TaintTrackingCache.probe = TaintTrackingCache.Probe { key, outcome ->
        if (key.toString() == "sphinxReferenceResolve") outcomes.add(outcome)
      }
      val resolved = readAction { references.map { it.resolve() } }
      assertInstanceOf(PyClass::class.java, resolved[0])
      assertThat(resolved[1]).isSameAs(resolved[0])
    }
    finally {
      TaintTrackingCache.probe = previousProbe
    }
    assertThat(outcomes).containsExactly(TaintTrackingCache.Outcome.COMPUTATION, TaintTrackingCache.Outcome.HIT)
  }

  @Test
  fun testResolveQualifiedMethodRole(): Unit = timeoutRunBlocking {
    configure(
      """
      class MyClass:
          def my_method(self):
              pass

      def f():
          $TQ:py:meth:`MyClass.my_method`$TQ
      """
    )
    // Each dotted component is its own reference.
    assertResolvesTo("MyClass.my_method`", PyClass::class.java, "MyClass")
    assertResolvesTo("my_method`", PyFunction::class.java, "my_method")
  }

  @Test
  fun testResolveShortRole(): Unit = timeoutRunBlocking {
    configure(
      """
      class MyClass:
          pass

      def f():
          $TQ:class:`MyClass`$TQ
      """
    )
    assertResolvesTo("MyClass`", PyClass::class.java, "MyClass")
  }

  @Test
  fun testResolveTildePrefixedRole(): Unit = timeoutRunBlocking {
    configure(
      """
      class MyClass:
          def my_method(self):
              pass

      def f():
          $TQ:py:meth:`~MyClass.my_method`$TQ
      """
    )
    assertResolvesTo("my_method`", PyFunction::class.java, "my_method")
  }

  @Test
  fun testResolveExplicitTitleRole(): Unit = timeoutRunBlocking {
    configure(
      """
      class MyClass:
          pass

      def f():
          $TQ:py:class:`the class <MyClass>`$TQ
      """
    )
    assertResolvesTo("MyClass>", PyClass::class.java, "MyClass")
  }

  @TestFor(issues = ["PY-92432"])
  @Test
  fun testResolveInVariableDocstring(): Unit = timeoutRunBlocking {
    configure(
      """
      class MyClass:
          pass

      INSTANCE = MyClass()
      $TQ:py:class:`MyClass`$TQ
      """
    )
    assertResolvesTo("MyClass`", PyClass::class.java, "MyClass")
  }

  @TestFor(issues = ["PY-92432"])
  @Test
  fun testResolveInClassAttributeDocstring(): Unit = timeoutRunBlocking {
    configure(
      """
      class MyClass:
          pass

      class Holder:
          instance = MyClass()
          $TQ:py:class:`MyClass`$TQ
      """
    )
    assertResolvesTo("MyClass`", PyClass::class.java, "MyClass")
  }

  @TestFor(issues = ["PY-92432"])
  @Test
  fun testResolveInInstanceAttributeDocstring(): Unit = timeoutRunBlocking {
    configure(
      """
      class MyClass:
          pass

      class Holder:
          def __init__(self):
              self.instance = MyClass()
              $TQ:py:class:`MyClass`$TQ
      """
    )
    assertResolvesTo("MyClass`", PyClass::class.java, "MyClass")
  }

  @TestFor(issues = ["PY-92432"])
  @Test
  fun testStringAfterLocalVariableHasNoReference(): Unit = timeoutRunBlocking {
    configure(
      """
      class MyClass:
          pass

      def f():
          local = MyClass()
          $TQ:py:class:`MyClass`$TQ
      """
    )
    val offset = py.fixture.file.text.lastIndexOf("MyClass`")
    readAction { assertNull(py.fixture.file.findReferenceAt(offset)) }
  }

  @TestFor(issues = ["PY-92432"])
  @Test
  fun testParameterTagInVariableDocstringHasNoReference(): Unit = timeoutRunBlocking {
    configure(
      """
      CALLBACK = print
      $TQ:param code: the exit code$TQ
      """
    )
    val offset = py.fixture.file.text.lastIndexOf("code:")
    readAction { assertNull(py.fixture.file.findReferenceAt(offset)) }
  }

  @Test
  fun testSuppressedRoleHasNoReference(): Unit = timeoutRunBlocking {
    configure(
      """
      class MyClass:
          pass

      def f():
          $TQ:py:class:`!MyClass`$TQ
      """
    )
    val offset = py.fixture.file.text.lastIndexOf("MyClass`")
    readAction { assertNull(py.fixture.file.findReferenceAt(offset)) }
  }

  @Test
  fun testFindUsagesIncludesDocstringRole(): Unit = timeoutRunBlocking {
    configure(
      """
      class MyClass:
          pass

      def f():
          $TQ:py:class:`MyClass`$TQ
      """
    )
    val cls = readAction { (py.fixture.file as PyFile).findTopLevelClass("MyClass")!! }
    val usages = py.fixture.findUsages(cls)
    assertEquals(1, usages.size)
  }

  @Test
  fun testRenameClassUpdatesDocstringRole(): Unit = timeoutRunBlocking {
    configure(
      """
      class MyClass:
          pass

      def f():
          $TQ:py:class:`MyClass`$TQ
      """
    )
    val cls = readAction { (py.fixture.file as PyFile).findTopLevelClass("MyClass")!! }
    withContext(Dispatchers.EDT) { py.fixture.renameElement(cls, "Renamed") }
    assertTrue(py.fixture.file.text.contains(":py:class:`Renamed`"), py.fixture.file.text)
  }

  @Test
  fun testRenameFromDocstringRole(): Unit = timeoutRunBlocking {
    configure(
      """
      def my_function():
          pass

      def f():
          $TQ:py:func:`my_function`$TQ
      """
    )
    val offset = py.fixture.file.text.lastIndexOf("my_function`")
    val element = readAction { py.fixture.file.findReferenceAt(offset)!!.resolve()!! }
    withContext(Dispatchers.EDT) { py.fixture.renameElement(element, "renamed_function") }
    assertTrue(py.fixture.file.text.contains(":py:func:`renamed_function`"), py.fixture.file.text)
    assertTrue(py.fixture.file.text.contains("def renamed_function():"), py.fixture.file.text)
  }

  @Test
  fun testResolveRoleInLineComment(): Unit = timeoutRunBlocking {
    configure(
      """
      class MyClass:
          pass

      # see :py:class:`MyClass`
      x = 1
      """
    )
    assertResolvesTo("MyClass`", PyClass::class.java, "MyClass")
  }

  @Test
  fun testRenameClassUpdatesLineComment(): Unit = timeoutRunBlocking {
    configure(
      """
      class MyClass:
          pass

      # see :py:class:`MyClass`
      x = 1
      """
    )
    val cls = readAction { (py.fixture.file as PyFile).findTopLevelClass("MyClass")!! }
    withContext(Dispatchers.EDT) { py.fixture.renameElement(cls, "Renamed") }
    assertTrue(py.fixture.file.text.contains("# see :py:class:`Renamed`"), py.fixture.file.text)
  }

  @TestFor(issues = ["PY-62267"])
  @Test
  fun testCodeBlockArgumentIsNotAReference(): Unit = timeoutRunBlocking {
    configure(
      """
      def f():
          $TQ
          .. code-block:: python

             1 + 1
          $TQ
      """
    )
    val offset = py.fixture.file.text.lastIndexOf("python")
    readAction { assertNull(py.fixture.file.findReferenceAt(offset)) }
  }

  @Test
  fun testTagRangesCoverMarkersOnly(): Unit = timeoutRunBlocking {
    configure(
      """
      def f():
          $TQ See :py:class:`Connection` and :py:meth:`Connection.close`.

          .. py:function:: connect
          $TQ
      """
    )
    val docstring = readAction { (py.fixture.file as PyFile).findTopLevelFunction("f")!!.docStringExpression!! }
    val text = docstring.text
    val markers = readAction { SphinxReferences.findTagRanges(docstring).map { text.substring(it.startOffset, it.endOffset) } }
    assertThat(markers).containsExactlyInAnyOrder(":py:class:", ":py:meth:", ".. py:function::")
  }

  @TestFor(issues = ["PY-62267"])
  @Test
  fun testRoleInAnInjectedCodeBlockIsNotAReference(): Unit = timeoutRunBlocking {
    configure(
      """
      class MyClass:
          pass

      def f():
          $TQ
          .. code-block:: python

             # uses :py:class:`MyClass`
          $TQ
      """
    )
    val offset = py.fixture.file.text.lastIndexOf("MyClass`")
    readAction { assertNull(py.fixture.file.findReferenceAt(offset)) }
    assertNull(findInjectedReferenceAt(offset))
  }

  @TestFor(issues = ["PY-62267"])
  @Test
  fun testRoleInADocstringOfAnInjectedCodeBlockIsNotAReference(): Unit = timeoutRunBlocking {
    configure(
      """
      class MyClass:
          pass

      def f():
          $TQ
          .. code-block:: python

             def g():
                 '''Uses :py:class:`MyClass`.'''
          $TQ
      """
    )
    val offset = py.fixture.file.text.lastIndexOf("MyClass`")
    readAction { assertNull(py.fixture.file.findReferenceAt(offset)) }
    assertNull(findInjectedReferenceAt(offset))
  }

  @Test
  fun testResolveRoleInTheSecondPartOfAConcatenatedDocstring(): Unit = timeoutRunBlocking {
    configure(
      """
      class MyClass:
          pass

      def f():
          ${TQ}first part $TQ ${TQ}see :py:class:`MyClass`$TQ
      """
    )
    assertResolvesTo("MyClass`", PyClass::class.java, "MyClass")
  }

  @Test
  fun testNonPythonDomainRoleIsNotAReference(): Unit = timeoutRunBlocking {
    configure(
      """
      def f():
          $TQ:ref:`connection-guide` and :doc:`/topics/pooling`$TQ
      """
    )
    readAction {
      assertNull(py.fixture.file.findReferenceAt(py.fixture.file.text.indexOf("connection-guide")))
      assertNull(py.fixture.file.findReferenceAt(py.fixture.file.text.indexOf("topics")))
    }
  }

  /** A module rename carries the file extension, which must not reach the qualified name. */
  @Test
  fun testRenameModuleUpdatesRoleWithoutTheFileExtension(): Unit = timeoutRunBlocking {
    val module = addPyFile(
      "mod.py",
      """
      class Target:
          pass
      """
    )
    configure(
      """
      import mod

      def f():
          $TQ:py:class:`mod.Target`$TQ
      """
    )
    withContext(Dispatchers.EDT) { py.fixture.renameElement(module, "renamed.py") }
    assertTrue(py.fixture.file.text.contains(":py:class:`renamed.Target`"), py.fixture.file.text)
  }

  @Test
  fun testBindToElementRewritesTheWholeTargetPath(): Unit = timeoutRunBlocking {
    addPyFile("pkg/__init__.py", "")
    val module = addPyFile(
      "pkg/mod.py",
      """
      class Target:
          pass
      """
    )
    configure(
      """
      def f():
          $TQ:py:class:`Target`$TQ
      """
    )
    bindReferenceAt("Target`", readAction { module.findTopLevelClass("Target")!! })
    assertTrue(py.fixture.file.text.contains(":py:class:`pkg.mod.Target`"), py.fixture.file.text)
  }

  @Test
  fun testBindToElementUsesTheCanonicalImportPath(): Unit = timeoutRunBlocking {
    addPyFile(
      "pkg/__init__.py",
      """
      from pkg._impl import Target
      """
    )
    val module = addPyFile(
      "pkg/_impl.py",
      """
      class Target:
          pass
      """
    )
    configure(
      """
      def f():
          $TQ:py:class:`Target`$TQ
      """
    )
    bindReferenceAt("Target`", readAction { module.findTopLevelClass("Target")!! })
    assertTrue(py.fixture.file.text.contains(":py:class:`pkg.Target`"), py.fixture.file.text)
  }

  @Test
  fun testBindToElementKeepsTheMemberPathInsideTheCanonicalImportPath(): Unit = timeoutRunBlocking {
    addPyFile(
      "pkg/__init__.py",
      """
      from pkg._impl import Target
      """
    )
    val module = addPyFile(
      "pkg/_impl.py",
      """
      class Target:
          def close(self):
              pass
      """
    )
    configure(
      """
      def f():
          $TQ:py:meth:`close`$TQ
      """
    )
    bindReferenceAt("close`", readAction { module.findTopLevelClass("Target")!!.findMethodByName("close", false, null)!! })
    assertTrue(py.fixture.file.text.contains(":py:meth:`pkg.Target.close`"), py.fixture.file.text)
  }

  @Test
  fun testBindToElementKeepsTheNestedClassPathInsideTheCanonicalImportPath(): Unit = timeoutRunBlocking {
    addPyFile(
      "pkg/__init__.py",
      """
      from pkg._impl import Outer
      """
    )
    val module = addPyFile(
      "pkg/_impl.py",
      """
      class Outer:
          class Inner:
              def close(self):
                  pass
      """
    )
    configure(
      """
      def f():
          $TQ:py:meth:`close`$TQ
      """
    )
    val inner = readAction { module.findTopLevelClass("Outer")!!.findNestedClass("Inner", false)!! }
    bindReferenceAt("close`", readAction { inner.findMethodByName("close", false, null)!! })
    assertTrue(py.fixture.file.text.contains(":py:meth:`pkg.Outer.Inner.close`"), py.fixture.file.text)
  }

  /** A class that a function defines has no import path, so the markup stays as it is. */
  @Test
  fun testBindToElementKeepsTheTargetOfALocalClass(): Unit = timeoutRunBlocking {
    val module = addPyFile(
      "pkg/_impl.py",
      """
      def factory():
          class Local:
              pass
          return Local
      """
    )
    configure(
      """
      def f():
          $TQ:py:class:`Local`$TQ
      """
    )
    val local = readAction { PsiTreeUtil.findChildOfType(module.findTopLevelFunction("factory"), PyClass::class.java)!! }
    bindReferenceAt("Local`", local)
    assertTrue(py.fixture.file.text.contains(":py:class:`Local`"), py.fixture.file.text)
  }

  private fun configure(@org.intellij.lang.annotations.Language("Python") text: String) {
    py.fixture.configureByText("a.py", text.trimIndent())
  }

  private fun addPyFile(path: String, @org.intellij.lang.annotations.Language("Python") text: String): PyFile =
    py.fixture.addFileToProject(path, text.trimIndent()) as PyFile

  /** Binds the reference at the last occurrence of [needle] to [target] in a write command. */
  private suspend fun bindReferenceAt(needle: String, target: PsiElement) {
    val reference = readAction { py.fixture.file.findReferenceAt(py.fixture.file.text.lastIndexOf(needle))!! }
    WriteCommandAction.runWriteCommandAction(py.fixture.project) { reference.bindToElement(target) }
  }

  /** Returns the reference at a host [offset] inside an injected fragment. Fails when no fragment covers the offset. */
  private suspend fun findInjectedReferenceAt(offset: Int): PsiReference? = readAction {
    val injectionManager = InjectedLanguageManager.getInstance(py.fixture.project)
    val leaf = injectionManager.findInjectedElementAt(py.fixture.file, offset)
    assertNotNull(leaf, "No injected fragment at offset $offset")
    val leafHostOffset = injectionManager.injectedToHost(leaf!!, leaf.textRange.startOffset)
    leaf.containingFile.findReferenceAt(leaf.textRange.startOffset + offset - leafHostOffset)
  }

  private suspend fun assertResolvesTo(needle: String, expectedClass: Class<out PsiElement>, expectedName: String): Unit = readAction {
    val offset = py.fixture.file.text.lastIndexOf(needle)
    assertTrue(offset >= 0, "Marker '$needle' not found")
    val reference = py.fixture.file.findReferenceAt(offset)
    assertNotNull(reference, "No reference at '$needle'")
    val resolved = reference!!.resolve()
    assertInstanceOf(expectedClass, resolved)
    assertEquals(expectedName, (resolved as PsiNamedElement).name)
  }
}
