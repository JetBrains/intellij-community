// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python

import com.intellij.codeInsight.navigation.actions.GotoDeclarationOrUsageHandler2
import com.intellij.codeInsight.navigation.actions.GotoDeclarationOrUsageHandler2.GTDUOutcome
import com.intellij.ide.util.gotoByName.GotoSymbolModel2
import com.intellij.idea.TestFor
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.psi.PsiElement
import com.intellij.psi.util.parentOfType
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.CodeInsightTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.codeInsight.PyTypedDictGoToDeclarationProvider
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyTargetExpression
import com.jetbrains.python.psi.impl.PyGotoDeclarationHandler
import com.jetbrains.python.psi.impl.PyPsiUtils
import com.jetbrains.python.psi.types.TypeEvalContext
import com.jetbrains.python.pyi.PyiFile
import com.jetbrains.python.pyi.PyiUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/navigation")
@Subsystems.CodeInsight
@Components.Navigation
@Layers.Functional
class PyNavigationTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/navigation")

  // PY-35129
  @Test
  fun testGoToDeclarationOnPyiFile() {
    configureByDir("onPyiFile")
    val target = gotoDeclaration()
    checkPyNotPyi(target)
  }

  // PY-35129
  @Test
  fun testGoToImplementationOnPyiFile() {
    configureByDir("onPyiFile")
    timeoutRunBlocking {
      withContext(Dispatchers.EDT) {
        val gotoData = CodeInsightTestUtil.gotoImplementation(py.fixture.editor, py.fixture.file)
        assertEquals(1, gotoData.targets.size)
        checkPyNotPyi(gotoData.targets[0])
      }
    }
  }

  // PY-35129
  @Test
  fun testGoToDeclarationForDirectory() {
    py.runWithAdditionalFileInLibDir("collections/__init__.py", "") {
      configureByDir(py.getTestName(true))
      val target = gotoDeclaration()
      checkPyNotPyi(target)
    }
  }

  @Test
  fun testGoToClassField() {
    py.fixture.configureByFile("${py.getTestName(true)}.py")
    val model = GotoSymbolModel2(py.fixture.project, py.testRootDisposable)
    timeoutRunBlocking {
      readAction {
        val elements = model.getElementsByName("some_field", false, "")
        assertEquals(1, elements.size)
        assertInstanceOf(PyTargetExpression::class.java, elements.first())
        val expression = elements.first() as PyTargetExpression
        assertEquals("some_field", expression.name)
        assertNotNull(expression.containingClass)
        assertEquals("MyClass", expression.containingClass?.name)
      }
    }
  }

  // PY-42823
  @Test
  fun testGotoDeclarationOrUsagesOnVariableDefinitionShowsUsages() {
    doTestGotoDeclarationOrUsagesOutcome(GTDUOutcome.SU,
                                         "v<caret>ar = 42\n" +
                                         "var = 'spam'\n" +
                                         "print(var)")
  }

  // PY-42823
  @Test
  fun testGotoDeclarationOrUsagesOnVariableReassignmentNavigatesToDefinition() {
    doTestGotoDeclarationOrUsagesOutcome(GTDUOutcome.GTD,
                                         "var = 42\n" +
                                         "va<caret>r = 'spam'\n" +
                                         "print(var)")
  }

  // PY-42823
  @Test
  fun testGotoDeclarationOrUsagesOnVariableUsageNavigatesToDefinition() {
    doTestGotoDeclarationOrUsagesOutcome(GTDUOutcome.GTD,
                                         "var = 42\n" +
                                         "var = 'spam'\n" +
                                         "print(va<caret>r)")
  }

  // PY-71972
  @Test
  fun testGotToDeclarationOrUsagesOnInstanceAttributeDefinitionShowsUsages() {
    doTestGotoDeclarationOrUsagesOutcome(GTDUOutcome.SU, """
          class C:
              def __init__(self, val):
                  self.va<caret>l = val

              def __str__(self):
                  return f"{self.val} {self.val}"
          """.trimIndent()
    )
  }

  @Test
  fun testGotoDeclarationOnInitialization() {
    py.fixture.configureByText(
      "a.py",
      "class MyClass:\n" +
      "  pass\n" +
      "MyCla<caret>ss()"
    )
    val target = gotoDeclaration()
    assertInstanceOf(PyClass::class.java, target)
  }

  @Test
  fun testGotoDeclarationOnInitializationWithDunderInit() {
    py.fixture.configureByText(
      "a.py",
      "class MyClass:\n" +
      "  def __init__(self):\n" +
      "    pass\n" +
      "MyCla<caret>ss()"
    )
    val target = gotoDeclaration()
    assertInstanceOf(PyFunction::class.java, target)
  }

  @Test
  fun testGotoDeclarationOnInitializationWithMetaclassDunderCall() {
    py.fixture.configureByText(
      "a.py",
      "class MyMeta(type):\n" +
      "  def __call__(self, p1, p2):\n" +
      "    pass\n" +
      "class MyClass(metaclass=MyMeta):\n" +
      "  pass\n" +
      "MyCla<caret>ss()"
    )
    val target = gotoDeclaration()
    assertInstanceOf(PyClass::class.java, target)
  }

  @Test
  fun testGotoDeclarationOnInitializationWithDunderInitAndMetaclassDunderCall() {
    py.fixture.configureByText(
      "a.py",
      "class MyMeta(type):\n" +
      "  def __call__(self, p1, p2) -> object:\n" +
      "    pass\n" +
      "class MyClass(metaclass=MyMeta):\n" +
      "  def __init__(self, p3, p4):\n" +
      "    pass\n" +
      "MyCla<caret>ss()"
    )
    val target = gotoDeclaration()
    assertInstanceOf(PyClass::class.java, target)
  }

  @Test
  fun testGotoDeclarationOnInitializationWithDunderInitOverloads() {
    // go to the first overload

    py.fixture.configureByText(
      "a.py",
      "from typing import overload\n" +
      "class A:\n" +
      "    @overload\n" +
      "    def __init__(self, value: None) -> None:\n" +
      "        pass\n" +
      "    @overload\n" +
      "    def __init__(self, value: int) -> None:\n" +
      "        pass\n" +
      "    @overload\n" +
      "    def __init__(self, value: str) -> None:\n" +
      "        pass\n" +
      "<caret>A(\"abc\")"
    )

    val foo = gotoDeclaration() as PyFunction
    timeoutRunBlocking {
      readAction {
        assertEquals(PyNames.INIT, foo.name)

        val context = TypeEvalContext.codeAnalysis(py.fixture.project, py.fixture.file)
        PyiUtil
          .getOverloads(foo, context)
          .forEach { if (it !== foo) assertTrue(PyPsiUtils.isBefore(foo, it)) }
      }
    }
  }

  @Test
  fun testGotoDeclarationOnInitializationWithDunderInitOverloadsAndImplementation() {
    // go to the implementation

    py.fixture.configureByText(
      "a.py",
      "from typing import overload\n" +
      "class A:\n" +
      "    @overload\n" +
      "    def __init__(self, value: None) -> None:\n" +
      "        pass\n" +
      "    @overload\n" +
      "    def __init__(self, value: int) -> None:\n" +
      "        pass\n" +
      "    @overload\n" +
      "    def __init__(self, value: str) -> None:\n" +
      "        pass\n" +
      "    def __init__(self, value):\n" +
      "        pass\n" +
      "<caret>A(\"abc\")"
    )

    val foo = gotoDeclaration() as PyFunction
    timeoutRunBlocking {
      readAction {
        assertEquals(PyNames.INIT, foo.name)

        val context = TypeEvalContext.codeAnalysis(py.fixture.project, py.fixture.file)
        assertFalse(PyiUtil.isOverload(foo, context))
      }
    }
  }

  // PY-38636
  @Test
  fun testClassInPyiAssignedToFunctionInPy() {
    py.fixture.copyDirectoryToProject(py.getTestName(true), "")
    py.fixture.configureByFile("test.py")
    val target = gotoDeclaration()
    assertInstanceOf(PyTargetExpression::class.java, target)
    checkPyNotPyi(target?.containingFile)
  }

  // PY-38636
  @Test
  fun testStubInUserCode() {
    py.fixture.copyDirectoryToProject("importFile", "")
    py.fixture.configureByFile("test.py")
    py.runWithAdditionalClassEntryInSdkRoots(py.fixture.findFileInTempDir("addRoots")) {
      val target = gotoDeclaration()
      checkPyNotPyi(target?.containingFile)
    }
  }

  // PY-38636
  @Test
  fun testClassInPyiClassInPy() {
    py.fixture.copyDirectoryToProject(py.getTestName(true), "")
    py.fixture.configureByFile("test.py")
    val target = gotoDeclaration()
    assertInstanceOf(PyFunction::class.java, target)
    checkPyNotPyi(target?.containingFile)
  }

  // PY-54905
  @Test
  fun testGoToImplementationFunctionInPackageWithInitPy() {
    doTestGotoImplementationNavigatesToPyNotPyi()
  }

  // PY-54905
  @Test
  fun testGoToImplementationClassInPackageWithInitPy() {
    doTestGotoImplementationNavigatesToPyNotPyi()
  }

  // PY-54905 PY-54620
  @Test
  fun testGoToImplementationClassInPackageWithInitPyi() {
    doTestGotoImplementationNavigatesToPyNotPyi()
  }

  // PY-54905
  @Test
  fun testGoToImplementationFunctionInPyNotPyi() {
    doTestGotoImplementationNavigatesToPyNotPyi(2)
  }

  // PY-54905
  @Test
  fun testGoToImplementationNameReExportedThroughAssignmentInPyiStub() {
    doTestGotoImplementationNavigatesToPyNotPyi()
  }

  // PY-61740
  @Test
  fun testGoToDeclarationNameReExportedThroughAssignmentInPyiStub() {
    doTestGotoDeclarationNavigatesToPyNotPyi()
  }

  // PY-61740
  @Test
  fun testGoToDeclarationNameReExportedThroughAssignmentInPyiStubTwice() {
    doTestGotoDeclarationNavigatesToPyNotPyi()
  }

  // PY-54905
  @Test
  fun testGoToImplementationFunctionOverrides() {
    doTestGotoImplementationNavigatesToPyNotPyi(2)
  }

  // PY-54905
  @Test
  fun testGoToImplementationClassInherits() {
    doTestGotoImplementationNavigatesToPyNotPyi(2)
  }

  // PY-61740
  @Test
  fun testGoToDeclarationClassInPackageWithInitPyi() {
    doTestGotoDeclarationNavigatesToPyNotPyi()
  }

  // PY-63372
  @Test
  fun testGotoDeclarationOrUsagesOnNewStyleTypeAliasDefinitionShowsUsages() {
    doTestGotoDeclarationOrUsagesOutcome(GTDUOutcome.SU,
                                         """
                                           type Al<caret>ias[T] = dict[str, T]
                                           x: Alias
                                           """)
  }

  // PY-51687
  @Test
  fun testNavigationToTypedDictClass() {
    py.fixture.configureByText(
      "a.py",
      "from typing import TypedDict\n" +
      "\n" +
      "\n" +
      "class Foo(TypedDict):\n" +
      "    bar: int\n" +
      "    baz: str\n" +
      "\n" +
      "\n" +
      "f = F<caret>oo(bar=1, baz=\"baz\")"
    )
    timeoutRunBlocking {
      readAction {
        val target = PyTypedDictGoToDeclarationProvider().getGotoDeclarationTarget(py.getElementAtCaret(), py.fixture.editor)
        assertInstanceOf(PyClass::class.java, target)
        assertEquals("Foo", (target as PyClass).name)
      }
    }
  }

  // PY-80432
  @Test
  fun testGoToCollectionsAbc() {
    // ensure that `collections.abc` navigates to `_collections_abc.py`, not `collections/abc.pyi`
    py.runWithAdditionalFileInLibDir("_collections_abc.py", "class Mapping: ...") {
      py.fixture.configureByFile(py.getTestName(true) + "/test.py")
      val target = gotoDeclaration()
      assertNotNull(target)
      assertEquals("_collections_abc.py", target!!.containingFile.name)
    }
  }

  // PY-38169
  @Test
  fun testGoToRealDefinitionNotTypeshed() {
    // ensure that `collections.abc.Mapping` navigates to `_collections_abc.py`, not `typing.pyi`
    py.runWithAdditionalFileInLibDir("_collections_abc.py", "class Mapping: ...") {
      py.fixture.configureByFile(py.getTestName(true) + "/test.py")
      val target = gotoDeclaration()
      assertNotNull(target)
      assertEquals("_collections_abc.py", target!!.containingFile.name)
    }
  }

  @TestFor(issues = ["PY-90908"])
  @Test
  fun `test gtd on collections abc Callable in import goes to _collections_abc`() {
    assertGotoCollectionsAbcCallable("""
      from collections.abc import Calla<caret>ble
    """.trimIndent())
  }

  @TestFor(issues = ["PY-90908"])
  @Test
  fun `test gtd on collections abc Callable in annotation goes to _collections_abc`() {
    assertGotoCollectionsAbcCallable("""
      from collections.abc import Callable

      f: Calla<caret>ble
    """.trimIndent())
  }

  @TestFor(issues = ["PY-90908"])
  @Test
  fun `test gtd on typing Callable goes to _collections_abc`() {
    py.runWithAdditionalFileInLibDir("typing.py", "Callable = object()") {
      assertGotoCollectionsAbcCallable("""
        from typing import Calla<caret>ble
      """.trimIndent())
    }
  }

  private fun assertGotoCollectionsAbcCallable(text: String) {
    py.runWithAdditionalFileInLibDir("_collections_abc.py", "class Callable: ...") {
      py.fixture.configureByText("test.py", text)
      val target = gotoDeclaration()
      timeoutRunBlocking {
        readAction {
          val targetClass = assertInstanceOf(PyClass::class.java, target)
          assertEquals("Callable", targetClass.name)
          assertEquals("_collections_abc.py", targetClass.containingFile.name)
        }
      }
    }
  }

  @TestFor(issues = ["PY-90908"])
  @Test
  fun `test gtd on typing name without a redirection goes to typing py`() {
    py.runWithAdditionalFileInLibDir("typing.py", "Union = object()") {
      assertGotoTypingPyTarget("Union", """
        from typing import Un<caret>ion
      """.trimIndent())
    }
  }

  @TestFor(issues = ["PY-90908"])
  @Test
  fun `test gtd on typing Deque with a skeleton of _collections goes to typing py`() {
    py.runWithAdditionalFileInLibDir("typing.py", "Deque = object()") {
      py.runWithAdditionalFileInSkeletonDir("_collections.py", "class deque: ...") {
        assertGotoTypingPyTarget("Deque", """
          from typing import Deque

          d: De<caret>que[int]
        """.trimIndent())
      }
    }
  }

  @TestFor(issues = ["PY-90908"])
  @Test
  fun `test gtd on typing DefaultDict without _collections goes to typing py`() {
    py.runWithAdditionalFileInLibDir("typing.py", "DefaultDict = object()") {
      assertGotoTypingPyTarget("DefaultDict", """
        from typing import DefaultDict

        d: Default<caret>Dict[str, int]
      """.trimIndent())
    }
  }

  private fun assertGotoTypingPyTarget(name: String, text: String) {
    py.fixture.configureByText("test.py", text)
    val target = gotoDeclaration()
    timeoutRunBlocking {
      readAction {
        val targetExpression = assertInstanceOf(PyTargetExpression::class.java, target)
        assertEquals(name, targetExpression.name)
        assertEquals("typing.py", targetExpression.containingFile.name)
      }
    }
  }

  // PY-80931
  @Test
  fun testUnionAttribute() {
    val (a, b) = checkMulti(
      """
        class A:
            x: int
        class B:
            x: int
        class C:
            x: int
        ab: A | B
        ab.<caret>x
        """.trimIndent(),
      2,
    )

    timeoutRunBlocking {
      readAction {
        assertInstanceOf<PyTargetExpression>(a)
        assertEquals("A", a.parentOfType<PyClass>()!!.name)

        assertInstanceOf<PyTargetExpression>(b)
        assertEquals("B", b.parentOfType<PyClass>()!!.name)
      }
    }
  }

  // PY-53288
  @Test
  fun testOperators() {
    val (a, b) = checkMulti(
      """
        class A:
            def __add__(self, other): ...
            def __radd__(self, other): ...
        class B:
            def __add__(self, other): ...
            def __radd__(self, other): ...
        A() +<caret> B()
      """.trimIndent(),
      2,
    )

    timeoutRunBlocking {
      readAction {
        assertInstanceOf<PyFunction>(a)
        assertEquals("__add__", a.name)
        assertEquals("A", a.parentOfType<PyClass>()!!.name)

        assertInstanceOf<PyFunction>(b)
        assertEquals("__radd__", b.name)
        assertEquals("B", b.parentOfType<PyClass>()!!.name)

      }
    }
  }

  // PY-81789
  @Test
  fun `test import isn't declaration and only one from other file`() {
    py.runWithAdditionalFileInLibDir(
      "a.py",
      """
      a = 1
      a = 2""".trimIndent()
    ) {
      val (a) = checkMulti(
        """
        from a import a
        
        <caret>a
        """.trimIndent(),
        1
      )

      assertInstanceOf<PyTargetExpression>(a)
    }
  }

  // PY-82962
  @Test
  fun testGoToDeclarationOnNewTypeConstructorCall() {
    py.fixture.configureByText(
      "a.py",
      """
      from typing import NewType
      
      JobId = NewType("JobId", str)
      
      def f():
          x = Jo<caret>bId("1")
      """.trimIndent()
    )
    val target = gotoDeclaration()
    timeoutRunBlocking {
      readAction {
        val targetExpr = assertInstanceOf(PyTargetExpression::class.java, target)
        assertEquals("JobId", targetExpr.name)
      }
    }
  }

  // PY-82962
  @Test
  fun testGoToDeclarationOnCollectionsNamedTupleConstructorCall() {
    py.fixture.configureByText(
      "a.py",
      """
      from collections import namedtuple

      Point = namedtuple("Point", ["x", "y"]) 

      def f():
          p = Po<caret>int(1, 2)
      """.trimIndent()
    )
    val target = gotoDeclaration()
    timeoutRunBlocking {
      readAction {
        val targetExpr = assertInstanceOf(PyTargetExpression::class.java, target)
        assertEquals("Point", targetExpr.name)
      }
    }
  }

  // PY-82962
  @Test
  fun testGoToDeclarationOnTypingNamedTupleConstructorCall() {
    py.fixture.configureByText(
      "a.py",
      """
      from typing import NamedTuple

      Point = NamedTuple("Point", [("x", int), ("y", int)])

      def f():
          p = Po<caret>int(1, 2)
      """.trimIndent()
    )
    val target = gotoDeclaration()
    timeoutRunBlocking {
      readAction {
        val targetExpr = assertInstanceOf(PyTargetExpression::class.java, target)
        assertEquals("Point", targetExpr.name)
      }
    }
  }

  // PY-82962
  @Test
  fun testGoToDeclarationOnTypedDictConstructorCall() {
    py.fixture.configureByText(
      "a.py",
      """
      from typing import TypedDict

      Movie = TypedDict("Movie", {"name": str})

      def f():
          m = Mo<caret>vie(name="x")
      """.trimIndent()
    )
    val target = gotoDeclaration()
    timeoutRunBlocking {
      readAction {
        val targetExpr = assertInstanceOf(PyTargetExpression::class.java, target)
        assertEquals("Movie", targetExpr.name)
      }
    }
  }

  // PY-82962
  @Test
  fun testGoToDeclarationOnEnumConstructorCall() {
    py.fixture.configureByText(
      "a.py",
      """
      from enum import Enum

      Color = Enum("Color", "RED GREEN")

      def f():
          c = Co<caret>lor(1)
      """.trimIndent()
    )
    val target = gotoDeclaration()
    timeoutRunBlocking {
      readAction {
        val targetExpr = assertInstanceOf(PyTargetExpression::class.java, target)
        assertEquals("Color", targetExpr.name)
      }
    }
  }

  // PY-82962
  @Test
  fun testGoToDeclarationOnImportedCollectionsNamedTupleConstructorCall() {
    py.fixture.addFileToProject(
      "m.py",
      """
      from collections import namedtuple
      Point = namedtuple("Point", ["x", "y"]) 
      """.trimIndent()
    )
    py.fixture.configureByText(
      "main.py",
      """
      from m import Point

      def f():
          p = Po<caret>int(1, 2)
      """.trimIndent()
    )
    val target = gotoDeclaration()
    timeoutRunBlocking {
      readAction {
        val targetExpr = assertInstanceOf(PyTargetExpression::class.java, target)
        assertEquals("Point", targetExpr.name)
        assertEquals("m.py", targetExpr.containingFile.name)
      }
    }
  }

  @Test
  fun `test multi with pyi`() {
    py.fixture.copyDirectoryToProject("test_multi_with_pyi", "")
    val (stubbed, local) = checkMulti(
      """
      if bool():
          from stubbed import A
      else:
          class A:
              pass

      <caret>A
      """.trimIndent(),
      2
    )
    timeoutRunBlocking {
      readAction {
        checkPyNotPyi(stubbed.containingFile)
        assertEquals("stubbed.py", stubbed.containingFile.name)

        checkPyNotPyi(local.containingFile)
        assertEquals("test.py", local.containingFile.name)
      }
    }
  }

  @TestFor(issues = ["PY-85012"])
  @Test
  fun `test gtd for local variable`() {
    val (result) = checkMulti(
      """
      a = 1
      if bool():
          a = 2
      <caret>a
    """.trimIndent(),
      1,
    )
    assertEquals("a = 2", timeoutRunBlocking { readAction { result.parent.text } })
  }

  @TestFor(issues=["PY-82222"])
  @Test
  fun `test gtd prefer pyi over skeleton`() {
    py.fixture.configureByText("a.py", "in<caret>t")
    val target = gotoDeclaration()
    assertNotNull(target)

    val containingFile = target!!.containingFile

    // Should navigate to .pyi file (typeshed), not .py skeleton file
    assertTrue(containingFile is PyiFile)
    assertEquals("builtins.pyi", containingFile.name)
  }

  private fun doTestGotoDeclarationNavigatesToPyNotPyi() {
    py.fixture.copyDirectoryToProject(py.getTestName(true), "")
    py.fixture.configureByFile("test.py")
    val target = gotoDeclaration()
    checkPyNotPyi(timeoutRunBlocking { readAction { target!!.containingFile } })
  }

  private fun gotoDeclaration(): PsiElement? = timeoutRunBlocking {
    readAction { PyGotoDeclarationHandler().getGotoDeclarationTarget(py.getElementAtCaret(), py.fixture.editor) }
  }

  private fun doTestGotoImplementationNavigatesToPyNotPyi(numTargets: Int = 1) {
    py.fixture.copyDirectoryToProject(py.getTestName(true), "")
    py.fixture.configureByFile("test.py")
    timeoutRunBlocking {
      withContext(Dispatchers.EDT) {
        val gotoData = CodeInsightTestUtil.gotoImplementation(py.fixture.editor, py.fixture.file)
        assertEquals(numTargets, gotoData.targets.size)
        for (target in gotoData.targets) {
          checkPyNotPyi(target.containingFile)
        }
      }
    }
  }

  private fun doTestGotoDeclarationOrUsagesOutcome(expectedOutcome: GTDUOutcome, text: String) {
    py.fixture.configureByText("a.py", text)
    val caretOffset = timeoutRunBlocking { readAction { py.fixture.caretOffset } }
    val actualOutcome = GotoDeclarationOrUsageHandler2.testGTDUOutcomeInNonBlockingReadAction(py.fixture.editor, py.fixture.file,
                                                                                              caretOffset)
    assertEquals(expectedOutcome, actualOutcome)
  }

  private fun configureByDir(dirName: String) {
    py.fixture.copyDirectoryToProject(dirName, "")
    py.fixture.configureByFile("test.py")
    assertTrue(timeoutRunBlocking { readAction { py.fixture.elementAtCaret } } is PyiFile)
  }

  private fun checkMulti(text: String, expectedSize: Int?): List<PsiElement> {
    py.fixture.configureByText("test.py", text)
    return timeoutRunBlocking {
      readAction {
        PyGotoDeclarationHandler()
          .getGotoDeclarationTargets(py.getElementAtCaret(), -1, py.fixture.editor)!!
          .toList()
      }
    }
      .also {
        if (expectedSize != null) assertEquals(expectedSize, it.size)
      }
  }

  private fun checkPyNotPyi(file: PsiElement?) {
    assertTrue(file is PyFile)
    assertTrue(file !is PyiFile)
  }
}
