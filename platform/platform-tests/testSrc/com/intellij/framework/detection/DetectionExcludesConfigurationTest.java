/*
 * Copyright 2000-2011 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.intellij.framework.detection;

import com.intellij.framework.FrameworkType;
import com.intellij.framework.detection.impl.exclude.DetectionExcludesConfigurationImpl;
import com.intellij.framework.detection.impl.exclude.ExcludedFileState;
import com.intellij.framework.detection.impl.exclude.ExcludesConfigurationState;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

@TestApplication
public class DetectionExcludesConfigurationTest {
  @SuppressWarnings("deprecation")
  private final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);
  private final TestFixture<Path> tempDirFixture = tempPathFixture();

  private VirtualFile myTempDir;
  private VirtualFile myTempFile;

  @BeforeEach
  void setUp() throws IOException {
    final Path tempDir = tempDirFixture.get();
    final Path file = Files.createFile(tempDir.resolve("file.xml"));
    myTempDir = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(tempDir);
    myTempFile = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(file);
    assertNotNull(myTempDir);
    assertNotNull(myTempFile);
  }

  @Test
  public void testAddExcludedFramework() {
    getConfiguration().addExcludedFramework(getType());
    assertThat(getState().getFrameworkTypes()).containsExactly("type");
  }

  @Test
  public void testAddExcludedFrameworkIfDetectionIsDisabled() {
    disableDetection();
    getConfiguration().addExcludedFramework(getType());
    assertThat(getState().getFrameworkTypes()).isEmpty();
  }

  @Test
  public void testAddExcludedFile() {
    getConfiguration().addExcludedFile(myTempDir, null);
    assertEquals(myTempDir.getUrl(), single(getState().getFiles()).getUrl());
  }

  @Test
  public void testAddExcludedFileIfDetectionIsDisabled() {
    disableDetection();
    getConfiguration().addExcludedFile(myTempDir, null);
    assertThat(getState().getFiles()).isEmpty();
  }

  @Test
  public void testAddExcludedFileForExcludedFramework() {
    final FrameworkType type = getType();
    getConfiguration().addExcludedFramework(type);
    getConfiguration().addExcludedFile(myTempDir, type);
    assertThat(getState().getFiles()).isEmpty();
    getConfiguration().addExcludedFile(myTempDir, null);
    single(getState().getFiles());
  }

  @Test
  public void testAddExcludedFrameworkForExcludedFile() {
    final FrameworkType type = getType();
    getConfiguration().addExcludedFile(myTempDir, type);
    single(getState().getFiles());
    getConfiguration().addExcludedFramework(type);
    assertThat(getState().getFiles()).isEmpty();
    single(getState().getFrameworkTypes());
  }

  @Test
  public void testAddExcludedFileInExcludedDirectory() {
    getConfiguration().addExcludedFile(myTempDir, null);
    getConfiguration().addExcludedFile(myTempFile, null);
    assertEquals(myTempDir.getUrl(), single(getState().getFiles()).getUrl());

    getConfiguration().addExcludedFile(myTempFile, getType());
    assertEquals(myTempDir.getUrl(), single(getState().getFiles()).getUrl());

    getConfiguration().addExcludedFile(myTempDir, getType());
    final ExcludedFileState state = single(getState().getFiles());
    assertEquals(myTempDir.getUrl(), state.getUrl());
    assertNull(state.getFrameworkType());
  }

  @Test
  public void testAddExcludedFileInExcludedDirectoryForDifferentFramework() {
    getConfiguration().addExcludedFile(myTempDir, getType());
    getConfiguration().addExcludedFile(myTempFile, null);
    assertEquals(2, getState().getFiles().size());
  }

  @Test
  public void testAddExcludedDirectoryContainingExcludedFile() {
    getConfiguration().addExcludedFile(myTempFile, null);
    assertEquals(myTempFile.getUrl(), single(getState().getFiles()).getUrl());
    getConfiguration().addExcludedFile(myTempDir, null);
    assertEquals(myTempDir.getUrl(), single(getState().getFiles()).getUrl());
  }

  @Test
  public void testAddExcludedDirectoryContainingExcludedFileForAllFrameworks() {
    getConfiguration().addExcludedFile(myTempFile, getType());
    assertEquals(myTempFile.getUrl(), single(getState().getFiles()).getUrl());
    getConfiguration().addExcludedFile(myTempDir, null);
    assertEquals(myTempDir.getUrl(), single(getState().getFiles()).getUrl());
  }

  @Test
  public void testAddExcludedDirectoryContainingExcludedFileForDifferentFramework() {
    getConfiguration().addExcludedFile(myTempFile, getType());
    assertEquals(myTempFile.getUrl(), single(getState().getFiles()).getUrl());
    getConfiguration().addExcludedFile(myTempDir, getType2());
    assertEquals(2, getState().getFiles().size());
  }

  private void disableDetection() {
    ExcludesConfigurationState state = new ExcludesConfigurationState();
    state.setDetectionEnabled(false);
    getConfiguration().loadState(state);
  }

  private ExcludesConfigurationState getState() {
    final ExcludesConfigurationState state = getConfiguration().getState();
    assertNotNull(state);
    return state;
  }

  private static <T> T single(List<T> list) {
    assertThat(list).hasSize(1);
    return list.get(0);
  }

  private static FrameworkType getType() {
    return new MockFrameworkType("type");
  }

  private static FrameworkType getType2() {
    return new MockFrameworkType("type2");
  }

  private DetectionExcludesConfigurationImpl getConfiguration() {
    return (DetectionExcludesConfigurationImpl)DetectionExcludesConfiguration.getInstance(projectFixture.get());
  }
}
