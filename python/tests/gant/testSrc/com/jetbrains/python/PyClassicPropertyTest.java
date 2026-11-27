/*
 * Copyright 2000-2017 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.jetbrains.python;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.Property;
import com.jetbrains.python.psi.PyCallable;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyTargetExpression;
import com.jetbrains.python.psi.types.PyAnyType;
import com.jetbrains.python.psi.types.PyClassType;
import com.jetbrains.python.psi.types.PyType;
import com.jetbrains.python.psi.types.TypeEvalContext;
import com.jetbrains.python.toolbox.Maybe;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Layers.Functional
public class PyClassicPropertyTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  protected final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  protected PyClass myClass;

  @BeforeEach
  void prepareClass() {
    prepareFile();
  }

  protected void prepareFile() {
    final PyFile file = (PyFile)py.get().getFixture().configureByFile("property/Classic.py");
    myClass = ReadAction.computeBlocking(() -> file.getTopLevelClasses().getFirst());
  }

  @Test
  public void testV1() {
    // The property lookup reads the PSI.
    ReadAction.run(() -> {
      Property p;
      Maybe<PyCallable> accessor;
      p = myClass.findProperty("v1", true, null);
      assertNotNull(p);
      assertNull(p.getDoc());
      PyTargetExpression site = p.getDefinitionSite();
      assertEquals("v1", site.getText());

      accessor = p.getGetter();
      assertTrue(accessor.isDefined());
      assertNotNull(accessor.value());
      assertEquals("getter", accessor.value().getName());

      accessor = p.getSetter();
      assertTrue(accessor.isDefined());
      assertNotNull(accessor.value());
      assertEquals("setter", accessor.value().getName());

      accessor = p.getDeleter();
      assertTrue(accessor.isDefined());
      assertNull(accessor.value());
    });
  }

  @Test
  public void testV2() {
    // The property lookup reads the PSI.
    ReadAction.run(() -> {
      Property p;
      Maybe<PyCallable> accessor;
      p = myClass.findProperty("v2", true, null);
      assertNotNull(p);
      assertEquals("doc of v2", p.getDoc());
      PyTargetExpression site = p.getDefinitionSite();
      assertEquals("v2", site.getText());

      accessor = p.getGetter();
      assertTrue(accessor.isDefined());
      assertNotNull(accessor.value());
      assertEquals("getter", accessor.value().getName());

      accessor = p.getSetter();
      assertTrue(accessor.isDefined());
      assertNotNull(accessor.value());
      assertEquals("setter", accessor.value().getName());

      accessor = p.getDeleter();
      assertTrue(accessor.isDefined());
      assertNotNull(accessor.value());
      assertEquals("deleter", accessor.value().getName());
    });
  }

  @Test
  public void testV3() {
    // The property lookup reads the PSI.
    ReadAction.run(() -> {
      Maybe<PyCallable> accessor;
      Property p = myClass.findProperty("v3", true, null);
      assertNotNull(p);
      assertNull(p.getDoc());
      PyTargetExpression site = p.getDefinitionSite();
      assertEquals("v3", site.getText());

      accessor = p.getGetter();
      assertFalse(accessor.isDefined());

      TypeEvalContext context = TypeEvalContext.codeInsightFallback(myClass.getProject());
      PyClassType classType = (PyClassType)context.getType(myClass);
      final PyType codeInsightType = p.getType(classType, context);
      assertEquals(PyAnyType.getAny(), codeInsightType);

      accessor = p.getSetter();
      assertTrue(accessor.isDefined());
      assertNull(accessor.value());

      accessor = p.getDeleter();
      assertTrue(accessor.isDefined());
      assertNotNull(accessor.value());
      assertEquals("deleter", accessor.value().getName());
    });
  }

  /* NOTE: we don't support this yet
  public void testV4() throws Exception {
    Property p;
    Maybe<PyCallable> accessor;
    p = myClass.findProperty("v4");
    assertNotNull(p);
    assertEquals("otherworldly", p.getDoc());
    PyTargetExpression site = p.getDefinitionSite();
    assertEquals("otherworldly", site.getText());

    accessor = p.getGetter();
    assertFalse(accessor.isDefined());

    accessor = p.getSetter();
    assertTrue(accessor.isDefined());
    assertNull(accessor.value());

    accessor = p.getDeleter();
    assertTrue(accessor.isDefined());
    assertNull(accessor.value());
  }
  */

  @Test
  public void testGetProperty() {
    // The property lookup reads the PSI.
    ReadAction.run(() -> {
      final PyFunction getter = myClass.findMethodByName("v5getter", false, null);
      assertNotNull(getter.getProperty());

      final PyFunction setter = myClass.findMethodByName("v5setter", false, null);
      assertNotNull(setter.getProperty());
    });
  }

  @TestApplication
  public static class StubBasedTest extends PyClassicPropertyTest {
    @Override
    protected void prepareFile() {
      py.get().getFixture().setCaresAboutInjection(false);
      super.prepareFile();
    }
  }
}
