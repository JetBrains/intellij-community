// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyPsiFacade;
import com.jetbrains.python.psi.impl.PyBuiltinCache;
import org.junit.jupiter.api.Test;

import java.util.Collections;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/psiFacade")
@Subsystems.CodeInsight
@Layers.Functional
public class PyPsiFacadeTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/psiFacade/");

  @Test
  public void testCreateClassByQNameDoesntDependOnExistingImports() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject(py.get().getTestName(true), "");
    py.get().runWithSourceRoots(Collections.singletonList(myFixture.findFileInTempDir("src")), () -> {
      myFixture.configureByFile("src/" + py.get().getTestName(false) + ".py");
      final PyPsiFacade facade = PyPsiFacade.getInstance(myFixture.getProject());
      ReadAction.runBlocking(() -> assertNotNull(facade.createClassByQName("foo.bar.MyClass", myFixture.getFile())));
    });
  }

  @Test
  public void testCreateClassByQNameCanResolveUnqualifiedNamesOfBuiltinClasses() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final PsiFile file = myFixture.configureByText("a.py", "");
    final PyPsiFacade facade = PyPsiFacade.getInstance(myFixture.getProject());
    final PyClass builtinInt = ReadAction.computeBlocking(() -> facade.createClassByQName("int", file));
    assertNotNull(builtinInt);
    assertTrue(PyBuiltinCache.getInstance(file).isBuiltin(builtinInt));
  }
}
