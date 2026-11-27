// Copyright 2000-2017 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.inspections;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PyPsiBundle;
import com.jetbrains.python.PythonFileType;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyInspectionTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.types.TypeEvalContext;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;

import static com.jetbrains.python.fixtures.PyInspectionTestFixtures.pyInspectionFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/PyDunderSlotsInspection")
@Subsystems.Inspections
@Layers.Functional
public class PyDunderSlotsInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyInspectionTestFixture> inspection = pyInspectionFixture(moduleFixture, PyDunderSlotsInspection.class);

  // PY-12773
  @Test
  public void testClassAttrAssignmentAndSlots() {
    doTestPy2();
    doTest();
  }

  // PY-12773
  @Test
  public void testClassAttrAssignmentAndSlotsWithDict() {
    doTestPy2();
    doTest();
  }

  // PY-12773
  @Test
  public void testClassAttrAssignmentAndSlotsWithAttrPy2() {
    doTestPy2();
  }

  // PY-12773
  @Test
  public void testClassAttrAssignmentAndSlotsWithAttrPy3() {
    doTest();
  }

  // PY-12773
  @Test
  public void testInheritedClassAttrAssignmentAndInheritedSlots() {
    doTestPy2();
    doTest();
  }

  // PY-12773
  @Test
  public void testClassAttrAssignmentAndInheritedSlots() {
    doTestPy2();
    doTest();
  }

  // PY-12773
  @Test
  public void testInheritedClassAttrAssignmentAndOwnSlots() {
    doTestPy2();
    doTest();
  }

  // PY-12773
  @Test
  public void testClassAttrAssignmentAndOwnSlotsAndEmptyParent() {
    doTestPy2();
    doTest();
  }

  // PY-12773
  @Test
  public void testClassAttrAssignmentAndOwnAndInheritedSlots() {
    doTestPy2();
    doTest();
  }

  // PY-12773
  @Test
  public void testClassAttrAssignmentAndOwnWithDictAndInheritedSlots() {
    doTestPy2();
    doTest();
  }

  // PY-12773
  @Test
  public void testClassAttrAssignmentAndOwnWithDictAndInheritedWithAttrSlots() {
    doTestPy2();
    doTest();
  }

  // PY-12773
  @Test
  public void testClassAttrAssignmentAndOwnAndInheritedWithDictSlots() {
    doTestPy2();
    doTest();
  }

  // PY-12773
  @Test
  public void testClassAttrAssignmentAndOwnWithAttrAndInheritedSlotsPy2() {
    doTestPy2();
  }

  // PY-12773
  @Test
  public void testClassAttrAssignmentAndOwnWithAttrAndInheritedSlotsPy3() {
    doTest();
  }

  // PY-12773
  @Test
  public void testClassAttrAssignmentAndOwnAndInheritedWithAttrSlots() {
    doTestPy2();
    doTest();
  }

  // PY-12773
  @Test
  public void testClassAttrAssignmentAndOwnAndInheritedWithAttrAndDictSlots() {
    doTestPy2();
    doTest();
  }

  // PY-12773
  @Test
  public void testInheritedClassAttrAssignmentAndOwnAndInheritedSlots() {
    doTestPy2();
    doTest();
  }

  // PY-12773
  @Test
  public void testInheritedClassAttrAssignmentAndOwnWithAttrAndInheritedSlots() {
    doTestPy2();
    doTest();
  }

  // PY-12773
  @Test
  public void testInheritedClassAttrAssignmentAndOwnWithDictAndInheritedSlots() {
    doTestPy2();
    doTest();
  }

  // PY-12773
  @Test
  public void testInheritedClassAttrAssignmentAndOwnWithAttrAndDictAndInheritedSlots() {
    doTestPy2();
    doTest();
  }

  // PY-12773
  @Test
  public void testInheritedClassAttrAssignmentAndOwnAndInheritedWithAttrSlotsPy2() {
    doTestPy2();
  }

  // PY-12773
  @Test
  public void testInheritedClassAttrAssignmentAndOwnAndInheritedWithAttrSlotsPy3() {
    doTest();
  }

  // PY-12773
  @Test
  public void testInheritedClassAttrAssignmentAndOwnAndInheritedWithDictSlots() {
    doTestPy2();
    doTest();
  }

  // PY-12773
  @Test
  public void testInheritedClassAttrAssignmentAndOwnAndInheritedWithAttrAndDictSlotsPy2() {
    doTestPy2();
  }

  // PY-12773
  @Test
  public void testInheritedClassAttrAssignmentAndOwnAndInheritedWithAttrAndDictSlotsPy3() {
    doTest();
  }

  // PY-12773
  @Test
  public void testInheritedClassAttrAssignmentAndOwnWithAttrAndInheritedWithDictSlots() {
    doTestPy2();
    doTest();
  }

  // PY-12773
  @Test
  public void testInheritedClassAttrAssignmentAndOwnWithDictAndInheritedWithAttrSlotsPy2() {
    doTestPy2();
  }

  // PY-12773
  @Test
  public void testInheritedClassAttrAssignmentAndOwnWithDictAndInheritedWithAttrSlotsPy3() {
    doTest();
  }

  // PY-19956
  @Test
  public void testWriteToAttrInSlots() {
    doTestPy2();
    doTest();
  }

  // PY-20280
  @Test
  public void testSlotInListAndClassVar() {
    doTest();
  }

  // PY-20280
  @Test
  public void testSlotInTupleAndClassVar() {
    doTest();
  }

  // PY-20280
  @Test
  public void testSlotAndClassVar() {
    doTest();
  }

  // PY-20280
  @Test
  public void testTwoSlotsInListAndClassVar() {
    doTest();
  }

  // PY-20280
  @Test
  public void testTwoSlotsInTupleAndClassVar() {
    doTest();
  }

  // PY-20280
  @Test
  public void testSlotsInBaseAndClassVarInDerived() {
    doTest();
  }

  // PY-20280
  @Test
  public void testClassVarInBaseAndSlotsInDerived() {
    doTest();
  }

  // PY-20280
  @Test
  public void testSlotsInBaseAndDerivedClassVarInDerived() {
    doTest();
  }

  // PY-20280
  @Test
  public void testSlotsInBaseAndDerivedClassVarInBase() {
    doTest();
  }

  // PY-22716
  @Test
  public void testWriteToInheritedSlot() {
    doTestPy2();
    doTest();
  }

  // PY-26319
  @Test
  public void testWriteToProperty() {
    doTestPy2();
    doTest();
  }

  // PY-26319
  @Test
  public void testWriteToInheritedProperty() {
    doTestPy2();
    doTest();
  }

  // PY-29230
  @Test
  public void testWriteToOldStyleClass() {
    inspection.get().runWithLanguageLevel(
      LanguageLevel.PYTHON27,
      () -> inspection.get().doTestByText("""
                           class A:
                               __slots__ = ['bar']
                              \s
                           A().baz = 1


                           class B:
                               __slots__ = ['bar']
                              \s
                           class C(B):
                               __slots__ = ['baz']
                              \s
                           C().foo = 1""")
    );
  }

  // PY-29234
  @Test
  public void testSlotAndAnnotatedClassVar() {
    inspection.get().doTestByText("""
                   class MyClass:
                       __slots__ = ['a']
                       a: int""");
  }

  // PY-29268
  @Test
  public void testWriteToNewStyleInheritedFromOldStyle() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> {
      inspection.get().doTestByText("""
                     class A:
                         __slots__ = ['a']

                     class B(A, object):
                         __slots__ = ['b']

                     B().c = 1""");
    });
  }

  // PY-29268
  @Test
  public void testWriteToNewStyleInheritedFromUnknown() {
    inspection.get().doTestByText("""
                   class B(A, object):
                       __slots__ = ['b']

                   B().c = 1""");
  }

  // PY-31066
  @Test
  public void testWriteToSlotAndAnnotatedClassVar() {
    inspection.get().doTestByText("""
                   class A:
                       __slots__ = ['a']
                       a: int

                       def __init__(self, a: int) -> None:
                           self.a = a""");
  }

  // PY-76811
  @Test
  public void testDataclassSlotsEnabledTwice() {
    inspection.get().doTestByText("""
                   from dataclasses import dataclass
                   
                   @dataclass(<warning descr="A data class that explicitly defines '__slots__' must not be configured with 'slots=True'">slots=True</warning>)
                   class C:
                        __slots__ = ("a",)
                   """);
  }

  // PY-76811
  @Test
  public void testDataclassSlotsEnabledTwiceQuickFix() {
    CodeInsightTestFixture myFixture = inspection.get().getFixture();
    String before = """
      from dataclasses import dataclass
      
      @dataclass(<warning descr="A data class that explicitly defines '__slots__' must not be configured with 'slots=True'">slots=<caret>True</warning>)
      class C:
          __slots__ = ("a",)
      """;

    String after = """
      from dataclasses import dataclass
      
      @dataclass()
      class C:
          __slots__ = ("a",)
      """;

    myFixture.configureByText(PythonFileType.INSTANCE, before);
    inspection.get().configureInspection();
    var action = myFixture.findSingleIntention(PyPsiBundle.message("QFIX.dunder.slots.enabled.twice"));
    myFixture.launchAction(action);
    myFixture.checkResult(after);
  }

  // PY-76811
  @Test
  public void testDataclassSlotsExcludesInitVarClassVarUnannotatedAndNonFields() {
    String code = """
      from dataclasses import dataclass, InitVar
      from typing import ClassVar
      
      @dataclass(slots=True)
      class C1:
          a: int                    # should be slotted
          b: ClassVar[int]          # excluded (ClassVar)
          c = 1                     # excluded (unannotated class attr)
          d: InitVar[int]           # excluded (InitVar)
      
          # Non-field members should never become slots
          def meth(self):           # excluded (method)
              pass
      
          @property                 # excluded (property)
          def p(self) -> int:
              return 0
      """;

    PyClass cls = loadClass("C1", code);
    TypeEvalContext ctx = ReadAction.computeBlocking(() -> TypeEvalContext.codeAnalysis(inspection.get().getFixture().getProject(), cls.getContainingFile()));

    List<String> slots = ReadAction.computeBlocking(() -> cls.getSlots(ctx));
    assertNotNull(slots, "Slots should be computed for dataclass(slots=True)");

    // Only 'a' should be present
    assertEquals(List.of("a"), slots);
  }

  // PY-76811
  @Test
  public void testDataclassSlotsExcludesInitVarAndClassVarViaAliases() {
    String code = """
      import dataclasses as dc
      import typing as t
      
      @dc.dataclass(slots=True)
      class C2:
          ok: int                  # should be slotted
          cv: t.ClassVar[str]      # excluded
          iv: dc.InitVar[bytes]    # excluded
          u = object()             # excluded (unannotated)
      """;

    PyClass cls = loadClass("C2", code);
    TypeEvalContext ctx = ReadAction.computeBlocking(() -> TypeEvalContext.codeAnalysis(inspection.get().getFixture().getProject(), cls.getContainingFile()));

    List<String> slots = ReadAction.computeBlocking(() -> cls.getSlots(ctx));
    assertNotNull(slots, "Slots should be computed for dataclass(slots=True)");

    assertEquals(List.of("ok"), slots);
  }

  private @NotNull PyClass loadClass(@NotNull String className, @NotNull String code) {
    CodeInsightTestFixture myFixture = inspection.get().getFixture();
    myFixture.configureByText(PythonFileType.INSTANCE, code);
    PyFile pyFile = (PyFile)myFixture.getFile();
    PyClass cls = ReadAction.computeBlocking(() -> pyFile.findTopLevelClass(className));
    assertNotNull(cls, "Class " + className + " should be found");
    return cls;
  }

  @Test
  public void testDataclassSlotsAttrIsWritable() {
    inspection.get().doTestByText("""
      from dataclasses import dataclass
      
      @dataclass(slots=True)
      class DataClassWithSlots:
          first_value: int = 0
      
      def fun(x : DataClassWithSlots) :
          x.first_value = 10
      """);
  }

  private void doTestPy2() {
    inspection.get().runWithLanguageLevel(LanguageLevel.PYTHON27, this::doTest);
  }

  private void doTest() {
    final String path = inspection.get().getTestFilePath();
    final VirtualFile file = inspection.get().getFixture().getTempDirFixture().getFile(path);
    if (file != null) {
      try {
        WriteAction.run(() -> file.delete(this));
      }
      catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
    inspection.get().doTest();
  }
}
