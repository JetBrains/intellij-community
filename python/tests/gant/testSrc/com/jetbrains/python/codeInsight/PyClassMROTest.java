// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.codeInsight;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.RecursionManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ArrayUtilRt;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.PyNames;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.types.PyClassLikeType;
import com.jetbrains.python.psi.types.PyClassType;
import com.jetbrains.python.psi.types.PyType;
import com.jetbrains.python.psi.types.TypeEvalContext;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertIterableEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Layers.Functional
public class PyClassMROTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @Test
  public void testSimpleDiamond() {
    assertMRO(getClass("C"), "B1", "B2", "object");
  }

  // TypeError in Python
  @Test
  public void testMROConflict() {
    assertMRO(getClass("C"), "unknown");
  }

  @Test
  public void testCircularInheritance() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    RecursionManager.disableMissedCacheAssertions(py.get().getTestRootDisposable());
    final String testName = py.get().getTestName(false);
    myFixture.configureByFiles(getPath(testName), getPath(testName + "2"));
    final PyClass cls = ReadAction.computeBlocking(() -> myFixture.findElementByText("Foo", PyClass.class));
    assertNotNull(cls);
    assertMRO(cls, "unknown");
  }

  @Test
  public void testExampleFromDoc1() {
    assertMRO(getClass("A"), "B", "C", "D", "E", "F", "object");
  }

  @Test
  public void testExampleFromDoc2() {
    assertMRO(getClass("A"), "B", "E", "C", "D", "F", "object");
  }

  @Test
  public void testExampleFromDoc3() {
    assertMRO(getClass("G"), "unknown");
  }

  @Test
  public void testExampleFromDoc4() {
    assertMRO(getClass("G"), "E", "F", "object");
  }

  @Test
  public void testSixWithMetaclass() {
    assertMRO(getClass("C"), "B", "D", "object");
  }

  @Test
  public void testSixWithMetaclassWithAs() {
    assertMRO(getClass("C"), "B", "D", "object");
  }

  // PY-22806
  @Test
  public void testSixWithMetaclassOnly() {
    assertMRO(getClass("C"), "object");
  }

  // PY-4183
  @Test
  public void testComplicatedDiamond() {
    assertMRO(getClass("H"), "E", "F", "B", "G", "C", "D", "A", "object");
  }

  @Test
  public void testTangledInheritance() {
    final int numClasses = 100;

    final List<String> expectedMRO = new ArrayList<>();
    for (int i = numClasses - 1; i >= 1; i--) {
      expectedMRO.add(String.format("Class%03d", i));
    }
    expectedMRO.add("object");
    final PyClass pyClass = getClass(String.format("Class%03d", numClasses));
    final long startTime = System.currentTimeMillis();
    assertMRO(pyClass, ArrayUtilRt.toStringArray(expectedMRO));
    final long elapsed = System.currentTimeMillis() - startTime;
    assertTrue(elapsed < 1000, "Calculation of MRO takes too much time: " + elapsed + " ms");
  }

  // PY-11401
  @Test
  public void testUnresolvedClassesImpossibleToBuildMRO() {
    assertMRO(getClass("ObjectManager"),
              "CopyContainer", "unknown", "Navigation", "unknown", "Tabs", "unknown", "unknown", "unknown", "Collection", "Resource",
              "LockableItem", "EtagSupport", "Traversable", "object", "unknown");
  }

  public void assertMRO(@NotNull PyClass cls, String @NotNull ... mro) {
    final List<PyClassLikeType> types = ReadAction.computeBlocking(() -> cls.getAncestorTypes(TypeEvalContext.deepCodeInsight(cls.getProject())));
    final List<String> classNames = new ArrayList<>();
    for (PyClassLikeType type : types) {
      if (type != null) {
        final String name = ReadAction.computeBlocking(() -> type.getName());
        if (name != null) {
          classNames.add(name);
          continue;
        }
      }
      classNames.add("unknown");
    }
    assertIterableEquals(Arrays.asList(mro), classNames);
  }

  public void assertMetaClass(@NotNull PyClass cls, @NotNull String name) {
    final TypeEvalContext context = ReadAction.computeBlocking(() -> TypeEvalContext.deepCodeInsight(cls.getProject()));
    final PyType metaClassType = ReadAction.computeBlocking(() -> cls.getType(context).getMetaClassType(context, true));
    assertInstanceOf(PyClassType.class, metaClassType);
    assertTrue(((PyClassType)metaClassType).isDefinition());
    ReadAction.runBlocking(() -> assertEquals(name, metaClassType.getName()));
  }

  // PY-20026
  @Test
  public void testDuplicatedBaseClasses() {
    assertMRO(getClass("MyClass"), "Base", "object");
  }

  // PY-27656
  @Test
  public void testDirectlyInstantiatedMetaclassAncestor() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON30, () -> {
      final PyClass pyClass = getClass("MyClass");
      assertMRO(pyClass, "object");
      assertMetaClass(pyClass, "Meta");
    });
  }

  // PY-27656
  @Test
  public void testMetaClassDeclaredThroughAncestor() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON30, () -> {
      final PyClass pyClass = getClass("MyClass");
      assertMRO(pyClass, "Base", "object");
      assertMetaClass(pyClass, "Meta");
    });
  }

  // PY-20026
  @Test
  public void testUnresolvedMetaClassAncestors() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON34, () -> {
      final PyClass pyClass = getClass("CompositeFieldMeta");
      assertMRO(pyClass, "object");
      assertMetaClass(pyClass, "type");
    });
  }

  @Test
  public void testTypingGenericAsFirstBaseClass() {
    PyClass pyClass = getClass("MyClass");
    assertMRO(pyClass, "Base", "Generic", "object");
  }

  // PY-21837
  @Test
  public void testClassImportedFromUnstubbedFileAndSuperImportedWithAs() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject("codeInsight/classMRO/" + py.get().getTestName(false), "");

    final VirtualFile d = myFixture.findFileInTempDir("D.py");
    final VirtualFile bc = myFixture.findFileInTempDir("BC.py");

    final PyFile dPsi = ReadAction.computeBlocking(() -> (PyFile)myFixture.getPsiManager().findFile(d));
    final PsiFile bPsi = ReadAction.computeBlocking(() -> myFixture.getPsiManager().findFile(bc));

    //noinspection ResultOfMethodCallIgnored
    ReadAction.runBlocking(() -> bPsi.getNode()); // unstubbing is necessary

    final PyClass dClass = ReadAction.computeBlocking(() -> dPsi.findTopLevelClass("D"));
    final TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), dPsi); // such context is necessary
    final List<PyClass> ancestors = ReadAction.computeBlocking(() -> dClass.getAncestorClasses(context));

    ReadAction.runBlocking(() -> assertIterableEquals(Arrays.asList("C", "A", "B", PyNames.OBJECT), ContainerUtil.map(ancestors, PyClass::getName)));
  }

  @NotNull
  private PyClass getClass(@NotNull String name) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile(getPath(py.get().getTestName(false)));
    final PyClass cls = ReadAction.computeBlocking(() -> myFixture.findElementByText(name, PyClass.class));
    assertNotNull(cls);
    return cls;
  }

  private static String getPath(String name) {
    return "codeInsight/classMRO/" + name + ".py";
  }
}
