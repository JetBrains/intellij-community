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

import com.intellij.idea.TestFor;
import com.intellij.lang.injection.InjectedLanguageManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.codeStyle.CommonCodeStyleSettings;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ObjectUtils;
import com.intellij.util.Processor;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.PyQuickFixTestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.codeInsight.PyCodeInsightSettings;
import com.jetbrains.python.codeInsight.imports.AutoImportQuickFix;
import com.jetbrains.python.codeInsight.imports.ImportCandidateHolder;
import com.jetbrains.python.codeInsight.imports.PythonImportUtils;
import com.jetbrains.python.formatter.PyCodeStyleSettings;
import com.jetbrains.python.inspections.PyUnusedImportsInspection;
import com.jetbrains.python.inspections.unresolvedReference.PyUnresolvedReferencesInspection;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyReferenceExpression;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.function.Consumer;

import static com.jetbrains.python.PyQuickFixTestFixtures.pyQuickFixFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static com.jetbrains.python.psi.PyUtil.as;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertIterableEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * @author Mikhail Golubev
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/quickFixes/PyAddImportQuickFixTest")
@Subsystems.QuickFixes
@Layers.Functional
public class PyAddImportQuickFixTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyQuickFixTestFixture> quickFix = pyQuickFixFixture(moduleFixture);

  @NotNull
  private PyCodeStyleSettings getPythonCodeStyleSettings() {
    return quickFix.get().getCodeStyleSettings().getCustomSettings(PyCodeStyleSettings.class);
  }

  // PY-10719
  @Test
  public void testBeforeImportAboveNoInspectionComment() {
    doMultiFileAutoImportTest("Import 'a'");
  }

  // PY-10719
  @Test
  public void testBetweenImportsAboveNoInspectionComment() {
    doMultiFileAutoImportTest("Import 'b'");
  }

  // PY-10719
  @Test
  public void testBeforeImportBelowFileCommentBlock() {
    doMultiFileAutoImportTest("Import 'a'");
  }

  // PY-10719 PY-26016
  @Test
  public void testBetweenStatementAndImportAboveBoundComments() {
    doMultiFileAutoImportTest("Import 'a'");
  }

  // PY-10719 PY-26016
  @Test
  public void testBeforeStatementBelowFileCommentBlock() {
    doMultiFileAutoImportTest("Import 'a'");
  }

  // PY-10719 PY-26016
  @Test
  public void testBeforeStatementAboveBoundComments() {
    doMultiFileAutoImportTest("Import 'a'");
  }

  // PY-10719 PY-26016
  @Test
  public void testBeforeImportAboveBoundCommentsBelowFileCommentBlock() {
    doMultiFileAutoImportTest("Import 'a'");
  }

  // PY-10719 PY-26016
  @Test
  public void testBetweenImportsAboveBoundComments() {
    doMultiFileAutoImportTest("Import 'b'");
  }

  // PY-10719 PY-26016
  @Test
  public void testBeforeImportBelowFileCommentBlockExceptNoInspectionComment() {
    doMultiFileAutoImportTest("Import 'a'");
  }

  // PY-10719 PY-26016
  @Test
  public void testBeforeStatementAboveBoundCommentsBelowFileCommentBlock() {
    doMultiFileAutoImportTest("Import 'a'");
  }

  // PY-10719 PY-53487
  @Test
  public void testBeforeStatementAboveNoInspectionComment() {
    doMultiFileAutoImportTest("Import 'a'");
  }

  // PY-19773
  @Test
  public void testReexportedName() {
    doMultiFileAutoImportTest("Import 'flask.request'");
  }

  @Test
  public void testOsPathFunctions() {
    Consumer<VirtualFile> fileConsumer = file -> {
      doMultiFileAutoImportTest("Import", fix -> {
        final List<ImportCandidateHolder> candidates = fix.getCandidates();
        final List<String> names = ContainerUtil.map(candidates, c -> c.getPresentableText());
        assertThat(names).containsExactlyInAnyOrder("os.path.commonpath");
        return true;
      });
    };
    quickFix.get().runWithAdditionalFileInLibDir(
      "ntpath.py",
      "def commonpath(paths):\n" +
      "    pass",
      f -> quickFix.get().runWithAdditionalFileInLibDir(
        "os.py",
        """
          if windows():
              import ntpath as path
          else:
              import posixpath as path""",
        f1 -> quickFix.get().runWithAdditionalFileInLibDir(
          "posixpath.py",
          "def commonpath(paths):\n" +
          "    pass",
          fileConsumer
        )
      )
    );
  }

  // PY-19975
  @Test
  public void testCanonicalNamesFromHigherLevelPackage() {
    doMultiFileAutoImportTest("Import", fix -> {
      final List<ImportCandidateHolder> candidates = fix.getCandidates();
      final List<String> names = ContainerUtil.map(candidates, c -> c.getPresentableText());
      assertIterableEquals(List.of("bar.MyClass", "foo.MyClass"), names);
      return true;
    });
  }

  // PY-22422
  @Test
  public void testAddParenthesesAndTrailingCommaToUpdatedFromImport() {
    getPythonCodeStyleSettings().FROM_IMPORT_WRAPPING = CommonCodeStyleSettings.WRAP_ALWAYS;
    getPythonCodeStyleSettings().FROM_IMPORT_NEW_LINE_BEFORE_RIGHT_PARENTHESIS = true;
    getPythonCodeStyleSettings().FROM_IMPORT_NEW_LINE_AFTER_LEFT_PARENTHESIS = true;
    getPythonCodeStyleSettings().FROM_IMPORT_PARENTHESES_FORCE_IF_MULTILINE = true;
    getPythonCodeStyleSettings().FROM_IMPORT_TRAILING_COMMA_IF_MULTILINE = true;
    doMultiFileAutoImportTest("Import 'bar from module'");
  }

  // PY-21563
  @Test
  public void testCombineFromImportsForReferencesInTypeComment() {
    doMultiFileAutoImportTest("Import 'typing.FrozenSet'");
  }

  // PY-25234
  @Test
  public void testBinarySkeletonStdlibModule() {
    quickFix.get().runWithAdditionalFileInLibDir(
      "re.py",
      "",
      (_) ->
        quickFix.get().runWithAdditionalFileInSkeletonDir(
          "sys.py",
          """
            # encoding: utf-8
            # module sys
            # from (built-in)
            # by generator 1.138
            path = 10""",
          (_) -> doMultiFileAutoImportTest("Import 'sys'")
        )
    );
  }

  // PY-25234
  @Test
  public void testUserSkeletonStdlibModule() {
    quickFix.get().runWithAdditionalClassEntryInSdkRoots(quickFix.get().getTestName(true) + "/site-packages", () -> {
      doMultiFileAutoImportTest("Import 'alembic'");
    });
  }

  // PY-16176
  @Test
  public void testAllVariantsSuggestedWhenExistingNonProjectImportFits() {
    doMultiFileAutoImportTest("Import", quickfix -> {
      final List<String> candidates = ContainerUtil.map(quickfix.getCandidates(), c -> c.getPresentableText());
      assertIterableEquals(List.of("time from datetime", "time"), candidates);
      return false;
    });
  }

  // PY-16176
  @Test
  public void testExistingImportsAlwaysSuggestedFirstEvenIfLonger() {
    doMultiFileAutoImportTest("Import", quickfix -> {
      final List<String> candidates = ContainerUtil.map(quickfix.getCandidates(), c -> c.getPresentableText());
      assertIterableEquals(List.of("ClassB from long.pkg.path", "short.ClassB"), candidates);
      return false;
    });
  }

  // PY-16176
  @Test
  public void testExistingImportsAlwaysSuggestedFirstEvenIfNonProject() {
    doMultiFileAutoImportTest("Import", quickfix -> {
      final List<String> candidates = ContainerUtil.map(quickfix.getCandidates(), c -> c.getPresentableText());
      assertIterableEquals(List.of("datetime from datetime", "mod.datetime"), candidates);
      return false;
    });
  }

  // PY-28752
  @Test
  public void testFullFromImportSourceNameInSuggestion() {
    doMultiFileAutoImportTest("Import 'ClassB from foo.bar.baz'");
  }

  // PY-24450
  @Test
  public void testAvailableForUnqualifiedDecoratorWithoutArguments() {
    doMultiFileAutoImportTest("Import 'pytest'");
  }

  // PY-24450
  @Test
  public void testUnavailableForUnqualifiedDecoratorWithArguments() {
    doMultiFileNegativeTest("Import 'pytest'");
  }

  // PY-20100
  @Test
  public void testAlwaysSplitFromImports() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_ALWAYS_SPLIT_FROM_IMPORTS = true;
    doMultiFileAutoImportTest("Import 'mod.bar'");
  }

  // PY-20976
  @Test
  public void testCombinedElementOrdering() {
    quickFix.get().runWithAdditionalFileInLibDir(
      "os/__init__.py",
      "",
      (_) ->
        quickFix.get().runWithAdditionalFileInLibDir(
          "os/path.py",
          "",
          (_) -> doTestProposedImportsOrdering(
            "path from sys", "first.path", "first.second.path", "os.path", "first._third.path")
        )
    );
  }

  // PY-20976
  @Test
  public void testOrderingLocalBeforeStdlib() {
    quickFix.get().runWithAdditionalFileInLibDir(
      "sys.py",
      "path = 10",
      (_) -> doTestProposedImportsOrdering("pkg.path", "sys.path")
    );
  }

  // PY-20976
  @Test
  public void testOrderingUnderscoreInPath() {
    quickFix.get().runWithAdditionalFileInLibDir(
      "sys.py",
      "path = 10",
      (_) -> doTestProposedImportsOrdering("first.second.path", "sys.path", "_private.path")
    );
  }

  // PY-20976
  @Test
  public void testOrderingSymbolBeforeModule() {
    doTestProposedImportsOrdering("first.module.foo", "first.a.foo");
  }

  // PY-20976
  @Test
  public void testOrderingModuleBeforePackage() {
    doTestProposedImportsOrdering("b.foo", "a.foo");
  }

  // PY-20976
  @Test
  public void testOrderingPathComponentsNumber() {
    doTestProposedImportsOrdering("c.foo", "b.c.foo", "a.b.c.foo");
  }

  // PY-20976
  @Test
  public void testOrderingWithExistingImport() {
    quickFix.get().runWithAdditionalFileInLibDir(
      "os/__init__.py",
      "",
      (_) ->
        quickFix.get().runWithAdditionalFileInLibDir(
          "os/path.py",
          "",
          (_) -> doTestProposedImportsOrdering("path from sys", "src.path", "os.path")
        )
    );
  }

  // PY-34818
  @Test
  public void testReferenceInsideFString() {
    quickFix.get().runWithLanguageLevel(LanguageLevel.PYTHON36, () -> {
      doMultiFileAutoImportTest("Import");
    });
  }

  // PY-23968
  @Test
  public void testOrderingOfNamesInFromImportBeginning() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_SORT_IMPORTS = true;
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_SORT_NAMES_IN_FROM_IMPORTS = true;
    doMultiFileAutoImportTest("Import");
  }

  // PY-23968
  @Test
  public void testOrderingOfNamesInFromImportInTheMiddle() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_SORT_IMPORTS = true;
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_SORT_NAMES_IN_FROM_IMPORTS = true;
    doMultiFileAutoImportTest("Import");
  }

  // PY-23968
  @Test
  public void testOrderingOfNamesInFromImportEnd() {
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_SORT_IMPORTS = true;
    getPythonCodeStyleSettings().OPTIMIZE_IMPORTS_SORT_NAMES_IN_FROM_IMPORTS = true;
    doMultiFileAutoImportTest("Import");
  }

  // PY-36374
  @Test
  public void testGlobalDefinitionDoesNotShadowCommonPackageAliasVariant() {
    doMultiFileAutoImportTest("Import", fix -> {
      List<ImportCandidateHolder> candidates = fix.getCandidates();
      ImportCandidateHolder importNumpyAsNpVariant = ContainerUtil.find(candidates, c -> {
        PsiDirectory dir = as(c.getImportable(), PsiDirectory.class);
        return dir != null && dir.getName().equals("numpy") && "np".equals(c.getAsName());
      });
      assertNotNull(importNumpyAsNpVariant);
      List<String> candidateText = ContainerUtil.map(fix.getCandidates(), c -> c.getPresentableText());
      quickFix.get().assertContainsInRelativeOrder(candidateText, "numpy as np", "pandas.np");
      return true;
    });
  }

  // PY-36374
  @Test
  public void testUnrelatedSubpackagesNotSuggestedForCommonPackageAliases() {
    doMultiFileAutoImportTest("Import", fix -> {
      ImportCandidateHolder onlyCandidate = assertThat(fix.getCandidates()).singleElement().actual();
      assertEquals("numpy as np", onlyCandidate.getPresentableText());
      return false;
    });
  }

  @Test
  public void testCommonPackageAlias() {
    doMultiFileAutoImportTest("Import");
  }

  // PY-46356
  @Test
  public void testCommonSubModuleAliasPlainImport() {
    PyCodeInsightSettings codeInsightSettings = PyCodeInsightSettings.getInstance();
    boolean oldPreferFromImport = codeInsightSettings.PREFER_FROM_IMPORT;
    codeInsightSettings.PREFER_FROM_IMPORT = false;
    try {
      doMultiFileAutoImportTest("Qualify with an imported module");
    }
    finally {
      codeInsightSettings.PREFER_FROM_IMPORT = oldPreferFromImport;
    }
  }

  // PY-46356
  @Test
  public void testCommonSubModuleAliasFromImport() {
    doMultiFileAutoImportTest("Import");
  }

  // PY-46358
  @Test
  public void testLocalPlainImportForCommonPackageAlias() {
    doMultiFileAutoImportTest("Import 'numpy as np' locally");
  }

  // PY-46358
  @Test
  public void testLocalFromImportForCommonPackageAlias() {
    doMultiFileAutoImportTest("Import 'matplotlib.pyplot as plt' locally");
  }

  // PY-46344
  @Test
  public void testImportAbstractContainersFromCollectionsABC() {
    Consumer<VirtualFile> fileConsumer = file -> {
      doMultiFileAutoImportTest("Import", fix -> {
        final List<String> candidates = ContainerUtil.map(fix.getCandidates(), c -> c.getPresentableText());
        assertNotNull(candidates);
        assertThat(candidates).contains("collections.abc.Sized");
        assertThat(candidates).doesNotContain("collections.Sized");
        return false;
      });
    };
    quickFix.get().runWithAdditionalFileInLibDir(
      "_collections_abc.py",
      """
        __all__ = ["Sized"]
        __name__ = "collections.abc"
        class Sized:
            pass
        """,
      fileConsumer
    );
  }

  // PY-58464
  @Test
  public void testDecimalCanonicalPath() {
    doMultiFileAutoImportTest("Import 'decimal.Decimal'");
  }

  // PY-75291
  @Test
  public void testTypeAliasStatement() {
    doMultiFileAutoImportTest("Import 'lib.ExampleType'");
  }

  // PY-87970
  @Test
  public void testNestedClassAutoImport() {
    doMultiFileAutoImportTest("Import 'Outer.Inner from mod'");
  }

  // PY-87971
  @Test
  public void testNestedClassQualifiedAutoImport() {
    doMultiFileAutoImportTest("Import 'Outer.Inner from mod'");
  }

  // PY-87972
  @Test
  public void testQualifyWithAlreadyImportedModule() {
    doMultiFileAutoImportTest("Import 'src.MyClass from pkg'");
  }

  // PY-87972
  @Test
  public void testQualifyNestedClassWithAlreadyImportedModule() {
    doMultiFileAutoImportTest("Import 'src.Outer.Inner from pkg'");
  }

  // PY-88009
  @Test
  public void testQualifyWithRegularImport() {
    doMultiFileAutoImportTest("Import 'pkg.src.MyClass'");
  }

  // PY-88009
  @Test
  public void testQualifyNestedClassWithRegularImport() {
    doMultiFileAutoImportTest("Import 'pkg.src.Outer.Inner'");
  }

  @TestFor(issues = "PY-91528")
  @Test
  public void testPublicSiblingModuleReexportsPrivateModuleName() {
    doMultiFileAutoImportTest("Import 'mod.Something'");
  }

  @TestFor(issues = "PY-91528")
  @Test
  public void testPublicSiblingPackageReexportsPrivatePackageName() {
    doMultiFileAutoImportTest("Import 'impl.Something'");
  }

  @TestFor(issues = "PY-91528")
  @Test
  public void testPublicSiblingModuleWithDunderAllReexportsPrivateModuleName() {
    doMultiFileAutoImportTest("Import 'mod.Something'");
  }

  @TestFor(issues = "PY-91528")
  @Test
  public void testPlainImportInPublicSiblingModuleIsNotReexport() {
    doMultiFileAutoImportTest("Import '_mod.Something'");
  }

  @TestFor(issues = "PY-91528")
  @Test
  public void testStarImportInPublicSiblingModuleIsNotReexport() {
    doMultiFileAutoImportTest("Import '_mod.Something'");
  }

  @TestFor(issues = "PY-91528")
  @Test
  public void testStarImportInPublicSiblingStubIsReexport() {
    doMultiFileAutoImportTest("Import 'sock.Sock'");
  }

  @TestFor(issues = "PY-91528")
  @Test
  public void testPublicSiblingStubReexportsPrivateStubName() {
    doMultiFileAutoImportTest("Import 'sock.Sock'");
  }

  @TestFor(issues = "PY-91528")
  @Test
  public void testNonNamesakeSiblingIsNotConsidered() {
    doMultiFileAutoImportTest("Import '_mod.Something'");
  }

  @TestFor(issues = "PY-91528")
  @Test
  public void testParentPackageReexportPreferredOverSibling() {
    doMultiFileAutoImportTest("Import 'pkg.Something'");
  }

  // A new project has no source root. Its files are only in a content root.
  @TestFor(issues = "PY-93870")
  @Test
  public void testImportFromContentRootWithoutSourceRoot() {
    runWithoutSourceRoots(() -> doMultiFileAutoImportTest("Import 'module_a.function_a'"));
  }

  private void runWithoutSourceRoots(@NotNull Runnable runnable) {
    var module = quickFix.get().getFixture().getModule();
    var sourceRoots = ModuleRootManager.getInstance(module).getSourceRoots();
    for (VirtualFile root : sourceRoots) {
      PsiTestUtil.removeSourceRoot(module, root);
    }
    try {
      runnable.run();
    }
    finally {
      for (VirtualFile root : sourceRoots) {
        PsiTestUtil.addSourceRoot(module, root);
      }
    }
  }

  private void doTestProposedImportsOrdering(String @NotNull ... expected) {
    doMultiFileAutoImportTest("Import", fix -> {
      final List<String> candidates = ContainerUtil.map(fix.getCandidates(), c -> c.getPresentableText());
      assertNotNull(candidates);
      quickFix.get().assertContainsInRelativeOrder(candidates, expected);
      return false;
    });
  }

  private void doMultiFileAutoImportTest(@NotNull String hintPrefix) {
    doMultiFileAutoImportTest(hintPrefix, null);
  }

  private void doMultiFileAutoImportTest(@NotNull String hintPrefix, @Nullable Processor<? super AutoImportQuickFix> checkQuickfix) {
    CodeInsightTestFixture myFixture = quickFix.get().getFixture();
    configureMultiFileProject();

    final boolean applyFix = ReadAction.computeBlocking(() -> {
      final PsiElement hostUnderCaret = myFixture.getFile().findElementAt(myFixture.getCaretOffset());
      final PyReferenceExpression hostRefExpr = PsiTreeUtil.getParentOfType(hostUnderCaret, PyReferenceExpression.class);

      final InjectedLanguageManager injectionManager = InjectedLanguageManager.getInstance(myFixture.getProject());
      final PsiElement injectedUnderCaret = injectionManager.findInjectedElementAt(myFixture.getFile(), myFixture.getCaretOffset());
      final PyReferenceExpression injectionRefExpr = PsiTreeUtil.getParentOfType(injectedUnderCaret, PyReferenceExpression.class);

      final PyReferenceExpression unresolvedRefExpr = ObjectUtils.chooseNotNull(injectionRefExpr, hostRefExpr);
      assertNotNull(unresolvedRefExpr);
      final AutoImportQuickFix quickfix = PythonImportUtils.proposeImportFix(unresolvedRefExpr, unresolvedRefExpr.getReference());
      assertNotNull(quickfix);

      return checkQuickfix == null || checkQuickfix.process(quickfix);
    });
    if (applyFix) {
      myFixture.launchAction(myFixture.findSingleIntention(hintPrefix));
      myFixture.checkResultByFile(quickFix.get().getTestName(true) + "/main_after.py", true);
    }
  }

  private void doMultiFileNegativeTest(@NotNull String hintPrefix) {
    configureMultiFileProject();
    assertThat(quickFix.get().getFixture().filterAvailableIntentions(hintPrefix)).isEmpty();
  }

  private void configureMultiFileProject() {
    CodeInsightTestFixture myFixture = quickFix.get().getFixture();
    myFixture.copyDirectoryToProject(quickFix.get().getTestName(true), "");
    myFixture.enableInspections(PyUnresolvedReferencesInspection.class, PyUnusedImportsInspection.class);
    myFixture.configureByFile("main.py");
    myFixture.checkHighlighting(true, false, false);
  }
}
