// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.inspections.typeignore

import com.intellij.grazie.spellcheck.GrazieSpellCheckingInspection
import com.intellij.idea.TestFor
import com.intellij.psi.PsiFile
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PythonFileType
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.inspections.PyArgumentListInspection
import com.jetbrains.python.inspections.PyFinalInspection
import com.jetbrains.python.inspections.PyProtocolInspection
import com.jetbrains.python.inspections.PyRedeclarationInspection
import com.jetbrains.python.inspections.PyTypeCheckerInspection
import com.jetbrains.python.inspections.PyTypeHintsInspection
import com.jetbrains.python.inspections.PyTypedDictInspection
import com.jetbrains.python.inspections.unresolvedReference.PyUnresolvedReferencesInspection
import com.jetbrains.python.inspections.unusedLocal.PyUnusedLocalVariableInspection
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
@Subsystems.Inspections
@Layers.Functional
class TypeIgnoreInspectionSuppressorTest {
  private val py by pyTestFixture(moduleFixture)

  @Test
  fun testCaseInsensitiveness() {
    doTestByText("""
      def foo(x: str):
          print(x.bar) # TyPe: IGnore
    """)
  }

  @Test
  fun testWhitespacesInsensitiveness() {
    doTestByText("""
      def foo(x: str):
          print(x.bar) #type:    ignore    
    """)
  }

  @Test
  fun testPlainTextCommentAfterwards() {
    doTestByText("""
      def foo(x: str):
          print(x.bar) # type: ignore # plain text comment
    """)
  }

  @Test
  fun testPlainTextAfterwards() {
    doTestByText("""
      def foo(x: str):
          print(x.bar) # type: ignore plaintextnotcomment
    """)
  }

  @Test
  fun testSpaceAfterTypePrefix() {
    doTestByText("""
      def foo(x: str):
          print(x.<warning descr="Unresolved attribute reference 'bar' for class 'str'">bar</warning>) # type : ignore
    """)
  }

  @Test
  fun testTypeIgnoreD() {
    doTestByText("""
      def foo(x: str):
          print(x.<warning descr="Unresolved attribute reference 'bar' for class 'str'">bar</warning>) # type: <warning descr="Unresolved reference 'ignoreD'">ignoreD</warning>
    """)
  }

  @Test
  fun testWithNoqa() {
    py.fixture.enableInspections(GrazieSpellCheckingInspection::class.java)
    doTestByText("""
      def foo(x: str):
          print(x.bar + 'ajsd') # type: ignore # noqa
    """)
  }

  @Test
  fun testTwoCodes() {
    doTestByText("""
      def foo(x: str):
          print(x.bar) #type: ignore[foo , bar-baz]
    """)
  }

  @Test
  fun testTypeIgnoreCodesIgnoredCurrently() {
    doTestByText("""
      def foo(x: str):
          print(x.<warning descr="Unresolved attribute reference 'bar' for class 'str'">bar</warning>)
          print(x.bar)  # type: ignore
          print(x.bar)  # type: ignore[attr-defined]
          print(x.bar)  # type: ignore[call-arg]
          print(x.bar)  # type: ignore[whatever]
    """)
  }

  @Test
  fun testIgnoreType() {
    doTestByText("""
      print(2 + 'foo') # type: ignore
      print(2 + <warning descr="Expected type 'int', got 'Literal[\"foo\"]' instead">'foo'</warning>)
    """)
  }

  @Test
  fun testIgnoreUnresolvedReferenceAttribute() {
    doTestByText("""
      def foo(x: str):
          print(x.bar) # type: ignore
          print(x.<warning descr="Unresolved attribute reference 'bar' for class 'str'">bar</warning>)
    """)
  }

  @Test
  fun testIgnoreUnresolvedReferenceImport() {
    doTestByText("""
      import frobnicate  # type: ignore
      import <error descr="No module named 'frobnicate1'">frobnicate1</error>
    """)
  }

  @Test
  fun testTypeHint() {
    doTestByText("""
      class A:
        pass
    
      A.foo = 10 # type: ignore[attr-defined]
    """)
  }

  @Test
  fun testIgnoreUnexpectedArgument() {
    doTestByText("""
        def foo(s: str) -> None:
            print(s)

        foo('foo', 'bar')  # type: ignore
        foo('foo', <warning descr="Unexpected argument">'bar'</warning>)
    """)
  }

