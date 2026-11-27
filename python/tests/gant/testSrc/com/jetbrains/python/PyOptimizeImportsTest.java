// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.codeInsight.actions.OptimizeImportsAction;
import com.intellij.ide.DataManager;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.codeStyle.CommonCodeStyleSettings;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.formatter.PyCodeStyleSettings;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyImportStatementBase;
import com.jetbrains.python.psi.impl.PyFileImpl;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/optimizeImports")
@Subsystems.QuickFixes
@Layers.Functional
public class PyOptimizeImportsTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/optimizeImports");

  @NotNull
  private PyCodeStyleSettings getPythonCodeStyleSettings() {
    return py.get().getCodeStyleSettings().getCustomSettings(PyCodeStyleSettings.class);
  }

  @Test
  public void testSimple() {
    doTest();
  }

  @Test
  public void testOneOfMultiple() {
    doTest();
  }

  @Test
  public void testImportStar() {
    doTest();
  }

  @Test
  public void testImportStarOneOfMultiple() {
    doTest();
  }

  @Test
  public void testTryExcept() {
    doTest();
  }

  @Test
  public void testFromFuture() {
    doTest();
  }

  @Test
  public void testUnresolved() {  // PY-2201
    doTest();
  }
  
  @Test
  public void testSuppressed() {  // PY-5228
    doTest();
  }

  // PY-4330
  @Test
  public void testSuppressedWithLegacyUnresolvedReferencesId() {
    doTest();
  }

  @Test
  public void testSplit() {
    doTest();
  }

  @Test
  public void testOrderByType() {
    py.get().runWithAdditionalFileInLibDir(
      "sys.py",
      "",
      (_) ->
        py.get().runWithAdditionalFileInLibDir(
          "datetime.py",
          "",
          (_) -> doTest()
        )
    );
  }

  // PY-12018
  @Test
  public void testAlphabeticalOrder() {
    py.get().runWithAdditionalFileInLibDir(
      "sys.py",
      "",
      (_) ->
        py.get().runWithAdditionalFileInLibDir(
          "datetime.py",
          "",
          (_) -> doTest()
        )
    );
  }

  @Test
  public void testInsertBlankLines() {  // PY-8355
    py.get().runWithAdditionalFileInLibDir(
      "sys.py",
      "",
      (_) ->
        py.get().runWithAdditionalFileInLibDir(
          "datetime.py",
          "",
          (_) -> doTest()
        )
    );
  }

  // PY-16351
  @Test
  public void testNoExtraBlankLineAfterImportBlock() {
    doMultiFileTest();
  }

  // PY-18521
  @Test
  public void testImportsFromTypingUnusedInTypeComments() {
    doTest();
  }

  // PY-18970
  @Test
  public void testLibraryRootInsideProject() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String testName = py.get().getTestName(true);
    myFixture.copyDirectoryToProject(testName, "");
    // An environment inside the project is excluded, so its paths stay library roots.
    py.get().addExcludedRoot("lib");
    final VirtualFile libDir = myFixture.findFileInTempDir("lib");
    assertNotNull(libDir);

    py.get().runWithAdditionalClassEntryInSdkRoots(libDir, () -> {
      myFixture.configureByFile("main.py");
      EdtTestUtil.runInEdtAndWait(() -> OptimizeImportsAction.actionPerformedImpl(DataManager.getInstance().getDataContext(myFixture.getEditor().getContentComponent())));
      myFixture.checkResultByFile(testName + "/main.after.py");
    });
  }
  
  // PY-22656
  @Test
  public void testPyiStubInInterpreterPaths() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String testName = py.get().getTestName(true);
    myFixture.copyDirectoryToProject(testName, "");

    py.get().runWithAdditionalClassEntryInSdkRoots(testName + "/stubs", () -> {
      myFixture.configureByFile("main.py");
      EdtTestUtil.runInEdtAndWait(() -> OptimizeImportsAction.actionPerformedImpl(DataManager.getInstance().getDataContext(myFixture.getEditor().getContentComponent())));
      myFixture.checkResultByFile(testName + "/main.after.py");
    });
  }

  // PY-18792
  @Test
  public void testDisableAlphabeticalOrder() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_SORT_IMPORTS = false;
    py.get().runWithAdditionalFileInLibDir(
      "sys.py",
      "",
      (_) ->
        py.get().runWithAdditionalFileInLibDir(
          "datetime.py",
          "",
          (_) -> doTest()
        )
    );
  }

  // PY-18792, PY-19292
  @Test
  public void testOrderNamesInsideFromImport() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_SORT_NAMES_IN_FROM_IMPORTS = true;
    doTest();
  }

  // PY-18792, PY-19292
  @Test
  public void testOrderNamesInsightFromImportDoesntAffectAlreadyOrderedImports() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_SORT_NAMES_IN_FROM_IMPORTS = true;
    doTest();
  }

  // PY-18792, PY-14176
  @Test
  public void testJoinFromImportsForSameSource() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_JOIN_FROM_IMPORTS_WITH_SAME_SOURCE = true;
    doTest();
  }
  
  // PY-18792, PY-14176
  @Test
  public void testJoinFromImportsForSameSourceAndSortNames() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_JOIN_FROM_IMPORTS_WITH_SAME_SOURCE = true;
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_SORT_NAMES_IN_FROM_IMPORTS = true;
    doTest();
  }

  // PY-18792, PY-14176
  @Test
  public void testJoinFromImportsDoesntAffectSingleImports() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_JOIN_FROM_IMPORTS_WITH_SAME_SOURCE = true;
    doTest();
  }

  // PY-18792, PY-14176
  @Test
  public void testJoinFromImportsIgnoresStarImports() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_JOIN_FROM_IMPORTS_WITH_SAME_SOURCE = true;
    doTest();
  }

  // PY-18792, PY-14176
  @Test
  public void testJoinFromImportsAndRelativeImports() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_JOIN_FROM_IMPORTS_WITH_SAME_SOURCE = true;
    doTest();
  }

  // PY-18792
  @Test
  public void testSortImportsByNameFirstWithinGroup() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_SORT_BY_TYPE_FIRST = false;
    doTest();
  }

  // PY-20159
  @Test
  public void testCaseInsensitiveOrderOfImports() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_CASE_INSENSITIVE_ORDER = true;
    doTest();
  }

  // PY-20159
  @Test
  public void testCaseInsensitiveOrderOfNamesInsideFromImports() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_SORT_NAMES_IN_FROM_IMPORTS = true;
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_CASE_INSENSITIVE_ORDER = true;
    doTest();
  }

  // PY-19674
  @Test
  public void testUnresolvedRelativeImportsShouldBeInProjectGroup() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String testName = py.get().getTestName(true);
    myFixture.copyDirectoryToProject(testName, "");
    myFixture.configureByFile("pkg/main.py");
    EdtTestUtil.runInEdtAndWait(() -> OptimizeImportsAction.actionPerformedImpl(DataManager.getInstance().getDataContext(myFixture.getEditor().getContentComponent())));
    myFixture.checkResultByFile(testName + "/pkg/main.after.py");
  }

  @Test
  public void testExtractImportBlockWithIntermediateComments() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile(py.get().getTestName(true) + ".py");
    final PyFileImpl file = assertInstanceOf(PyFileImpl.class, myFixture.getFile());
    final List<PyImportStatementBase> block = file.getImportBlock();
    assertEquals(2, block.size());
  }

  @Test
  public void testExtractImportBlockNoWhitespaceAtEnd() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile(py.get().getTestName(true) + ".py");
    final PyFileImpl file = assertInstanceOf(PyFileImpl.class, myFixture.getFile());
    final List<PyImportStatementBase> block = file.getImportBlock();
    assertEquals(2, block.size());
  }

  // PY-19836
  @Test
  public void testSameNameImportedWithDifferentAliasesInline() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_SORT_NAMES_IN_FROM_IMPORTS = true;
    doTest();
  }
  
  // PY-19836
  @Test
  public void testSameNameImportedWithDifferentAliases() {
    doTest();
  }

  // PY-19836
  @Test
  public void testSameModuleImportedWithDifferentAliases() {
    doTest();
  }

  // PY-18972
  @Test
  public void testReferencesInFStringLiterals() {
    py.get().runWithLanguageLevel(
      LanguageLevel.PYTHON36,
      () ->
        py.get().runWithAdditionalFileInLibDir(
          "sys.py",
          "",
          (_) ->
            py.get().runWithAdditionalFileInLibDir(
              "datetime.py",
              "",
              (_) -> doTest()
            )
        )
    );
  }

  // PY-22355
  @Test
  public void testParenthesesAndTrailingCommaInFromImports() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_JOIN_FROM_IMPORTS_WITH_SAME_SOURCE = true;
    getPythonCodeStyleSettings().FROM_IMPORT_WRAPPING = CommonCodeStyleSettings.WRAP_ALWAYS;
    getPythonCodeStyleSettings().FROM_IMPORT_PARENTHESES_FORCE_IF_MULTILINE = true;
    getPythonCodeStyleSettings().FROM_IMPORT_NEW_LINE_AFTER_LEFT_PARENTHESIS = true;
    getPythonCodeStyleSettings().FROM_IMPORT_NEW_LINE_BEFORE_RIGHT_PARENTHESIS = true;
    getPythonCodeStyleSettings().FROM_IMPORT_TRAILING_COMMA_IF_MULTILINE = true;
    doTest();
  }

  // PY-19837
  @Test
  public void testCommentsHandling() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_JOIN_FROM_IMPORTS_WITH_SAME_SOURCE = true;
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_SORT_NAMES_IN_FROM_IMPORTS = true;
    doTest();
  }

  // PY-19837
  @Test
  public void testKeepLicenseComment() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_JOIN_FROM_IMPORTS_WITH_SAME_SOURCE = true;
    doTest();
  }

  // PY-23035
  @Test
  public void testCommentsInsideParenthesesInCombinedFromImports() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_JOIN_FROM_IMPORTS_WITH_SAME_SOURCE = true;
    doTest();
  }

  // PY-23086
  @Test
  public void testTrailingCommentsInCombinedFromImports() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_JOIN_FROM_IMPORTS_WITH_SAME_SOURCE = true;
    doTest();
  }

  // PY-23104
  @Test
  public void testMultilineImportElementsInCombinedFromImports() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_JOIN_FROM_IMPORTS_WITH_SAME_SOURCE = true;
    doTest();
  }
  
  // PY-23125
  @Test
  public void testStackDanglingCommentsAtEnd() {
    doTest();
  }

  // PY-23578
  @Test
  public void testBlankLineBetweenDocstringAndFirstImportPreserved() {
    doTest();
  }

  // PY-23636
  @Test
  public void testBlankLineBetweenEncodingDeclarationAndFirstImportPreserved() {
    doTest();
  }

  // PY-25567
  @Test
  public void testExistingParenthesesInReorderedFromImport() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_SORT_NAMES_IN_FROM_IMPORTS = true;
    doTest();
  }

  // PY-25567
  @Test
  public void testExistingParenthesesInCombinedFromImports() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_JOIN_FROM_IMPORTS_WITH_SAME_SOURCE = true;
    doTest();
  }

  // PY-20100
  @Test
  public void testSplittingOfFromImports() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_ALWAYS_SPLIT_FROM_IMPORTS = true;
    doTest();
  }

  // PY-23475
  @Test
  public void testModuleLevelDunder() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_JOIN_FROM_IMPORTS_WITH_SAME_SOURCE = true;
    doTest();
  }

  // PY-23475
  @Test
  public void testModuleLevelDunderWithImportFromFutureAbove() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_JOIN_FROM_IMPORTS_WITH_SAME_SOURCE = true;
    doTest();
  }

  // PY-23475
  @Test
  public void testModuleLevelDunderWithImportFromFutureBelow() {
    doTest();
  }

  // PY-23475
  @Test
  public void testImportFromFutureWithRegularImports() {
    doTest();
  }

  // PEP 810: lazy import that is used must be preserved as-is.
  @Test
  public void testLazyImportPreserved() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON315, this::doTest);
  }

  // PEP 810: unused lazy import is removed just like a regular one.
  @Test
  public void testLazyImportUnusedRemoved() {
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON315, this::doTest);
  }

  // PEP 810: splitting `lazy from X import a, b` preserves the lazy prefix on every produced statement.
  @Test
  public void testLazyFromImportSplit() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_ALWAYS_SPLIT_FROM_IMPORTS = true;
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON315, this::doTest);
  }

  // PEP 810: two `lazy from X import ...` with the same source may be joined into one lazy statement.
  @Test
  public void testLazyFromImportsJoined() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_JOIN_FROM_IMPORTS_WITH_SAME_SOURCE = true;
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON315, this::doTest);
  }

  // PEP 810: lazy and non-lazy `from X import ...` with the same source must NOT be joined (different semantics).
  @Test
  public void testLazyAndNonLazyNotJoined() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_JOIN_FROM_IMPORTS_WITH_SAME_SOURCE = true;
    py.get().runWithLanguageLevel(LanguageLevel.PYTHON315, this::doTest);
  }

  private void doMultiFileTest() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String testName = py.get().getTestName(true);
    myFixture.copyDirectoryToProject(testName, "");
    myFixture.configureByFile("main.py");
    EdtTestUtil.runInEdtAndWait(() -> OptimizeImportsAction.actionPerformedImpl(DataManager.getInstance().getDataContext(myFixture.getEditor().getContentComponent())));
    myFixture.checkResultByFile(testName + "/main.after.py");
  }

  private void doTest() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByFile(py.get().getTestName(true) + ".py");
    EdtTestUtil.runInEdtAndWait(() -> OptimizeImportsAction.actionPerformedImpl(DataManager.getInstance().getDataContext(myFixture.getEditor().getContentComponent())));
    myFixture.checkResultByFile(py.get().getTestName(true) + ".after.py");
  }
}
