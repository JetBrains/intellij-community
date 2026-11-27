/*
 * Copyright 2000-2013 JetBrains s.r.o.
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
import com.jetbrains.python.toolbox.Maybe;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Layers.Functional
public class PyDecoratedPropertyTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  protected PyClass myClass;

  @BeforeEach
  void setUp() {
    final PyFile file = (PyFile)py.get().getFixture().configureByFile("property/Decorated.py");
    myClass = ReadAction.computeBlocking(() -> file.getTopLevelClasses().get(0));
  }

  @Test
  public void testW1() {
    ReadAction.runBlocking(() -> {
      Property p;
      Maybe<PyCallable> accessor;
      final String name = "w1";
      p = myClass.findProperty(name, true, null);
      assertNotNull(p);
      assertNull(p.getDoc());
      assertNull(p.getDefinitionSite());

      accessor = p.getGetter();
      assertTrue(accessor.isDefined());
      assertNotNull(accessor.value());
      assertEquals(name, accessor.value().getName());

      accessor = p.getSetter();
      assertTrue(accessor.isDefined());
      assertNotNull(accessor.value());
      assertEquals(name, accessor.value().getName());

      accessor = p.getDeleter();
      assertTrue(accessor.isDefined());
      assertNotNull(accessor.value());
      assertEquals(name, accessor.value().getName());
    });
  }

  @Test
  public void testW2() {
    ReadAction.runBlocking(() -> {
      Property p;
      Maybe<PyCallable> accessor;
      final String name = "w2";
      p = myClass.findProperty(name, true, null);
      assertNotNull(p);
      assertNull(p.getDoc());
      assertNull(p.getDefinitionSite());

      accessor = p.getGetter();
      assertTrue(accessor.isDefined());
      final PyCallable callable = accessor.value();
      assertNotNull(callable);
      assertEquals("w2", callable.getName());
      assertInstanceOf(PyFunction.class, callable);
      assertEquals("doc of " + name, ((PyFunction)callable).getDocStringExpression().getStringValue());

      accessor = p.getSetter();
      assertTrue(accessor.isDefined());
      assertNull(accessor.value());

      accessor = p.getDeleter();
      assertTrue(accessor.isDefined());
      assertNull(accessor.value());
    });
  }

}
