// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileTypes.impl;

import com.intellij.concurrency.ConcurrentCollectionFactory;
import com.intellij.diagnostic.PluginException;
import com.intellij.ide.highlighter.ArchiveFileType;
import com.intellij.ide.highlighter.ModuleFileType;
import com.intellij.ide.highlighter.ProjectFileType;
import com.intellij.ide.highlighter.WorkspaceFileType;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.ide.plugins.IdeaPluginDescriptorImpl;
import com.intellij.ide.plugins.PluginDescriptorLoadUtilsKt;
import com.intellij.ide.plugins.PluginManagerCore;
import com.intellij.mock.MockLocalFileSystem;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.AccessToken;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.application.ex.ApplicationManagerEx;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.components.ComponentManagerEx;
import com.intellij.openapi.diagnostic.DefaultLogger;
import com.intellij.openapi.diagnostic.FrequentEventDetector;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.extensions.DefaultPluginDescriptor;
import com.intellij.openapi.extensions.PluginDescriptor;
import com.intellij.openapi.extensions.PluginId;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.impl.LoadTextUtil;
import com.intellij.openapi.fileTypes.ExactFileNameMatcher;
import com.intellij.openapi.fileTypes.ExtensionFileNameMatcher;
import com.intellij.openapi.fileTypes.FileNameMatcher;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.FileTypeConsumer;
import com.intellij.openapi.fileTypes.FileTypeEvent;
import com.intellij.openapi.fileTypes.FileTypeFactory;
import com.intellij.openapi.fileTypes.FileTypeListener;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.fileTypes.FileTypeRegistry.FileTypeDetector;
import com.intellij.openapi.fileTypes.FileTypes;
import com.intellij.openapi.fileTypes.LanguageFileType;
import com.intellij.openapi.fileTypes.NativeFileType;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.fileTypes.StdFileTypes;
import com.intellij.openapi.fileTypes.UnknownFileType;
import com.intellij.openapi.fileTypes.UserBinaryFileType;
import com.intellij.openapi.fileTypes.ex.FakeFileType;
import com.intellij.openapi.fileTypes.ex.FileTypeChooser;
import com.intellij.openapi.fileTypes.ex.FileTypeIdentifiableByVirtualFile;
import com.intellij.openapi.fileTypes.ex.FileTypeManagerEx;
import com.intellij.openapi.fileTypes.impl.ConflictingFileTypeMappingTracker.ResolveConflictResult;
import com.intellij.openapi.fileTypes.impl.FileTypeManagerImpl.FileTypeWithDescriptor;
import com.intellij.openapi.fileTypes.impl.RemovedMappingTracker.RemovedMapping;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.updateSettings.impl.pluginsAdvertisement.PluginAdvertiserExtensionsStateService;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.InvalidDataException;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.openapi.util.ModificationTracker;
import com.intellij.openapi.util.NlsContexts.Label;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.WriteExternalException;
import com.intellij.openapi.util.io.ByteSequence;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.AsyncFileListener;
import com.intellij.openapi.vfs.CharsetToolkit;
import com.intellij.openapi.vfs.CharsetToolkit.GuessedEncoding;
import com.intellij.openapi.vfs.PersistentFSConstants;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.vfs.VirtualFileSystem;
import com.intellij.openapi.vfs.encoding.EncodingProjectManager;
import com.intellij.openapi.vfs.encoding.EncodingProjectManagerImpl;
import com.intellij.openapi.vfs.newvfs.BulkFileListener;
import com.intellij.openapi.vfs.newvfs.RefreshQueue;
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.openapi.vfs.newvfs.impl.CachedFileType;
import com.intellij.openapi.vfs.newvfs.impl.FakeVirtualFile;
import com.intellij.psi.PsiBinaryFile;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiPlainTextFile;
import com.intellij.psi.PsiTreeChangeAdapter;
import com.intellij.psi.PsiTreeChangeEvent;
import com.intellij.psi.impl.PsiManagerEx;
import com.intellij.testFramework.ExtensionTestUtil;
import com.intellij.testFramework.PerformanceUnitTest;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.ServiceContainerUtil;
import com.intellij.testFramework.TestLoggerFactory;
import com.intellij.testFramework.TestLoggerKt;
import com.intellij.testFramework.junit5.RegistryKey;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ArrayUtil;
import com.intellij.util.ExceptionUtil;
import com.intellij.util.FileContentUtilCore;
import com.intellij.util.ForcefulReparseModificationTracker;
import com.intellij.util.PatternUtil;
import com.intellij.util.ThrowableRunnable;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.ui.EDT;
import com.intellij.util.ui.UIUtil;
import org.intellij.lang.annotations.Language;
import org.jdom.Element;
import org.jdom.JDOMException;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.function.Executable;

import javax.swing.Icon;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.lang.ref.Reference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Modifier;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.disposableFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@TestApplication
public class FileTypesTest {
  private static final Logger LOG = Logger.getInstance(FileTypesTest.class);

