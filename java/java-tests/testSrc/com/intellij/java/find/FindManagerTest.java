// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.find;

import com.intellij.JavaTestUtil;
import com.intellij.codeInsight.daemon.DaemonAnalyzerFixture;
import com.intellij.find.FindInProjectSearchEngine;
import com.intellij.find.FindManager;
import com.intellij.find.FindManagerTestUtils;
import com.intellij.find.FindModel;
import com.intellij.find.FindResult;
import com.intellij.find.FindUtil;
import com.intellij.find.impl.FindInProjectUtil;
import com.intellij.find.impl.FindResultImpl;
import com.intellij.find.replaceInProject.ReplaceInProjectManager;
import com.intellij.idea.ExcludeFromTestDiscovery;
import com.intellij.lang.properties.IProperty;
import com.intellij.lang.properties.psi.PropertiesFile;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.LangDataKeys;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileTypes.FileTypes;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.util.ProgressIndicatorBase;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.roots.OrderRootType;
import com.intellij.openapi.roots.ProjectRootManager;
import com.intellij.openapi.util.Condition;
import com.intellij.openapi.util.ProperTextRange;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.JarFileSystem;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiLiteralExpression;
import com.intellij.psi.PsiManager;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.search.GlobalSearchScopesCore;
import com.intellij.psi.search.LocalSearchScope;
import com.intellij.psi.search.SearchScope;
import com.intellij.psi.search.scope.packageSet.NamedScope;
import com.intellij.psi.search.scope.packageSet.PackageSet;
import com.intellij.psi.search.scope.packageSet.PackageSetFactory;
import com.intellij.psi.search.scope.packageSet.ParsingException;
import com.intellij.testFramework.DumbModeTestUtils;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.LightVirtualFile;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.VfsTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.testFramework.fixtures.TempDirTestFixture;
import com.intellij.testFramework.fixtures.impl.LightTempDirTestFixtureImpl;
import com.intellij.testFramework.fixtures.impl.TempDirTestFixtureImpl;
import com.intellij.usageView.UsageInfo;
import com.intellij.usages.FindUsagesProcessPresentation;
import com.intellij.usages.Usage;
import com.intellij.util.ArrayUtilRt;
import com.intellij.util.CommonProcessors;
import com.intellij.util.Processor;
import com.intellij.util.WaitFor;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.indexing.UnindexedFilesScanner;
import org.intellij.lang.annotations.Language;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.intellij.codeInsight.daemon.DaemonAnalyzerFixture.daemonAnalyzerFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ExcludeFromTestDiscovery
@TestApplication
public class FindManagerTest {
  private final TestFixture<DaemonAnalyzerFixture> daemonFixture = daemonAnalyzerFixture(JavaTestUtil.getJavaTestDataPath());
  private FindManager myFindManager;
  private VirtualFile[] mySourceDirs;

  @BeforeEach
  void setUp() {
    myFindManager = FindManager.getInstance(daemonFixture.get().getProject());
  }

  @Test
  public void testFindInDirectoryCorrectlyFindVirtualFileForJars() {
    FindModel findModel = FindManagerTestUtils.configureFindModel("done");
    VirtualFile rtJar = Stream.of(IdeaTestUtil.getMockJdk17().getRootProvider().getFiles(OrderRootType.CLASSES))
      .filter(file -> file.getPath().contains("rt.jar"))
      .map(file -> JarFileSystem.getInstance().getLocalByEntry(file))
      .findFirst().orElse(null);
    assertNotNull(rtJar);

    findModel.setProjectScope(false);
    findModel.setDirectoryName(rtJar.getPath());
    assertNotNull(FindInProjectUtil.getDirectory(findModel));

    VirtualFile jarRootForLocalFile = JarFileSystem.getInstance().getJarRootForLocalFile(rtJar);
    VirtualFile jarPackageInRtJar = jarRootForLocalFile.findChild("java");
    assertNotNull(jarPackageInRtJar);
    findModel.setDirectoryName(jarPackageInRtJar.getPath());
    assertNotNull(FindInProjectUtil.getDirectory(findModel));
  }

  @Test
  public void testFindString() throws InterruptedException, ExecutionException {
    FindModel findModel = FindManagerTestUtils.configureFindModel("done");
    @Language("JAVA") @SuppressWarnings("ALL")
    String text = "public static class MyClass{\n/*done*/\npublic static void main(){}}";
    FindResult findResult = myFindManager.findString(text, 0, findModel);
    assertTrue(findResult.isStringFound());

    findModel = new FindModel();
    findModel.setStringToFind("done");
    findModel.setWholeWordsOnly(false);
    findModel.setFromCursor(true);
    findModel.setGlobal(true);
    findModel.setMultipleFiles(false);
    findModel.setProjectScope(true);

    findResult = myFindManager.findString(text, 40, findModel);
    assertFalse(findResult.isStringFound());

    findModel = new FindModel();
    findModel.setStringToFind("done");
    findModel.setWholeWordsOnly(false);
    findModel.setFromCursor(true);
    findModel.setGlobal(true);
    findModel.setMultipleFiles(false);
    findModel.setProjectScope(true);
    findModel.setForward(false);

    findResult = myFindManager.findString(text, 40, findModel);
    assertTrue(findResult.isStringFound());

    findModel = new FindModel();
    findModel.setStringToFind("done");
    findModel.setWholeWordsOnly(true);
    findModel.setFromCursor(false);
    findModel.setGlobal(true);
    findModel.setMultipleFiles(false);
    findModel.setProjectScope(true);

    findResult = myFindManager.findString(text, 0, findModel);
    assertTrue(findResult.isStringFound());

    findModel = new FindModel();
    findModel.setStringToFind("don");
    findModel.setWholeWordsOnly(true);
    findModel.setFromCursor(false);
    findModel.setGlobal(true);
    findModel.setMultipleFiles(false);
    findModel.setProjectScope(true);

    final FindResult[] findResultArr = new FindResult[1];
    Future<?> thread = findInNewThread(findModel, myFindManager, text, findResultArr);
    new WaitFor(30 *1000){
      @Override
      protected boolean condition() {
        return findResultArr[0] != null;
      }
    }.assertCompleted();

    assertFalse(findResultArr[0].isStringFound());
    thread.get();
  }

  private static Future<?> findInNewThread(FindModel model, FindManager findManager, CharSequence text, FindResult[] op_result){
    op_result[0] = null;
    return ApplicationManager.getApplication().executeOnPooledThread(() -> {
        op_result[0] = findManager.findString(text, 0, model);
      }
    );
  }

  @Test
  public void testFindStringChecksCancellationDuringScan() {
    for (boolean forward : new boolean[]{true, false}) {
      FindModel findModel = FindManagerTestUtils.configureFindModel("b");
      findModel.setForward(forward);
      ProgressIndicatorBase indicator = new ProgressIndicatorBase();
      int length = 4 * 64 * 1024;
      CharSequence text = new CancelingCharSequence(length, 1000, indicator);

      assertThrows(ProcessCanceledException.class, () -> ProgressManager.getInstance().runProcess(
        () -> myFindManager.findString(text, forward ? 0 : length, findModel), indicator), "forward=" + forward);
    }
  }

