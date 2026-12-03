// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.diff.impl.patch;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.diff.impl.patch.formove.PatchApplier;
import com.intellij.openapi.fileTypes.ExtensionFileNameMatcher;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.fileTypes.FileTypes;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileFilter;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.HeavyTestHelper;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestDataFile;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.Processor;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.moduleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestDataPath("$CONTENT_ROOT/testData/diff/applyPatch/")
@TestApplication
public class ApplyPatchTest {
  @SuppressWarnings("deprecation")
  private final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);
  private final TestFixture<Module> moduleFixture = moduleFixture(projectFixture);
  private final TestFixture<Path> projectStructureDirFixture = tempPathFixture();
  private String testName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), true);
  }

  @Test
  public void testAddLine() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testAddLastLine() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testModifyLine() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testOverlappingContext() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testAddFile() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testRemoveFile() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testMatchByContext() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testMultiFile() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testContextDiff() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testContextDiffAddLine() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testContextDiffRemoveLine() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testContextDiffMultiFile() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testEmptyLine() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testReversedNames() throws Exception {
    doTest(0, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testAlreadyApplied() throws Exception {
    doTest(1, ApplyPatchStatus.ALREADY_APPLIED);
  }

  @Test
  public void testPartialApply() throws Exception {
    doTest(1, ApplyPatchStatus.PARTIAL);
  }

  @Test
  public void testContextDiffSingleSpace() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testContextDiffSingleSpaceTrimmed() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testNoNewlineAtEof() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testContextNoNewlineAtEof() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testRenameFile() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testRenameFileGitStyle() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testRenameFileGitStyleWithWhitespaces() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testRenameDir() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS, file -> !"empty".equals(file.getNameWithoutExtension()), null);
  }

  @Test
  public void testDeleteLastLineWithLineBreak() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testDeleteLineContentWithoutLineBreak() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testDeleteLastLineWithoutLineBreak() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testModifyFileNoHunkAtEOF() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testModifyFileRemoveLastEmptyLine() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testModifyFileAddLastEmptyLine() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testModifyFileLastLine() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testModifyFileKeepLastEmptyLine() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testMoveFile() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testMoveFileWithoutRename() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testMoveAndRenameWithNameConflicts() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testIncorrectAlreadyAppliedDetection() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testOmittedChunkSize() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testWrongFileStartUnified() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testAddFileWithGitVersion() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testModifyLineWithGitVersion() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testAddFileWithoutNewlineAtEOF() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testFileWithGitStyleCyrillicPaths() throws Exception {
    doTest(0, ApplyPatchStatus.SUCCESS, null, ApplyPatchTest::useCyrillicNames);
  }

  @Test
  public void testRenameFileGitStyleWithCyrillic() throws Exception {
    doTest(0, ApplyPatchStatus.SUCCESS, null, ApplyPatchTest::useCyrillicNames);
  }

  @Test
  public void testRenameWithModificationWithGitStyleCyrillicPaths() throws Exception {
    doTest(0, ApplyPatchStatus.SUCCESS, null, ApplyPatchTest::useCyrillicNames);
  }

  @Test
  public void testFileWithGitStylePathsWithSpaces() throws Exception {
    doTest(0, ApplyPatchStatus.SUCCESS);
  }

  @Test
  public void testAddEmptyFileWithWhitespaces() throws Exception {
    doTest(1, ApplyPatchStatus.SUCCESS);
  }

  private void doTest(int skipTopDirs, @NotNull ApplyPatchStatus expectedStatus) throws Exception {
    doTest(skipTopDirs, expectedStatus, null, null);
  }

  private void doTest(int skipTopDirs,
                      @NotNull ApplyPatchStatus expectedStatus,
                      @Nullable VirtualFileFilter fileFilter,
                      @Nullable Processor<? super VirtualFile> processor) throws Exception {
    WriteAction.runAndWait(() -> {
      FileTypeManager.getInstance().associate(FileTypes.PLAIN_TEXT, new ExtensionFileNameMatcher("old"));
    });

    Project project = projectFixture.get();
    VirtualFile testDir =
      HeavyTestHelper.createTestProjectStructure(moduleFixture.get(), getTestDir(testName), projectStructureDirFixture.get(), true);
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(project).commitAllDocuments());

    if (processor != null) {
      WriteAction.runAndWait(() -> {
        VfsUtilCore.processFilesRecursively(testDir, processor);
      });
    }

    Path patchPath = testDir.findChild("apply.patch").toNioPath();
    List<FilePatch> patches = new ArrayList<>(new PatchReader(patchPath).readTextPatches());

    applySkipDirs(patches, skipTopDirs);
    VirtualFile beforeDir = testDir.findChild("before");
    PatchApplier patchApplier = new PatchApplier(project, beforeDir, patches, null, null);
    EdtTestUtil.runInEdtAndWait(() -> {
      ApplyPatchStatus applyStatus = patchApplier.execute(false, false);

      assertEquals(expectedStatus, applyStatus);

      VirtualFile afterDir = testDir.findChild("after");
      PlatformTestUtil.assertDirectoriesEqual(beforeDir, afterDir, fileFilter);
    });
  }

  @NotNull
  private static String getTestDir(@TestDataFile String dirName) {
    return PlatformTestUtil.getPlatformTestDataPath() + "diff/applyPatch/" + dirName;
  }

  private static void applySkipDirs(final List<? extends FilePatch> patches, final int skipDirs) {
    if (skipDirs < 1) {
      return;
    }
    for (FilePatch patch : patches) {
      patch.setBeforeName(skipN(patch.getBeforeName(), skipDirs));
      patch.setAfterName(skipN(patch.getAfterName(), skipDirs));
    }
  }

  protected static String skipN(final String path, final int num) {
    final String[] pieces = path.split("/");
    final StringBuilder sb = new StringBuilder();
    for (int i = num; i < pieces.length; i++) {
      final String piece = pieces[i];
      sb.append('/').append(piece);
    }
    return sb.toString();
  }

  private static boolean useCyrillicNames(VirtualFile file) {
    try {
      if (file.getName().equals("cyr1.txt")) {
        //noinspection NonAsciiCharacters
        file.rename(ApplyPatchTest.class, "имя файла.txt");
      }

      if (file.getName().equals("cyr2.txt")) {
        //noinspection NonAsciiCharacters
        file.rename(ApplyPatchTest.class, "кириллица.txt");
      }

      return true;
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
  }
}
