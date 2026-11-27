// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.util.indexing;

import com.intellij.find.ngrams.TrigramIndex;
import com.intellij.ide.highlighter.JavaFileType;
import com.intellij.ide.scratch.ScratchRootType;
import com.intellij.ide.scratch.ScratchesSearchScope;
import com.intellij.idea.IJIgnore;
import com.intellij.java.index.StringIndex;
import com.intellij.lang.LanguageParserDefinitions;
import com.intellij.lang.ParserDefinition;
import com.intellij.lang.java.JavaLanguage;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.command.impl.UndoManagerImpl;
import com.intellij.openapi.command.undo.UndoManager;
import com.intellij.openapi.diagnostic.DefaultLogger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.impl.CurrentEditorProvider;
import com.intellij.openapi.fileEditor.impl.FileDocumentManagerImpl;
import com.intellij.openapi.fileTypes.ExactFileNameMatcher;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.fileTypes.PlainTextLanguage;
import com.intellij.openapi.module.JavaModuleType;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.impl.scopes.ModuleWithDependentsScope;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ContentIterator;
import com.intellij.openapi.roots.impl.FilePropertyPusher;
import com.intellij.openapi.roots.impl.JavaLanguageLevelPusher;
import com.intellij.openapi.util.Computable;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.RecursionManager;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.vfs.VirtualFileVisitor;
import com.intellij.openapi.vfs.VirtualFileWithId;
import com.intellij.openapi.vfs.limits.FileSizeLimit;
import com.intellij.openapi.vfs.newvfs.impl.VirtualFileSystemEntry;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.psi.FilePropertyKey;
import com.intellij.psi.FileViewProvider;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiElementFactory;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiIdentifier;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiPlainTextFile;
import com.intellij.psi.codeStyle.CodeStyleManager;
import com.intellij.psi.impl.PsiDocumentManagerEx;
import com.intellij.psi.impl.PsiManagerEx;
import com.intellij.psi.impl.cache.impl.id.IdIndex;
import com.intellij.psi.impl.cache.impl.id.IdIndexEntry;
import com.intellij.psi.impl.java.JavaFunctionalExpressionIndex;
import com.intellij.psi.impl.java.stubs.index.JavaStubIndexKeys;
import com.intellij.psi.impl.search.JavaNullMethodArgumentIndex;
import com.intellij.psi.impl.source.JavaFileElementType;
import com.intellij.psi.impl.source.PostprocessReformattingAspect;
import com.intellij.psi.impl.source.PsiFileImpl;
import com.intellij.psi.impl.source.PsiFileWithStubSupport;
import com.intellij.psi.impl.source.PsiJavaFileImpl;
import com.intellij.psi.search.EverythingGlobalScope;
import com.intellij.psi.search.FileTypeIndex;
import com.intellij.psi.search.FilenameIndex;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.search.PsiSearchHelper;
import com.intellij.psi.search.UsageSearchContext;
import com.intellij.psi.search.impl.VirtualFileEnumeration;
import com.intellij.psi.stubs.ObjectStubTree;
import com.intellij.psi.stubs.PsiFileStub;
import com.intellij.psi.stubs.StubIndex;
import com.intellij.psi.stubs.StubIndexImpl;
import com.intellij.psi.stubs.StubTree;
import com.intellij.psi.stubs.StubTreeLoader;
import com.intellij.psi.stubs.StubUpdatingIndex;
import com.intellij.psi.util.CachedValue;
import com.intellij.psi.util.CachedValueProvider;
import com.intellij.psi.util.CachedValuesManager;
import com.intellij.psi.util.PsiModificationTracker;
import com.intellij.testFramework.DumbModeTestUtils;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.SkipSlowTestLocally;
import com.intellij.testFramework.VfsTestUtil;
import com.intellij.testFramework.builders.JavaModuleFixtureBuilder;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.CommonProcessors;
import com.intellij.util.FileContentUtilCore;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.Processor;
import com.intellij.util.indexing.DumbModeAccessType;
import com.intellij.util.indexing.FileBasedIndex;
import com.intellij.util.indexing.FileBasedIndexImpl;
import com.intellij.util.indexing.FileContent;
import com.intellij.util.indexing.ID;
import com.intellij.util.indexing.IndexUpToDateCheckIn;
import com.intellij.util.indexing.IndexingFlag;
import com.intellij.util.indexing.StorageException;
import com.intellij.util.indexing.UpdatableIndex;
import com.intellij.util.indexing.dependencies.FileIndexingStamp;
import com.intellij.util.indexing.dependencies.IndexingRequestToken;
import com.intellij.util.indexing.dependencies.IsFileChangedResult;
import com.intellij.util.indexing.dependencies.ProjectIndexingDependenciesService;
import com.intellij.util.indexing.dependencies.ScanningRequestToken;
import com.intellij.util.indexing.events.IndexedFilesListener;
import com.intellij.util.indexing.impl.IndexDebugProperties;
import com.intellij.util.indexing.impl.MapIndexStorage;
import com.intellij.util.indexing.impl.MapReduceIndex;
import com.intellij.util.indexing.impl.UpdatableValueContainer;
import com.intellij.util.indexing.impl.forward.IntForwardIndex;
import com.intellij.util.indexing.impl.storage.VfsAwareMapIndexStorage;
import com.intellij.util.indexing.impl.storage.VfsAwareMapReduceIndex;
import com.intellij.util.io.CaseInsensitiveEnumeratorStringDescriptor;
import com.intellij.util.io.EnumeratorStringDescriptor;
import com.intellij.util.io.PersistentMapImpl;
import com.intellij.util.ref.GCUtil;
import com.intellij.util.ref.GCWatcher;
import com.intellij.workspaceModel.ide.impl.WorkspaceEntityLifecycleSupporterUtils;
import com.siyeh.ig.JavaOverridingMethodUtil;
import org.intellij.lang.annotations.Language;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.plugins.groovy.GroovyFileType;
import org.jetbrains.plugins.groovy.GroovyLanguage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaProjectBuilderCodeInsightFixture;
import static com.intellij.testFramework.TestLoggerKt.assertNoErrorLogged;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@SkipSlowTestLocally
@TestApplication
public class IndexTest {
  private final String testName;
  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture;

  IndexTest(TestInfo testInfo) {
    String methodName = testInfo.getTestMethod().orElseThrow().getName();
    testName = PlatformTestUtil.getTestName(methodName, false);
    codeInsightFixture = javaProjectBuilderCodeInsightFixture(PathManager.getHomePath(), (projectBuilder, fixture) -> {
      JavaModuleFixtureBuilder<?> moduleBuilder = projectBuilder.addModule(JavaModuleFixtureBuilder.class);
      moduleBuilder.addSourceContentRoot(fixture.getTempDirPath());
      if (methodName.equals("test_indexed_state_for_file_without_content_requiring_indices")) {
        // should add file to test dire as soon as possible
        String otherRoot = fixture.getTempDirPath() + "/otherRoot";
        assertTrue(new File(otherRoot).mkdirs());

        File exe = new File(otherRoot, "intellij.exe");
        try {
          assertTrue(exe.createNewFile());
          FileUtil.writeToFile(exe, new byte[]{1, 2, 3, 22});// convince IDEA it's binary
        }
        catch (IOException e) {
          throw new UncheckedIOException(e);
        }
        // detect the file type before the scanning
        VirtualFile exeFile = VfsUtil.findFileByIoFile(exe, true);
        assertNotNull(exeFile);
        exeFile.getFileType();
        moduleBuilder.addSourceContentRoot(otherRoot);
      }
    });
  }