  /**
   * A text of {@code 'a'} characters with no backing array, so that the search reads it with {@link CharSequence#charAt}.
   * The text cancels {@code indicator} at the {@code cancelAt}-th {@code charAt} call.
   */
  private static final class CancelingCharSequence implements CharSequence {
    private final int length;
    private final int cancelAt;
    private final ProgressIndicatorBase indicator;
    private int charAtCount;

    private CancelingCharSequence(int length, int cancelAt, ProgressIndicatorBase indicator) {
      this.length = length;
      this.cancelAt = cancelAt;
      this.indicator = indicator;
    }

    @Override
    public int length() {
      return length;
    }

    @Override
    public char charAt(int index) {
      if (++charAtCount == cancelAt) {
        indicator.cancel();
      }
      return 'a';
    }

    @Override
    public @NotNull CharSequence subSequence(int start, int end) {
      return "a".repeat(end - start);
    }

    @Override
    public @NotNull String toString() {
      return "a".repeat(length);
    }
  }

  @Test
  public void testFindUsages() {
    initProject("findManager", "src", "src1");
    String projectDir = FileUtil.toSystemDependentName(JavaTestUtil.getJavaTestDataPath() + "/find/findManager");

    FindModel findModel = new FindModel();
    findModel.setStringToFind("done");
    findModel.setWholeWordsOnly(false);
    findModel.setFromCursor(false);
    findModel.setGlobal(true);
    findModel.setMultipleFiles(true);
    findModel.setProjectScope(true);
    findModel.setDirectoryName(projectDir + File.separatorChar + "src1");
    findModel.setWithSubdirectories(true);
    checkFindUsages(12, findModel);

    findModel.setFromCursor(false);
    findModel.setGlobal(true);
    findModel.setMultipleFiles(true);
    findModel.setProjectScope(false);
    findModel.setDirectoryName(projectDir + File.separatorChar + "src1");
    findModel.setWithSubdirectories(true);
    checkFindUsages(6, findModel);

    findModel.setWholeWordsOnly(true);
    checkFindUsages(5, findModel);
  }

  private void checkFindUsages(int expectedResults, FindModel findModel) {
    Collection<UsageInfo> usages = findInProject(findModel);
    assertEquals(expectedResults, usages.size());
  }

  private List<UsageInfo> findInProject(@NotNull FindModel findModel) {
    DaemonAnalyzerFixture fixture = daemonFixture.get();
    Project myProject = fixture.getProject();
    List<UsageInfo> result = Collections.synchronizedList(new ArrayList<>());
    FindUsagesProcessPresentation presentation = new FindUsagesProcessPresentation(FindInProjectUtil.setupViewPresentation(true, findModel));
    FindInProjectUtil.findUsages(findModel, myProject, new CommonProcessors.CollectProcessor<>(result), presentation);
    return result;
  }

  @Test
  public void testFindWholeWordsInProperties() {
    initProject("findInPath", "src");
    searchProperty("xx.yy");
    searchProperty(".yy");
    searchProperty("xx.");
  }

  private void searchProperty(String query) {
    DaemonAnalyzerFixture fixture = daemonFixture.get();
    Project myProject = fixture.getProject();
    FindModel findModel = new FindModel();
    findModel.setStringToFind(query);
    findModel.setWholeWordsOnly(true);
    findModel.setFromCursor(false);
    findModel.setGlobal(true);
    findModel.setMultipleFiles(true);
    findModel.setProjectScope(true);
    findModel.setDirectoryName(mySourceDirs[0].getPath());
    findModel.setWithSubdirectories(true);

    List<UsageInfo> usages = findInProject(findModel);
    assertEquals(2, usages.size());
    if (!(usages.get(0).getFile() instanceof PsiJavaFile)) {
      Collections.swap(usages, 0, 1);
    }

    ReadAction.runBlocking(() -> {
      PsiElement refElement = getParentFromUsage(usages.get(0));
      assertTrue(refElement instanceof PsiLiteralExpression);
      assertEquals("xx.yy", ((PsiLiteralExpression)refElement).getValue());

      VirtualFile file = mySourceDirs[0].findFileByRelativePath("x/dd.properties");
      assertNotNull(file);
      PropertiesFile propertiesFile = (PropertiesFile)PsiManager.getInstance(myProject).findFile(file);
      assertNotNull(propertiesFile);
      refElement = getParentFromUsage(usages.get(1));
      assertTrue(refElement instanceof IProperty);
      assertSame(propertiesFile.findPropertyByKey("xx.yy"), refElement);
    });
  }

  private static PsiElement getParentFromUsage(UsageInfo usage) {
    ProperTextRange range = usage.getRangeInElement();
    assertNotNull(range);
    PsiElement element = usage.getElement();
    assertNotNull(element);
    PsiElement elementAt = element.findElementAt(range.getStartOffset());
    assertNotNull(elementAt);
    return elementAt.getParent();
  }

  @Test
  public void testFindInClassHierarchy() {
    DaemonAnalyzerFixture fixture = daemonFixture.get();
    Project myProject = fixture.getProject();
    initProject("findInClassHierarchy", "src");

    FindModel findModel = new FindModel();
    findModel.setStringToFind("instanceof");
    findModel.setWholeWordsOnly(true);
    findModel.setFromCursor(false);
    findModel.setGlobal(true);
    findModel.setMultipleFiles(true);
    final JavaPsiFacade facade = JavaPsiFacade.getInstance(myProject);
    final GlobalSearchScope scope = GlobalSearchScope.allScope(myProject);
    PsiClass baseClass = Objects.requireNonNull(ReadAction.computeBlocking(() -> facade.findClass("A", scope)));
    PsiClass implClass = Objects.requireNonNull(ReadAction.computeBlocking(() -> facade.findClass("AImpl", scope)));
    findModel.setCustomScope(new LocalSearchScope(new PsiElement[]{baseClass, implClass}));

    List<UsageInfo> usages = findInProject(findModel);
    assertEquals(2, usages.size());

    PsiClass aClass = Objects.requireNonNull(ReadAction.computeBlocking(() -> facade.findClass("B", scope)));
    findModel.setCustomScope(new LocalSearchScope(aClass));

    assertThat(findInProject(findModel)).hasSize(1);
  }

  @Test
  public void testDollars() {
    DaemonAnalyzerFixture fixture = daemonFixture.get();
    fixture.createFile("A.java", "foo foo$ $foo");
    fixture.createFile("A.txt", "foo foo$ $foo");

    FindModel findModel = new FindModel();
    findModel.setWholeWordsOnly(true);
    findModel.setFromCursor(false);
    findModel.setGlobal(true);
    findModel.setMultipleFiles(true);
    findModel.setProjectScope(true);

    findModel.setStringToFind("foo");
    assertThat(findInProject(findModel)).hasSize(2);

    findModel.setStringToFind("foo$");
    assertThat(findInProject(findModel)).hasSize(2);

    findModel.setStringToFind("$foo");
    assertThat(findInProject(findModel)).hasSize(2);
  }

