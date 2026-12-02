// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python

import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems

import com.intellij.codeInsight.navigation.actions.GotoDeclarationOrUsageHandler2
import com.intellij.codeInsight.navigation.actions.GotoDeclarationOrUsageHandler2.GTDUOutcome
import com.intellij.ide.util.gotoByName.GotoSymbolModel2
import com.intellij.idea.TestFor
import com.intellij.psi.PsiElement
import com.intellij.psi.util.parentOfType
import com.intellij.testFramework.fixtures.CodeInsightTestUtil
import com.jetbrains.python.codeInsight.PyTypedDictGoToDeclarationProvider
import com.jetbrains.python.fixtures.PyTestCase
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyTargetExpression
import com.jetbrains.python.psi.impl.PyGotoDeclarationHandler
import com.jetbrains.python.psi.impl.PyPsiUtils
import com.jetbrains.python.psi.types.TypeEvalContext
import com.jetbrains.python.pyi.PyiFile
import com.jetbrains.python.pyi.PyiUtil

@Subsystems.CodeInsight
@Components.Navigation
@Layers.Functional
class PyNavigationTest : PyTestCase() {

  // PY-35129
  fun testGoToDeclarationOnPyiFile() {
    configureByDir("onPyiFile")
    val target = gotoDeclaration()
    checkPyNotPyi(target)
  }

  // PY-35129
  fun testGoToImplementationOnPyiFile() {
    configureByDir("onPyiFile")
    val gotoData = CodeInsightTestUtil.gotoImplementation(myFixture.editor, myFixture.file)
    assertSize(1, gotoData.targets)
    checkPyNotPyi(gotoData.targets[0])
  }

  // PY-35129
  fun testGoToDeclarationForDirectory() {
    runWithAdditionalFileInLibDir("collections/__init__.py", "") {
      configureByDir(getTestName(true))
      val target = gotoDeclaration()
      checkPyNotPyi(target)
    }
  }

  fun testGoToClassField() {
    myFixture.configureByFile("${getTestName(true)}.py")
    val model = GotoSymbolModel2(myFixture.project, myFixture.testRootDisposable)
    val elements = model.getElementsByName("some_field", false, "")
    assertSize(1, elements)
    assertInstanceOf(elements.first(), PyTargetExpression::class.java)
    val expression = elements.first() as PyTargetExpression
    assertEquals("some_field", expression.name)
    assertNotNull(expression.containingClass)
    assertEquals("MyClass", expression.containingClass?.name)
  }

  // PY-42823
  fun testGotoDeclarationOrUsagesOnVariableDefinitionShowsUsages() {
    doTestGotoDeclarationOrUsagesOutcome(GTDUOutcome.SU,
                                         "v<caret>ar = 42\n" +
                                         "var = 'spam'\n" +
                                         "print(var)")
  }

  // PY-42823
  fun testGotoDeclarationOrUsagesOnVariableReassignmentNavigatesToDefinition() {
    doTestGotoDeclarationOrUsagesOutcome(GTDUOutcome.GTD,
                                         "var = 42\n" +
                                         "va<caret>r = 'spam'\n" +
                                         "print(var)")
  }

  // PY-42823
  fun testGotoDeclarationOrUsagesOnVariableUsageNavigatesToDefinition() {
    doTestGotoDeclarationOrUsagesOutcome(GTDUOutcome.GTD,
                                         "var = 42\n" +
                                         "var = 'spam'\n" +
                                         "print(va<caret>r)")
  }

  // PY-71972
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

  fun testGotoDeclarationOnInitialization() {
    myFixture.configureByText(
      "a.py",
      "class MyClass:\n" +
      "  pass\n" +
      "MyCla<caret>ss()"
    )
    val target = gotoDeclaration()
    assertInstanceOf(target, PyClass::class.java)
  }

  fun testGotoDeclarationOnInitializationWithDunderInit() {
    myFixture.configureByText(
      "a.py",
      "class MyClass:\n" +
      "  def __init__(self):\n" +
      "    pass\n" +
      "MyCla<caret>ss()"
    )
    val target = gotoDeclaration()
    assertInstanceOf(target, PyFunction::class.java)
  }

