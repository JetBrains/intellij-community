/*
 * Copyright 2000-2018 JetBrains s.r.o.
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
package com.jetbrains.python.pyi;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ContentEntry;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Components;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.PyTypedElement;
import com.jetbrains.python.psi.types.TypeEvalContext;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static com.jetbrains.python.fixtures.PyTestFixture.assertType;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.Typing
@Components.TypeInference
@Layers.Functional
public class LegacyPyiTypeTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  private Disposable myDisposable;

  // return Disposable which undoes configuration
  public static Disposable addPyiStubsToContentRoot(CodeInsightTestFixture fixture) {
    final String path = fixture.getTestDataPath() + "/pyi/pyiStubs";
    final VirtualFile file = StandardFileSystems.local().refreshAndFindFileByPath(path);
    assertNotNull(file);
    file.refresh(false, true);
    ModuleRootModificationUtil.addContentRoot(fixture.getModule(), path);
    return () -> ModuleRootModificationUtil.updateModel(fixture.getModule(), model -> {
      for (ContentEntry entry : model.getContentEntries()) {
        if (file.equals(entry.getFile())) {
          model.removeContentEntry(entry);
        }
      }
    });
  }

  @AfterEach
  void tearDown() {
    if (myDisposable != null) {
      Disposer.dispose(myDisposable);
      myDisposable = null;
    }
  }

  private void doTest(@NotNull String expectedType) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject("pyi/type/" + py.get().getTestName(true), "");
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(myFixture.getProject()).commitAllDocuments());
    final String fileName = py.get().getTestName(false) + ".py";
    final var file = myFixture.configureByFile(fileName);
    final PsiElement element = ReadAction.computeBlocking(() -> myFixture.getElementAtCaret());
    assertInstanceOf(PyTypedElement.class, element);
    final PyTypedElement typedElement = (PyTypedElement)element;
    final Project project = ReadAction.computeBlocking(() -> element.getProject());
    assertType(expectedType, typedElement, TypeEvalContext.codeAnalysis(project, file));
    py.get().assertProjectFilesNotParsed(file);
    assertType(expectedType, typedElement, TypeEvalContext.userInitiated(project, file));
  }

  @Test
  public void testPyiOnPythonPath() {
    myDisposable = addPyiStubsToContentRoot(py.get().getFixture());
    doTest("int");
  }
}
