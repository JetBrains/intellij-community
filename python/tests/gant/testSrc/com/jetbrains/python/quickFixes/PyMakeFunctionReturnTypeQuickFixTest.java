/*
 * Copyright 2000-2016 JetBrains s.r.o.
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
import com.jetbrains.python.PyPsiBundle;
import com.jetbrains.python.PyQuickFixTestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.inspections.PyTypeCheckerInspection;
import com.jetbrains.python.psi.LanguageLevel;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.PyQuickFixTestFixtures.pyQuickFixFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

/**
 * @author lada
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/quickFixes/PyMakeFunctionReturnTypeQuickFixTest")
@Subsystems.QuickFixes
@Layers.Functional
public class PyMakeFunctionReturnTypeQuickFixTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyQuickFixTestFixture> quickFix = pyQuickFixFixture(moduleFixture);

    @Test
    public void testOneReturn() {
      quickFix.get().doQuickFixTest(PyTypeCheckerInspection.class, PyPsiBundle.message("QFIX.make.function.return.type", "f", "int"), LanguageLevel.PYTHON27);
    }

    @Test
    public void testPy3OneReturn() {
      quickFix.get().doQuickFixTest(PyTypeCheckerInspection.class, PyPsiBundle.message("QFIX.make.function.return.type", "f", "int"), LanguageLevel.PYTHON34);
    }

  // PY-27128
  @Test
  public void testPy39UnionTypeImports() {
    quickFix.get().runWithLanguageLevel(LanguageLevel.PYTHON39, () -> {
      quickFix.get().doMultiFileTest(PyTypeCheckerInspection.class, PyPsiBundle.message("QFIX.make.function.return.type", "foo", "type[Union[X, Y]]"));
    });
  }

  // PY-27128
  @Test
  public void testPy39BitwiseOrUnionFromFutureAnnotationsUnionTypeImports() {
    quickFix.get().runWithLanguageLevel(LanguageLevel.PYTHON39, () -> {
      quickFix.get().doMultiFileTest(PyTypeCheckerInspection.class, PyPsiBundle.message("QFIX.make.function.return.type", "foo", "type[X | Y]"));
    });
  }

  // PY-27128
  @Test
  public void testBitwiseOrUnionTypeImports() {
    quickFix.get().doMultiFileTest(PyTypeCheckerInspection.class, PyPsiBundle.message("QFIX.make.function.return.type", "foo", "type[X | Y]"));
  }

  // PY-27128
  @Test
  public void testAncestorAndInheritorReturn() {
    quickFix.get().doMultiFileTest(PyTypeCheckerInspection.class, PyPsiBundle.message("QFIX.make.function.return.type", "foo", "type[X | Y]"));
  }

  // PY-27128 PY-48466
  @Test
  public void testLambda() {
    quickFix.get().doQuickFixTest(PyTypeCheckerInspection.class,
                   PyPsiBundle.message("QFIX.make.function.return.type", "func", "Callable[..., int]"),
                   LanguageLevel.getLatest());
  }

  // PY-20710
  @Test
  public void testChangeGenerator() {
      quickFix.get().doQuickFixTest(PyTypeCheckerInspection.class, 
                     PyPsiBundle.message("QFIX.make.function.return.type", "gen", "Generator[str, bool, int]"),
                     LanguageLevel.getLatest());
  }

  // PY-20710
  @Test
  public void testMakeGenerator() {
    quickFix.get().doQuickFixTest(PyTypeCheckerInspection.class,
                   PyPsiBundle.message("QFIX.make.function.return.type", "gen", "AsyncGenerator[str | float, bool]"),
                   LanguageLevel.getLatest());
  }
}
