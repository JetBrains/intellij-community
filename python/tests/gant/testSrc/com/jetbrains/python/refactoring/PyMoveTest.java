// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.refactoring;

import com.intellij.ide.fileTemplates.FileTemplate;
import com.intellij.ide.fileTemplates.FileTemplateManager;
import com.intellij.idea.TestFor;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiNamedElement;
import com.intellij.psi.codeStyle.CommonCodeStyleSettings;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.search.ProjectScope;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.refactoring.listeners.RefactoringEventData;
import com.intellij.refactoring.listeners.RefactoringEventListener;
import com.intellij.refactoring.move.moveFilesOrDirectories.MoveFilesOrDirectoriesProcessor;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.Consumer;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.codeInsight.PyCodeInsightSettings;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.formatter.PyCodeStyleSettings;
import com.jetbrains.python.namespacePackages.PyNamespacePackagesService;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyElement;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyTargetExpression;
import com.jetbrains.python.psi.stubs.PyClassNameIndex;
import com.jetbrains.python.psi.stubs.PyFunctionNameIndex;
import com.jetbrains.python.psi.stubs.PyVariableNameIndex;
import com.jetbrains.python.refactoring.move.moduleMembers.PyMoveModuleMembersHelper;
import com.jetbrains.python.refactoring.move.moduleMembers.PyMoveModuleMembersProcessor;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixture.getVirtualFileByName;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static com.jetbrains.python.refactoring.move.moduleMembers.PyMoveModuleMembersHelper.isMovableModuleMember;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.Refactoring
@Layers.Functional
public class PyMoveTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  private List<String> myEvents = new ArrayList<>();

  @BeforeEach
  void setUp() {
    var connection = py.get().getFixture().getProject().getMessageBus().connect(py.get().getTestRootDisposable());
    connection.subscribe(RefactoringEventListener.REFACTORING_EVENT_TOPIC, new RefactoringEventListener() {
      @Override
      public void refactoringStarted(String refactoringId, RefactoringEventData beforeData) {
        myEvents.add("started: " + refactoringId);
      }

      @Override
      public void refactoringDone(String refactoringId, RefactoringEventData afterData) {
        myEvents.add("done: " + refactoringId);
      }
    });
  }

  @Test
  public void testFunction() {
    doMoveSymbolTest("f", "b.py");
  }

  @Test
  public void testClass() {
    doMoveSymbolTest("C", "b.py");
  }

  // PY-11923
  @Test
  public void testTopLevelVariable() {
    doMoveSymbolTest("Y", "b.py");
  }

  // PY-11923
  @Test
  public void testMovableTopLevelAssignmentDetection() {
    py.get().getFixture().configureByFile("/refactoring/move/" + py.get().getTestName(true) + ".py");
    ReadAction.runBlocking(() -> {
      assertFalse(isMovableModuleMember(findFirstNamedElement("X1")));
      assertFalse(isMovableModuleMember(findFirstNamedElement("X3")));
      assertFalse(isMovableModuleMember(findFirstNamedElement("X2")));
      assertFalse(isMovableModuleMember(findFirstNamedElement("X4")));
      assertFalse(isMovableModuleMember(findFirstNamedElement("X5")));
      assertFalse(isMovableModuleMember(findFirstNamedElement("X6")));
      assertFalse(isMovableModuleMember(findFirstNamedElement("X7")));
      assertTrue(isMovableModuleMember(findFirstNamedElement("X8")));
    });
  }

  // PY-15348
  @Test
  public void testCollectMovableModuleMembers() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile("/refactoring/move/" + py.get().getTestName(true) + ".py");
    final List<PyElement> members = ReadAction.computeBlocking(() -> PyMoveModuleMembersHelper.getTopLevelModuleMembers((PyFile)myFixture.getFile()));
    final List<String> names = ReadAction.computeBlocking(() -> ContainerUtil.map(members, element -> element.getName()));
    assertThat(names).containsExactlyInAnyOrder("CONST", "C", "outer_func");
  }

  // PY-3929
  // PY-4095
  @Test
  public void testImportAs() {
    doMoveSymbolTest("f", "b.py");
  }

  // PY-3929
  @Test
  public void testQualifiedImport() {
    doMoveSymbolTest("f", "b.py");
  }

  // PY-4074
  @Test
  public void testNewModule() {
    doMoveSymbolTest("f", "b.py");
  }

  // PY-4098
  @Test
  public void testPackageImport() {
    doMoveSymbolTest("f", "b.py");
  }

  // PY-4130
  // PY-4131
  @Test
  public void testDocstringTypes() {
    doMoveSymbolTest("C", "b.py");
  }

  // PY-4182
  @Test
  public void testInnerImports() {
    doMoveSymbolTest("f", "b.py");
  }

  // PY-5489
  @Test
  public void testImportSlash() {
    doMoveSymbolTest("function_2", "file2.py");
  }

  // PY-5489
  @Test
  public void testImportFirstWithSlash() {
    doMoveSymbolTest("function_1", "file2.py");
  }

  // PY-4545
  @Test
  public void testBaseClass() {
    doMoveSymbolTest("B", "b.py");
  }

  // PY-4379
  @Test
  public void testModule() {
    doMoveFileTest("p1/p2/m1.py", "p1");
  }

  // PY-5168
  @Test
  public void testModuleToNonPackage() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> doMoveFileTest("p1/p2/m1.py", "nonp3"));
  }

  // PY-6432, PY-15347
  @Test
  public void testStarImportWithUsages() {
    doMoveSymbolTest("f", "c.py");
  }

  // PY-6447
  @Test
  public void testFunctionToUsage() {
    doMoveSymbolTest("f", "b.py");
  }

  // PY-5850
  @Test
  public void testSubModuleUsage() {
    doMoveSymbolTest("f", "b.py");
  }

  // PY-6465
  @Test
  public void testUsageFromFunction() {
    doMoveSymbolTest("use_f", "b.py");
  }

  // PY-6571
  @Test
  public void testStarImportUsage() {
    doMoveSymbolTest("g", "c.py");
  }

  // PY-13870
  @Test
  public void testConditionalImport() {
    doMoveFileTest("mod2.py", "pkg1");
  }

  // PY-13870
  @Test
  public void testConditionalImportFromPackage() {
    doMoveFileTest("pkg1/mod2.py", "");
  }

  // PY-14439
  @Test
  public void testConditionalImportFromPackageToPackage() {
    doMoveFileTest("pkg1", "pkg2");
  }

  // PY-14979
  @Test
  public void testTemplateAttributesExpansionInCreatedDestinationModule() {
    final FileTemplateManager instance = FileTemplateManager.getInstance(py.get().getFixture().getProject());
    final FileTemplate template = instance.getInternalTemplate("Python Script");
    assertNotNull(template);
    final String oldTemplateContent = template.getText();
    try {
      template.setText("NAME = '${NAME}'");
      doMoveSymbolTest("C", "b.py");
    }
    finally {
      template.setText(oldTemplateContent);
    }
  }

  // PY-7378
  @Test
  public void testMoveNamespacePackage1() {
    doMoveFileTest("nspkg/nssubpkg", "");
  }

  // PY-7378
  @Test
  public void testMoveNamespacePackage2() {
    doMoveFileTest("nspkg/nssubpkg/a.py", "");
  }

  // PY-7378
  @Test
  public void testMoveNamespacePackage3() {
    doMoveFileTest("nspkg/nssubpkg/a.py", "nspkg");
  }

  // PY-14384
  @Test
  public void testRelativeImportInsideNamespacePackage() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    String fileName = "nspkg/nssubpkg";
    String toDirName = "";
    doComparingDirectories(testDir -> {
      PyNamespacePackagesService.getInstance(myFixture.getModule())
        .toggleMarkingAsNamespacePackage(testDir.findFileByRelativePath("nspkg"));

      final Project project = myFixture.getProject();
      final PsiManager manager = PsiManager.getInstance(project);
      final VirtualFile virtualFile = testDir.findFileByRelativePath(fileName);
      assertNotNull(virtualFile);
      PsiElement file = manager.findFile(virtualFile);
      if (file == null) {
        file = manager.findDirectory(virtualFile);
      }
      assertNotNull(file);
      final VirtualFile toVirtualDir = testDir.findFileByRelativePath(toDirName);
      assertNotNull(toVirtualDir);
      final PsiDirectory toDir = manager.findDirectory(toVirtualDir);
      new MoveFilesOrDirectoriesProcessor(project, new PsiElement[]{file}, toDir, false, false, null, null).run();

      PyNamespacePackagesService.getInstance(myFixture.getModule()).setNamespacePackageFolders(new ArrayList<>());
    });
  }

  // PY-14384
  @Test
  public void testRelativeImportInsideNormalPackage() {
    doMoveFileTest("nspkg/nssubpkg", "");
  }

  // PY-14432
  @Test
  public void testRelativeImportsInsideMovedModule() {
    doMoveFileTest("pkg1/subpkg1", "");
  }


  // PY-14432
  @Test
  public void testRelativeImportSourceWithSpacesInsideMovedModule() {
    doMoveFileTest("pkg/subpkg1/a.py", "");
  }

  // PY-14595
  @Test
  public void testNamespacePackageUsedInMovedFunction() {
    doMoveSymbolTest("func", "b.py");
  }

  // PY-14599
  @Test
  public void testMoveFunctionFromUnimportableModule() {
    doMoveSymbolTest("func", "dst.py");
  }

  // PY-14599
  @Test
  public void testMoveUnreferencedFunctionToUnimportableModule() {
    doMoveSymbolTest("func", "dst-unimportable.py");
  }

  // PY-14599
  @Test
  public void testMoveReferencedFunctionToUnimportableModule() {
    try {
      doMoveSymbolTest("func", "dst-unimportable.py");
      fail();
    }
    catch (IncorrectOperationException e) {
      assertEquals("Cannot use a module name 'dst-unimportable.py' in imports", e.getMessage());
    }
  }

  @Test
  public void testRelativeImportOfNameFromInitPy() {
    doMoveFileTest("pkg/subpkg2", "");
  }

  // PY-15218
  @Test
  public void testImportForMovedElementWithPreferredQualifiedImportStyle() {
    final boolean defaultImportStyle = PyCodeInsightSettings.getInstance().PREFER_FROM_IMPORT;
    try {
      PyCodeInsightSettings.getInstance().PREFER_FROM_IMPORT = false;
      doMoveSymbolTest("bar", "b.py");
    }
    finally {
      PyCodeInsightSettings.getInstance().PREFER_FROM_IMPORT = defaultImportStyle;
    }
  }

  @TestFor(issues = "PY-6591")
  @Test
  public void testImportForMovedElementWithPreferredQualifiedImportStyleModule() {
    final boolean defaultImportStyle = PyCodeInsightSettings.getInstance().PREFER_FROM_IMPORT;
    try {
      PyCodeInsightSettings.getInstance().PREFER_FROM_IMPORT = false;
      doMoveSymbolTest("usage", "lib/dst.py");
    }
    finally {
      PyCodeInsightSettings.getInstance().PREFER_FROM_IMPORT = defaultImportStyle;
    }
  }

  @TestFor(issues = "PY-6591")
  @Test
  public void testImportForMovedElementWithPreferredFromImportStyleModule() {
    doMoveSymbolTest("usage", "lib/dst.py");
  }

  @TestFor(issues = "PY-84659")
  @Test
  public void testQualifiedUsageRespectsPreferFromImport() {
    final boolean defaultImportStyle = PyCodeInsightSettings.getInstance().PREFER_FROM_IMPORT;
    try {
      PyCodeInsightSettings.getInstance().PREFER_FROM_IMPORT = true;
      doMoveSymbolTest("C", "lib/dst.py");
    }
    finally {
      PyCodeInsightSettings.getInstance().PREFER_FROM_IMPORT = defaultImportStyle;
    }
  }

  // PY-10553
  @Test
  public void testMoveModuleWithSameNameAsSymbolInside() {
    doMoveFileTest("Animals/Carnivore.py", "Animals/test");
  }

  // PY-14617
  @Test
  public void testOldStyleRelativeImport() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> doMoveFileTest("pkg/a.py", ""));
  }

  // PY-14617
  @Test
  public void testRelativeImportsToModulesInSameMovedPackageNotUpdated() {
    doMoveFileTest("pkg/subpkg", "");
  }

  // PY-14617
  @Test
  public void testUsagesOfUnqualifiedOldStyleRelativeImportsInsideMovedModule() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> doMoveFileTest("pkg/m1.py", ""));
  }

  // PY-15324
  @Test
  public void testInterdependentSymbols() {
    doMoveSymbolsTest("b.py", "f", "A");
  }

  // PY-15343
  @Test
  public void testDunderAll() {
    doMoveSymbolTest("func", "b.py");
  }

  // PY-54168
  @Test
  public void testMoveFromInitPyPreserveDunderAll() {
    doMoveSymbolTest("MyClass", "my_class.py");
  }

  // PY-54168
  @Test
  public void testMoveInHierarchyUpdatesDunderAllInInitPy() {
    doMoveSymbolTest("MyClass", "new.py");
  }

  // PY-15343
  @Test
  public void testDunderAllSingleElementTuple() {
    doMoveSymbolTest("func", "b.py");
  }

  // PY-15343
  @Test
  public void testDunderAllTwoElementsTuple() {
    doMoveSymbolTest("func", "b.py");
  }

  // PY-15342
  @Test
  public void testGlobalStatementWithSingleName() {
    doMoveSymbolTest("VAR", "b.py");
  }

  // PY-15342
  @Test
  public void testGlobalStatementWithTwoNames() {
    doMoveSymbolTest("VAR", "b.py");
  }

  // PY-15342
  @Test
  public void testGlobalStatementOnly() {
    doMoveSymbolTest("VAR", "b.py");
  }

  // PY-15350
  @Test
  public void testMoveSymbolFromStatementList() {
    doMoveSymbolsTest("b.py", "func", "C");
  }

  // PY-14811
  @Test
  public void testUsageFromFunctionResolvesToDunderAll() {
    doMoveSymbolTest("use_foo", "c.py");
  }

  // PY-14811
  @Test
  public void testUsageFromFunctionResolvesToDunderAllWithAlias() {
    doMoveSymbolTest("use_foo", "c.py");
  }

  // PY-21366
  @Test
  public void testFromImportAliases() {
    doMoveSymbolTest("func", "b.py");
  }

  // PY-21292
  @Test
  public void testStaleFromImportsRemovedWhenSeveralMovedSymbolsUsedInSameModule() {
    doMoveSymbolsTest("b.py", "A", "B");
  }

  // PY-21292
  @Test
  public void testStaleFromImportRemovedWhenNewImportCombinedWithExistingImport() {
    doMoveSymbolTest("A", "b.py");
  }

  // PY-20427
  @Test
  public void testQualifiedReferenceInDestinationModule() {
    doMoveSymbolTest("FOO", "b.py");
  }

  // PY-21220
  @Test
  public void testReferenceToClassWithNewInMovedSymbol() {
    doMoveSymbolTest("fnToMove", "toFile.py");
  }

  // PY-22422
  @Test
  public void testReformatFromImports() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_JOIN_FROM_IMPORTS_WITH_SAME_SOURCE = true;
    getPythonCodeStyleSettings().FROM_IMPORT_WRAPPING = CommonCodeStyleSettings.WRAP_ALWAYS;
    getPythonCodeStyleSettings().FROM_IMPORT_PARENTHESES_FORCE_IF_MULTILINE = true;
    getPythonCodeStyleSettings().FROM_IMPORT_NEW_LINE_AFTER_LEFT_PARENTHESIS = true;
    getPythonCodeStyleSettings().FROM_IMPORT_NEW_LINE_BEFORE_RIGHT_PARENTHESIS = true;
    getPythonCodeStyleSettings().FROM_IMPORT_TRAILING_COMMA_IF_MULTILINE = true;
    doMoveSymbolTest("func", "b.py");
  }

  // PY-24365
  @Test
  public void testOptimizeImportsAfterMoveInvalidatesMembersToBeMoved() {
    doMoveSymbolsTest("dst.py", "Class1", "Class2");
  }

  // PY-24365
  @Test
  public void testCleanupImportsAfterMove() {
    doMoveSymbolsTest("other.py", "C1", "C2");
  }

  // PY-18216
  @Test
  public void testMoveSymbolDoesntReorderImportsInOriginFile() {
    doMoveSymbolTest("func", "other.py");
  }

  // PY-18216
  @Test
  public void testMoveSymbolDoesntReorderImportsInUsageFile() {
    doMoveSymbolTest("func", "other.py");
  }

  // PY-18216
  @Test
  public void testMoveFileDoesntReorderImports() {
    doMoveFileTest("b.py", "pkg");
  }

  @TestFor(issues = "PY-91608")
  @Test
  public void testMoveModuleInLazyModules() {
    doMoveFileTest("pkg1/m1.py", "pkg2");
  }

  @TestFor(issues = "PY-91608")
  @Test
  public void testMovePackageInLazyModules() {
    doMoveFileTest("pkg1", "pkg2");
  }

  @TestFor(issues = "PY-91608")
  @Test
  // Modules cannot be re-exported as classes and functions
  // `pkg` re-exporting `mod` from `pkg/subpkg/mod.py` doesn't
  // make it available for importing as `import pkg.mod` for `from pkg.mod import smth`.
  public void testMoveReexportedModuleInLazyModules() {
    doMoveFileTest("pkg/subpkg1/m1.py", "pkg/subpkg2");
  }

  // PY-20100
  @Test
  public void testMoveDoesntMergeFromImportsAccordingToCodeStyle() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_ALWAYS_SPLIT_FROM_IMPORTS = true;
    doMoveSymbolsTest("dst.py", "func");
  }

  // PY-8415
  @Test
  public void testMoveSymbolDoesntCreateInitPyInSourceRoot() {
    doComparingDirectories(testDir -> {
      final VirtualFile sourceRoot = testDir.findFileByRelativePath("src");
      py.get().runWithSourceRoots(Collections.singletonList(sourceRoot), () -> moveSymbols(testDir, "src/pkg/subpkg/b.py", "MyClass"));
    });
  }

  @Test
  public void testMoveSymbolFromTopLevelModuleToNewPackageCreatesInitPy() {
    doComparingDirectories(testDir -> {
      moveSymbols(testDir, "pkg/subpkg/b.py", "MyClass");
    });
  }

  //PY-44858
  @Test
  public void testMoveNotCreateInitPyForNamespacePackagesToAnotherDirectory() {
    doMoveSymbolsTest("pkg/subpkg/B/module_b.py", "myfunc");
  }

  //PY-44858
  @Test
  public void testMoveNotCreateInitPyForNamespacePackagesInSameDirectory() {
    doMoveSymbolsTest("pkg/subpkg/module_b.py", "myfunc");
  }

  //PY-44858
  @Test
  public void testMoveNotCreateInitPyForNamespacePackagesToParentDirectory() {
    doMoveSymbolsTest("pkg/subpkg/B/module_b.py", "myfunc");
  }

  //PY-44858
  @Test
  public void testMoveNotCreateInitPyForNamespacePackagesToChildDirectory() {
    doMoveSymbolsTest("pkg/subpkg/A/B/module_b.py", "myfunc");
  }

  // PY-23968
  @Test
  public void testUpdatingNamesInFromImportsRespectsOrder() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_SORT_IMPORTS = true;
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_SORT_NAMES_IN_FROM_IMPORTS = true;
    doMoveSymbolTest("func", "dst.py");
  }

  // PY-16221
  @Test
  public void testFromFutureImports() {
    doMoveSymbolTest("C", "b.py");
  }

  // PY-16221
  @Test
  public void testExistingFromFutureImportsNotDuplicated() {
    doMoveSymbolTest("C", "b.py");
  }

  // PY-23831
  @Test
  public void testWithImportedForwardReferencesInTypeHints() {
    doMoveSymbolTest("test", "dst.py");
  }

  // PY-23831
  @Test
  public void testWithImportedFunctionTypeComments() {
    doMoveSymbolTest("test", "dst.py");
  }

  // PY-23831
  @Test
  public void testWithImportedTypeComments() {
    doMoveSymbolTest("test", "dst.py");
  }

  @TestFor(issues = "PY-86616")
  @Test
  public void testMoveEvents() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    var fileA = myFixture.configureByText("a.py", "class C: pass");
    var destination = myFixture.configureByText("b.py", "").getVirtualFile();
    var pyClass = PsiTreeUtil.findChildOfType(fileA, PyClass.class);

    EdtTestUtil.runInEdtAndWait(() -> {
      new PyMoveModuleMembersProcessor(new PyClass[]{pyClass}, destination.getPath()).run();
    });

    assertThat(myEvents).contains("started: refactoring.python.move.module.members", "done: refactoring.python.move.module.members");
  }

  private void doComparingDirectories(@NotNull Consumer<VirtualFile> testDirConsumer) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String root = "/refactoring/move/" + py.get().getTestName(true);
    final String rootBefore = root + "/before/src";
    final String rootAfter = root + "/after/src";

    final VirtualFile testDir = myFixture.copyDirectoryToProject(rootBefore, "");
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(myFixture.getProject()).commitAllDocuments());

    EdtTestUtil.runInEdtAndWait(() -> testDirConsumer.consume(testDir));

    final VirtualFile expectedDir = getVirtualFileByName(PythonTestUtil.getTestDataPath() + rootAfter);
    try {
      EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.assertDirectoriesEqual(expectedDir, testDir));
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

  private void doMoveFileTest(String fileName, String toDirName) {
    doComparingDirectories(testDir -> {
      final Project project = py.get().getFixture().getProject();
      final PsiManager manager = PsiManager.getInstance(project);
      final VirtualFile virtualFile = testDir.findFileByRelativePath(fileName);
      assertNotNull(virtualFile);
      PsiElement file = manager.findFile(virtualFile);
      if (file == null) {
        file = manager.findDirectory(virtualFile);
      }
      assertNotNull(file);
      final VirtualFile toVirtualDir = testDir.findFileByRelativePath(toDirName);
      assertNotNull(toVirtualDir);
      final PsiDirectory toDir = manager.findDirectory(toVirtualDir);
      new MoveFilesOrDirectoriesProcessor(project, new PsiElement[]{file}, toDir, false, false, null, null).run();
    });
  }

  private void doMoveSymbolsTest(@NotNull String toFileName, String... symbolNames) {
    doComparingDirectories(testDir -> moveSymbols(testDir, toFileName, symbolNames));
  }

  private void moveSymbols(@NotNull VirtualFile testDir, @NotNull String toFileName, String @NotNull ... symbolNames) {
    final PsiNamedElement[] symbols = ContainerUtil.map2Array(symbolNames, PsiNamedElement.class, name -> {
      final PsiNamedElement found = findFirstNamedElement(name);
      assertNotNull(found, "Symbol '" + name + "' does not exist");
      return found;
    });

    final VirtualFile toVirtualFile = testDir.findFileByRelativePath(toFileName);
    final String path = toVirtualFile != null ? toVirtualFile.getPath() : (testDir.getPath() + "/" + toFileName);
    new PyMoveModuleMembersProcessor(symbols, path).run();
  }

  private void doMoveSymbolTest(String symbolName, String toFileName) {
    doMoveSymbolsTest(toFileName, symbolName);
  }

  @Nullable
  private PsiNamedElement findFirstNamedElement(String name) {
    final Project project = py.get().getFixture().getProject();
    final GlobalSearchScope scope = ProjectScope.getProjectScope(project);

    final Collection<PyClass> classes = ReadAction.computeBlocking(() -> PyClassNameIndex.find(name, project, scope));
    if (classes.size() > 0) {
      return classes.iterator().next();
    }
    final Collection<PyFunction> functions = ReadAction.computeBlocking(() -> PyFunctionNameIndex.find(name, project, scope));
    if (functions.size() > 0) {
      return functions.iterator().next();
    }
    final Collection<PyTargetExpression> targets = ReadAction.computeBlocking(() -> PyVariableNameIndex.find(name, project, scope));
    if (targets.size() > 0) {
      return targets.iterator().next();
    }
    return null;
  }

  @NotNull
  private PyCodeStyleSettings getPythonCodeStyleSettings() {
    return py.get().getCodeStyleSettings().getCustomSettings(PyCodeStyleSettings.class);
  }
}
