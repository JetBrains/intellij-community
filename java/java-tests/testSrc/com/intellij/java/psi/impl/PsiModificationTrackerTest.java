// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.psi.impl;

import com.intellij.JavaTestUtil;
import com.intellij.codeInsight.HeavyJavaCodeInsightFixture;
import com.intellij.configurationStore.StoreUtil;
import com.intellij.ide.highlighter.JavaFileType;
import com.intellij.lang.java.JavaLanguage;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.SelectionModel;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.RootsChangeRescanningInfo;
import com.intellij.openapi.roots.ex.ProjectRootManagerEx;
import com.intellij.openapi.util.EmptyRunnable;
import com.intellij.openapi.util.ModificationTracker;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.project.ProjectKt;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiAnonymousClass;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.SyntaxTraverser;
import com.intellij.psi.impl.PsiDocumentManagerEx;
import com.intellij.psi.impl.PsiManagerEx;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.util.PsiModificationTracker;
import com.intellij.psi.util.PsiUtilCore;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.FixtureRuleKt;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.SkipSlowTestLocally;
import com.intellij.testFramework.VfsTestUtil;
import com.intellij.testFramework.common.TestApplicationKt;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.Processor;
import com.intellij.util.containers.JBIterable;
import com.intellij.util.io.PathKt;
import com.intellij.util.ref.GCUtil;
import com.intellij.util.ref.GCWatcher;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;

import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.createChildData;
import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.createChildDirectory;
import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.heavyJavaCodeInsightFileBasedSubFixture;
import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.rename;
import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.setFileText;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Dmitry Avdeev
 */
@TestApplication
@SkipSlowTestLocally
public class PsiModificationTrackerTest {
  private final TestFixture<HeavyJavaCodeInsightFixture> heavyFixture = heavyJavaCodeInsightFileBasedSubFixture(
    "psiModificationTrackerFixture", context -> new HeavyJavaCodeInsightFixture(context, JavaTestUtil.getJavaTestDataPath()));

  @BeforeEach
  void setUp() {
    PsiTestUtil.addSourceContentToRoots(getModule(), getOrCreateProjectBaseDir());
  }

  Project getProject() {
    return heavyFixture.get().getProject();
  }

  private Module getModule() {
    return heavyFixture.get().getModule();
  }

  private Editor getEditor() {
    return heavyFixture.get().getEditor();
  }

  private VirtualFile getOrCreateProjectBaseDir() {
    return PlatformTestUtil.getOrCreateProjectBaseDir(getProject());
  }

  @Test
  public void testAnnotationNotChanged() {
    doReplaceTest("@SuppressWarnings(\"zz\")\n" +
                  "public class Foo { <selection></selection>}",
                  "hi");
  }

  @Test
  public void testAnnotationNameChanged() {
    doReplaceTest("@Suppr<selection>ess</selection>Warnings(\"zz\")\n" +
                  "public class Foo { }",
                  "hi");
  }

  @Test
  public void testAnnotationParameterChanged() {
    doReplaceTest("@SuppressWarnings(\"<selection>zz</selection>\")\n" +
                  "public class Foo { }",
                  "hi");
  }

  @Test
  public void testAnnotationRemoved() {
    doReplaceTest("<selection>@SuppressWarnings(\"zz\")</selection>\n" +
                  "public class Foo { }",
                  "");
  }

  @Test
  public void testAnnotationWithClassRemoved() {
    doReplaceTest("<selection>@SuppressWarnings(\"zz\")\n" +
                  "public </selection> class Foo { }",
                  "");
  }

  @Test
  public void testRemoveAnnotatedMethod() {
    doReplaceTest("""
                    public class Foo {
                      <selection>     @SuppressWarnings("")
                        public void method() {}
                    </selection>}""",
                  "");
  }

  @Test
  public void testRenameAnnotatedMethod() {
    doReplaceTest("""
                    public class Foo {
                       @SuppressWarnings("")
                        public void me<selection>th</selection>od() {}
                    }""",
                  "zzz");
  }

