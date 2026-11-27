// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.util.QualifiedName;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.PythonTestUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.stubs.PyQualifiedNameCompletionMatcher.QualifiedNameMatcher;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/completion/notImportedQualifiedName")
@Subsystems.CodeCompletion
@Layers.Functional
public class PyNotImportedQualifiedNameCompletionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py =
    pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/completion/notImportedQualifiedName/");

  @Test
  public void testQualifiedNamesAlwaysMatchedByFirstComponentOfQualifier() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject(py.get().getTestName(false), "");
    myFixture.configureByFile("main.py");
    myFixture.completeBasic();
    List<String> variants = myFixture.getLookupElementStrings();
    assertNotNull(variants);
    assertThat(variants).doesNotContain("foo.bar.func");
    assertThat(variants).contains("bar.func", "baz.quux.func");
  }

  @Test
  public void testQualifiedNamesAlwaysMatchedByFirstComponentOfQualifierWithEmptyAttributeName() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject(py.get().getTestName(false), "");
    myFixture.configureByFile("main.py");
    myFixture.completeBasic();
    List<String> variants = myFixture.getLookupElementStrings();
    assertNotNull(variants);
    assertThat(variants).doesNotContain("foo.bar.func");
    assertThat(variants).contains("bar.func", "bar.func1");
  }

  // PY-47281
  @Test
  public void testVariantsFromInternalThirdPartyModulesExcludedUnlessExported() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    py.get().runWithAdditionalClassEntryInSdkRoots(py.get().getTestName(false) + "/site-packages", () -> {
      myFixture.copyDirectoryToProject(py.get().getTestName(false) + "/src", "");
      myFixture.configureByFile("main.py");
      myFixture.completeBasic();
      List<String> variants = myFixture.getLookupElementStrings();
      assertNotNull(variants);
      assertThat(variants).doesNotContain("mypackage._impl.func", "mypackage._vendor.lib.func");
      assertThat(variants).contains("mypackage.func_exported", "mypackage_util._impl.func");
    });
  }

  // PY-47281
  @Test
  public void testVariantsFromInternalSkeletonsExcludedUnlessExported() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    String testName = py.get().getTestName(false);
    py.get().runWithAdditionalClassEntryInSdkRoots(testName + "/site-packages", () -> {
      py.get().runWithAdditionalClassEntryInSdkRoots(testName + "/python_stubs", () -> {
        myFixture.copyDirectoryToProject(testName + "/src", "");
        myFixture.configureByFile("main.py");
        myFixture.completeBasic();
        List<String> variants = myFixture.getLookupElementStrings();
        assertNotNull(variants);
        assertThat(variants).doesNotContain("mypackage._impl.func");
        assertThat(variants).contains("mypackage.func_exported", "mypackage_util._impl.func");
      });
    });
  }

  @Test
  public void testQualifiedNameMatcherTest() {
    QualifiedNameMatcher matcher = new QualifiedNameMatcher(QualifiedName.fromDottedString("foo.bar.baz"));
    assertTrue(matcher.prefixMatches("foo.bar.baz"));
    assertTrue(matcher.prefixMatches("foo.bar.baz"));
    assertTrue(matcher.prefixMatches("fooExtra.bar.baz"));
    assertTrue(matcher.prefixMatches("foo.barExtra.baz"));
    assertTrue(matcher.prefixMatches("foo.bar.bazExtra"));
    assertFalse(matcher.prefixMatches(""));
    assertFalse(matcher.prefixMatches("baz"));
    assertFalse(matcher.prefixMatches("foo.bar"));
    assertFalse(matcher.prefixMatches("bar.baz"));
    assertTrue(matcher.prefixMatches("foo.xxx.bar.baz"));
    assertTrue(matcher.prefixMatches("foo.bar.xxx.baz"));
    assertFalse(matcher.prefixMatches("foo.bar.baz.xxx"));
    assertFalse(matcher.prefixMatches("xxx.foo.bar.baz"));
    assertFalse(matcher.prefixMatches("nonfoo.foo.bar.baz"));
  }

  @Test
  public void testImportForModuleFunction() {
    doTestBasicCompletion();
  }

  @Test
  public void testImportForModuleClass() {
    doTestBasicCompletion();
  }

  @Test
  public void testImportForAlias() {
    doTestBasicCompletion();
  }

  @Test
  public void testImportForAliasWithNonEmptyAttribute() {
    doTestBasicCompletion();
  }

  @Test
  public void testUseImportPriorityWhenAddingImport() {
    doTestBasicCompletion();
  }

  // PY-47304
  @Test
  public void testDirectModuleAttributesSuggestedForNonEmptyAttributePrefix() {
    doTestBasicCompletion();
  }

  //PY-47247
  @Test
  public void testNoImportForSubpackages() {
    doTestBasicCompletion();
  }

  //PY-47247
  @Test
  public void testNoImportForSubmodules() {
    doTestBasicCompletion();
  }

  //PY-47247
  @Test
  public void testShouldNotSuggestSubmodulesForAliases() {
    doTestBasicCompletion();
  }

  //PY-47253
  @Test
  public void testShowOnlyImmediateAttributesForAliases() {
    doTestBasicCompletion();
  }

  //PY-47253
  @Test
  public void testFuzzyResultsShouldBeAddedToAliasAttributesCompletion() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    final String testName = py.get().getTestName(false);
    myFixture.copyDirectoryToProject(testName, "");
    myFixture.configureByFile("main.py");
    myFixture.completeBasic();
    List<String> variants = myFixture.getLookupElementStrings();
    assertEquals(2, variants.size());
    assertThat(variants).contains("np.invert", "nt_parser.input");
  }

  //PY-47253
  @Test
  public void testAliasAttributesShouldNotBeDuplicated() {
    doTestBasicCompletion();
  }

  // PY-48220
  @Test
  public void testAttributesFromPackageStubSuggested() {
    assertThat(doBasicCompletion()).contains("pkg.foo");
  }

  // PY-48220
  @Test
  public void testAttributesFromModuleStubSuggested() {
    assertThat(doBasicCompletion()).contains("mod.foo");
  }

  // PY-48219
  @Test
  public void testAttributesNotLimitedByDunderAll() {
    assertThat(doBasicCompletion()).contains("mod.foo");
  }

  // PY-48219
  @Test
  public void testAliasAttributesNotLimitedByDunderAll() {
    doTestBasicCompletion();
  }

  // PY-48198
  @Test
  public void testSubpackagesAndSubmodulesOfNamespacePackages() {
    assertThat(doBasicCompletion()).contains("nspkg.submod", "nspkg.subpkg");
  }

  // PY-47941
  @Test
  public void testPytestMarkDefinedWithImportAlias() {
    assertThat(doBasicCompletion()).contains("pytest.mark", "pytest.param");
  }

  // PY-81537
  @Test
  public void testAttributeReExportedWithAlias() {
    assertThat(doBasicCompletion()).contains("foo.RENAMED", "foo.DIRECT");
  }

  // PY-47254
  @Test
  public void testAlreadyImportedModulesNotSuggestedTwice() {
    List<String> variants = doBasicCompletion();
    assertEquals(1, ContainerUtil.count(variants, "foo"::equals));
  }

  // PY-47962
  @Test
  public void testModuleNamesWithMiddleMatchNotSuggested() {
    List<String> variants = doBasicCompletion();
    assertThat(variants).doesNotContain("mod_foo_bar", "mod_fb", "foobar");
    assertThat(variants).contains("fb", "fb_util", "foo_bar");
  }

  // PY-47962
  @Test
  public void testAttributesOfModulesWithMiddleMatchNotSuggested() {
    List<String> variants = doBasicCompletion();
    assertThat(variants).doesNotContain("mod_foo_bar.var", "mod_fb.var", "foobar.var");
    assertThat(variants).contains("fb.var", "fb_util.var", "foo_bar.var");
  }

  @Nullable
  private List<String> doBasicCompletion() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.copyDirectoryToProject(py.get().getTestName(false), "");
    myFixture.configureByFile("main.py");
    myFixture.completeBasic();
    return myFixture.getLookupElementStrings();
  }

  private void doTestBasicCompletion() {
    doBasicCompletion();
    py.get().getFixture().checkResultByFile(py.get().getTestName(false) + "/main.after.py");
  }
}
