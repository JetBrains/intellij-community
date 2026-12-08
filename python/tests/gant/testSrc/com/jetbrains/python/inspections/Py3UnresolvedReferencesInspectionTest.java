// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections;

import com.intellij.idea.TestFor;
import com.intellij.lang.FileASTNode;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.util.QualifiedName;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.RegistryKey;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyInspectionTestFixture;
import com.jetbrains.python.inspections.unresolvedReference.PyUnresolvedReferencesInspection;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.resolve.PyResolveImportUtil;
import com.jetbrains.python.psi.stubs.PyClassNameIndex;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.lang.ref.Reference;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import static com.jetbrains.python.fixtures.PyInspectionTestFixtures.pyInspectionFixture;
import static com.jetbrains.python.fixtures.PyTestFixture.assertNotParsed;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * legacy suite. use `PyCodeInsightTestCase` suites instead
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.Inspections
@Layers.Functional
public class Py3UnresolvedReferencesInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyInspectionTestFixture> inspectionFixture =
    pyInspectionFixture(moduleFixture, PyUnresolvedReferencesInspection.class, List.of(), true, TEST_DIRECTORY);

  private static final String TEST_DIRECTORY = "inspections/PyUnresolvedReferencesInspection3K/";

  protected void doMultiFileTest(@NotNull String filename, @NotNull List<String> sourceRoots) {
    doMultiFileTest(inspectionFixture.get().getTestName(false), filename, sourceRoots);
  }

  protected void doMultiFileTest(@NotNull String testDirectory, @NotNull String filename, @NotNull List<String> sourceRoots) {
    CodeInsightTestFixture myFixture = inspectionFixture.get().getFixture();
    myFixture.copyDirectoryToProject(TEST_DIRECTORY + testDirectory, "");
    final Module module = myFixture.getModule();
    for (String root : sourceRoots) {
      PsiTestUtil.addSourceRoot(module, myFixture.findFileInTempDir(root));
    }
    try {
      final PsiFile currentFile = myFixture.configureFromTempProjectFile(filename);
      myFixture.enableInspections(inspectionFixture.get().getInspectionClass());
      myFixture.checkHighlighting(true, false, true);
      inspectionFixture.get().assertProjectFilesNotParsed(currentFile);
      inspectionFixture.get().assertSdkRootsNotParsed(currentFile);
    }
    finally {
      for (String root : sourceRoots) {
        PsiTestUtil.removeSourceRoot(module, myFixture.findFileInTempDir(root));
      }
    }
  }

  @Test
  public void testNamedTuple() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testNamedTupleAssignment() {
    inspectionFixture.get().doMultiFileTest("a.py");
  }

  // TODO: Currently there are no stubs for namedtuple() in the base classes list and no indicators for forcing stub->AST
  public void _testNamedTupleBaseStub() {
    inspectionFixture.get().doMultiFileTest("a.py");
  }

  // PY-10208
  @Test
  public void testMetaclassMethods() {
    inspectionFixture.get().doTest();
  }

  // PY-19702
  @Test
  public void testMetaclassAttribute() {
    inspectionFixture.get().doTest();
  }

  // PY-19702
  @Test
  public void testNonexistentMetaclassAttribute() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testMetaclassStub() {
    inspectionFixture.get().doMultiFileTest("a.py");
    final Project project = inspectionFixture.get().getFixture().getProject();
    Collection<PyClass> classes = ReadAction.computeBlocking(() -> PyClassNameIndex.find("M", project, GlobalSearchScope.allScope(project)));
    for (PyClass cls : classes) {
      final PsiFile file = cls.getContainingFile();
      if (file instanceof PyFile) {
        assertNotParsed(file);
      }
    }
  }

  // PY-9011
  @Test
  public void testDatetimeDateAttributesOutsideClass() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testObjectNewAttributes() {
    inspectionFixture.get().doTest();
  }

  @Test
  public void testEnumMemberAttributes() {
    inspectionFixture.get().doMultiFileTest("a.py");
  }

  // PY-12864
  @Test
  public void testAttributesOfUnresolvedTypeFile() {
    inspectionFixture.get().doTest();
  }

  // PY-14385
  @Test
  public void testNotImportedSubmodulesOfNamespacePackage() {
    inspectionFixture.get().doMultiFileTest("main.py");
  }

  // PY-15017
  @Test
  public void testClassLevelReferenceInMethodAnnotation() {
    inspectionFixture.get().doTest();
  }

  // PY-17841
  @Test
  public void testTypingParameterizedTypeIndexing() {
    inspectionFixture.get().doTest();
  }

  // PY-17841
  @Test
  public void testMostDerivedMetaClass() {
    inspectionFixture.get().doTest();
  }

  // PY-17841
  @Test
  public void testNoMostDerivedMetaClass() {
    inspectionFixture.get().doTest();
  }

  // PY-19028
  @Test
  public void testDecodeBytesAfterSlicing() {
    inspectionFixture.get().doTest();
  }

  // PY-13734
  @Test
  public void testDunderClass() {
    inspectionFixture.get().doTest();
  }

  // PY-19085
  @Test
  public void testReAndRegexFullmatch() {
    inspectionFixture.get().doTest();
  }

  // PY-19775
  @Test
  public void testAsyncInitMethod() {
    inspectionFixture.get().doTest();
  }

  // PY-19691
  @Test
  public void testNestedPackageNamedAsSourceRoot() {
    doMultiFileTest("a.py", Collections.singletonList("lib1"));
  }


  //PY-28383
  @Test
  public void testNamespacePackageInMultipleRoots() {
    doMultiFileTest("a.py", Arrays.asList("root1/src", "root2/src"));
  }

  // PY-18972
  @Test
  public void testReferencesInFStringLiterals() {
    inspectionFixture.get().doTest();
  }

  // PY-11208
  @Test
  public void testMockPatchObject() {
    inspectionFixture.get().runWithAdditionalClassEntryInSdkRoots(
      inspectionFixture.get().getTestDirectoryPath() + "/lib",
      () -> {
        final PsiFile file = inspectionFixture.get().getFixture().configureByFile(inspectionFixture.get().getTestDirectoryPath() + "/a.py");
        inspectionFixture.get().configureInspection();
        inspectionFixture.get().assertSdkRootsNotParsed(file);
      }
    );
  }

  // PY-22525
  @Test
  public void testTypingIterableDunderGetItem() {
    inspectionFixture.get().doTest();
  }

  // PY-22642
  @Test
  public void testTypingGenericDunderGetItem() {
    inspectionFixture.get().doTest();
  }

  // PY-27102
  @Test
  public void testTypingGenericIndirectInheritorGetItem() {
    inspectionFixture.get().doTest();
  }

  // PY-28177
  @Test
  public void testTypingOpaqueNameDunderGetItem() {
    inspectionFixture.get().doTest();
  }

  // PY-21655
  @Test
  public void testUsageOfFunctionDecoratedWithAsyncioCoroutine() {
    inspectionFixture.get().doMultiFileTest("a.py");
  }

  // PY-21655
  @Test
  public void testUsageOfFunctionDecoratedWithTypesCoroutine() {
    inspectionFixture.get().doMultiFileTest("a.py");
  }

  // PY-22899, PY-22937
  @Test
  public void testCallTypeGetAttributeAndSetAttrInInheritor() {
    inspectionFixture.get().doTest();
  }

  // PY-8936
  @Test
  public void testDescriptorAttribute() {
    inspectionFixture.get().doTest();
  }

  // PY-13273
  @Test
  public void testComprehensionInDecorator() {
    inspectionFixture.get().doTest();
  }

  // PY-28406
  @Test
  public void testFromNamespacePackageImportInManySourceRoots() {
    doMultiFileTest("a.py", Arrays.asList("root1", "root2"));
  }

  @Test
  public void testNamespacePackageRedundantUnion() {
    doMultiFileTest("a.py", Arrays.asList("root1", "root2"));
  }

  // PY-18629
  @Test
  public void testPreferImportedModuleOverNamespacePackage() {
    inspectionFixture.get().doMultiFileTest();
  }

  // PY-92766
  // An absolute resolve of `c` fills the path cache before the import resolves.
  @Test
  public void testPreferImportedModuleOverNamespacePackageAfterAbsoluteResolve() {
    CodeInsightTestFixture myFixture = inspectionFixture.get().getFixture();
    myFixture.copyDirectoryToProject(TEST_DIRECTORY + "PreferImportedModuleOverNamespacePackage", "");
    PsiFile currentFile = myFixture.configureFromTempProjectFile("a.py");
    ReadAction.computeBlocking(() -> PyResolveImportUtil.resolveQualifiedName(QualifiedName.fromDottedString("c"),
                                                                              PyResolveImportUtil.fromFoothold(currentFile)));
    myFixture.enableInspections(inspectionFixture.get().getInspectionClass());
    myFixture.checkHighlighting(true, false, true);
  }

  // PY-27964
  @Test
  public void testUsingFunctoolsSingledispatch() {
    inspectionFixture.get().doTest();
  }

  // PY-27866
  @Test
  public void testUnionOwnSlots() {
    inspectionFixture.get().doTestByText("""
                   from typing import Union

                   class A:
                       __slots__ = ['x']

                   class B:
                       __slots__ = ['y']
                      \s
                   def foo(ab: Union[A, B]):
                       print(ab.x)""");
  }

  // PY-37755 PY-2700
  @Test
  public void testGlobalAndNonlocalUnresolvedAttribute() {
    inspectionFixture.get().doTest();
  }

  // PY-44974
  @Test
  public void testNoInspectionInBitwiseOrUnionNoneInt() {
    inspectionFixture.get().doTestByText("print(None | int)");
  }

  // PY-44974
  @Test
  public void testNoInspectionInBitwiseOrUnionIntNone() {
    inspectionFixture.get().doTestByText("print(int | None)");
  }

  // PY-44974
  @Test
  public void testNoInspectionInBitwiseOrUnionIntStrNone() {
    inspectionFixture.get().doTestByText("print(int | str | None)");
  }

  // PY-44974
  @Test
  public void testNoInspectionInBitwiseOrUnionNoneParIntStr() {
    inspectionFixture.get().doTestByText("print(None | (int | str))");
  }

  // PY-44974
  @Test
  public void testNoInspectionInBitwiseOrUnionWithParentheses() {
    inspectionFixture.get().doTestByText("bar: int | ((list | dict) | (float | str)) = \"\"");
  }

  @Test
  public void testClassLevelDunderAll() {
    inspectionFixture.get().doMultiFileTest("a.py");
  }

  // PY-50885
  @Test
  public void testNamespacePackageReferenceInDocstringType() {
    inspectionFixture.get().doMultiFileTest();
  }

  // PY-46257
  @Test
  public void testNoWarningForTypeGetItem() {
    inspectionFixture.get().doTestByText("expr: type[str]");
  }

  // PY-35190
  @Test
  public void testABCMetaRegisterMethod() {
    inspectionFixture.get().doTestByText("""
                 from abc import ABCMeta
                 
                 class MyABC(metaclass=ABCMeta):
                     pass
                 
                 MyABC.register(str)
                 """);
  }

  // PY-54356
  @Test
  public void testDunderOrResolvedForTypingCallable() {
    inspectionFixture.get().doTestByText("""
                   from typing import Any, Callable
                   class C:
                       def a_method(self, key: str, decoder: Callable | None = None) -> Any | None:
                           pass
                   """);
  }

  // PY-77168
  @Test
  public void testReferenceFromUnderUnmatchedVersionCheck() {
    inspectionFixture.get().runWithLanguageLevel(LanguageLevel.PYTHON312, () -> {
      inspectionFixture.get().doTestByText("""
                     import sys
                     from typing import overload
                     
                     Alias = int
                     if sys.version_info < (3, 9):
                         @overload
                         def f() -> Alias:
                             ...
                   
                     
                         import enum
                         enum
                     
                     
                         class MyClass:
                             ...
                     
                         var1: MyClass
                         var1
                     
                     
                     if sys.version_info < (3, 7):
                         var1
                         var2: MyClass
                     
                     if sys.version_info >= (3, 11):
                         <error descr="Unresolved reference 'f'">f</error>()
                     
                         <error descr="Unresolved reference 'enum'">enum</error>
                     
                         var3: <error descr="Unresolved reference 'MyClass'">MyClass</error>
                     """);
    });
  }

  @Test
  public void testNewTypeCannotBeGeneric() {
    inspectionFixture.get().doTestByText("""
                 from typing import NewType
                 
                 A = NewType("A", list)
                 a: A<warning>[</warning>int]
                 """);
  }

  // PY-76895
  @Test
  public void testUnresolvedReferenceReportedIfTypeVarHasBound() {
    inspectionFixture.get().doTestByText("""
                 from typing import TypeVar, Generic
                 T = TypeVar("T", bound=str)
                 class Test(Generic[T]):
                    def foo(self, x: T):
                        x.capitalize()
                        x.<warning descr="Cannot find reference 'is_integer' in 'T'">is_integer</warning>()  # E
                 """);
    inspectionFixture.get().doTestByText("""
                 class Test[T: str]:
                     def foo(self, x: T):
                         x.capitalize()
                         x.<warning descr="Cannot find reference 'is_integer' in 'T'">is_integer</warning>()  # E
                 """);
  }

  // PY-76895
  @Test
  public void testUnresolvedReferenceReportedIfTypeVarHasConstraints() {
    inspectionFixture.get().doTestByText("""
                 from typing import TypeVar, Generic
                 T = TypeVar("T", int, str)
                 class Test(Generic[T]):
                    def foo(self, x: T):
                        x.capitalize() # OK
                        x.is_integer()  # OK
                        x.<warning descr="Cannot find reference 'hex' in 'T'">hex</warning>()  # E
                 """);
    inspectionFixture.get().doTestByText("""
                 class Test[T: (str, int)]:
                     def foo(self, x: T):
                         x.capitalize() # OK
                         x.is_integer()  # OK
                         x.<warning descr="Cannot find reference 'hex' in 'T'">hex</warning>()  # E
                 """);

  }

  // PY-76895
  @Test
  public void testUnresolvedReferenceReportedIfTypeVarHasDefault() {
    inspectionFixture.get().doTestByText("""
                 from typing import TypeVar, Generic
                 T = TypeVar("T", default=str)
                 class Test(Generic[T]):
                    def foo(self, x: T):
                        x.capitalize()
                        x.<warning descr="Cannot find reference 'is_integer' in 'T'">is_integer</warning>()  # E
                 """);
    inspectionFixture.get().doTestByText("""
                 class Test[T = str]:
                     def foo(self, x: T):
                         x.capitalize() # OK
                         x.<warning descr="Cannot find reference 'is_integer' in 'T'">is_integer</warning>()  # E
                 """);
  }

  // PY-55691
  @Test
  public void testAttrsClassMembersProviderAttrsProperty() {
    inspectionFixture.get().runWithAdditionalClassEntryInSdkRoots("packages", () ->
      inspectionFixture.get().doTestByText(
          """
            import attrs
            
            @attrs.define
            class User:
                password: str
            
            User().__attrs_attrs__ # OK
            """)
    );
  }

  // PY-82699
  @Test
  public void testTypeParameterRebind() {
    inspectionFixture.get().doTestByText("""
                   def outer1[T]() -> None:
                       print(<error descr="Unresolved reference 'T'">T</error>)
                       T = 1
                   
                   def outer2[T]() -> None:
                       print(T)
                   """);
  }


  // PY-24834
  @Test
  public void testStrictUnionMemberAttributeAccess() {
    inspectionFixture.get().doTest();
  }

  // PY-24834
  @Test
  public void testStrictUnionMemberOperatorAccess() {
    inspectionFixture.get().doTest();
  }

  // PY-24834
  @Test
  public void testStrictUnionMemberExtendingAny() {
    inspectionFixture.get().doTest();
  }

  // PY-50642
  @Test
  public void testTypeChecking() {
    inspectionFixture.get().doTestByText("""
                   import typing
                   
                   if not typing.TYPE_CHECKING:
                       x: str = 'ab'
                   
                   class A:
                       if not typing.TYPE_CHECKING:
                           foo: int = -1
                       ...
                   
                   if not typing.TYPE_CHECKING:
                       _ = x
                       _ = A.foo
                   """);
  }

  // PY-83529
  @Test
  public void testPackageAttributeInPresenceOfBinarySkeleton() {
    inspectionFixture.get().runWithAdditionalClassEntryInSdkRoots(inspectionFixture.get().getTestDirectoryPath() + "/site-packages", () -> {
      inspectionFixture.get().runWithAdditionalClassEntryInSdkRoots(inspectionFixture.get().getTestDirectoryPath() + "/python_stubs", () -> {
        final PsiFile currentFile = inspectionFixture.get().getFixture().configureByFile(inspectionFixture.get().getTestDirectoryPath() + "/main.py");
        inspectionFixture.get().configureInspection();
        inspectionFixture.get().assertSdkRootsNotParsed(currentFile);
      });
    });
  }

  // PY-55589
  @Test
  public void testPartialStubPackageUser() {
    inspectionFixture.get().doMultiFileTest("a.py");
  }

  // PY-55589
  @Test
  public void testPartialStubPackageUserNested() {
    inspectionFixture.get().doMultiFileTest("a/b.py");
  }

  // PY-55589
  @Test
  public void testPartialStubPackageUserNestedWithSiblingStub() {
    inspectionFixture.get().doMultiFileTest("a/b.py");
  }

  // PY-55589
  @Test
  public void testPartialStubPackageUserNestedWithSiblingStubSourceRoot() {
    doMultiFileTest("PartialStubPackageUserNestedWithSiblingStub", "a/b.py", Collections.singletonList("mypackage-stubs"));
  }

  // PY-85880
  @Test
  public void testLiteralUnionInTuple() {
    inspectionFixture.get().doTestByText("""
                   from typing import Literal
                   
                   
                   def f(e: Literal[1, 2]):
                       _ = e in ()
                   """);
  }

  // PY-85941
  @Test
  public void testSuperCallResultAttributes() {
    inspectionFixture.get().doTestByText("""
                   from abc import ABC
                   
                   class A:
                       def do_smth(self):
                           print("Something from", self)
                   
                   class B(A, ABC):
                       def do_smth(self):
                           print("Something more from", self)
                           super().do_smth()
                           super().<warning descr="Cannot find reference 'non_existing' in 'UnsafeUnion[A, ABC]'">non_existing</warning>()
                   """);
  }

  // PY-76922
  @Test
  public void testIntersectionMemberAttributeAccess() {
    inspectionFixture.get().doTest();
  }

  // PY-86608
  @Test
  public void testFromImportComprehensionVariableLeak() {
    inspectionFixture.get().doMultiFileTest();
  }

  // PY-86608
  @Test
  public void testFromImportComprehensionVariableLeakUnstubbed() {
    doUnstubbedComprehensionVariableLeakTest("FromImportComprehensionVariableLeak");
  }

  @TestFor(issues = "PY-88569")
  @Test
  public void testFromImportWalrusComprehensionVariableLeak() {
    inspectionFixture.get().doMultiFileTest();
  }

  @TestFor(issues = "PY-88569")
  @Test
  public void testFromImportWalrusComprehensionVariableLeakUnstubbed() {
    doUnstubbedComprehensionVariableLeakTest("FromImportWalrusComprehensionVariableLeak");
  }

  private void doUnstubbedComprehensionVariableLeakTest(@NotNull String testDirName) {
    CodeInsightTestFixture myFixture = inspectionFixture.get().getFixture();
    String testDir = inspectionFixture.get().getTestCaseDirectory() + testDirName;
    myFixture.copyDirectoryToProject(testDir, "");
    PsiFile cPy = myFixture.configureFromTempProjectFile("c.py");

    FileASTNode cPyNode = cPy.getNode();
    assertTrue(cPyNode.isParsed());

    PsiFile aPy = myFixture.configureFromTempProjectFile("a.py");

    inspectionFixture.get().configureInspection();

    inspectionFixture.get().assertSdkRootsNotParsed(aPy);
    Reference.reachabilityFence(cPyNode);
  }

  // PY-87343
  @Test
  public void testNewTypeUnion() {
    inspectionFixture.get().doTestByText("""
                   from typing import NewType
                   
                   MyId = NewType("MyId", int)
                   
                   val: MyId | None = None
                   """);
  }

  // PY-89245
  @Test
  @RegistryKey(key = "python.use.better.control.flow.type.inference", value = "true")
  public void testFlakyLoop() {
    inspectionFixture.get().doTestByText("""
                   class ListNode:
                       def __init__(self, val=0, next=None):
                           self.val = val
                           self.next = next
                   
                   
                   def find_by_value(node: ListNode | None, val: int) -> ListNode | None:
                       while node is not None and node.val != val:
                           node = node.next
                       return node
                   """);
  }

  // PY-40883
  @Test
  public void testStrictClassAttributes() {
    inspectionFixture.get().doTest();
  }

  // PY-40883
  @Test
  public void testStrictClassAttributesOff() {
    CodeInsightTestFixture myFixture = inspectionFixture.get().getFixture();
    final PyUnresolvedReferencesInspection inspection = new PyUnresolvedReferencesInspection();
    inspection.strictClassAttributes = false;
    myFixture.enableInspections(inspection);
    myFixture.configureByFile(inspectionFixture.get().getTestCaseDirectory() + inspectionFixture.get().getTestName(true) + ".py");
    myFixture.checkHighlighting(true, false, true);
  }

  @TestFor(issues="PY-87799")
  @Test
  public void testStrictInstanceAttributes() {
    inspectionFixture.get().doTest();
  }

  @TestFor(issues="PY-87799")
  @Test
  public void testStrictInstanceAttributesOff() {
    CodeInsightTestFixture myFixture = inspectionFixture.get().getFixture();
    final PyUnresolvedReferencesInspection inspection = new PyUnresolvedReferencesInspection();
    inspection.strictInstanceAttributes = false;
    myFixture.enableInspections(inspection);
    myFixture.configureByFile(inspectionFixture.get().getTestCaseDirectory() + inspectionFixture.get().getTestName(true) + ".py");
    myFixture.checkHighlighting(true, false, true);
  }

  @TestFor(issues="PY-82245")
  @Test
  public void testStringInAnnotated() {
    inspectionFixture.get().doTestByText(
      """
        from typing import Annotated
        
        type A = Annotated[str, print(end="foo")]
        """
    );
  }

  @TestFor(issues="PY-91608")
  @Test
  public void testUnknownModuleInLazyModules() {
    inspectionFixture.get().doTest();
  }

}
