// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.psi.search;

import com.intellij.JavaTestUtil;
import com.intellij.codeInsight.HeavyJavaCodeInsightFixture;
import com.intellij.ide.highlighter.JavaFileType;
import com.intellij.ide.highlighter.ModuleFileType;
import com.intellij.ide.todo.TodoConfiguration;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.module.JavaModuleType;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ex.ProjectManagerEx;
import com.intellij.openapi.projectRoots.ProjectJdkTable;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.projectRoots.impl.ProjectRootUtil;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.roots.ProjectRootManager;
import com.intellij.openapi.roots.ex.ProjectRootManagerEx;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.project.ProjectKt;
import com.intellij.psi.CommonClassNames;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFileFactory;
import com.intellij.psi.PsiFileSystemItem;
import com.intellij.psi.PsiReference;
import com.intellij.psi.impl.JavaPsiFacadeEx;
import com.intellij.psi.impl.cache.impl.id.IdIndex;
import com.intellij.psi.impl.cache.impl.id.IdIndexEntry;
import com.intellij.psi.impl.source.tree.injected.InjectedLanguageManagerImpl;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.search.PsiSearchHelper;
import com.intellij.psi.search.PsiTodoSearchHelper;
import com.intellij.psi.search.TodoAttributesUtil;
import com.intellij.psi.search.TodoPattern;
import com.intellij.psi.search.searches.ReferencesSearch;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.HeavyTestHelper;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.VfsTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ArrayUtil;
import com.intellij.util.ArrayUtilRt;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.indexing.FileBasedIndex;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.createChildData;
import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.heavyJavaCodeInsightFixture;
import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.setFileText;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.disposableFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class UpdateCacheTest {
  private static final String TEST_PROJECT_ROOT = JavaTestUtil.getJavaTestDataPath() + "/psi/search/updateCache";

  private final TestFixture<HeavyJavaCodeInsightFixture> heavyFixture = heavyJavaCodeInsightFixture(JavaTestUtil.getJavaTestDataPath());
  private final TestFixture<Disposable> testRootDisposable = disposableFixture();

  private Path myTempDir;
  private Project myProject;
  private Module myModule;
  private JavaPsiFacadeEx myJavaFacade;

  @BeforeEach
  void setUp(@TempDir Path tempDir) {
    myTempDir = tempDir;
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    myProject = fixture.getProject();
    myModule = fixture.getModule();
    myJavaFacade = fixture.getJavaFacade();
    fixture.createTestProjectStructure(TEST_PROJECT_ROOT);
  }

  private Project getProject() {
    return myProject;
  }

  private Module getModule() {
    return myModule;
  }

  @Test
  public void testFileCreation() {
    PsiDirectory root = ReadAction.computeBlocking(() -> ProjectRootUtil.getAllContentRoots(myProject) [0]);

    PsiFile file = ReadAction.computeBlocking(
      () -> PsiFileFactory.getInstance(myProject).createFileFromText("New.java", JavaFileType.INSTANCE, "class A{ Object o;}"));
    final PsiFile finalFile = file;
    file = WriteAction.computeAndWait(() -> (PsiFile)root.add(finalFile));
    assertNotNull(file);

    PsiClass objectClass = findClass(CommonClassNames.JAVA_LANG_OBJECT);
    assertNotNull(objectClass);
    checkUsages(objectClass, new String[]{"New.java"});
  }

  @Test
  public void testExternalFileCreation() throws Exception {
    VirtualFile root = ProjectRootManager.getInstance(myProject).getContentRoots()[0];

    String newFilePath = root.getPresentableUrl() + File.separatorChar + "New.java";
    FileUtil.writeToFile(new File(newFilePath), "class A{ Object o;}".getBytes(StandardCharsets.UTF_8));
    VirtualFile file = StandardFileSystems.local().refreshAndFindFileByPath(newFilePath.replace(File.separatorChar, '/'));
    IndexingTestUtil.waitUntilIndexesAreReady(myProject); // wait for indexes after VFS refresh
    assertNotNull(file);
    commitAllDocuments();

    PsiClass objectClass = findClass(CommonClassNames.JAVA_LANG_OBJECT);
    assertNotNull(objectClass);
    checkUsages(objectClass, new String[]{"New.java"});
  }

  @Test
  public void testExternalFileDeletion() {
    VirtualFile root = ProjectRootManager.getInstance(myProject).getContentRoots()[0];

    VirtualFile file = root.findChild("1.java");
    assertNotNull(file);
    VfsTestUtil.deleteFile(file);

    PsiClass stringClass = findClass("java.lang.String");
    assertNotNull(stringClass);
    checkUsages(stringClass, ArrayUtilRt.EMPTY_STRING_ARRAY);
  }

  @Test
  public void testExternalFileModification() {
    VirtualFile root = ProjectRootManager.getInstance(myProject).getContentRoots()[0];

    VirtualFile file = root.findChild("1.java");
    assertNotNull(file);
    setFileText(file, "class A{ Object o;}");
    commitAllDocuments();

    PsiClass objectClass = findClass(CommonClassNames.JAVA_LANG_OBJECT);
    assertNotNull(objectClass);
    checkUsages(objectClass, new String[]{"1.java"});
  }

  @Test
  public void testExternalFileModificationWhileProjectClosed() throws Exception {
    myProject = PlatformTestUtil.loadAndOpenProject(myTempDir.resolve("project.ipr"), testRootDisposable.get());
    myModule = createMainModule(myProject);
    Path structureDir = Files.createDirectories(myTempDir.resolve("structure"));
    HeavyTestHelper.createTestProjectStructure(myModule, TEST_PROJECT_ROOT, structureDir, true);
    commitAllDocuments();
    setUpJdk(myProject);
    InjectedLanguageManagerImpl.pushInjectors(myProject);
    myJavaFacade = JavaPsiFacadeEx.getInstanceEx(myProject);

    VirtualFile root = ProjectRootManager.getInstance(myProject).getContentRoots()[0];

    PsiClass objectClass = findClass(CommonClassNames.JAVA_LANG_OBJECT);
    assertNotNull(objectClass);
    checkUsages(objectClass, ArrayUtil.EMPTY_STRING_ARRAY);
    ensureCachesAreUpToDate();

    String projectLocation = myProject.getPresentableUrl();
    assertNotNull(projectLocation);
    PlatformTestUtil.saveProject(myProject);
    VirtualFile content = ModuleRootManager.getInstance(getModule()).getContentRoots()[0];
    Project project = myProject;
    EdtTestUtil.runInEdtAndWait(() -> ProjectManagerEx.getInstanceEx().forceCloseProject(project));
    myProject = null;
    InjectedLanguageManagerImpl.checkInjectorsAreDisposed(project);

    assertTrue(project.isDisposed(), "Project was not disposed");
    myModule = null;

    final File file = new File(root.getPath(), "1.java");
    assertTrue(file.exists());

    FileUtil.writeToFile(file, "class A{ Object o;}".getBytes(StandardCharsets.UTF_8));
    root.refresh(false, true);

    StandardFileSystems.local().refresh(false);
    Set<String> rootChildren = Stream.of(root.getChildren()).map(f -> f.getName()).collect(Collectors.toSet());
    assertTrue(rootChildren.contains("1.java"));

    myProject = PlatformTestUtil.loadAndOpenProject(Paths.get(projectLocation), testRootDisposable.get());
    InjectedLanguageManagerImpl.pushInjectors(getProject());

    myModule = createMainModule(myProject);
    setUpJdk(myProject);
    EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()); // startup activities

    PsiTestUtil.addSourceContentToRoots(getModule(), content);

    assertNotNull(myProject);
    myJavaFacade = JavaPsiFacadeEx.getInstanceEx(myProject);

    GlobalSearchScope scope = GlobalSearchScope.allScope(getProject());
    objectClass = findClass(CommonClassNames.JAVA_LANG_OBJECT);
    assertNotNull(objectClass);

    Set<String> filesWithObject = ReadAction.computeBlocking(() -> FileBasedIndex.getInstance().getContainingFiles(
        IdIndex.NAME, new IdIndexEntry("Object", true), scope)
      .stream().map(f -> f.getName()).collect(Collectors.toSet()));
    assertTrue(filesWithObject.contains("1.java"));

    checkUsages(objectClass, new String[]{"1.java"});
  }

  @Test
  public void testExternalDirCreation() throws Exception {
    VirtualFile root = ProjectRootManager.getInstance(myProject).getContentRoots()[0];

    String newFilePath = root.getPresentableUrl() + File.separatorChar + "dir" + File.separatorChar + "New.java";
    assertTrue(new File(newFilePath).getParentFile().mkdir());
    FileUtil.writeToFile(new File(newFilePath), "class A{ Object o;}".getBytes(StandardCharsets.UTF_8));
    VirtualFile file = StandardFileSystems.local().refreshAndFindFileByPath(newFilePath.replace(File.separatorChar, '/'));
    IndexingTestUtil.waitUntilIndexesAreReady(myProject); // wait for indexes after VFS refresh
    assertNotNull(file);
    commitAllDocuments();

    PsiClass objectClass = findClass(CommonClassNames.JAVA_LANG_OBJECT);
    assertNotNull(objectClass);
    checkUsages(objectClass, new String[]{"New.java"});
  }

  @Test
  public void testExternalDirDeletion() {
    VirtualFile root = ProjectRootManager.getInstance(myProject).getContentRoots()[0];

    VirtualFile file = root.findChild("aDir");
    assertNotNull(file);
    VfsTestUtil.deleteFile(file);

    PsiClass threadClass = findClass("java.lang.Thread");
    assertNotNull(threadClass);
    checkUsages(threadClass, ArrayUtilRt.EMPTY_STRING_ARRAY);
  }

  @Test
  public void testTodoConfigurationChange() {
    TodoPattern pattern = new TodoPattern("newtodo", TodoAttributesUtil.createDefault(), true);
    TodoPattern[] oldPatterns = TodoConfiguration.getInstance().getTodoPatterns();

    checkTodos(new String[]{"2.java"});

    EdtTestUtil.runInEdtAndWait(() -> {
      TodoConfiguration.getInstance().setTodoPatterns(new TodoPattern[]{pattern});
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
    });

    try{
      checkTodos(new String[]{"1.java"});
    }
    finally{
      EdtTestUtil.runInEdtAndWait(() -> {
        TodoConfiguration.getInstance().setTodoPatterns(oldPatterns);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
      });
      checkTodos(new String[]{"2.java"});
    }
  }

  @Test
  public void testAddExcludeRoot() {
    ensureCachesAreUpToDate();

    ProjectRootManagerEx rootManager = (ProjectRootManagerEx)ProjectRootManager.getInstance(myProject);
    final VirtualFile root = rootManager.getContentRoots()[0];

    final VirtualFile dir = root.findChild("aDir");

    WriteCommandAction.writeCommandAction(getProject()).run(() -> {
      VirtualFile newFile = createChildData(dir, "New.java");
      setFileText(newFile, "class A{ Exception e;} //todo");
    });

    commitAllDocuments();

    PsiTestUtil.addExcludedRoot(myModule, dir);

    PsiClass exceptionClass = findClass("java.lang.Exception");
    assertNotNull(exceptionClass);
    checkUsages(exceptionClass, new String[]{"1.java"});
    checkTodos(ArrayUtil.EMPTY_STRING_ARRAY);
  }

  @Test
  public void testRemoveExcludeRoot() {
    ProjectRootManagerEx rootManager = (ProjectRootManagerEx)ProjectRootManager.getInstance(myProject);
    final VirtualFile root = rootManager.getContentRoots()[0];

    final VirtualFile dir = root.findChild("aDir");

    PsiTestUtil.addExcludedRoot(myModule, dir);

    ensureCachesAreUpToDate();

    WriteCommandAction.writeCommandAction(getProject()).run(() -> {
      VirtualFile newFile = createChildData(dir, "New.java");
      setFileText(newFile, "class A{ Exception e;} //todo");
    });

    commitAllDocuments();

    ensureCachesAreUpToDate();

    PsiTestUtil.removeExcludedRoot(myModule, dir);

    PsiClass exceptionClass = findClass("java.lang.Exception");
    assertNotNull(exceptionClass);
    checkUsages(exceptionClass, new String[]{"1.java", "2.java", "New.java"});
    checkTodos(new String[]{"2.java", "New.java"});
  }

  @Test
  public void testAddSourceRoot() throws Exception {
    Path dir = Files.createTempDirectory(myTempDir, "");

    final VirtualFile root =
      StandardFileSystems.local().refreshAndFindFileByPath(dir.toRealPath().toString().replace(File.separatorChar, '/'));

    WriteCommandAction.writeCommandAction(getProject()).run(() -> {
      PsiTestUtil.addContentRoot(myModule, root);

      VirtualFile newFile = createChildData(root, "New.java");
      setFileText(newFile, "class A{ Exception e;} //todo");
    });

    commitAllDocuments();

    ensureCachesAreUpToDate();

    PsiTestUtil.addSourceRoot(myModule, root);

    PsiClass exceptionClass = findClass("java.lang.Exception");
    assertNotNull(exceptionClass);
    checkUsages(exceptionClass, new String[]{"1.java", "2.java", "New.java"});
    checkTodos(new String[]{"2.java", "New.java"});
  }

  @Test
  public void testRemoveSourceRoot() {
    final VirtualFile root = ModuleRootManager.getInstance(myModule).getContentRoots()[0];

    ensureCachesAreUpToDate();

    WriteCommandAction.writeCommandAction(getProject()).run(() -> {
      VirtualFile newFile = createChildData(root, "New.java");
      setFileText(newFile, "class A{ Exception e;} //todo");
    });

    commitAllDocuments();

    ensureCachesAreUpToDate();

    VirtualFile[] sourceRoots = ModuleRootManager.getInstance(myModule).getSourceRoots();
    assertEquals(1, sourceRoots.length);
    PsiTestUtil.removeSourceRoot(myModule, sourceRoots[0]);


    PsiClass exceptionClass = findClass("java.lang.Exception");
    assertNotNull(exceptionClass);
    // currently it actually finds usages by FQN due to Java PSI enabled for out-of-source java files
    // so the following check is disabled
    //checkUsages(exceptionClass, new String[]{});
    checkTodos(new String[]{"2.java", "New.java"});
  }

  @Test
  public void testAddProjectRoot() throws Exception {
    Path dir = Files.createTempDirectory(myTempDir, "");

    final VirtualFile root =
      StandardFileSystems.local().refreshAndFindFileByPath(dir.toRealPath().toString().replace(File.separatorChar, '/'));

    WriteCommandAction.writeCommandAction(getProject()).run(() -> {
      PsiTestUtil.addSourceRoot(myModule, root);

      VirtualFile newFile = createChildData(root, "New.java");
      setFileText(newFile, "class A{ Exception e;} //todo");
    });

    commitAllDocuments();

    ReadAction.runBlocking(() -> {
      PsiSearchHelper.getInstance(myProject).processAllFilesWithWord("aaa", GlobalSearchScope.allScope(myProject), psiFile -> true, true); // to initialize caches
    });

/*
    rootManager.startChange();
    rootManager.addRoot(root, ProjectRootType.PROJECT);
    rootManager.finishChange();
*/

    PsiClass exceptionClass = findClass("java.lang.Exception");
    assertNotNull(exceptionClass);
    checkUsages(exceptionClass, new String[]{"1.java", "2.java", "New.java"});
    checkTodos(new String[]{"2.java", "New.java"});
  }

  @Test
  public void testSCR6066() {
    ProjectRootManagerEx rootManager = (ProjectRootManagerEx)ProjectRootManager.getInstance(myProject);
    final VirtualFile root = rootManager.getContentRoots()[0];

    ensureCachesAreUpToDate();

    WriteCommandAction.writeCommandAction(getProject()).run(() -> {
      VirtualFile newFile = createChildData(root, "New.java");
      setFileText(newFile, "class A{ Exception e;} //todo");
    });

    commitAllDocuments();

    ensureCachesAreUpToDate();

    PsiTestUtil.addExcludedRoot(myModule, root);

    PsiClass exceptionClass = findClass("java.lang.Exception");
    assertNotNull(exceptionClass);
    checkUsages(exceptionClass, ArrayUtil.EMPTY_STRING_ARRAY);
    checkTodos(ArrayUtil.EMPTY_STRING_ARRAY);
  }

  private PsiClass findClass(String qualifiedName) {
    return ReadAction.computeBlocking(() -> myJavaFacade.findClass(qualifiedName, GlobalSearchScope.allScope(getProject())));
  }

  private void commitAllDocuments() {
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(myProject).commitAllDocuments());
  }

  private void checkUsages(PsiElement element, @NonNls String[] expectedFiles){
    List<String> fileNames = ReadAction.computeBlocking(() -> {
      PsiReference[] refs = ReferencesSearch.search(element, GlobalSearchScope.projectScope(myProject), false).toArray(
        PsiReference.EMPTY_ARRAY);

      List<PsiFile> files = new ArrayList<>();
      for (PsiReference ref : refs) {
        PsiFile file = ref.getElement().getContainingFile();
        if (!files.contains(file)) {
          files.add(file);
        }
      }
      Collections.sort(files, Comparator.comparing(PsiFileSystemItem::getName));
      return ContainerUtil.map(files, PsiFileSystemItem::getName);
    });

    assertEquals(expectedFiles.length, fileNames.size(), Arrays.toString(expectedFiles) + ".length != " + fileNames + ".size()");

    Arrays.sort(expectedFiles);

    for(int i = 0; i < expectedFiles.length; i++){
      String name = expectedFiles[i];
      assertEquals(name, fileNames.get(i));
    }
  }

  private void checkTodos(@NonNls String[] expectedFiles) {
    List<String> names = new ArrayList<>();
    ReadAction.runBlocking(() -> {
      PsiTodoSearchHelper.getInstance(myProject).processFilesWithTodoItems(o -> {
        names.add(o.getName());
        return true;
      });
    });
    assertEquals(expectedFiles.length, names.size());

    Collections.sort(names);
    Arrays.sort(expectedFiles);
    assertEquals(Arrays.asList(expectedFiles), names);
  }

  private void ensureCachesAreUpToDate() {
    ReadAction.runBlocking(() -> {
      FileBasedIndex.getInstance().ensureUpToDate(IdIndex.NAME, myProject, GlobalSearchScope.allScope(myProject));
    });
  }

  /**
   * Creates the main module of {@code project}, as {@code setUpModule} of a heavy JUnit 3 test does.
   * It is a Java module with the name of the project, in the project directory.
   */
  private static @NotNull Module createMainModule(@NotNull Project project) {
    Path moduleFile = ProjectKt.getStateStore(project).getProjectBasePath().resolve(project.getName() + ModuleFileType.DOT_DEFAULT_EXTENSION);
    Module module = WriteAction.computeAndWait(
      () -> ModuleManager.getInstance(project).newModule(moduleFile, JavaModuleType.getModuleType().getId()));
    IndexingTestUtil.waitUntilIndexesAreReady(project);
    return module;
  }

  /**
   * Adds the mock JDK 1.7 to the JDK table until {@code project} closes, and sets it for each module.
   * It is {@code setUpJdk} of a heavy JUnit 3 test.
   */
  private static void setUpJdk(@NotNull Project project) {
    Sdk jdk = IdeaTestUtil.getMockJdk17();
    WriteAction.runAndWait(() -> ProjectJdkTable.getInstance().addJdk(jdk, project));
    for (Module module : ModuleManager.getInstance(project).getModules()) {
      ModuleRootModificationUtil.setModuleSdk(module, jdk);
    }
  }
}
