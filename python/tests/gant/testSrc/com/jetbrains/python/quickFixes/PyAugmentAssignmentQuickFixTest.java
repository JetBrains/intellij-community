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

import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PyQuickFixTestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.inspections.PyAugmentAssignmentInspection;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.PyQuickFixTestFixtures.pyQuickFixFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/quickFixes/PyAugmentAssignmentQuickFixTest")
@Subsystems.QuickFixes
@Layers.Functional
public class PyAugmentAssignmentQuickFixTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyQuickFixTestFixture> quickFix = pyQuickFixFixture(moduleFixture);

  @Test
  public void testSimple() {  // PY-1415
    quickFix.get().doInspectionTest(PyAugmentAssignmentInspection.class);
  }

  @Test
  public void testWithContext() {  // PY-2481
    quickFix.get().doInspectionTest(PyAugmentAssignmentInspection.class);
  }

  @Test
  public void testPercent() {  // PY-3197
    quickFix.get().doInspectionTest(PyAugmentAssignmentInspection.class);
  }

  @Test
  public void testDivision() {  // PY-5037
    quickFix.get().doInspectionTest(PyAugmentAssignmentInspection.class);
  }

  @Test
  public void testReferences() {  // PY-6331
    quickFix.get().doInspectionTest(PyAugmentAssignmentInspection.class);
  }

  @Test
  public void testFunction() {  // PY-6678
    quickFix.get().doInspectionTest(PyAugmentAssignmentInspection.class);
  }

  @Test
  public void testSubscription() {  // PY-7715
    quickFix.get().doInspectionTest(PyAugmentAssignmentInspection.class);
  }
}
