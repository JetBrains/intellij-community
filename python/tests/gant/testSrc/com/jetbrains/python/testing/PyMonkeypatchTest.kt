// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.testing

import com.intellij.idea.TestFor
import com.intellij.openapi.application.readAction
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PythonTestUtil
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.inspections.unresolvedReference.PyUnresolvedReferencesInspection
import com.jetbrains.python.psi.PyCallExpression
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyExpressionStatement
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyStringLiteralExpression
import com.jetbrains.python.testing.pyMock.PyMockPatchTargetReferenceSet
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Tests for `monkeypatch.setattr` / `monkeypatch.delattr` IDE support:
 * navigation, completion, and reference resolution.
 */
@TestApplication
@TestFor(issues = ["PY-78622"])
@Subsystems.TestRunner
@Components.Unittest
@Layers.Functional
class PyMonkeypatchTest {
  private val py by pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + TEST_DATA_SUBDIR)

  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
    const val TEST_DATA_SUBDIR = "/testing/pyMonkeypatch"
  }

  @BeforeEach
  fun setUp() {
    TestRunnerService.getInstance(py.fixture.module).selectedFactory =
      PythonTestConfigurationType.getInstance().pyTestFactory
    py.fixture.copyDirectoryToProject("", "")
  }

  // --- Completion ---

  @Test
  fun testCompletionFirstSegment(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_completion_first_segment.py")
    py.fixture.completeBasic()
    val variants = py.fixture.lookupElementStrings
    assertNotNull(variants, "Completion should provide variants")
    assertTrue(variants!!.contains("example_module"), "Should suggest example_module")
  }

  @Test
  fun testCompletionSecondSegment(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_completion_second_segment.py")
    py.fixture.completeBasic()
    val variants = py.fixture.lookupElementStrings
    assertNotNull(variants, "Completion should provide variants")
    assertTrue(variants!!.contains("MyClass"), "Should suggest MyClass")
    assertTrue(variants.contains("top_level_function"), "Should suggest top_level_function")
  }

  // --- Dotted string form: monkeypatch.setattr("module.Class.attr", value) ---

  @Test
  fun testDottedNavigationToPackageResolvesToInit(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_package_navigation.py")
    val file = py.fixture.file as PyFile
    val func = readAction { file.findTopLevelFunction("test_setattr_through_package")!! }
    val strArg = findFirstStringArg(func)
    assertNotNull(strArg, "Expected string literal")

    // "example_package.submodule.SubClass.sub_method" has 4 segments
    val refs = readAction { PyMockPatchTargetReferenceSet(strArg!!, false).createReferences() }
    assertEquals(4, refs.size)

    // First segment (package) should resolve to __init__.py, not the directory
    val packageResolved = readAction { refs[0].resolve() }
    assertNotNull(packageResolved, "example_package should resolve")
    assertInstanceOf(PyFile::class.java, packageResolved)
    assertEquals("__init__.py", (packageResolved as PyFile).name)

    // Second segment (submodule) should resolve to the .py file
    val submoduleResolved = readAction { refs[1].resolve() }
    assertNotNull(submoduleResolved, "submodule should resolve")
    assertInstanceOf(PyFile::class.java, submoduleResolved)
    assertEquals("submodule.py", (submoduleResolved as PyFile).name)

    // Last segment should resolve to the method
    val methodResolved = readAction { refs[3].resolve() }
    assertNotNull(methodResolved, "sub_method should resolve")
    assertInstanceOf(PyFunction::class.java, methodResolved)
    assertEquals("sub_method", (methodResolved as PyFunction).name)
  }

  @Test
  fun testDottedNavigationToClass(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_setattr.py")
    val file = py.fixture.file as PyFile
    val func = readAction { file.findTopLevelFunction("test_setattr_dotted_class")!! }
    val strArg = findFirstStringArg(func)
    assertNotNull(strArg, "Expected string literal")

    val refs = readAction { PyMockPatchTargetReferenceSet(strArg!!, false).createReferences() }
    assertEquals(2, refs.size, "example_module.MyClass should produce 2 references")
    val resolved = readAction { refs[1].resolve() }
    assertNotNull(resolved, "MyClass should resolve")
    assertInstanceOf(PyClass::class.java, resolved)
    assertEquals("MyClass", (resolved as PyClass).name)
  }

  @Test
  fun testDottedNavigationToMethod(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_setattr.py")
    val file = py.fixture.file as PyFile
    val func = readAction { file.findTopLevelFunction("test_setattr_dotted_method")!! }
    val strArg = findFirstStringArg(func)
    assertNotNull(strArg, "Expected string literal")

    val refs = readAction { PyMockPatchTargetReferenceSet(strArg!!, false).createReferences() }
    assertEquals(3, refs.size)
    val resolved = readAction { refs[2].resolve() }
    assertNotNull(resolved, "my_method should resolve")
    assertInstanceOf(PyFunction::class.java, resolved)
    assertEquals("my_method", (resolved as PyFunction).name)
  }

  @Test
  fun testDottedNavigationToFunction(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_setattr.py")
    val file = py.fixture.file as PyFile
    val func = readAction { file.findTopLevelFunction("test_setattr_dotted_function")!! }
    val strArg = findFirstStringArg(func)
    assertNotNull(strArg, "Expected string literal")

    val refs = readAction { PyMockPatchTargetReferenceSet(strArg!!, false).createReferences() }
    assertEquals(2, refs.size)
    val resolved = readAction { refs[1].resolve() }
    assertNotNull(resolved, "top_level_function should resolve")
    assertInstanceOf(PyFunction::class.java, resolved)
  }

  @Test
  fun testDottedUnresolvedIsHard(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_setattr.py")
    val file = py.fixture.file as PyFile
    val func = readAction { file.findTopLevelFunction("test_setattr_dotted_unresolved")!! }
    val strArg = findFirstStringArg(func)
    assertNotNull(strArg, "Expected string literal")

    val refs = readAction { PyMockPatchTargetReferenceSet(strArg!!, false).createReferences() }
    val lastRef = refs.last()
    assertFalse(readAction { lastRef.isSoft }, "Reference should be hard")
    readAction { assertNull(lastRef.resolve(), "DoesNotExist should not resolve") }
  }

  // --- Object + attribute form: monkeypatch.setattr(obj, "attr", value) ---

  @Test
  fun testObjectFormNavigationToMethod(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_setattr.py")
    val file = py.fixture.file as PyFile
    val func = readAction { file.findTopLevelFunction("test_setattr_object_method")!! }
    val strArg = findSecondStringArg(func)
    assertNotNull(strArg, "Expected string literal as second arg")

    val refs = readAction { strArg!!.references }
    assertTrue(refs.isNotEmpty(), "Should have references")
    val resolved = readAction { refs.last().resolve() }
    assertNotNull(resolved, "my_method should resolve")
    assertInstanceOf(PyFunction::class.java, resolved)
    assertEquals("my_method", (resolved as PyFunction).name)
  }

  @Test
  fun testObjectFormNavigationToAttr(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_setattr.py")
    val file = py.fixture.file as PyFile
    val func = readAction { file.findTopLevelFunction("test_setattr_object_attr")!! }
    val strArg = findSecondStringArg(func)
    assertNotNull(strArg, "Expected string literal as second arg")

    val refs = readAction { strArg!!.references }
    assertTrue(refs.isNotEmpty(), "Should have references")
    val resolved = readAction { refs.last().resolve() }
    assertNotNull(resolved, "class_attr should resolve")
  }

  @Test
  fun testObjectFormUnresolved(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_setattr.py")
    val file = py.fixture.file as PyFile
    val func = readAction { file.findTopLevelFunction("test_setattr_object_unresolved")!! }
    val strArg = findSecondStringArg(func)
    assertNotNull(strArg, "Expected string literal as second arg")

    val refs = readAction { strArg!!.references }
    assertTrue(refs.isNotEmpty(), "Should have references")
    readAction { assertNull(refs.last().resolve(), "does_not_exist should not resolve") }
  }

  @Test
  fun testObjectFormModuleTarget(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_setattr.py")
    val file = py.fixture.file as PyFile
    val func = readAction { file.findTopLevelFunction("test_setattr_module_function")!! }
    val strArg = findSecondStringArg(func)
    assertNotNull(strArg, "Expected string literal as second arg")

    val refs = readAction { strArg!!.references }
    assertTrue(refs.isNotEmpty(), "Should have references")
    val resolved = readAction { refs.last().resolve() }
    assertNotNull(resolved, "top_level_function should resolve on module")
    assertInstanceOf(PyFunction::class.java, resolved)
  }

  // --- delattr ---

  @Test
  fun testDelattrDottedForm(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_setattr.py")
    val file = py.fixture.file as PyFile
    val func = readAction { file.findTopLevelFunction("test_delattr_dotted")!! }
    val strArg = findFirstStringArg(func)
    assertNotNull(strArg, "Expected string literal")

    val refs = readAction { PyMockPatchTargetReferenceSet(strArg!!, false).createReferences() }
    assertEquals(3, refs.size)
    readAction { assertNotNull(refs[2].resolve(), "class_attr should resolve") }
  }

  @Test
  fun testDelattrObjectForm(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_setattr.py")
    val file = py.fixture.file as PyFile
    val func = readAction { file.findTopLevelFunction("test_delattr_object")!! }
    val strArg = findSecondStringArg(func)
    assertNotNull(strArg, "Expected string literal as second arg")

    val refs = readAction { strArg!!.references }
    assertTrue(refs.isNotEmpty(), "Should have references")
    readAction { assertNotNull(refs.last().resolve(), "class_attr should resolve") }
  }

  // --- Non-test function should not get references ---

  @Test
  fun testNonTestFunctionNoReferences(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_non_test_function.py")
    val file = py.fixture.file as PyFile
    val nonTestFunc = readAction { file.findTopLevelFunction("bar")!! }
    val strArg = findFirstStringArg(nonTestFunc)
    assertNotNull(strArg, "Expected string literal")

    // "example_module.MyClass" in a non-test function should NOT get monkeypatch references
    val refs = readAction { strArg!!.references.filter { it.javaClass.name.contains("Monkeypatch") || it.javaClass.name.contains("Mock") } }
    assertTrue(refs.isEmpty(), "Non-test function should not get monkeypatch references")
  }

  @Test
  fun testNonTestFunctionObjectFormNoReferences(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_non_test_function.py")
    val file = py.fixture.file as PyFile
    val nonTestFunc = readAction { file.findTopLevelFunction("bar")!! }
    // Find the second call: monkeypatch.setattr(MyClass, "my_method", ...)
    val calls = readAction {
      nonTestFunc.statementList.statements
        .filterIsInstance<com.jetbrains.python.psi.PyExpressionStatement>()
        .mapNotNull { it.expression as? PyCallExpression }
    }
    val strArg = calls.getOrNull(1)?.argumentList?.arguments?.getOrNull(1) as? PyStringLiteralExpression
    assertNotNull(strArg, "Expected string literal in second call")

    val refs = readAction { strArg!!.references.filter { it.javaClass.name.contains("Monkeypatch") || it.javaClass.name.contains("Mock") } }
    assertTrue(refs.isEmpty(), "Non-test function should not get monkeypatch references")
  }

  @Test
  fun testTestFunctionStillGetsReferences(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_non_test_function.py")
    val file = py.fixture.file as PyFile
    val testFunc = readAction { file.findTopLevelFunction("test_foo")!! }
    val strArg = findFirstStringArg(testFunc)
    assertNotNull(strArg, "Expected string literal")

    val refs = readAction { PyMockPatchTargetReferenceSet(strArg!!, false).createReferences() }
    assertTrue(refs.isNotEmpty(), "Test function should still get references")
  }

  // --- f-string arguments ---

  @TestFor(issues = ["PY-91732"])
  @Test
  fun `test f-string with a placeholder is not reported as unresolved`(): Unit = timeoutRunBlocking {
    py.fixture.configureByText("test_fstring.py", """
      from example_module import MyClass

      _MODULE = "example_module"
      _NAME = "my_method"

      def test_foo(monkeypatch):
          monkeypatch.setattr(f"{_MODULE}.DoesNotExist", lambda: None)
          monkeypatch.setattr(MyClass, f"{_NAME}_does_not_exist", lambda self: None)
          monkeypatch.setattr("example_module.<error descr="Unresolved reference 'DoesNotExist'">DoesNotExist</error>", lambda: None)
    """.trimIndent())
    py.fixture.enableInspections(PyUnresolvedReferencesInspection::class.java)
    py.fixture.checkHighlighting(true, false, false)
  }

  // --- Targets whose type the code analysis context cannot infer ---

  @TestFor(issues = ["PY-91081"])
  @Test
  fun `test attribute of an instance attribute inferred in another file is not reported`(): Unit = timeoutRunBlocking {
    addClientModule()
    py.fixture.configureByText("test_client.py", """
      from bla._client import Client, Reqs

      def test_foo(monkeypatch):
          client = Client()
          monkeypatch.setattr(client.reqs, "not_exists", lambda: None)
          monkeypatch.setattr(Reqs(), "<error descr="Unresolved reference 'does_not_exist'">does_not_exist</error>", lambda: None)
    """.trimIndent())
    py.fixture.enableInspections(PyUnresolvedReferencesInspection::class.java)
    // The highlighting must not read the source of the other module
    (py.fixture as CodeInsightTestFixtureImpl).setVirtualFileFilter { it.name == "_client.py" }
    py.fixture.checkHighlighting(true, false, false)
  }

  @TestFor(issues = ["PY-91081"])
  @Test
  fun `test completion lists the attributes of an instance attribute inferred in another file`(): Unit = timeoutRunBlocking {
    addClientModule()
    py.fixture.configureByText("test_client.py", """
      from bla._client import Client

      def test_foo(monkeypatch):
          client = Client()
          monkeypatch.setattr(client.reqs, "<caret>", lambda: None)
    """.trimIndent())
    py.fixture.completeBasic()
    assertThat(py.fixture.lookupElementStrings.orEmpty()).contains("not_exists", "other")
  }

  @TestFor(issues = ["PY-91081"])
  @Test
  fun `test attribute of an instance attribute inferred in another file resolves`(): Unit = timeoutRunBlocking {
    addClientModule()
    py.fixture.configureByText("test_client.py", """
      from bla._client import Client

      def test_foo(monkeypatch):
          client = Client()
          monkeypatch.setattr(client.reqs, "not_exists", lambda: None)
    """.trimIndent())
    val func = readAction { (py.fixture.file as PyFile).findTopLevelFunction("test_foo")!! }
    val call = readAction { func.statementList.statements.last() as PyExpressionStatement }
    val strArg = (call.expression as PyCallExpression).arguments[1] as PyStringLiteralExpression
    val resolved = readAction { strArg.references.last().resolve() }
    assertInstanceOf(PyFunction::class.java, resolved)
    readAction { assertEquals("Reqs", (resolved as PyFunction).containingClass?.name) }
  }

  @TestFor(issues = ["PY-90524"])
  @Test
  fun `test only a target that can stand for any class skips the check of the attribute`(): Unit = timeoutRunBlocking {
    py.fixture.configureByText("test_any.py", """
      from typing import Any

      def test_any(monkeypatch, a: Any):
          monkeypatch.setattr(a, "abc", None)

      def test_object(monkeypatch, o: object):
          monkeypatch.setattr(o, "abc", None)

      def test_class_of_any(monkeypatch, c: type[Any], t: type):
          monkeypatch.setattr(c, "abc", None)
          monkeypatch.setattr(t, "abc", None)

      def test_no_annotation(monkeypatch, p):
          monkeypatch.setattr(p, "abc", None)

      def test_class_of_int(monkeypatch, c: type[int]):
          monkeypatch.setattr(c, "<error descr="Unresolved reference 'abc'">abc</error>", None)

      def test_object_class(monkeypatch):
          monkeypatch.setattr(object, "<error descr="Unresolved reference 'abc'">abc</error>", None)
    """.trimIndent())
    py.fixture.enableInspections(PyUnresolvedReferencesInspection::class.java)
    py.fixture.checkHighlighting(true, false, false)
  }

  @TestFor(issues = ["PY-90524"])
  @Test
  fun `test attribute of an instance of object resolves`(): Unit = timeoutRunBlocking {
    py.fixture.configureByText("test_object.py", """
      def test_object(monkeypatch, o: object):
          monkeypatch.setattr(o, "__repr__", None)
    """.trimIndent())
    val func = readAction { (py.fixture.file as PyFile).findTopLevelFunction("test_object")!! }
    val strArg = findSecondStringArg(func)!!
    val resolved = readAction { strArg.references.last().resolve() }
    assertInstanceOf(PyFunction::class.java, resolved)
    assertEquals("object", (resolved as PyFunction).containingClass?.name)
  }

  @TestFor(issues = ["PY-91101"])
  @Test
  fun `test re-exported name and inherited method are resolved`(): Unit = timeoutRunBlocking {
    py.fixture.configureByText("test_members.py", """
      import asyncio

      class Base:
          def base_method(self): ...

      class Child(Base):
          pass

      def test_foo(monkeypatch):
          monkeypatch.setattr(asyncio, "sleep", None)
          monkeypatch.setattr(Child, "base_method", None)
          monkeypatch.setattr(asyncio, "<error descr="Unresolved reference 'does_not_exist'">does_not_exist</error>", None)
    """.trimIndent())
    py.fixture.enableInspections(PyUnresolvedReferencesInspection::class.java)
    py.fixture.checkHighlighting(true, false, false)
  }

  @TestFor(issues = ["PY-91101"])
  @Test
  fun `test raising False allows a missing attribute`(): Unit = timeoutRunBlocking {
    py.fixture.configureByText("test_raising.py", """
      class A: ...
      class B: ...

      def test_foo(monkeypatch, obj: A | B):
          monkeypatch.setattr(obj, "new_attr", 1, raising=False)
          monkeypatch.setattr(obj, "new_attr", 1, False)
          monkeypatch.setattr(obj, "new_attr", 1, raising=(False))
          monkeypatch.setattr("test_raising.A.new_attr", 1, raising=False)
          monkeypatch.delattr(obj, "new_attr", raising=False)
          monkeypatch.delattr(obj, "new_attr", False)
          monkeypatch.delattr("test_raising.A.new_attr", raising=False)
          monkeypatch.setattr(obj, "<error descr="Unresolved reference 'new_attr'">new_attr</error>", 1)
          monkeypatch.setattr(obj, "<error descr="Unresolved reference 'new_attr'">new_attr</error>", 1, True)
          monkeypatch.setattr("test_raising.<error descr="Unresolved reference 'Missing'">Missing</error>.new_attr", 1, raising=False)
          monkeypatch.delattr("test_raising.<error descr="Unresolved reference 'Missing'">Missing</error>.new_attr", raising=False)
          monkeypatch.setattr("test_raising.A.<error descr="Unresolved reference 'new_attr'">new_attr</error>", 1, False)
          monkeypatch.delattr("test_raising.A.<error descr="Unresolved reference 'new_attr'">new_attr</error>", False)
    """.trimIndent())
    py.fixture.enableInspections(PyUnresolvedReferencesInspection::class.java)
    py.fixture.checkHighlighting(true, false, false)
  }

  @TestFor(issues = ["PY-91101"])
  @Test
  fun `test attribute of a class with dynamic attributes is not checked`(): Unit = timeoutRunBlocking {
    py.fixture.configureByText("test_dynamic.py", """
      class Dyn:
          "@DynamicAttrs"

      class OtherDyn:
          "@DynamicAttrs"

      def test_foo(monkeypatch, d: Dyn, either: Dyn | OtherDyn):
          monkeypatch.setattr(d, "anything", 1)
          monkeypatch.setattr(either, "anything", 1)
    """.trimIndent())
    py.fixture.enableInspections(PyUnresolvedReferencesInspection::class.java)
    py.fixture.checkHighlighting(true, false, false)
  }

  private fun addClientModule() {
    py.fixture.addFileToProject("bla/__init__.py", "")
    py.fixture.addFileToProject("bla/_client.py", """
      class Client:
          def __init__(self):
              self.reqs = Reqs()


      class Reqs:
          def not_exists(self): ...
          def other(self): ...
    """.trimIndent())
  }

  // --- Helpers ---

  /** Finds the first string literal argument in the first call expression inside [func]. */
  private suspend fun findFirstStringArg(func: PyFunction): PyStringLiteralExpression? = readAction {
    val callExpr = findCallInFunction(func) ?: return@readAction null
    return@readAction callExpr.argumentList?.arguments?.firstOrNull() as? PyStringLiteralExpression
  }

  /** Finds the second positional argument (string) in the first call expression inside [func]. */
  private suspend fun findSecondStringArg(func: PyFunction): PyStringLiteralExpression? = readAction {
    val callExpr = findCallInFunction(func) ?: return@readAction null
    val args = callExpr.argumentList?.arguments ?: return@readAction null
    return@readAction args.getOrNull(1) as? PyStringLiteralExpression
  }

  /** Finds the first `monkeypatch.setattr(...)` or `monkeypatch.delattr(...)` call in [func]. */
  private fun findCallInFunction(func: PyFunction): PyCallExpression? {
    val stmts = func.statementList.statements
    for (stmt in stmts) {
      val expr = (stmt as? PyExpressionStatement)?.expression
      if (expr is PyCallExpression) return expr
    }
    return null
  }
}
