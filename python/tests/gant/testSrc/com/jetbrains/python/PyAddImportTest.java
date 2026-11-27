// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Ref;
import com.intellij.psi.PsiReference;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.codeInsight.imports.AddImportHelper;
import com.jetbrains.python.codeInsight.imports.AddImportHelper.ImportPriority;
import com.jetbrains.python.fixtures.PyResolveTestFixture;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.inspections.unresolvedReference.PyUnresolvedReferencesInspection;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.stubs.PyClassNameIndex;
import com.jetbrains.python.psi.types.TypeEvalContext;
import com.jetbrains.python.refactoring.PyPsiRefactoringUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.Collection;

import static com.jetbrains.python.codeInsight.imports.AddImportHelper.ImportPriority.BUILTIN;
import static com.jetbrains.python.codeInsight.imports.AddImportHelper.ImportPriority.PROJECT;
import static com.jetbrains.python.codeInsight.imports.AddImportHelper.ImportPriority.THIRD_PARTY;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/addImport")
@Subsystems.QuickFixes
@Layers.Functional
public class PyAddImportTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/addImport");

  @Test
  public void testAddBuiltin() {
    py.get().runWithAdditionalFileInLibDir(
      "sys.py",
      "",
      (_) ->
        py.get().runWithAdditionalFileInLibDir(
          "datetime.py",
          "",
          (_) -> doAddImport("re", BUILTIN)
        )
    );
  }

  // PY-7400
  @Test
  public void testParens() {
    doAddOrUpdateFromImport("urllib", "unquote_plus", BUILTIN);
  }

  // PY-8034
  @Test
  public void testComment() {
    doAddOrUpdateFromImport("urllib", "unquote_plus", BUILTIN);
  }

  // PY-14765
  @Test
  public void testNewFirstImportInBuiltinGroup() {
    doAddImportWithResolveInProject("datetime", BUILTIN);
  }

  // PY-14765
  @Test
  public void testNewLastImportInBuiltinGroup() {
    py.get().runWithAdditionalFileInLibDir(
      "sys.py",
      "",
      (_) ->
        py.get().runWithAdditionalFileInLibDir(
          "datetime.py",
          "",
          (_) -> doAddImportWithResolveInProject("sys", BUILTIN)
        )
    );
  }

  // PY-14765
  @Test
  public void testNewFirstImportInProjectGroup() {
    doAddImportWithResolveInProject("a", PROJECT);
  }

  // PY-14765
  @Test
  public void testNewFirstImportInProjectGroupWithExistingBlankLineAbove() {
    doAddImportWithResolveInProject("a", PROJECT);
  }

  // PY-14765
  @Test
  public void testNewLastImportInProjectGroup() {
    doAddImportWithResolveInProject("b", PROJECT);
  }

  // PY-14765
  @Test
  public void testNewThirdPartyImportInBetween() {
    doAddImportWithResolveInProject("third_party", THIRD_PARTY);
  }

  // PY-12018
  @Test
  public void testNewFromImportFromSameModule() {
    doAddFromImport("mod", "b", THIRD_PARTY);
  }

  // PY-6020
  @Test
  public void testLocalFromImport() {
    doAddLocalImport("foo", "package.module");
  }

  // PY-6020
  @Test
  public void testLocalImport() {
    doAddLocalImport("module", null);
  }

  // PY-13668
  @Test
  public void testLocalImportInlineFunctionBody() {
    testLocalImport();
  }

  // PY-13668
  @Test
  public void testLocalImportInlineBranch() {
    testLocalImport();
  }

  // PY-18098
  @Test
  public void testIgnoreImportedAsModule() {
    doAddImport("numpy", THIRD_PARTY);
  }

  // PY-16373
  @Test
  public void testLocalImportQuickFixAvailable() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    py.get().runWithAdditionalFileInLibDir(
      "sys.py",
      "path = 10",
      (_) -> {
        myFixture.configureByFile(py.get().getTestName(true) + ".py");
        myFixture.enableInspections(PyUnresolvedReferencesInspection.class);
        assertNotNull(myFixture.findSingleIntention("Import 'sys' locally"));
      }
    );
  }

  // PY-23475
  @Test
  public void testModuleLevelDunder() {
    doAddFromImport("collections", "OrderedDict", BUILTIN);
  }

  // PY-23475
  @Test
  public void testModuleLevelDunderAndImportFromFuture() {
    doAddFromImport("collections", "OrderedDict", BUILTIN);
  }

  // PY-23475
  @Test
  public void testModuleLevelDunderAndExistingImport(){
    doAddFromImport("collections", "OrderedDict", BUILTIN);
  }

  // PY-23475
  @Test
  public void testModuleLevelDunderAndDocstring(){
    doAddFromImport("collections", "OrderedDict", BUILTIN);
  }

  // PY-6054
  @Test
  public void testRelativeImportFromSamePackage() {
    doTestRelativeImport("foo.baz", "baz_func", "foo/test");
  }

  // PY-6054
  @Test
  public void testRelativeImportFromAlreadyImportedModule() {
    doTestRelativeImport("foo.bar", "no", "foo/test");
  }

  // PY-6054
  @Test
  public void testRelativeImportInInitFile() {
    doTestRelativeImport("foo.src.baz", "func", "foo/test/__init__");
  }

  // PY-6054
  @Test
  public void testRelativeImportInFileWithMain() {
    doTestRelativeImport("foo.baz", "baz_func", "foo/test");
  }

  // PY-6054
  @Test
  public void testRelativeImportTooDeep() {
    doTestRelativeImport("pkg1.foo", "foo_func", "pkg1/pkg2/pkg3/pkg4/test");
  }

  // PY-6054
  @Test
  public void testRelativeImportTooDeepWithSameLevelUsed() {
    doTestRelativeImport("pkg1.foo", "foo_func", "pkg1/pkg2/pkg3/pkg4/test");
  }

  // PY-6054
  @Test
  public void testRelativeImportWithDotsOnly() {
    doTestRelativeImport("foo", "lib", "foo/bar/test");
  }

  @Test
  public void testImportForMethodCannotBeAdded() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    String testName = py.get().getTestName(true);
    myFixture.copyDirectoryToProject(testName, "");
    myFixture.configureByFile("main.py");
    Collection<PyClass> pyClasses = ReadAction.computeBlocking(() -> PyClassNameIndex.find("MyClass", myFixture.getProject(), false));
    PyClass pyClass = assertThat(pyClasses).singleElement().actual();
    TypeEvalContext typeEvalContext = TypeEvalContext.codeAnalysis(myFixture.getProject(), myFixture.getFile());
    PyFunction method = pyClass.findMethodByName("method", false, typeEvalContext);
    assertNotNull(method);
    Ref<Boolean> inserted = Ref.create();
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
      inserted.set(PyPsiRefactoringUtil.insertImport(myFixture.getFile(), method, null));
    });
    assertFalse(inserted.get());
    myFixture.checkResultByFile(testName + "/main.py");
  }

  private void doAddOrUpdateFromImport(final String path, final String name, final ImportPriority priority) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile(py.get().getTestName(true) + ".py");
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
      AddImportHelper.addOrUpdateFromImportStatement(myFixture.getFile(), path, name, null, priority, null);
    });
    myFixture.checkResultByFile(py.get().getTestName(true) + ".after.py");
  }

  private void doAddFromImport(final String path, final String name, final ImportPriority priority) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile(py.get().getTestName(true) + ".py");
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> AddImportHelper.addFromImportStatement(myFixture.getFile(), path, name, null, priority, null));
    myFixture.checkResultByFile(py.get().getTestName(true) + ".after.py");
  }

  private void doAddImport(final String name, final ImportPriority priority) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile(py.get().getTestName(true) + ".py");
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
      AddImportHelper.addImportStatement(myFixture.getFile(), name, null, priority, null);
    });
    myFixture.checkResultByFile(py.get().getTestName(true) + ".after.py");
  }

  private void doAddImportWithResolveInProject(final String name, final ImportPriority priority) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String testName = py.get().getTestName(true);
    myFixture.copyDirectoryToProject(testName, "");
    myFixture.configureByFile("main.py");
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
      AddImportHelper.addImportStatement(myFixture.getFile(), name, null, priority, null);
    });
    myFixture.checkResultByFile(testName + "/main.after.py");
  }

  /**
   * Add local import statement
   *
   * @param name      reference name in corresponding import element
   * @param qualifier if not {@code null} form {@code from qualifier import name} will be used, otherwise {@code import name}
   */
  private void doAddLocalImport(@NotNull final String name, @Nullable final String qualifier) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile(py.get().getTestName(true) + ".py");
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
      final PsiReference reference = PyResolveTestFixture.findReferenceByMarker(myFixture.getFile());
      if (qualifier != null) {
        AddImportHelper.addLocalFromImportStatement(reference.getElement(), qualifier, name, null);
      }
      else {
        AddImportHelper.addLocalImportStatement(reference.getElement(), name, null);
      }
    });
    myFixture.checkResultByFile(py.get().getTestName(true) + ".after.py");
  }

  private void doTestRelativeImport(final @NotNull String from, final @NotNull String name, final @NotNull String file) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String testName = py.get().getTestName(true);
    myFixture.copyDirectoryToProject(testName, "");
    myFixture.configureByFile(file + ".py");
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
      AddImportHelper.addOrUpdateFromImportStatement(myFixture.getFile(), from, name, null, PROJECT, null);
    });
    myFixture.checkResultByFile(testName + "/" + file + ".after.py");
  }
}
