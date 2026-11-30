// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.codeInsight.completion;

import com.intellij.JavaTestUtil;
import com.intellij.codeInsight.completion.CompletionType;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.openapi.module.JavaModuleType;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.platform.testFramework.junit5.codeInsight.indexing.IndexingModeTemplate;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.NeedsIndex;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.TestIndexingModeSupporter.IndexingMode;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.io.IOException;

import static com.intellij.platform.testFramework.junit5.codeInsight.indexing.IndexingModeFixtureKt.indexingModeFixture;
import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaModuleCodeInsightFixture;
import static org.junit.jupiter.api.Assertions.assertNull;

@TestApplication
@IndexingModeTemplate
public class HeavySmartTypeCompletion15Test {
  private static final String BASE_PATH = "/codeInsight/completion/smartType";

  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture = javaModuleCodeInsightFixture(JavaTestUtil.getJavaTestDataPath());
  private final TestFixture<IndexingMode> indexingModeFixture = indexingModeFixture();
  private JavaCodeInsightTestFixture myFixture;
  private String testName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    myFixture = codeInsightFixture.get();
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), false);
  }

  @NeedsIndex.Full(reason = "ClassLiteralItemProvider provides option, but it's filtered out in TypeConversionUtil.isAssignable(com.intellij.psi.PsiType, com.intellij.psi.PsiType)")
  @Test
  public void testGetInstance() throws Throwable {
    myFixture.configureFromExistingVirtualFile(
      myFixture.copyFileToProject(BASE_PATH + "/foo/" + testName + ".java", "foo/" + testName + ".java"));
    LookupElement[] items = myFixture.complete(CompletionType.SMART);
    EdtTestUtil.runInEdtAndWait(
      () -> myFixture.getLookup().setCurrentItem(ContainerUtil.find(items, item -> item.getLookupString().equals("MyClass.class"))));
    myFixture.type("\n");
    myFixture.checkResultByFile(BASE_PATH + "/foo/" + testName + "-out.java");
  }

  @NeedsIndex.Full
  @Test
  public void testProtectedAnonymousConstructor() throws Throwable {
    myFixture.addClass("package pkg;" + "public class Foo {" + "  protected Foo(int a) {}" + "}");
    myFixture.addClass("package pkg;" + "public class Bar<T> {" + "  protected Bar(java.util.List<T> list) {}" + "}");
    doTest();
  }

  @NeedsIndex.Full
  @Test
  public void testProtectedAnonymousConstructor2() throws Throwable {
    myFixture.addClass("package pkg;" + "public class Foo {" + "  protected Foo(int a) {}" + "}");
    myFixture.addClass("package pkg;" + "public class Bar<T> {" + "  protected Bar(java.util.List<T> list) {}" + "}");
    doTest();
  }

  @NeedsIndex.Full
  @Test
  public void testUnlockDocument() throws Throwable {
    myFixture.addClass("package pkg; public class Bar {}");
    myFixture.addClass("package pkg; public class Foo {" + "  public static void foo(java.util.List<pkg.Bar> list) {}" + "}");

    doTest();
  }

  private void doTest() throws Exception {
    configure();
    checkResult();
  }

  private void checkResult() {
    myFixture.checkResultByFile(BASE_PATH + "/" + testName + "-out.java");
  }

  private void configure() {
    myFixture.configureByFile(BASE_PATH + "/" + testName + ".java");
    myFixture.complete(CompletionType.SMART);
  }

  @NeedsIndex.Full
  @Test
  public void testClassLiteralShouldInsertImport() throws Throwable {
    myFixture.addClass("package bar; public class Intf {}");
    myFixture.addClass("package foo; public class Bar extends bar.Intf {}");

    configure();
    myFixture.type("\n");
    checkResult();
  }

  @Test
  public void testInaccessibleClassAfterNew() throws IOException {
    Module moduleA = PsiTestUtil.addModule(myFixture.getProject(), JavaModuleType.getModuleType(), "A", myFixture.getTempDirFixture().findOrCreateDir("a"));
    Module moduleB = PsiTestUtil.addModule(myFixture.getProject(), JavaModuleType.getModuleType(), "B", myFixture.getTempDirFixture().findOrCreateDir("b"));

    ModuleRootModificationUtil.addDependency(myFixture.getModule(), moduleB);
    ModuleRootModificationUtil.addDependency(moduleB, moduleA);

    myFixture.addFileToProject("a/foo/Foo.java", "package foo; public interface Foo {}");
    myFixture.addFileToProject("b/bar/Bar.java", "package bar; public class Bar { public static void accept(foo.Foo i) {}  }");

    configure();
    IndexingMode indexingMode = indexingModeFixture.get();
    if (indexingMode.equals(IndexingMode.DUMB_EMPTY_INDEX) || indexingMode.equals(IndexingMode.DUMB_RUNTIME_ONLY_INDEX)) {
      assertNull(myFixture.getLookup());
      return;
    }

    myFixture.type("\n");

    checkResult();
  }
}