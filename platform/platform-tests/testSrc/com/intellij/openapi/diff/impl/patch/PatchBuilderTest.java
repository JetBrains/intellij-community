// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.

package com.intellij.openapi.diff.impl.patch;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vcs.FilePath;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.ContentRevision;
import com.intellij.openapi.vcs.history.VcsRevisionNumber;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestDataFile;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.RegistryKey;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.LineSeparator;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.vcsUtil.VcsUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.io.File;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestDataPath("$CONTENT_ROOT/testData/diff/patch/")
@TestApplication
public class PatchBuilderTest {
  private static final TestFixture<Project> projectFixture = projectFixture();

  private String testName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), true);
  }

  @Test
  public void testAddFile() throws Exception {
    doTest();
  }

  @Test
  public void testAddFileForNullProject() throws Exception {
    doTest(null, false);
  }

  @Test
  public void testAddFileNoNewline() throws Exception {
    doTest();
  }

  @Test
  public void testAddLine() throws Exception {
    doTest();
  }

  @Test
  public void testAddLineToEmptyFile() throws Exception {
    doTest();
  }

  @Test
  public void testAddLineToEmptyFileNoNewline() throws Exception {
    doTest();
  }

  @Test
  public void testAddNewlineAtEOF() throws Exception {
    doTest();
  }

  @Test
  public void testDeleteWholeFile() throws Exception {
    doTest();
  }

  @Test
  public void testDeleteWholeFileNoNewline() throws Exception {
    doTest();
  }

  @Test
  public void testModifyWithCRLF() throws Exception {
    doTest(projectFixture.get(), true, LineSeparator.CRLF.getSeparatorString());
  }

  @Test
  public void testModifyLine() throws Exception {
    doTest();
  }

  @Test
  public void testModifyLineNoNewline() throws Exception {
    doTest();
  }

  @Test
  public void testModifyLineNoNewlineContext() throws Exception {
    doTest();
  }

  @Test
  public void testModifyNewline1() throws Exception {
    doTest();
  }

  @Test
  public void testModifyNewline2() throws Exception {
    doTest();
  }

  @Test
  public void testModifyNewline3() throws Exception {
    doTest();
  }

  @Test
  public void testModifyNewline4() throws Exception {
    doTest();
  }

  @Test
  public void testMultipleFiles() throws Exception {
    doTest(projectFixture.get(), true);
  }

  @Test
  public void testOverlappingContext() throws Exception {
    doTest();
  }

  @Test
  public void testRemoveFile() throws Exception {
    doTest();
  }

  @Test
  public void testRemoveFileNoNewline() throws Exception {
    doTest();
  }

  @Test
  public void testRemoveNewlineAtEOF() throws Exception {
    doTest();
  }

  @Test
  public void testSingleLine() throws Exception {
    doTest();
  }

  @Test
  public void testUnchangedFile() throws Exception {
    doTest(projectFixture.get(), true);
  }

  @Test
  @RegistryKey(key = "patch.context.line.count", value = "5")
  public void testContextLineCount() throws Exception {
    doTest(projectFixture.get(), true, null);
  }

  private void doTest() throws IOException, VcsException {
    doTest(projectFixture.get(), true);
  }

  private void doTest(@Nullable Project project, boolean relativePaths) throws IOException, VcsException {
    doTest(project, relativePaths, null);
  }

  private void doTest(@Nullable Project project, boolean relativePaths, @Nullable String forceLSeparator) throws IOException, VcsException {
    Path testDataPath = Paths.get(getTestDir(testName));
    assertTrue(Files.isDirectory(testDataPath));
    Path beforePath = testDataPath.resolve("before");
    Path afterPath = testDataPath.resolve("after");

    List<Change> changes = new ArrayList<>();

    Map<String, File> beforeFileMap = new HashMap<>();
    Map<String, File> afterFileMap = new HashMap<>();

    File[] beforeFiles = FileUtil.notNullize(beforePath.toFile().listFiles());
    for (File file : beforeFiles) {
      beforeFileMap.put(file.getName(), file);
    }
    File[] afterFiles = FileUtil.notNullize(afterPath.toFile().listFiles());
    for (File file : afterFiles) {
      afterFileMap.put(file.getName(), file);
    }

    Set<String> files = ContainerUtil.union(beforeFileMap.keySet(), afterFileMap.keySet());
    for (String file : files) {
      File beforeFile = beforeFileMap.get(file);
      File afterFile = afterFileMap.get(file);
      assert beforeFile != null || afterFile != null;

      ContentRevision beforeRevision = createRevision(beforeFile, "before", relativePaths);
      ContentRevision afterRevision = createRevision(afterFile, "after", relativePaths);
      changes.add(new Change(beforeRevision, afterRevision));
    }

    String expected = FileUtil.loadFile(testDataPath.resolve("expected.patch").toFile());

    StringWriter writer = new StringWriter();
    List<FilePatch> patches = IdeaTextPatchBuilder.buildPatch(project, changes, testDataPath, false);
    UnifiedDiffWriter.write(project, patches, writer, forceLSeparator != null ? forceLSeparator : "\n", null);
    String result = writer.toString();
    if (forceLSeparator == null) {
      expected = StringUtil.convertLineSeparators(expected);
      result = StringUtil.convertLineSeparators(result);
    }
    assertEquals(expected, result);
  }

  @NotNull
  private static String getTestDir(@TestDataFile String dirName) {
    return PlatformTestUtil.getPlatformTestDataPath() + "diff/patch/" + dirName;
  }

  @Nullable
  private static MockContentRevision createRevision(@Nullable File file,
                                                    @NotNull String revision,
                                                    boolean relativePaths) {
    if (file == null) return null;
    String path = file.getPath();
    if (relativePaths) {
      path = FileUtil.toSystemIndependentName(path).replace("/before/", "/");
      path = FileUtil.toSystemIndependentName(path).replace("/after/", "/");
    }
    return new MockContentRevision(file, VcsUtil.getFilePath(path, false), revision);
  }

  private static class MockContentRevision implements ContentRevision, VcsRevisionNumber {
    private final File myFile;
    private final FilePath myFilePath;
    private final String myRevisionName;

    MockContentRevision(@NotNull File file, @NotNull FilePath path, @NotNull String revisionName) {
      myFile = file;
      myFilePath = path;
      myRevisionName = revisionName;
    }

    @Override
    @Nullable
    public String getContent() throws VcsException {
      try {
        return FileUtil.loadFile(myFile);
      }
      catch (IOException ex) {
        throw new VcsException(ex);
      }
    }

    @Override
    @NotNull
    public FilePath getFile() {
      return myFilePath;
    }

    @Override
    @NotNull
    public VcsRevisionNumber getRevisionNumber() {
      return this;
    }

    @NotNull
    @Override
    public String asString() {
      return myRevisionName;
    }

    @Override
    public int compareTo(final VcsRevisionNumber o) {
      return 0;
    }
  }
}
