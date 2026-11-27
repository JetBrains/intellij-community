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
package com.jetbrains.python.quickFixes;

import com.intellij.idea.TestFor;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PyPsiBundle;
import com.jetbrains.python.PyQuickFixTestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.inspections.unresolvedReference.PyUnresolvedReferencesInspection;
import com.jetbrains.python.inspections.unusedLocal.PyUnusedParameterInspection;
import com.jetbrains.python.psi.LanguageLevel;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.PyQuickFixTestFixtures.pyQuickFixFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/quickFixes/PyAddFieldQuickFixTest")
@Subsystems.QuickFixes
@Layers.Functional
public class PyAddFieldQuickFixTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyQuickFixTestFixture> quickFix = pyQuickFixFixture(moduleFixture);

  @Test
  public void testAddClassField() {
    quickFix.get().doQuickFixTest(PyUnresolvedReferencesInspection.class, PyPsiBundle.message("QFIX.add.field.to.class", "FIELD", "A"));
  }

  @Test
  public void testAddFieldFromMethod() {
    quickFix.get().doQuickFixTest(PyUnresolvedReferencesInspection.class, PyPsiBundle.message("QFIX.add.field.to.class", "y", "A"));
  }

  @Test
  public void testAddFieldFromInstance() {
    quickFix.get().doQuickFixTest(PyUnresolvedReferencesInspection.class, PyPsiBundle.message("QFIX.add.field.to.class", "y", "A"));
  }

  @Test
  public void testAddFieldAddConstructor() {
    quickFix.get().doQuickFixTest(PyUnresolvedReferencesInspection.class,
                   PyPsiBundle.message("QFIX.add.field.to.class", "x", "B"),
                   LanguageLevel.PYTHON27);
  }

  @Test
  public void testAddFieldNewConstructor() {
    quickFix.get().doQuickFixTest(PyUnresolvedReferencesInspection.class, PyPsiBundle.message("QFIX.add.field.to.class", "x", "B"));
  }

  @Test
  public void testFromUnusedParameter() {  // PY-1398
    quickFix.get().doQuickFixTest(PyUnusedParameterInspection.class, "Add field 'foo' to class A");
  }

  // PY-14733
  @Test
  public void testAddFieldInitializationInsideEmptyInit() {
    quickFix.get().doQuickFixTest(PyUnusedParameterInspection.class, "Add field 'foo' to class A");
  }

  @Test
  public void testFromUnusedParameterKeyword() {  // PY-1602
    quickFix.get().doQuickFixTest(PyUnusedParameterInspection.class, "Add field 'foo' to class A");
  }

  // PY-21284
  @Test
  public void testAddFieldAddConstructorWithTypeAnnotation() {
    quickFix.get().doQuickFixTest(PyUnresolvedReferencesInspection.class, "Add field 'param' to class DerivedClass");
  }

  @TestFor(issues = "PY-54534")
  @Test
  public void testAddFieldToEnum() {
    quickFix.get().doQuickFixTest(PyUnresolvedReferencesInspection.class, PyPsiBundle.message("QFIX.add.field.to.class", "is_good", "MyEnum"));
  }
}
