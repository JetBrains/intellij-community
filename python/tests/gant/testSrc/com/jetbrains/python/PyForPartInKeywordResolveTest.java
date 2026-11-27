// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiReference;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyResolveTestFixture;
import com.jetbrains.python.fixtures.PySingleFileResolveTestFixture;
import com.jetbrains.python.psi.PyFunction;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyResolveTestFixtures.pyResolveFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/resolve/keywords/forPart")
@Subsystems.CodeInsight
@Layers.Functional
public class PyForPartInKeywordResolveTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PySingleFileResolveTestFixture> resolve =
    pyResolveFixture(moduleFixture, this::doResolve, PythonTestUtil.getTestDataPath() + "/resolve/keywords/forPart");

  private PsiElement doResolve() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    String fileBase = resolve.get().getTestName(true);
    myFixture.configureByFile(fileBase + ".py");
    return ReadAction.computeBlocking(PyResolveTestFixture.findReferenceByMarker(myFixture.getFile())::resolve);
  }

  @Test
  public void testPositiveResolve() {
    resolve.get().assertResolvesTo(PyFunction.class, "__iter__");
    PsiReference ref = PyResolveTestFixture.findReferenceByMarker(resolve.get().getFixture().getFile());
    String fullText = ReadAction.computeBlocking(() -> ref.getElement().getText());
    String rangeText = ref.getRangeInElement().substring(fullText);
    assertEquals("in", rangeText);
  }

  @Test
  public void testBuiltinListResolve() {
    resolve.get().assertResolvesTo(PyFunction.class, "__iter__");
  }

  @Test
  public void testAiterResolve() {
    resolve.get().assertResolvesTo(PyFunction.class, "__aiter__");
  }

  @Test
  public void testOnlyGetItemUnresolved() {
    resolve.get().assertResolvesTo(PyFunction.class, "__getitem__");
  }

  @Test
  public void testUnknownUnresolved() {
    resolve.get().assertUnresolved();
  }
}
