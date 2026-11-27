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
package com.jetbrains.python;

import com.intellij.lang.injection.InjectedLanguageManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiReference;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PySingleFileResolveTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyReferenceOwner;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyResolveTestFixture.findMarkerOffset;
import static com.jetbrains.python.fixtures.PyResolveTestFixtures.pyResolveFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * @author Mikhail Golubev
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Layers.Functional
public class PyInjectionResolveTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PySingleFileResolveTestFixture> resolve = pyResolveFixture(moduleFixture, this::doResolve);

  private PsiElement doResolve() {
    CodeInsightTestFixture myFixture = resolve.get().getFixture();
    myFixture.configureByFile("resolve/" + resolve.get().getTestName(false) + ".py");
    final PsiFile psiFile = myFixture.getFile();
    final int markerOffset = findMarkerOffset(psiFile);
    final InjectedLanguageManager manager = InjectedLanguageManager.getInstance(myFixture.getProject());
    // The injected PSI and the resolve: both need a read action off the EDT.
    return ReadAction.computeBlocking(() -> {
      final PsiElement injectedElement = manager.findInjectedElementAt(psiFile, markerOffset);
      assertNotNull(injectedElement, "no injected element found at <ref> position");
      PsiReference reference = null;
      final PyReferenceOwner referenceOwner = PsiTreeUtil.getParentOfType(injectedElement, PyReferenceOwner.class);
      if (referenceOwner != null) {
        reference = referenceOwner.getReference();
      }
      assertNotNull(reference, "no reference found at <ref> position");
      return reference.resolve();
    });
  }

  @Test
  public void testTypeCommentReference() {
    resolve.get().assertResolvesTo(PyClass.class, "MyClass");
  }

  // PY-20863
  @Test
  public void testQuotedTypeReferenceInsideClass() {
    resolve.get().assertResolvesTo(LanguageLevel.PYTHON34, PyClass.class, "MyClass");
  }
  
  // PY-20863
  @Test
  public void testQuotedTypeReferenceInsideFunction() {
    resolve.get().assertResolvesTo(LanguageLevel.PYTHON34, PyClass.class, "MyClass");
  }
  
  // PY-20863
  @Test
  public void testQuotedTypeReferenceTopLevel() {
    resolve.get().assertResolvesTo(LanguageLevel.PYTHON34, PyClass.class, "MyClass");
  }

  // PY-20377
  @Test
  public void testFunctionTypeCommentParamTypeReference() {
    resolve.get().assertResolvesTo(PyClass.class, "MyClass");
  }

  // PY-20377
  @Test
  public void testFunctionTypeCommentReturnTypeReference() {
    resolve.get().assertResolvesTo(PyClass.class, "MyClass");
  }

  // PY-61858
  @Test
  public void testNewStyleGenericClassBoundForwardReference() {
    resolve.get().assertResolvesTo(PyClass.class, "MyClass");
  }

  // PY-61858
  @Test
  public void testNewStyleGenericFunctionBoundForwardReference() {
    resolve.get().assertResolvesTo(PyClass.class, "MyClass");
  }

  // PY-61858
  @Test
  public void testNewStyleGenericTypeAliasForwardReference() {
    resolve.get().assertResolvesTo(PyClass.class, "MyClass");
  }

  // PY-59986
  @Test
  public void testQuotedUnionTypeReferenceTopLevel() {
    resolve.get().assertResolvesTo(PyClass.class, "int");
  }

  // PY-88670
  @Test
  public void testQuotedTypeReferenceInTypeVar() {
    resolve.get().assertResolvesTo(PyClass.class, "int");
  }

}
