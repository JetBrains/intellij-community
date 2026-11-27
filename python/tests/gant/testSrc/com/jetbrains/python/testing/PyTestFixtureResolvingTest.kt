// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.testing

import com.intellij.codeInsight.TargetElementUtil
import com.intellij.codeInsight.navigation.actions.GotoTypeDeclarationAction
import com.intellij.idea.TestFor
import com.intellij.openapi.application.readAction
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiPolyVariantReference
import com.intellij.psi.PsiReference
import com.intellij.psi.ResolveResult
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PythonTestUtil
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixture.PythonCommonTestCase
import com.jetbrains.python.fixtures.PyTestFixture.Companion.assertType
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyNamedParameter
import com.jetbrains.python.psi.PyTargetExpression
import com.jetbrains.python.psi.resolve.ImportedResolveResult
import com.jetbrains.python.psi.types.TypeEvalContext
import com.jetbrains.python.testing.pyTestFixtures.CONFTEST_PY
import com.jetbrains.python.testing.pyTestFixtures.PyTestFixtureReference
import com.jetbrains.python.testing.pyTestFixtures.REQUEST_FIXTURE
import com.jetbrains.python.testing.pyTestFixtures._PYTEST_DIR
import com.jetbrains.python.testing.pyTestFixtures.reservedFixtureClassSet
import com.jetbrains.python.testing.pyTestFixtures.reservedFixturesSet
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
@Subsystems.TestRunner
@Components.Pytest
@Layers.Functional
class PyTestFixtureResolvingTest {
  private val py by pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + TESTS_SUBDIR)

  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
    const val TESTS_SUBDIR = "/testPytestFixtureResolving"
    const val STR_TYPE_NAME = "str"
    const val STR_TYPE_DICT = "dict[$STR_TYPE_NAME, $STR_TYPE_NAME]"

    const val SIMPLE_TEST_DIR = "/testSimple"
    const val SIMPLE_TEST_CONFTEST_FIXTURE = "/test_conftest_fixture.py"
    const val SIMPLE_TEST_NONE_RESOLVE = "/test_none_resolve.py"
    const val SIMPLE_TEST_ASYNCIO_FIXTURE = "test_asyncio_fixture.py"

    const val CLASS_TEST_DIR = "/testClass"
    const val CLASS_TEST_TWO_PARENTS = "/test_two_parents.py"
    const val CLASS_TEST_WITH_OVERRIDING_FILE = "test_with_overriding.py"
    const val CLASS_TEST_WITH_OVERRIDING = "/$CLASS_TEST_WITH_OVERRIDING_FILE"
    const val CLASS_TEST_WITHOUT_OVERRIDING = "/test_without_overriding.py"
    const val CLASS_TEST_SUBDIR = "/new_dir/simple_test.py"
    const val CLASS_TEST_CLASS_A_FILE = "base_class_A.py"
    const val CLASS_TEST_CLASS_B_FILE = "base_class_B.py"

    const val IMPORT_TEST_DIR = "/testImport"
    const val IMPORT_TEST_AS = "/import_as_test.py"
    const val IMPORT_TEST = "/import_test.py"
    const val IMPORT_TEST_ANOTHER_FIXTURE_FILE = "another_fixture.py"

    const val COMPLEX_STRUCTURE_TEST_DIR_NAME = "testComplexStructure"
    const val COMPLEX_STRUCTURE_TEST_DIR = "/$COMPLEX_STRUCTURE_TEST_DIR_NAME"
    const val COMPLEX_STRUCTURE_TEST_ROOT_FILE = "test_root.py"
    const val COMPLEX_STRUCTURE_TEST_ROOT = "/$COMPLEX_STRUCTURE_TEST_ROOT_FILE"
    const val COMPLEX_STRUCTURE_TEST_DIR_WITH_CONFTEST_NAME = "dir_with_conftest"
    const val COMPLEX_STRUCTURE_TEST_NEW_CONFTEST = "/$COMPLEX_STRUCTURE_TEST_DIR_WITH_CONFTEST_NAME/test_new_conftest.py"
    const val COMPLEX_STRUCTURE_TEST_ROOT_CONFTEST = "/dir_without_conftest/test_root_conftest.py"

    const val RESERVED_FIXTURES_TEST_DIR = "/testReservedFixtures"
    const val RESERVED_FIXTURES_TEST_FILE = "reserved_fixtures.py"

    const val REQUEST_TEST_IN_FIXTURE = "/test_request_in_fixture.py"
    const val REQUEST_TEST_IN_TEST = "/test_request_in_test.py"
    const val REQUEST_USAGES_TEST = "${RESERVED_FIXTURES_TEST_DIR}/test_request_usages.py"

    const val USE_FIXTURES_TEST_DIR_NAME = "testPytestMarkUseFixtures"
    const val USE_FIXTURES_TEST_DIR = "/$USE_FIXTURES_TEST_DIR_NAME"
    const val TEST_USE_FIXTURES_DECORATED_CLASS = "/test_decorator_for_class.py"
    const val TEST_USE_FIXTURES_DECORATED_TEST = "/test_decorator_for_test.py"
    const val TEST_USE_FIXTURES_EXPRESSION = "/test_expression.py"

    const val IMPORTED_FIXTURE_IN_CONFTEST_DIR_NAME = "testImportedFixturesInConftest"
    const val IMPORTED_FIXTURE_IN_CONFTEST_DIR = "/$IMPORTED_FIXTURE_IN_CONFTEST_DIR_NAME"
    const val TEST_IMPORTED_FIXTURE_IN_CONFTEST = "/test_imported_fixtures_in_conftest.py"
    const val IMPORTED_FIXTURE_IN_CONFTEST_FOO_FIXTURES_DIR_NAME = "fixtures"
    const val IMPORTED_FIXTURE_IN_CONFTEST_FOO_FIXTURES = "foo_fixtures.py"

    const val PYTEST_PLUGINS_FIXTURES_DIR_NAME = "testPytestPluginsFixtures"
    const val PYTEST_PLUGINS_FIXTURES_DIR = "/$PYTEST_PLUGINS_FIXTURES_DIR_NAME"
    const val PYTEST_PLUGINS_FIXTURES_AS_LIST_DIR = "/pytest_plugins_as_list"
    const val PYTEST_PLUGINS_FIXTURES_AS_STR_DIR = "/pytest_plugins_as_str"
    const val PYTEST_PLUGINS_FIXTURES_AS_TUPLE_DIR = "/pytest_plugins_as_tuple"
    const val PYTEST_PLUGINS_FIXTURES_AS_REF_DIR = "/pytest_plugins_as_ref"
    const val PYTEST_PLUGINS_FIXTURES_NOT_PARSABLE_DIR = "/pytest_plugins_not_parsable"
    const val PYTEST_PLUGINS_FIXTURES = "fixtures"
    const val PYTEST_PLUGINS_FIXTURES_FIRST = "first.py"
    const val PYTEST_PLUGINS_FIXTURES_SECOND = "second.py"
    const val PYTEST_PLUGINS_FIXTURES_AS_LIST_FIRST_TEST = "/test_pytest_plugins_as_list_first.py"
    const val PYTEST_PLUGINS_FIXTURES_AS_LIST_SECOND_TEST = "/test_pytest_plugins_as_list_second.py"
    const val PYTEST_PLUGINS_FIXTURES_AS_TUPLE_FIRST_TEST = "/test_pytest_plugins_as_tuple_first.py"
    const val PYTEST_PLUGINS_FIXTURES_AS_TUPLE_SECOND_TEST = "/test_pytest_plugins_as_tuple_second.py"
    const val PYTEST_PLUGINS_FIXTURES_AS_STR_TEST = "/test_pytest_plugins_as_str.py"
    const val PYTEST_PLUGINS_FIXTURES_AS_REF_TEST = "/test_pytest_plugins_as_ref.py"
    const val PYTEST_PLUGINS_FIXTURES_NOT_PARSABLE_TEST = "/test_pytest_plugins_not_parsable.py"

    const val IMPORT_WITH_WILDCARD_DIR_NAME = "testImportWithWildcard"
    const val IMPORT_WITH_WILDCARD_DIR = "/$IMPORT_WITH_WILDCARD_DIR_NAME"
    const val IMPORT_WITH_WILDCARD_FROM_INIT_DIR = "/import_from_init"
    const val IMPORT_WITH_WILDCARD_FROM_FILE_DIR = "/import_from_file"
    const val IMPORT_WITH_WILDCARD_FIXTURES_DIR = "fixtures_dir"
    const val IMPORT_WITH_WILDCARD_FIXTURES_FILE = "fixtures.py"
    const val IMPORT_WITH_WILDCARD_TEST_FILE = "/test_one.py"

    private const val PY_COLLECTION_TYPE_DIR_NAME = "testPyCollectionType"
    const val ITERATED_DIR = "/$PY_COLLECTION_TYPE_DIR_NAME/test_iterated"
    const val TEST_GENERATOR = "/test_generator.py"
    const val TEST_ITERABLE = "/test_iterable.py"
    const val TEST_ITERATOR = "/test_iterator.py"

    const val ASYNC_DIR = "/$PY_COLLECTION_TYPE_DIR_NAME/test_async"
    const val TEST_ASYNC_FUNCTION = "/test_async_function.py"
    const val TEST_ASYNC_GENERATOR = "/test_async_generator.py"
    const val TEST_ASYNC_ITERABLE = "/test_async_iterable.py"
    const val TEST_ASYNC_ITERATOR = "/test_async_iterator.py"

    const val PARAMETRIZED_DIR = "/testParameters"
    const val TEST_PARAMETER_TYPES = "/test_parameter_types.py"

  }

  @BeforeEach
  fun setUp() {
    TestRunnerService.getInstance(py.fixture.module).selectedFactory =
      PythonTestConfigurationType.getInstance().pyTestFactory
    py.fixture.copyDirectoryToProject("", "")
  }

  private fun getCaretReference(dirName: String, fileName: String): PsiReference? {
    val psiFile = py.fixture.configureByFile(dirName + fileName)
    return timeoutRunBlocking { readAction { psiFile?.findReferenceAt(py.fixture.caretOffset) } }
  }

  private fun getResolve(dirName: String, fileName: String): PsiElement? {
    val reference = getCaretReference(dirName, fileName)
    return timeoutRunBlocking { readAction { reference?.resolve() } }
  }

  private fun getImportMultiResolve(fileName: String): Array<ResolveResult?> {
    val reference = getCaretReference(IMPORT_TEST_DIR, fileName)
    PythonCommonTestCase.assertInstanceOf(reference, PsiPolyVariantReference::class.java)
    return timeoutRunBlocking { readAction { (reference as PsiPolyVariantReference).multiResolve(false) } }
  }

  private fun getCaretElement(dirName: String, fileName: String): PsiElement? {
    val psiFile = py.fixture.configureByFile(dirName + fileName)
    return timeoutRunBlocking { readAction { psiFile.findElementAt(py.fixture.caretOffset) } }
  }

  private fun assertCorrectType(dirName: String, fileName: String, typeName: String = STR_TYPE_NAME) {
    val resolve = getResolve(dirName, fileName) as PyNamedParameter
    val element = getCaretElement(dirName, fileName)
    assertNotNull(element)
    timeoutRunBlocking {
      readAction {
        val context = TypeEvalContext.codeAnalysis(element!!.project, element.containingFile)
        assertType(typeName, resolve, context)
      }
    }
  }

  private fun assertCorrectFile(dirName: String, fileName: String, expectedFileName: String?, expectedDirName: String? = null) {
    val result = getResolve(dirName, fileName)
    timeoutRunBlocking {
      readAction {
        assertEquals(expectedFileName, result?.containingFile?.name)
        expectedDirName?.let {
          assertEquals(expectedDirName, result?.containingFile?.containingDirectory?.name)
        }
      }
    }
  }

  private fun assertCorrectImportResolve(fileName: String) {
    val results = getImportMultiResolve(fileName)
    assertEquals(2, results.size)
    var hasImportedFixtureStatement = false
    for (result in results) {
      if (result is ImportedResolveResult) {
        hasImportedFixtureStatement = true
      }
      else {
        assertEquals(IMPORT_TEST_ANOTHER_FIXTURE_FILE, result?.element?.containingFile?.name)
      }
    }
    assertTrue(hasImportedFixtureStatement)
  }

  private fun getReservedFixturesFiles(fixturesSet: Set<String>): Set<String> {
    val result = mutableSetOf<String>()
    for (fixture in fixturesSet) {
      result.add("/test_${fixture}_fixture.py")
    }
    return result
  }

  private fun getReservedOverrideFixturesFiles(fixturesSet: Set<String>): Set<String> {
    val result = mutableSetOf<String>()
    for (fixture in fixturesSet) {
      result.add("test_override_${fixture}_fixture.py")
    }
    return result
  }

  @Test
  fun testSimpleFixtureFromConftest() {
    assertCorrectFile(SIMPLE_TEST_DIR, SIMPLE_TEST_CONFTEST_FIXTURE, CONFTEST_PY)
  }

  @Test
  fun testSimpleNotResolve() {
    assertCorrectFile(SIMPLE_TEST_DIR, SIMPLE_TEST_NONE_RESOLVE, null)
  }

  @Test
  fun testSimpleAsyncioFixture() {
    assertCorrectFile(SIMPLE_TEST_DIR, "/$SIMPLE_TEST_ASYNCIO_FIXTURE", SIMPLE_TEST_ASYNCIO_FIXTURE)
  }

  @Test
  fun testClassWithTwoParents() {
    assertCorrectFile(CLASS_TEST_DIR, CLASS_TEST_TWO_PARENTS, CLASS_TEST_CLASS_B_FILE)
  }

  @Test
  fun testClassWithOverriding() {
    assertCorrectFile(CLASS_TEST_DIR, CLASS_TEST_WITH_OVERRIDING, CLASS_TEST_WITH_OVERRIDING_FILE)
  }

  @Test
  fun testClassWithoutOverriding() {
    assertCorrectFile(CLASS_TEST_DIR, CLASS_TEST_WITHOUT_OVERRIDING, CLASS_TEST_CLASS_A_FILE)
  }

  @Test
  fun testClassConftestFixture() {
    assertCorrectFile(CLASS_TEST_DIR, CLASS_TEST_SUBDIR, CONFTEST_PY)
  }

  @Test
  fun testImportFixture() {
    assertCorrectImportResolve(IMPORT_TEST)
  }

  @Test
  fun testImportFixtureAs() {
    assertCorrectImportResolve(IMPORT_TEST_AS)
  }

  @Test
  fun testComplexStructureRoot() {
    assertCorrectFile(COMPLEX_STRUCTURE_TEST_DIR, COMPLEX_STRUCTURE_TEST_ROOT, COMPLEX_STRUCTURE_TEST_ROOT_FILE, COMPLEX_STRUCTURE_TEST_DIR_NAME)
  }

  @Test
  fun testComplexStructureNewConftest() {
    assertCorrectFile(COMPLEX_STRUCTURE_TEST_DIR, COMPLEX_STRUCTURE_TEST_NEW_CONFTEST, CONFTEST_PY, COMPLEX_STRUCTURE_TEST_DIR_WITH_CONFTEST_NAME)
  }

  @Test
  fun testComplexStructureRootConftest() {
    assertCorrectFile(COMPLEX_STRUCTURE_TEST_DIR, COMPLEX_STRUCTURE_TEST_ROOT_CONFTEST, CONFTEST_PY, COMPLEX_STRUCTURE_TEST_DIR_NAME)
  }

  @Test
  fun testRequestInFixture() {
    val fixtureReference = getCaretReference(RESERVED_FIXTURES_TEST_DIR, REQUEST_TEST_IN_FIXTURE) as? PyTestFixtureReference
    assertNotNull(fixtureReference)
    assertEquals(REQUEST_FIXTURE, fixtureReference?.element?.text)
  }

  @Test
  fun testRequestInTest() {
    val fixtureReference = getCaretReference(RESERVED_FIXTURES_TEST_DIR, REQUEST_TEST_IN_TEST) as? PyTestFixtureReference
    assertNull(fixtureReference)
  }

  @Test
  fun testRequestUsages() {
    val usages = py.fixture.testFindUsages(REQUEST_USAGES_TEST)
    assertEquals(0, usages.size)
  }

  @Test
  fun testReservedFixtures() {
    for (file in getReservedFixturesFiles(reservedFixturesSet)) {
      assertCorrectFile(RESERVED_FIXTURES_TEST_DIR, "/${file}", RESERVED_FIXTURES_TEST_FILE, _PYTEST_DIR)
    }
  }

  @Test
  fun testReservedOverrideFixtures() {
    val expectedDirName = RESERVED_FIXTURES_TEST_DIR.substring(1)
    for (file in getReservedOverrideFixturesFiles(reservedFixturesSet + reservedFixtureClassSet)) {
      assertCorrectFile(RESERVED_FIXTURES_TEST_DIR, "/${file}", file, expectedDirName)
    }
  }

  @Test
  fun testReservedFixtureClasses() {
    for (fixture in reservedFixtureClassSet) {
      val fixtureReference = getCaretReference(RESERVED_FIXTURES_TEST_DIR, "/test_${fixture}_fixture.py") as? PyTestFixtureReference
      assertNotNull(fixtureReference)
      assertEquals(fixture, fixtureReference?.element?.text)
    }
  }

  @Test
  fun testUseFixturesDecoratedClass() {
    assertCorrectFile(USE_FIXTURES_TEST_DIR, TEST_USE_FIXTURES_DECORATED_CLASS, CONFTEST_PY, USE_FIXTURES_TEST_DIR_NAME)
  }

  @Test
  fun testUseFixturesDecoratedTest() {
    assertCorrectFile(USE_FIXTURES_TEST_DIR, TEST_USE_FIXTURES_DECORATED_TEST, CONFTEST_PY, USE_FIXTURES_TEST_DIR_NAME)
  }

  @Test
  fun testUseFixturesExpression() {
    assertCorrectFile(USE_FIXTURES_TEST_DIR, TEST_USE_FIXTURES_EXPRESSION, CONFTEST_PY, USE_FIXTURES_TEST_DIR_NAME)
  }

  @Test
  fun testImportedFixtureInConftest() {
    assertCorrectFile(IMPORTED_FIXTURE_IN_CONFTEST_DIR, TEST_IMPORTED_FIXTURE_IN_CONFTEST, IMPORTED_FIXTURE_IN_CONFTEST_FOO_FIXTURES, IMPORTED_FIXTURE_IN_CONFTEST_FOO_FIXTURES_DIR_NAME)
  }

  @Test
  fun testPytestPluginsFixtureAsList() {
    val testDir = PYTEST_PLUGINS_FIXTURES_DIR + PYTEST_PLUGINS_FIXTURES_AS_LIST_DIR
    assertCorrectFile(testDir, PYTEST_PLUGINS_FIXTURES_AS_LIST_FIRST_TEST, PYTEST_PLUGINS_FIXTURES_FIRST, PYTEST_PLUGINS_FIXTURES)
    assertCorrectFile(testDir, PYTEST_PLUGINS_FIXTURES_AS_LIST_SECOND_TEST, PYTEST_PLUGINS_FIXTURES_SECOND, PYTEST_PLUGINS_FIXTURES)
  }

  @Test
  fun testPytestPluginsFixtureAsTuple() {
    val testDir = PYTEST_PLUGINS_FIXTURES_DIR + PYTEST_PLUGINS_FIXTURES_AS_TUPLE_DIR
    assertCorrectFile(testDir, PYTEST_PLUGINS_FIXTURES_AS_TUPLE_FIRST_TEST, PYTEST_PLUGINS_FIXTURES_FIRST, PYTEST_PLUGINS_FIXTURES)
    assertCorrectFile(testDir, PYTEST_PLUGINS_FIXTURES_AS_TUPLE_SECOND_TEST, PYTEST_PLUGINS_FIXTURES_SECOND, PYTEST_PLUGINS_FIXTURES)
  }

  @Test
  fun testPytestPluginsFixtureAsStr() {
    val testDir = PYTEST_PLUGINS_FIXTURES_DIR + PYTEST_PLUGINS_FIXTURES_AS_STR_DIR
    assertCorrectFile(testDir, PYTEST_PLUGINS_FIXTURES_AS_STR_TEST, PYTEST_PLUGINS_FIXTURES_FIRST, PYTEST_PLUGINS_FIXTURES)
  }

  @Test
  fun testPytestPluginsFixtureAsReferences() {
    val testDir = PYTEST_PLUGINS_FIXTURES_DIR + PYTEST_PLUGINS_FIXTURES_AS_REF_DIR
    assertCorrectFile(testDir, PYTEST_PLUGINS_FIXTURES_AS_REF_TEST, PYTEST_PLUGINS_FIXTURES_FIRST, PYTEST_PLUGINS_FIXTURES)
  }

  @Test
  fun testPytestPluginsFixtureNotParsable() {
    val testDir = PYTEST_PLUGINS_FIXTURES_DIR + PYTEST_PLUGINS_FIXTURES_NOT_PARSABLE_DIR
    assertCorrectFile(testDir, PYTEST_PLUGINS_FIXTURES_NOT_PARSABLE_TEST, PYTEST_PLUGINS_FIXTURES_FIRST, PYTEST_PLUGINS_FIXTURES)
  }

  @Test
  fun testImportWithWildCardFromInit() {
    val testDir = IMPORT_WITH_WILDCARD_DIR + IMPORT_WITH_WILDCARD_FROM_INIT_DIR
    assertCorrectFile(testDir, IMPORT_WITH_WILDCARD_TEST_FILE, IMPORT_WITH_WILDCARD_FIXTURES_FILE, IMPORT_WITH_WILDCARD_FIXTURES_DIR)
  }

  @Test
  fun testImportWithWildCardFromFile() {
    val testDir = IMPORT_WITH_WILDCARD_DIR + IMPORT_WITH_WILDCARD_FROM_FILE_DIR
    assertCorrectFile(testDir, IMPORT_WITH_WILDCARD_TEST_FILE, IMPORT_WITH_WILDCARD_FIXTURES_FILE, IMPORT_WITH_WILDCARD_FIXTURES_DIR)
  }

  @Test
  fun testGenerator() {
    assertCorrectType(ITERATED_DIR, TEST_GENERATOR, "Literal[\"Hello World\"]")
  }

  @Test
  fun testIterable() {
    assertCorrectType(ITERATED_DIR, TEST_ITERABLE)
  }

  @Test
  fun testIterator() {
    assertCorrectType(ITERATED_DIR, TEST_ITERATOR)
  }

  @Test
  fun testAsyncGenerator() {
    assertCorrectType(ASYNC_DIR, TEST_ASYNC_GENERATOR, "Literal[\"Hello World\"]")
  }

  @Test
  fun testAsyncIterable() {
    assertCorrectType(ASYNC_DIR, TEST_ASYNC_ITERABLE)
  }

  @Test
  fun testAsyncIterator() {
    assertCorrectType(ASYNC_DIR, TEST_ASYNC_ITERATOR)
  }

  @Test
  fun testAsyncFunction() {
    assertCorrectType(ASYNC_DIR, TEST_ASYNC_FUNCTION, STR_TYPE_DICT)
  }

  @Test
  fun testNamedParameterTypes() {
    assertCorrectType(PARAMETRIZED_DIR, TEST_PARAMETER_TYPES, "Literal[9, \"foo\"]")
  }

  @TestFor(issues = ["PY-56268"])
  @Test
  fun `test goto type declaration for fixture parameter`() {
    py.fixture.configureByText("test.py", """
      import pytest


      class A: pass
      
      
      @pytest.fixture
      def instance():
          return A()
      
      
      def test(inst<caret>ance):
          assert instance
      """)
    timeoutRunBlocking {
      readAction {
        val types = GotoTypeDeclarationAction.findSymbolTypes(py.fixture.editor, py.fixture.caretOffset)
        assertNotNull(types, "Go to Type Declaration should resolve the fixture parameter type")
        assertEquals(1, types!!.size)
        assertEquals((py.fixture.file as PyFile).findTopLevelClass("A"), types.single())
      }
    }
  }

  @TestFor(issues = ["PY-66245"])
  @Test
  fun `test target element for attribute of fixture from conftest`() {
    py.fixture.configureByFile("/testAttributeOfFixtureFromConftest/test_attribute.py")
    timeoutRunBlocking {
      readAction {
        val target = TargetElementUtil.findTargetElement(py.fixture.editor, TargetElementUtil.getInstance().allAccepted)
        assertInstanceOf(PyTargetExpression::class.java, target)
        target as PyTargetExpression
        assertEquals("key", target.name)
        assertEquals("TestData", target.containingClass?.name)
        assertEquals(CONFTEST_PY, target.containingFile.name)
      }
    }
  }
}