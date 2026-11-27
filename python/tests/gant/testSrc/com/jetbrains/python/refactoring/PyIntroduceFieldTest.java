// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.refactoring;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.Consumer;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyIntroduceTestFixture;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.refactoring.introduce.IntroduceHandler;
import com.jetbrains.python.refactoring.introduce.IntroduceOperation;
import com.jetbrains.python.refactoring.introduce.field.PyIntroduceFieldHandler;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyIntroduceTestFixtures.pyIntroduceFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/refactoring/introduceField")
@Subsystems.Refactoring
@Layers.Functional
public class PyIntroduceFieldTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyIntroduceTestFixture> introduce =
    pyIntroduceFixture(moduleFixture, () -> new PyIntroduceFieldHandler(), PythonTestUtil.getTestDataPath() + "/refactoring/introduceField/");

  @Test
  public void testMetaClass() {  // PY-1580
    introduce.get().doTest(new IntroduceOperationCustomizer(IntroduceHandler.InitPlace.SAME_METHOD, false));
  }

  @Test
  public void testInConstructor() {  // PY-1983
    introduce.get().doTest(new IntroduceOperationCustomizer(IntroduceHandler.InitPlace.CONSTRUCTOR, false));
  }

  @Test
  public void testVariableToField() {
    introduce.get().doTest(new IntroduceOperationCustomizer(IntroduceHandler.InitPlace.CONSTRUCTOR, false));
  }

  @Test
  public void testUniqueName() {  // PY-4409
    introduce.get().doTestSuggestions(PyExpression.class, "l1");
  }

  @Test
  public void testPy4453() {
    introduce.get().doTestInplace(null);
  }

  @Test
  public void testPy4414() {
    introduce.get().doTestInplace(null);
  }

  @Test
  public void testPy4437() {
    introduce.get().doTestInplace(new IntroduceOperationCustomizer(IntroduceHandler.InitPlace.CONSTRUCTOR, true));
  }

  private static final class IntroduceOperationCustomizer implements Consumer<IntroduceOperation> {
    private final IntroduceHandler.InitPlace myPlace;
    private final boolean myInplace;

    private IntroduceOperationCustomizer(IntroduceHandler.InitPlace place, boolean inplace) {
      myPlace = place;
      myInplace = inplace;
    }

    @Override
    public void consume(IntroduceOperation operation) {
      if (myInplace) {
        operation.setInplaceInitPlace(myPlace);
      }
      else {
        operation.setInitPlace(myPlace);
      }
    }
  }
}