  fun testGotoDeclarationOnInitializationWithMetaclassDunderCall() {
    myFixture.configureByText(
      "a.py",
      "class MyMeta(type):\n" +
      "  def __call__(self, p1, p2):\n" +
      "    pass\n" +
      "class MyClass(metaclass=MyMeta):\n" +
      "  pass\n" +
      "MyCla<caret>ss()"
    )
    val target = gotoDeclaration()
    assertInstanceOf(target, PyClass::class.java)
  }

  fun testGotoDeclarationOnInitializationWithDunderInitAndMetaclassDunderCall() {
    myFixture.configureByText(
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
    assertInstanceOf(target, PyClass::class.java)
  }

  fun testGotoDeclarationOnInitializationWithDunderInitOverloads() {
    // go to the first overload

    myFixture.configureByText(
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
    assertEquals(PyNames.INIT, foo.name)

    val context = TypeEvalContext.codeAnalysis(myFixture.project, myFixture.file)
    PyiUtil
      .getOverloads(foo, context)
      .forEach { if (it !== foo) assertTrue(PyPsiUtils.isBefore(foo, it)) }
  }

  fun testGotoDeclarationOnInitializationWithDunderInitOverloadsAndImplementation() {
    // go to the implementation

    myFixture.configureByText(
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
    assertEquals(PyNames.INIT, foo.name)

    val context = TypeEvalContext.codeAnalysis(myFixture.project, myFixture.file)
    assertFalse(PyiUtil.isOverload(foo, context))
  }

  // PY-38636
  fun testClassInPyiAssignedToFunctionInPy() {
    myFixture.copyDirectoryToProject(getTestName(true), "")
    myFixture.configureByFile("test.py")
    val target = gotoDeclaration()
    assertInstanceOf(target, PyTargetExpression::class.java)
    checkPyNotPyi(target?.containingFile)
  }

  // PY-38636
  fun testStubInUserCode() {
    myFixture.copyDirectoryToProject("importFile", "")
    myFixture.configureByFile("test.py")
    runWithAdditionalClassEntryInSdkRoots(myFixture.findFileInTempDir("addRoots")) {
      val target = gotoDeclaration()
      checkPyNotPyi(target?.containingFile)
    }
  }

  // PY-38636
  fun testClassInPyiClassInPy() {
    myFixture.copyDirectoryToProject(getTestName(true), "")
    myFixture.configureByFile("test.py")
    val target = gotoDeclaration()
    assertInstanceOf(target, PyFunction::class.java)
    checkPyNotPyi(target?.containingFile)
  }

  // PY-54905
  fun testGoToImplementationFunctionInPackageWithInitPy() {
    doTestGotoImplementationNavigatesToPyNotPyi()
  }

  // PY-54905
  fun testGoToImplementationClassInPackageWithInitPy() {
    doTestGotoImplementationNavigatesToPyNotPyi()
  }

  // PY-54905 PY-54620
  fun testGoToImplementationClassInPackageWithInitPyi() {
    doTestGotoImplementationNavigatesToPyNotPyi()
  }

  // PY-54905
  fun testGoToImplementationFunctionInPyNotPyi() {
    doTestGotoImplementationNavigatesToPyNotPyi(2)
  }

  // PY-54905
  fun testGoToImplementationNameReExportedThroughAssignmentInPyiStub() {
    doTestGotoImplementationNavigatesToPyNotPyi()
  }

  // PY-61740
  fun testGoToDeclarationNameReExportedThroughAssignmentInPyiStub() {
    doTestGotoDeclarationNavigatesToPyNotPyi()
  }

  // PY-61740
  fun testGoToDeclarationNameReExportedThroughAssignmentInPyiStubTwice() {
    doTestGotoDeclarationNavigatesToPyNotPyi()
  }

  // PY-54905
  fun testGoToImplementationFunctionOverrides() {
    doTestGotoImplementationNavigatesToPyNotPyi(2)
  }

  // PY-54905
  fun testGoToImplementationClassInherits() {
    doTestGotoImplementationNavigatesToPyNotPyi(2)
  }

  // PY-61740
  fun testGoToDeclarationClassInPackageWithInitPyi() {
    doTestGotoDeclarationNavigatesToPyNotPyi()
  }

  // PY-63372
  fun testGotoDeclarationOrUsagesOnNewStyleTypeAliasDefinitionShowsUsages() {
    doTestGotoDeclarationOrUsagesOutcome(GTDUOutcome.SU,
                                         """
                                           type Al<caret>ias[T] = dict[str, T]
                                           x: Alias
                                           """)
  }

  // PY-51687
  fun testNavigationToTypedDictClass() {
    myFixture.configureByText(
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
    val target = PyTypedDictGoToDeclarationProvider().getGotoDeclarationTarget(elementAtCaret, myFixture.editor)
    assertInstanceOf(target, PyClass::class.java)
    assertEquals("Foo", (target as PyClass).name)
  }

  // PY-80432
  fun testGoToCollectionsAbc() {
    // ensure that `collections.abc` navigates to `_collections_abc.py`, not `collections/abc.pyi`
    runWithAdditionalFileInLibDir("_collections_abc.py", "class Mapping: ...") {
      myFixture.configureByFile(getTestName(true) + "/test.py")
      val target = gotoDeclaration()
      assertNotNull(target)
      assertEquals("_collections_abc.py", target!!.containingFile.name)
    }
  }

  // PY-38169
  fun testGoToRealDefinitionNotTypeshed() {
    // ensure that `collections.abc.Mapping` navigates to `_collections_abc.py`, not `typing.pyi`
    runWithAdditionalFileInLibDir("_collections_abc.py", "class Mapping: ...") {
      myFixture.configureByFile(getTestName(true) + "/test.py")
      val target = gotoDeclaration()
      assertNotNull(target)
      assertEquals("_collections_abc.py", target!!.containingFile.name)
    }
  }

  @TestFor(issues = ["PY-90908"])
  fun testGtdOnCollectionsAbcCallableInImportGoesToCollectionsAbc() {
    assertGotoCollectionsAbcCallable("""
      from collections.abc import Calla<caret>ble
    """.trimIndent())
  }

  @TestFor(issues = ["PY-90908"])
  fun testGtdOnCollectionsAbcCallableInAnnotationGoesToCollectionsAbc() {
    assertGotoCollectionsAbcCallable("""
      from collections.abc import Callable

      f: Calla<caret>ble
    """.trimIndent())
  }

  @TestFor(issues = ["PY-90908"])
  fun testGtdOnTypingCallableGoesToCollectionsAbc() {
    runWithAdditionalFileInLibDir("typing.py", "Callable = object()") {
      assertGotoCollectionsAbcCallable("""
        from typing import Calla<caret>ble
      """.trimIndent())
    }
  }

  private fun assertGotoCollectionsAbcCallable(text: String) {
    runWithAdditionalFileInLibDir("_collections_abc.py", "class Callable: ...") {
      myFixture.configureByText("test.py", text)
      val targetClass = assertInstanceOf(gotoDeclaration(), PyClass::class.java)
      assertEquals("Callable", targetClass.name)
      assertEquals("_collections_abc.py", targetClass.containingFile.name)
    }
  }

  @TestFor(issues = ["PY-90908"])
  fun testGtdOnTypingNameWithoutRedirectionGoesToTypingPy() {
    runWithAdditionalFileInLibDir("typing.py", "Union = object()") {
      assertGotoTypingPyTarget("Union", """
        from typing import Un<caret>ion
      """.trimIndent())
    }
  }

  @TestFor(issues = ["PY-90908"])
  fun testGtdOnTypingDequeWithSkeletonOfCollectionsGoesToTypingPy() {
    runWithAdditionalFileInLibDir("typing.py", "Deque = object()") {
      runWithAdditionalFileInSkeletonDir("_collections.py", "class deque: ...") {
        assertGotoTypingPyTarget("Deque", """
          from typing import Deque

          d: De<caret>que[int]
        """.trimIndent())
      }
    }
  }

  @TestFor(issues = ["PY-90908"])
  fun testGtdOnTypingDefaultDictWithoutCollectionsGoesToTypingPy() {
    runWithAdditionalFileInLibDir("typing.py", "DefaultDict = object()") {
      assertGotoTypingPyTarget("DefaultDict", """
        from typing import DefaultDict

        d: Default<caret>Dict[str, int]
      """.trimIndent())
    }
  }

  private fun assertGotoTypingPyTarget(name: String, text: String) {
    myFixture.configureByText("test.py", text)
    val targetExpression = assertInstanceOf(gotoDeclaration(), PyTargetExpression::class.java)
    assertEquals(name, targetExpression.name)
    assertEquals("typing.py", targetExpression.containingFile.name)
  }

  // PY-80931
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

    assertInstanceOf<PyTargetExpression>(a)
    assertEquals("A", a.parentOfType<PyClass>()!!.name)

    assertInstanceOf<PyTargetExpression>(b)
    assertEquals("B", b.parentOfType<PyClass>()!!.name)
  }

  // PY-53288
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

    assertInstanceOf<PyFunction>(a)
    assertEquals("__add__", a.name)
    assertEquals("A", a.parentOfType<PyClass>()!!.name)

    assertInstanceOf<PyFunction>(b)
    assertEquals("__radd__", b.name)
    assertEquals("B", b.parentOfType<PyClass>()!!.name)

  }

  // PY-81789
  fun `test import isn't declaration and only one from other file`() {
    runWithAdditionalFileInLibDir(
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
  fun testGoToDeclarationOnNewTypeConstructorCall() {
    myFixture.configureByText(
      "a.py",
      """
      from typing import NewType
      
      JobId = NewType("JobId", str)
      
      def f():
          x = Jo<caret>bId("1")
      """.trimIndent()
    )
    val target = gotoDeclaration()
    val targetExpr = assertInstanceOf(target, PyTargetExpression::class.java)
    assertEquals("JobId", targetExpr.name)
  }

  // PY-82962
  fun testGoToDeclarationOnCollectionsNamedTupleConstructorCall() {
    myFixture.configureByText(
      "a.py",
      """
      from collections import namedtuple

      Point = namedtuple("Point", ["x", "y"]) 

      def f():
          p = Po<caret>int(1, 2)
      """.trimIndent()
    )
    val target = gotoDeclaration()
    val targetExpr = assertInstanceOf(target, PyTargetExpression::class.java)
    assertEquals("Point", targetExpr.name)
  }

  // PY-82962
  fun testGoToDeclarationOnTypingNamedTupleConstructorCall() {
    myFixture.configureByText(
      "a.py",
      """
      from typing import NamedTuple

      Point = NamedTuple("Point", [("x", int), ("y", int)])

      def f():
          p = Po<caret>int(1, 2)
      """.trimIndent()
    )
    val target = gotoDeclaration()
    val targetExpr = assertInstanceOf(target, PyTargetExpression::class.java)
    assertEquals("Point", targetExpr.name)
  }

  // PY-82962
  fun testGoToDeclarationOnTypedDictConstructorCall() {
    myFixture.configureByText(
      "a.py",
      """
      from typing import TypedDict

      Movie = TypedDict("Movie", {"name": str})

      def f():
          m = Mo<caret>vie(name="x")
      """.trimIndent()
    )
    val target = gotoDeclaration()
    val targetExpr = assertInstanceOf(target, PyTargetExpression::class.java)
    assertEquals("Movie", targetExpr.name)
  }

  // PY-82962
  fun testGoToDeclarationOnEnumConstructorCall() {
    myFixture.configureByText(
      "a.py",
      """
      from enum import Enum

      Color = Enum("Color", "RED GREEN")

      def f():
          c = Co<caret>lor(1)
      """.trimIndent()
    )
    val target = gotoDeclaration()
    val targetExpr = assertInstanceOf(target, PyTargetExpression::class.java)
    assertEquals("Color", targetExpr.name)
  }

  // PY-82962
  fun testGoToDeclarationOnImportedCollectionsNamedTupleConstructorCall() {
    myFixture.addFileToProject(
      "m.py",
      """
      from collections import namedtuple
      Point = namedtuple("Point", ["x", "y"]) 
      """.trimIndent()
    )
    myFixture.configureByText(
      "main.py",
      """
      from m import Point

      def f():
          p = Po<caret>int(1, 2)
      """.trimIndent()
    )
    val target = gotoDeclaration()
    val targetExpr = assertInstanceOf(target, PyTargetExpression::class.java)
    assertEquals("Point", targetExpr.name)
    assertEquals("m.py", targetExpr.containingFile.name)
  }

  fun `test multi with pyi`() {
    myFixture.copyDirectoryToProject("test_multi_with_pyi", "")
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
    checkPyNotPyi(stubbed.containingFile)
    assertEquals("stubbed.py", stubbed.containingFile.name)

    checkPyNotPyi(local.containingFile)
    assertEquals("test.py", local.containingFile.name)
  }

  @TestFor(issues = ["PY-85012"])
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
    assertEquals("a = 2", result.parent.text)
  }

  @TestFor(issues=["PY-82222"])
  fun `test gtd prefer pyi over skeleton`() {
    myFixture.configureByText("a.py", "in<caret>t")
    val target = gotoDeclaration()
    assertNotNull(target)

    val containingFile = target!!.containingFile

    // Should navigate to .pyi file (typeshed), not .py skeleton file
    assertTrue(containingFile is PyiFile)
    assertEquals("builtins.pyi", containingFile.name)
  }

  private fun doTestGotoDeclarationNavigatesToPyNotPyi() {
    myFixture.copyDirectoryToProject(getTestName(true), "")
    myFixture.configureByFile("test.py")
    val target = gotoDeclaration()
    checkPyNotPyi(target!!.containingFile)
  }

  private fun gotoDeclaration(): PsiElement? {
    return PyGotoDeclarationHandler().getGotoDeclarationTarget(elementAtCaret, myFixture.editor)
  }

  private fun doTestGotoImplementationNavigatesToPyNotPyi(numTargets: Int = 1) {
    myFixture.copyDirectoryToProject(getTestName(true), "")
    myFixture.configureByFile("test.py")
    val gotoData = CodeInsightTestUtil.gotoImplementation(myFixture.editor, myFixture.file)
    assertSize(numTargets, gotoData.targets)
    for (target in gotoData.targets) {
      checkPyNotPyi(target.containingFile)
    }
  }

  private fun doTestGotoDeclarationOrUsagesOutcome(expectedOutcome: GTDUOutcome, text: String) {
    myFixture.configureByText("a.py", text)
    val actualOutcome = GotoDeclarationOrUsageHandler2.testGTDUOutcomeInNonBlockingReadAction(myFixture.editor, myFixture.file,
                                                                                              myFixture.caretOffset)
    assertEquals(expectedOutcome, actualOutcome)
  }

  private fun configureByDir(dirName: String) {
    myFixture.copyDirectoryToProject(dirName, "")
    myFixture.configureByFile("test.py")
    assertTrue(myFixture.elementAtCaret is PyiFile)
  }


  private fun checkMulti(text: String, expectedSize: Int?): List<PsiElement> {
    myFixture.configureByText("test.py", text)
    return PyGotoDeclarationHandler()
      .getGotoDeclarationTargets(elementAtCaret, -1, myFixture.editor)!!
      .toList()
      .also {
        if (expectedSize != null) assertSize(expectedSize, it)
      }
  }

  private fun checkPyNotPyi(file: PsiElement?) {
    assertTrue(file is PyFile)
    assertTrue(file !is PyiFile)
  }

  override fun getTestDataPath(): String {
    return super.getTestDataPath() + "/navigation"
  }
}
