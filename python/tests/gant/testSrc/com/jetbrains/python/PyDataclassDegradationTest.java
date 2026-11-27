// Copyright 2000-2026 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.extensions.ExtensionPointName;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.ExtensionTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.codeInsight.PyDataclassParameters;
import com.jetbrains.python.codeInsight.PyDataclassParametersProvider;
import com.jetbrains.python.codeInsight.PyDataclassesKt;
import com.jetbrains.python.codeInsight.stdlib.PyDataclassTransformType;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.types.TypeEvalContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Locks the one-way module boundary: PyCharm Community does not ship the Ultimate-only {@code intellij.python.pydantic}
 * module, and therefore its {@code Pythonid.pyDataclassParametersProvider} extension is absent from this test module's
 * classpath. These tests assert the graceful-degradation contract for that configuration — Pydantic classes must remain
 * usable via their generic {@code dataclass_transform} shape rather than the (unavailable) Pydantic-specific handling.
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.Typing
@Layers.Functional
public class PyDataclassDegradationTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @BeforeEach
  void setUp() {
    ExtensionPointName<PyDataclassParametersProvider> ep =
      ExtensionPointName.create("Pythonid.pyDataclassParametersProvider");
    ExtensionTestUtil.maskExtensions(
      ep,
      ContainerUtil.filter(ep.getExtensionList(), provider -> !provider.getClass().getName().startsWith("com.intellij.python.pydantic")),
      py.get().getTestRootDisposable());
  }

  // Without the pydantic module, a `pydantic.BaseModel` subclass is still recognized, but only as a generic
  // `dataclass_transform` class (via its metaclass) — no framework resolver claims it.
  @Test
  public void testBaseModelSubclassDegradesToGenericDataclassTransform() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject("stubs/pydantic", "pydantic");
    PyFile file = (PyFile)myFixture.configureByText("a.py", """
      from pydantic import BaseModel

      class M(BaseModel):
          x: int
      """);
    ReadAction.runBlocking(() -> {
      PyClass cls = file.findTopLevelClass("M");
      assertNotNull(cls);
      TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), file);

      PyDataclassParameters params = PyDataclassesKt.parseDataclassParameters(cls, context);
      assertNotNull(params, "BaseModel subclass should still be recognized as a dataclass_transform class");
      assertTrue(params.getType().isDataclassTransformBased(), "Type should be dataclass_transform-based");
      assertEquals(PyDataclassTransformType.INSTANCE,
                   PyDataclassesKt.getDataclassKind(cls, context));
    });
  }

  // Without the pydantic module, `@pydantic.dataclasses.dataclass` degrades to a generic `dataclass_transform` decorator
  // (its stub carries the PEP 681 marker);
  @Test
  public void testPydanticDataclassDecoratorDegradesToGenericDataclassTransform() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject("stubs/pydantic", "pydantic");
    PyFile file = (PyFile)myFixture.configureByText("a.py", """
      from pydantic.dataclasses import dataclass

      @dataclass
      class C:
          x: int
      """);
    ReadAction.runBlocking(() -> {
      PyClass cls = file.findTopLevelClass("C");
      assertNotNull(cls);
      TypeEvalContext context = TypeEvalContext.codeAnalysis(myFixture.getProject(), file);

      PyDataclassParameters params = PyDataclassesKt.parseDataclassParameters(cls, context);
      assertNotNull(params);
      assertTrue(params.getType().isDataclassTransformBased(), "Type should be dataclass_transform-based");
      assertEquals(PyDataclassTransformType.INSTANCE,
                   PyDataclassesKt.getDataclassKind(cls, context));
    });
  }
}