  @Test
  public void testRenameAnnotatedClass() {
    doReplaceTest("""
                       @SuppressWarnings("")
                    public class F<selection>o</selection>o {
                        public void method() {}
                    }""",
                  "zzz");
  }

  @Test
  public void testRemoveAll() {
    doReplaceTest("<selection>@SuppressWarnings(\"zz\")\n" +
                  "public  class Foo { }</selection>",
                  "");
  }

  @Test
  public void testRemoveFile() {
    doTest("<selection>@SuppressWarnings(\"zz\")\n" +
           "public  class Foo { }</selection>",
           psiFile -> {
             final VirtualFile vFile = psiFile.getVirtualFile();
             assert vFile != null : psiFile;
             FileEditorManager.getInstance(getProject()).closeFile(vFile);
             VfsTestUtil.deleteFile(vFile);
             return false;
           });
  }

  private void doReplaceTest(@NonNls String text, @NonNls final String with) {
    doTest(text, psiFile -> {
      replaceSelection(with);
      return false;
    });
  }

  private void doTest(@NonNls String text, Processor<? super PsiFile> run) {
    PsiFile file = heavyFixture.get().configureByText(JavaFileType.INSTANCE, text);
    PsiModificationTracker tracker = PsiModificationTracker.getInstance(getProject());
    long count = tracker.getModificationCount();
    WriteCommandAction.runWriteCommandAction(getProject(), () -> {
      run.process(file);
    });

    assertFalse(tracker.getModificationCount() == count);
  }

  private void replaceSelection(final String with) {
    SelectionModel sel = getEditor().getSelectionModel();
    getEditor().getDocument().replaceString(sel.getSelectionStart(), sel.getSelectionEnd(), with);
    PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
  }

  @Test
  public void testJavaStructureModificationChangesAfterPackageDelete() {
    final VirtualFile baseDir = getOrCreateProjectBaseDir();
    VirtualFile virtualFile = createChildData(createChildDirectory(createChildDirectory(baseDir, "x"), "y"), "Z.java");
    setFileText(virtualFile, "text");
    heavyFixture.get().configureByFile(virtualFile);
    PsiFile file = heavyFixture.get().getFile();
    long count = getJavaTracker().getModificationCount();

    WriteAction.runAndWait(() -> file.getContainingDirectory().delete());

    assertTrue(getJavaTracker().getModificationCount() > count, count + ":" + getJavaTracker().getModificationCount());
  }

  @Test
  public void testClassShouldNotAppearWithoutEvents_WithPsi() {
    // the test checks the PSI between the document change and its commit
    ((PsiDocumentManagerEx)PsiDocumentManager.getInstance(getProject())).disableBackgroundCommit(heavyFixture.get().getTestRootDisposable());
    final VirtualFile file = createChildData(getOrCreateProjectBaseDir(), "Temp.java");
    final Document document = ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(file));
    assertNotNull(document);
    ReadAction.runBlocking(() -> assertNull(JavaPsiFacade.getInstance(getProject()).findClass("Foo", GlobalSearchScope.allScope(getProject()))));
    PsiManager psiManager = PsiManager.getInstance(getProject());
    long count1 = getJavaTracker().getModificationCount();
    PsiJavaFile psiFile = ReadAction.computeBlocking(() -> (PsiJavaFile)psiManager.findFile(file));

    WriteCommandAction.runWriteCommandAction(getProject(), () -> document.insertString(0, "class Foo {}"));