  @SuppressWarnings("deprecation")
  private final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);
  private final TestFixture<Path> tempDirFixture = tempPathFixture();
  private final TestFixture<Disposable> disposableFixture = disposableFixture();

  private List<ResolveConflictResult> myConflicts;
  private FileTypeManagerImpl myFileTypeManager;
  private Element myGlobalStateBefore;

  @BeforeEach
  void setUp() throws Exception {
    // we test against myFileTypeManager instance only, standard FileTypeManager.getInstance() must not be changed in any way
    myFileTypeManager = new FileTypeManagerImpl(((ComponentManagerEx)ApplicationManager.getApplication()).getCoroutineScope());
    myFileTypeManager.listenAsyncVfsEvents();
    myFileTypeManager.initializeComponent();
    myFileTypeManager.getRegisteredFileTypes();
    myFileTypeManager.reDetectAsync(true);
    assumeTrue(
      PlatformTestUtil.isUnderCommunityClassPath(),
      "This test must be run under the community classpath (e.g., `intellij.platform.tests`)," +
      " because otherwise everything would break thanks to weird HelmYamlLanguage" +
      " which is created on each HelmYamlFileType registration which happens a lot in these tests");
    myConflicts = new ArrayList<>();
    myFileTypeManager.setConflictResultConsumer(myConflicts::add);
    myGlobalStateBefore = ((FileTypeManagerImpl)FileTypeManagerEx.getInstanceEx()).getState();
  }

  @AfterEach
  void tearDown() throws Exception {
    if (myFileTypeManager == null) return;
    try {
      myFileTypeManager.setConflictResultConsumer(null);
      myConflicts = null;
      assertFileTypeIsUnregistered(new MyCustomImageFileType());
      assertFileTypeIsUnregistered(new MyCustomImageFileType2());
      assertFileTypeIsUnregistered(new MyTestFileType());
      assertFileTypeIsUnregistered(new MyHaskellFileType());
      assertThat(myFileTypeManager.getRemovedMappingTracker().getRemovedMappings()).isEmpty();
      myFileTypeManager.reDetectAsync(false);
      assertNull(myFileTypeManager.findFileTypeByName("x." + MyTestFileType.EXTENSION));
      assertNull(myFileTypeManager.getExtensionMap().findByExtension(MyTestFileType.EXTENSION));
      myFileTypeManager.detectionService.drainReDetectQueue();
      Disposer.dispose(myFileTypeManager);
      FileTypeManagerImpl globalFileTypeManager = (FileTypeManagerImpl)FileTypeManagerEx.getInstanceEx();
      Element globalStateAfter = globalFileTypeManager.getState();
      globalFileTypeManager.drainReDetectQueue();
      assertEquals(JDOMUtil.writeElement(myGlobalStateBefore), JDOMUtil.writeElement(globalStateAfter));
    }
    finally {
      myFileTypeManager = null;
      myGlobalStateBefore = null;
    }
  }

  @Test
  public void testMaskExclude() {
    String pattern1 = "a*b.c?d";
    String pattern2 = "xxx";
    WriteAction.runAndWait(() -> myFileTypeManager.setIgnoredFilesList(pattern1 + ";" + pattern2));
    checkIgnored("ab.cxd");
    checkIgnored("axb.cxd");
    checkIgnored("xxx");
    checkNotIgnored("ax.cxx");
    checkNotIgnored("ab.cd");
    checkNotIgnored("ab.c__d");
    checkNotIgnored(pattern2 + 'x');
    checkNotIgnored("xx");
    assertTrue(myFileTypeManager.isIgnoredFilesListEqualToCurrent(pattern2 + ";" + pattern1));
    assertFalse(myFileTypeManager.isIgnoredFilesListEqualToCurrent(pattern2 + ";" + "ab.c*d"));
  }

  @Test
  public void testMaskToPattern() {
    for (char i = 0; i < 256; i++) {
      if (i == '?' || i == '*') continue;
      String str = "x" + i + "y";
      assertTrue(PatternUtil.fromMask(str).matcher(str).matches(), "char: " + i + "(" + (int)i + ")");
    }
    String allSymbols = "+.\\*/^?$[]()";
    assertTrue(PatternUtil.fromMask(allSymbols).matcher(allSymbols).matches());
    Pattern pattern = PatternUtil.fromMask("?\\?/*");
    assertTrue(pattern.matcher("a\\b/xyz").matches());
    assertFalse(pattern.matcher("x/a\\b").matches());
  }

  @Test
  public void testAddNewExtension() {
    FileType XML = StdFileTypes.XML;
    FileTypeAssocTable<FileType> associations = new FileTypeAssocTable<>();
    associations.addAssociation(FileTypeManager.parseFromString("*.java"), ArchiveFileType.INSTANCE);
    associations.addAssociation(FileTypeManager.parseFromString("*.xyz"), XML);
    associations.addAssociation(FileTypeManager.parseFromString("SomeSpecial*.java"), XML); // patterns should have precedence over extensions
    assertEquals(XML, associations.findAssociatedFileType("sample.xyz"));
    assertEquals(XML, associations.findAssociatedFileType("SomeSpecialFile.java"));
    checkNotAssociated(XML, "java", associations);
    checkNotAssociated(XML, "iws", associations);
  }

  @Test
  public void testIgnoreOrder() {
    WriteAction.runAndWait(() -> myFileTypeManager.setIgnoredFilesList("a;b"));
    assertEquals("a;b", myFileTypeManager.getIgnoredFilesList());
    WriteAction.runAndWait(() -> myFileTypeManager.setIgnoredFilesList("b;a"));
    assertEquals("b;a", myFileTypeManager.getIgnoredFilesList());
  }

  @Test
  public void testIgnoredFiles() throws IOException {
    VirtualFile file = getVirtualFile(createTempFile(".svn", ""));
    assertTrue(myFileTypeManager.isFileIgnored(file));
    assertFalse(myFileTypeManager.isFileIgnored(createTempVirtualFile("x.txt", null, "", StandardCharsets.UTF_8)));
  }

  @Test
  public void testEmptyFileWithoutExtension() throws IOException {
    VirtualFile foo = getVirtualFile(createTempFile("foo", ""));
    WriteAction.runAndWait(() -> myFileTypeManager.associatePattern(DetectedByContentFileType.INSTANCE, "foo"));
    FileType type = myFileTypeManager.getFileTypeByFile(foo); // foo.getFileType() will call FileTypeRegistry.getInstance() which we try to avoid
    assertFalse(type.isBinary(), type.getName());
  }

  private static void checkNotAssociated(@NotNull FileType fileType,
                                         @NotNull String extension,
                                         @NotNull FileTypeAssocTable<FileType> associations) {
    assertFalse(ArrayUtil.contains(extension, associations.getAssociatedExtensions(fileType)));
  }

  private void checkNotIgnored(String fileName) {
    assertFalse(myFileTypeManager.isFileIgnored(fileName));
  }

  private void checkIgnored(String fileName) {
    assertTrue(myFileTypeManager.isFileIgnored(fileName));
  }

  @Test
  public void testRedetectionDoesntRewriteAttributes() throws IOException {
    File dir = createTempDirectory();
    File file = FileUtil.createTempFile(dir, "x", "xxx_xx_xx", true);
    VirtualFile virtualFile = getVirtualFile(file);
    assertNotNull(virtualFile);
    assertEquals(DetectedByContentFileType.INSTANCE, getFileType(virtualFile));
    myFileTypeManager.detectionService.clearDetectedFromContentData(virtualFile);
    clearFileTypeCache();
    assertEquals(DetectedByContentFileType.INSTANCE, getFileType(virtualFile));
  }

  @Test
  public void testAutoDetected() throws IOException {
    File dir = createTempDirectory();
    File file = FileUtil.createTempFile(dir, "x", "xxx_xx_xx", true);
    FileUtil.writeToFile(file, "xxx xxx xxx xxx");
    VirtualFile virtualFile = getVirtualFile(file);
    assertNotNull(virtualFile);
    PsiFile psi = findFile(virtualFile);
    assertTrue(psi instanceof PsiPlainTextFile, String.valueOf(psi));
    assertEquals(FileTypes.PLAIN_TEXT, getFileType(virtualFile));
  }

  @Test
  public void testAutoDetectedWhenDocumentWasCreated() throws IOException {
    File dir = createTempDirectory();
    File file = FileUtil.createTempFile(dir, "x", "xxx_xx_xx", true);
    FileUtil.writeToFile(file, "xxx xxx xxx xxx");
    VirtualFile virtualFile = getVirtualFile(file);
    Document document = ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(virtualFile));
    assertNotNull(document);
    assertEquals(FileTypes.PLAIN_TEXT, getFileType(virtualFile));
  }

  @Test
  public void testAutoDetectionShouldNotBeOverEager() throws IOException {
    File dir = createTempDirectory();
    File file = FileUtil.createTempFile(dir, "x", "xxx_xx_xx", true);
    FileUtil.writeToFile(file, "xxx xxx xxx xxx");
    VirtualFile virtualFile = getVirtualFile(file);
    FileType fileType = getFileType(virtualFile);

    assertEquals(PlainTextFileType.INSTANCE, fileType, myFileTypeManager.getRemovedMappingTracker().getRemovedMappings().toString());
  }

  @Test
  public void testAutoDetectEmptyFile() throws IOException {
    File dir = createTempDirectory();
    File file = FileUtil.createTempFile(dir, "x", "xxx_xx_xx", true);
    VirtualFile virtualFile = getVirtualFile(file);
    assumeTrue(UnknownFileType.INSTANCE.equals(myFileTypeManager.getFileTypeByFileName(virtualFile.getName())));
    assertEquals(DetectedByContentFileType.INSTANCE, getFileType(virtualFile));
    PsiFile psi = findFile(virtualFile);
    assertFalse(psi instanceof PsiBinaryFile, psi.toString());
    assertEquals(DetectedByContentFileType.INSTANCE, getFileType(virtualFile));
    assertThat(ReadAction.computeBlocking(psi::getText)).isEmpty();

    String newText = "x_x_x_x";
    setBinaryContent(virtualFile, newText.getBytes(StandardCharsets.UTF_8));
    assertEquals(FileTypes.PLAIN_TEXT, getFileType(virtualFile));
    runInEdtAndWait(() -> PsiDocumentManager.getInstance(projectFixture.get()).commitAllDocuments());
    PsiFile after = findFile(virtualFile);
    assertTrue(after.isValid());
    assertTrue(after instanceof PsiPlainTextFile);
    assertEquals(newText, ReadAction.computeBlocking(after::getText));
  }

  @Test
  public void testTypingInEmptyAutoDetectedFileMustChangeTheFileTypeAfterSave() throws IOException, JDOMException {
    File dir = createTempDirectory();
    File file = FileUtil.createTempFile(dir, "x", "xxx_xx_xx", true);
    VirtualFile virtualFile = getVirtualFile(file);
    assumeTrue(UnknownFileType.INSTANCE.equals(myFileTypeManager.getFileTypeByFileName(virtualFile.getName())));
    assertEquals(DetectedByContentFileType.INSTANCE, getFileType(virtualFile));
    PsiFile psi = findFile(virtualFile);
    assertFalse(psi instanceof PsiBinaryFile, psi.toString());
    assertEquals(DetectedByContentFileType.INSTANCE, getFileType(virtualFile));
    assertThat(ReadAction.computeBlocking(psi::getText)).isEmpty();

    FileTypeWithDescriptor anySaneFtd = ContainerUtil.find(myFileTypeManager.getRegisteredFileTypeWithDescriptors(),
      f -> !(f.fileType() instanceof AbstractFileType) && !f.fileType().isBinary());

    String hashBang = "xxxxx";  // make sure no other hashBang substrings here
    associateHashBang(anySaneFtd, hashBang);

    String hashBangedString = "#!" + hashBang + "\n";
    FileTypeWithDescriptor byHashBang = myFileTypeManager.getExtensionMap().findAssociatedFileTypeByHashBang(hashBangedString);
    assertEquals(anySaneFtd, byHashBang, myFileTypeManager.getExtensionMap()+"\nbyHashBang="+byHashBang+"\nhashBangedString='"+hashBangedString+"'");

    Document document = ReadAction.computeBlocking(() -> PsiDocumentManager.getInstance(projectFixture.get()).getDocument(psi));
    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> {
      for (char c : hashBangedString.toCharArray()) {
        document.insertString(document.getTextLength(), String.valueOf(c));
      }
    });
    runInEdtAndWait(() -> PsiDocumentManager.getInstance(projectFixture.get()).commitAllDocuments());
    runInEdtAndWait(() -> FileDocumentManager.getInstance().saveAllDocuments());
    assertEquals(anySaneFtd.fileType(), getFileType(virtualFile));
    assertEquals(hashBangedString, ReadAction.computeBlocking(() -> findFile(virtualFile).getText()));
  }

  @Test
  public void testAutoDetectTextFileFromContents() throws IOException {
    File dir = createTempDirectory();
    VirtualFile vDir = getVirtualFile(dir);
    VirtualFile vFile = createChildData(vDir, "test.x_x_x_x");
    setFileText(vFile, "text");
    runInEdtAndWait(() -> PsiDocumentManager.getInstance(projectFixture.get()).commitAllDocuments());

    assertEquals(PlainTextFileType.INSTANCE, getFileType(vFile)); // type is autodetected during indexing

    PsiFile psiFile = ReadAction.computeBlocking(() -> PsiManagerEx.getInstanceEx(projectFixture.get()).getFileManager().findFile(vFile)); // autodetect text file if needed
    assertNotNull(psiFile);
    assertEquals(PlainTextFileType.INSTANCE, psiFile.getFileType());
  }

  @Test
  public void testFreezedTemporarilyFileTypeHasHighestPriority() throws IOException {
    File dir = createTempDirectory();
    VirtualFile vDir = getVirtualFile(dir);
    VirtualFile vFile = createChildData(vDir, "test.txt");
    setFileText(vFile, "text");
    runInEdtAndWait(() -> PsiDocumentManager.getInstance(projectFixture.get()).commitAllDocuments());

    assertEquals(PlainTextFileType.INSTANCE, getFileType(vFile), "Sanity: PlainText should be autodetected during indexing");

    MyTestFileType overrideFileType = new MyTestFileType();
    FileTypeOverrider overrider = file -> {
      if (file.equals(vFile)) {
        return overrideFileType;
      }
      else {
        return null;
      }
    };
    ServiceContainerUtil.registerExtension(ApplicationManager.getApplication(), FileTypeOverrider.EP_NAME, overrider, disposableFixture.get());
    assertEquals(overrideFileType, getFileType(vFile), "Sanity: overrideFileType should override default plain text");

    MyCustomImageFileType freezedFileType = new MyCustomImageFileType();
    myFileTypeManager.freezeFileTypeTemporarilyWithProvidedValueIn(vFile, freezedFileType, () -> {
      assertEquals(freezedFileType, myFileTypeManager.getFileTypeByFile(vFile), "freezed type should override everything (1)");
      assertEquals(freezedFileType, myFileTypeManager.getFileTypeByFile(vFile, null), "freezed type should override everything (2)");
      assertTrue(myFileTypeManager.isFileOfType(vFile, freezedFileType), "isFileOfType should be consistent with getFileTypeByFile");
    });
  }

  @Test
  public void testFileTypeChooser() throws IOException {
    File dir = createTempDirectory();
    File file = FileUtil.createTempFile(dir, "x", "xxx_xx_xx", true);
    FileUtil.writeToFile(file, "xxx xxx xxx xxx");
    VirtualFile virtualFile = getVirtualFile(file);
    assertEquals(PlainTextFileType.INSTANCE, FileTypeChooser.getKnownFileTypeOrAssociate(virtualFile, projectFixture.get()));
  }

  @Test
  public void testAutoDetectTextFileEvenOutsideTheProject() throws IOException {
    File d = createTempDirectory();
    File f = new File(d, "xx.asf_das_dfa");
    FileUtil.writeToFile(f, "asd_asd_asd_faf_dsa");
    VirtualFile vFile = getVirtualFile(f);

    assertEquals(PlainTextFileType.INSTANCE, getFileType(vFile));
  }

  @Test
  public void test7BitBinaryIsNotText() throws IOException {
    File d = createTempDirectory();
    byte[] bytes = {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 'x', 'a', 'b'};
    assertEquals(GuessedEncoding.BINARY,
                 new CharsetToolkit(bytes, Charset.defaultCharset(), false).guessFromContent(bytes.length));
    File f = new File(d, "xx.asf_das_dfa");
    FileUtil.writeToFile(f, bytes);

    VirtualFile vFile = getVirtualFile(f);

    assertEquals(UnknownFileType.INSTANCE, getFileType(vFile));
  }

  @Test
  public void test7BitIsText() throws IOException {
    File d = createTempDirectory();
    byte[] bytes = {9, 10, 13, 'x', 'a', 'b'};
    assertEquals(GuessedEncoding.SEVEN_BIT,
                 new CharsetToolkit(bytes, Charset.defaultCharset(), false).guessFromContent(bytes.length));
    File f = new File(d, "xx.asf_das_dfa");
    FileUtil.writeToFile(f, bytes);
    VirtualFile vFile = getVirtualFile(f);

    assertEquals(PlainTextFileType.INSTANCE, getFileType(vFile));
  }

  @Test
  public void testReDetectOnContentChange() throws IOException {
    FileType fileType = myFileTypeManager.getFileTypeByFileName("x" + ModuleFileType.DOT_DEFAULT_EXTENSION);
    assertTrue(fileType instanceof ModuleFileType, fileType.toString());
    fileType = myFileTypeManager.getFileTypeByFileName("x" + ProjectFileType.DOT_DEFAULT_EXTENSION);
    assertTrue(fileType instanceof ProjectFileType, fileType.toString());
    FileType moduleType = myFileTypeManager.findFileTypeByName("IDEA_MODULE");
    assertNotNull(moduleType);
    assertFalse(moduleType.equals(PlainTextFileType.INSTANCE));
    FileType projectType = myFileTypeManager.findFileTypeByName("IDEA_PROJECT");
    assertNotNull(projectType);
    assertFalse(projectType.equals(PlainTextFileType.INSTANCE));

    Set<VirtualFile> detectorCalled = ConcurrentCollectionFactory.createConcurrentSet();
    FileTypeDetector detector = new FileTypeDetector() {
      @Override
      public @Nullable FileType detect(@NotNull VirtualFile file, @NotNull ByteSequence firstBytes, @Nullable CharSequence firstCharsIfText) {
        detectorCalled.add(file);
        String text = firstCharsIfText != null ? firstCharsIfText.toString() : null;
        FileType result = text != null && text.startsWith("TYPE:")
                          ? myFileTypeManager.findFileTypeByName(StringUtil.trimStart(text, "TYPE:"))
                          : null;
        log("T: my detector run for "+file.getName()+"; result: "+(result == null ? null : result.getName())+" (text="+text+")");
        return result;
      }

      @Override
      public int getDesiredContentPrefixLength() {
        return 48;
      }
    };
    runWithDetector(detector, () -> {
      log("T: ------ akj_dhf_ksd_jgf");
      File f = createTempFile("xx.asf_das_dfs", "akj_dhf_ksd_jgf");
      VirtualFile vFile = getVirtualFile(f);
      ensureReDetected(vFile, detectorCalled);
      assertTrue(getFileType(vFile) instanceof PlainTextFileType, getFileType(vFile).toString());

      log("T: ------ TYPE:IDEA_MODULE");
      setFileText(vFile,  "TYPE:IDEA_MODULE");
      ensureReDetected(vFile, detectorCalled);
      assertTrue(getFileType(vFile) instanceof ModuleFileType, getFileType(vFile).toString());

      log("T: ------ TYPE:IDEA_PROJECT");
      setFileText(vFile, "TYPE:IDEA_PROJECT");
      ensureReDetected(vFile, detectorCalled);
      assertTrue(getFileType(vFile) instanceof ProjectFileType, getFileType(vFile).toString());
      log("T: ------");
    });
  }

  private <T extends Throwable> void runWithDetector(@NotNull FileTypeDetector detector, @NotNull ThrowableRunnable<T> runnable) throws T {
    Disposable disposable = Disposer.newDisposable();
    FileTypeDetector.EP_NAME.getPoint().registerExtension(detector, disposable);
    FileTypeManagerImpl fileTypeManager = myFileTypeManager;
    fileTypeManager.toLog = true;
    try {
      runnable.run();
    }
    finally {
      fileTypeManager.toLog = false;
      runInEdtAndWait(() -> Disposer.dispose(disposable));
    }
  }

  private static void log(String message) {
    LOG.debug(message);
    //System.out.println(message);
  }

  private void ensureReDetected(@NotNull VirtualFile vFile, @NotNull Set<VirtualFile> detectorCalled) {
    runInEdtAndWait(() -> PsiDocumentManager.getInstance(projectFixture.get()).commitAllDocuments());
    log("T: ensureReDetected: commit. re-detect queue: " + myFileTypeManager.dumpReDetectQueue());
    runInEdtAndWait(UIUtil::dispatchAllInvocationEvents);
    log("T: ensureReDetected: dispatch. re-detect queue: " + myFileTypeManager.dumpReDetectQueue());
    myFileTypeManager.drainReDetectQueue();
    log("T: ensureReDetected: drain. re-detect queue: " + myFileTypeManager.dumpReDetectQueue());
    runInEdtAndWait(UIUtil::dispatchAllInvocationEvents);
    log("T: ensureReDetected: dispatch. re-detect queue: " + myFileTypeManager.dumpReDetectQueue());
    FileType type = getFileType(vFile);
    log("T: ensureReDetected: getFileType (" + type.getName() + ") re-detect queue: " + myFileTypeManager.dumpReDetectQueue());
    assertTrue(detectorCalled.contains(vFile));
    detectorCalled.clear();
    log("T: ensureReDetected: clear");
  }

  @Test
  public void testReassignTextFileType() {
    doReassignTest(PlainTextFileType.INSTANCE, "dtd");
  }

  private void doReassignTest(@NotNull FileType fileType, @NotNull String newExtension) {
    FileType oldFileType = myFileTypeManager.getFileTypeByExtension(newExtension);
    try {
      DefaultLogger.disableStderrDumping(disposableFixture.get());
      myFileTypeManager.getRegisteredFileTypes(); // ensure pending file types empty

      assertNotSame(FileTypes.UNKNOWN, oldFileType);
      WriteAction.runAndWait(() -> myFileTypeManager.removeAssociatedExtension(fileType, newExtension));
      WriteAction.runAndWait(() -> myFileTypeManager.getRemovedMappingTracker().add(new ExtensionFileNameMatcher(newExtension), oldFileType.getName(), true));
      WriteAction.runAndWait(() -> myFileTypeManager.associateExtension(fileType, newExtension));

      assertEquals(fileType, myFileTypeManager.getFileTypeByFileName("foo." + newExtension));
    }
    finally {
      WriteAction.runAndWait(() -> {
        myFileTypeManager.removeAssociatedExtension(fileType, newExtension);
        myFileTypeManager.getRemovedMappingTracker().removeIf(mapping ->
                                                                mapping.getFileTypeName().equals(oldFileType.getName())
                                                                && mapping.getFileNameMatcher() instanceof ExtensionFileNameMatcher
                                                                && ((ExtensionFileNameMatcher)mapping.getFileNameMatcher()).getExtension().equals(newExtension));
        myFileTypeManager.associateExtension(oldFileType, newExtension);
      });
    }
    assertEquals(oldFileType, myFileTypeManager.getFileTypeByFileName("foo." + newExtension));
  }

  @Test
  public void testRemovedMappingSerialization() {
    Set<FileTypeWithDescriptor> fileTypes = new HashSet<>(myFileTypeManager.getRegisteredFileTypeWithDescriptors());
    FileTypeAssocTable<FileTypeWithDescriptor> table = myFileTypeManager.getExtensionMap().copy();

    FileTypeWithDescriptor fileType = FileTypeManagerImpl.coreDescriptorFor(ArchiveFileType.INSTANCE);
    FileNameMatcher matcher = table.getAssociations(fileType).get(0);

    table.removeAssociation(matcher, fileType);

    WriteAction.runAndWait(() -> myFileTypeManager.setPatternsTable(fileTypes, table));
    myFileTypeManager.getRemovedMappingTracker().add(matcher, fileType.fileType().getName(), true);

    Element state = myFileTypeManager.getState();
    LOG.debug(JDOMUtil.writeElement(state));

    reInitFileTypeManagerComponent(state);

    List<RemovedMappingTracker.RemovedMapping> mappings = myFileTypeManager.getRemovedMappingTracker().getRemovedMappings();
    assertEquals(1, mappings.size());
    assertTrue(mappings.get(0).isApproved());
    assertEquals(matcher, mappings.get(0).getFileNameMatcher());
    myFileTypeManager.getRemovedMappingTracker().clear();
  }

  @Test
  public void testRemovedExactNameMapping() {
    Set<FileTypeWithDescriptor> fileTypes = new HashSet<>(myFileTypeManager.getRegisteredFileTypeWithDescriptors());
    FileTypeAssocTable<FileTypeWithDescriptor> table = myFileTypeManager.getExtensionMap().copy();

    FileTypeWithDescriptor fileType = FileTypeManagerImpl.coreDescriptorFor(ArchiveFileType.INSTANCE);
    ExactFileNameMatcher matcher = new ExactFileNameMatcher("foo.bar");
    table.addAssociation(matcher, fileType);

    table.removeAssociation(matcher, fileType);

    WriteAction.runAndWait(() -> myFileTypeManager.setPatternsTable(fileTypes, table));
    myFileTypeManager.getRemovedMappingTracker().add(matcher, fileType.fileType().getName(), true);

    Element state = myFileTypeManager.getState();
    LOG.debug(JDOMUtil.writeElement(state));

    reInitFileTypeManagerComponent(state);

    List<RemovedMapping> mappings = myFileTypeManager.getRemovedMappingTracker().getRemovedMappings();
    assertTrue(mappings.get(0).isApproved());
    assertEquals(matcher, mappings.get(0).getFileNameMatcher());
    assertThat(myFileTypeManager.getRemovedMappingTracker().removeIf(mapping -> mapping.getFileNameMatcher().equals(matcher))).hasSize(1);
  }

  @Test
  public void testAddExistingExtensionFromFileTypeXToFileTypeYMustSurviveRestart() throws IOException, JDOMException {
    String ext = ((ExtensionFileNameMatcher)Arrays.stream(myFileTypeManager.getRegisteredFileTypes())
      .filter(type -> !(type instanceof AbstractFileType))
      .flatMap(type -> myFileTypeManager.getAssociations(type).stream())
      .filter(association -> association instanceof ExtensionFileNameMatcher)
      .findFirst()
      .orElseThrow()).getExtension();

    FileType type = myFileTypeManager.getFileTypeByExtension(ext);
    FileType otherType = ContainerUtil.find(myFileTypeManager.getRegisteredFileTypes(), t -> !t.equals(type) && t instanceof AbstractFileType);
    // try to assign ext from type to otherType

    WriteAction.runAndWait(() -> myFileTypeManager.associateExtension(otherType, ext));
    assertEquals(otherType, myFileTypeManager.getFileTypeByExtension(ext));
    assertThat(myFileTypeManager.getRemovedMappingTracker().getMappingsForFileType(type.getName())).isEmpty();
    
    @Language("XML")
    String xml = "<blahblah version='" + FileTypeManagerImpl.VERSION + "'>\n" +
                 "   <extensionMap>\n" +
                 "     <mapping ext=\""+ext+"\" type=\"" + otherType.getName()+ "\" />\n" +
                 "     <removed_mapping ext=\""+ext+"\" type=\"" + type.getName()+ "\" approved=\"true\"/>\n" +
                 "   </extensionMap>\n" +
                 "</blahblah>";
    Element element = JDOMUtil.load(xml);

    myFileTypeManager.getRegisteredFileTypes(); // instantiate pending file types
    reInitFileTypeManagerComponent(element);
    assertThat(myConflicts).isEmpty();

    assertEquals(otherType, myFileTypeManager.getFileTypeByExtension(ext));
    assertThat(myFileTypeManager.getRemovedMappingTracker().getMappingsForFileType(type.getName())).isNotEmpty();
    myFileTypeManager.getRemovedMappingTracker().clear();
  }

  @Test
  public void testAddHashBangToReassignedTypeMustSurviveRestart() throws IOException, JDOMException {
    FileTypeWithDescriptor ftd = ContainerUtil.find(myFileTypeManager.getRegisteredFileTypeWithDescriptors(),
      f -> !(f.fileType() instanceof AbstractFileType));

    String hashBang = "xxx";
    associateHashBang(ftd, hashBang);

    assertEquals(ftd, myFileTypeManager.getExtensionMap().findAssociatedFileTypeByHashBang("#!" + hashBang+"\n"));
  }

  private void associateHashBang(@NotNull FileTypeWithDescriptor ftd, @NotNull String hashBang) throws IOException, JDOMException {
    @Language("XML")
    String xml = "<blahblah version='" + FileTypeManagerImpl.VERSION + "'>\n" +
                 "   <extensionMap>\n" +
                 "     <hashBang value=\"" + hashBang + "\" type=\"" + ftd.getName() + "\" />\n" +
                 "   </extensionMap>\n" +
                 "</blahblah>";
    Element element = JDOMUtil.load(xml);

    myFileTypeManager.getRegisteredFileTypes(); // instantiate pending file types
    reInitFileTypeManagerComponent(element);
    assertThat(myConflicts).isEmpty();
  }

  @Test
  public void testReassignedPredefinedFileType() {
    FileType perlType = myFileTypeManager.getFileTypeByFileName("foo.pl");
    assertEquals("Perl", perlType.getName());
    assertEquals(PlainTextFileType.INSTANCE, myFileTypeManager.getFileTypeByFileName("foo.txt"));
    doReassignTest(perlType, "txt");
  }

  @Test
  public void testReAddedMapping() {
    ArchiveFileType fileType = ArchiveFileType.INSTANCE;
    FileNameMatcher matcher = myFileTypeManager.getAssociations(fileType).get(0);
    myFileTypeManager.getRemovedMappingTracker().add(matcher, fileType.getName(), true);

    WriteAction.runAndWait(() -> myFileTypeManager.setPatternsTable(
      new HashSet<>(myFileTypeManager.getRegisteredFileTypeWithDescriptors()), myFileTypeManager.getExtensionMap().copy()));
    assertThat(myFileTypeManager.getRemovedMappingTracker().getRemovedMappings()).isEmpty();
  }

  @Test
  public void testPreserveRemovedMappingForUnknownFileType() {
    myFileTypeManager.getRemovedMappingTracker().add(new ExtensionFileNameMatcher("xxx"), MyTestFileType.NAME, true);
    WriteAction.runAndWait(() -> myFileTypeManager.setPatternsTable(
      new HashSet<>(myFileTypeManager.getRegisteredFileTypeWithDescriptors()), myFileTypeManager.getExtensionMap().copy()));
    assertEquals(1, myFileTypeManager.getRemovedMappingTracker().getRemovedMappings().size());
    myFileTypeManager.getRemovedMappingTracker().clear();
  }

  @Test
  public void testGetRemovedMappings() {
    FileTypeAssocTable<FileTypeWithDescriptor> table = myFileTypeManager.getExtensionMap().copy();
    FileTypeWithDescriptor fileType = FileTypeManagerImpl.coreDescriptorFor(ArchiveFileType.INSTANCE);
    FileNameMatcher matcher = table.getAssociations(fileType).get(0);
    table.removeAssociation(matcher, fileType);
    Map<FileNameMatcher, FileTypeWithDescriptor> reassigned =
      myFileTypeManager.getExtensionMap().getRemovedMappings(table, myFileTypeManager.getRegisteredFileTypeWithDescriptors());
    assertEquals(1, reassigned.size());
  }

  @Test
  public void testRenamedXmlToUnknownAndBack() throws Exception {
    FileType propFileType = myFileTypeManager.getFileTypeByFileName("xx.xml");
    assertEquals("XML", propFileType.getName());
    File file = createTempFile("xx.xml", "<foo></foo>");
    VirtualFile vFile = getVirtualFile(file);
    assertEquals(propFileType, myFileTypeManager.getFileTypeByFile(vFile));

    rename(vFile, "xx.zxm_cnb_zmx_nbc");
    runInEdtAndWait(UIUtil::dispatchAllInvocationEvents);
    assertEquals(PlainTextFileType.INSTANCE, myFileTypeManager.getFileTypeByFile(vFile));

    rename(vFile, "xx.xml");
    myFileTypeManager.drainReDetectQueue();
    for (int i = 0; i < 100; i++) {
      runInEdtAndWait(() -> PsiDocumentManager.getInstance(projectFixture.get()).commitAllDocuments());
      runInEdtAndWait(UIUtil::dispatchAllInvocationEvents);

      assertEquals(propFileType, myFileTypeManager.getFileTypeByFile(vFile));
      assertThat(myFileTypeManager.dumpReDetectQueue()).isEmpty();
    }
  }

  // IDEA-114804 "File types mapped to text are not remapped when a corresponding plugin is installed"
  @Test
  public void testRemappingToInstalledPluginExtension() throws WriteExternalException, InvalidDataException {
    myFileTypeManager.getRegisteredFileTypes();
    WriteAction.runAndWait(() -> myFileTypeManager.associateExtension(PlainTextFileType.INSTANCE, MyTestFileType.EXTENSION));

    Element element = myFileTypeManager.getState();

    FileTypeBean bean = new FileTypeBean();
    bean.name = MyTestFileType.NAME;
    bean.implementationClass = MyTestFileType.class.getName();
    bean.extensions = MyTestFileType.EXTENSION;
    IdeaPluginDescriptorImpl pluginDescriptor =
      PluginDescriptorLoadUtilsKt.readDescriptorFromBytesForTest(Path.of(""), false, "<idea-plugin/>".getBytes(StandardCharsets.UTF_8), PluginId.getId("myPlugin"));
    Disposable disposable = registerFileType(bean, pluginDescriptor);
    try {
      reInitFileTypeManagerComponent(element);
      List<RemovedMapping> mappings = myFileTypeManager.getRemovedMappingTracker().getRemovedMappings();
      assertEquals(1, mappings.size());
      assertEquals(MyTestFileType.NAME, mappings.get(0).getFileTypeName());
    }
    finally {
      WriteAction.runAndWait(() -> Disposer.dispose(disposable));
      WriteAction.runAndWait(() -> myFileTypeManager.removeAssociatedExtension(PlainTextFileType.INSTANCE, MyTestFileType.EXTENSION));
    }
  }

  private void reInitFileTypeManagerComponent(@Nullable Element element) {
    reInitFileTypeManagerComponent(myFileTypeManager, element);
  }

  private static void reInitFileTypeManagerComponent(@NotNull FileTypeManagerImpl fileTypeManager, @Nullable Element element) {
    fileTypeManager.getRegisteredFileTypes();
    fileTypeManager.INSTANTIATED.clear();
    fileTypeManager.getRemovedMappingTracker().clear();
    fileTypeManager.clearStandardFileTypesBeforeTest();
    if (element != null) {
      fileTypeManager.loadState(element);
    }
    fileTypeManager.initializeComponent();
    fileTypeManager.getRegisteredFileTypes();
  }

  @Test
  public void testReadingDefaultFileTypesClearsRemovedPluginAdvertiserMappings() {
    var extensionsStateService = PluginAdvertiserExtensionsStateService.Companion.getInstance();
    var removedExtension = "*.obsolete-default-file-type";
    extensionsStateService.registerLocalPlugin(List.of(new ExtensionFileNameMatcher("obsolete-default-file-type")),
                                                               FileTypeManagerImpl.coreIdeaPluginDescriptor());
    assertNotNull(extensionsStateService.getLocalPlugin(removedExtension));

    reInitFileTypeManagerComponent(myFileTypeManager.getState());

    assertNull(extensionsStateService.getLocalPlugin(removedExtension));
    assertNotNull(extensionsStateService.getLocalPlugin("*.idl"));
  }

  @Test
  public void testRegisterConflictingExtensionMustBeReported() throws WriteExternalException, InvalidDataException {
    String myWeirdExtension = "my_weird_extension";
    WriteAction.runAndWait(() -> myFileTypeManager.associateExtension(PlainTextFileType.INSTANCE, myWeirdExtension));

    Disposable disposable = Disposer.newDisposable();
    try {
      myFileTypeManager.getRegisteredFileTypes(); // ensure pending file types empty
      assertThat(myConflicts).isEmpty();
      createFakeType("myType", "myDisplayName", "myDescription", myWeirdExtension, disposable);
      assertThat(myConflicts).isNotEmpty();
    }
    finally {
      runInEdtAndWait(() -> Disposer.dispose(disposable));
      WriteAction.runAndWait(() -> myFileTypeManager.removeAssociatedExtension(PlainTextFileType.INSTANCE, myWeirdExtension));
    }
  }

  @Test
  public void testPreserveUninstalledPluginAssociations() {
    FileType typeFromPlugin = new MyTestFileType();
    FileTypeFactory factory = new FileTypeFactory() {
      @Override
      public void createFileTypes(@NotNull FileTypeConsumer consumer) {
        consumer.consume(typeFromPlugin);
      }
    };
    Element element = myFileTypeManager.getState();
    Disposable disposable = Disposer.newDisposable();
    try {
      FileTypeFactory.FILE_TYPE_FACTORY_EP.getPoint().registerExtension(factory, disposable);
      reInitFileTypeManagerComponent(element);
      WriteAction.runAndWait(() -> myFileTypeManager.associateExtension(typeFromPlugin, "foo"));
      element = myFileTypeManager.getState();
      Disposable firstDisposable = disposable;
      runInEdtAndWait(() -> Disposer.dispose(firstDisposable));

      disposable = Disposer.newDisposable();
      reInitFileTypeManagerComponent(element);
      element = myFileTypeManager.getState();
      FileTypeFactory.FILE_TYPE_FACTORY_EP.getPoint().registerExtension(factory, disposable);
      reInitFileTypeManagerComponent(element);
      assertEquals(typeFromPlugin, myFileTypeManager.getFileTypeByFileName("foo.foo"));

      runInEdtAndWait(() -> myFileTypeManager.unregisterFileType(typeFromPlugin, FileTypeManagerImpl.coreIdeaPluginDescriptor()));
    }
    finally {
      Disposable lastDisposable = disposable;
      runInEdtAndWait(() -> Disposer.dispose(lastDisposable));
    }
  }

  // IDEA-139409 Persistent message "File type recognized: File extension *.vm was reassigned to VTL"
  @Test
  public void testReassign() throws Exception {
    myFileTypeManager.getRegisteredFileTypes();
    String unresolved = "Velocity Template files";
    assertNull(myFileTypeManager.findFileTypeByName(unresolved));
    @Language("XML")
    String xml = "<component name=\"FileTypeManager\" version=\"13\">\n" +
                 "   <extensionMap>\n" +
                 "      <mapping ext=\"zip\" type=\"" + unresolved + "\" />\n" +
                 "   </extensionMap>\n" +
                 "</component>";
    Element element = JDOMUtil.load(xml);

    reInitFileTypeManagerComponent(element);
    List<RemovedMapping> mappings = myFileTypeManager.getRemovedMappingTracker().getRemovedMappings();
    assertEquals(1, mappings.size());
    assertEquals(ArchiveFileType.INSTANCE.getName(), mappings.get(0).getFileTypeName());
    myFileTypeManager.getRemovedMappingTracker().clear();
    assertEquals(ArchiveFileType.INSTANCE, myFileTypeManager.getFileTypeByExtension("zip"));
    Element map = myFileTypeManager.getState().getChild("extensionMap");
    if (map != null) {
      List<Element> mapping = map.getChildren("mapping");
      assertNull(ContainerUtil.find(mapping, o -> "zip".equals(o.getAttributeValue("ext"))));
    }
  }

  @Test
  public void testRemovedMappingsMustNotLeadToDuplicates() throws Exception {
    @Language("XML")
    String xml = "<blahblah version='" + FileTypeManagerImpl.VERSION + "'>\n" +
                 "   <extensionMap>\n" +
                 "   </extensionMap>\n" +
                 "</blahblah>";
    Element element = JDOMUtil.load(xml);

    myFileTypeManager.getRegisteredFileTypes(); // instantiate pending file types
    reInitFileTypeManagerComponent(element);

    List<RemovedMapping> removedMappings = myFileTypeManager.getRemovedMappingTracker().getRemovedMappings();
    assertThat(removedMappings).isEmpty();

    FileType type = myFileTypeManager.getFileTypeByFileName("x.txt");
    assertEquals(PlainTextFileType.INSTANCE, type);

    RemovedMapping mapping =
      myFileTypeManager.getRemovedMappingTracker().add(new ExtensionFileNameMatcher("txt"), PlainTextFileType.INSTANCE.getName(), true);

    try {
      Element result = myFileTypeManager.getState().getChildren().get(0);
      @Language("XML")
      String expectedXml = """
        <extensionMap>
          <removed_mapping ext="txt" approved="true" type="PLAIN_TEXT" />
        </extensionMap>""";
      assertEquals(expectedXml, JDOMUtil.write(result));
    }
    finally {
      assertThat(myFileTypeManager.getRemovedMappingTracker().removeIf(m -> m.equals(mapping))).hasSize(1);
    }
  }

  @Test
  public void testDefaultFileType() {
    final String extension = "very_rare_extension";
    FileType idl = Objects.requireNonNull(myFileTypeManager.findFileTypeByName("IDL"));
    WriteAction.runAndWait(() -> myFileTypeManager.associatePattern(idl, "*." + extension));

    Element element = myFileTypeManager.getState();
    WriteAction.runAndWait(() -> myFileTypeManager.removeAssociatedExtension(idl, extension));

    reInitFileTypeManagerComponent(element);
    FileType extensions = myFileTypeManager.getFileTypeByExtension(extension);
    assertEquals("IDL", extensions.getName());
    WriteAction.runAndWait(() -> myFileTypeManager.removeAssociatedExtension(idl, extension));
  }

  @Test
  public void testIfDetectorRanThenIdeaReopenedTheDetectorShouldBeReRun() throws IOException {
    UserBinaryFileType stuffType = new UserBinaryFileType() {};
    stuffType.setName("stuffType");

    Set<VirtualFile> detectorCalled = ConcurrentCollectionFactory.createConcurrentSet();

    FileTypeDetector detector = new FileTypeDetector() {
      @Override
      public @Nullable FileType detect(@NotNull VirtualFile file, @NotNull ByteSequence firstBytes, @Nullable CharSequence firstCharsIfText) {
        detectorCalled.add(file);
        FileType result = FileUtil.isHashBangLine(firstCharsIfText, "stuff") ? stuffType : null;
        log("T: my detector for file "+file.getName()+" run. result="+(result == null ? null : result.getName()));
        return result;
      }

      @Override
      public int getDesiredContentPrefixLength() {
        return 48;
      }
    };
    runWithDetector(detector, () -> {
      log("T: ------ akj_dhf_ksd_jgf");
      File f = createTempFile("xx.asf_das_dfs", "akj_dhf_ksd_jgf");
      VirtualFile file = getVirtualFile(f);
      ensureReDetected(file, detectorCalled);
      assertTrue(getFileType(file) instanceof PlainTextFileType, getFileType(file).toString());

      log("T: ------ my");
      setFileText(file,  "#!stuff\nxx");
      ensureReDetected(file, detectorCalled);
      assertEquals(stuffType, getFileType(file));

      log("T: ------ reload");
      myFileTypeManager.drainReDetectQueue();
      runInEdtAndWait(() -> PsiManager.getInstance(projectFixture.get()).dropPsiCaches());

      ensureReDetected(file, detectorCalled);
      assertSame(getFileType(file), stuffType, getFileType(file).toString());
      log("T: ------");
    });
  }

  // redirect getFileType to our own test FileTypeManagerImpl instance
  private @NotNull FileType getFileType(VirtualFile file) {
    return myFileTypeManager.getFileTypeByFile(file);
  }

  private @NotNull File createTempDirectory() throws IOException {
    return Files.createTempDirectory(tempDirFixture.get(), "").toFile();
  }

  private @NotNull File createTempFile(@NotNull String name, @Nullable String text) throws IOException {
    Path file = createTempDirectory().toPath().resolve(name);
    if (text == null) {
      Files.createFile(file);
    }
    else {
      Files.writeString(file, text);
    }
    return file.toFile();
  }

  private @NotNull VirtualFile createTempVirtualFile(@NotNull String fileName,
                                                     byte @Nullable [] bom,
                                                     @NotNull String content,
                                                     @NotNull Charset charset) throws IOException {
    File file = createTempFile(fileName, null);
    FileOutputStream stream = new FileOutputStream(file);
    if (bom != null) {
      stream.write(bom);
    }
    try (OutputStreamWriter writer = new OutputStreamWriter(stream, charset)) {
      writer.write(content);
    }
    return getVirtualFile(file);
  }

  private static @NotNull VirtualFile getVirtualFile(@NotNull File file) {
    return Objects.requireNonNull(StandardFileSystems.local().refreshAndFindFileByPath(file.getAbsolutePath()));
  }

  private static @NotNull VirtualFile createChildData(@NotNull VirtualFile dir, @NotNull String name) throws IOException {
    // requestor must be notnull (for GlobalUndoTest)
    return WriteAction.computeAndWait(() -> dir.createChildData(dir, name));
  }

  private static void setFileText(@NotNull VirtualFile file, @NotNull String text) throws IOException {
    WriteAction.runAndWait(() -> LoadTextUtil.write(null, file, file, text, -1));
  }

  private static void setBinaryContent(@NotNull VirtualFile file, byte @NotNull [] content) throws IOException {
    WriteAction.runAndWait(() -> file.setBinaryContent(content));
  }

  private static void rename(@NotNull VirtualFile vFile, @NotNull String newName) throws IOException {
    WriteCommandAction.writeCommandAction(null).run(() -> vFile.rename(vFile, newName));
  }

  private @Nullable PsiFile findFile(@NotNull VirtualFile file) {
    return ReadAction.computeBlocking(() -> PsiManager.getInstance(projectFixture.get()).findFile(file));
  }

  public void _testStressPlainTextFileWithEverIncreasingLength() throws IOException {
    FrequentEventDetector.disableUntil(disposableFixture.get());

    File f = createTempFile("xx.lkj_lkj_lkj_ljk", "a");
    VirtualFile virtualFile = getVirtualFile(f);
    assertEquals(PlainTextFileType.INSTANCE, getFileType(virtualFile));

    int NThreads = 8;
    int N = 1000;
    Random random = new Random();
    AtomicReference<Exception> exception = new AtomicReference<>();
    List<Thread> threads = ContainerUtil.map(new Object[NThreads], o -> new Thread(() -> {
      try {
        for (int i = 0; i < N; i++) {
          boolean isText = ReadAction.compute(() -> {
            if (getFileType(virtualFile).isBinary()) {
              return false;
            }
            else {
              LoadTextUtil.loadText(virtualFile);
              return true;
            }
          });

          if (random.nextInt(3) == 0) {
            WriteCommandAction.writeCommandAction(projectFixture.get()).run(() -> {
              byte[] bytes = new byte[PersistentFSConstants.MAX_FILE_LENGTH_TO_CACHE + (isText ? 1 : 0)];
              Arrays.fill(bytes, (byte)' ');
              virtualFile.setBinaryContent(bytes);
            });

            LOG.debug(i + "; f = " + f.length() + "; virtualFile=" + virtualFile.getLength() + "; type=" + getFileType(virtualFile));
          }
        }
      }
      catch (Exception e) {
        exception.set(e);
        e.printStackTrace();
        throw new RuntimeException(e);
      }
    }, "reader"));
    threads.forEach(Thread::start);
    for (Thread thread : threads) {
      while (thread.isAlive()) {
        if (exception.get() != null) throw new RuntimeException(exception.get());
        runInEdtAndWait(UIUtil::dispatchAllInvocationEvents); //refresh
      }
    }
    if (exception.get() != null) throw new RuntimeException(exception.get());
  }

  public void _testStressPlainTextFileWithEverIncreasingLength2() throws IOException {
    FrequentEventDetector.disableUntil(disposableFixture.get());

    File f = createTempFile("xx.asd_kjf_hlk_asj_dhf",
                            StringUtil.repeatSymbol(' ', PersistentFSConstants.MAX_FILE_LENGTH_TO_CACHE - 100));
    VirtualFile virtualFile = getVirtualFile(f);
    assertEquals(PlainTextFileType.INSTANCE, getFileType(virtualFile));
    PsiFile psiFile = findFile(virtualFile);
    assertTrue(psiFile instanceof PsiPlainTextFile);

    int NThreads = 1;
    int N = 10;
    List<Thread> threads = ContainerUtil.map(new Object[NThreads], o -> new Thread(() -> {
      for (int i = 0; i < N; i++) {
        ApplicationManager.getApplication().runReadAction(() -> {
          String text = psiFile.getText();
          LOG.debug("text = " + text.length());
        });
        try {
          FileUtil.appendToFile(f, StringUtil.repeatSymbol(' ', 50));
          RefreshQueue.getInstance().refresh(false, false, null, Collections.singletonList(virtualFile));
          LOG.debug("f = " + f.length() + "; virtualFile=" + virtualFile.getLength() +
                    "; psiFile=" + psiFile.isValid() + "; type=" + getFileType(virtualFile));
        }
        catch (IOException e) {
          throw new RuntimeException(e);
        }
      }
    }, "reader"));
    threads.forEach(Thread::start);
    for (Thread thread : threads) {
      while (thread.isAlive()) {
        runInEdtAndWait(UIUtil::dispatchAllInvocationEvents); //refresh
      }
    }
  }

  @Test
  public void testChangeEncodingManuallyForAutoDetectedFileSticks() throws IOException {
    EncodingProjectManagerImpl manager = (EncodingProjectManagerImpl)EncodingProjectManager.getInstance(projectFixture.get());
    String oldProject = manager.getDefaultCharsetName();
    try {
      VirtualFile file = createTempVirtualFile("x.sld_kfj_lsk_dfj", null, "123456789", StandardCharsets.UTF_8);
      runInEdtAndWait(() -> manager.setEncoding(file, CharsetToolkit.WIN_1251_CHARSET));
      file.setCharset(CharsetToolkit.WIN_1251_CHARSET);
      runInEdtAndWait(UIUtil::dispatchAllInvocationEvents);
      myFileTypeManager.drainReDetectQueue();
      runInEdtAndWait(UIUtil::dispatchAllInvocationEvents);

      assertEquals(PlainTextFileType.INSTANCE, getFileType(file));

      runInEdtAndWait(() -> manager.setEncoding(file, StandardCharsets.US_ASCII));
      runInEdtAndWait(UIUtil::dispatchAllInvocationEvents);
      myFileTypeManager.drainReDetectQueue();
      runInEdtAndWait(UIUtil::dispatchAllInvocationEvents);
      assertEquals(StandardCharsets.US_ASCII, file.getCharset());

      runInEdtAndWait(() -> manager.setEncoding(file, StandardCharsets.UTF_8));
      runInEdtAndWait(UIUtil::dispatchAllInvocationEvents);
      myFileTypeManager.drainReDetectQueue();
      runInEdtAndWait(UIUtil::dispatchAllInvocationEvents);
      assertEquals(StandardCharsets.UTF_8, file.getCharset());

      runInEdtAndWait(() -> manager.setEncoding(file, StandardCharsets.US_ASCII));
      runInEdtAndWait(UIUtil::dispatchAllInvocationEvents);
      myFileTypeManager.drainReDetectQueue();
      runInEdtAndWait(UIUtil::dispatchAllInvocationEvents);
      assertEquals(StandardCharsets.US_ASCII, file.getCharset());

      runInEdtAndWait(() -> manager.setEncoding(file, StandardCharsets.UTF_8));
      runInEdtAndWait(UIUtil::dispatchAllInvocationEvents);
      myFileTypeManager.drainReDetectQueue();
      runInEdtAndWait(UIUtil::dispatchAllInvocationEvents);
      assertEquals(StandardCharsets.UTF_8, file.getCharset());
    }
    finally {
      runInEdtAndWait(() -> manager.setDefaultCharsetName(oldProject));
    }
  }

  @Test
  public void testFileTypeBeanByName() {
    assertTrue(myFileTypeManager.getStdFileType(WorkspaceFileType.INSTANCE.getName()) instanceof WorkspaceFileType);
  }

  @Test
  public void testInternalFileTypeBeanIsAlwaysRegistered() {
    FileType[] types = myFileTypeManager.getRegisteredFileTypes();
    assertTrue(ContainerUtil.exists(types, type -> type instanceof WorkspaceFileType));
  }

  @Test
  public void testInternalFileTypeMustBeFoundByFileName() {
    assertInstanceOf(WorkspaceFileType.class, myFileTypeManager.getFileTypeByFileName("foo" + WorkspaceFileType.DOT_DEFAULT_EXTENSION));
  }

  @Test
  public void testInternalFileTypeBeanMustBeFoundByExtensionWithFieldName() {
    assertSame(ModuleFileType.INSTANCE, myFileTypeManager.getFileTypeByExtension(ModuleFileType.DEFAULT_EXTENSION));
  }

  @Test
  public void testIsFileTypeMustRunDetector() throws IOException {
    VirtualFile vFile = createTempVirtualFile("x.bbb", null, "#!archive!!!", StandardCharsets.UTF_8);

    AtomicInteger detectorCalls = new AtomicInteger();
    ExtensionTestUtil.maskExtensions(FileTypeDetector.EP_NAME, Collections.singletonList(new FileTypeDetector() {
        @Override
        public @Nullable FileType detect(@NotNull VirtualFile file, @NotNull ByteSequence firstBytes, @Nullable CharSequence firstCharsIfText) {
          if (file.equals(vFile)) {
            detectorCalls.incrementAndGet();
          }
          if (firstCharsIfText != null && firstCharsIfText.toString().startsWith("#!archive")) {
            return ArchiveFileType.INSTANCE;
          }
          return null;
        }

        @Override
        public int getDesiredContentPrefixLength() {
          return "#!archive".length();
        }
      }), disposableFixture.get());

    assertEquals(ArchiveFileType.INSTANCE, getFileType(vFile));
    assertEquals(ArchiveFileType.INSTANCE, getFileType(vFile));
    assertEquals(1, detectorCalls.get());
  }

  @Test
  public void testEveryLanguageHasOnePrimaryFileType() {
    Map<String, LanguageFileType> map = new HashMap<>();
    for (FileType type : myFileTypeManager.getRegisteredFileTypes()) {
      if (!(type instanceof LanguageFileType languageFileType)) {
        continue;
      }
      if (!languageFileType.isSecondary()) {
        String id = languageFileType.getLanguage().getID();
        LanguageFileType oldFileType = map.get(id);
        if (oldFileType != null) {
          fail("Multiple primary file types for language " + id + ": " + oldFileType.getName() + ", " + languageFileType.getName());
        }
        map.put(id, languageFileType);
      }
    }
  }

  @Test
  public void testDEFAULT_IGNOREDIsSorted() {
    List<String> strings = FileTypeManagerImpl.DEFAULT_IGNORED;
    List<String> sorted = strings.stream().sorted().collect(Collectors.toList());
    assertEquals(sorted, FileTypeManagerImpl.DEFAULT_IGNORED, "FileTypeManagerImpl.DEFAULT_IGNORED entries must be sorted");
  }

  @Test
  public void testRegisterUnregisterExtension() {
    FileTypeBean bean = new FileTypeBean();
    bean.name = MyTestFileType.NAME;
    bean.implementationClass = MyTestFileType.class.getName();
    Disposable disposable = registerFileType(bean, FileTypeManagerImpl.coreIdeaPluginDescriptor());

    assertNotNull(myFileTypeManager.findFileTypeByName(MyTestFileType.NAME));
    WriteAction.runAndWait(() -> Disposer.dispose(disposable));
    assertNull(myFileTypeManager.findFileTypeByName(MyTestFileType.NAME));
  }

  @Test
  public void testFileTypeIsInstantiatedOnFirstLookup() {
    FileTypeBean bean = new FileTypeBean();
    bean.name = MyTestFileType.NAME;
    bean.implementationClass = MyTestFileType.class.getName();
    bean.extensions = MyTestFileType.EXTENSION;
    Disposable disposable = registerFileType(bean, FileTypeManagerImpl.coreIdeaPluginDescriptor());
    try {
      assertFalse(myFileTypeManager.INSTANTIATED.contains(bean.name));
      assertInstanceOf(MyTestFileType.class, myFileTypeManager.getFileTypeByExtension(MyTestFileType.EXTENSION));
      assertTrue(myFileTypeManager.INSTANTIATED.contains(bean.name));
      assertSame(myFileTypeManager.findFileTypeByName(bean.name),
                 myFileTypeManager.getFileTypeByFileName("test." + MyTestFileType.EXTENSION));
    }
    finally {
      WriteAction.runAndWait(() -> Disposer.dispose(disposable));
    }
  }

  @Test
  public void testDeferredFileTypeEventsKeepLookupsCurrent() throws IOException {
    VirtualFile file = createTempVirtualFile("pending." + MyTestFileType.EXTENSION, null, "text", StandardCharsets.UTF_8);
    assertSame(PlainTextFileType.INSTANCE, myFileTypeManager.getFileTypeByFile(file));
    List<FileTypeEvent> events = new ArrayList<>();
    ApplicationManager.getApplication().getMessageBus().connect(disposableFixture.get()).subscribe(FileTypeManager.TOPIC,
      new FileTypeListener() {
        @Override
        public void fileTypesChanged(@NotNull FileTypeEvent event) {
          if (event.getSource() == myFileTypeManager) {
            events.add(event);
          }
        }
      });
    List<Disposable> registrations = new ArrayList<>();
    try {
      WriteAction.runAndWait(() -> {
        try (AccessToken ignored = myFileTypeManager.deferFileTypesChanged()) {
          FileTypeBean bean = new FileTypeBean();
          bean.name = MyTestFileType.NAME;
          bean.implementationClass = MyTestFileType.class.getName();
          bean.extensions = MyTestFileType.EXTENSION;
          registrations.add(registerFileType(bean, FileTypeManagerImpl.coreIdeaPluginDescriptor()));
          assertThat(events).isEmpty();
          assertFalse(myFileTypeManager.INSTANTIATED.contains(bean.name));
          assertInstanceOf(MyTestFileType.class, myFileTypeManager.getFileTypeByFile(file));

          try (AccessToken ignoredNested = myFileTypeManager.deferFileTypesChanged()) {
            FileTypeBean additional = new FileTypeBean();
            additional.name = bean.name;
            additional.fileNames = ".deferredFileTypeTest";
            registrations.add(registerFileType(additional, FileTypeManagerImpl.coreIdeaPluginDescriptor()));
          }
          assertThat(events).isEmpty();
        }
        assertEquals(2, events.size());
        assertNull(events.getFirst().getAddedFileType());
        assertInstanceOf(MyTestFileType.class, events.getLast().getAddedFileType());
      });
    }
    finally {
      WriteAction.runAndWait(() -> registrations.reversed().forEach(Disposer::dispose));
    }
  }

  @Test
  public void testDeferredFileTypeEventsAreFlushedAfterFailure() {
    List<FileTypeEvent> events = new ArrayList<>();
    ApplicationManager.getApplication().getMessageBus().connect(disposableFixture.get()).subscribe(FileTypeManager.TOPIC,
      new FileTypeListener() {
        @Override
        public void fileTypesChanged(@NotNull FileTypeEvent event) {
          if (event.getSource() == myFileTypeManager) {
            events.add(event);
          }
        }
      });
    WriteAction.runAndWait(() -> {
      assertThrows(IllegalStateException.class, () -> {
        try (AccessToken ignored = myFileTypeManager.deferFileTypesChanged()) {
          myFileTypeManager.makeFileTypesChange("test failure", () -> {
            throw new IllegalStateException("test failure");
          });
        }
      });
      assertEquals(1, events.size());
      myFileTypeManager.makeFileTypesChange("after test failure", () -> { });
      assertEquals(2, events.size());
    });
  }

  @SuppressWarnings("deprecation")
  @Test
  public void testLegacyFileTypesAreUpdatedForPendingExtensions() {
    LanguageFileType xml = StdFileTypes.XML;
    LanguageFileType java = StdFileTypes.JAVA;
    FileTypeBean xmlBean = Objects.requireNonNull(ContainerUtil.find(FileTypeManagerImpl.EP_NAME.getExtensionList(),
                                                                  bean -> "XML".equals(bean.name) && bean.implementationClass != null));
    myFileTypeManager.clearStandardFileTypesBeforeTest();
    StdFileTypes.StdFileTypesUpdater updater = new StdFileTypes.StdFileTypesUpdater();
    Disposable disposable = Disposer.newDisposable();
    ApplicationManager.getApplication().getMessageBus().connect(disposable).subscribe(FileTypeManager.TOPIC, updater);
    try {
      StdFileTypes.JAVA = xml;
      StdFileTypes.XML = PlainTextFileType.INSTANCE;
      WriteAction.runAndWait(() -> {
        try (AccessToken ignored = myFileTypeManager.deferFileTypesChanged()) {
          myFileTypeManager.extensionAdded(xmlBean, xmlBean.getPluginDescriptor());
          assertSame(xml, StdFileTypes.XML);
          assertSame(xml, StdFileTypes.JAVA);
        }
      });
      assertSame(xml, StdFileTypes.XML);
      assertSame(xml, StdFileTypes.JAVA);
      assertThat(myFileTypeManager.getStandardMatchers(xml)).isNotEmpty();

      FileTypeBean bean = new FileTypeBean();
      bean.name = MyTestFileType.NAME;
      bean.implementationClass = "missing.FileType";
      bean.setPluginDescriptor(FileTypeManagerImpl.coreIdeaPluginDescriptor());
      WriteAction.runAndWait(() -> {
        myFileTypeManager.extensionAdded(bean, bean.getPluginDescriptor());
        myFileTypeManager.extensionRemoved(bean, bean.getPluginDescriptor());
      });
      assertFalse(myFileTypeManager.INSTANTIATED.contains(bean.name));
      assertSame(xml, StdFileTypes.JAVA);
      assertSame(xml, StdFileTypes.XML);

      WriteAction.runAndWait(() -> myFileTypeManager.fireFileTypesChanged());
      assertSame(xml, StdFileTypes.JAVA);
      assertSame(xml, StdFileTypes.XML);

      updater.fileTypesChanged(new FileTypeEvent(myFileTypeManager, null, xml, null));
      assertSame(PlainTextFileType.INSTANCE, StdFileTypes.XML);
      assertSame(xml, StdFileTypes.JAVA);

      updater.fileTypesChanged(new FileTypeEvent(myFileTypeManager, xml, null, null));
      assertSame(xml, StdFileTypes.XML);
      assertSame(xml, StdFileTypes.JAVA);
    }
    finally {
      runInEdtAndWait(() -> Disposer.dispose(disposable));
      StdFileTypes.JAVA = java;
      StdFileTypes.XML = xml;
    }
  }

  @Test
  public void testPendingFileTypeCanBeUnregisteredWithoutInstantiation() {
    FileTypeBean bean = new FileTypeBean();
    bean.name = MyTestFileType.NAME;
    bean.implementationClass = "missing.FileType";
    bean.extensions = MyTestFileType.EXTENSION;
    Disposable disposable = registerFileType(bean, FileTypeManagerImpl.coreIdeaPluginDescriptor());
    WriteAction.runAndWait(() -> Disposer.dispose(disposable));
    assertFalse(myFileTypeManager.INSTANTIATED.contains(bean.name));
    assertSame(UnknownFileType.INSTANCE, myFileTypeManager.getFileTypeByExtension(MyTestFileType.EXTENSION));
    assertNull(myFileTypeManager.findFileTypeByName(bean.name));
  }

  @Test
  public void testAdditionalMatchersKeepFileTypePending() {
    FileTypeBean bean = new FileTypeBean();
    bean.name = MyTestFileType.NAME;
    bean.implementationClass = MyTestFileType.class.getName();
    bean.extensions = MyTestFileType.EXTENSION;
    Disposable disposable = registerFileType(bean, FileTypeManagerImpl.coreIdeaPluginDescriptor());
    try {
      FileTypeBean additional = new FileTypeBean();
      additional.name = bean.name;
      additional.fileNames = ".additionalFileTypeTest";
      Disposable additionalDisposable = registerFileType(additional, FileTypeManagerImpl.coreIdeaPluginDescriptor());
      try {
        assertFalse(myFileTypeManager.INSTANTIATED.contains(bean.name));
        FileType fileType = myFileTypeManager.getFileTypeByFileName(additional.fileNames);
        assertInstanceOf(MyTestFileType.class, fileType);
        assertSame(fileType, myFileTypeManager.getFileTypeByExtension(MyTestFileType.EXTENSION));
      }
      finally {
        WriteAction.runAndWait(() -> Disposer.dispose(additionalDisposable));
      }
      assertSame(UnknownFileType.INSTANCE, myFileTypeManager.getFileTypeByFileName(additional.fileNames));
    }
    finally {
      WriteAction.runAndWait(() -> Disposer.dispose(disposable));
    }
  }

  @Test
  public void testPendingMatchersCanBeUnregisteredWithoutInstantiation() {
    FileTypeBean bean = new FileTypeBean();
    bean.name = MyTestFileType.NAME;
    bean.implementationClass = MyTestFileType.class.getName();
    bean.extensions = MyTestFileType.EXTENSION;
    Disposable disposable = registerFileType(bean, FileTypeManagerImpl.coreIdeaPluginDescriptor());
    try {
      FileTypeBean additional = new FileTypeBean();
      additional.name = bean.name;
      additional.fileNames = ".additionalFileTypeTest";
      Disposable additionalDisposable = registerFileType(additional, FileTypeManagerImpl.coreIdeaPluginDescriptor());
      WriteAction.runAndWait(() -> Disposer.dispose(additionalDisposable));
      assertFalse(myFileTypeManager.INSTANTIATED.contains(bean.name));
      assertSame(UnknownFileType.INSTANCE, myFileTypeManager.getFileTypeByFileName(additional.fileNames));
      assertInstanceOf(MyTestFileType.class, myFileTypeManager.getFileTypeByExtension(MyTestFileType.EXTENSION));
      assertSame(UnknownFileType.INSTANCE, myFileTypeManager.getFileTypeByFileName(additional.fileNames));
    }
    finally {
      WriteAction.runAndWait(() -> Disposer.dispose(disposable));
    }
  }

  @Test
  public void testPendingFileTypeRespectsRemovedMappings() {
    FileTypeBean bean = new FileTypeBean();
    bean.name = MyTestFileType.NAME;
    bean.implementationClass = MyTestFileType.class.getName();
    bean.extensions = MyTestFileType.EXTENSION;
    myFileTypeManager.getRemovedMappingTracker().add(new ExtensionFileNameMatcher(MyTestFileType.EXTENSION), bean.name, true);
    Disposable disposable = registerFileType(bean, FileTypeManagerImpl.coreIdeaPluginDescriptor());
    try {
      assertSame(UnknownFileType.INSTANCE, myFileTypeManager.getFileTypeByExtension(MyTestFileType.EXTENSION));
      assertSame(UnknownFileType.INSTANCE, myFileTypeManager.getFileTypeByFileName("test." + MyTestFileType.EXTENSION));
      assertInstanceOf(MyTestFileType.class, myFileTypeManager.findFileTypeByName(bean.name));
    }
    finally {
      WriteAction.runAndWait(() -> Disposer.dispose(disposable));
    }
  }

  @Test
  public void testPendingHashBangFileTypeIsDetected() throws IOException {
    VirtualFile file = createTempVirtualFile("pending-hash-bang", null, "#!/usr/bin/pending-file-type\ntext", StandardCharsets.UTF_8);
    FileTypeBean bean = new FileTypeBean();
    bean.name = MyTestFileType.NAME;
    bean.implementationClass = MyTestFileType.class.getName();
    bean.hashBangs = "pending-file-type";
    Disposable disposable = registerFileType(bean, FileTypeManagerImpl.coreIdeaPluginDescriptor());
    try {
      assertFalse(myFileTypeManager.INSTANTIATED.contains(bean.name));
      assertFalse(myFileTypeManager.isFileOfType(file, PlainTextFileType.INSTANCE));
      assertInstanceOf(MyTestFileType.class, myFileTypeManager.getFileTypeByFile(file));
    }
    finally {
      WriteAction.runAndWait(() -> Disposer.dispose(disposable));
    }
  }

  @Test
  public void testPendingSpecialFileTypeIsDetected() throws IOException {
    VirtualFile file = createTempVirtualFile("pending-special-file", null, "text", StandardCharsets.UTF_8);
    FileTypeBean bean = new FileTypeBean();
    bean.name = MyTestFileType.NAME;
    bean.implementationClass = MySpecialFileType.class.getName();
    Disposable disposable = registerFileType(bean, FileTypeManagerImpl.coreIdeaPluginDescriptor());
    try {
      assertFalse(myFileTypeManager.INSTANTIATED.contains(bean.name));
      assertInstanceOf(MySpecialFileType.class, myFileTypeManager.getFileTypeByFile(file));
    }
    finally {
      WriteAction.runAndWait(() -> Disposer.dispose(disposable));
    }
  }

  private static final class MySpecialFileType extends MyTestFileType implements FileTypeIdentifiableByVirtualFile {
    @Override
    public boolean isMyFileType(@NotNull VirtualFile file) {
      return file.getName().equals("pending-special-file");
    }
  }

  @Test
  public void testDynamicPlainTextBeanIsNotUserReassignment() {
    String extension = "xxdynplaintext";
    String fileName = "a." + extension;
    String userFileName = "b.xxdynplaintextuser";
    assertFalse(myFileTypeManager.isPlainTextReassignedByUser(fileName));

    FileTypeBean bean = new FileTypeBean();
    bean.name = PlainTextFileType.INSTANCE.getName();
    bean.extensions = extension;
    Disposable disposable = registerFileType(bean, new DefaultPluginDescriptor("myPlainTextPlugin"));
    ExactFileNameMatcher userMatcher = new ExactFileNameMatcher(userFileName);
    try {
      assertEquals(PlainTextFileType.INSTANCE, myFileTypeManager.getFileTypeByFileName(fileName));
      assertFalse(myFileTypeManager.isPlainTextReassignedByUser(fileName));

      WriteAction.runAndWait(() -> myFileTypeManager.associate(PlainTextFileType.INSTANCE, userMatcher));
      assertTrue(myFileTypeManager.isPlainTextReassignedByUser(userFileName));
    }
    finally {
      WriteAction.runAndWait(() -> myFileTypeManager.removeAssociation(PlainTextFileType.INSTANCE, userMatcher));
      WriteAction.runAndWait(() -> Disposer.dispose(disposable));
    }
    assertNotSame(PlainTextFileType.INSTANCE, myFileTypeManager.getFileTypeByFileName(fileName));

    // no stale plugin association: a user mapping of the same extension is a re-assignment now
    WriteAction.runAndWait(() -> myFileTypeManager.associateExtension(PlainTextFileType.INSTANCE, extension));
    try {
      assertTrue(myFileTypeManager.isPlainTextReassignedByUser(fileName));
    }
    finally {
      WriteAction.runAndWait(() -> myFileTypeManager.removeAssociatedExtension(PlainTextFileType.INSTANCE, extension));
    }
  }

  @Test
  public void testUserExactPlainTextOverUserRemappedPluginPlainTextExtensionIsUserReassignment() {
    String extension = "xxremappedplaintext";
    String fileName = "a." + extension;
    String userFileName = "app." + extension;

    FileTypeBean bean = new FileTypeBean();
    bean.name = PlainTextFileType.INSTANCE.getName();
    bean.extensions = extension;
    Disposable disposable = registerFileType(bean, new DefaultPluginDescriptor("myPlainTextPlugin"));
    ExactFileNameMatcher userMatcher = new ExactFileNameMatcher(userFileName);
    ExtensionFileNameMatcher extensionMatcher = new ExtensionFileNameMatcher(extension);
    try {
      WriteAction.runAndWait(() -> myFileTypeManager.associateExtension(ArchiveFileType.INSTANCE, extension));
      assertEquals(ArchiveFileType.INSTANCE, myFileTypeManager.getFileTypeByFileName(fileName));
      assertFalse(myFileTypeManager.isPlainTextReassignedByUser(fileName));

      WriteAction.runAndWait(() -> myFileTypeManager.associate(PlainTextFileType.INSTANCE, userMatcher));
      assertEquals(PlainTextFileType.INSTANCE, myFileTypeManager.getFileTypeByFileName(userFileName));
      assertTrue(myFileTypeManager.isPlainTextReassignedByUser(userFileName));
    }
    finally {
      WriteAction.runAndWait(() -> myFileTypeManager.removeAssociation(PlainTextFileType.INSTANCE, userMatcher));
      WriteAction.runAndWait(() -> myFileTypeManager.removeAssociatedExtension(ArchiveFileType.INSTANCE, extension));
      myFileTypeManager.getRemovedMappingTracker().removeIf(mapping -> mapping.getFileNameMatcher().equals(extensionMatcher));
      WriteAction.runAndWait(() -> Disposer.dispose(disposable));
    }
  }

  @Test
  public void testRemoveUserPlainTextAssociationsKeepsPluginOnes() {
    String extension = "xxkeepplugin";
    String userFileName = "app." + extension;

    FileTypeBean bean = new FileTypeBean();
    bean.name = PlainTextFileType.INSTANCE.getName();
    bean.extensions = extension;
    Disposable disposable = registerFileType(bean, new DefaultPluginDescriptor("myPlainTextPlugin"));
    ExactFileNameMatcher userMatcher = new ExactFileNameMatcher(userFileName);
    ExtensionFileNameMatcher pluginMatcher = new ExtensionFileNameMatcher(extension);
    try {
      assertEquals(PlainTextFileType.INSTANCE, myFileTypeManager.getFileTypeByFileName("a." + extension));
      WriteAction.runAndWait(() -> myFileTypeManager.associate(PlainTextFileType.INSTANCE, userMatcher));
      assertTrue(myFileTypeManager.isPlainTextReassignedByUser(userFileName));

      WriteAction.runAndWait(() -> myFileTypeManager.removePlainTextAssociationsForFile(userFileName));
      List<FileNameMatcher> associations = myFileTypeManager.getAssociations(PlainTextFileType.INSTANCE);
      assertFalse(associations.contains(userMatcher));
      assertTrue(associations.contains(pluginMatcher));
      assertEquals(PlainTextFileType.INSTANCE, myFileTypeManager.getFileTypeByFileName("a." + extension));
      assertFalse(myFileTypeManager.isPlainTextReassignedByUser(userFileName));
    }
    finally {
      WriteAction.runAndWait(() -> myFileTypeManager.removeAssociation(PlainTextFileType.INSTANCE, userMatcher));
      WriteAction.runAndWait(() -> Disposer.dispose(disposable));
    }
  }

  @Test
  public void testDynamicPlainTextBeanSkipsMatcherRemovedByUser() {
    String extension = "xxremovedbyuser";
    String fileName = "a." + extension;
    ExtensionFileNameMatcher extensionMatcher = new ExtensionFileNameMatcher(extension);
    myFileTypeManager.getRemovedMappingTracker().add(extensionMatcher, PlainTextFileType.INSTANCE.getName(), true);

    FileTypeBean bean = new FileTypeBean();
    bean.name = PlainTextFileType.INSTANCE.getName();
    bean.extensions = extension;
    Disposable disposable = null;
    try {
      disposable = registerFileType(bean, new DefaultPluginDescriptor("myPlainTextPlugin"));
      assertNotSame(PlainTextFileType.INSTANCE, myFileTypeManager.getFileTypeByFileName(fileName));
      assertFalse(myFileTypeManager.isPlainTextReassignedByUser(fileName));
    }
    finally {
      myFileTypeManager.getRemovedMappingTracker().removeIf(mapping -> mapping.getFileNameMatcher().equals(extensionMatcher));
      if (disposable != null) {
        Disposable toDispose = disposable;
        WriteAction.runAndWait(() -> Disposer.dispose(toDispose));
      }
    }
  }

  private static @NotNull Disposable registerFileType(@NotNull FileTypeBean bean, @NotNull PluginDescriptor pluginDescriptor) {
    bean.setPluginDescriptor(pluginDescriptor);
    Disposable disposable = Disposer.newDisposable();
    WriteAction.runAndWait(() -> FileTypeManagerImpl.EP_NAME.getPoint().registerExtension(bean, disposable));
    return disposable;
  }

  private static class MyFileTypeWithStaticField implements FileType {
    private static final String NAME = MyFileTypeWithStaticField.class.getName();
    private static final AtomicInteger COUNTER = new AtomicInteger();
    private MyFileTypeWithStaticField() {
      COUNTER.incrementAndGet();
    }

    @Override
    public @NotNull String getName() { return NAME; }

    @Override
    public @NotNull String getDescription() { return NAME; }

    @Override
    public @NotNull String getDefaultExtension() { return "blahblah"; }

    @Override
    public Icon getIcon() { return null; }

    @Override
    public boolean isBinary() { return false; }
    private static final MyFileTypeWithStaticField INST = new MyFileTypeWithStaticField();
  }

  @Test
  public void testFileTypeMustBeInstantiatedOnceWhenItDeclareStaticFieldInside() {
    FileTypeBean bean = new FileTypeBean();
    bean.name = MyFileTypeWithStaticField.NAME;
    bean.implementationClass = MyFileTypeWithStaticField.class.getName();
    Disposable disposable = registerFileType(bean, FileTypeManagerImpl.coreIdeaPluginDescriptor());
    try {
      assertEquals(1, MyFileTypeWithStaticField.COUNTER.get());

      assertNotNull(myFileTypeManager.findFileTypeByName(MyFileTypeWithStaticField.NAME));
      assertSame(MyFileTypeWithStaticField.INST, myFileTypeManager.findFileTypeByName(MyFileTypeWithStaticField.NAME));

      assertEquals(1, MyFileTypeWithStaticField.COUNTER.get());
    }
    finally {
      WriteAction.runAndWait(() -> Disposer.dispose(disposable));
    }
    assertNull(myFileTypeManager.findFileTypeByName(MyFileTypeWithStaticField.NAME));
  }
  @Test
  public void testFileTypeMustBeInstantiatedOnceWhenItsDeclaredStaticFieldNameIsMentionedInXML() {
    FileTypeBean bean = new FileTypeBean();
    bean.name = MyFileTypeWithStaticField.NAME;
    bean.implementationClass = MyFileTypeWithStaticField.class.getName();
    bean.fieldName = "INST";
    Disposable disposable = registerFileType(bean, FileTypeManagerImpl.coreIdeaPluginDescriptor());
    try {
      assertEquals(1, MyFileTypeWithStaticField.COUNTER.get());

      assertNotNull(myFileTypeManager.findFileTypeByName(MyFileTypeWithStaticField.NAME));
      assertSame(MyFileTypeWithStaticField.INST, myFileTypeManager.findFileTypeByName(MyFileTypeWithStaticField.NAME));

      assertEquals(1, MyFileTypeWithStaticField.COUNTER.get());
    }
    finally {
      WriteAction.runAndWait(() -> Disposer.dispose(disposable));
    }
    assertNull(myFileTypeManager.findFileTypeByName(MyFileTypeWithStaticField.NAME));
  }

  @Test
  public void testFileTypeXMLMustNotForgiveIncorrectFieldName() throws Exception {
    DefaultLogger.disableStderrDumping(disposableFixture.get());
    TestLoggerKt.rethrowLoggedErrorsIn(() -> {
      FileTypeBean bean = new FileTypeBean();
      bean.name = MyFileTypeWithStaticField.NAME;
      bean.implementationClass = MyFileTypeWithStaticField.class.getName();
      bean.fieldName = "INSTANCE518";
      Disposable disposable = registerFileType(bean, FileTypeManagerImpl.coreIdeaPluginDescriptor());
      try {
        assertThrowsUnwrapped(PluginException.class, () -> myFileTypeManager.findFileTypeByName(bean.name));
      }
      finally {
        WriteAction.runAndWait(() -> Disposer.dispose(disposable));
      }
      assertNull(myFileTypeManager.findFileTypeByName(MyFileTypeWithStaticField.NAME));
    });
  }

  @Test
  public void testInconsistentNameFileTypeBeanMustBeCaught() throws Exception {
    DefaultLogger.disableStderrDumping(disposableFixture.get());
    TestLoggerKt.rethrowLoggedErrorsIn(() -> {
      FileTypeBean bean = new FileTypeBean();
      bean.name = "incorrect BLAH";
      bean.implementationClass = MyFileTypeWithStaticField.class.getName();
      Disposable disposable = registerFileType(bean, FileTypeManagerImpl.coreIdeaPluginDescriptor());
      try {
        assertThrowsUnwrapped(PluginException.class, () -> myFileTypeManager.findFileTypeByName(bean.name));
      }
      finally {
        WriteAction.runAndWait(() -> Disposer.dispose(disposable));
      }
      assertNull(myFileTypeManager.findFileTypeByName(MyFileTypeWithStaticField.NAME));
    });
  }

  @Test
  public void testRegisterUnregisterExtensionWithFileName() throws IOException {
    String name = ".veryWeirdFileName";
    File tempFile = createTempFile(name, "This is a text file");
    VirtualFile vFile = getVirtualFile(tempFile);
    assertEquals(PlainTextFileType.INSTANCE, getFileType(vFile));

    FileTypeBean bean = new FileTypeBean();
    bean.name = MyTestFileType.NAME;
    bean.fileNames = name;
    bean.implementationClass = MyTestFileType.class.getName();
    Disposable disposable = registerFileType(bean, FileTypeManagerImpl.coreIdeaPluginDescriptor());
    try {
      clearFileTypeCache();

      assertEquals(MyTestFileType.NAME, myFileTypeManager.getFileTypeByFileName(name).getName());
      assertEquals(MyTestFileType.NAME, getFileType(vFile).getName());
    }
    finally {
      WriteAction.runAndWait(() -> Disposer.dispose(disposable));
    }

    assertNull(myFileTypeManager.findFileTypeByName(MyTestFileType.NAME));
  }

  private static void clearFileTypeCache() {
    CachedFileType.clearCache();   // normally this is done by PsiModificationTracker.Listener but it's not fired in this test
  }

  @Test
  public void testRegisterAdditionalExtensionForExistingFileType() throws IOException {
    String name = ".veryUnknownFile";
    File tempFile = createTempFile(name, "This is a text file");
    VirtualFile vFile = getVirtualFile(tempFile);
    assertEquals(PlainTextFileType.INSTANCE, getFileType(vFile));

    FileTypeBean bean = new FileTypeBean();
    bean.name = "XML";
    bean.fileNames = name;
    Disposable disposable = registerFileType(bean, FileTypeManagerImpl.coreIdeaPluginDescriptor());
    try {
      clearFileTypeCache();

      assertEquals("XML", myFileTypeManager.getFileTypeByFileName(name).getName());
      assertEquals("XML", getFileType(vFile).getName());
    }
    finally {
      WriteAction.runAndWait(() -> Disposer.dispose(disposable));
    }

    assertEquals("UNKNOWN", myFileTypeManager.getFileTypeByFileName(name).getName());
  }

  @Test
  public void testRegisterAssociationsViaFileTypeFactoryDoesWork(@NotNull TestInfo testInfo) {
    String testName = testInfo.getTestMethod().orElseThrow().getName();
    FileType anyExistingType = StdFileTypes.XML;
    FileType ownType = new FileType() {
      @Override
      public @NotNull String getName() {
        return PlatformTestUtil.getTestName(testName, false) + "_FileType";
      }

      @Override
      public @NotNull String getDescription() {
        return PlatformTestUtil.getTestName(testName, false) + "_Description";
      }

      @Override
      public @NotNull String getDefaultExtension() {
        return PlatformTestUtil.getTestName(testName, false) + "_Extension";
      }

      @Override
      public Icon getIcon() {
        return null;
      }

      @Override
      public boolean isBinary() {
        return false;
      }
    };

    // I suspect it may work when registered once, need more than 1
    String[] extensionsForXml = {PlatformTestUtil.getTestName(testName, true)+"_1", PlatformTestUtil.getTestName(testName, true)+"_2", PlatformTestUtil.getTestName(testName, true)+"_3" };

    for (String nextExtension : ContainerUtil.concat(extensionsForXml, new String[]{ownType.getDefaultExtension()})) {
      assertEquals(FileTypes.UNKNOWN,
                   myFileTypeManager.getFileTypeByExtension(nextExtension), "precondition: should be unknown before: " + nextExtension);
    }

    Ref<Boolean> factoryWasCalled = new Ref<>(false);

    FileTypeFactory factory = new FileTypeFactory() {
      @Override
      public void createFileTypes(@NotNull FileTypeConsumer consumer) {
        factoryWasCalled.set(true);

        consumer.consume(ownType);

        for (String nextExtension : extensionsForXml) {
          consumer.consume(anyExistingType, nextExtension);
        }
      }
    };

    Disposable disposable = Disposer.newDisposable();
    try {
      clearFileTypeCache();
      FileTypeFactory.FILE_TYPE_FACTORY_EP.getPoint().registerExtension(factory, disposable);

      assertFalse(factoryWasCalled.get());
      reInitFileTypeManagerComponent(null);
      assertTrue(factoryWasCalled.get());

      assertEquals(ownType,
                   myFileTypeManager.getFileTypeByExtension(ownType.getDefaultExtension()), "factory was called, new types work fine");

      // it works for own types but does not for the external types
      for (String nextExtension : extensionsForXml) {
        assertEquals(anyExistingType,
                     myFileTypeManager.getFileTypeByExtension(nextExtension), "factory was called but extension is still unknown : " + nextExtension);
      }
    }
    finally {
      runInEdtAndWait(() -> Disposer.dispose(disposable));
    }
  }

  @Test
  public void testPluginOverridesAbstractFileType() {
    assertInstanceOf(AbstractFileType.class, myFileTypeManager.findFileTypeByName(MyHaskellFileType.NAME));

    FileTypeBean bean = new FileTypeBean();
    bean.name = MyHaskellFileType.NAME;
    bean.extensions = "hs";
    bean.implementationClass = MyHaskellFileType.class.getName();
    Disposable disposable = registerFileType(bean, FileTypeManagerImpl.coreIdeaPluginDescriptor());

    try {
      assertInstanceOf(MyHaskellFileType.class, myFileTypeManager.findFileTypeByName(MyHaskellFileType.NAME));
      assertInstanceOf(MyHaskellFileType.class, myFileTypeManager.getFileTypeByFileName("foo.hs"));
    }
    finally {
      WriteAction.runAndWait(() -> Disposer.dispose(disposable));
      reInitFileTypeManagerComponent((FileTypeManagerImpl)FileTypeManagerEx.getInstanceEx(), myGlobalStateBefore);
    }
  }

  private static class MyCustomImageFileType implements FileType {
    private MyCustomImageFileType() { }
    @Override public @NotNull String getName() { return "my.image"; }
    @Override public @NotNull String getDisplayName() { return getClass().getName(); }
    @Override public @NotNull String getDescription() { return getDisplayName(); }
    @Override public @NotNull String getDefaultExtension() { return "hs"; }
    @Override public Icon getIcon() { return null; }
    @Override  public boolean isBinary() { return false; }
  }

  private static class MyCustomImageFileType2 extends MyCustomImageFileType {
    @Override public @NotNull String getName() { return super.getName() + "2"; }
  }

  @Test
  public void testPluginWhichOverridesBundledFileTypeMustWin() {
    FileType bundled = Objects.requireNonNull(myFileTypeManager.findFileTypeByName("Image"));
    // this check doesn't work because in unit test mode plugin class loader is not created
    //PluginDescriptor pluginDescriptor = PluginManager.getPluginByClass(bundled.getClass());
    //assertTrue(pluginDescriptor.isBundled());
    //LOG.debug("pluginDescriptor = " + pluginDescriptor);

    FileTypeBean bean = new FileTypeBean();
    bean.name = new MyCustomImageFileType().getName();
    String ext = myFileTypeManager.getAssociations(bundled).get(0).toString().replace("*.", "");
    bean.extensions = ext;
    bean.implementationClass = MyCustomImageFileType.class.getName();
    bean.setPluginDescriptor(new DefaultPluginDescriptor(PluginId.getId("myTestPlugin"),
                                                         PluginManagerCore.getPlugin(PluginManagerCore.CORE_ID).getPluginClassLoader()));
    Disposable disposable = Disposer.newDisposable();
    Disposer.register(disposableFixture.get(), disposable);
    WriteAction.runAndWait(() -> FileTypeManagerImpl.EP_NAME.getPoint().registerExtension(bean, disposable));

    assertInstanceOf(MyCustomImageFileType.class, myFileTypeManager.findFileTypeByName(bean.name));
    assertInstanceOf(MyCustomImageFileType.class, myFileTypeManager.getFileTypeByExtension(ext));

    WriteAction.runAndWait(() -> Disposer.dispose(disposable));
  }

  private void assertFileTypeIsUnregistered(@NotNull FileType fileType) {
    for (FileType type : myFileTypeManager.getRegisteredFileTypes()) {
      if (type.getClass() == fileType.getClass()) {
        throw new AssertionError(type + " is still registered");
      }
    }
    FileType registered = myFileTypeManager.findFileTypeByName(fileType.getName());
    if (registered != null && !(registered instanceof AbstractFileType)) {
      fail(registered.toString());
    }
  }

  @Test
  public void testTwoPluginsWhichOverrideBundledFileTypeMustNegotiateBetweenThemselves() {
    FileTypeManager fileTypeManager = myFileTypeManager;
    FileType bundled = Objects.requireNonNull(fileTypeManager.findFileTypeByName("Image"));
    //PluginDescriptor pluginDescriptor = Objects.requireNonNull(PluginManagerCore.getPluginDescriptorOrPlatformByClassName(bundled.getClass().getName()));
    //assertTrue(pluginDescriptor.isBundled());
    //LOG.debug("pluginDescriptor = " + pluginDescriptor);

    String ext = myFileTypeManager.getAssociations(bundled).get(0).toString().replace("*.", "");
    FileTypeBean bean = new FileTypeBean();
    bean.name = new MyCustomImageFileType().getName();
    bean.extensions = ext;
    bean.implementationClass = MyCustomImageFileType.class.getName();
    bean.setPluginDescriptor(new DefaultPluginDescriptor(PluginId.getId("myTestPlugin"),
                                                         FileTypeManagerImpl.coreIdeaPluginDescriptor().getPluginClassLoader()));

    FileTypeBean bean2 = new FileTypeBean();
    bean2.name = new MyCustomImageFileType2().getName();
    bean2.extensions = ext;
    bean2.implementationClass = MyCustomImageFileType2.class.getName();
    bean2.setPluginDescriptor(new DefaultPluginDescriptor(PluginId.getId("myTestPlugin2"),
                                                          FileTypeManagerImpl.coreIdeaPluginDescriptor().getPluginClassLoader()));

    Disposable disposable = Disposer.newDisposable();
    Disposer.register(disposableFixture.get(), disposable);

    WriteAction.runAndWait(() -> {
      FileTypeManagerImpl.EP_NAME.getPoint().registerExtension(bean, disposable);
      FileTypeManagerImpl.EP_NAME.getPoint().registerExtension(bean2, disposable);
    });

    assertInstanceOf(MyCustomImageFileType.class, fileTypeManager.findFileTypeByName(bean.name));
    assertInstanceOf(MyCustomImageFileType2.class, fileTypeManager.findFileTypeByName(bean2.name));
    assertInstanceOf(MyCustomImageFileType.class, fileTypeManager.getFileTypeByExtension(ext)); // either MyCustomImageFileType or MyCustomImageFileType2

    WriteAction.runAndWait(() -> Disposer.dispose(disposable));
  }

  @Test
  public void testHashBangPatternsCanBeConfiguredDynamically() throws IOException {
    VirtualFile file0 = createTempVirtualFile("x.xxx", null, "#!/usr/bin/go-go-go\na=b", StandardCharsets.UTF_8);
    assertEquals(PlainTextFileType.INSTANCE, getFileType(file0));
    FileType PROPERTIES = myFileTypeManager.getStdFileType("Properties");
    FileTypeWithDescriptor fileType = FileTypeManagerImpl.coreDescriptorFor(PROPERTIES);
    myFileTypeManager.getExtensionMap().addHashBangPattern("go-go-go", fileType);
    try {
      VirtualFile file = createTempVirtualFile("x.xxx", null, "#!/usr/bin/go-go-go\na=b", StandardCharsets.UTF_8);
      assertEquals(PROPERTIES, getFileType(file));
    }
    finally {
      myFileTypeManager.getExtensionMap().removeHashBangPattern("go-go-go", fileType);
    }
  }

  private static class MyTestFileType implements FileType {
    public static final String NAME = "Foo files";
    public static final String EXTENSION = "from_test_plugin";

    private MyTestFileType() { }

    @Override public @NotNull String getName() { return NAME; }
    @Override public @NotNull String getDescription() { return ""; }
    @Override public @NotNull String getDefaultExtension() { return EXTENSION; }
    @Override public Icon getIcon() { return null; }
    @Override public boolean isBinary() { return false; }
  }

  private static class MyHaskellFileType implements FileType {
    public static final String NAME = "Haskell";

    private MyHaskellFileType() { }

    @Override public @NotNull String getName() { return NAME; }
    @Override public @NotNull String getDescription() { return ""; }
    @Override public @NotNull String getDefaultExtension() { return "hs"; }
    @Override public Icon getIcon() { return null; }
    @Override public boolean isBinary() { return false; }
  }

  @Test
  public void testFileTypeConstructorsMustBeNonPublic() {
    FileType[] fileTypes = myFileTypeManager.getRegisteredFileTypes();
    LOG.debug("Registered file types: "+fileTypes.length);
    for (FileType fileType : fileTypes) {
      assertEquals(fileType, fileType); // assert reflexivity
      if (fileType.getClass() == AbstractFileType.class) {
        continue;
      }
      Constructor<?>[] constructors = fileType.getClass().getDeclaredConstructors();
      for (Constructor<?> constructor : constructors) {
        assertFalse(Modifier.isPublic(constructor.getModifiers()), "FileType constructor must be non-public to avoid duplicates but got: " + constructor);
      }
    }
  }

  @Test
  public void testDetectedAsTextMustNotStuckWithUnknownFileTypeWhenShrunkToZeroLength() throws IOException {
    File f = createTempFile("xx.lkj_lkj_lkj_ljk", "a");
    VirtualFile virtualFile = getVirtualFile(f);
    assertEquals(PlainTextFileType.INSTANCE, getFileType(virtualFile));

    setBinaryContent(virtualFile, new byte[0]);
    myFileTypeManager.drainReDetectQueue();
    FileType type = getFileType(virtualFile);
    assertFalse(type.isBinary(), type.toString()); // either PlainTextFile or DetectedByContent are fine

    setBinaryContent(virtualFile, "qwe\newq".getBytes(StandardCharsets.UTF_8));
    myFileTypeManager.drainReDetectQueue();
    assertEquals(PlainTextFileType.INSTANCE, getFileType(virtualFile));
  }

  @Test
  public void testRegisterFileTypesWithIdenticalDisplayNameOrDescriptionMustThrow() throws Exception {
    DefaultLogger.disableStderrDumping(disposableFixture.get());
    TestLoggerKt.rethrowLoggedErrorsIn(() -> {
      Disposable disposable1 = Disposer.newDisposable();
      try {
        createFakeType("myCreativeName0", "display1", "descr1", "ext1", disposable1);
        assertThrows(Throwable.class, () -> createFakeType("myCreativeName1", "display1", "descr2", "ext2", disposable1));
      }
      finally {
        runInEdtAndWait(() -> Disposer.dispose(disposable1));
      }

      Disposable disposable2 = Disposer.newDisposable();
      try {
        createFakeType("myCreativeName2", "display0", "descr", "ext1", disposable2);
        assertThrows(Throwable.class, () -> createFakeType("myCreativeName3", "display1", "descr", "ext2", disposable2));
      }
      finally {
        runInEdtAndWait(() -> Disposer.dispose(disposable2));
      }
    });
  }

  private @NotNull FileType createFakeType(@NotNull String name,
                                           @NotNull String displayName,
                                           @NotNull String description,
                                           @NotNull String extension,
                                           @NotNull Disposable disposable) {
    FileType myType = new FakeFileType() {
      @Override
      public boolean isMyFileType(@NotNull VirtualFile file) { return false; }
      @Override
      public @NotNull String getName() { return name; }
      @Override
      public @Nls @NotNull String getDisplayName() { return displayName; }
      @Override
      public @NotNull @Label String getDescription() { return description; }
    };
    runInEdtAndWait(() -> myFileTypeManager.registerFileType(myType, List.of(new ExtensionFileNameMatcher(extension)), disposable,
                                       FileTypeManagerImpl.coreIdeaPluginDescriptor()));
    return myType;
  }

  @Test
  public void testDetectorMustWorkForEmptyFileNow() throws IOException {
    Set<VirtualFile> detectorCalled = ConcurrentCollectionFactory.createConcurrentSet();
    String magicName = "blah-blah.to.detect";
    FileTypeDetector detector = (file, _, _) -> {
      detectorCalled.add(file);
      return file.getName().equals(magicName) ? new MyTestFileType() : null;
    };
    runWithDetector(detector, () -> {
      VirtualFile vFile = createTempVirtualFile(magicName, null, "", StandardCharsets.UTF_8);
      ensureReDetected(vFile, detectorCalled);
      assertTrue(getFileType(vFile) instanceof MyTestFileType, getFileType(vFile).toString());
    });
  }

  @Test
  public void testNewRegisteredFileTypeWithMatchersDuplicatingNativeFileTypeMustWin() {
    String nativeExt = myFileTypeManager.getAssociations(NativeFileType.INSTANCE).get(0).toString().replace("*.", "");
    assertFalse(StringUtil.isEmpty(nativeExt));
    assertEquals(NativeFileType.INSTANCE, myFileTypeManager.getFileTypeByExtension(nativeExt));
    FakeFileType newFileType = new FakeFileType() {
      @Override public boolean isMyFileType(@NotNull VirtualFile file) { return false; }
      @Override public @NotNull String getName() { return "Foo"; }
      @Override public @NotNull String getDescription() { return "Foo"; }
    };
    Disposable disposable = Disposer.newDisposable();
    try {
      runInEdtAndWait(() -> myFileTypeManager.registerFileType(newFileType, List.of(new ExtensionFileNameMatcher(nativeExt)), disposable, FileTypeManagerImpl.coreIdeaPluginDescriptor()));
      assertEquals("Foo", myFileTypeManager.getFileTypeByFileName("foo." + nativeExt).getName());
    }
    finally {
      runInEdtAndWait(() -> Disposer.dispose(disposable));
    }
  }

  @Test
  public void testFileTypeManagerInitMustReadRemovedMappingBeforeShowingConflictNotification() {
    String myWeirdExtension = "my_weird_extension";
    myFileTypeManager.getRemovedMappingTracker().add(new ExtensionFileNameMatcher(myWeirdExtension), PlainTextFileType.INSTANCE.getName(), true);
    Element stateWithRemovedMapping = myFileTypeManager.getState();

    WriteAction.runAndWait(() -> myFileTypeManager.associateExtension(PlainTextFileType.INSTANCE, myWeirdExtension));
    Disposable disposable = Disposer.newDisposable();
    try {
      // now, ordinarily we'd get conflict, but thanks to externalized removed mapping tracker, we won't
      reInitFileTypeManagerComponent(stateWithRemovedMapping);
      FileType myType = createFakeType("myType", "myDisplayName", "myDescription", myWeirdExtension, disposable);
      assertThat(myConflicts).isEmpty();
      assertEquals(myType, myFileTypeManager.getFileTypeByExtension(myWeirdExtension));
    }
    finally {
      runInEdtAndWait(() -> Disposer.dispose(disposable));
      WriteAction.runAndWait(() -> myFileTypeManager.removeAssociatedExtension(PlainTextFileType.INSTANCE, myWeirdExtension));
    }
  }

  @Test
  public void testFileTypeManagerInitMustReadRemovedMappingBeforeShowingConflictNotification2() {
    String myWeirdExtension = "my_weird_extension";
    Disposable disposable = Disposer.newDisposable();
    try {
      FileType myType = createFakeType("myType", "myDisplayName", "myDescription", myWeirdExtension, disposable);

      myFileTypeManager.getRemovedMappingTracker().add(new ExtensionFileNameMatcher(myWeirdExtension), myType.getName(), true);
      Element stateWithRemovedMapping = myFileTypeManager.getState();

      WriteAction.runAndWait(() -> myFileTypeManager.associateExtension(PlainTextFileType.INSTANCE, myWeirdExtension));
      // now, ordinarily we'd get conflict, but thanks to externalized removed mapping tracker, we won't
      reInitFileTypeManagerComponent(stateWithRemovedMapping);
      assertThat(myConflicts).isEmpty();
      assertEquals(PlainTextFileType.INSTANCE, myFileTypeManager.getFileTypeByExtension(myWeirdExtension));
    }
    finally {
      runInEdtAndWait(() -> Disposer.dispose(disposable));
      WriteAction.runAndWait(() -> myFileTypeManager.removeAssociatedExtension(PlainTextFileType.INSTANCE, myWeirdExtension));
    }
  }

  @Test
  @PerformanceUnitTest
  public void testIsFileOfTypeMustNotQueryAllFileTypesIdentifiableByVirtualFileForPerformanceReasons() throws IOException {
    ApplicationManagerEx.runInStressTest(true, () -> {
      Disposable disposable = Disposer.newDisposable();
      try {
        AtomicInteger myFileTypeCalledCount = new AtomicInteger();
        class MyFileTypeIdentifiableByFile extends FakeFileType {
          @Override public boolean isMyFileType(@NotNull VirtualFile file) { myFileTypeCalledCount.incrementAndGet(); return false; }
          @Override public @NotNull String getName() { return "myfake"; }
          @Override public @Nls @NotNull String getDisplayName() { return getName(); }
          @Override public @NotNull @Label String getDescription() { return getName(); }
        }
        runInEdtAndWait(() -> myFileTypeManager.registerFileType(new MyFileTypeIdentifiableByFile(), List.of(), disposable, FileTypeManagerImpl.coreIdeaPluginDescriptor()));

        AtomicInteger otherFileTypeCalledCount = new AtomicInteger();
        class MyOtherFileTypeIdentifiableByFile extends FakeFileType {
          @Override public boolean isMyFileType(@NotNull VirtualFile file) {
            otherFileTypeCalledCount.incrementAndGet();
            return false;
          }
          @Override public @NotNull String getName() { return "myotherfake"; }
          @Override public @Nls @NotNull String getDisplayName() { return getName(); }
          @Override public @NotNull @Label String getDescription() { return getName(); }
        }
        runInEdtAndWait(() -> myFileTypeManager.registerFileType(new MyOtherFileTypeIdentifiableByFile(), List.of(), disposable, FileTypeManagerImpl.coreIdeaPluginDescriptor()));

        File f = createTempFile("xx.lkj_lkj_lkj_ljk", "a");
        VirtualFile virtualFile = getVirtualFile(f);

        FakeVirtualFile vf = new FakeVirtualFile(virtualFile, "myname.myname") {
          @Override
          public @NotNull FileType getFileType() {
            return myFileTypeManager.getFileTypeByFile(this); // otherwise this call will be redirected to FileTypeManger.getInstance() which is not what we are testing
          }

          @Override
          public boolean isValid() {
            return false; //to avoid detect by content
          }
        };
        FileType ft = myFileTypeManager.getFileTypeByFile(vf);
        assertEquals(UnknownFileType.INSTANCE, ft);
        // during getFileType() we must check all possible file types
        assertTrue(myFileTypeCalledCount.get() > 0, myFileTypeCalledCount.toString());
        assertTrue(otherFileTypeCalledCount.get() > 0, otherFileTypeCalledCount.toString());

        myFileTypeCalledCount.set(0);
        otherFileTypeCalledCount.set(0);
        assertFalse(myFileTypeManager.isFileOfType(vf, PlainTextFileType.INSTANCE));
        assertEquals(0, myFileTypeCalledCount.get(), myFileTypeCalledCount.toString());
        assertEquals(0, otherFileTypeCalledCount.get(), otherFileTypeCalledCount.toString());

        assertFalse(myFileTypeManager.isFileOfType(vf, new MyOtherFileTypeIdentifiableByFile()));
        assertEquals(0, myFileTypeCalledCount.get(), myFileTypeCalledCount.toString()); // must not call irrelevant file types
        assertTrue(otherFileTypeCalledCount.get() > 0, otherFileTypeCalledCount.toString()); // must call requested file type
      }
      finally {
        runInEdtAndWait(() -> Disposer.dispose(disposable));
      }
    });
  }

  @Test
  public void testNewFileWithKnownExtensionCreationDoesntEntailAutodetectRun() throws IOException {
    File dir = createTempDirectory();
    assertNotNull(myFileTypeManager.findFileTypeByName("HTML"), "HtmlFileType must be in classpath");
    VirtualFile vDir = getVirtualFile(dir);
    VirtualFile vFile = createChildData(vDir, "X.html");
    setFileText(vFile, "<c></c>");
    assertEquals("HTML", getFileType(vFile).getName());
    assertFalse(myFileTypeManager.detectionService.wasAutoDetectedBefore(vFile));
  }

  static class StringBufferOutputStream extends OutputStream {
    private final StringBuffer buffer;
    StringBufferOutputStream(StringBuffer buffer) {
      this.buffer = buffer;
    }
    @Override
    public void write(int b) throws IOException {
      buffer.append((char) b);
    }
    @Override
    public void write(byte[] b, int off, int len) throws IOException {
      buffer.append(new String(b, off, len, StandardCharsets.UTF_8));
    }
  }
  @Test
  public void testTypingMustNotLeadToConstantRedetectBecauseItsVeryExpensiveInDistributedFS() throws Exception {
    String initText = "ddd;";
    StringBuffer vfsContent = new StringBuffer(initText);
    AtomicBoolean allowVfsRead = new AtomicBoolean(true);
    AtomicReference<Throwable> throwable = new AtomicReference<>();
    MockLocalFileSystem fileSystem = new MockLocalFileSystem() {
      @Override
      public @NotNull InputStream getInputStream(@NotNull VirtualFile file) {
        if (!allowVfsRead.get()) {
          LOG.error("VFS load is not allowed");
          throwable.set(new Throwable());
        }
        return new ByteArrayInputStream(contentsToByteArray(file));
      }

      @Override
      public @NotNull OutputStream getOutputStream(@NotNull VirtualFile file, Object requestor, long modStamp, long timeStamp) {
        return new StringBufferOutputStream(vfsContent);
      }

      @Override
      public byte @NotNull [] contentsToByteArray(@NotNull VirtualFile file) {
        return vfsContent.toString().getBytes(StandardCharsets.UTF_8);
      }

      @Override
      public long getLength(@NotNull VirtualFile file) {
        return vfsContent.length();
      }
    };

    // LightVirtualFile does not work because it's instanceof VirtualFileWithAssignedFileType for some reason, redetect does not run for it
    class MyVF extends VirtualFile /*implements VirtualFileWithId */{
      @Override
      public @NotNull String getName() {
        return "xxxxxxx";
      }

      @Override
      public @NotNull VirtualFileSystem getFileSystem() {
        return fileSystem;
      }

      @Override
      public @NotNull String getPath() {
        return getName();
      }

      @Override
      public boolean isWritable() {
        return true;
      }

      @Override
      public boolean isDirectory() {
        return false;
      }

      @Override
      public boolean isValid() {
        return true;
      }

      @Override
      public VirtualFile getParent() {
        return null;
      }

      @Override
      public VirtualFile[] getChildren() {
        return VirtualFile.EMPTY_ARRAY;
      }

      @Override
      public @NotNull OutputStream getOutputStream(Object requestor, long newModificationStamp, long newTimeStamp) {
        return fileSystem.getOutputStream(this, requestor, newModificationStamp, newTimeStamp);
      }

      @Override
      public byte @NotNull [] contentsToByteArray() {
        return fileSystem.contentsToByteArray(this);
      }

      @Override
      public long getTimeStamp() {
        return 0;
      }

      @Override
      public long getLength() {
        return fileSystem.getLength(this);
      }

      @Override
      public void refresh(boolean asynchronous, boolean recursive, @Nullable Runnable postRunnable) {

      }

      @Override
      public @NotNull InputStream getInputStream() {
        return fileSystem.getInputStream(this);
      }

      @Override
      public long getModificationStamp() {
        return 0;
      }
    }
    VirtualFile virtualFile = new MyVF();
    Document document = ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(virtualFile));
    assertEquals(vfsContent.toString(), document.getText());
    assertEquals(PlainTextFileType.INSTANCE, virtualFile.getFileType());

    myFileTypeManager.reDetectAsync(true);
    String insert = "#!myhash\n";
    FileTypeWithDescriptor xmlType = myFileTypeManager.getFileTypeWithDescriptorByExtension("xml");
    assertEquals("XML", xmlType.fileType().getName());
    assertFalse(xmlType.fileType().equals(PlainTextFileType.INSTANCE)); // check xml is registered
    myFileTypeManager.getExtensionMap().addHashBangPattern("myhash", xmlType);
    try {
      runInEdtAndWait(() -> WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> {
        allowVfsRead.set(false); // redetect must not read the virtual file from disk again, it must use the document instead
        //content.insert(0, insert);
        document.insertString(0, insert);
        FileDocumentManager.getInstance().saveAllDocuments();
        // make FileDetectionService react on VFS event by enqueuing the file to redetect
        AsyncFileListener.ChangeApplier applier = myFileTypeManager.detectionService.prepareChange(
          List.of(new VFileContentChangeEvent(FileDocumentManager.getInstance(), virtualFile, 0, 1)));
        applier.beforeVfsChange();
        applier.afterVfsChange();
      }));
      myFileTypeManager.detectionService.drainReDetectQueue();
      assertEquals(xmlType.fileType(), virtualFile.getFileType());
      assertEquals(insert+initText, document.getText()); // also prevent document from gc
      ExceptionUtil.rethrowAll(throwable.get());
    }
    finally {
      myFileTypeManager.getExtensionMap().removeHashBangPattern("myhash", xmlType);
    }
  }

  @Test
  public void testChangedFileIsDetectedOncePerContentDuringVfsEvents() throws IOException {
    FileType moduleType = myFileTypeManager.findFileTypeByName("IDEA_MODULE");
    AtomicInteger detectorCalls = new AtomicInteger();
    runWithDetector(countingDetector(detectorCalls, moduleType), () -> {
      VirtualFile file = getVirtualFile(createTempFile("xx.asf_das_dfs", "text"));
      assertEquals(PlainTextFileType.INSTANCE, getFileType(file));

      List<Object> seen = new ArrayList<>();
      runDuringVfsEvents(file, _ -> {
        detectorCalls.set(0);
        seen.add(getFileType(file));
        seen.add(getFileType(file));
        seen.add(detectorCalls.get());
      });
      setBinaryContent(file, "MODULE".getBytes(StandardCharsets.UTF_8));

      assertEquals(List.of(PlainTextFileType.INSTANCE, PlainTextFileType.INSTANCE, 1, moduleType, moduleType, 1), seen);
      myFileTypeManager.drainReDetectQueue();
      assertEquals(moduleType, getFileType(file));
    });
  }

  @Test
  public void testUnchangedFileKeepsCachedFileTypeDuringVfsEvents() throws IOException {
    AtomicInteger detectorCalls = new AtomicInteger();
    runWithDetector(countingDetector(detectorCalls, myFileTypeManager.findFileTypeByName("IDEA_MODULE")), () -> {
      VirtualFile changed = getVirtualFile(createTempFile("xx.asf_das_dfs", "text"));
      VirtualFile unchanged = getVirtualFile(createTempFile("yy.asf_das_dfs", "text"));
      assertEquals(PlainTextFileType.INSTANCE, getFileType(changed));
      assertEquals(PlainTextFileType.INSTANCE, getFileType(unchanged));

      List<Object> seen = new ArrayList<>();
      runDuringVfsEvents(changed, _ -> {
        detectorCalls.set(0);
        seen.add(getFileType(unchanged));
        seen.add(detectorCalls.get());
      });
      setBinaryContent(changed, "other text".getBytes(StandardCharsets.UTF_8));

      assertEquals(List.of(PlainTextFileType.INSTANCE, 0, PlainTextFileType.INSTANCE, 0), seen);
    });
  }

  @Test
  public void testPsiListenerDoesNotDetectFileTypeAgainDuringRefresh() throws IOException {
    FileTypeManagerImpl applicationManager = (FileTypeManagerImpl)FileTypeManagerEx.getInstanceEx();
    applicationManager.reDetectAsync(true);
    Disposer.register(disposableFixture.get(), () -> applicationManager.reDetectAsync(false));

    AtomicInteger detectorCalls = new AtomicInteger();
    runWithDetector(countingDetector(detectorCalls, myFileTypeManager.findFileTypeByName("IDEA_MODULE")), () -> {
      File ioFile = createTempFile("xx.asf_das_dfs", "text");
      VirtualFile file = getVirtualFile(ioFile);
      PsiFile psiFile = findFile(file);
      // PSI clears `VirtualFileSystemEntry.cachedFileType`
      PsiManager.getInstance(projectFixture.get()).addPsiTreeChangeListener(new PsiTreeChangeAdapter() {
        @Override
        public void childrenChanged(@NotNull PsiTreeChangeEvent event) {
          file.getFileType();
        }
      }, disposableFixture.get());

      detectorCalls.set(0);
      FileUtil.writeToFile(ioFile, "other text");
      runInEdtAndWait(() -> RefreshQueue.getInstance().refresh(false, false, null, List.of(file)));

      int calls = detectorCalls.get();
      assertTrue(calls == 1 || calls == 2, "detector calls: " + calls);
      Reference.reachabilityFence(psiFile);
    });
  }

  /**
   * Unwraps a {@link TestLoggerFactory.TestLoggerAssertionError} to its cause, as {@code UsefulTestCase.assertThrows} does.
   */
  private static void assertThrowsUnwrapped(@NotNull Class<? extends Throwable> exceptionClass, @NotNull Executable executable) {
    Throwable thrown = assertThrows(Throwable.class, executable);
    while (thrown instanceof TestLoggerFactory.TestLoggerAssertionError && thrown.getCause() != null) {
      thrown = thrown.getCause();
    }
    assertInstanceOf(exceptionClass, thrown);
  }

  /**
   * Counts the calls on the EDT only, because the application file type manager runs the same detector in the background.
   */
  private static @NotNull FileTypeDetector countingDetector(@NotNull AtomicInteger calls, @NotNull FileType typeOfModuleText) {
    return (_, _, text) -> {
      if (EDT.isCurrentThreadEdt()) {
        calls.incrementAndGet();
      }
      return text != null && StringUtil.startsWith(text, "MODULE") ? typeOfModuleText : null;
    };
  }

  /**
   * Gives the event batch to {@code consumer} in the `before` and in the `after` VFS listener of each content change of {@code file}.
   */
  private void runDuringVfsEvents(@NotNull VirtualFile file, @NotNull Consumer<? super List<? extends VFileEvent>> consumer) {
    BulkFileListener listener = new BulkFileListener() {
      @Override
      public void before(@NotNull List<? extends @NotNull VFileEvent> events) {
        runIfContentChanges(events);
      }

      @Override
      public void after(@NotNull List<? extends @NotNull VFileEvent> events) {
        runIfContentChanges(events);
      }

      private void runIfContentChanges(@NotNull List<? extends VFileEvent> events) {
        if (ContainerUtil.exists(events, event -> event instanceof VFileContentChangeEvent && file.equals(event.getFile()))) {
          consumer.accept(events);
        }
      }
    };
    ApplicationManager.getApplication().getMessageBus().connect(disposableFixture.get()).subscribe(VirtualFileManager.VFS_CHANGES, listener);
  }

  @Test
  public void testReparseLaterPreparesAsyncListenersBeforeWriteAction() throws IOException {
    assertEquals(Set.of("outside write action"), reparseAndRecordPrepareChange());
  }

  @Test
  @RegistryKey(key = "filetype.reparse.prepare.async.listeners.in.read.action", value = "false")
  public void testReparseLaterPreparesAsyncListenersInWriteActionWhenRegistryKeyIsOff() throws IOException {
    assertEquals(Set.of("in write action"), reparseAndRecordPrepareChange());
  }

  @Test
  public void testReparseLaterIncrementsForcefulReparseModificationTracker() throws IOException {
    VirtualFile file = createTempVirtualFile("reparse.txt", null, "text", StandardCharsets.UTF_8);
    ModificationTracker tracker = ForcefulReparseModificationTracker.getInstance();
    long countBefore = tracker.getModificationCount();

    myFileTypeManager.detectionService.reparseLater(List.of(file));
    runInEdtAndWait(() -> PlatformTestUtil.waitWithEventsDispatching("The reparse did not increment the tracker", () -> tracker.getModificationCount() > countBefore, 60));
  }

  /**
   * Reparses one file and returns whether an async listener prepared its change in a write action or outside it.
   */
  private @NotNull Set<String> reparseAndRecordPrepareChange() throws IOException {
    VirtualFile file = createTempVirtualFile("reparse.txt", null, "text", StandardCharsets.UTF_8);
    Set<String> prepared = ConcurrentCollectionFactory.createConcurrentSet();
    AtomicBoolean applied = new AtomicBoolean();
    VirtualFileManager.getInstance().addAsyncFileListener(events -> {
      if (!ContainerUtil.exists(events, event -> event.getRequestor() == FileContentUtilCore.FORCE_RELOAD_REQUESTOR && file.equals(event.getFile()))) {
        return null;
      }
      prepared.add(ApplicationManager.getApplication().isWriteAccessAllowed() ? "in write action" : "outside write action");
      return new AsyncFileListener.ChangeApplier() {
        @Override
        public void beforeVfsChange() {
          applied.set(true);
        }
      };
    }, disposableFixture.get());

    myFileTypeManager.detectionService.reparseLater(List.of(file));
    runInEdtAndWait(() -> PlatformTestUtil.waitWithEventsDispatching("The file was not reparsed", applied::get, 60));
    return prepared;
  }
}
