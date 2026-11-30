// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.codeInsight.completion;

import com.intellij.JavaTestUtil;
import com.intellij.codeInsight.completion.CompletionContributor;
import com.intellij.codeInsight.completion.CompletionParameters;
import com.intellij.codeInsight.completion.CompletionResultSet;
import com.intellij.codeInsight.completion.CompletionType;
import com.intellij.codeInsight.generation.OverrideImplementExploreUtil;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.codeInsight.lookup.LookupElementPresentation;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.extensions.LoadingOrder;
import com.intellij.openapi.module.JavaModuleType;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.projectRoots.ProjectJdkTable;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.roots.ContentEntry;
import com.intellij.openapi.roots.ModifiableRootModel;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.roots.SourceFolder;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.platform.testFramework.junit5.codeInsight.indexing.IndexingModeTemplate;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiManager;
import com.intellij.psi.infos.CandidateInfo;
import com.intellij.psi.statistics.StatisticsManager;
import com.intellij.psi.statistics.impl.StatisticsManagerImpl;
import com.intellij.psi.util.PsiModificationTracker;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.NeedsIndex;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.JBColor;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.io.IOException;
import java.util.List;

import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaModuleCodeInsightFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
@IndexingModeTemplate
public class HeavyCompletionTest {
  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture = javaModuleCodeInsightFixture(JavaTestUtil.getJavaTestDataPath());
  private JavaCodeInsightTestFixture myFixture;
  private String testName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    myFixture = codeInsightFixture.get();
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), false);
  }

  @Test
  public void testPackagePrefix() {
    myFixture.configureByFile("/codeInsight/completion/normal/" + testName + ".java");
    WriteAction.runAndWait(() -> {
      final ModifiableRootModel model = ModuleRootManager.getInstance(myFixture.getModule()).getModifiableModel();
      model.getContentEntries()[0].getSourceFolders()[0].setPackagePrefix("foo.bar.goo");
      model.commit();
    });

    myFixture.completeBasic();
    myFixture.checkResultByFile("/codeInsight/completion/normal/" + testName + "_after.java");
    ReadAction.runBlocking(() -> {
      assertTrue(JavaPsiFacade.getInstance(myFixture.getProject()).findPackage("foo").isValid());
      assertTrue(JavaPsiFacade.getInstance(myFixture.getProject()).findPackage("foo.bar").isValid());
      assertTrue(JavaPsiFacade.getInstance(myFixture.getProject()).findPackage("foo.bar.goo").isValid());
    });
  }

  @NeedsIndex.Full
  @Test
  public void testPreferTestCases() {
    myFixture.configureByFile("/codeInsight/completion/normal/" + testName + ".java");
    WriteAction.runAndWait(() -> {
      final ModifiableRootModel model = ModuleRootManager.getInstance(myFixture.getModule()).getModifiableModel();
      ContentEntry contentEntry = model.getContentEntries()[0];
      SourceFolder sourceFolder = contentEntry.getSourceFolders()[0];
      VirtualFile file = sourceFolder.getFile();
      contentEntry.removeSourceFolder(sourceFolder);
      contentEntry.addSourceFolder(file, true);
      model.commit();
    });

    myFixture.addClass("package foo; public class SomeTestCase {}");
    myFixture.addClass("package bar; public class SomeTestec {}");
    myFixture.addClass("package goo; public class SomeAnchor {}");

    myFixture.completeBasic();
    myFixture.assertPreferredCompletionItems(0, "SomeTestCase", "SomeAnchor", "SomeTestec");
  }

  @NeedsIndex.Full
  @Test
  public void testAllClassesWhenNothingIsFound() {
    myFixture.addClass("package foo.bar; public class AxBxCxDxEx {}");

    myFixture.configureByFile("/codeInsight/completion/normal/" + testName + ".java");
    myFixture.completeBasic();
    myFixture.type("\n");
    myFixture.checkResultByFile("/codeInsight/completion/normal/" + testName + "_after.java");
  }

  @NeedsIndex.Full
  @Test
  public void testAllClassesOnSecondBasicCompletion() {
    myFixture.addClass("package foo.bar; public class AxBxCxDxEx {}");

    myFixture.configureByFile("/codeInsight/completion/normal/" + testName + ".java");
    myFixture.complete(CompletionType.BASIC, 2);
    assertEquals(List.of("AyByCyDyEy", "AxBxCxDxEx"), myFixture.getLookupElementStrings());
  }

  @Test
  public void testMapsInvalidation() {
    JavaAutoPopupTest.registerCompletionContributor(CacheVerifyingContributor.class, myFixture.getTestRootDisposable(), LoadingOrder.FIRST);
    myFixture.configureByFile("/codeInsight/completion/normal/" + testName + ".java");
    assertInstanceOf(LocalFileSystem.class,
                     myFixture.getFile().getVirtualFile().getFileSystem());// otherwise, the completion copy won't be preserved which is critical here
    myFixture.completeBasic();
    assertEquals(List.of("getAaa", "getBbb"), myFixture.getLookupElementStrings());
    EdtTestUtil.runInEdtAndWait(
      () -> myFixture.getEditor().getCaretModel().moveToOffset(myFixture.getEditor().getCaretModel().getOffset() + 2));
    assertNull(myFixture.completeBasic());
  }

  @NeedsIndex.Full
  @Test
  public void testQualifyInaccessibleClassName() throws Exception {
    PsiTestUtil.addModule(myFixture.getProject(), JavaModuleType.getModuleType(), "second", myFixture.getTempDirFixture().findOrCreateDir("second"));
    myFixture.addFileToProject("second/foo/bar/AxBxCxDxEx.java", "package foo.bar; class AxBxCxDxEx {}");

    myFixture.configureByText("a.java", "class Main { ABCDE<caret> }");
    myFixture.complete(CompletionType.BASIC, 3);
    myFixture.checkResult("class Main { foo.bar.AxBxCxDxEx<caret> }");
  }

  @Test
  public void testNoJavaStructureModificationOnSecondInvocation() {
    myFixture.configureByText("a.java", "class Foo { Xxxxx<caret> }");
    long oldCount = PsiManager.getInstance(myFixture.getProject()).getModificationTracker().getModificationCount();
    assertEquals(0, myFixture.completeBasic().length);
    assertEquals(0, myFixture.completeBasic().length);
    assertEquals(oldCount, PsiManager.getInstance(myFixture.getProject()).getModificationTracker().getModificationCount());
  }

  @Test
  public void testNoJavaStructureModificationOnSecondInvocationAfterTyping() {
    myFixture.configureByText("a.java", "class Foo { Xxxxx<caret> }");

    PsiModificationTracker tracker = PsiManager.getInstance(myFixture.getProject()).getModificationTracker();
    long oldCount = tracker.getModificationCount();
    assertEquals(0, myFixture.completeBasic().length);
    assertEquals(oldCount, tracker.getModificationCount());

    myFixture.type("x");
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(myFixture.getProject()).commitAllDocuments());
    assertTrue(oldCount != tracker.getModificationCount());
    oldCount = tracker.getModificationCount();

    assertEquals(0, myFixture.completeBasic().length);
    assertEquals(0, myFixture.completeBasic().length);
    assertEquals(oldCount, tracker.getModificationCount());
  }

  @NeedsIndex.Full
  @Test
  public void testForbiddenApiVariants() {
    IdeaTestUtil.setModuleLanguageLevel(myFixture.getModule(), LanguageLevel.JDK_1_4);
    myFixture.addClass("""
                         package java.nio.channels;
                         public class SocketChannel {
                           public SocketChannel shutdownInput() {}
                           public boolean isConnected();
                         }""");
    myFixture.addClass("package java.nio.channels; public class AsynchronousServerSocketChannel { }");

    myFixture.configureByText("a.java", "class Foo {{ new SocketChanne<caret>x }}");
    myFixture.completeBasic();
    List<LookupElement> items = EdtTestUtil.runInEdtAndGet(() -> myFixture.getLookup().getItems());
    LookupElementPresentation p = NormalCompletionFixture.renderElement(items.get(0));
    assertEquals("SocketChannel", p.getItemText());
    assertEquals(JBColor.foreground(), p.getItemTextForeground());

    p = NormalCompletionFixture.renderElement(
      ContainerUtil.find(items, item -> item.getLookupString().equals("AsynchronousServerSocketChannel")));
    assertEquals(JBColor.RED, p.getItemTextForeground());

    myFixture.type("\n.s");
    myFixture.completeBasic();
    items = EdtTestUtil.runInEdtAndGet(() -> myFixture.getLookup().getItems());
    p = NormalCompletionFixture.renderElement(items.get(0));
    assertEquals("shutdownInput", p.getItemText());
    assertEquals(JBColor.RED, p.getItemTextForeground());

    p = NormalCompletionFixture.renderElement(
      ContainerUtil.find(items, item -> item.getLookupString().equals("isConnected")));
    assertEquals(JBColor.foreground(), p.getItemTextForeground());
  }

  // TODO (IJPL-426): DUMB_RUNTIME_ONLY_INDEX means "entities available before the test has changed indexing mode"
  //  adding a library in the middle of the test will not cause indexing of this library
  //  This is a bug in DUMB_RUNTIME_ONLY_INDEX implementation, not in the test
  // @NeedsIndex.ForStandardLibrary
  @NeedsIndex.Full
  @Test
  public void testSeeminglyScrambledSubclass() {
    PsiTestUtil.addLibrary(myFixture.getModule(), JavaTestUtil.getJavaTestDataPath() + "/codeInsight/completion/normal/seemsScrambled.jar");
    myFixture.configureByText("a.java", """
      import test.Books;

      class Foo {{ Books.Test.v<caret> }}
      """);
    myFixture.completeBasic();
    myFixture.checkResult("""
                            import test.Books;

                            class Foo {{ Books.Test.v1<caret> }}
                            """);
  }

  @NeedsIndex.Full
  @Test
  public void testDifferentJdksInDifferentModules() throws IOException {
    ((StatisticsManagerImpl)StatisticsManager.getInstance()).enableStatistics(myFixture.getTestRootDisposable());

    Module anotherModule =
      PsiTestUtil.addModule(myFixture.getProject(), JavaModuleType.getModuleType(), "another", myFixture.getTempDirFixture().findOrCreateDir("another"));
    ModuleRootModificationUtil.setModuleSdk(anotherModule, IdeaTestUtil.getMockJdk17());
    Sdk jdk14 = IdeaTestUtil.getMockJdk14();
    WriteAction.runAndWait(() -> ProjectJdkTable.getInstance().addJdk(jdk14, myFixture.getTestRootDisposable()));
    ModuleRootModificationUtil.setModuleSdk(myFixture.getModule(), jdk14);
    ModuleRootModificationUtil.addDependency(myFixture.getModule(), anotherModule);

    myFixture.addFileToProject("another/Decl.java", """
      public class Decl {
      public static void method(Runnable r) {}
      }
      """);
    myFixture.configureByText("a.java", "class Usage {{ Decl.method(new <caret>); }}");
    myFixture.complete(CompletionType.SMART);
    myFixture.assertPreferredCompletionItems(0, "Runnable", "Thread");
    myFixture.type("\n");
    // the insert handler of the anonymous class looks for the methods to implement in a non-blocking read action
    EdtTestUtil.runInEdtAndWait(() -> NonBlockingReadActionImpl.waitForAsyncTaskCompletion());

    myFixture.configureByText("b.java", "class Usage {{ Decl.method(new <caret>); }}");
    myFixture.complete(CompletionType.SMART);
    myFixture.assertPreferredCompletionItems(0, "Runnable", "Thread");
    myFixture.type("\n");
    // the insert handler of the anonymous class looks for the methods to implement in a non-blocking read action
    EdtTestUtil.runInEdtAndWait(() -> NonBlockingReadActionImpl.waitForAsyncTaskCompletion());
  }

  @NeedsIndex.Full
  @Test
  public void testSealedClassInJavaModule() {
    myFixture.addFileToProject("module-info.java", "module Module1 {}");
    myFixture.addFileToProject("bar/Child.java", "package bar;\nimport foo.*;\npublic final class Child implements Foo {}");
    myFixture.configureByText("foo/Foo.java", "package foo;\npublic sealed interface Foo permits <caret> {}");
    myFixture.complete(CompletionType.BASIC);
    myFixture.type("\n");
    myFixture.checkResult("package foo;\n\nimport bar.Child;\n\npublic sealed interface Foo permits Child {}");
  }

  public static class CacheVerifyingContributor extends CompletionContributor {
    @Override
    public void fillCompletionVariants(@NotNull CompletionParameters parameters, @NotNull CompletionResultSet result) {
      PsiClass psiClass = PsiTreeUtil.getParentOfType(parameters.getPosition(), PsiClass.class);
      for (CandidateInfo ci : OverrideImplementExploreUtil.getMethodsToOverrideImplement(psiClass, true)) {
        assertTrue(ci.getElement().isValid());
      }

      for (CandidateInfo ci : OverrideImplementExploreUtil.getMethodsToOverrideImplement(psiClass, false)) {
        assertTrue(ci.getElement().isValid());
      }
    }
  }
}