  @Test
  public void testFindInOpenedFilesIncludesNoneProjectButOpenedFile() throws IOException {
    DaemonAnalyzerFixture fixture = daemonFixture.get();
    Project myProject = fixture.getProject();
    File tempDir = fixture.createTempVirtualDir().toNioPath().toFile();
    File nonProjectFile = new File(tempDir.getPath(), "A.test1234");
    assertTrue(nonProjectFile.createNewFile());
    FileUtil.writeToFile(nonProjectFile, "foo fo foo");
    VirtualFile nonProjectVFile = VfsUtil.findFileByIoFile(nonProjectFile, true);
    assertNotNull(nonProjectVFile);

    FindModel findModel = new FindModel();
    findModel.setStringToFind("fo");
    findModel.setWholeWordsOnly(true);
    findModel.setFromCursor(false);
    findModel.setGlobal(true);
    findModel.setMultipleFiles(true);
    findModel.setCustomScope(true);
    findModel.setCustomScope(GlobalSearchScope.filesScope(myProject, Arrays.asList(nonProjectVFile)));

    assertThat(findInProject(findModel)).hasSize(1);
  }

  @Test
  public void testWholeWordsInNonIndexedFiles() throws Exception {
    DaemonAnalyzerFixture fixture = daemonFixture.get();
    Project myProject = fixture.getProject();
    Module myModule = fixture.getModule();
    fixture.createFile("A.test123", "foo fo foo");

    // don't use createFile here because it creates PsiFile and runs file type autodetection
    // in real life some files might not be autodetected as plain text until the search starts
    VirtualFile custom = WriteCommandAction.writeCommandAction(myProject).compute(() -> {
      File dir = fixture.createTempVirtualDir().toNioPath().toFile();
      File file = new File(dir.getPath(), "A.test1234");
      assertTrue(file.createNewFile());
      FileUtil.writeToFile(file, "foo fo foo");
      fixture.addSourceContentToRoots(myModule, VfsUtil.findFileByIoFile(dir, true));
      return VfsUtil.findFileByIoFile(file, true);
    });

    assertNull(FileDocumentManager.getInstance().getCachedDocument(custom));
    assertEquals(PlainTextFileType.INSTANCE, custom.getFileType());

    FindModel findModel = new FindModel();
    findModel.setWholeWordsOnly(true);
    findModel.setFromCursor(false);
    findModel.setGlobal(true);
    findModel.setMultipleFiles(true);
    findModel.setProjectScope(true);

    findModel.setStringToFind("fo");
    assertThat(findInProject(findModel)).hasSize(2);

    // and we should get the same with text loaded
    assertNotNull(ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(custom)));
    assertEquals(FileTypes.PLAIN_TEXT, custom.getFileType());

