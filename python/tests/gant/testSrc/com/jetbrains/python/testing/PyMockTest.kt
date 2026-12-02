// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.testing

import com.intellij.idea.TestFor
import com.intellij.openapi.application.readAction
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PythonTestUtil
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.documentation.PythonDocumentationProvider
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.psi.PyCallExpression
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyKeywordArgument
import com.jetbrains.python.psi.PyStringLiteralExpression
import com.jetbrains.python.psi.PyWithStatement
import com.jetbrains.python.psi.types.TypeEvalContext
import com.jetbrains.python.testing.pyMock.PyMockPatchArgumentCountInspection
import com.jetbrains.python.testing.pyMock.PyMockPatchTargetInspection
import com.jetbrains.python.testing.pyMock.PyMockPatchTargetReferenceSet
import com.jetbrains.python.testing.pyMock.getPatchCall
import com.jetbrains.python.testing.pyMock.getPatchObjectCall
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
 * Tests for `unittest.mock.patch` IDE support (PY-78622):
 * navigation, type inference, and reference softness.
 */
@TestApplication
@TestFor(issues = ["PY-78622"])
@Subsystems.TestRunner
@Components.Unittest
@Layers.Functional
class PyMockTest {
  private val py by pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + TEST_DATA_SUBDIR)

  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
    const val TEST_DATA_SUBDIR = "/testing/pyMock"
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
    py.fixture.configureByFile("test_patch_completion/test_complete_first_segment.py")
    py.fixture.completeBasic()
    val variants = py.fixture.lookupElementStrings
    assertNotNull(variants, "Completion should provide variants")
    assertTrue(variants!!.contains("example_module"), "Should suggest example_module")
  }

  @Test
  fun testCompletionSecondSegment(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_patch_completion/test_complete_second_segment.py")
    py.fixture.completeBasic()
    val variants = py.fixture.lookupElementStrings
    assertNotNull(variants, "Completion should provide variants")
    assertTrue(variants!!.contains("MyClass"), "Should suggest MyClass")
    assertTrue(variants.contains("top_level_function"), "Should suggest top_level_function")
    assertTrue(variants.contains("TOP_LEVEL_VAR"), "Should suggest TOP_LEVEL_VAR")
  }

  @TestFor(issues = ["PY-89191"])
  @Test
  fun testCompletionThirdSegmentIncludesAttributes(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_patch_completion/test_complete_third_segment.py")
    py.fixture.completeBasic()
    val variants = py.fixture.lookupElementStrings
    assertNotNull(variants, "Completion should provide variants")
    assertTrue(variants!!.contains("my_method"), "Should suggest my_method")
    assertTrue(variants.contains("static_method"), "Should suggest static_method")
    assertTrue(variants.contains("class_attr"), "Should suggest class_attr")
  }

  @TestFor(issues=["PY-21952"])
  @Test
  fun `test completion call expression first segment`(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_patch_completion/test_complete_call_first_segment.py")
    py.fixture.completeBasic()
    val variants = py.fixture.lookupElementStrings
    assertNotNull(variants, "Completion should provide variants for patch() call")
    assertTrue("example_module" in variants!!, "Should suggest example_module")
  }

  // --- Navigation ---

  @Test
  fun testNavigationToPackageResolvesToInit(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_patch_references/test_package.py")
    val file = py.fixture.file as PyFile
    val testClass = readAction { file.findTopLevelClass("TestPatchPackageNavigation")!! }
    val method = readAction { testClass.findMethodByName("test_patch_through_package", false, null)!! }
    val strArg = readAction { method.decoratorList!!.decorators.first().argumentList!!.arguments.first() as PyStringLiteralExpression }

    // "example_package.submodule.SubClass.sub_method" has 4 segments
    val refs = readAction { PyMockPatchTargetReferenceSet(strArg, false).createReferences() }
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
  fun testNavigationToPackagePrefersInitPyOverPyi(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_patch_references/test_package_with_stubs.py")
    val file = py.fixture.file as PyFile
    val testClass = readAction { file.findTopLevelClass("TestPatchPackageWithStubs")!! }
    val method = readAction { testClass.findMethodByName("test_patch_pkg_with_stubs", false, null)!! }
    val strArg = readAction { method.decoratorList!!.decorators.first().argumentList!!.arguments.first() as PyStringLiteralExpression }

    val refs = readAction { PyMockPatchTargetReferenceSet(strArg, false).createReferences() }
    assertEquals(2, refs.size)

    // Package with both __init__.py and __init__.pyi should resolve to __init__.py
    val packageResolved = readAction { refs[0].resolve() }
    assertNotNull(packageResolved, "example_pkg_with_stubs should resolve")
    assertInstanceOf(PyFile::class.java, packageResolved)
    assertEquals("__init__.py", (packageResolved as PyFile).name)
  }

  @Test
  fun testNavigationToClass(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_patch_references/test.py")
    val file = py.fixture.file as PyFile
    val testClass = readAction { file.findTopLevelClass("TestPatchReferences")!! }
    val method = readAction { testClass.findMethodByName("test_patch_class", false, null)!! }
    val strArg = readAction { method.decoratorList!!.decorators.first().argumentList!!.arguments.first() as PyStringLiteralExpression }

    // "example_module.MyClass" has 2 segments; the last one should resolve to MyClass
    val refs = readAction { PyMockPatchTargetReferenceSet(strArg, false).createReferences() }
    assertEquals(2, refs.size)
    val resolved = readAction { refs[1].resolve() }
    assertNotNull(resolved, "MyClass segment should resolve")
    assertInstanceOf(PyClass::class.java, resolved)
    assertEquals("MyClass", (resolved as PyClass).name)
  }

  @Test
  fun testNavigationToMethod(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_patch_references/test.py")
    val file = py.fixture.file as PyFile
    val testClass = readAction { file.findTopLevelClass("TestPatchReferences")!! }
    val method = readAction { testClass.findMethodByName("test_patch_method", false, null)!! }
    val strArg = readAction { method.decoratorList!!.decorators.first().argumentList!!.arguments.first() as PyStringLiteralExpression }

    // "example_module.MyClass.my_method" has 3 segments; the last one should resolve to my_method
    val refs = readAction { PyMockPatchTargetReferenceSet(strArg, false).createReferences() }
    assertEquals(3, refs.size)
    val resolved = readAction { refs[2].resolve() }
    assertNotNull(resolved, "my_method segment should resolve")
    assertInstanceOf(PyFunction::class.java, resolved)
    assertEquals("my_method", (resolved as PyFunction).name)
  }

  // --- Reference Softness ---

  @Test
  fun testUnresolvedTargetIsHardByDefault(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_patch_references/test.py")
    val file = py.fixture.file as PyFile
    val testClass = readAction { file.findTopLevelClass("TestPatchReferences")!! }
    val method = readAction { testClass.findMethodByName("test_unresolved", false, null)!! }

    val decorator = readAction { method.decoratorList!!.decorators.first() }
    val strArg = decorator.argumentList!!.arguments.first() as PyStringLiteralExpression
    val refs = readAction { PyMockPatchTargetReferenceSet(strArg, false).createReferences() }
    assertTrue(refs.isNotEmpty(), "Patch target should have references")

    // The last segment 'DoesNotExist' should not be soft and should not resolve
    val lastRef = refs.last()
    assertFalse(readAction { lastRef.isSoft }, "Reference should not be soft without create=True")
    readAction { assertNull(lastRef.resolve(), "Unresolved segment should not resolve") }
  }

  @Test
  fun testCreateTrueMakesReferencesSoft(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_patch_references/test.py")
    val file = py.fixture.file as PyFile
    val testClass = readAction { file.findTopLevelClass("TestPatchReferences")!! }
    val method = readAction { testClass.findMethodByName("test_create_true", false, null)!! }

    val decorator = readAction { method.decoratorList!!.decorators.first() }
    val strArg = decorator.argumentList!!.arguments.first() as PyStringLiteralExpression
    val refs = readAction { PyMockPatchTargetReferenceSet(strArg, true).createReferences() }

    val lastRef = refs.last()
    assertTrue(readAction { lastRef.isSoft }, "Reference should be soft when create=True")
  }

  // --- Type Inference ---

  @Test
  fun testMockTypeInference(): Unit = timeoutRunBlocking {
    val file = py.fixture.configureByFile("test_patch_types/test.py") as PyFile
    val func = readAction {
      file.findTopLevelClass("TestPatchTypes")!!
        .findMethodByName("test_default_type", false, null)!!
    }
    val param = readAction { func.parameterList.findParameterByName("mock_method") }
    assertNotNull(param, "Parameter mock_method not found")

    val context = TypeEvalContext.codeAnalysis(py.fixture.project, file)
    val type = readAction { context.getType(param!!) }
    assertNotNull(type, "Type should be inferred for mock parameter")
    assertTrue(
      type.toString().contains("MagicMock"),
      "Expected MagicMock type, got: $type",
    )
  }

  @Test
  fun testNewCallableTypeInference(): Unit = timeoutRunBlocking {
    val file = py.fixture.configureByFile("test_patch_types/test.py") as PyFile
    val func = readAction {
      file.findTopLevelClass("TestPatchTypes")!!
        .findMethodByName("test_async_mock_type", false, null)!!
    }
    val param = readAction { func.parameterList.findParameterByName("mock_method") }
    assertNotNull(param, "Parameter mock_method not found")

    val context = TypeEvalContext.codeAnalysis(py.fixture.project, file)
    val type = readAction { context.getType(param!!) }
    assertNotNull(type, "Type should be inferred for new_callable parameter")
    assertTrue(
      type.toString().contains("AsyncMock"),
      "Expected AsyncMock type, got: $type",
    )
  }

  @Test
  fun testNoInjectedParamWhenNewProvided(): Unit = timeoutRunBlocking {
    val file = py.fixture.configureByFile("test_patch_types/test.py") as PyFile
    val func = readAction {
      file.findTopLevelClass("TestPatchTypes")!!
        .findMethodByName("test_no_injection_when_new", false, null)!!
    }
    // Function has only 'self', no injected param
    val paramNames = readAction { func.parameterList.parameters.map { it.name } }
    assertEquals(
      listOf("self"),
      paramNames, "Function with new= should not receive injected parameter: $paramNames",
    )
  }

  @Test
  fun testNoInjectedParamWhenPositionalNewProvided(): Unit = timeoutRunBlocking {
    val file = py.fixture.configureByFile("test_patch_types/test.py") as PyFile
    val func = readAction {
      file.findTopLevelClass("TestPatchTypes")!!
        .findMethodByName("test_no_injection_when_positional_new", false, null)!!
    }
    // Function has only 'self', no injected param — new is passed positionally
    val paramNames = readAction { func.parameterList.parameters.map { it.name } }
    assertEquals(
      listOf("self"),
      paramNames, "Function with positional new should not receive injected parameter: $paramNames",
    )
  }

  @Test
  fun testStackedPatchOrdering(): Unit = timeoutRunBlocking {
    val file = py.fixture.configureByFile("test_patch_types/test.py") as PyFile
    val func = readAction {
      file.findTopLevelClass("TestPatchTypes")!!
        .findMethodByName("test_stacked_patch", false, null)!!
    }

    val context = TypeEvalContext.codeAnalysis(py.fixture.project, file)

    val mockMethod = readAction { func.parameterList.findParameterByName("mock_method") }
    val mockFunction = readAction { func.parameterList.findParameterByName("mock_function") }
    assertNotNull(mockMethod)
    assertNotNull(mockFunction)

    val typeMockMethod = readAction { context.getType(mockMethod!!) }
    val typeMockFunction = readAction { context.getType(mockFunction!!) }
    assertNotNull(typeMockMethod, "mock_method should have a type")
    assertNotNull(typeMockFunction, "mock_function should have a type")
    assertTrue(typeMockMethod.toString().contains("MagicMock"), "mock_method should be MagicMock")
    assertTrue(typeMockFunction.toString().contains("MagicMock"), "mock_function should be MagicMock")
  }

  // --- with patch(...) context manager ---

  @Test
  fun testNavigationWithPatchContextManager(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_patch_references/test.py")
    val file = py.fixture.file as PyFile
    val testClass = readAction { file.findTopLevelClass("TestPatchReferences")!! }
    val method = readAction { testClass.findMethodByName("test_with_patch_class", false, null)!! }

    val strArg = withPatchStringArg(method)
    assertNotNull(strArg, "Expected string literal in with patch()")

    val callExpr = readAction { getPatchCall(strArg!!) }
    assertNotNull(callExpr, "getPatchCall should recognise with patch() usage")

    // "example_module.MyClass" has 2 segments; the last one should resolve to MyClass
    val refs = readAction { PyMockPatchTargetReferenceSet(strArg!!, false).createReferences() }
    assertEquals(2, refs.size)
    val resolved = readAction { refs[1].resolve() }
    assertNotNull(resolved, "MyClass segment should resolve inside with patch()")
    assertInstanceOf(PyClass::class.java, resolved)
    assertEquals("MyClass", (resolved as PyClass).name)
  }

  @Test
  fun testNavigationToMethodWithPatchContextManager(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_patch_references/test.py")
    val file = py.fixture.file as PyFile
    val testClass = readAction { file.findTopLevelClass("TestPatchReferences")!! }
    val method = readAction { testClass.findMethodByName("test_with_patch_method", false, null)!! }

    val strArg = withPatchStringArg(method)
    assertNotNull(strArg, "Expected string literal in with patch()")

    // "example_module.MyClass.my_method" has 3 segments; the last should resolve to my_method
    val refs = readAction { PyMockPatchTargetReferenceSet(strArg!!, false).createReferences() }
    assertEquals(3, refs.size)
    val resolved = readAction { refs[2].resolve() }
    assertNotNull(resolved, "my_method segment should resolve inside with patch()")
    assertInstanceOf(PyFunction::class.java, resolved)
    assertEquals("my_method", (resolved as PyFunction).name)
  }

  /** Extracts the first positional string from the first `with patch(...)` in [method]. */
  private suspend fun withPatchStringArg(method: PyFunction): PyStringLiteralExpression? = readAction {
    val withStmt = method.statementList.statements.filterIsInstance<PyWithStatement>().firstOrNull() ?: return@readAction null
    val callExpr = withStmt.withItems.firstOrNull()?.expression as? PyCallExpression ?: return@readAction null
    return@readAction callExpr.argumentList?.arguments?.firstOrNull() as? PyStringLiteralExpression
  }

  // --- target= keyword argument ---

  @Test
  fun testNavigationWithTargetKeyword(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_patch_references/test.py")
    val file = py.fixture.file as PyFile
    val testClass = readAction { file.findTopLevelClass("TestPatchReferences")!! }
    val method = readAction { testClass.findMethodByName("test_patch_class_with_target_kw", false, null)!! }

    // The first argument is a PyKeywordArgument; its value is the string literal
    val kwArg = readAction { method.decoratorList!!.decorators.first().argumentList!!.arguments.first() as? PyKeywordArgument }
    assertNotNull(kwArg, "Expected keyword argument")
    val strArg = kwArg!!.valueExpression as? PyStringLiteralExpression
    assertNotNull(strArg, "Expected string literal as target= value")

    // getPatchCall must recognize target= keyword
    val callExpr = readAction { getPatchCall(strArg!!) }
    assertNotNull(callExpr, "getPatchCall should recognize target= keyword argument")

    // "example_module.MyClass" has 2 segments; the last one should resolve to MyClass
    val refs = readAction { PyMockPatchTargetReferenceSet(strArg!!, false).createReferences() }
    assertEquals(2, refs.size)
    val resolved = readAction { refs[1].resolve() }
    assertNotNull(resolved, "MyClass segment should resolve via target= keyword")
    assertInstanceOf(PyClass::class.java, resolved)
    assertEquals("MyClass", (resolved as PyClass).name)
  }

  // --- patch.object() ---

  @Test
  fun testPatchObjectNavigationToMethod(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_patch_object/test.py")
    val file = py.fixture.file as PyFile
    val testClass = readAction { file.findTopLevelClass("TestPatchObject")!! }
    val method = readAction { testClass.findMethodByName("test_patch_object_method", false, null)!! }
    val decorator = readAction { method.decoratorList!!.decorators.first() }
    val args = decorator.argumentList!!.arguments
    val strArg = args[1] as PyStringLiteralExpression

    val callExpr = readAction { getPatchObjectCall(strArg) }
    assertNotNull(callExpr, "getPatchObjectCall should recognize @patch.object string")

    val refs = readAction { strArg.references }
    assertTrue(refs.isNotEmpty(), "Attribute reference should exist")
    val resolved = readAction { refs.last().resolve() }
    assertNotNull(resolved, "my_method should resolve")
    assertInstanceOf(PyFunction::class.java, resolved)
    assertEquals("my_method", (resolved as PyFunction).name)
  }

  @Test
  fun testPatchObjectNavigationToAttr(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_patch_object/test.py")
    val file = py.fixture.file as PyFile
    val testClass = readAction { file.findTopLevelClass("TestPatchObject")!! }
    val method = readAction { testClass.findMethodByName("test_patch_object_attr", false, null)!! }
    val decorator = readAction { method.decoratorList!!.decorators.first() }
    val args = decorator.argumentList!!.arguments
    val strArg = args[1] as PyStringLiteralExpression

    val refs = readAction { strArg.references }
    assertTrue(refs.isNotEmpty(), "Attribute reference should exist")
    val resolved = readAction { refs.last().resolve() }
    assertNotNull(resolved, "class_attr should resolve")
  }

  @Test
  fun testPatchObjectUnresolvedIsHard(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_patch_object/test.py")
    val file = py.fixture.file as PyFile
    val testClass = readAction { file.findTopLevelClass("TestPatchObject")!! }
    val method = readAction { testClass.findMethodByName("test_patch_object_unresolved", false, null)!! }
    val decorator = readAction { method.decoratorList!!.decorators.first() }
    val args = decorator.argumentList!!.arguments
    val strArg = args[1] as PyStringLiteralExpression

    val refs = readAction { strArg.references }
    assertTrue(refs.isNotEmpty(), "Reference should exist")
    val lastRef = refs.last()
    assertFalse(readAction { lastRef.isSoft }, "Reference should not be soft without create=True")
    readAction { assertNull(lastRef.resolve(), "Unresolved attribute should not resolve") }
  }

  @Test
  fun testPatchObjectCreateTrueMakesSoft(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_patch_object/test.py")
    val file = py.fixture.file as PyFile
    val testClass = readAction { file.findTopLevelClass("TestPatchObject")!! }
    val method = readAction { testClass.findMethodByName("test_patch_object_create_true", false, null)!! }
    val decorator = readAction { method.decoratorList!!.decorators.first() }
    val args = decorator.argumentList!!.arguments
    val strArg = args[1] as PyStringLiteralExpression

    val refs = readAction { strArg.references }
    assertTrue(refs.isNotEmpty(), "Reference should exist")
    assertTrue(readAction { refs.last().isSoft }, "Reference should be soft with create=True")
  }

  @Test
  fun testPatchObjectTypeInference(): Unit = timeoutRunBlocking {
    val file = py.fixture.configureByFile("test_patch_object/test.py") as PyFile
    val func = readAction {
      file.findTopLevelClass("TestPatchObject")!!
        .findMethodByName("test_patch_object_method", false, null)!!
    }
    val param = readAction { func.parameterList.findParameterByName("mock_method") }
    assertNotNull(param, "Parameter mock_method not found")

    val context = TypeEvalContext.codeAnalysis(py.fixture.project, file)
    val type = readAction { context.getType(param!!) }
    assertNotNull(type, "Type should be inferred for patch.object parameter")
    assertTrue(
      type.toString().contains("MagicMock"),
      "Expected MagicMock type, got: $type",
    )
  }

  @Test
  fun testPatchObjectModuleTarget(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_patch_object/test.py")
    val file = py.fixture.file as PyFile
    val testClass = readAction { file.findTopLevelClass("TestPatchObject")!! }
    val method = readAction { testClass.findMethodByName("test_patch_object_module_target", false, null)!! }
    val decorator = readAction { method.decoratorList!!.decorators.first() }
    val args = decorator.argumentList!!.arguments
    val strArg = args[1] as PyStringLiteralExpression

    val refs = readAction { strArg.references }
    assertTrue(refs.isNotEmpty(), "Attribute reference should exist for module target")
    val resolved = readAction { refs.last().resolve() }
    assertNotNull(resolved, "top_level_function should resolve on module target")
    assertInstanceOf(PyFunction::class.java, resolved)
    assertEquals("top_level_function", (resolved as PyFunction).name)
  }

  // --- Argument Count Inspection ---

  @Test
  fun testPatchArgumentCountInspection(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_patch_arg_count/test.py")
    py.fixture.enableInspections(PyMockPatchArgumentCountInspection::class.java)
    py.fixture.checkHighlighting(true, false, true)
  }

  // --- Patch Target Inspection ---

  @TestFor(issues=["PY-88509"])
  @Test
  fun `test patch target inspection`(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_patch_target/test.py")
    py.fixture.enableInspections(PyMockPatchTargetInspection::class.java)
    py.fixture.checkHighlighting(true, false, true)
  }

  // --- patch.dict() ---

  @Test
  fun testPatchDictPositionalTarget(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_patch_dict/test.py")
    val file = py.fixture.file as PyFile
    val testClass = readAction { file.findTopLevelClass("TestPatchDict")!! }
    val method = readAction { testClass.findMethodByName("test_patch_dict_positional", false, null)!! }
    val decorator = readAction { method.decoratorList!!.decorators.first() }
    val strArg = decorator.argumentList!!.arguments.first() as PyStringLiteralExpression

    val callExpr = readAction { getPatchCall(strArg) }
    assertNotNull(callExpr, "getPatchCall should recognize @patch.dict string target")

    val refs = readAction { PyMockPatchTargetReferenceSet(strArg, false).createReferences() }
    assertEquals(2, refs.size, "example_module.TOP_LEVEL_VAR should produce 2 references")
  }

  @Test
  fun testPatchDictKeywordTarget(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_patch_dict/test.py")
    val file = py.fixture.file as PyFile
    val testClass = readAction { file.findTopLevelClass("TestPatchDict")!! }
    val method = readAction { testClass.findMethodByName("test_patch_dict_keyword", false, null)!! }
    val decorator = readAction { method.decoratorList!!.decorators.first() }
    val kwArg = decorator.argumentList!!.arguments.first() as? PyKeywordArgument
    assertNotNull(kwArg, "Expected keyword argument")
    val strArg = kwArg!!.valueExpression as? PyStringLiteralExpression
    assertNotNull(strArg, "Expected string literal as in_dict= value")

    val callExpr = readAction { getPatchCall(strArg!!) }
    assertNotNull(callExpr, "getPatchCall should recognize in_dict= keyword argument")
  }

  @Test
  fun testWithPatchDict(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_patch_dict/test.py")
    val file = py.fixture.file as PyFile
    val testClass = readAction { file.findTopLevelClass("TestPatchDict")!! }
    val method = readAction { testClass.findMethodByName("test_with_patch_dict", false, null)!! }

    val strArg = withPatchStringArg(method)
    assertNotNull(strArg, "Expected string literal in with patch.dict()")

    val callExpr = readAction { getPatchCall(strArg!!) }
    assertNotNull(callExpr, "getPatchCall should recognize with patch.dict() usage")
  }

  // --- patch.multiple() ---

  @Test
  fun testPatchMultiplePositionalTarget(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_patch_multiple/test.py")
    val file = py.fixture.file as PyFile
    val testClass = readAction { file.findTopLevelClass("TestPatchMultiple")!! }
    val method = readAction { testClass.findMethodByName("test_patch_multiple_positional", false, null)!! }
    val decorator = readAction { method.decoratorList!!.decorators.first() }
    val strArg = decorator.argumentList!!.arguments.first() as PyStringLiteralExpression

    val callExpr = readAction { getPatchCall(strArg) }
    assertNotNull(callExpr, "getPatchCall should recognize @patch.multiple string target")

    val refs = readAction { PyMockPatchTargetReferenceSet(strArg, false).createReferences() }
    assertEquals(1, refs.size, "example_module should produce 1 reference")
  }

  @Test
  fun testPatchMultipleKeywordTarget(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_patch_multiple/test.py")
    val file = py.fixture.file as PyFile
    val testClass = readAction { file.findTopLevelClass("TestPatchMultiple")!! }
    val method = readAction { testClass.findMethodByName("test_patch_multiple_keyword", false, null)!! }
    val decorator = readAction { method.decoratorList!!.decorators.first() }
    val kwArg = decorator.argumentList!!.arguments.first() as? PyKeywordArgument
    assertNotNull(kwArg, "Expected keyword argument")
    val strArg = kwArg!!.valueExpression as? PyStringLiteralExpression
    assertNotNull(strArg, "Expected string literal as target= value")

    val callExpr = readAction { getPatchCall(strArg!!) }
    assertNotNull(callExpr, "getPatchCall should recognize target= keyword argument for patch.multiple")
  }

  @Test
  fun testWithPatchMultiple(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_patch_multiple/test.py")
    val file = py.fixture.file as PyFile
    val testClass = readAction { file.findTopLevelClass("TestPatchMultiple")!! }
    val method = readAction { testClass.findMethodByName("test_with_patch_multiple", false, null)!! }

    val strArg = withPatchStringArg(method)
    assertNotNull(strArg, "Expected string literal in with patch.multiple()")

    val callExpr = readAction { getPatchCall(strArg!!) }
    assertNotNull(callExpr, "getPatchCall should recognize with patch.multiple() usage")
  }

  // --- Reference Count ---

  @Test
  fun testReferenceSetCreatesCorrectCount(): Unit = timeoutRunBlocking {
    py.fixture.configureByFile("test_patch_references/test.py")
    val file = py.fixture.file as PyFile
    val testClass = readAction { file.findTopLevelClass("TestPatchReferences")!! }

    // "example_module.MyClass" → 2 references
    val patchClassMethod = readAction { testClass.findMethodByName("test_patch_class", false, null)!! }
    val decorator = readAction { patchClassMethod.decoratorList!!.decorators.first() }
    val strArg = decorator.argumentList!!.arguments.first() as? PyStringLiteralExpression
    assertNotNull(strArg, "First arg should be a string literal")

    // Verify getPatchCall recognizes it
    val callExpr = readAction { getPatchCall(strArg!!) }
    assertNotNull(callExpr, "getPatchCall should recognize @patch string")

    // Direct reference set test
    val directRefs = readAction { PyMockPatchTargetReferenceSet(strArg!!, false).createReferences() }
    assertEquals(2, directRefs.size, "example_module.MyClass should produce 2 references")

    // "example_module.MyClass.my_method" → 3 references
    val patchMethodMethod = readAction { testClass.findMethodByName("test_patch_method", false, null)!! }
    val decoratorForMethod = readAction { patchMethodMethod.decoratorList!!.decorators.first() }
    val strArgForMethod = decoratorForMethod.argumentList!!.arguments.first() as? PyStringLiteralExpression
    assertNotNull(strArgForMethod, "First arg should be a string literal")
    val directRefs2 = readAction { PyMockPatchTargetReferenceSet(strArgForMethod!!, false).createReferences() }
    assertEquals(3, directRefs2.size, "example_module.MyClass.my_method should produce 3 references")
  }

  // --- pytest-mock (mocker fixture) ---

  @TestFor(issues = ["PY-63257"])
  @Test
  fun `test mocker fixture type`(): Unit = timeoutRunBlocking {
    assertEquals("MockerFixture", getParameterTypeName("test_pytest_mock/test.py", "test_mocker_fixture_type", "mocker"))
  }

  @TestFor(issues = ["PY-63257"])
  @Test
  fun `test scoped mocker fixture type`(): Unit = timeoutRunBlocking {
    assertEquals("MockerFixture", getParameterTypeName("test_pytest_mock/test.py", "test_class_mocker_fixture_type", "class_mocker"))
  }

  @TestFor(issues = ["PY-63257"])
  @Test
  fun `test mocker fixture type in class method`(): Unit = timeoutRunBlocking {
    val file = py.fixture.configureByFile("test_pytest_mock/test.py") as PyFile
    val method = readAction { file.findTopLevelClass("TestMockerFixture")!!.findMethodByName("test_mocker_type_in_method", false, null)!! }
    assertEquals("MockerFixture", getParameterTypeName(method, "mocker"))
  }

  @TestFor(issues = ["PY-63257"])
  @Test
  fun `test mocker fixture type not applied to non-test function`(): Unit = timeoutRunBlocking {
    val typeName = getParameterTypeName("test_pytest_mock/test.py", "helper_function", "mocker")
    assertFalse(typeName == "MockerFixture", "A helper function must not get the mocker fixture type")
  }

  @TestFor(issues = ["PY-63257"])
  @Test
  fun `test mocker fixture type not applied without pytest runner`(): Unit = timeoutRunBlocking {
    TestRunnerService.getInstance(py.fixture.module).selectedFactory = PythonTestConfigurationType.getInstance().unitTestFactory
    val typeName = getParameterTypeName("test_pytest_mock/test.py", "test_mocker_fixture_type", "mocker")
    assertFalse(typeName == "MockerFixture", "Without the pytest runner, mocker must not get the mocker fixture type")
  }

  @TestFor(issues = ["PY-63257"])
  @Test
  fun `test annotated mocker parameter keeps its annotation`(): Unit = timeoutRunBlocking {
    assertEquals("int", getParameterTypeName("test_pytest_mock/test.py", "test_annotated_mocker", "mocker"))
  }

  @TestFor(issues = ["PY-63257"])
  @Test
  fun `test overridden mocker fixture keeps its own type`(): Unit = timeoutRunBlocking {
    assertEquals("int", getParameterTypeName("test_pytest_mock/test_override.py", "test_overridden_mocker", "mocker"))
  }

  @TestFor(issues = ["PY-36260"])
  @Test
  fun `test mocker patch reference resolution`(): Unit = timeoutRunBlocking {
    val call = getPytestMockCall("test_mocker_patch_call")
    val strArg = call.arguments.first() as PyStringLiteralExpression
    readAction { assertNotNull(getPatchCall(strArg), "getPatchCall should recognize mocker.patch()") }

    val refs = readAction { PyMockPatchTargetReferenceSet(strArg, false).createReferences() }
    assertEquals(3, refs.size, "example_module.MyClass.my_method should produce 3 references")
    val resolved = readAction { refs[2].resolve() }
    assertInstanceOf(PyFunction::class.java, resolved)
    assertEquals("my_method", (resolved as PyFunction).name)
  }

  @TestFor(issues = ["PY-36260"])
  @Test
  fun `test mocker patch object reference resolution`(): Unit = timeoutRunBlocking {
    val call = getPytestMockCall("test_mocker_patch_object_call")
    val strArg = call.arguments[1] as PyStringLiteralExpression
    readAction { assertNotNull(getPatchObjectCall(strArg), "getPatchObjectCall should recognize mocker.patch.object()") }

    val resolved = readAction { strArg.references.last().resolve() }
    assertInstanceOf(PyFunction::class.java, resolved)
    assertEquals("my_method", (resolved as PyFunction).name)
  }

  @TestFor(issues = ["PY-36260"])
  @Test
  fun `test mocker patch dict and multiple targets`(): Unit = timeoutRunBlocking {
    val dictTarget = getPytestMockCall("test_mocker_patch_dict_call").arguments.first() as PyStringLiteralExpression
    readAction { assertNotNull(getPatchCall(dictTarget), "getPatchCall should recognize mocker.patch.dict()") }

    val multipleTarget = getPytestMockCall("test_mocker_patch_multiple_call").arguments.first() as PyStringLiteralExpression
    readAction { assertNotNull(getPatchCall(multipleTarget), "getPatchCall should recognize mocker.patch.multiple()") }
    val refs = readAction { PyMockPatchTargetReferenceSet(multipleTarget, false).createReferences() }
    assertEquals(1, refs.size, "example_module should produce 1 reference")
    readAction { assertEquals("example_module.py", (refs.single().resolve() as? PyFile)?.name) }
  }

  // --- Mock with a spec ---

  @TestFor(issues = ["PY-32282"])
  @Test
  fun `test mock with spec member completion`(): Unit = timeoutRunBlocking {
    py.fixture.configureByText("test_spec_completion.py", """
      from unittest.mock import MagicMock

      class A:
          def foo(self): ...

      m = MagicMock(spec=A)
      m.<caret>
    """.trimIndent())
    py.fixture.completeBasic()
    val variants = py.fixture.lookupElementStrings!!
    assertThat(variants).contains("foo", "assert_called")
  }

  @TestFor(issues = ["PY-32282"])
  @Test
  fun `test mock with spec type hint names the mock class`(): Unit = timeoutRunBlocking {
    py.fixture.configureByText("test_spec_type_hint.py", """
      from unittest.mock import MagicMock

      class A: ...

      x = MagicMock(spec=A)
    """.trimIndent())
    val target = readAction { (py.fixture.file as PyFile).findTopLevelAttribute("x")!! }
    val context = TypeEvalContext.codeAnalysis(py.fixture.project, py.fixture.file)
    val type = readAction { context.getType(target) }
    readAction { assertEquals("MagicMock (A)", PythonDocumentationProvider.getTypeName(type, context)) }
    assertEquals("MagicMock", PythonDocumentationProvider.getTypeHint(type, context))
  }

  private suspend fun getParameterTypeName(filePath: String, functionName: String, parameterName: String): String {
    val file = py.fixture.configureByFile(filePath) as PyFile
    return getParameterTypeName(readAction { file.findTopLevelFunction(functionName)!! }, parameterName)
  }

  private suspend fun getParameterTypeName(function: PyFunction, parameterName: String): String = readAction {
    val parameter = function.parameterList.findParameterByName(parameterName)!!
    val context = TypeEvalContext.codeAnalysis(py.fixture.project, function.containingFile)
    PythonDocumentationProvider.getTypeName(context.getType(parameter), context)
  }

  /** Returns the first call in the function [functionName] of `test_pytest_mock/test.py`. */
  private suspend fun getPytestMockCall(functionName: String): PyCallExpression {
    val file = py.fixture.configureByFile("test_pytest_mock/test.py") as PyFile
    return readAction {
      PsiTreeUtil.findChildOfType(file.findTopLevelFunction(functionName)!!.statementList, PyCallExpression::class.java)!!
    }
  }
}