  @Test
  fun testIgnoreUnexpectedReturnType() {
    doTestByText("""
      def func(x: int) -> str:
          return x + 1  # type: ignore
          
      def func1(x: int) -> str:
          return <warning descr="Expected type 'str', got 'int' instead">x + 1</warning>
    """)
  }

  @Test
  fun testIgnoreRedeclaredWithoutUsage() {
    doTestByText("""
      class A:
          def __init__(self, x: int) -> None: ...

      class A:  # type: ignore
          def __init__(self, x: str) -> None: ...

      class <warning descr="Redeclared 'A' defined above without usage">A</warning>:
          def __init__(self, x: str) -> None: ...
    """)
  }

  @Test
  fun testIgnoreFinal() {
    doTestByText("""
      from typing_extensions import final
      @final
      class A:
          pass

      class B(A): # type: ignore
          pass

      class <warning descr="'A' is marked as '@final' and should not be subclassed">C</warning>(A):
          pass
    """)
  }

  @Test
  fun testIgnoreProtocol() {
    doTestByText("""
      from typing import NewType, Protocol

      class Id1(Protocol):
          code: int
      
      UserId1 = NewType('UserId1', Id1) # type: ignore
      UserId2 = NewType('UserId2', <warning descr="NewType cannot be used with protocol classes">Id1</warning>)
      """)
  }

  @Test
  fun testIgnoreTypedDict() {
    doTestByText("""
      from typing import TypedDict

      class Movie(TypedDict, metaclass=Meta): # type: ignore
          name: str
          
      class Movie1(TypedDict, <warning descr="Specifying a metaclass is not allowed in TypedDict">metaclass=<error descr="Unresolved reference 'Meta'">Meta</error></warning>):
          name: str
    """)
  }

  @Test
  fun testSpaceBeforeSquareBrackets() {
    doTestByText("""
      x: int = ""#type:ignore []      
    """.trimIndent())
  }

  @Test
  fun testNoSpaceAfterIgnore() {
    doTestByText("""#type: <warning descr="Unresolved reference 'ignore'">ignore</warning>#""")
  }

  @Test
  fun testTypeIgnoreAtFileLevel() {
    doTestByText("""
      # type:ignore
      x: int = ""
    """.trimIndent())
    doTestByText("""
      
      
      # some comment
      
      # some other comment
      
      # type:  ignore
      
      x: int = ""
    """.trimIndent())
    doTestByText("""
      ""${'"'}
      Non comment
      ""${'"'}
      
      # type:  ignore
      x: int = <warning>""</warning>
    """.trimIndent())
  }

  @TestFor(issues = ["PY-90290"])
  @Test
  fun testSpecificCodeSuppressesOnlyNamedInspection() {
    doTestByText("""
      def foo(x: str):
          print(2 + 'foo', x.<warning descr="Unresolved attribute reference 'bar' for class 'str'">bar</warning>)  # type: ignore[PyTypeChecker]
    """)
  }

  @TestFor(issues = ["PY-90290"])
  @Test
  fun testPyCharmNamespaceCodeEquivalentToBareCode() {
    doTestByText("""
      def foo(x: str):
          print(2 + 'foo', x.<warning descr="Unresolved attribute reference 'bar' for class 'str'">bar</warning>)  # type: ignore[pycharm:PyTypeChecker]
    """)
  }

  @TestFor(issues = ["PY-90290"])
  @Test
  fun testMultipleSpecificCodesSuppressEach() {
    doTestByText("""
      def foo(x: str):
          print(2 + 'foo', x.bar)  # type: ignore[PyTypeChecker, PyUnresolvedReferences]
    """)
  }

  @TestFor(issues = ["PY-90290"])
  @Test
  fun testBareIgnoreSuppressesNonTypeInspection() {
    py.fixture.enableInspections(PyUnusedLocalVariableInspection::class.java)
    doTestByText("""
      def foo():
          x = 1  # type: ignore
          <weak_warning descr="Local variable 'y' value is not used">y</weak_warning> = 1
    """)
  }

  @TestFor(issues = ["PY-90290"])
  @Test
  fun testForeignCodeSuppressesEveryInspection() {
    doTestByText("""
      print(2 + 'foo')  # type: ignore[attr-defined]
    """)
  }