    assertThat(findInProject(findModel)).hasSize(2);
  }

  @Test
  public void testNonRecursiveDirectory() {
    DaemonAnalyzerFixture fixture = daemonFixture.get();
    Module myModule = fixture.getModule();
    VirtualFile root = fixture.createTempVirtualDir();
    fixture.addSourceContentToRoots(myModule, root);

    VirtualFile foo = VfsTestUtil.createDir(root, "foo");
    VirtualFile bar = VfsTestUtil.createDir(foo, "bar");
    fixture.createFile(myModule, root, "A.txt", "goo doo");
    fixture.createFile(myModule, foo, "A.txt", "goo doo");
    fixture.createFile(myModule, bar, "A.txt", "doo goo");

    FindModel findModel = FindManagerTestUtils.configureFindModel("done");
    findModel.setProjectScope(false);
    findModel.setDirectoryName(foo.getPath());
    findModel.setStringToFind("doo");

    findModel.setWithSubdirectories(true);
    assertThat(findInProject(findModel)).hasSize(2);

    findModel.setWithSubdirectories(false);
    assertThat(findInProject(findModel)).hasSize(1);
  }

  @Test
  public void testNonSourceContent() {
    DaemonAnalyzerFixture fixture = daemonFixture.get();
    Module myModule = fixture.getModule();
    VirtualFile root = fixture.createTempVirtualDir();
    PsiTestUtil.addContentRoot(myModule, root);

    fixture.createFile(myModule, root, "A.txt", "goo doo");

    FindModel findModel = FindManagerTestUtils.configureFindModel("goo");
    findModel.setProjectScope(false);
    findModel.setModuleName(myModule.getName());

    assertThat(findInProject(findModel)).hasSize(1);
  }

  @Test
  public void testReplaceRegexp() {
    DaemonAnalyzerFixture fixture = daemonFixture.get();
    Project myProject = fixture.getProject();
    FindModel findModel = new FindModel();
    findModel.setStringToFind("bug_(?=here)");
    findModel.setStringToReplace("x_$0t");
    findModel.setWholeWordsOnly(false);
    findModel.setFromCursor(false);
    findModel.setGlobal(true);
    findModel.setMultipleFiles(false);
    findModel.setProjectScope(true);
    findModel.setRegularExpressions(true);
    findModel.setPromptOnReplace(false);

    myFindManager.setFindNextModel(null);
    myFindManager.getFindInFileModel().copyFrom(findModel);

    String text = "bug_here\nbug_here";
    fixture.configureByText(FileTypes.PLAIN_TEXT, text);
    assertTrue(EdtTestUtil.runInEdtAndGet(() -> FindUtil.replace(myProject, fixture.getEditor(), 0, findModel)));

    assertEquals("x_bug_there\nx_bug_there", fixture.getEditor().getDocument().getText());
  }

  @Test
  public void testReplaceRegexp1() {
    DaemonAnalyzerFixture fixture = daemonFixture.get();
    Project myProject = fixture.getProject();
    FindModel findModel = new FindModel();
    findModel.setStringToFind("bug_(?=here)");
    findModel.setStringToReplace("$0");
    findModel.setWholeWordsOnly(false);
    findModel.setFromCursor(false);
    findModel.setGlobal(true);
    findModel.setMultipleFiles(false);
    findModel.setProjectScope(true);
    findModel.setRegularExpressions(true);
    findModel.setPromptOnReplace(false);

    myFindManager.setFindNextModel(null);
    myFindManager.getFindInFileModel().copyFrom(findModel);

    String text = "bug_here\nbug_here";
    fixture.configureByText(FileTypes.PLAIN_TEXT, text);
    assertTrue(EdtTestUtil.runInEdtAndGet(() -> FindUtil.replace(myProject, fixture.getEditor(), 0, findModel)));

    assertEquals(text, fixture.getEditor().getDocument().getText());
  }

  @Test
  public void testReplaceWithLocalLowerCase() {
    doTestRegexpReplace("SOMETHING", "ome", "\\l$0", "SoMETHING");
  }

  @Test
  public void testReplaceWithLocalUpperCase() {
    doTestRegexpReplace("something", "ome", "\\u$0", "sOmething");
  }

  @Test
  public void testReplaceWithRegionLowerCase() {
    doTestRegexpReplace("SOMETHING", "ome", "\\L$0\\E", "SomeTHING");
  }

  @Test
  public void testReplaceWithRegionUpperCase() {
    doTestRegexpReplace("something", "ome", "\\U$0\\E", "sOMEthing");
  }

  @Test
  public void testReplaceRegexpWithNewLine() {
    DaemonAnalyzerFixture fixture = daemonFixture.get();
    Project myProject = fixture.getProject();
    FindModel findModel = new FindModel();
    findModel.setStringToFind("xxx");
    findModel.setStringToReplace("xxx\\n");
    findModel.setWholeWordsOnly(false);
    findModel.setFromCursor(false);
    findModel.setGlobal(true);
    findModel.setMultipleFiles(false);
    findModel.setProjectScope(true);
    findModel.setRegularExpressions(true);
    findModel.setPromptOnReplace(false);

    myFindManager.setFindNextModel(null);
    myFindManager.getFindInFileModel().copyFrom(findModel);

    String text = "xxx";
    fixture.configureByText(FileTypes.PLAIN_TEXT, text);
    assertTrue(EdtTestUtil.runInEdtAndGet(() -> FindUtil.replace(myProject, fixture.getEditor(), 0, findModel)));

    assertEquals(text+"\n", fixture.getEditor().getDocument().getText());
  }

  @Test
  public void testReplaceWithRegExp() {
    doTestRegexpReplace("#  Base", "(?<!^) ", "  ", "#    Base");
  }

  private  void initProject(String folderName, final String... sourceDirs) {
    final String testDir = JavaTestUtil.getJavaTestDataPath() + "/find/" + folderName;
    Module myModule = daemonFixture.get().getModule();
    WriteAction.runAndWait(() -> {
      try{
        mySourceDirs = new VirtualFile[sourceDirs.length];
        for (int i = 0; i < sourceDirs.length; i++){
          String sourcePath = testDir + "/" + sourceDirs[i];
          mySourceDirs[i] = StandardFileSystems.local().refreshAndFindFileByPath(FileUtil.toSystemIndependentName(sourcePath));
        }

        VirtualFile projectDir = StandardFileSystems.local().refreshAndFindFileByPath(FileUtil.toSystemIndependentName(testDir));
        Sdk jdk = IdeaTestUtil.getMockJdk17();
        PsiTestUtil.removeAllRoots(myModule, jdk);
        PsiTestUtil.addContentRoot(myModule, projectDir);
        for (VirtualFile sourceDir : mySourceDirs) {
          PsiTestUtil.addSourceRoot(myModule, sourceDir);
        }
      }
      catch (Exception e){
        throw new RuntimeException(e);
      }
    });
  }

  @Test
  public void testReplaceAll() {
    DaemonAnalyzerFixture fixture = daemonFixture.get();
    Project myProject = fixture.getProject();
    final FindModel findModel = new FindModel();
    String toFind = "xxx";
    findModel.setStringToFind(toFind);
    String toReplace = "XXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXX";
    findModel.setStringToReplace(toReplace);
    findModel.setWholeWordsOnly(true);
    findModel.setFromCursor(false);
    findModel.setGlobal(true);
    findModel.setMultipleFiles(false);
    findModel.setProjectScope(true);
    findModel.setRegularExpressions(false);
    findModel.setPromptOnReplace(false);

    myFindManager.setFindNextModel(null);
    myFindManager.getFindInFileModel().copyFrom(findModel);

    String text = StringUtil.repeat(toFind + "\n",6);
    fixture.configureByText(FileTypes.PLAIN_TEXT, text);

    final List<Usage> usages = ReadAction.computeBlocking(() -> FindUtil.findAll(myProject, fixture.getFile(), findModel));
    assertNotNull(usages);
    EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(myProject, () -> {
      for (Usage usage : usages) {
        try {
          ReplaceInProjectManager.getInstance(myProject).replaceUsage(usage, findModel, Collections.emptySet(), false);
        }
        catch (FindManager.MalformedReplacementStringException e) {
          throw new RuntimeException(e);
        }
      }
    }, "", null));
    String newText = StringUtil.repeat(toReplace + "\n",6);
    assertEquals(newText, fixture.getEditor().getDocument().getText());
  }

  @Test
  public void testFindInFileUnderLibraryUnderProject() {
    DaemonAnalyzerFixture fixture = daemonFixture.get();
    Module myModule = fixture.getModule();
    initProject("libUnderProject", "src");
    String libDir = JavaTestUtil.getJavaTestDataPath() + "/find/libUnderProject/lib";
    PsiTestUtil.addLibrary(myModule, "lib", libDir, new String[]{""}, ArrayUtilRt.EMPTY_STRING_ARRAY);

    FindModel findModel = new FindModel();
    findModel.setStringToFind("TargetWord");
    findModel.setFromCursor(false);
    findModel.setGlobal(true);
    findModel.setMultipleFiles(true);

    findModel.setWholeWordsOnly(false);
    assertThat(findInProject(findModel)).hasSize(2);

    findModel.setWholeWordsOnly(true);
    assertThat(findInProject(findModel)).hasSize(2);

    findModel.setWholeWordsOnly(false);
    findModel.setRegularExpressions(true);
    findModel.setStringToFind("Ta(rgetWord)");
    assertThat(findInProject(findModel)).hasSize(2);
  }

  @Test
  public void testLocalScopeSearchDoesNotLoadUnrelatedFiles() throws Exception {
    Project myProject = daemonFixture.get().getProject();
    Module myModule = daemonFixture.get().getModule();
    int lineCount = 500;
    TempDirTestFixture tempDirFixture = new LightTempDirTestFixtureImpl();
    tempDirFixture.setUp();

    try {
      String sampleText = StringUtil.repeat("zoo TargetWord foo bar goo\n", lineCount);
      VirtualFile unrelated = tempDirFixture.createFile("another.txt", sampleText);
      PsiTestUtil.addSourceContentToRoots(myModule, tempDirFixture.getFile(""));

      VirtualFile file = tempDirFixture.createFile("target.txt", sampleText);
      PsiFile psiFile = ReadAction.computeBlocking(() -> PsiManager.getInstance(myProject).findFile(file));
      assertNotNull(psiFile);
      final FindModel findModel = new FindModel();
      findModel.setStringToFind("TargetWord");
      findModel.setWholeWordsOnly(true);
      findModel.setFromCursor(false);
      findModel.setGlobal(true);
      findModel.setMultipleFiles(true);
      findModel.setCustomScope(true);

      assertNull(FileDocumentManager.getInstance().getCachedDocument(unrelated));

      findModel.setCustomScope(GlobalSearchScope.fileScope(psiFile));
      assertThat(findInProject(findModel)).hasSize(lineCount);
      assertNull(FileDocumentManager.getInstance().getCachedDocument(unrelated));

      findModel.setCustomScope(new LocalSearchScope(psiFile));
      assertThat(findInProject(findModel)).hasSize(lineCount);
      assertNull(FileDocumentManager.getInstance().getCachedDocument(unrelated));
    }
    finally {
      tempDirFixture.tearDown();
    }
  }

  @Test
  public void testFindInCommentsAndLiterals() {
    FindModel findModel = FindManagerTestUtils.configureFindModel("done");

    String text = "\"done done done\" /* done done done */";
    FindManagerTestUtils.runFindInCommentsAndLiterals(myFindManager, findModel, text, "java");

    findModel.setRegularExpressions(true);
    FindManagerTestUtils.runFindInCommentsAndLiterals(myFindManager, findModel, text, "java");
  }

  @Test
  public void testFindWholeWords() {
    DaemonAnalyzerFixture fixture = daemonFixture.get();
    Project myProject = fixture.getProject();
    fixture.configureByText(FileTypes.PLAIN_TEXT, "-- -- ---");
    FindModel model = new FindModel();
    model.setStringToFind("--");
    model.setWholeWordsOnly(true);

    List<Usage> usages = ReadAction.computeBlocking(() -> FindUtil.findAll(myProject, fixture.getFile(), model));
    assertNotNull(usages);
    assertEquals(2, usages.size());

    fixture.configureByText(FileTypes.PLAIN_TEXT, "myproperty=@AspectJ");
    FindModel model2 = new FindModel();
    model2.setStringToFind("@AspectJ");
    model2.setWholeWordsOnly(true);
    usages = ReadAction.computeBlocking(() -> FindUtil.findAll(myProject, fixture.getFile(), model2));
    assertNotNull(usages);
    assertEquals(1, usages.size());
  }

  @Test
  public void testFindInCurrentFileOutsideProject() throws Exception {
    DaemonAnalyzerFixture fixture = daemonFixture.get();
    Project myProject = fixture.getProject();
    final TempDirTestFixture tempDirFixture = new TempDirTestFixtureImpl();
    tempDirFixture.setUp();
    try {
      VirtualFile file = tempDirFixture.createFile("a.txt", "foo bar foo");
      FindModel findModel = FindManagerTestUtils.configureFindModel("foo");
      findModel.setWholeWordsOnly(true);
      findModel.setCustomScope(true);
      findModel.setCustomScope(new LocalSearchScope(ReadAction.computeBlocking(() -> PsiManager.getInstance(myProject).findFile(file))));
      assertThat(findInProject(findModel)).hasSize(2);
    }
    finally {
      tempDirFixture.tearDown();
    }
  }

  @Test
  public void testFindInDirectoryOutsideProject() throws Exception {
    final TempDirTestFixture tempDirFixture = new TempDirTestFixtureImpl();
    tempDirFixture.setUp();
    try {
      tempDirFixture.createFile("a.txt", "foo bar foo");
      FindModel findModel = FindManagerTestUtils.configureFindModel("foo");
      findModel.setWholeWordsOnly(true);
      findModel.setProjectScope(false);
      findModel.setDirectoryName(tempDirFixture.getFile("").getPath());
      assertThat(findInProject(findModel)).hasSize(2);
    }
    finally {
      tempDirFixture.tearDown();
    }
  }

  @Test
  public void testFindInExcludedDirectory() {
    DaemonAnalyzerFixture fixture = daemonFixture.get();
    Project myProject = fixture.getProject();
    Module myModule = fixture.getModule();
    VirtualFile root = fixture.createTempVirtualDir();
    fixture.addSourceContentToRoots(myModule, root);
    VirtualFile excluded = VfsTestUtil.createDir(root, "excluded");
    VirtualFile aTxt = fixture.createFile(myModule, excluded, "a.txt", "foo bar foo").getVirtualFile();
    PsiTestUtil.addExcludedRoot(myModule, excluded);

    // It is kind-of a 'barrier' to ensure new excluded root propagates through indexing pipeline.
    // It is needed because it is OK for Searchers to return excluded files for some time after the exclusion was added
    // -- such files will be filtered out upper the stack -- but in this test we specifically check no excluded files
    // returned, so we must ensure the change in excluded files is propagated through indexing pipeline.
    // For that we queue the 'dummy' scan explicitlyL
    new UnindexedFilesScanner(myProject, "Test excluded roots").queue();
    IndexingTestUtil.waitUntilIndexesAreReady(myProject);

    FindModel findModel = FindManagerTestUtils.configureFindModel("foo");
    findModel.setWholeWordsOnly(true);
    findModel.setProjectScope(false);
    findModel.setDirectoryName(excluded.getPath());
    assertThat(findInProject(findModel)).hasSize(2);

    findModel.setDirectoryName(root.getPath());

    var fileIndex = ProjectRootManager.getInstance(myProject).getFileIndex();
    assertTrue(fileIndex.isExcluded(aTxt));
    assertTrue(fileIndex.isExcluded(excluded));
    assertFalse(fileIndex.isExcluded(root));
    assertFalse(Registry.is("find.search.in.excluded.dirs"));
    //TODO: Should searchForOccurrences() NOT return files in 'excluded' dirs -- or it _could_ return excluded files sometimes,
    // and it is up to the calling code to re-check and filter those files out?
    // It is not 100% clear:
    // 1) According to searchForOccurrences() _docs_, searchForOccurrences() return _candidates_, not 100% matches -- which kind-of
    //    suggests that returning excluded files is also possible, and calling code should double-check for that -- but it is not
    //    100% clear that this is that docs intended to specify.
    // 2) Current _implementation_ (IdeaIndexBasedFindInProjectSearchEngine) accesses indexes under DumbModeAccessType.RAW_INDEX_DATA_ACCEPTABLE,
    //    which clearly permits stale index data to be returned -- again, suggesting that delivering 'excluded' files should be treated
    //    as a legit possibility, and calling code should be ready to filter them out.
    // Nevertheless: we should specify that explicitly and clearly in searchForOccurrences() docs, if not for our colleagues, than for
    // AI to know.
    assertThat(
      FindInProjectSearchEngine.EP_NAME.getExtensionList().stream()
        .map(it -> it.createSearcher(findModel, myProject))
        .filter(Objects::nonNull)
        .flatMap(it -> it.searchForOccurrences().stream())
        .collect(Collectors.toList())
    ).isEmpty();

    assertThat(findInProject(findModel)).hasSize(0);
    Registry.get("find.search.in.excluded.dirs").setValue(true, fixture.getTestRootDisposable());
    assertThat(findInProject(findModel)).hasSize(2);
  }

  @Test
  public void testFindInJavaDocs() {
    FindModel findModel = FindManagerTestUtils.configureFindModel("done");
    String text = "/** done done done */";

    findModel.setSearchContext(FindModel.SearchContext.IN_COMMENTS);
    FindManagerTestUtils.runFindForwardAndBackward(myFindManager, findModel, text, "java");

    findModel.setRegularExpressions(true);
    FindManagerTestUtils.runFindForwardAndBackward(myFindManager, findModel, text, "java");
  }

  @Test
  public void testFindInCommentsProperlyWorksWithOffsets() {
    FindModel findModel = FindManagerTestUtils.configureFindModel("done");

    String prefix = "/*";
    String text = prefix + "done*/";

    findModel.setSearchContext(FindModel.SearchContext.IN_COMMENTS);
    LightVirtualFile file = new LightVirtualFile("A.java", text);

    FindResult findResult = myFindManager.findString(text, prefix.length(), findModel, file);
    assertTrue(findResult.isStringFound());

    findModel.setRegularExpressions(true);
    findResult = myFindManager.findString(text, prefix.length(), findModel, file);
    assertTrue(findResult.isStringFound());
  }

  @Test
  public void testFindInUserFileType() {
    FindModel findModel = FindManagerTestUtils.configureFindModel("done");
    String text = """
      "done done"; 'done'; // done
      /* done
      done */""";
    FindManagerTestUtils.runFindInCommentsAndLiterals(myFindManager, findModel, text, "cs");
  }

  @Test
  public void testFindInLiteralToSkipQuotes() {
    FindModel findModel = FindManagerTestUtils.configureFindModel("^done$");

    findModel.setRegularExpressions(true);
    findModel.setSearchContext(FindModel.SearchContext.IN_STRING_LITERALS);
    String text = "\"done\"; 'done'; 'done' \"done2\"";
    FindManagerTestUtils.runFindForwardAndBackward(myFindManager, findModel, text, "java");

    findModel.setStringToFind("done");
    findModel.setWholeWordsOnly(true);
    findModel.setRegularExpressions(false);
    text = "\"\"; \"done\"; 'done'; 'done' \"done2\"";
    FindManagerTestUtils.runFindForwardAndBackward(myFindManager, findModel, text, "java");
  }

  @Test
  public void testFindInJavaDoc() {
    FindModel findModel = FindManagerTestUtils.configureFindModel("do ne");
    findModel.setWholeWordsOnly(true);

    String text = "/** do ne do ne do ne */";

    findModel.setSearchContext(FindModel.SearchContext.IN_COMMENTS);
    FindManagerTestUtils.runFindForwardAndBackward(myFindManager, findModel, text, "java");
  }

  @Test
  public void testPlusWholeWordsOnly() {
    DaemonAnalyzerFixture fixture = daemonFixture.get();
    fixture.createFile("A.java", "3 + '+' + 2");

    FindModel findModel = FindManagerTestUtils.configureFindModel("'+' +");
    findModel.setMultipleFiles(true);

    assertThat(findInProject(findModel)).hasSize(1);

    findModel.setCaseSensitive(true);
    assertThat(findInProject(findModel)).hasSize(1);

    findModel.setWholeWordsOnly(true);
    assertThat(findInProject(findModel)).hasSize(1);
  }

  @Test
  public void testRegExpInString() {
    FindModel findModel = FindManagerTestUtils.configureFindModel("^*$");

    String prefix = "<foo bar=\"";
    String text = prefix + "\" />";

    findModel.setSearchContext(FindModel.SearchContext.IN_STRING_LITERALS);
    findModel.setRegularExpressions(true);
    LightVirtualFile file = new LightVirtualFile("A.xml", text);

    FindResult findResult = myFindManager.findString(text, prefix.length(), findModel, file);
    assertTrue(findResult.isStringFound());
  }

  @Test
  public void testRegExpWithWords() {
    DaemonAnalyzerFixture fixture = daemonFixture.get();
    fixture.createFile("A.txt", "abc(edf)");
    FindModel findModel = FindManagerTestUtils.configureFindModel("abc\\(edf");
    findModel.setRegularExpressions(true);
    List<UsageInfo> usages = findInProject(findModel);
    assertEquals(1, usages.size());
  }

  @Test
  public void testRegExpInString2() {
    DaemonAnalyzerFixture fixture = daemonFixture.get();
    FindModel findModel = FindManagerTestUtils.configureFindModel("\\b");
    String text = "\"abc def\"";

    findModel.setSearchContext(FindModel.SearchContext.IN_STRING_LITERALS);
    findModel.setRegularExpressions(true);
    LightVirtualFile file = new LightVirtualFile("A.java", text);

    FindResult findResult = myFindManager.findString(text, 0, findModel, file);
    assertTrue(findResult.isStringFound());
    assertEquals(1, findResult.getStartOffset());

    findResult = myFindManager.findString(text, findResult.getStartOffset() + 1, findModel, file);
    assertTrue(findResult.isStringFound());
    assertEquals(4, findResult.getStartOffset());

    findResult = myFindManager.findString(text, findResult.getStartOffset() + 1, findModel, file);
    assertTrue(findResult.isStringFound());
    assertEquals(5, findResult.getStartOffset());

    findResult = myFindManager.findString(text, findResult.getStartOffset() + 1, findModel, file);
    assertTrue(findResult.isStringFound());
    assertEquals(8, findResult.getStartOffset());

    findResult = myFindManager.findString(text, findResult.getStartOffset() + 1, findModel, file);
    assertFalse(findResult.isStringFound());

    fixture.createFile("A.java", text);
    List<UsageInfo> usagesInProject = findInProject(findModel);
    assertEquals(4, usagesInProject.size());
  }

  @Test
  public void testFindExceptComments() {
    FindModel findModel = FindManagerTestUtils.configureFindModel("done");

    String prefix = "/*";
    String text = prefix + "done*/done";

    findModel.setSearchContext(FindModel.SearchContext.EXCEPT_COMMENTS);
    LightVirtualFile file = new LightVirtualFile("A.java", text);

    FindResult findResult = myFindManager.findString(text, prefix.length(), findModel, file);
    assertTrue(findResult.isStringFound());
    assertTrue(findResult.getStartOffset() > prefix.length());

    findModel.setRegularExpressions(true);
    findResult = myFindManager.findString(text, prefix.length(), findModel, file);
    assertTrue(findResult.isStringFound());
    assertTrue(findResult.getStartOffset() > prefix.length());
  }

  @Test
  public void testFindExceptComments2() {
    FindModel findModel = FindManagerTestUtils.configureFindModel("oo");

    String text = "//oooo";

    findModel.setSearchContext(FindModel.SearchContext.EXCEPT_COMMENTS);
    LightVirtualFile file = new LightVirtualFile("A.java", text);

    FindResult findResult = myFindManager.findString(text, 0, findModel, file);
    assertFalse(findResult.isStringFound());
  }

  @Test
  public void testFindExceptLiterals() {
    FindModel findModel = FindManagerTestUtils.configureFindModel("done");

    String prefix = "\"";
    String text = prefix + "done\"done";

    findModel.setSearchContext(FindModel.SearchContext.EXCEPT_STRING_LITERALS);
    LightVirtualFile file = new LightVirtualFile("A.java", text);

    FindResult findResult = myFindManager.findString(text, prefix.length(), findModel, file);
    assertTrue(findResult.isStringFound());
    assertTrue(findResult.getStartOffset() > prefix.length());

    findModel.setRegularExpressions(true);
    findResult = myFindManager.findString(text, prefix.length(), findModel, file);
    assertTrue(findResult.isStringFound());
    assertTrue(findResult.getStartOffset() > prefix.length());
  }

  @Test
  public void testNoExceptionDuringReplaceAll() {
    DaemonAnalyzerFixture fixture = daemonFixture.get();
    Project myProject = fixture.getProject();
    fixture.configureByText(FileTypes.PLAIN_TEXT, "something\telse");
    FindModel model = new FindModel();
    model.setStringToFind("m");
    model.setStringToReplace("M");
    model.setPromptOnReplace(false);
    EdtTestUtil.runInEdtAndWait(() -> FindUtil.replace(myProject, fixture.getEditor(), 0, model));
    assertEquals("soMething\telse", fixture.getEditor().getDocument().getText());
  }

  @Test
  public void testSearchInDumbMode() {
    DaemonAnalyzerFixture fixture = daemonFixture.get();
    Project myProject = fixture.getProject();
    fixture.createFile("a.java", "foo bar foo true");
    FindModel findModel = FindManagerTestUtils.configureFindModel("true");
    findModel.setWholeWordsOnly(true);
    DumbModeTestUtils.runInDumbModeSynchronously(myProject, () -> {
      assertThat(findInProject(findModel)).hasSize(1);
    });
  }

  @Test
  public void testNoFilesFromAdditionalIndexedRootsWithCustomExclusionScope() throws ParsingException {
    DaemonAnalyzerFixture fixture = daemonFixture.get();
    Project myProject = fixture.getProject();
    FindModel findModel = FindManagerTestUtils.configureFindModel("Object.prototype.__defineGetter__");
    PackageSet compile = PackageSetFactory.getInstance().compile("!src[subdir]:*..*");
    findModel.setCustomScope(GlobalSearchScopesCore.filterScope(myProject, new NamedScope.UnnamedScope(compile)));
    findModel.setCustomScope(true);
    assertThat(findInProject(findModel)).hasSize(0);
  }

  @Test
  public void testRegexReplacementStringForIndices() {
    DaemonAnalyzerFixture fixture = daemonFixture.get();
    Project myProject = fixture.getProject();
    assertEquals("public static   MyType my   = 1;", FindInProjectUtil.buildStringToFindForIndicesFromRegExp("public static (@A)? MyType my\\w+?  = 1;", myProject));
    assertEquals("Foo", FindInProjectUtil.buildStringToFindForIndicesFromRegExp("\\bFoo\\b", myProject));
    assertEquals("", FindInProjectUtil.buildStringToFindForIndicesFromRegExp("foo|bar", myProject));
    assertEquals("Exit Foo Bar Baz", FindInProjectUtil.buildStringToFindForIndicesFromRegExp("\\nExit\\tFoo\\rBar\\fBaz", myProject));
    assertEquals("Foo Bar Baz Exit", FindInProjectUtil.buildStringToFindForIndicesFromRegExp("\\012Foo\\u000ABar\\x0ABaz\\aExit", myProject));
    assertEquals("Foo Bar BazCooBoo", FindInProjectUtil.buildStringToFindForIndicesFromRegExp("\\1Foo\\sBar\\DBaz\\QCoo\\E\\QBoo", myProject));
  }

  @Test
  public void testCreateFileMaskCondition() {
    Condition<CharSequence> condition = FindInProjectUtil.createFileMaskCondition("*.java, *.js, !Foo.java, !*.min.js");
    assertTrue(condition.value("Bar.java"));
    assertFalse(condition.value("Bar.javac"));
    assertFalse(condition.value("Foo.java"));
    assertFalse(condition.value("Foo.jav"));
    assertFalse(condition.value("Foo.min.js"));
    assertTrue(condition.value("Foo.js"));

    condition = FindInProjectUtil.createFileMaskCondition("!Foo.java");
    assertTrue(condition.value("Bar.java"));
    assertFalse(condition.value("Foo.java"));
    assertTrue(condition.value("Foo.js"));
    assertTrue(condition.value("makefile"));
  }

  @Test
  public void testRegExpSOEWhenMatch() {
    String text = """
      package com.intellij.demo;

      """;
    for(int i = 0; i < 10; ++i) text += text;

    FindModel findModel = FindManagerTestUtils.configureFindModel(";((?:\\n|.)*export default )(?:DS.Model)(.extend((?:\\n|.)*assets: DS.attr(?:\\n|.)*});)");
    findModel.setRegularExpressions(true);

    FindResult findResult = myFindManager.findString(text, 0, findModel, null);
    assertFalse(findResult.isStringFound());
  }

  @Test
  public void testRegExpSOEWhenMatch2() {
    String text = """
      package com.intellij.demo;

      """;
    for(int i = 0; i < 10; ++i) text += text;
    text += "public class Foo {}";

    FindModel findModel = FindManagerTestUtils.configureFindModel("package((?:\\n|.)+)class (\\w+)");
    findModel.setRegularExpressions(true);

    FindResult findResult = myFindManager.findString(text, 0, findModel, null);
    assertTrue(findResult.isStringFound());

    findModel = FindManagerTestUtils.configureFindModel("package((.|\\n)+)class (\\w+)");
    findModel.setRegularExpressions(true);

    findResult = myFindManager.findString(text, 0, findModel, null);
    assertTrue(findResult.isStringFound());

    findModel = FindManagerTestUtils.configureFindModel("package(([^\\n]|\\n)+)class (\\w+)");
    findModel.setRegularExpressions(true);

    findResult = myFindManager.findString(text, 0, findModel, null);
    assertFalse(findResult.isStringFound()); // SOE, no match
  }

  @Test
  public void testFindRegexpThatMatchesWholeFile() {
    DaemonAnalyzerFixture fixture = daemonFixture.get();
    FindModel findModel = FindManagerTestUtils.configureFindModel("[^~]+\\Z");
    findModel.setRegularExpressions(true);

    fixture.createFile("a.java", "some text");

    findModel.setRegularExpressions(true);
    List<UsageInfo> usages = findInProject(findModel);
    assertThat(usages).hasSize(1);

    assertTrue(usages.get(0).isValid());
  }

  @Test
  public void testFindMultilineWithLeadingSpaces() {
    FindModel findModel = FindManagerTestUtils.configureFindModel("System.currentTimeMillis();\n   System.currentTimeMillis();");
    findModel.setMultiline(true);
    String fileContent = """
      System.currentTimeMillis();
         System.currentTimeMillis();

              System.currentTimeMillis();
         System.currentTimeMillis();""";
    FindResult findResult = myFindManager.findString(fileContent, 0, findModel, null);
    assertTrue(findResult.isStringFound());
    findResult = myFindManager.findString(fileContent, findResult.getEndOffset(), findModel, null);
    assertTrue(findResult.isStringFound());
  }

  @Test
  public void testRegExpMatchReplacement() throws FindManager.MalformedReplacementStringException {
    String text = "final override val\n" +
                  "      d1PrimitiveType by lazyThreadSafeIdempotentGenerator { D1PrimitiveType( typeManager = this ) }";
    String pattern = "final override val\n" +
                     "\\s+d(\\w+)PrimitiveType by lazyThreadSafeIdempotentGenerator \\{ D(\\w+)PrimitiveType\\( typeManager = this \\) \\}";
    String replacement = "";

    FindModel findModel = FindManagerTestUtils.configureFindModel(pattern);

    findModel.setRegularExpressions(true);
    findModel.setMultiline(true);

    FindResult findResult = myFindManager.findString(text, 0, findModel, null);
    assertTrue(findResult.isStringFound());
    assertEquals(replacement, myFindManager.getStringToReplace(findResult.substring(text), findModel, 0, text));
  }

  @Test
  public void testRegExpSearchDoesCheckCancelled() throws InterruptedException, ExecutionException {
    FindModel findModel = FindManagerTestUtils.configureFindModel("(x+x+)+y");
    findModel.setRegularExpressions(true);

    String text = "xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx";
    runAsyncTest(text, findModel);
    findModel.setSearchContext(FindModel.SearchContext.IN_COMMENTS);
    runAsyncTest("/*" + text + "*/", findModel);
  }

  @Test
  public void testProperInsensitiveSearchForRegExp() {
    DaemonAnalyzerFixture fixture = daemonFixture.get();
    fixture.createFile("a.java", "Цитрус цитрус");
    FindModel findModel = FindManagerTestUtils.configureFindModel("цитрус");
    findModel.setRegularExpressions(true);
    assertThat(findInProject(findModel)).hasSize(2);
  }

  @Test
  public void testProperHandlingOfEmptyLinesWhenReplacingWithRegExp() {
    doTestRegexpReplace(
      "foo\n\n\n",
      "^",
      "// ",
      "// foo\n// \n// \n");
  }

  private void runAsyncTest(String text, FindModel findModel) throws InterruptedException, ExecutionException {
    final Ref<FindResult> result = new Ref<>();
    final CountDownLatch progressStarted = new CountDownLatch(1);
    final ProgressIndicatorBase progressIndicatorBase = new ProgressIndicatorBase();
    Future<?> thread = ApplicationManager.getApplication().executeOnPooledThread(() -> ProgressManager.getInstance().runProcess(() -> {
      try {
        progressStarted.countDown();
        result.set(myFindManager.findString(text, 0, findModel, new LightVirtualFile("foo.java")));
      }
      catch (ProcessCanceledException ex) {
        result.set(new FindResultImpl());
      }
    }, progressIndicatorBase));

    progressStarted.await();
    try {
      thread.get(100, TimeUnit.MILLISECONDS);
    }
    catch (TimeoutException ignored) {
    }
    progressIndicatorBase.cancel();
    try {
      thread.get(500, TimeUnit.MILLISECONDS);
    }
    catch (TimeoutException ignored) {

    }
    assertNotNull(result.get());
    assertFalse(result.get().isStringFound());
    thread.get();
  }

  private void doTestRegexpReplace(String initialText, String searchString, String replaceString, String expectedResult) {
    DaemonAnalyzerFixture fixture = daemonFixture.get();
    Project myProject = fixture.getProject();
    fixture.configureByText(FileTypes.PLAIN_TEXT, initialText);
    FindModel model = new FindModel();
    model.setRegularExpressions(true);
    model.setStringToFind(searchString);
    model.setStringToReplace(replaceString);
    model.setPromptOnReplace(false);
    assertTrue(EdtTestUtil.runInEdtAndGet(() -> FindUtil.replace(myProject, fixture.getEditor(), 0, model)));
    assertEquals(expectedResult, fixture.getEditor().getDocument().getText());
  }

  @Test
  public void testDataContextProcessing() {
    DaemonAnalyzerFixture fixture = daemonFixture.get();
    Project myProject = fixture.getProject();
    initProject("findInPath", "src");
    VirtualFile directory = mySourceDirs[0].findFileByRelativePath("x");
    VirtualFile file = directory.findChild("dd.properties");
    assertNotNull(file);
    SearchScope scope = GlobalSearchScope.filesScope(myProject, Arrays.asList(directory));
    Module module = ModuleManager.getInstance(myProject).getModules()[0];
    String moduleName = module.getName();
    String dirName = directory.getPresentableUrl();

    FindModel model = new FindModel();
    checkContext(model, myProject, null, null, true, null, null, false);
    model.setDirectoryName("initialDirectoryName");
    model.setModuleName("initialModuleName");
    model.setProjectScope(false);
    model.setCustomScopeName("initialScopeName");

    checkContext(model, myProject, directory, module, false, dirName, moduleName, true);
    checkContext(model, myProject, directory, null, false, dirName, moduleName, false);//prev directory state
    checkContext(model, myProject, null, null, false, dirName, moduleName, false);//prev module and dir state
    model.setCustomScope(scope);
    model.setCustomScope(true);
    checkContext(model, myProject, null, null, false, dirName, moduleName, true);//prev module and dir state
  }

  private static void checkContext(FindModel model,
                                   Project project,
                                   VirtualFile directory,
                                   Module module,
                                   boolean shouldBeProjectScope,
                                   String expectedDirectoryName,
                                   String expectedModuleName,
                                   boolean shouldBeCustomScope) {
    DataContext dataContext = SimpleDataContext.builder()
      .add(CommonDataKeys.PROJECT, project)
      .add(CommonDataKeys.VIRTUAL_FILE, directory)
      .add(LangDataKeys.MODULE_CONTEXT, module)
      .build();
    ReadAction.runBlocking(() -> FindInProjectUtil.setDirectoryName(model, dataContext));
    assertEquals(shouldBeProjectScope, model.isProjectScope());
    assertEquals(expectedDirectoryName, model.getDirectoryName());
    assertEquals(expectedModuleName, model.getModuleName());
    assertEquals(shouldBeCustomScope, model.isCustomScope());
  }

  @Test
  public void testSearchInImlsIfRequestedExplicitly() {
    DaemonAnalyzerFixture fixture = daemonFixture.get();
    fixture.createFile("a.iml", "foo");
    FindModel findModel = FindManagerTestUtils.configureFindModel("foo");
    assertThat(findInProject(findModel)).isEmpty(); // skipped by default

    findModel.setFileFilter("*.iml");
    assertThat(findInProject(findModel)).hasSize(1);
  }

  @Test
  public void testSearchInDotIdeaIfRequestedExplicitly() {
    DaemonAnalyzerFixture fixture = daemonFixture.get();
    Module myModule = fixture.getModule();
    VirtualFile dotIdea = VfsTestUtil.createDir(fixture.createTempVirtualDir(), Project.DIRECTORY_STORE_FOLDER);
    fixture.createFile(myModule, dotIdea, "a.iml", "foo");
    FindModel findModel = FindManagerTestUtils.configureFindModel("foo");
    assertThat(findInProject(findModel)).isEmpty(); // skipped by default

    findModel.setDirectoryName(dotIdea.getPath());
    assertThat(findInProject(findModel)).hasSize(1);
  }

  @Test
  public void testFindInPathDoesStopAtOneHundredUsagesWhenAskedTo() {
    DaemonAnalyzerFixture fixture = daemonFixture.get();
    Project myProject = fixture.getProject();
    fixture.createFile("A.txt", StringUtil.repeat("foo ", 200));

    FindModel findModel = new FindModel();
    findModel.setWholeWordsOnly(false);
    findModel.setFromCursor(false);
    findModel.setGlobal(true);
    findModel.setMultipleFiles(true);
    findModel.setProjectScope(true);

    findModel.setStringToFind("foo");

    List<UsageInfo> result = Collections.synchronizedList(new ArrayList<>());
    Processor<UsageInfo> collector = info -> {
      if (info.equals(ContainerUtil.getLastItem(result))) {
        throw new RuntimeException("duplicate elements found");
      }
      result.add(info);
      return result.size() < 100;
    };
    FindUsagesProcessPresentation presentation = new FindUsagesProcessPresentation(FindInProjectUtil.setupViewPresentation(true, findModel));
    FindInProjectUtil.findUsages(findModel, myProject, collector, presentation);

    assertEquals(100, result.size());
  }

  @Test
  public void testFindInEditedAndNotSavedFile() {
    DaemonAnalyzerFixture fixture = daemonFixture.get();
    Project myProject = fixture.getProject();
    PsiFile file = fixture.createFile("A.txt", "foo");
    Document document = ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(file.getVirtualFile()));
    WriteCommandAction.runWriteCommandAction(myProject, () -> {
      document.insertString(document.getTextLength(), "bar");
    });
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(myProject).commitDocument(document));

    FindModel findModel = new FindModel();
    findModel.setWholeWordsOnly(false);
    findModel.setFromCursor(false);
    findModel.setGlobal(true);
    findModel.setMultipleFiles(true);
    findModel.setProjectScope(true);

    findModel.setStringToFind("bar");
    List<UsageInfo> usages = findInProject(findModel);

    assertEquals(1, usages.size());
  }
}
