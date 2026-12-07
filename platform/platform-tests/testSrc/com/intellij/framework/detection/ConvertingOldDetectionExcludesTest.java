// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.framework.detection;

import com.intellij.framework.detection.impl.exclude.DetectionExcludesConfigurationImpl;
import com.intellij.framework.detection.impl.exclude.ExcludedFileState;
import com.intellij.framework.detection.impl.exclude.ExcludesConfigurationState;
import com.intellij.framework.detection.impl.exclude.old.DisabledAutodetectionByTypeElement;
import com.intellij.framework.detection.impl.exclude.old.DisabledAutodetectionInfo;
import com.intellij.framework.detection.impl.exclude.old.OldFacetDetectionExcludesConfiguration;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.VfsTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

import static com.intellij.testFramework.assertions.Assertions.assertThat;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.moduleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class ConvertingOldDetectionExcludesTest {
  public static final String FRAMEWORK_ID = "my-framework";

  @SuppressWarnings("deprecation")
  private final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);
  private final TestFixture<Module> moduleFixture = moduleFixture(projectFixture);
  private final TestFixture<Path> tempDirFixture = tempPathFixture();

  @Test
  public void testUseOldConfiguration() {
    final DisabledAutodetectionInfo state = new DisabledAutodetectionInfo();
    final VirtualFile file = createVirtualFile("my-file.xml");
    state.getElements().add(new DisabledAutodetectionByTypeElement(FRAMEWORK_ID, moduleFixture.get().getName(), file.getUrl(), false));
    getOldConfiguration().loadState(state);

    assertTrue(isFileExcluded(file));
    assertNull(getNewConfiguration().getState());
    assertThat(getOldConfiguration().getState().getElements()).hasSize(1);
  }

  @Test
  public void testExcludeModuleConfiguration() throws IOException {
    DisabledAutodetectionInfo state = new DisabledAutodetectionInfo();
    Path dir = Files.createDirectories(tempDirFixture.get().resolve("dir"));
    VirtualFile virtualDir = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(dir);
    PsiTestUtil.addContentRoot(moduleFixture.get(), virtualDir);
    Path file = dir.resolve("my-file.xml");
    Files.createFile(file);
    VirtualFile virtualFile = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(file);
    state.getElements().add(new DisabledAutodetectionByTypeElement(FRAMEWORK_ID, moduleFixture.get().getName()));
    getOldConfiguration().loadState(state);

    assertTrue(isFileExcluded(virtualFile));
    assertNull(getNewConfiguration().getState());
    assertThat(getOldConfiguration().getState().getElements()).hasSize(1);
  }

  @Test
  public void testExcludeFrameworkConfiguration() {
    final DisabledAutodetectionInfo state = new DisabledAutodetectionInfo();
    final VirtualFile file = createVirtualFile("my-file.xml");
    state.getElements().add(new DisabledAutodetectionByTypeElement(FRAMEWORK_ID));
    getOldConfiguration().loadState(state);

    assertTrue(isFileExcluded(file));
    assertNull(getNewConfiguration().getState());
    assertThat(getOldConfiguration().getState().getElements()).hasSize(1);
  }

  @Test
  public void testUseNewConfiguration() {
    final ExcludesConfigurationState state = new ExcludesConfigurationState();
    final VirtualFile file = createVirtualFile("xxx.xml");
    state.getFiles().add(new ExcludedFileState(file.getUrl(), FRAMEWORK_ID));
    getNewConfiguration().loadState(state);

    assertTrue(isFileExcluded(file));
    assertThat(getOldConfiguration().getState()).isNull();
    final ExcludesConfigurationState newState = getNewConfiguration().getState();
    assertNotNull(newState);
    assertThat(newState.getFiles()).hasSize(1);
  }

  private boolean isFileExcluded(VirtualFile file) {
    return getNewConfiguration().isExcludedFromDetection(file, new MockFrameworkType(FRAMEWORK_ID));
  }

  @Test
  public void testConvert() {
    final DisabledAutodetectionInfo state = new DisabledAutodetectionInfo();
    final VirtualFile file = createVirtualFile("my-file.xml");
    state.getElements().add(new DisabledAutodetectionByTypeElement(FRAMEWORK_ID, moduleFixture.get().getName(), file.getUrl(), false));
    getOldConfiguration().loadState(state);

    getNewConfiguration().addExcludedFramework(new MockFrameworkType("my-framework-2"));
    assertNull(getOldConfiguration().getState());
    final ExcludesConfigurationState newState = getNewConfiguration().getState();
    assertNotNull(newState);
    assertThat(newState.getFiles()).hasSize(1);
    assertEquals(FRAMEWORK_ID, newState.getFiles().get(0).getFrameworkType());
    assertThat(newState.getFrameworkTypes()).containsExactly("my-framework-2");
  }

  private VirtualFile createVirtualFile(String name) {
    VirtualFile root = Objects.requireNonNull(VirtualFileManager.getInstance().refreshAndFindFileByNioPath(tempDirFixture.get()));
    return VfsTestUtil.createFile(root, name);
  }

  private DetectionExcludesConfigurationImpl getNewConfiguration() {
    return ((DetectionExcludesConfigurationImpl)DetectionExcludesConfiguration.getInstance(projectFixture.get()));
  }

  private OldFacetDetectionExcludesConfiguration getOldConfiguration() {
    return OldFacetDetectionExcludesConfiguration.getInstance(projectFixture.get());
  }
}