  @TestFor(issues = ["PY-90290"])
  @Test
  fun testFileLevelSpecificCodeAppliesPreciselyFileWide() {
    doTestByText("""
      # type: ignore[PyUnresolvedReferences]
      def foo(x: str):
          print(x.bar)
          print(2 + <warning descr="Expected type 'int', got 'Literal[\"foo\"]' instead">'foo'</warning>)
    """)
  }

  // PY-90787: short codes inside brackets.

  @TestFor(issues = ["PY-90787"])
  @Test
  fun testGranularShortCodeSuppressesOnlyThatCategory() {
    doTestByText("""
      def foo(x: str):
          print(2 + 'foo', x.<warning descr="Unresolved attribute reference 'bar' for class 'str'">bar</warning>)  # type: ignore[unsupported-operator]
    """)
  }

  @TestFor(issues = ["PY-90787"])
  @Test
  fun testKebabAliasShortCodeSuppressesWholeInspection() {
    doTestByText("""
      def foo(x: str):
          print(2 + <warning descr="Expected type 'int', got 'Literal[\"foo\"]' instead">'foo'</warning>, x.bar)  # type: ignore[unresolved-references]
    """)
  }

  @TestFor(issues = ["PY-90787"])
  @Test
  fun testDifferentGranularShortCodeDoesNotSuppress() {
    doTestByText("""
      print(2 + <warning descr="Expected type 'int', got 'Literal[\"foo\"]' instead">'foo'</warning>)  # type: ignore[bad-return]
    """)
  }

  @TestFor(issues = ["PY-90787"])
  @Test
  fun testPyCharmNamespacedGranularShortCode() {
    doTestByText("""
      print(2 + 'foo')  # type: ignore[pycharm:unsupported-operator]
    """)
  }

  @TestFor(issues = ["PY-92114"])
  @Test
  fun testUnknownNamespacedCodeSuppressesNothing() {
    doTestByText("""
      print(2 + <warning descr="Expected type 'int', got 'Literal[\"foo\"]' instead">'foo'</warning>)  # type: ignore[pycharm:amongus]
    """)
  }

  /** A `Py` id that no loaded inspection owns targets only that id. It is not a blanket suppression. */
  @TestFor(issues = ["PY-92114"])
  @Test
  fun testNamespacedPyIdOfNoLoadedInspectionSuppressesNothingElse() {
    doTestByText("""
      print(2 + <warning descr="Expected type 'int', got 'Literal[\"foo\"]' instead">'foo'</warning>)  # type: ignore[pycharm:PyNotLoadedInspection]
    """)
  }

  // PY-90627: the `# pycharm: ignore[...]` directive.

  @TestFor(issues = ["PY-90627", "PY-90787"])
  @Test
  fun testPyCharmIgnoreDirectiveGranularCode() {
    doTestByText("""
      print(2 + 'foo')  # pycharm: ignore[unsupported-operator]
      print(2 + <warning descr="Expected type 'int', got 'Literal[\"foo\"]' instead">'foo'</warning>)
    """)
  }

  @TestFor(issues = ["PY-90627"])
  @Test
  fun testPyCharmIgnoreDirectiveWholeInspection() {
    doTestByText("""
      def foo(x: str):
          print(x.bar)  # pycharm: ignore[PyUnresolvedReferences]
          print(x.<warning descr="Unresolved attribute reference 'bar' for class 'str'">bar</warning>)
    """)
  }

  @TestFor(issues = ["PY-90627"])
  @Test
  fun testPyCharmIgnoreDirectiveAtFileLevel() {
    doTestByText("""
      # pycharm: ignore[PyUnresolvedReferences]
      def foo(x: str):
          print(x.bar)
          print(2 + <warning descr="Expected type 'int', got 'Literal[\"foo\"]' instead">'foo'</warning>)
    """)
  }

  private fun doTestByText(notTrimmedText: String) {
    val text = notTrimmedText.trimIndent()
    py.fixture.enableInspections(inspections)
    val currentFile: PsiFile = py.fixture.configureByText(PythonFileType.INSTANCE, text)
    py.fixture.checkHighlighting()
    py.assertSdkRootsNotParsed(currentFile)
  }

  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
    private val inspections = listOf(PyUnresolvedReferencesInspection::class.java,
                                     PyTypeHintsInspection::class.java,
                                     PyTypeCheckerInspection::class.java,
                                     PyArgumentListInspection::class.java,
                                     PyRedeclarationInspection::class.java,
                                     PyFinalInspection::class.java,
                                     PyProtocolInspection::class.java,
                                     PyTypedDictInspection::class.java)
  }
}