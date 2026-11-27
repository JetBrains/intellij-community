/*
 * Copyright 2000-2017 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
 */
package com.jetbrains.python.inspections;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyInspectionTestFixture;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.jetbrains.python.fixtures.PyInspectionTestFixtures.pyInspectionFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/inspections/PyDataclassInspection")
@Subsystems.Inspections
@Layers.Functional
public class PyDataclassInspectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyInspectionTestFixture> inspection =
    pyInspectionFixture(moduleFixture, PyDataclassInspection.class, List.of(PyStdlibDataclassInspection.class,
                   PyAttrsDataclassInspection.class,
                   PyDataclassTransformInspection.class));

  // PY-27398
  @Test
  public void testMutatingFrozen() {
    doTest();
  }

  // PY-26354
  @Test
  public void testMutatingFrozenAttrs() {
    doTest();
  }

  // PY-54560
  @Test
  public void testMutatingFrozenDataclassTransform() {
    inspection.get().doMultiFileTest();
  }

  // PY-28506
  @Test
  public void testFrozenInheritance() {
    doTest();
  }

  // PY-54560
  @Test
  public void testFrozenInheritanceDataclassTransform() {
    inspection.get().doMultiFileTest();
  }

  // PY-28506, PY-31762
  @Test
  public void testMutatingFrozenInInheritance() {
    doTest();
  }

  // PY-54560
  @Test
  public void testMutatingFrozenInInheritanceDataclassTransform() {
    inspection.get().doMultiFileTest();
  }

  // PY-28506, PY-31762
  @Test
  public void testMutatingFrozenInMixedInheritance() {
    doTest();
  }

  // PY-27398
  @Test
  public void testOrderAndNotEq() {
    doTest();
  }

  // PY-54560
  @Test
  public void testOrderAndNotEqDataclassTransform() {
    inspection.get().doMultiFileTest();
  }
  
  // PY-27398
  @Test
  public void testDefaultFieldValue() {
    doTest();
  }

  // PY-54560
  @Test
  public void testMutableDefaultFieldValueDataclassTransform() {
    inspection.get().doMultiFileTest();
  }
  
  // PY-27398
  @Test
  public void testFieldsOrder() {
    doTest();
  }
  
  // PY-26354
  @Test
  public void testAttrsFieldsOrder() {
    doTest();
  }

  // PY-54560
  @Test
  public void testDataclassTransformFieldsOrder() {
    inspection.get().doMultiFileTest();
  }

  // PY-28506, PY-31762
  @Test
  public void testFieldsOrderInInheritance() {
    doTest();
  }

  // PY-54560
  @Test
  public void testDataclassTransformFieldOrderInInheritance() {
    inspection.get().doMultiFileTest();
  }

  // PY-28506, PY-31762
  @Test
  public void testFieldsOrderInMixedInheritance() {
    doTest();
  }

  // PY-34374, PY-33189
  @Test
  public void testAttrsFieldsOrderInInheritanceKwOnlyNoDefaultBase() {
    doTest();
  }

  // PY-34374, PY-33189
  @Test
  public void testAttrsFieldsOrderInInheritanceKwOnlyDefaultBase() {
    doTest();
  }

  // PY-34374, PY-33189
  @Test
  public void testAttrsFieldsOrderInInheritanceKwOnlyNoDefaultDerived() {
    doTest();
  }

  // PY-34374, PY-33189
  @Test
  public void testAttrsFieldsOrderInInheritanceKwOnlyDefaultDerived() {
    doTest();
  }

  // PY-27398
  @Test
  public void testComparisonForOrdered() {
    doTest();
  }

  // PY-27398
  @Test
  public void testComparisonForUnordered() {
    doTest();
  }

  // PY-27398
  @Test
  public void testComparisonForOrderedAndUnordered() {
    doTest();
  }

  // PY-32078
  @Test
  public void testComparisonForManuallyOrdered() {
    doTest();
  }

  // PY-26354
  @Test
  public void testComparisonForOrderedAttrs() {
    doTest();
  }

  // PY-26354
  @Test
  public void testComparisonForUnorderedAttrs() {
    doTest();
  }

  // PY-26354
  @Test
  public void testComparisonForOrderedAndUnorderedAttrs() {
    doTest();
  }

  // PY-54560
  @Test
  public void testComparisonForOrderedDataclassTransform() {
    inspection.get().doMultiFileTest();  
  }

  // PY-54560
  @Test
  public void testComparisonForUnorderedDataclassTransform() {
    inspection.get().doMultiFileTest();
  }

  // PY-54560
  @Test
  public void testComparisonForOrderedAndUnorderedDataclassTransform() {
    inspection.get().doMultiFileTest();
  }

  // PY-54560
  @Test
  public void testComparisonForManuallyOrderedDataclassTransform() {
    inspection.get().doMultiFileTest();
  }

  // PY-32078
  @Test
  public void testComparisonForManuallyOrderedAttrs() {
    inspection.get().doTestByText("""
                   from attr import s

                   @s(cmp=False)
                   class Test:
                       def __gt__(self, other):
                           pass

                   print(Test() < Test())
                   print(Test() > Test())

                   print(Test < Test)
                   print(Test > Test)""");
  }

  // PY-28506
  @Test
  public void testComparisonInStdInheritance() {
    doTest();
  }

  // PY-28506
  @Test
  public void testComparisonForManuallyOrderedInStdInheritance() {
    doTest();
  }

  // PY-31762
  @Test
  public void testComparisonInAttrsInheritance() {
    doTest();
  }

  // PY-31762
  @Test
  public void testComparisonForManuallyOrderedInAttrsInheritance() {
    doTest();
  }

  // PY-27398
  @Test
  public void testHelpersArgument() {
    doTest();
  }

  // PY-26354
  @Test
  public void testAttrsHelpersArgument() {
    doTest();
  }

  // PY-28506
  @Test
  public void testHelpersArgumentInStdInheritance() {
    doTest();
  }

  // PY-31762
  @Test
  public void testHelpersArgumentInAttrsInheritance() {
    doTest();
  }

  // PY-27398
  @Test
  public void testAccessToInitVar() {
    doTest();
  }

  // PY-28506, PY-31762
  @Test
  public void testAccessToInitVarInHierarchy() {
    doTest();
  }

  // PY-33445
  @Test
  public void testDontConsiderUnresolvedFieldsAsInitOnly() {
    inspection.get().doTestByText("""
                   class A:
                       pass

                   a = A()
                   b = a.b""");
  }

  // PY-27398
  @Test
  public void testUselessInitVar() {
    doTest();
  }

  // PY-27398
  @Test
  public void testUselessDunderPostInit() {
    doTest();
  }

  // PY-27398
  @Test
  public void testWrongDunderPostInitSignature() {
    doTest();
  }

  // PY-26354
  @Test
  public void testUselessDunderAttrsPostInit() {
    doTest();
  }

  // PY-26354
  @Test
  public void testWrongDunderAttrsPostInitSignature() {
    doTest();
  }

  // PY-28506
  @Test
  public void testWrongDunderPostInitSignatureInStdHierarchy() {
    doTest();
  }

  // PY-43359
  @Test
  public void testSuppressedDunderPostInitSignature() {
    inspection.get().doTestByText("""
                   import dataclasses

                   @dataclasses.dataclass
                   class A:
                       a: int
                       b: dataclasses.InitVar[str]
                       c: dataclasses.InitVar[bytes]

                       def __post_init__(self, *args, **kwargs):
                           pass""");
  }

  // PY-27398
  @Test
  public void testFieldDefaultAndDefaultFactory() {
    doTest();
  }

  // PY-26354
  @Test
  public void testAttrsFieldDefaultAndFactory() {
    doTest();
  }

  // PY-54560
  @Test
  public void testDataclassTransformDefaultAndDefaultFactory() {
    inspection.get().doMultiFileTest();    
  }

  // PY-27398
  @Test
  public void testUselessInitReprEq() {
    doTest();
  }

  // PY-54560
  @Test
  public void testDataclassTransformUselessInitEqUnsafeHashOrderFrozen() {
    inspection.get().doMultiFileTest();
  }

  // PY-27398
  @Test
  public void testUselessOrder() {
    doTest();
  }

  // PY-27398
  @Test
  public void testUselessFrozen() {
    doTest();
  }

  // PY-27398
  @Test
  public void testUselessUnsafeHash() {
    doTest();
  }

  // PY-26354
  @Test
  public void testAttrsUselessInitReprStrEq() {
    doTest();
  }

  // PY-26354
  @Test
  public void testAttrsUselessOrder() {
    doTest();
  }

  // PY-26354
  @Test
  public void testAttrsUselessFrozen() {
    doTest();
  }

  // PY-26354
  @Test
  public void testAttrsUselessHash() {
    doTest();
  }

  // PY-26354
  @Test
  public void testAttrsDefaultThroughKeywordAndDecorator() {
    doTest();
  }

  // PY-26354
  @Test
  public void testAttrsInitializersAndValidators() {
    doTest();
  }

  // PY-29645
  @Test
  public void testLackingTypeAnnotation() {
    doTest();
  }

  // PY-54560
  @Test
  public void testDataclassTransformFieldLackingTypeAnnotation() {
    inspection.get().doMultiFileTest();
  }

  // PY-26354
  @Test
  public void testAttrsLackingTypeAnnotation() {
    doTest();
  }

  // PY-40018
  @Test
  public void testInheritingDefaultArgumentThroughEmptyDataclass() {
    doTest();
  }

  // PY-49946
  @Test
  public void testFieldsOrderInInheritanceNotKwOnlyBaseDataclass() {
    doTest();
  }

  // PY-49946
  @Test
  public void testFieldsOrderInInheritanceKwOnlyBaseDataclass() {
    doTest();
  }

  // PY-54560
  @Test
  public void testDataclassTransformKwOnlyFieldOrderInInheritance() {
    inspection.get().doMultiFileTest();
  }

  // PY-57582
  @Test
  public void testFieldsOrderKwOnly() {
    doTest();
  }

  // PY-49946
  @Test
  public void testFieldsOrderOverridden() {
    doTest();
  }

  // PY-76911
  @Test
  public void testFrozenInheritanceDataclassTransformMetaclassNoDefault() {
    doTest();
  }

  // PY-49946
  @Test
  public void testTypingNTFieldsOrderKWOnlyInherited() {
    doTest();
  }

  // PY-60352
  @Test
  public void testDataclassMultipleInheritanceAttributeWithDefault() {
    inspection.get().doTestByText("""
                   from dataclasses import dataclass
                   
                   
                   @dataclass
                   class Parent1:
                       number: int
                       default: int = 0
                   
                   
                   @dataclass
                   class Parent2:
                       number: float
                   
                   
                   @dataclass
                   class Child(Parent2, Parent1):
                       pass
                   
                   
                   Child(number=1)""");
  }

  @Test
  public void testFieldOrderInheritanceMultifile() {
    inspection.get().doMultiFileTest();
  }

  @Test
  public void testDataclassMissingHandlingMultifile() {
    inspection.get().doMultiFileTest();
  }

  private void doTest() {
    CodeInsightTestFixture myFixture = inspection.get().getFixture();
    myFixture.copyDirectoryToProject("packages/attr", "attr");
    myFixture.copyDirectoryToProject("packages/attrs", "attrs");
    inspection.get().doTest();
    inspection.get().assertProjectFilesNotParsed(myFixture.getFile());
  }
}