  @BeforeEach
  void setUp() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    IdeaTestUtil.setProjectLanguageLevel(myFixture.getProject(), LanguageLevel.JDK_1_6);
    ((PsiDocumentManagerEx)PsiDocumentManager.getInstance(myFixture.getProject())).disableBackgroundCommit(myFixture.getTestRootDisposable());
  }

  private Project getProject() {
    return codeInsightFixture.get().getProject();
  }

  private PsiManagerEx getPsiManager() {
    return PsiManagerEx.getInstanceEx(getProject());
  }

  private PsiElementFactory getElementFactory() {
    return JavaPsiFacade.getElementFactory(getProject());
  }

  private Module getModule() {
    return codeInsightFixture.get().getModule();
  }

  private static VirtualFile virtualFileOf(PsiElement element) {
    return ReadAction.computeBlocking(() -> element.getContainingFile().getVirtualFile());
  }

  private static Document getDocument(VirtualFile file) {
    return ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(file));
  }

  private long indexStamp(ID<?, ?> indexId) {
    return ReadAction.computeBlocking(() -> FileBasedIndex.getInstance().getIndexModificationStamp(indexId, getProject()));
  }

  private long classShortNamesStubIndexStamp() {
    return ReadAction.computeBlocking(
      () -> ((StubIndexImpl)StubIndex.getInstance()).getIndexModificationStamp(JavaStubIndexKeys.CLASS_SHORT_NAMES, getProject()));
  }

  @Test
  public void testUpdate() throws StorageException, IOException {
    StringIndex index = createIndex(testName, new EnumeratorStringDescriptor(), false);

    try {
      // build index
      index.update("com/ppp/a.java", "a b c d");
      index.update("com/ppp/b.java", "a b g h");
      index.update("com/ppp/c.java", "a z f");
      index.update("com/ppp/d.java", "a a u y z");
      index.update("com/ppp/e.java", "a n chj e c d");

      assertDataEquals(index.getFilesByWord("a"), "com/ppp/a.java", "com/ppp/b.java", "com/ppp/c.java", "com/ppp/d.java", "com/ppp/e.java");
      assertDataEquals(index.getFilesByWord("b"), "com/ppp/a.java", "com/ppp/b.java");
      assertDataEquals(index.getFilesByWord("c"), "com/ppp/a.java", "com/ppp/e.java");
      assertDataEquals(index.getFilesByWord("d"), "com/ppp/a.java", "com/ppp/e.java");
      assertDataEquals(index.getFilesByWord("g"), "com/ppp/b.java");
      assertDataEquals(index.getFilesByWord("h"), "com/ppp/b.java");
      assertDataEquals(index.getFilesByWord("z"), "com/ppp/c.java", "com/ppp/d.java");
      assertDataEquals(index.getFilesByWord("f"), "com/ppp/c.java");
      assertDataEquals(index.getFilesByWord("u"), "com/ppp/d.java");
      assertDataEquals(index.getFilesByWord("y"), "com/ppp/d.java");
      assertDataEquals(index.getFilesByWord("n"), "com/ppp/e.java");
      assertDataEquals(index.getFilesByWord("chj"), "com/ppp/e.java");
      assertDataEquals(index.getFilesByWord("e"), "com/ppp/e.java");

      // update index
      index.update("com/ppp/d.java", "a u y z");
      assertDataEquals(index.getFilesByWord("a"), "com/ppp/a.java", "com/ppp/b.java", "com/ppp/c.java", "com/ppp/d.java", "com/ppp/e.java");
      index.update("com/ppp/d.java", "u y z");
      assertDataEquals(index.getFilesByWord("a"), "com/ppp/a.java", "com/ppp/b.java", "com/ppp/c.java", "com/ppp/e.java");
      index.update("com/ppp/d.java", "a a a u y z");
      assertDataEquals(index.getFilesByWord("a"), "com/ppp/a.java", "com/ppp/b.java", "com/ppp/c.java", "com/ppp/d.java", "com/ppp/e.java");

      index.update("com/ppp/e.java", "a n chj e c d z");
      assertDataEquals(index.getFilesByWord("z"), "com/ppp/c.java", "com/ppp/d.java", "com/ppp/e.java");

      index.update("com/ppp/b.java", null);
      assertDataEquals(index.getFilesByWord("a"), "com/ppp/a.java", "com/ppp/c.java", "com/ppp/d.java", "com/ppp/e.java");
      assertDataEquals(index.getFilesByWord("b"), "com/ppp/a.java");
      assertDataEquals(index.getFilesByWord("g"));
      assertDataEquals(index.getFilesByWord("h"));
    }
    finally {
      index.dispose();
    }
  }

  @Test
  public void testUpdateWithCustomEqualityPolicy() throws IOException, StorageException {
    StringIndex index = createIndex(testName, new CaseInsensitiveEnumeratorStringDescriptor(), false);
    try {
      index.update("a.java", "x");
      assertDataEquals(index.getFilesByWord("x"), "a.java");
      assertDataEquals(index.getFilesByWord("X"), "a.java");

      index.update("b.java", "y");
      assertDataEquals(index.getFilesByWord("y"), "b.java");
      index.update("c.java", "Y");
      assertDataEquals(index.getFilesByWord("y"), "b.java", "c.java");
    }
    finally {
      index.dispose();
    }
  }

  private static StringIndex createIndex(String testName, EnumeratorStringDescriptor keyDescriptor, boolean readOnly) throws IOException {
    File storageFile = FileUtil.createTempFile("index_test", "storage");
    File metaIndexFile = FileUtil.createTempFile("index_test_inputs", "storage");
    VfsAwareMapIndexStorage<String, String> indexStorage =
      new VfsAwareMapIndexStorage<>(storageFile.toPath(), keyDescriptor, new EnumeratorStringDescriptor(), 16 * 1024, readOnly);
    return new StringIndex(testName, indexStorage, metaIndexFile, !readOnly);
  }

  @SafeVarargs
  private static <T> void assertDataEquals(List<T> actual, T... expected) {
    assertThat(actual).containsExactlyInAnyOrder(expected);
  }

  @Test
  public void testCollectedPsiWithChangedDocument() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    VirtualFile vFile = virtualFileOf(myFixture.addClass("class Foo {}"));

    assertNotNull(findClass("Foo"));
    PsiFile psiFile = ReadAction.computeBlocking(() -> getPsiManager().findFile(vFile));
    assertNotNull(psiFile);

    Document document = getDocument(vFile);
    WriteCommandAction.runWriteCommandAction(getProject(), () -> document.deleteString(0, document.getTextLength()));
    assertNotNull(findClass("Foo"));

    PsiClass foo = findClass("Foo");
    assertNotNull(foo);
    assertTrue(ReadAction.computeBlocking(() -> foo.isValid()));
    assertEquals("class Foo {}", ReadAction.computeBlocking(() -> foo.getText()));
    assertTrue(ReadAction.computeBlocking(() -> foo.isValid()));

    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(getProject()).commitAllDocuments());
    assertNull(findClass("Foo"));
  }

  @Test
  public void testCollectedPsiWithDocumentChangedCommittedAndChangedAgain() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    VirtualFile vFile = virtualFileOf(myFixture.addClass("class Foo {}"));

    assertNotNull(findClass("Foo"));
    PsiFile psiFile = ReadAction.computeBlocking(() -> getPsiManager().findFile(vFile));
    assertNotNull(psiFile);

    Document document = getDocument(vFile);
    WriteCommandAction.runWriteCommandAction(getProject(), () -> document.deleteString(0, document.getTextLength()));
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(getProject()).commitAllDocuments());
    WriteCommandAction.runWriteCommandAction(getProject(), () -> document.insertString(0, " "));

    PsiClass foo = findClass("Foo");
    assertNull(foo);
  }

  private PsiClass findClass(String name) {
    return ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(getProject()).findClass(name, GlobalSearchScope.allScope(getProject())));
  }

  @Test
  public void testSavedUncommittedDocument() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    VirtualFile vFile = myFixture.addFileToProject("Foo.java", "").getVirtualFile();

    assertNull(findClass("Foo"));
    PsiFile psiFile = ReadAction.computeBlocking(() -> getPsiManager().findFile(vFile));
    assertNotNull(psiFile);

    long count = getPsiManager().getModificationTracker().getModificationCount();

    Document document = getDocument(vFile);
    WriteCommandAction.runWriteCommandAction(getProject(), () -> document.insertString(0, "class Foo {}"));
    EdtTestUtil.runInEdtAndWait(() -> FileDocumentManager.getInstance().saveDocument(document));

    assertEquals(count, getPsiManager().getModificationTracker().getModificationCount());
    assertNull(findClass("Foo"));

    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(getProject()).commitAllDocuments());
    assertNotNull(findClass("Foo"));
    assertNotNull(ReadAction.computeBlocking(() -> findClass("Foo").getText()));
    // if Foo exists now, mod count should be different
    assertTrue(count != getPsiManager().getModificationTracker().getModificationCount());
  }

  @Test
  public void testPersistentChangeAffectsDocument() throws IOException {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiFile psiFile = myFixture.addFileToProject("Foo.java", "class Foo {}");
    VirtualFile vFile = psiFile.getVirtualFile();

    long stamp = indexStamp(StubUpdatingIndex.INDEX_ID);

    WriteCommandAction.runWriteCommandAction(getProject(),
                                             (Computable<PsiElement>)() -> CodeStyleManager.getInstance(getProject()).reformat(psiFile));

    EdtTestUtil.runInEdtAndWait(() -> PostprocessReformattingAspect.getInstance(getProject()).doPostponedFormatting());
    WriteCommandAction.runWriteCommandAction(getProject(), () -> PsiManager.getInstance(getProject()).reloadFromDisk(psiFile));

    assertEquals(stamp, indexStamp(StubUpdatingIndex.INDEX_ID));

    EdtTestUtil.runInEdtAndWait(() -> FileContentUtilCore.reparseFiles(Collections.singletonList(vFile)));

    StubTree stubTree = ReadAction.computeBlocking(() -> {
      FileViewProvider provider = PsiManager.getInstance(getProject()).findViewProvider(vFile);
      return ((PsiFileImpl)provider.getPsi(provider.getBaseLanguage())).getGreenStubTree();
    });

    WriteAction.runAndWait(() -> VfsUtil.saveText(vFile, "class Bar {}"));

    assertNotNull(findClass("Foo"));
  }

  @Test
  public void testPersistentChangeAffectsUnsavedDocument() throws IOException {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiFile psiFile = myFixture.addFileToProject("Foo.java", "class Foo {}");
    VirtualFile vFile = psiFile.getVirtualFile();

    Document document = getDocument(vFile);
    WriteCommandAction.runWriteCommandAction(getProject(), () -> document.insertString(0, "class f {}"));
    WriteCommandAction.runWriteCommandAction(getProject(), () -> PsiManager.getInstance(getProject()).reloadFromDisk(psiFile));
    assertNotNull(findClass("Foo"));
    WriteAction.runAndWait(() -> VfsUtil.saveText(vFile, "class x {}"));
    WriteCommandAction.runWriteCommandAction(getProject(), () -> document.insertString(0, "class a {}"));
    GCUtil.tryGcSoftlyReachableObjects();
    assertNotNull(findClass("Foo"));
  }

  @Test
  public void testSkipUnknownFileTypes() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    VirtualFile vFile = myFixture.addFileToProject("Foo.test", "Foo").getVirtualFile();
    assertEquals(PlainTextFileType.INSTANCE, vFile.getFileType());
    PsiSearchHelper helper = PsiSearchHelper.getInstance(getProject());
    assertThat(ReadAction.computeBlocking(() -> helper.findFilesWithPlainTextWords("Foo"))).hasSize(1);

    Document document = getDocument(vFile);
    //todo should file type be changed silently without events?
    //assertEquals(UnknownFileType.INSTANCE, vFile.getFileType());

    PsiFile file = ReadAction.computeBlocking(() -> PsiDocumentManager.getInstance(getProject()).getPsiFile(document));
    assertInstanceOf(PsiPlainTextFile.class, file);
    assertEquals("Foo", ReadAction.computeBlocking(() -> file.getText()));

    assertThat(ReadAction.computeBlocking(() -> helper.findFilesWithPlainTextWords("Foo"))).hasSize(1);

    WriteCommandAction.runWriteCommandAction(getProject(), () -> {
      document.insertString(0, " ");
      assertEquals("Foo", file.getText());
      assertThat(helper.findFilesWithPlainTextWords("Foo")).hasSize(1);

      FileDocumentManager.getInstance().saveDocument(document);
      assertEquals("Foo", file.getText());
      assertThat(helper.findFilesWithPlainTextWords("Foo")).hasSize(1);

      PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
      assertEquals(" Foo", file.getText());
      assertThat(helper.findFilesWithPlainTextWords("Foo")).hasSize(1);
    });
  }

  @Test
  public void testUndoToFileContentForUnsavedCommittedDocument() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    VirtualFile vFile = virtualFileOf(myFixture.addClass("class Foo {}"));
    EdtTestUtil.runInEdtAndWait(() -> ((VirtualFileSystemEntry)vFile).setModificationStamp(0));// as unchanged file

    Document document = getDocument(vFile);
    assertNotNull(document);
    assertEquals(0, document.getModificationStamp());
    assertNotNull(findClass("Foo"));

    WriteCommandAction.runWriteCommandAction(getProject(), () -> {
      document.insertString(0, "import Bar;\n");
      PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
      assertNotNull(findClass("Foo"));
    });

    UndoManager undoManager = UndoManager.getInstance(getProject());
    FileEditor selectedEditor = EdtTestUtil.runInEdtAndGet(() -> FileEditorManager.getInstance(getProject()).openFile(vFile, false)[0]);
    ((UndoManagerImpl)undoManager).setOverriddenEditorProvider(new CurrentEditorProvider() {
      @Override
      public FileEditor getCurrentEditor(@Nullable Project project) {
        return selectedEditor;
      }
    });

    assertTrue(EdtTestUtil.runInEdtAndGet(() -> undoManager.isUndoAvailable(selectedEditor)));
    EdtTestUtil.runInEdtAndWait(() -> {
      FileDocumentManager.getInstance().saveDocument(document);
      undoManager.undo(selectedEditor);
    });

    assertNotNull(findClass("Foo"));
  }

  @Test
  public void test_rename_unsaved_file() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiFile psiFile = myFixture.addFileToProject("Foo.java", "class Foo {}");
    GlobalSearchScope scope = GlobalSearchScope.allScope(getProject());

    assertEquals(0, FileDocumentManager.getInstance().getUnsavedDocuments().length);

    WriteCommandAction.runWriteCommandAction(getProject(),
                                             (Computable<PsiElement>)() -> ((PsiJavaFile)psiFile).getImportList()
                                               .add(getElementFactory().createImportStatementOnDemand("java.io")));

    GCUtil.tryGcSoftlyReachableObjects();

    assertNotNull(ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(getProject()).findClass("Foo", scope)));

    assertNull(ReadAction.computeBlocking(() -> getPsiManager().getFileManagerEx().getCachedDirectory(psiFile.getVirtualFile().getParent())));
    WriteCommandAction.runWriteCommandAction(getProject(), () -> {
      assertEquals(psiFile.setName("Foo1.java"), psiFile);
    });

    assertTrue(FileDocumentManager.getInstance().getUnsavedDocuments().length > 0);
    assertNotNull(ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(getProject()).findClass("Foo", scope)));
  }

  @Test
  public void test_rename_dir_with_unsaved_file() throws IOException {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiFile psiFile = myFixture.addFileToProject("foo/Foo.java", "package pkg; class Foo {}");
    GlobalSearchScope scope = GlobalSearchScope.allScope(getProject());

    assertEquals(0, FileDocumentManager.getInstance().getUnsavedDocuments().length);

    WriteCommandAction.runWriteCommandAction(getProject(), (Computable<PsiElement>)() ->
      ((PsiJavaFile)psiFile).getImportList().add(getElementFactory().createImportStatementOnDemand("java.io")));

    GCUtil.tryGcSoftlyReachableObjects();

    assertNotNull(ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(getProject()).findClass("pkg.Foo", scope)));

    VirtualFile dir = psiFile.getVirtualFile().getParent();
    assertNull(ReadAction.computeBlocking(() -> getPsiManager().getFileManagerEx().getCachedDirectory(dir)));
    WriteAction.runAndWait(() -> dir.rename(this, "bar"));

    assertTrue(FileDocumentManager.getInstance().getUnsavedDocuments().length > 0);
    assertNotNull(ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(getProject()).findClass("pkg.Foo", scope)));
  }

  @Test
  public void test_language_level_change() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiFile psiFile = myFixture.addFileToProject("Foo.java", "class Foo {}");
    GlobalSearchScope scope = GlobalSearchScope.allScope(getProject());

    WriteCommandAction.runWriteCommandAction(getProject(),
                                             (Computable<PsiElement>)() -> psiFile.add(getElementFactory().createEnum("SomeEnum")));

    WriteCommandAction.runWriteCommandAction(getProject(),
                                             (Computable<PsiElement>)() -> CodeStyleManager.getInstance(getProject()).reformat(psiFile));
    assertNotNull(ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(getProject()).findClass("Foo", scope)));

    long stamp = indexStamp(StubUpdatingIndex.INDEX_ID);

    IdeaTestUtil.setModuleLanguageLevel(myFixture.getModule(), LanguageLevel.JDK_1_3);

    assertNotNull(ReadAction.computeBlocking(() -> ((PsiJavaFile)psiFile).getImportList().getNode()));

    assertTrue(stamp != indexStamp(StubUpdatingIndex.INDEX_ID));
  }

  @Test
  public void test_rename_file_with_indexed_associated_unsaved_document_don_t_lost_its_data() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    LanguageLevel level = LanguageLevel.HIGHEST;
    IdeaTestUtil.setModuleLanguageLevel(myFixture.getModule(), level);
    PsiFile psiFile = myFixture.addFileToProject("Foo.java", "class Foo {}");

    VirtualFile file = psiFile.getVirtualFile();
    GlobalSearchScope scope = GlobalSearchScope.allScope(getProject());

    EdtTestUtil.runInEdtAndWait(() -> {
      PostprocessReformattingAspect.getInstance(getProject()).doPostponedFormatting();
      PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
    });
    FileViewProvider vp1 = ReadAction.computeBlocking(() -> PsiManager.getInstance(getProject()).findViewProvider(file));
    WriteCommandAction.runWriteCommandAction(getProject(), (Computable<PsiElement>)() -> {
      return CodeStyleManager.getInstance(getProject()).reformat(vp1.getPsi(vp1.getBaseLanguage()));
    });

    EdtTestUtil.runInEdtAndWait(() -> {
      PostprocessReformattingAspect.getInstance(getProject()).doPostponedFormatting();
      FileContentUtilCore.reparseFiles(Collections.singletonList(file));
    });

    ReadAction.runBlocking(() -> {
      FileViewProvider vp2 = PsiManager.getInstance(getProject()).findViewProvider(file);
      ((PsiFileImpl)vp2.getPsi(vp2.getBaseLanguage())).getGreenStubTree();
    });

    EdtTestUtil.runInEdtAndWait(() -> {
      PostprocessReformattingAspect.getInstance(getProject()).doPostponedFormatting();
      FileContentUtilCore.reparseFiles(Collections.singletonList(file));

      PostprocessReformattingAspect.getInstance(getProject()).doPostponedFormatting();
    });
    IdeaTestUtil.setModuleLanguageLevel(myFixture.getModule(), level);

    assertNotNull(ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(getProject()).findClass("Foo", scope)));
  }

  @Test
  public void test_language_level_change2() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiFile psiFile = myFixture.addFileToProject("Foo.java", "class Foo {}");
    VirtualFile vFile = psiFile.getVirtualFile();
    GlobalSearchScope scope = GlobalSearchScope.allScope(getProject());

    WriteCommandAction.runWriteCommandAction(getProject(),
                                             (Computable<PsiElement>)() -> psiFile.add(getElementFactory().createEnum("SomeEnum")));

    WriteCommandAction.runWriteCommandAction(getProject(),
                                             (Computable<PsiElement>)() -> CodeStyleManager.getInstance(getProject()).reformat(psiFile));
    EdtTestUtil.runInEdtAndWait(() -> PostprocessReformattingAspect.getInstance(getProject()).doPostponedFormatting());

    assertNotNull(ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(getProject()).findClass("Foo", scope)));

    IdeaTestUtil.setModuleLanguageLevel(myFixture.getModule(), LanguageLevel.JDK_1_3);
    assertNotNull(ReadAction.computeBlocking(() -> ((PsiJavaFile)getPsiManager().findFile(vFile)).getImportList().getNode()));

    GCUtil.tryGcSoftlyReachableObjects();
    assertNotNull(ReadAction.computeBlocking(() -> ((PsiJavaFile)getPsiManager().findFile(vFile)).getImportList().getNode()));
  }

  @Test
  public void test_unknown_file_type_in_stubs() throws IOException {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    VirtualFile vFile = myFixture.addFileToProject("Foo.java", "").getVirtualFile();
    Document document = getDocument(vFile);
    WriteCommandAction.runWriteCommandAction(getProject(), () -> document.setText("class Foo {}"));
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(getProject()).commitAllDocuments());
    assertNotNull(findClass("Foo"));

    WriteAction.runAndWait(() -> vFile.rename(null, "Foo1"));
    assertNull(findClass("Foo"));
  }

  @Test
  public void test_uncommitted_saved_document_2() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiFile file = myFixture.addFileToProject("a.java", "class Foo {}");
    WriteCommandAction.runWriteCommandAction(getProject(), () -> {
      assertNotNull(findClass("Foo"));
      file.getViewProvider().getDocument().setText("");
      PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
      file.getViewProvider().getDocument().setText("class Foo {}");
      FileDocumentManager.getInstance().saveAllDocuments();
      assertNull(findClass("Foo"));
    });
  }

  @Test
  public void test_plain_text_file_type_in_stubs() throws IOException {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    VirtualFile vFile = myFixture.addFileToProject("Foo.java", "class Bar {}").getVirtualFile();
    assertNotNull(findClass("Bar"));
    Document document = getDocument(vFile);
    WriteCommandAction.runWriteCommandAction(getProject(), () -> document.setText("class Foo {}"));
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(getProject()).commitAllDocuments());
    assertNotNull(findClass("Foo"));
    assertNull(findClass("Bar"));

    WriteAction.runAndWait(() -> vFile.rename(null, "Foo1"));
    assertNull(findClass("Foo"));
    assertNull(findClass("Bar"));
  }

  @Test
  public void test_changing_a_file_without_psi_makes_the_document_committed_and_updates_index() throws IOException {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiFile psiFile = myFixture.addFileToProject("Foo.java", "class Foo {}");
    VirtualFile vFile = psiFile.getVirtualFile();
    GlobalSearchScope scope = GlobalSearchScope.allScope(getProject());
    Document document = getDocument(vFile);
    assertNotNull(document);

    WriteCommandAction.runWriteCommandAction(getProject(), () -> document.setText("import zoo.Zoo; class Foo1 {}"));
    assertTrue(ReadAction.computeBlocking(() -> PsiDocumentManager.getInstance(getProject()).getUncommittedDocuments()).length > 0);

    EdtTestUtil.runInEdtAndWait(() -> {
      FileDocumentManager.getInstance().saveAllDocuments();
      PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
    });

    //Let's help GC, even in interpreter mode
    //noinspection UnusedAssignment
    psiFile = null;

    var watcher = GCWatcher.tracking(ReadAction.computeBlocking(() -> getPsiManager().getFileManager().getCachedPsiFile(vFile)));
    watcher.ensureCollectedWithinTimeout(5_000, () -> EdtTestUtil.runInEdtAndWait(PlatformTestUtil::dispatchAllInvocationEventsInIdeEventQueue));
    assertNull(ReadAction.computeBlocking(() -> getPsiManager().getFileManager().getCachedPsiFile(vFile)));

    WriteAction.runAndWait(() -> VfsUtil.saveText(vFile, "class Foo3 {}"));

    assertTrue(ReadAction.computeBlocking(() -> PsiDocumentManager.getInstance(getProject()).isCommitted(document)));
    assertEquals(0, ReadAction.computeBlocking(() -> PsiDocumentManager.getInstance(getProject()).getUncommittedDocuments()).length);

    assertNotNull(ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(getProject()).findClass("Foo3", scope)));
  }

  @Test
  public void test_rename_file_invalidates_indices_in_right_order() throws IOException {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    GlobalSearchScope scope = GlobalSearchScope.allScope(getProject());

    for (int i = 0; i < 100; i++) {
      VirtualFile file =
        myFixture.addFileToProject("foo/Foo" + i + ".java", "package foo; class Foo" + i + " {}").getVirtualFile();
      String qName = "foo.Foo" + i;
      assertNotNull(ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(getProject()).findClass(qName, scope)));
      String newName = "Bar" + i + ".java";
      WriteCommandAction.runWriteCommandAction(getProject(), (ThrowableComputable<?, IOException>)() -> {
        file.rename(this, newName);
        return null;
      });
      assertNotNull(ReadAction.computeBlocking(() -> JavaPsiFacade.getInstance(getProject()).findClass(qName, scope)));
    }
  }

  @Test
  public void test_no_index_stamp_update_when_no_change() throws IOException {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    Project project = getProject();

    VirtualFile vFile = virtualFileOf(myFixture.addClass("class Foo {}"));
    long stamp = indexStamp(IdIndex.NAME);
    //assertIsIndexed(vFile) FIXME-ank: not indexed, because indexing changes file's modCounter

    WriteAction.runAndWait(() -> VfsUtil.saveText(vFile, "Foo class"));
    IndexingRequestToken indexingRequest = project.getService(ProjectIndexingDependenciesService.class).getLatestIndexingRequestToken();
    assertFalse(IndexingFlag.isFileIndexed(vFile, indexingRequest.getFileIndexingStamp(vFile)));
    assertEquals(stamp, indexStamp(IdIndex.NAME));
    assertIsIndexed(vFile);

    WriteAction.runAndWait(() -> VfsUtil.saveText(vFile, "class Foo2 {}"));
    assertTrue(stamp != indexStamp(IdIndex.NAME));

    Document document = getDocument(vFile);
    WriteCommandAction.runWriteCommandAction(project, () -> document.setText("Foo2 class"));
    stamp = indexStamp(IdIndex.NAME);
    WriteCommandAction.runWriteCommandAction(project, () -> document.setText("class Foo2"));
    assertEquals(stamp, indexStamp(IdIndex.NAME));

    WriteCommandAction.runWriteCommandAction(project, () -> document.setText("Foo3 class"));
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(project).commitAllDocuments());
    assertTrue(stamp != indexStamp(IdIndex.NAME));

    WriteCommandAction.runWriteCommandAction(project, () -> document.setText("class Foo { Runnable r = ( ) -> {}; }"));
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(project).commitAllDocuments());
    stamp = indexStamp(JavaFunctionalExpressionIndex.INDEX_ID);
    WriteCommandAction.runWriteCommandAction(project, () -> document.setText("class Foo { Runnable x = () -> { }; }"));
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(project).commitAllDocuments());
    assertEquals(stamp, indexStamp(JavaFunctionalExpressionIndex.INDEX_ID));
  }

  private void assertIsIndexed(VirtualFile vFile) {
    ScanningRequestToken indexingRequest = getProject().getService(ProjectIndexingDependenciesService.class).getReadOnlyTokenForTest();
    FileIndexingStamp indexingStamp = indexingRequest.getFileIndexingStamp(vFile);
    assertTrue(
      IndexingFlag.isFileIndexed(vFile, indexingStamp),
      "File [" + vFile + "] must be indexed, but indexingStamp=" + indexingStamp
    );
    assertThat(IndexingFlag.isFileChanged(vFile, indexingStamp))
      .describedAs("File [" + vFile + "] must be hanged, but indexingStamp=" + indexingStamp)
      .isEqualTo(IsFileChangedResult.NO);
  }

  @Test
  public void test_no_index_stamp_update_when_no_change_2() throws IOException {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    FileBasedIndex fileBasedIndex = FileBasedIndex.getInstance();
    @SuppressWarnings({"InfiniteRecursion", "NonFinalUtilityClass"})
    @Language("JAVA")
    String text0 = """
                  class Main111 {
                      static void staticMethod(Object o) {
                        staticMethod(null);
                      }
                  }
      """;
    VirtualFile vFile = myFixture.configureByText(JavaFileType.INSTANCE, text0).getVirtualFile();
    long stamp = indexStamp(JavaNullMethodArgumentIndex.INDEX_ID);
    JavaNullMethodArgumentIndex.MethodCallData data = new JavaNullMethodArgumentIndex.MethodCallData("staticMethod", 0);
    Collection<VirtualFile> files = ReadAction.computeBlocking(() -> fileBasedIndex
      .getContainingFiles(JavaNullMethodArgumentIndex.INDEX_ID, data, GlobalSearchScope.projectScope(getProject())));
    assertEquals(1, files.size());
    assertEquals(files.iterator().next(), vFile);

    @SuppressWarnings({"InfiniteRecursion", "NonFinalUtilityClass"})
    @Language("JAVA")
    String text = """
                  class Main {
                      static void staticMethod(Object o) {
                        staticMethod(null);
                      }
                  }
      """;
    WriteAction.runAndWait(() -> VfsUtil.saveText(vFile, text));
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(getProject()).commitAllDocuments());

    assertEquals(stamp, indexStamp(JavaNullMethodArgumentIndex.INDEX_ID));
    files = ReadAction.computeBlocking(
      () -> fileBasedIndex.getContainingFiles(JavaNullMethodArgumentIndex.INDEX_ID, data, GlobalSearchScope.projectScope(getProject())));
    assertEquals(1, files.size());
    assertEquals(files.iterator().next(), vFile);
  }

  @Test
  public void test_snapshot_index_in_memory_state_after_commit_of_unsaved_document() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    VirtualFile vFile = virtualFileOf(myFixture.addClass("class Foo {}"));
    IdIndexEntry classEntry = new IdIndexEntry("class", true);
    FileBasedIndex.ValueProcessor<Integer> findValueProcessor = (file, value) -> !file.equals(vFile);

    GlobalSearchScope projectScope = GlobalSearchScope.projectScope(getProject());
    boolean result = ReadAction.computeBlocking(
      () -> FileBasedIndex.getInstance().processValues(IdIndex.NAME, classEntry, null, findValueProcessor, projectScope));
    assertFalse(result);

    Document document = getDocument(vFile);
    WriteCommandAction.runWriteCommandAction(getProject(), () -> document.setText(""));
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(getProject()).commitAllDocuments());
    result = ReadAction.computeBlocking(
      () -> FileBasedIndex.getInstance().processValues(IdIndex.NAME, classEntry, null, findValueProcessor, projectScope));
    assertTrue(result);
  }

  @Test
  public void test_no_stub_index_stamp_update_when_no_change() throws IOException {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    VirtualFile vFile = virtualFileOf(myFixture.addClass("class Foo {}"));
    long stamp = classShortNamesStubIndexStamp();

    WriteAction.runAndWait(() -> VfsUtil.saveText(vFile, "class Foo { int foo; }"));
    assertEquals(stamp, classShortNamesStubIndexStamp());

    WriteAction.runAndWait(() -> VfsUtil.saveText(vFile, "class Foo2 { }"));
    assertTrue(stamp != classShortNamesStubIndexStamp());

    Document document = getDocument(vFile);
    WriteCommandAction.runWriteCommandAction(getProject(), () -> document.setText("class Foo3 {}"));
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(getProject()).commitAllDocuments());
    stamp = classShortNamesStubIndexStamp();

    WriteCommandAction.runWriteCommandAction(getProject(), () -> document.setText("class Foo3 { int foo; }"));
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(getProject()).commitAllDocuments());
    assertEquals(stamp, classShortNamesStubIndexStamp());

    WriteCommandAction.runWriteCommandAction(getProject(), () -> document.setText("class Foo2 { }"));
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(getProject()).commitAllDocuments());
    assertTrue(stamp != classShortNamesStubIndexStamp());
  }

  @IJIgnore(issue = "AT-4013")
  @Test
  public void test_internalErrorOfStubProcessingInvalidatesIndex() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    DefaultLogger.disableStderrDumping(myFixture.getTestRootDisposable());

    VirtualFile vFile = virtualFileOf(myFixture.addClass("class Foo {}"));

    Ref<PsiClass> clazz = Ref.create(findClass("Foo"));
    assertNotNull(clazz.get());

    runFindClassStubIndexQueryThatProducesInvalidResult("Foo");

    GCWatcher.fromClearedRef(clazz).ensureCollected();

    assertNotNull(findClass("Foo"));

    // check invalidation of transient indices state
    Document document = getDocument(vFile);
    WriteCommandAction.runWriteCommandAction(getProject(), () -> document.setText("class Foo2 {}"));
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(getProject()).commitDocument(document));

    clazz = Ref.create(findClass("Foo2"));
    assertNotNull(clazz.get());

    runFindClassStubIndexQueryThatProducesInvalidResult("Foo2");

    GCWatcher.fromClearedRef(clazz).ensureCollected();

    assertNotNull(findClass("Foo2"));
  }

  private void runFindClassStubIndexQueryThatProducesInvalidResult(String qName) {
    GlobalSearchScope searchScope = GlobalSearchScope.allScope(getProject());

    class StubMismatchLikeException extends RuntimeException {
    }

    Processor<PsiClass> processor = file -> {
      throw new StubMismatchLikeException();
    };

    try {
      ReadAction.runBlocking(() -> StubIndex.getInstance()
        .processElements(JavaStubIndexKeys.CLASS_FQN, qName, getProject(), searchScope, PsiClass.class, aClass -> {
          StubIndex.getInstance()
            .processElements(JavaStubIndexKeys.CLASS_FQN, qName, getProject(), searchScope, PsiClass.class, processor);
          return false;
        }));
      fail("Should fail with StubMismatchLikeException");
    }
    catch (StubMismatchLikeException ignored) {
      // expected
    }
  }

  @Test
  public void test_do_not_collect_stub_tree_while_holding_stub_elements() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    VirtualFile vFile = virtualFileOf(myFixture.addClass("class Foo {}"));

    PsiFileWithStubSupport psiFile = (PsiFileWithStubSupport)ReadAction.computeBlocking(() -> getPsiManager().findFile(vFile));
    assertNotNull(psiFile);

    PsiClass clazz = findClass("Foo");
    assertNotNull(clazz);
    int stubTreeHash = ReadAction.computeBlocking(() -> psiFile.getStubTree().hashCode());

    GCUtil.tryGcSoftlyReachableObjects();
    StubTree stubTree = ReadAction.computeBlocking(() -> psiFile.getStubTree());
    assertNotNull(stubTree);
    assertEquals(stubTreeHash, stubTree.hashCode());
  }

  @Test
  public void test_report_using_index_from_other_index() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    String className = "Foo";
    VirtualFile vfile = virtualFileOf(myFixture.addClass("class " + className + " { void bar() {} }"));
    GlobalSearchScope scope = GlobalSearchScope.allScope(getProject());
    List<Boolean> foundClass = new ArrayList<>(List.of(false));
    List<Boolean> foundMethod = new ArrayList<>(List.of(false));

    ReadAction.runBlocking(() -> StubIndex.getInstance()
      .processElements(JavaStubIndexKeys.CLASS_SHORT_NAMES, className, getProject(), scope, PsiClass.class, aClass -> {
        foundClass.set(0, true);
        StubIndex.getInstance()
          .processElements(JavaStubIndexKeys.METHODS, "bar", getProject(), scope, PsiMethod.class, method -> {
            foundMethod.set(0, true);
            return true;
          });
        return true;
      }));

    assertTrue(foundClass.get(0));
    assertTrue(foundMethod.get(0));// allow access stub index processing other index

    List<Boolean> foundClassProcessAll = new ArrayList<>(List.of(false));
    List<Boolean> foundClassStub = new ArrayList<>(List.of(false));

    try {
      ReadAction.runBlocking(() -> StubIndex.getInstance().processAllKeys(JavaStubIndexKeys.CLASS_SHORT_NAMES, getProject(), aClass -> {
        if (!className.equals(aClass)) return true;
        foundClassProcessAll.set(0, true);
        StubIndex.getInstance()
          .processElements(JavaStubIndexKeys.CLASS_SHORT_NAMES, aClass, getProject(), scope, PsiClass.class, clazz -> {
            foundClassStub.set(0, true);
            return true;
          });
        return true;
      }));
      fail("IllegalStateException should be thrown in tests");
    }
    catch (IllegalStateException e) {
      assertEquals("Nesting processElements call under other stub index operation can lead to a deadlock.", e.getMessage());
    }

    assertTrue(foundClassProcessAll.get(0));
    assertFalse(foundClassStub.get(0));

    List<Boolean> foundId = new ArrayList<>(List.of(false));
    List<Boolean> foundStub = new ArrayList<>(List.of(false));

    ReadAction.runBlocking(() -> FileBasedIndex.getInstance()
      .processValues(IdIndex.NAME, new IdIndexEntry("Foo", true), null, (file, value) -> {
        foundId.set(0, true);
        FileBasedIndex.getInstance()
          .processValues(StubUpdatingIndex.INDEX_ID, assertInstanceOf(VirtualFileWithId.class, vfile).getId(), null,
                         (file2, value2) -> {
                           foundStub.set(0, true);
                           return true;
                         }, scope);
        return true;
      }, scope));


    assertTrue(foundId.get(0));
    assertTrue(foundStub.get(0));
  }

  @Test
  public void testNullProjectScope() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    GlobalSearchScope allScope = new EverythingGlobalScope();
    // create file to be indexed
    VirtualFile testFile = myFixture.addFileToProject("test.txt", "test").getVirtualFile();
    assertDoesNotThrow(() -> {
      //force to index new file with null project scope
      ReadAction.runBlocking(() -> FileBasedIndex.getInstance().ensureUpToDate(IdIndex.NAME, getProject(), allScope));
    });
    assertNotNull(testFile);
  }

  //TODO RC: Test fails, even though .ensureUpToDate() allows null project, and it is indeed called with project=null
  public void ignore_test_ensureUpToDateWithNullProject() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    GlobalSearchScope allScope = new EverythingGlobalScope();
    // create file to be indexed
    VirtualFile testFile = myFixture.addFileToProject("test.txt", "test").getVirtualFile();

    assertDoesNotThrow(() -> {
      //force to index new file with null project scope
      ReadAction.runBlocking(() -> FileBasedIndex.getInstance().ensureUpToDate(IdIndex.NAME, /*project: */null, allScope));
    });
    assertNotNull(testFile);
  }

  public static class RecordingVfsListener extends IndexedFilesListener {
    @Override
    protected void iterateIndexableFiles(@NotNull VirtualFile file, @NotNull ContentIterator iterator) {
      VfsUtilCore.visitChildrenRecursively(file, new VirtualFileVisitor<Void>() {
        @Override
        public boolean visitFile(@NotNull VirtualFile visitedFile) {
          iterator.processFile(visitedFile);
          return true;
        }
      });
    }

    public String indexingOperation(VirtualFile file) {
      Ref<String> operation = new Ref<>();
      getEventMerger().processChanges(info -> {
        operation.set(info.toString());
        return true;
      });

      return StringUtil.replace(operation.get(), file.getPath(), file.getName());
    }
  }

  @Test
  public void testIndexedFilesListener() throws Throwable {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    RecordingVfsListener listener = new RecordingVfsListener();

    VirtualFileManager.getInstance().addAsyncFileListener(listener, myFixture.getTestRootDisposable());

    VirtualFile testFile = myFixture.addFileToProject("test.txt", "test").getVirtualFile();
    int testFileId = ((VirtualFileWithId)testFile).getId();

    assertEquals(("[file: " + testFileId + ", operation: {CONTENT_CHANGE ADD }]"), listener.indexingOperation(testFile));

    EdtTestUtil.runInEdtAndWait(() -> FileContentUtilCore.reparseFiles(Collections.singletonList(testFile)));

    assertEquals(("[file: " + testFileId + ", operation: {ADD }]"), listener.indexingOperation(testFile));

    WriteAction.runAndWait(() -> VfsUtil.saveText(testFile, "foo"));
    WriteAction.runAndWait(() -> VfsUtil.saveText(testFile, "bar"));

    assertEquals(("[file: " + testFileId + ", operation: {CONTENT_CHANGE }]"), listener.indexingOperation(testFile));

    WriteAction.runAndWait(() -> VfsUtil.saveText(testFile, "baz"));
    WriteAction.runAndWait(() -> testFile.delete(null));

    assertEquals(("[file: " + testFileId + ", operation: {REMOVE }]"), listener.indexingOperation(testFile));
  }

  @Test
  public void test_files_inside_copied_directory_are_indexed() throws IOException {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    JavaPsiFacade facade = JavaPsiFacade.getInstance(getProject());

    PsiFile srcFile = myFixture.addFileToProject("foo/bar/A.java", "class A {}");
    assertNotNull(ReadAction.computeBlocking(() -> facade.findClass("A", GlobalSearchScope.moduleScope(getModule()))));

    VirtualFile anotherDir = myFixture.getTempDirFixture().findOrCreateDir("another");
    Module anotherModule = PsiTestUtil.addModule(getProject(), JavaModuleType.getModuleType(), "another", anotherDir);
    assertNull(ReadAction.computeBlocking(() -> facade.findClass("A", GlobalSearchScope.moduleScope(anotherModule))));

    WriteAction.runAndWait(() -> srcFile.getVirtualFile().getParent().copy(this, anotherDir, "doo"));

    assertNotNull(ReadAction.computeBlocking(() -> facade.findClass("A", GlobalSearchScope.moduleScope(anotherModule))));
    VirtualFile copiedFile = myFixture.getTempDirFixture().getFile("another/doo/A.java");
    assertTrue(ReadAction.computeBlocking(() -> JavaFileElementType.isInSourceContent(copiedFile)));
  }

  @Test
  public void test_requesting_nonexisted_index_fails_as_expected() {
    ID<Object, Object> myId = ID.create("my.id");
    try {
      ReadAction.runBlocking(() -> {
        FileBasedIndex.getInstance().getContainingFiles(myId, "null", GlobalSearchScope.allScope(getProject()));
        FileBasedIndex.getInstance().processAllKeys(myId, CommonProcessors.alwaysTrue(), getProject());
      });
      fail();
    }
    catch (IllegalStateException ignored) {
    }
  }

  @Test
  public void test_read_only_index_access() throws IOException {
    StringIndex index = createIndex(testName, new EnumeratorStringDescriptor(), true);

    try {
      IndexDebugProperties.IS_UNIT_TEST_MODE = false;
      assertFalse(index.update("qwe/asd", "some_string"));
      Throwable rebuildThrowable = index.getRebuildThrowable();
      assertInstanceOf(StorageException.class, rebuildThrowable);
      Throwable rebuildCause = rebuildThrowable.getCause();
      assertInstanceOf(IncorrectOperationException.class, rebuildCause);
    }
    finally {
      IndexDebugProperties.IS_UNIT_TEST_MODE = true;
      index.dispose();
    }
  }

  @Test
  public void test_commit_without_reparse_properly_changes_index() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiFile srcFile = myFixture.addFileToProject("A.java", "class A {}");
    assertNotNull(findClass("A"));

    Document document = getDocument(srcFile.getVirtualFile());
    WriteCommandAction.runWriteCommandAction(getProject(), () -> document.replaceString(0, document.getTextLength(), "class B {}"));
    assertNotNull(findClass("A"));

    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(getProject()).commitDocument(document));

    assertNull(findClass("A"));
    assertNotNull(findClass("B"));

    WriteCommandAction.runWriteCommandAction(getProject(), () -> document.replaceString(0, document.getTextLength(), "class C {}"));
    assertNotNull(findClass("B"));

    EdtTestUtil.runInEdtAndWait(() -> {
      FileDocumentManager.getInstance().saveDocument(document);
      PsiDocumentManager.getInstance(getProject()).commitDocument(document);
    });

    assertNull(findClass("B"));
    assertNotNull(findClass("C"));
  }

  @Test
  public void test_reload_from_disk_after_adding_import() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiJavaFile file = (PsiJavaFile)myFixture.addFileToProject("Foo.java", "class Foo {}");
    WriteCommandAction.runWriteCommandAction(getProject(),
                                             (Computable<PsiElement>)() -> file.getImportList().add(
                                               JavaPsiFacade.getElementFactory(getProject()).createImportStatementOnDemand("java.util")));
    EdtTestUtil.runInEdtAndWait(() -> PostprocessReformattingAspect.getInstance(getProject()).doPostponedFormatting());

    WriteCommandAction.runWriteCommandAction(getProject(), () -> getPsiManager().reloadFromDisk(file));

    assertNotNull(findClass("Foo"));
  }

  @Test
  public void test_read_only_index_has_read_only_storages() throws IOException {
    MapReduceIndex<String, String, ?> index = createIndex(testName, new EnumeratorStringDescriptor(), true).getIndex();

    try {
      MapIndexStorage<String, String> storage = assertInstanceOf(MapIndexStorage.class, index.getStorage());
      PersistentMapImpl<String, UpdatableValueContainer<String>> map =
        assertInstanceOf(PersistentMapImpl.class, storage.getIndexMap());
      assertTrue(map.getReadOnly());
      assertTrue(map.getValueStorage().isReadOnly());
    }
    finally {
      index.dispose();
    }
  }

  @Test
  public void test_class_file_in_src_content_isn_t_returned_from_index() throws IOException {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiClass runnable = findClass(Runnable.class.getName());
    PsiClass thread = findClass(Thread.class.getName());
    VirtualFile srcRoot = myFixture.getTempDirFixture().getFile("");
    WriteCommandAction.runWriteCommandAction(getProject(),
                                             (ThrowableComputable<VirtualFile, IOException>)() -> VfsUtil.copy(this,
                                                                                                               thread.getContainingFile()
                                                                                                                 .getVirtualFile(),
                                                                                                               srcRoot));

    GlobalSearchScope projectScope = GlobalSearchScope.projectScope(getProject());
    ReadAction.runBlocking(() -> {
      assertTrue(JavaOverridingMethodUtil.getOverridingMethodsIfCheapEnough(runnable.getMethods()[0], projectScope,
                                                                            unused -> true).findFirst().isEmpty());
      assertTrue(StubIndex.getElements(JavaStubIndexKeys.METHODS, "run", getProject(), projectScope, PsiMethod.class).isEmpty());
    });
  }

  @Test
  public void test_stub_updating_index_problem_during_processAllKeys() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    String className = "Foo";
    myFixture.addClass("class " + className + " {}");
    GlobalSearchScope scope = GlobalSearchScope.allScope(getProject());

    List<Boolean> foundClassProcessAll = new ArrayList<>(List.of(false));
    List<Boolean> foundClassStub = new ArrayList<>(List.of(false));

    EdtTestUtil.runInEdtAndWait(() -> {
      try {
        StubIndex.getInstance().processAllKeys(JavaStubIndexKeys.CLASS_SHORT_NAMES, getProject(), aClass -> {
          if (!className.equals(aClass)) return true;
          foundClassProcessAll.set(0, true);
          // adding file will add file to index's dirty set, but it should not be processed within current read action
          myFixture.addFileToProject("Bar.java", "class Bar { }");
          StubIndex.getInstance()
            .processElements(JavaStubIndexKeys.CLASS_SHORT_NAMES, aClass, getProject(), scope, PsiClass.class, clazz -> {
              foundClassStub.set(0, true);
              return true;
            });
          return true;
        });
        fail("IllegalStateException should be thrown in tests");
      } catch (IllegalStateException e) {
        assertEquals("Nesting processElements call under other stub index operation can lead to a deadlock.", e.getMessage());
      }
    });

    assertTrue(foundClassProcessAll.get(0));
    assertFalse(foundClassStub.get(0));// do not allow access stub index processing other index
  }

  private static String generateSequenceOfCharacterConstants(int fileSizeLimit) {
    String item = "'c',";
    return item.repeat(Integer.highestOneBit(fileSizeLimit) / item.length());
  }

  @Test
  public void test_document_increases_beyond_too_large_limit() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    String item = generateSequenceOfCharacterConstants(FileSizeLimit.getDefaultIntellisenseLimit());
    String fileText = "class Bar { char[] item = { " + item + "};\n }";
    VirtualFile file = myFixture.addFileToProject("foo/Bar.java", fileText).getVirtualFile();
    assertNotNull(findClass("Bar"));

    Document document = getDocument(file);

    for (int i = 0; i < 2; ++i) {
      WriteCommandAction.runWriteCommandAction(getProject(), () -> document.replaceString(0, document.getTextLength(), item + item));
      EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(getProject()).commitDocument(document));
      assertNull(findClass("Bar"),
                 "File size > limit, file should NOT be indexed");

      WriteCommandAction.runWriteCommandAction(getProject(), () -> document.replaceString(0, document.getTextLength(), fileText));
      EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(getProject()).commitDocument(document));
      assertNotNull(findClass("Bar"),
                    "File size < limit, file should be indexed");
    }
  }

  @Test
  public void test_file_increases_beyond_too_large_limit() throws IOException {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    FileBasedIndexImpl fileBasedIndex = (FileBasedIndexImpl)FileBasedIndex.getInstance();
    //length(item) should be slightly below contentLoadingLimit:
    String item = generateSequenceOfCharacterConstants(FileSizeLimit.getDefaultIntellisenseLimit());
    String fileTextBelowContentLoadingSizeLimit = "class Bar { char[] item = { " + item + "};\n }";
    VirtualFile file = myFixture.addFileToProject("foo/Bar.java", fileTextBelowContentLoadingSizeLimit).getVirtualFile();
    int fileId = ((VirtualFileWithId)file).getId();
    //TODO RC: seems like there is more than one check for file size, and the one I've fixed
    //         is not the key one?

    assertNotNull(findClass("Bar"),
                  "File size("+file.getLength()+") < limit, file should be indexed");
    assertNotNull(fileBasedIndex.getIndexableFilesFilterHolder().findProjectForFile(fileId),
                  "File size("+file.getLength()+") < limit, file should be indexed");

    for (int i = 0; i < 2; i++) {
      WriteAction.runAndWait(() -> VfsUtil.saveText(file, "class Bar { char[] item = { " + item + item + "};\n }"));
      assertNull(findClass("Bar"),
                 "File size("+file.getLength()+") > limit, file should NOT be indexed");
      assertNull(fileBasedIndex.getIndexableFilesFilterHolder().findProjectForFile(fileId),
                 "File size("+file.getLength()+") > limit, file should NOT be indexed");

      WriteAction.runAndWait(() -> VfsUtil.saveText(file, fileTextBelowContentLoadingSizeLimit));

      assertNotNull(findClass("Bar"),
                    "File size("+file.getLength()+") < limit, file should be indexed");
      assertNotNull(fileBasedIndex.getIndexableFilesFilterHolder().findProjectForFile(fileId),
                    "File size("+file.getLength()+") < limit, file should be indexed");
    }
  }

  @Test
  public void test_indexed_state_for_file_without_content_requiring_indices() throws IOException {
    GlobalSearchScope scope = GlobalSearchScope.allScope(getProject());
    ReadAction.runBlocking(() -> FileBasedIndex.getInstance().ensureUpToDate(FileTypeIndex.NAME, getProject(), scope));

    PsiFile[] files = ReadAction.computeBlocking(() -> FilenameIndex.getFilesByName(getProject(), "intellij.exe", scope));
    VirtualFile file = assertThat(files).singleElement().actual().getVirtualFile();
    assertIsIndexed(file);

    WriteCommandAction.runWriteCommandAction(getProject(), (ThrowableComputable<?, IOException>)() -> {
      file.rename(this, "intellij2.exe");
      return null;
    });
    ReadAction.runBlocking(() -> FileBasedIndex.getInstance().ensureUpToDate(FileTypeIndex.NAME, getProject(), scope));
    assertIsIndexed(file);
  }

  @Test
  public void test_IDEA_188028() throws IOException {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiJavaFileImpl file = (PsiJavaFileImpl)myFixture.addFileToProject("a.java", "class Foo {}");
    WriteCommandAction.runWriteCommandAction(getProject(), (ThrowableComputable<?, IOException>)() -> {
      Document document = file.getViewProvider().getDocument();
      document.setText("");
      PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
      PsiManager.getInstance(getProject()).reloadFromDisk(file);
      document.setText("");
      assertNull(findClass("Foo"));
      file.getVirtualFile().rename(this, "a1.java");
      PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
      assertNull(findClass("Foo"));
      return null;
    });
  }

  @Test
  public void test_every_directory_and_file_are_marked_as_indexed_in_open_project() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    VirtualFile foo = myFixture.addFileToProject("src/main/a.java", "class Foo {}").getVirtualFile();
    VirtualFile main = foo.getParent();
    VirtualFile src = main.getParent();

    GlobalSearchScope scope = GlobalSearchScope.allScope(getProject());
    assertEquals(foo, assertThat(ReadAction.computeBlocking(() -> FilenameIndex.getVirtualFilesByName("a.java", scope))).singleElement().actual());
    assertEquals(main, assertThat(ReadAction.computeBlocking(() -> FilenameIndex.getVirtualFilesByName("main", scope))).singleElement().actual());
    assertEquals(src, assertThat(ReadAction.computeBlocking(() -> FilenameIndex.getVirtualFilesByName("src", scope))).singleElement().actual());

    // content-less indexes has been passed
    // now all directories are indexed


    IndexingRequestToken indexingRequest =
      getProject().getService(ProjectIndexingDependenciesService.class).getLatestIndexingRequestToken();
    assertFalse(IndexingFlag.isFileIndexed(foo, indexingRequest.getFileIndexingStamp(foo)));
    assertIsIndexed(main);
    assertIsIndexed(src);

    assertNotNull(findClass("Foo"));

    //assertIsIndexed(foo) // FIXME-ank: not indexed, because indexing changes file's modCounter
  }

  @Test
  public void test_stub_updating_index_stamp() throws IOException {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    VirtualFile vFile = virtualFileOf(myFixture.addClass("class Foo {}"));
    long stamp = indexStamp(StubUpdatingIndex.INDEX_ID);
    WriteAction.runAndWait(() -> VfsUtil.saveText(vFile, "class Foo { void m() {} }"));
    assertTrue(stamp != indexStamp(StubUpdatingIndex.INDEX_ID));
    stamp = indexStamp(StubUpdatingIndex.INDEX_ID);
    WriteAction.runAndWait(() -> VfsUtil.saveText(vFile, "class Foo { void m() { int k = 0; } }"));
    assertEquals(stamp, indexStamp(StubUpdatingIndex.INDEX_ID));
  }

  @Test
  public void test_index_stamp_update_on_transient_data_deletion() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    WriteCommandAction.runWriteCommandAction(getProject(), () -> {
      long stamp = indexStamp(StubUpdatingIndex.INDEX_ID);
      PsiFile file = myFixture.addClass("class Foo {}").getContainingFile();

      ((PsiJavaFile)file).getImportList().add(JavaPsiFacade.getElementFactory(getProject()).createImportStatementOnDemand("java.io"));
      assertNotNull(findClass("Foo"));
      PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
      assertTrue(stamp != indexStamp(StubUpdatingIndex.INDEX_ID));
      stamp = indexStamp(StubUpdatingIndex.INDEX_ID);

      assertNotNull(findClass("Foo"));
      PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
      assertEquals(stamp, indexStamp(StubUpdatingIndex.INDEX_ID));
      stamp = indexStamp(StubUpdatingIndex.INDEX_ID);

      PostprocessReformattingAspect.getInstance(getProject()).doPostponedFormatting();
      PsiManager.getInstance(getProject()).reloadFromDisk(file);
      assertTrue(stamp != indexStamp(StubUpdatingIndex.INDEX_ID));

      assertNotNull(findClass("Foo"));
      PsiDocumentManager.getInstance(getProject()).commitAllDocuments();
      assertTrue(stamp != indexStamp(StubUpdatingIndex.INDEX_ID));
      stamp = indexStamp(StubUpdatingIndex.INDEX_ID);

      findClass("Foo").replace(findClass("Foo").copy());
      assertNotNull(findClass("Foo"));
      assertEquals(stamp, indexStamp(StubUpdatingIndex.INDEX_ID));
    });
  }

  @Test
  public void test_non_empty_memory_storage_cleanup_advances_index_modification_stamp() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    long stamp = indexStamp(StubUpdatingIndex.INDEX_ID);
    PsiFile file = ReadAction.computeBlocking(myFixture.addClass("class Foo {}")::getContainingFile);
    assertNotNull(findClass("Foo"));
    assertTrue(stamp != indexStamp(StubUpdatingIndex.INDEX_ID));
    stamp = indexStamp(StubUpdatingIndex.INDEX_ID);

    WriteCommandAction.runWriteCommandAction(getProject(), (Computable<PsiElement>)() -> ((PsiJavaFile)file).getImportList()
      .add(JavaPsiFacade.getElementFactory(getProject()).createImportStatementOnDemand("java.io")));
    assertNotNull(findClass("Foo"));
    assertTrue(stamp != indexStamp(StubUpdatingIndex.INDEX_ID));
    stamp = indexStamp(StubUpdatingIndex.INDEX_ID);

    WriteCommandAction.runWriteCommandAction(getProject(),
                                             () -> ((FileDocumentManagerImpl)FileDocumentManager.getInstance()).dropAllUnsavedDocuments());
    assertNotNull(findClass("Foo"));
    assertTrue(stamp != indexStamp(StubUpdatingIndex.INDEX_ID));
  }

  @Test
  public void test_loading_persistent_stub_after_dropping_unsaved_document() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    var diskText = "class Foo {}";
    var vFile = myFixture.addFileToProject("Foo.java", diskText).getVirtualFile();
    assertNotNull(findClass("Foo"));
    var document = getDocument(vFile);
    assertNotNull(document);

    WriteCommandAction.runWriteCommandAction(getProject(), () -> document.insertString(0, "class Bar {}\n"));
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(getProject()).commitAllDocuments());
    assertNotNull(findClass("Bar"));

    WriteCommandAction.runWriteCommandAction(getProject(), () -> document.setText(diskText));
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(getProject()).commitAllDocuments());
    WriteCommandAction.runWriteCommandAction(getProject(),
                                             () -> ((FileDocumentManagerImpl)FileDocumentManager.getInstance()).dropAllUnsavedDocuments());
    var reloadedDocument = getDocument(vFile);
    assertNotNull(reloadedDocument);
    assertEquals(diskText, reloadedDocument.getText());
    assertNotNull(ReadAction.computeBlocking(
      () -> IndexUpToDateCheckIn.disableUpToDateCheckIn(() -> StubTreeLoader.getInstance().readFromVFile(getProject(), vFile))));
  }

  @Test
  public void test_index_clear_increments_modification_stamp() throws IOException {
    StringIndex index = createIndex(testName, new EnumeratorStringDescriptor(), false);
    try {
      long stamp = index.getModificationStamp();
      index.clear();
      assertTrue(stamp != index.getModificationStamp());
    }
    finally {
      index.dispose();
    }
  }

  @Test
  public void test_loading_stub_after_clearing_index_with_unsaved_document() throws StorageException {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    var vFile = myFixture.addFileToProject("Foo.java", "class Foo {}").getVirtualFile();
    assertNotNull(findClass("Foo"));
    var document = getDocument(vFile);
    assertNotNull(document);

    WriteCommandAction.runWriteCommandAction(getProject(), () -> document.insertString(0, "class Bar {}\n"));
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(getProject()).commitAllDocuments());
    assertNotNull(findClass("Bar"));

    var fileBasedIndex = (FileBasedIndexImpl)FileBasedIndex.getInstance();
    var index = fileBasedIndex.getIndex(StubUpdatingIndex.INDEX_ID);
    try {
      index.clear();
      fileBasedIndex.runUpdate(true, () -> {
        assertNoErrorLogged(() -> {
          assertNull(ReadAction.computeBlocking(
            () -> IndexUpToDateCheckIn.disableUpToDateCheckIn(() -> StubTreeLoader.getInstance().readFromVFile(getProject(), vFile))));
        });
        return true;
      });
    }
    finally {
      WriteAction.runAndWait(() -> fileBasedIndex.cleanupMemoryStorage(false));
      fileBasedIndex.requestRebuild(StubUpdatingIndex.INDEX_ID);
      IndexingTestUtil.waitUntilIndexesAreReady(getProject());
    }
  }

  @Test
  public void test_unsaved_document_is_reindexed_after_index_rebuild() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    var vFile = myFixture.addFileToProject("Foo.java", "class Foo {}").getVirtualFile();
    assertNotNull(findClass("Foo"));
    var fileDocumentManager = FileDocumentManager.getInstance();
    var document = getDocument(vFile);
    assertNotNull(document);

    WriteCommandAction.runWriteCommandAction(getProject(), () -> document.insertString(0, "class Bar {}\n"));
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(getProject()).commitAllDocuments());
    assertNotNull(findClass("Bar"));
    assertTrue(fileDocumentManager.isDocumentUnsaved(document));

    FileBasedIndex.getInstance().requestRebuild(StubUpdatingIndex.INDEX_ID);
    IndexingTestUtil.waitUntilIndexesAreReady(getProject());

    assertTrue(fileDocumentManager.isDocumentUnsaved(document));
    assertNotNull(findClass("Bar"));
    assertNotNull(findClass("Foo"));
    assertNotNull(ReadAction.computeBlocking(() -> StubTreeLoader.getInstance().readFromVFile(getProject(), vFile)));
  }

  @Test
  public void test_unsaved_document_is_still_indexed_on_dumb_mode_ignoring_access() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiJavaFile file = (PsiJavaFile)myFixture.addFileToProject("Foo.java", "class Foo {}");
    PsiIdentifier nameIdentifier = ReadAction.computeBlocking(() -> file.getClasses()[0].getNameIdentifier());

    Project project = getProject();
    VirtualFile virtualFile = file.getVirtualFile();

    assertTrue(findWordInDumbMode("Foo", virtualFile, false));
    assertFalse(findWordInDumbMode("Bar", virtualFile, false));

    DumbModeTestUtils.runInDumbModeSynchronously(project, () -> {
      assertTrue(findWordInDumbMode("Foo", virtualFile, true));
      assertFalse(findWordInDumbMode("Bar", virtualFile, true));

      WriteCommandAction.runWriteCommandAction(project,
                                               (Computable<PsiElement>)() -> nameIdentifier.replace(
                                                 JavaPsiFacade.getElementFactory(project).createIdentifier("Bar")));
      assertTrue(FileDocumentManager.getInstance().isDocumentUnsaved(
        ReadAction.computeBlocking(() -> PsiDocumentManager.getInstance(project).getDocument(file))));

      assertTrue(findWordInDumbMode("Bar", virtualFile, true));
      assertFalse(findWordInDumbMode("Foo", virtualFile, true));
    });

    assertTrue(findWordInDumbMode("Bar", virtualFile, false));
    assertFalse(findWordInDumbMode("Foo", virtualFile, false));
  }

  @Test
  public void test_change_file_type_association_from_groovy_to_java() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    @Language("JAVA") String text = "class Foo { void m() {" + " String x = 'qwerty';" + "}}";
    PsiFile file = myFixture.addFileToProject("Foo.groovy", text);
    VirtualFile virtualFile = file.getVirtualFile();

    Map<IdIndexEntry, Integer> idIndexData = getIdIndexData(virtualFile);
    assertTrue(idIndexData.containsKey(new IdIndexEntry("Foo", false)));
    assertTrue(idIndexData.containsKey(new IdIndexEntry("qwerty", false)));
    assertEquals(UsageSearchContext.IN_STRINGS | UsageSearchContext.IN_CODE, idIndexData.get(new IdIndexEntry("qwerty", false)).intValue());
    assertEquals(GroovyFileType.GROOVY_FILE_TYPE, ReadAction.computeBlocking(() -> FileTypeIndex.getIndexedFileType(virtualFile, getProject())));
    ObjectStubTree<?> stub = ReadAction.computeBlocking(() -> StubTreeLoader.getInstance().readFromVFile(getProject(), virtualFile));
    assertStubLanguage(GroovyLanguage.INSTANCE, stub);
    assertEquals(GroovyLanguage.INSTANCE, ReadAction.computeBlocking(() -> file.getLanguage()));
    assertNotNull(findClass("Foo"));
    ExactFileNameMatcher matcher = new ExactFileNameMatcher("Foo.groovy");
    try {
      WriteCommandAction.runWriteCommandAction(getProject(), () -> FileTypeManager.getInstance().associate(JavaFileType.INSTANCE, matcher));
      IndexingTestUtil.waitUntilIndexesAreReady(getProject());

      assertEquals(JavaFileType.INSTANCE, ReadAction.computeBlocking(() -> FileTypeIndex.getIndexedFileType(virtualFile, getProject())));
      stub = ReadAction.computeBlocking(() -> StubTreeLoader.getInstance().readFromVFile(getProject(), virtualFile));
      assertStubLanguage(JavaLanguage.INSTANCE, stub);
      idIndexData = getIdIndexData(virtualFile);
      assertTrue(idIndexData.containsKey(new IdIndexEntry("Foo", false)));
      assertFalse(idIndexData.containsKey(new IdIndexEntry("qwerty", false)));
      PsiClass javaFooClass = findClass("Foo");
      assertEquals(JavaLanguage.INSTANCE, ReadAction.computeBlocking(() -> javaFooClass.getLanguage()));
    }
    finally {
      WriteCommandAction.runWriteCommandAction(getProject(),
                                               () -> FileTypeManager.getInstance().removeAssociation(JavaFileType.INSTANCE, matcher));
    }
  }

  public void _test_composite_index_with_snapshot_mappings_hash_id() throws IOException {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    int groovyFileId = ((VirtualFileWithId)myFixture.addFileToProject("Foo.groovy", "class Foo {}").getVirtualFile()).getId();
    int javaFileId = ((VirtualFileWithId)myFixture.addFileToProject("Foo.java", "class Foo {}").getVirtualFile()).getId();

    FileBasedIndex fbi = FileBasedIndex.getInstance();
    ReadAction.runBlocking(() -> fbi.ensureUpToDate(IdIndex.NAME, getProject(), GlobalSearchScope.allScope(getProject())));
    UpdatableIndex<IdIndexEntry, Integer, FileContent, ?> idIndex =
      ((FileBasedIndexImpl)fbi).getIndex(IdIndex.NAME);

    IntForwardIndex idIndexForwardIndex = (IntForwardIndex)((VfsAwareMapReduceIndex<?, ?, ?>)idIndex).getForwardIndex();

    // id index depends on file type
    assertFalse(idIndexForwardIndex.getInt(javaFileId) == 0);
    assertFalse(idIndexForwardIndex.getInt(groovyFileId) == 0);
    assertFalse(idIndexForwardIndex.getInt(groovyFileId) == idIndexForwardIndex.getInt(javaFileId));
  }

  private boolean findWordInDumbMode(String word, VirtualFile file, boolean inDumbMode) {
    assertEquals(inDumbMode, DumbService.isDumb(getProject()));

    IdIndexEntry wordHash = new IdIndexEntry(word, true);
    GlobalSearchScope scope = GlobalSearchScope.allScope(getProject());
    FileBasedIndex fileBasedIndex = FileBasedIndex.getInstance();
    AtomicBoolean found = new AtomicBoolean(false);
    Runnable runnable = () -> found.set(fileBasedIndex.getContainingFiles(IdIndex.NAME, wordHash, scope).contains(file));
    ReadAction.runBlocking(() -> {
      if (inDumbMode) {
        fileBasedIndex.ignoreDumbMode(DumbModeAccessType.RAW_INDEX_DATA_ACCEPTABLE, runnable);
      }
      else {
        runnable.run();
      }
    });

    return found.get();
  }

  private static void assertStubLanguage(@NotNull com.intellij.lang.Language expectedLanguage, @NotNull ObjectStubTree<?> stub) {
    ParserDefinition parserDefinition = LanguageParserDefinitions.INSTANCE.forLanguage(expectedLanguage);
    PsiFileStub fileStub = assertInstanceOf(PsiFileStub.class, stub.getPlainList().get(0));
    assertEquals(parserDefinition.getFileNodeType(), fileStub.getFileElementType());
  }

  @NotNull
  private Map<IdIndexEntry, Integer> getIdIndexData(@NotNull VirtualFile file) {
    return ReadAction.computeBlocking(() -> FileBasedIndex.getInstance().getFileData(IdIndex.NAME, file, getProject()));
  }

  @Test
  public void test_no_caching_for_index_queries_with_different_ignoreDumbMode_kinds() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    RecursionManager.disableMissedCacheAssertions(myFixture.getTestRootDisposable());

    PsiClass clazz = myFixture.addClass("class Foo {}");
    assertEquals(clazz, ReadAction.computeBlocking(() -> myFixture.findClass("Foo")));

    DumbModeTestUtils.runInDumbModeSynchronously(getProject(), () -> {
      AtomicInteger indexQueries = new AtomicInteger(0);
      AtomicInteger plainQueries = new AtomicInteger(0);

      CachedValue<PsiClass> stubQuery = CachedValuesManager.getManager(getProject()).createCachedValue(() -> {
        indexQueries.incrementAndGet();
        return CachedValueProvider.Result.create(myFixture.findClass("Foo"), PsiModificationTracker.MODIFICATION_COUNT);
      });
      CachedValue<Boolean> idQuery = CachedValuesManager.getManager(getProject()).createCachedValue(() -> {
        indexQueries.incrementAndGet();
        GlobalSearchScope fileScope = GlobalSearchScope.fileScope(clazz.getContainingFile());
        IdIndexEntry key = new IdIndexEntry("Foo", true);
        boolean hasId = !FileBasedIndex.getInstance().getContainingFiles(IdIndex.NAME, key, fileScope).isEmpty();
        return CachedValueProvider.Result.create(hasId, PsiModificationTracker.MODIFICATION_COUNT);
      });
      CachedValue<String> plainValue = CachedValuesManager.getManager(getProject()).createCachedValue(() -> {
        plainQueries.incrementAndGet();
        return CachedValueProvider.Result.create("x", PsiModificationTracker.MODIFICATION_COUNT);
      });

      // index queries aren't cached
      for (int i = 0; i < 5; i++) {
        assertEquals(clazz, ReadAction.computeBlocking(
          () -> FileBasedIndex.getInstance().ignoreDumbMode(DumbModeAccessType.RELIABLE_DATA_ONLY, asComputable(stubQuery))));
      }
      assertTrue(indexQueries.get() >= 5);

      indexQueries.set(0);
      assertTrue(ReadAction.computeBlocking(
        () -> FileBasedIndex.getInstance().ignoreDumbMode(DumbModeAccessType.RAW_INDEX_DATA_ACCEPTABLE, asComputable(idQuery))));
      assertTrue(ReadAction.computeBlocking(
        () -> FileBasedIndex.getInstance().ignoreDumbMode(DumbModeAccessType.RELIABLE_DATA_ONLY, asComputable(idQuery))));
      assertTrue(indexQueries.get() >= 2);

      // non-index queries should work as usual
      for (int i = 0; i < 3; i++) {
        assertEquals("x", ReadAction.computeBlocking(
          () -> FileBasedIndex.getInstance().ignoreDumbMode(DumbModeAccessType.RAW_INDEX_DATA_ACCEPTABLE, asComputable(plainValue))));
        assertEquals("x", ReadAction.computeBlocking(
          () -> FileBasedIndex.getInstance().ignoreDumbMode(DumbModeAccessType.RELIABLE_DATA_ONLY, asComputable(plainValue))));
      }
      assertTrue(plainQueries.get() > 0 && plainQueries.get() < 3 * 2);

      // cache queries inside single ignoreDumbMode
      indexQueries.set(0);
      EdtTestUtil.runInEdtAndWait(() -> getPsiManager().dropPsiCaches());
      ReadAction.runBlocking(() -> FileBasedIndex.getInstance()
        .ignoreDumbMode(DumbModeAccessType.RAW_INDEX_DATA_ACCEPTABLE, () -> {
          for (int i = 0; i < 5; i++) {
            assertTrue(idQuery.getValue());
          }
          assertTrue(indexQueries.get() > 0 && indexQueries.get() < 5);
        }));

      indexQueries.set(0);
      EdtTestUtil.runInEdtAndWait(() -> getPsiManager().dropPsiCaches());
      ReadAction.runBlocking(() -> FileBasedIndex.getInstance()
        .ignoreDumbMode(DumbModeAccessType.RELIABLE_DATA_ONLY, () -> {
          for (int i = 0; i < 5; i++) {
            assertEquals(clazz, stubQuery.getValue());
          }
          assertTrue(indexQueries.get() > 0 && indexQueries.get() < 5);
        }));
    });
  }

  @Test
  public void test_no_caching_on_write_action_inside_ignoreDumbMode() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    RecursionManager.disableMissedCacheAssertions(myFixture.getTestRootDisposable());

    PsiClass clazz = myFixture.addClass("class Foo {}");
    assertEquals(clazz, ReadAction.computeBlocking(() -> myFixture.findClass("Foo")));

    DumbModeTestUtils.runInDumbModeSynchronously(getProject(), () -> {
      CachedValue<PsiClass> stubQuery = CachedValuesManager.getManager(getProject()).createCachedValue(() -> {
        return CachedValueProvider.Result.create(myFixture.getJavaFacade().findClass("Foo", GlobalSearchScope.allScope(getProject())),
                                                 PsiModificationTracker.MODIFICATION_COUNT);
      });

      EdtTestUtil.runInEdtAndWait(() -> FileBasedIndex.getInstance().ignoreDumbMode(DumbModeAccessType.RELIABLE_DATA_ONLY, () -> {
        assertEquals(clazz, stubQuery.getValue());
        WriteCommandAction.runWriteCommandAction(getProject(), (Computable<PsiElement>)() -> clazz.setName("Bar"));
        assertNull(stubQuery.getValue());
      }));
    });
  }

  @Test
  public void test_indexes_should_be_wiped_after_scratch_removal() {
    withAllEntitiesInWorkspaceFromProvidersDefinedOnEdt(() -> {
      VirtualFile file =
        ScratchRootType.getInstance().createScratchFile(getProject(), "Foo.java", JavaLanguage.INSTANCE, "class Foo {}");
      int fileId = ((VirtualFileWithId)file).getId();
      deleteOnTearDown(file);

      FileBasedIndexImpl fileBasedIndex = (FileBasedIndexImpl)FileBasedIndex.getInstance();
      ID<Integer, Void> trigramId = TrigramIndex.INDEX_ID;

      ReadAction.runBlocking(() -> fileBasedIndex.ensureUpToDate(trigramId, getProject(), GlobalSearchScope.everythingScope(getProject())));
      try {
        assertThat(fileBasedIndex.getIndex(trigramId).getIndexedFileData(fileId).values()).isNotEmpty();

        WriteCommandAction.runWriteCommandAction(getProject(), (ThrowableComputable<?, IOException>)() -> {
          file.delete(null);
          return null;
        });
        ReadAction.runBlocking(() -> fileBasedIndex.ensureUpToDate(trigramId, getProject(), GlobalSearchScope.everythingScope(getProject())));
        assertThat(fileBasedIndex.getIndex(trigramId).getIndexedFileData(fileId).values()).isEmpty();
      }
      catch (StorageException | IOException e) {
        throw new RuntimeException(e);
      }
    });
  }

  @Test
  public void test_requestReindex() {
    withAllEntitiesInWorkspaceFromProvidersDefinedOnEdt(() -> {
      VirtualFile file = ScratchRootType.getInstance().createScratchFile(getProject(), "Foo.java", JavaLanguage.INSTANCE, "class Foo {}");
      deleteOnTearDown(file);

      EdtTestUtil.runInEdtAndWait(
        () -> CountingFileBasedIndexExtension.registerCountingFileBasedIndex(codeInsightFixture.get().getTestRootDisposable()));

      ReadAction.runBlocking(
        () -> FileBasedIndex.getInstance().getFileData(CountingFileBasedIndexExtension.getINDEX_ID(), file, getProject()));
      assertTrue(CountingFileBasedIndexExtension.getCOUNTER().get() > 0);

      CountingFileBasedIndexExtension.getCOUNTER().set(0);
      FileBasedIndex.getInstance().requestReindex(file);

      ReadAction.runBlocking(
        () -> FileBasedIndex.getInstance().getFileData(CountingFileBasedIndexExtension.getINDEX_ID(), file, getProject()));
      assertTrue(CountingFileBasedIndexExtension.getCOUNTER().get() > 0);
    });
  }

  private void withAllEntitiesInWorkspaceFromProvidersDefinedOnEdt(Runnable block) {
    EdtTestUtil.runInEdtAndWait(
      () -> WorkspaceEntityLifecycleSupporterUtils.INSTANCE.setUpAllEntitiesInWorkspaceFromProvidersDefinedOnEdt(getProject()));
    IndexingTestUtil.waitUntilIndexesAreReady(getProject());
    try {
      block.run();
    }
    finally {
      EdtTestUtil.runInEdtAndWait(
        () -> WorkspaceEntityLifecycleSupporterUtils.INSTANCE.tearDownAllEntitiesInWorkspaceFromProvidersDefinedOnEdt(getProject()));
    }
  }

  @Test
  public void test_modified_excluded_file_not_present_in_index() throws StorageException, IOException {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    // we don't update excluded file index data, so we should wipe it to be consistent
    VirtualFile file = myFixture.addFileToProject("src/to_be_excluded/A.java", "class A {}").getVirtualFile();
    assertNotNull(findClass("A"));
    int fileId = ((VirtualFileWithId)file).getId();

    FileBasedIndexImpl fileBasedIndex = (FileBasedIndexImpl)FileBasedIndex.getInstance();
    Project project = getProject();
    ID<Integer, Void> trigramId = TrigramIndex.INDEX_ID;
    UpdatableIndex<Integer, Void, FileContent, ?> trigramIndex = fileBasedIndex.getIndex(trigramId);

    ReadAction.runBlocking(() -> fileBasedIndex.ensureUpToDate(trigramId, project, GlobalSearchScope.everythingScope(project)));
    assertFalse(
      trigramIndex.getIndexedFileData(fileId).isEmpty(),
      "trigramIndex[#" + fileId + "] must contain something"
    );


    VirtualFile parentDir = file.getParent();
    PsiTestUtil.addExcludedRoot(myFixture.getModule(), parentDir);
    WriteAction.runAndWait(() -> VfsUtil.saveText(file, "class B {}"));

    //expect the file's data to be removed from index after the file belonging to excluded dir
    ReadAction.runBlocking(() -> fileBasedIndex.ensureUpToDate(trigramId, project, GlobalSearchScope.everythingScope(project)));
    Map<Integer, Void> indexedDataForFile = trigramIndex.getIndexedFileData(fileId);
    assertTrue(
      indexedDataForFile.isEmpty(),
      "trigramIndex[#" + fileId + "](=" + indexedDataForFile + ") must be empty (parent directory was marked as 'excluded')"
    );
    IndexingRequestToken indexingRequest = project.getService(ProjectIndexingDependenciesService.class).getLatestIndexingRequestToken();
    assertFalse(
      IndexingFlag.isFileIndexed(file, indexingRequest.getFileIndexingStamp(file)),
      "file[#" + fileId + "] should _not_ be indexed (parent directory was marked as 'excluded')"
    );
  }

  @Test
  public void test_modified_excluded_file_not_present_in_indexable_files_filter() throws IOException {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    VirtualFile file = myFixture.addFileToProject("src/to_be_excluded/A.java", "class A {}").getVirtualFile();
    assertNotNull(findClass("A"));

    FileBasedIndexImpl fileBasedIndex = (FileBasedIndexImpl)FileBasedIndex.getInstance();
    int fileId = ((VirtualFileWithId)file).getId();

    fileBasedIndex.getChangedFilesCollector().ensureUpToDate();
    assertNotNull(fileBasedIndex.getIndexableFilesFilterHolder().findProjectForFile(fileId));

    VirtualFile parentDir = file.getParent();
    PsiTestUtil.addExcludedRoot(myFixture.getModule(), parentDir);
    WriteAction.runAndWait(() -> VfsUtil.saveText(file, "class B {}"));

    fileBasedIndex.getChangedFilesCollector().ensureUpToDate();
    assertNull(fileBasedIndex.getIndexableFilesFilterHolder().findProjectForFile(fileId));
  }

  @Test
  public void test_dirty_file_transfers_between_collectors_in_fbi() throws IOException {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    VirtualFile file = myFixture.addFileToProject("A.java", "class A {}").getVirtualFile();

    FileBasedIndexImpl fileBasedIndex = (FileBasedIndexImpl)FileBasedIndex.getInstance();
    int fileId = ((VirtualFileWithId)file).getId();

    assertTrue(fileBasedIndex.getChangedFilesCollector().getDirtyFiles().getProjectDirtyFiles(null).containsFile(fileId));
    assertFalse(fileBasedIndex.getFilesToUpdateCollector().getDirtyFiles().getProjectDirtyFiles(null).containsFile(fileId));
    fileBasedIndex.getChangedFilesCollector().ensureUpToDate(); // schedule file for update
    // now new file is already added to ProjectIndexableFilesFilter and should be moved to the dirty files queue of the project
    assertFalse(fileBasedIndex.getChangedFilesCollector().getDirtyFiles().getProjectDirtyFiles(getProject()).containsFile(fileId));
    assertTrue(fileBasedIndex.getFilesToUpdateCollector().getDirtyFiles().getProjectDirtyFiles(getProject()).containsFile(fileId));

    WriteAction.runAndWait(() -> VfsUtil.saveText(file, "class B {}")); // add new file event
    assertTrue(fileBasedIndex.getChangedFilesCollector().getDirtyFiles().getProjectDirtyFiles(getProject()).containsFile(fileId));
    assertTrue(fileBasedIndex.getFilesToUpdateCollector().getDirtyFiles().getProjectDirtyFiles(getProject()).containsFile(fileId));
  }

  @Test
  public void test_stub_index_updated_after_language_level_change() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    VirtualFile file = myFixture.addFileToProject("src1/A.java", "class A {}").getVirtualFile();
    FilePropertyKey<LanguageLevel> javaLanguageLevelKey =
      FilePropertyPusher.EP_NAME.findExtension(JavaLanguageLevelPusher.class).getFilePropertyKey();

    LanguageLevel languageLevel = javaLanguageLevelKey.getPersistentValue(file.getParent());
    assertNotNull(languageLevel);
    assertNotNull(findClass("A"));

    // be a :hacker:😀
    // do it manually somehow
    // seems property pushers are crazy, we know it from its name
    javaLanguageLevelKey.setPersistentValue(file.getParent(), null);
    // fire any event
    EdtTestUtil.runInEdtAndWait(() -> FileContentUtilCore.reparseFiles(file));

    assertNull(javaLanguageLevelKey.getPersistentValue(file.getParent()));
    assertNull(findClass("A"));

    // and return everything to a normal state
    javaLanguageLevelKey.setPersistentValue(file.getParent(), languageLevel);
    EdtTestUtil.runInEdtAndWait(() -> FileContentUtilCore.reparseFiles(file));

    assertNotNull(javaLanguageLevelKey.getPersistentValue(file.getParent()));
    assertNotNull(findClass("A"));
  }

  private static <T> ThrowableComputable<T, RuntimeException> asComputable(CachedValue<T> cachedValue) {
    return () -> cachedValue.getValue();
  }

  private void deleteOnTearDown(VirtualFile fileOrDir) {
    Disposer.register(codeInsightFixture.get().getTestRootDisposable(), () -> VfsTestUtil.deleteFile(fileOrDir));
  }

  @Test
  public void test_essential_GlobalSearchScopes_implement_VirtualFileEnumeration() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    VirtualFile src = myFixture.addFileToProject("src1/A.java", "class A { int xxxyyy;}").getVirtualFile();
    assertNotNull(findClass("A"));
    VirtualFile scratch = ScratchRootType.getInstance().createScratchFile(getProject(), "Foo.java", JavaLanguage.INSTANCE, "class Foo { }");
    deleteOnTearDown(scratch);

    ReadAction.runBlocking(() -> {
      assertNotNull(VirtualFileEnumeration.extract(new ModuleWithDependentsScope(getProject(), Collections.singletonList(getModule()))));
      assertNotNull(VirtualFileEnumeration.extract(getModule().getModuleWithDependenciesScope()));
      assertNotNull(VirtualFileEnumeration.extract(getModule().getModuleWithDependentsScope()));
      assertNotNull(VirtualFileEnumeration.extract(ScratchesSearchScope.getScratchesScope(getProject())));
      assertNotNull(VirtualFileEnumeration.extract(getModule().getModuleScope()));

      VirtualFileEnumeration scratchEnum = VirtualFileEnumeration.extract(ScratchesSearchScope.getScratchesScope(getProject()));
      assertTrue(scratchEnum.contains(((VirtualFileWithId)scratch).getId()));
      assertFalse(scratchEnum.contains(((VirtualFileWithId)src).getId()));
      VirtualFileEnumeration moduleEnum = VirtualFileEnumeration.extract(getModule().getModuleScope());
      assertFalse(moduleEnum.contains(((VirtualFileWithId)scratch).getId()));
      assertTrue(moduleEnum.contains(((VirtualFileWithId)src).getId()));

      // assert that union merges enumerations correctly
      GlobalSearchScope scratchPlusSrc = getModule().getModuleScope().uniteWith(ScratchesSearchScope.getScratchesScope(getProject()));
      VirtualFileEnumeration scratchPlusSrcEnum = VirtualFileEnumeration.extract(scratchPlusSrc);
      assertNotNull(scratchPlusSrcEnum);
      assertTrue(scratchPlusSrcEnum.contains(((VirtualFileWithId)scratch).getId()));
      assertTrue(scratchPlusSrcEnum.contains(((VirtualFileWithId)src).getId()));
    });

    VirtualFile src2 = myFixture.addFileToProject("src1/B.java", "class B { }").getVirtualFile();
    ReadAction.runBlocking(() -> {
      GlobalSearchScope files = GlobalSearchScope.filesScope(getProject(), Arrays.asList(src, src2));
      GlobalSearchScope filesAndSrc = getModule().getModuleScope().intersectWith(files);
      VirtualFileEnumeration filesAndSrcEnum = VirtualFileEnumeration.extract(filesAndSrc);
      assertNotNull(filesAndSrcEnum);
      assertFalse(filesAndSrcEnum.contains(((VirtualFileWithId)scratch).getId()));
      assertTrue(filesAndSrcEnum.contains(((VirtualFileWithId)src).getId()));
      assertTrue(filesAndSrcEnum.contains(((VirtualFileWithId)src2).getId()));
    });

    VirtualFile scratchTxt = ScratchRootType.getInstance().createScratchFile(getProject(), "Foo.txt", PlainTextLanguage.INSTANCE, "xxx");
    ReadAction.runBlocking(() -> {
      assertTrue(ScratchesSearchScope.getScratchesScope(getProject()).contains(scratchTxt));
      GlobalSearchScope scratchJava =
        GlobalSearchScope.getScopeRestrictedByFileTypes(ScratchesSearchScope.getScratchesScope(getProject()), JavaFileType.INSTANCE);
      assertFalse(scratchJava.contains(scratchTxt));
      VirtualFileEnumeration scratchJavaEnum = VirtualFileEnumeration.extract(scratchJava);
      assertNotNull(scratchJavaEnum);
      assertTrue(scratchJavaEnum.contains(((VirtualFileWithId)scratch).getId()));
      assertFalse(scratchJavaEnum.contains(((VirtualFileWithId)src).getId()));
      assertFalse(scratchJavaEnum.contains(((VirtualFileWithId)src2).getId()));
    });
  }

  @Test
  public void test_traceKeyHashToVirtualFileMapping() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    TracingFileBasedIndexExtension extension = EdtTestUtil.runInEdtAndGet(
      () -> TracingFileBasedIndexExtension.registerTracingFileBasedIndex(myFixture.getTestRootDisposable()));

    myFixture.addFileToProject("src/TestFoo.java", "class TestFoo { }").getVirtualFile();

    FileBasedIndex fileBasedIndex = FileBasedIndex.getInstance();

    var processor = new Processor<String>() {
      final AtomicInteger processed = new AtomicInteger(0);

      @Override
      public boolean process(String i) {
        processed.incrementAndGet();
        return true;
      }

      void reset() {
        processed.set(0);
      }
    };

    // process without a filter that should ignore a file, so we get 1 in the filter
    ReadAction.runBlocking(() -> fileBasedIndex.processAllKeys(extension.getName(), processor, getProject()));
    assertEquals(1, processor.processed.get());

    processor.reset();

    // process with a filter that should ignore a file, so we get 0 in the filter
    TracingIdFilter filter = TracingFileBasedIndexExtension.Companion.getIdFilter();
    ReadAction.runBlocking(() -> fileBasedIndex.processAllKeys(extension.getName(),
                                                               processor,
                                                               GlobalSearchScope.everythingScope(getProject()),
                                                               filter
    ));

    assertEquals(0, processor.processed.get());
  }
}
