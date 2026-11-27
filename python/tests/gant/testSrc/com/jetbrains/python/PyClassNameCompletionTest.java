// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.codeInsight.completion.CompletionType;
import com.intellij.codeInsight.lookup.Lookup;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.idea.TestFor;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFileSystemItem;
import com.intellij.psi.codeStyle.CommonCodeStyleSettings;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.fixtures.TestLookupElementPresentation;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.codeInsight.PyCodeInsightSettings;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.formatter.PyCodeStyleSettings;
import com.jetbrains.python.psi.PyQualifiedNameOwner;
import com.jetbrains.python.psi.resolve.QualifiedNameFinder;
import one.util.streamex.StreamEx;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/completion/className")
@Subsystems.CodeCompletion
@Layers.Functional
public class PyClassNameCompletionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py =
    pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/completion/className/");

  @Test
  public void testSimple() {
    doTest();
  }

  @Test
  public void testReuseExisting() {
    doTest();
  }

  @Test
  public void testQualified() {
    doTestWithoutFromImport();
  }

  @Test
  public void testFunction() {
    doTest();
  }

  @Test
  public void testModule() {
    py.get().runWithAdditionalFileInLibDir("collections.py", "", (_) -> doTest());
  }

  @Test
  public void testVariable() {
    py.get().runWithAdditionalFileInLibDir("datetime.py", "MAXYEAR = 10", (_) -> doTest());
  }

  @Test
  public void testSubmodule() {  // PY-7887
    doTest();
  }

  // PY-86175
  @Test
  public void testSubpackage() {
    doTest();
  }

  @Test
  public void testSubmoduleRegularImport() {  // PY-7887
    doTestWithoutFromImport();
  }

  @Test
  public void testStringLiteral() { // PY-10526
    doTest();
  }
  private void doTestWithoutFromImport() {
    final PyCodeInsightSettings settings = PyCodeInsightSettings.getInstance();
    boolean oldValue = settings.PREFER_FROM_IMPORT;
    settings.PREFER_FROM_IMPORT = false;
    try {
      doTest();
    }
    finally {
      settings.PREFER_FROM_IMPORT = oldValue;
    }
  }

  // PY-18688
  @Test
  public void testTypeComment() {
    doTest();
  }

  // PY-78475
  @Test
  public void testTypeAlias() {
    doTest();
  }

  // PY-22422
  @Test
  public void testReformatUpdatedFromImport() {
    getPythonCodeStyleSettings().FROM_IMPORT_WRAPPING = CommonCodeStyleSettings.WRAP_ALWAYS;
    getPythonCodeStyleSettings().FROM_IMPORT_NEW_LINE_BEFORE_RIGHT_PARENTHESIS = true;
    getPythonCodeStyleSettings().FROM_IMPORT_NEW_LINE_AFTER_LEFT_PARENTHESIS = true;
    getPythonCodeStyleSettings().FROM_IMPORT_PARENTHESES_FORCE_IF_MULTILINE = true;
    getPythonCodeStyleSettings().FROM_IMPORT_TRAILING_COMMA_IF_MULTILINE = true;
    doTest();
  }

  // PY-3563
  @Test
  public void testAlreadyImportedModulesPreference() {
    doTest();
  }

  // PY-25484
  @Test
  public void testClassReexportedThroughDunderAll() {
    doTest();
  }

  // PY-23475
  @Test
  public void testImportAddedAfterModuleLevelDunder() {
    doTest();
  }

  // PY-20976
  @Test
  public void testOrderingLexicographicalBaseline() {
    assertThat(doCompletionForQualifiedNames()).containsExactlyInAnyOrder("builtins.format", "a.foo", "b.foo");
  }

  // PY-20976
  @Test
  public void testOrderingLocalBeforeStdlib() {
    py.get().runWithAdditionalFileInLibDir(
      "sys.py",
      "path = 10",
      (_) -> doTestCompletionOrder("local_pkg.path", "local_pkg.local_module.path", "sys.path")
    );
  }

  // PY-20976
  @Test
  public void testOrderingSymbolBeforeModule() {
    doTestCompletionOrder("b.foo", "a.foo");
  }

  // PY-20976
  @Test
  public void testOrderingModuleBeforePackage() {
    doTestCompletionOrder("b.foo", "a.foo");
  }

  // PY-20976
  @Test
  public void testOrderingFileHasImportFromSameFile() {
    doTestCompletionOrder("b.foo", "a.foo");
  }

  // PY-20976
  @Test
  public void testOrderingPathComponentsNumber() {
    doTestCompletionOrder("c.foo", "b.c.foo", "a.b.c.foo");
  }

  // PY-20976
  @Test
  public void testCombinedOrdering() {
    py.get().runWithAdditionalFileInLibDir(
      "sys.py",
      "path = 10",
      (_) -> doTestCompletionOrder("combinedOrdering.path1", "first.foo.path", "sys.path")
    );
  }

  // PY-44586
  @Test
  public void testNoDuplicatesForStubsAndOverloads() {
    doExtendedCompletion();
    List<String> allVariants = py.get().getFixture().getLookupElementStrings();
    assertNotNull(allVariants);
    assertEquals(1, Collections.frequency(allVariants, "func"));
  }

  // PY-45541
  @Test
  public void testCanonicalImportPathUsedAsLookupTailText() {
    LookupElement[] lookupElements = doExtendedCompletion();
    LookupElement reexportedFunc = ContainerUtil.find(lookupElements, variant -> variant.getLookupString().equals("my_func"));
    assertNotNull(reexportedFunc);
    TestLookupElementPresentation funcPresentation = TestLookupElementPresentation.renderReal(reexportedFunc);
    assertEquals("pkg", funcPresentation.getTypeText());

    LookupElement notExportedVar = ContainerUtil.find(lookupElements, variant -> variant.getLookupString().equals("my_var"));
    assertNotNull(notExportedVar);
    TestLookupElementPresentation varPresentation = TestLookupElementPresentation.renderReal(notExportedVar);
    assertEquals("pkg.mod", varPresentation.getTypeText());
  }

  @Test
  @TestFor(issues = "PY-91528")
  public void testPublicSiblingReexportOfPrivateModule() {
    doTest();
  }

  // PY-46381
  @Test
  public void testThirdPartyPackageTestsNotSuggested() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    py.get().runWithAdditionalClassEntryInSdkRoots(py.get().getTestName(true) + "/site-packages", () -> {
      myFixture.copyDirectoryToProject(py.get().getTestName(true) + "/src", "");
      myFixture.configureByFile("main.py");
      LookupElement[] variants = myFixture.complete(CompletionType.BASIC, 2);
      assertNotNull(variants);
      List<String> variantQNames = ContainerUtil.mapNotNull(variants, PyClassNameCompletionTest::getElementQualifiedName);
      assertThat(variantQNames).doesNotContain("mypkg.test.test_mod.test_func");
      assertThat(variantQNames).contains("mod.test_func", "tests.test_func", "mypkg.mod.test_func");
    });
  }

  // PY-46381
  @Test
  public void testThirdPartyPackageBundledDependenciesNotSuggested() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    py.get().runWithAdditionalClassEntryInSdkRoots(py.get().getTestName(true) + "/site-packages", () -> {
      myFixture.copyDirectoryToProject(py.get().getTestName(true) + "/src", "");
      myFixture.configureByFile("main.py");
      LookupElement[] variants = myFixture.complete(CompletionType.BASIC, 2);
      assertNotNull(variants);
      List<String> variantQNames = ContainerUtil.mapNotNull(variants, PyClassNameCompletionTest::getElementQualifiedName);
      assertThat(variantQNames).doesNotContain("pip._vendor.requests", "pip._vendor.requests.request");
      assertThat(variantQNames).contains("requests", "requests.request");
    });
  }
  // PY-88016
  @Test
  public void testReuseExistingFromImportForModule() {
    doTest();
  }

  // PY-88016
  @Test
  public void testReuseExistingRegularImportForModule() {
    doTestWithoutFromImport();
  }

  // PY-88016
  @Test
  public void testReuseExistingFromImportForModuleViaAlias() {
    doTest();
  }

  // PY-80238
  @Test
  public void testOldStyleTypeAliasCompletion() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject(py.get().getTestName(true), "");
    myFixture.configureByFile("a.py");
    myFixture.complete(CompletionType.BASIC, 1);
    List<String> variants = myFixture.getLookupElementStrings();
    assertThat(variants).contains("OldStyleString", "OldStyleNumber", "OldStyleUnion");
  }

  // PY-80238
  @Test
  public void testNewTypeAliasCompletion() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject(py.get().getTestName(true), "");
    myFixture.configureByFile("a.py");
    myFixture.complete(CompletionType.BASIC, 1);
    List<String> variants = myFixture.getLookupElementStrings();
    assertThat(variants).contains("NewStyleString", "NewStyleNumber", "NewStyleUnion");
  }

  @Nullable
  private static String getElementQualifiedName(@NotNull LookupElement le) {
    PsiElement element = le.getPsiElement();
    if (element instanceof PyQualifiedNameOwner) {
      return ((PyQualifiedNameOwner)element).getQualifiedName();
    }
    else if (element instanceof PsiFileSystemItem) {
      return Objects.toString(QualifiedNameFinder.findShortestImportableQName((PsiFileSystemItem)element));
    }
    return null;
  }

  private void doTest() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    LookupElement[] lookupElements = doExtendedCompletion();
    if (lookupElements != null) {
      EdtTestUtil.runInEdtAndWait(() -> myFixture.finishLookup(Lookup.NORMAL_SELECT_CHAR));
    }
    myFixture.checkResultByFile(py.get().getTestName(true) + "/" + py.get().getTestName(true) + ".after.py", true);
  }

  private void doTestCompletionOrder(String @NotNull ... expected) {
    py.get().assertContainsInRelativeOrder(doCompletionForQualifiedNames(), expected);
  }

  private @NotNull List<String> doCompletionForQualifiedNames() {
    LookupElement[] lookupElements = doExtendedCompletion();
    return ReadAction.computeBlocking(() -> StreamEx.of(lookupElements)
      .map(LookupElement::getPsiElement)
      .nonNull()
      .map(PyClassNameCompletionTest::extractQualifiedName)
      .toList());
  }

  private LookupElement @Nullable [] doExtendedCompletion() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject(py.get().getTestName(true), "");
    myFixture.configureFromTempProjectFile(py.get().getTestName(true) + ".py");
    return myFixture.complete(CompletionType.BASIC, 2);
  }

  @Nullable
  private static String extractQualifiedName(@NotNull PsiElement element) {
    if (element instanceof PyQualifiedNameOwner) {
      return ((PyQualifiedNameOwner)element).getQualifiedName();
    }
    else {
      final PsiFileSystemItem item;
      if (element instanceof PsiDirectory) item = (PsiDirectory)element;
      else item = element.getContainingFile();

      return Objects.toString(QualifiedNameFinder.findShortestImportableQName(item));
    }
  }

  @NotNull
  private PyCodeStyleSettings getPythonCodeStyleSettings() {
    return py.get().getCodeStyleSettings().getCustomSettings(PyCodeStyleSettings.class);
  }
}