    assertEquals(count1, getJavaTracker().getModificationCount()); // no PSI changes yet
    ReadAction.runBlocking(() -> {
      //so the class should not exist
      assertNull(JavaPsiFacade.getInstance(getProject()).findClass("Foo", GlobalSearchScope.allScope(getProject())));
      assertThat(psiFile.getClasses()).isEmpty();
      assertEquals("", psiManager.findFile(file).getText());
    });

    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(getProject()).commitAllDocuments());

    assertFalse(count1 == getJavaTracker().getModificationCount());
    ReadAction.runBlocking(() -> {
      assertNotNull(JavaPsiFacade.getInstance(getProject()).findClass("Foo", GlobalSearchScope.allScope(getProject())));
      assertEquals("class Foo {}", psiManager.findFile(file).getText());
      assertEquals("class Foo {}", psiManager.findFile(file).getNode().getText());
      assertThat(psiFile.getClasses()).hasSize(1);
    });
  }

  @Test
  public void testClassShouldNotAppearWithoutEvents_WithoutPsi() {
    final GlobalSearchScope allScope = GlobalSearchScope.allScope(getProject());
    final JavaPsiFacade facade = JavaPsiFacade.getInstance(getProject());
    final PsiManager psiManager = PsiManager.getInstance(getProject());

    final VirtualFile file = createChildData(getOrCreateProjectBaseDir(), "Temp.java");
    final Document document = ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(file));
    assertNotNull(document);
    ReadAction.runBlocking(() -> assertNull(facade.findClass("Foo", allScope)));
    long count1 = getJavaTracker().getModificationCount();

    GCWatcher.tracking(ReadAction.computeBlocking(() -> PsiDocumentManager.getInstance(getProject()).getCachedPsiFile(document))).ensureCollected();
    assertNull(ReadAction.computeBlocking(() -> PsiDocumentManager.getInstance(getProject()).getCachedPsiFile(document)));

    WriteCommandAction.runWriteCommandAction(getProject(), () -> document.insertString(0, "class Foo {}"));
    EdtTestUtil.runInEdtAndWait(() -> TestApplicationKt.waitForAllDocumentsCommitted(100, TimeUnit.SECONDS));

    assertFalse(count1 == getJavaTracker().getModificationCount());
    ReadAction.runBlocking(() -> {
      assertTrue(PsiDocumentManager.getInstance(getProject()).isCommitted(document));
      assertNotNull(facade.findClass("Foo", allScope));

      PsiJavaFile psiFile = (PsiJavaFile)psiManager.findFile(file);
      assertThat(psiFile.getClasses()).hasSize(1);
      assertEquals("class Foo {}", psiFile.getText());
      assertEquals("class Foo {}", psiFile.getNode().getText());
    });
  }

  @Test
  public void testClassShouldNotDisappearWithoutEvents() {
    long count0 = getJavaTracker().getModificationCount();

    final VirtualFile file = addFileToProject("Foo.java", "class Foo {}").getVirtualFile();
    final Document document = ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(file));
    assertNotNull(document);

    ReadAction.runBlocking(() -> assertNotNull(JavaPsiFacade.getInstance(getProject()).findClass("Foo", GlobalSearchScope.allScope(getProject()))));
    long count1 = getJavaTracker().getModificationCount();
    assertFalse(count1 == count0);

    WriteCommandAction.runWriteCommandAction(getProject(), () -> document.deleteString(0, document.getTextLength()));
    EdtTestUtil.runInEdtAndWait(() -> TestApplicationKt.waitForAllDocumentsCommitted(100, TimeUnit.SECONDS));
    gcPsi(file);

    assertFalse(count1 == getJavaTracker().getModificationCount());
    ReadAction.runBlocking(() -> assertNull(JavaPsiFacade.getInstance(getProject()).findClass("Foo", GlobalSearchScope.allScope(getProject()))));
  }

  private void gcPsi(VirtualFile file) {
    PsiManagerEx psiManager = PsiManagerEx.getInstanceEx(getProject());

    //don't store cached psi file into a local variable, otherwise it won't be gc-ed!
    int originalIdentity = identity(getCachedPsiFile(psiManager, file));

    GCWatcher.tracking(getCachedPsiFile(psiManager, file)).ensureCollectedWithinTimeout(5_000);

    // storing the current value into a local variable to ensure identity check is correct
    PsiFile newCachedFile = getCachedPsiFile(psiManager, file);
    assertTrue(newCachedFile == null ||
               identity(newCachedFile) != originalIdentity);
  }

  private static @Nullable PsiFile getCachedPsiFile(@NotNull PsiManagerEx psiManager, @NotNull VirtualFile file) {
    return ReadAction.computeBlocking(() -> psiManager.getFileManager().getCachedPsiFile(file));
  }

  private static int identity(@Nullable Object o) {
    return o == null ? 0 : System.identityHashCode(o);
  }

  @Test
  public void testClassShouldNotDisappearWithoutEvents_NoDocument() {
    final VirtualFile file = addFileToProject("Foo.java", "class Foo {}").getVirtualFile();
    ReadAction.runBlocking(() -> assertNotNull(JavaPsiFacade.getInstance(getProject()).findClass("Foo", GlobalSearchScope.allScope(getProject()))));
    long count1 = getJavaTracker().getModificationCount();

    gcPsiAndDocument(file);

    setFileText(file, "");
    assertNull(FileDocumentManager.getInstance().getCachedDocument(file));

    ReadAction.runBlocking(() -> assertNull(JavaPsiFacade.getInstance(getProject()).findClass("Foo", GlobalSearchScope.allScope(getProject()))));
    assertFalse(count1 == getJavaTracker().getModificationCount());
  }

  private void gcPsiAndDocument(VirtualFile file) {
    PsiManagerEx psiManager = PsiManagerEx.getInstanceEx(getProject());
    GCWatcher.tracking(FileDocumentManager.getInstance().getCachedDocument(file), getCachedPsiFile(psiManager, file)).ensureCollected();
    assertNull(FileDocumentManager.getInstance().getCachedDocument(file));
    assertNull(getCachedPsiFile(psiManager, file));
  }

  @Test
  public void testClassShouldNotAppearWithoutEvents_NoPsiDirectory() throws IOException {
    long count0 = getJavaTracker().getModificationCount();

    final PsiManagerEx psiManager = PsiManagerEx.getInstanceEx(getProject());
    VirtualFile parentDir = createChildDirectory(getOrCreateProjectBaseDir(), "tmp");

    assertNull(ReadAction.computeBlocking(() -> psiManager.getFileManagerEx().getCachedDirectory(parentDir)));

    File file = new File(parentDir.getPath(), "Foo.java");
    FileUtil.writeToFile(file, "class Foo {}");
    assertNotNull(StandardFileSystems.local().refreshAndFindFileByPath(file.getAbsolutePath()));
    IndexingTestUtil.waitUntilIndexesAreReady(getProject());

    ReadAction.runBlocking(() -> assertNotNull(JavaPsiFacade.getInstance(getProject()).findClass("Foo", GlobalSearchScope.allScope(getProject()))));
    assertFalse(count0 == getJavaTracker().getModificationCount());
  }

  @Test
  public void testClassShouldNotAppearWithoutEvents_NoPsiGrandParentDirectory() throws IOException {
    long count0 = getJavaTracker().getModificationCount();

    final PsiManagerEx psiManager = PsiManagerEx.getInstanceEx(getProject());
    VirtualFile parentDir = createChildDirectory(getOrCreateProjectBaseDir(), "tempDir");
    assertNull(ReadAction.computeBlocking(() -> psiManager.getFileManagerEx().getCachedDirectory(parentDir)));

    File file = new File(parentDir.getPath() + "/foo", "Foo.java");
    FileUtil.writeToFile(file, "package foo; class Foo {}");
    assertNotNull(StandardFileSystems.local().refreshAndFindFileByPath(file.getAbsolutePath()));
    IndexingTestUtil.waitUntilIndexesAreReady(getProject());

    ReadAction.runBlocking(() -> assertNotNull(JavaPsiFacade.getInstance(getProject()).findClass("foo.Foo", GlobalSearchScope.allScope(getProject()))));
    assertFalse(count0 == getJavaTracker().getModificationCount());
  }

  @Test
  public void testClassShouldNotDisappearWithoutEvents_VirtualFileDeleted() {
    final VirtualFile file = addFileToProject("Foo.java", "class Foo {}").getVirtualFile();
    ReadAction.runBlocking(() -> assertNotNull(JavaPsiFacade.getInstance(getProject()).findClass("Foo", GlobalSearchScope.allScope(getProject()))));
    long count1 = getJavaTracker().getModificationCount();

    gcPsiAndDocument(file);
    VfsTestUtil.deleteFile(file);

    ReadAction.runBlocking(() -> assertNull(JavaPsiFacade.getInstance(getProject()).findClass("Foo", GlobalSearchScope.allScope(getProject()))));
    assertFalse(count1 == getJavaTracker().getModificationCount());
  }

  @Test
  public void testClassShouldNotDisappearWithoutEvents_ParentVirtualDirectoryDeleted() {
    final VirtualFile file = addFileToProject("foo/Foo.java", "package foo; class Foo {}").getVirtualFile();
    ReadAction.runBlocking(() -> assertNotNull(JavaPsiFacade.getInstance(getProject()).findClass("foo.Foo", GlobalSearchScope.allScope(getProject()))));

    long count1 = getJavaTracker().getModificationCount();

    gcPsiAndDocument(file);
    VfsTestUtil.deleteFile(file.getParent());

    ReadAction.runBlocking(() -> assertNull(JavaPsiFacade.getInstance(getProject()).findClass("foo.Foo", GlobalSearchScope.allScope(getProject()))));
    assertFalse(count1 == getJavaTracker().getModificationCount());
  }

  @Test
  public void testClassShouldNotDisappearWithoutEvents_InCodeBlock() {
    String barStr = "class Bar {}";
    PsiFile file = addFileToProject("Foo.java", "class Foo {{" + barStr + "}}");
    JBIterable<PsiClass> barQuery = SyntaxTraverser.psiTraverser(file).filter(PsiClass.class).filter(o -> "Bar".equals(o.getName()));
    ReadAction.runBlocking(() -> assertNotNull(barQuery.first()));
    Document document = ReadAction.computeBlocking(() -> PsiDocumentManager.getInstance(getProject()).getDocument(file));
    int index = ReadAction.computeBlocking(() -> document.getText().indexOf(barStr));
    long count1 = getJavaTracker().getModificationCount();
    //WriteCommandAction.runWriteCommandAction(getProject(), () -> bar.delete());
    WriteCommandAction.runWriteCommandAction(getProject(), () -> document.replaceString(index, index + barStr.length(), ""));
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(getProject()).commitDocument(document));

    ReadAction.runBlocking(() -> assertNull(barQuery.first()));
    assertFalse(count1 == getJavaTracker().getModificationCount());
  }

  @Test
  public void testClassShouldNotAppearWithoutEvents_InCodeBlock() {
    String barStr = "class Bar {}";
    PsiFile file = addFileToProject("Foo.java", "class Foo {{" + "}}");
    JBIterable<PsiClass> barQuery = SyntaxTraverser.psiTraverser(file).filter(PsiClass.class).filter(o -> "Bar".equals(o.getName()));
    ReadAction.runBlocking(() -> assertNull(barQuery.first()));
    Document document = ReadAction.computeBlocking(() -> PsiDocumentManager.getInstance(getProject()).getDocument(file));
    int index = ReadAction.computeBlocking(() -> document.getText().indexOf("}}"));
    long count1 = getJavaTracker().getModificationCount();
    WriteCommandAction.runWriteCommandAction(getProject(), () -> document.insertString(index, barStr));
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(getProject()).commitDocument(document));

    ReadAction.runBlocking(() -> assertNotNull(barQuery.first()));
    assertFalse(count1 == getJavaTracker().getModificationCount());
  }

  @Test
  public void testVirtualFileRename_WithPsi() {
    PsiManagerEx psiManager = PsiManagerEx.getInstanceEx(getProject());
    GlobalSearchScope scope = GlobalSearchScope.allScope(getProject());

    VirtualFile vFile = addFileToProject("foo/Foo.java", "package foo; class Foo {}").getVirtualFile();
    ReadAction.runBlocking(() -> assertNotNull(JavaPsiFacade.getInstance(getProject()).findClass("foo.Foo", scope)));
    long psiModCountBefore = getTracker().getModificationCount();
    PsiFile psiFileBefore = ReadAction.computeBlocking(() -> psiManager.findFile(vFile));
    long psiStampBefore = ReadAction.computeBlocking(() -> psiFileBefore.getModificationStamp());

    rename(vFile, "Bar.java");

    ReadAction.runBlocking(() -> assertNotNull(JavaPsiFacade.getInstance(getProject()).findClass("foo.Foo", scope)));
    assertFalse(psiModCountBefore == getTracker().getModificationCount(), String.valueOf(psiModCountBefore));
    ReadAction.runBlocking(() -> {
      PsiFile psiFileAfter = psiManager.findFile(vFile);
      assertFalse(psiStampBefore == psiFileAfter.getModificationStamp(), String.valueOf(psiStampBefore));
      assertEquals(psiFileBefore, psiFileAfter);
    });
  }

  @Test
  public void testLanguageLevelChange() {
    //noinspection unused
    PsiFile psiFile = addFileToProject("Foo.java", "class Foo {}");
    GlobalSearchScope scope = GlobalSearchScope.allScope(getProject());

    GCUtil.tryGcSoftlyReachableObjects();

    ReadAction.runBlocking(() -> {
      PsiClass psiClass = JavaPsiFacade.getInstance(getProject()).findClass("Foo", scope);
      assertNotNull(psiClass);
    });

    long count = getJavaTracker().getModificationCount();

    IdeaTestUtil.setModuleLanguageLevel(getModule(), LanguageLevel.JDK_1_3);

    assertTrue(count != getJavaTracker().getModificationCount());

    ReadAction.runBlocking(() -> {
      PsiClass psiClass = JavaPsiFacade.getInstance(getProject()).findClass("Foo", scope);
      assertNotNull(psiClass);
      assertTrue(psiClass.isValid());
    });
  }

  private PsiFile addFileToProject(@NotNull String fileName, String text) {
    Path file = ProjectKt.getStateStore(getProject()).getProjectBasePath().resolve(fileName);
    PathKt.write(file, text);
    VirtualFile virtualFile = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(file);
    IndexingTestUtil.waitUntilIndexesAreReady(getProject());
    return ReadAction.computeBlocking(() -> PsiManager.getInstance(getProject()).findFile(virtualFile));
  }

  @Test
  public void testRootsChangeIncreasesCounts() {
    ModificationTracker tracker = getTracker();
    long mc = tracker.getModificationCount();
    long js = getJavaTracker().getModificationCount();
    long ocb = tracker.getModificationCount();

    WriteAction.runAndWait(() -> ProjectRootManagerEx.getInstanceEx(getProject()).makeRootsChange(EmptyRunnable.INSTANCE,
                                                                                                  RootsChangeRescanningInfo.NO_RESCAN_NEEDED));

    assertTrue(mc != tracker.getModificationCount());
    assertTrue(js != getJavaTracker().getModificationCount());
    assertTrue(ocb != tracker.getModificationCount());
  }

  @Test
  public void testNoIncrementOnWorkspaceFileChange() {
    FixtureRuleKt.runInLoadComponentStateMode(getProject(), () -> {
      StoreUtil.saveSettings(getProject(), true);

      ModificationTracker tracker = getTracker();
      long mc = tracker.getModificationCount();

      VirtualFile ws = getProject().getWorkspaceFile();
      assertNotNull(ws);
      try {
        WriteCommandAction.writeCommandAction(getProject()).run(() -> VfsUtil.saveText(ws, VfsUtilCore.loadText(ws) + " "));
      }
      catch (IOException e) {
        throw new RuntimeException(e);
      }
      assertEquals(mc, tracker.getModificationCount());

      return null;
    });
  }

  @Test
  public void testNoIncrementOnReadOnlyStatusChange() throws IOException {
    VirtualFile file = addFileToProject("Foo.java", "class Foo {}").getVirtualFile();

    ModificationTracker tracker = getTracker();
    long mc = tracker.getModificationCount();

    WriteAction.runAndWait(() -> file.setWritable(false));
    assertEquals(mc, tracker.getModificationCount());

    gcPsi(file);

    WriteAction.runAndWait(() -> file.setWritable(true));
    assertEquals(mc, tracker.getModificationCount());
  }

  @Test
  public void testChangeBothInsideAnonymousAndOutsideShouldAdvanceJavaModStructureAndClearCaches() {
    PsiFile file = heavyFixture.get().configureByText(JavaFileType.INSTANCE, """
      class A{ void bar() {
      int a = foo().goo();
      Object r = new Object() {
        void foo() {}
      };
      }}""");

    PsiAnonymousClass anon = ReadAction.computeBlocking(() -> SyntaxTraverser.psiTraverser(file).filter(PsiAnonymousClass.class).first());
    ReadAction.runBlocking(() -> Arrays.stream(anon.getAllMethods()).forEach(PsiUtilCore::ensureValid));

    long javaCount = getJavaTracker().getModificationCount();

    WriteCommandAction.runWriteCommandAction(getProject(), () -> {
      TextRange methodRange = anon.getMethods()[0].getTextRange();
      getEditor().getDocument().deleteString(methodRange.getStartOffset(), methodRange.getEndOffset());

      int gooIndex = file.getText().indexOf("goo");
      getEditor().getDocument().deleteString(gooIndex, gooIndex + 3);

      PsiDocumentManager.getInstance(getProject()).commitDocument(getEditor().getDocument());
    });

    ReadAction.runBlocking(() -> Arrays.stream(anon.getAllMethods()).forEach(PsiUtilCore::ensureValid));
    assertFalse(javaCount == getJavaTracker().getModificationCount());
  }

  @Test
  public void testDeleteLocalClass() {
    PsiFile file = heavyFixture.get().configureByText(JavaFileType.INSTANCE, """
      class A{ void bar() {
      abstract class Local { abstract void foo(); }
      int a = 1;while (true) {
      Local r = new Local() {
        public void foo() {}
      }};
      }}""");

    PsiAnonymousClass anon = ReadAction.computeBlocking(() -> SyntaxTraverser.psiTraverser(file).filter(PsiAnonymousClass.class).first());
    PsiMethod method = ReadAction.computeBlocking(() -> anon.getMethods()[0]);

    ReadAction.runBlocking(() -> {
      PsiUtilCore.ensureValid(method);
      Arrays.stream(method.findSuperMethods()).forEach(PsiUtilCore::ensureValid);
    });

    long javaCount = getJavaTracker().getModificationCount();

    WriteCommandAction.runWriteCommandAction(getProject(), () -> {
      TextRange localRange = anon.getSuperClass().getTextRange();
      getEditor().getDocument().deleteString(localRange.getStartOffset(), localRange.getEndOffset());

      PsiDocumentManager.getInstance(getProject()).commitDocument(getEditor().getDocument());
    });

    ReadAction.runBlocking(() -> {
      PsiUtilCore.ensureValid(method);
      Arrays.stream(method.findSuperMethods()).forEach(PsiUtilCore::ensureValid);
    });

    assertFalse(javaCount == getJavaTracker().getModificationCount());
  }

  @NotNull
  private ModificationTracker getTracker() {
    return PsiModificationTracker.getInstance(getProject());
  }

  @NotNull
  ModificationTracker getJavaTracker() {
    return PsiModificationTracker.getInstance(getProject());
  }

  @TestApplication
  public static class JavaLanguageTrackerTest extends PsiModificationTrackerTest {
    @Override
    @NotNull
    ModificationTracker getJavaTracker() {
      return PsiModificationTracker.getInstance(getProject())
        .forLanguage(JavaLanguage.INSTANCE);
    }
  }
}
